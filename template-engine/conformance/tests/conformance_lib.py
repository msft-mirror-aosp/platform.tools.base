"""Shared dual-binary differential conformance runner for template-engine."""

import atexit
import json
import os
import platform
import re
import stat
import subprocess
import sys
import tempfile
import threading
import unittest
import zipfile
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

from python.runfiles import Runfiles


def _resolve_binary(env_bin: str, env_rloc: str) -> str:
  direct = os.environ.get(env_bin)
  if direct and os.path.isfile(direct):
    return direct
  rloc = os.environ.get(env_rloc)
  if not rloc:
    raise RuntimeError(f"Missing {env_rloc} (or {env_bin}) environment variable")
  r = Runfiles.Create()
  if r is None:
    raise RuntimeError("Failed to create Bazel Runfiles instance")
  candidates = [r.Rlocation(rloc)]
  if not rloc.endswith(".exe"):
    candidates.append(r.Rlocation(rloc + ".exe"))
  for cand in candidates:
    if cand and os.path.isfile(cand):
      return cand
  raise RuntimeError(
      f"Could not locate binary for rlocation '{rloc}' (checked {candidates})"
  )


class BatchHarnessClient:
  """Persistent --batch subprocess client amortizing JVM startup across tests."""

  def __init__(self, impl: str, binary: str):
    self.impl = impl
    self.binary = binary
    self._proc: Optional[subprocess.Popen[str]] = None
    self._stderr_thread: Optional[threading.Thread] = None

  def _drain_stderr(self, pipe: Any) -> None:
    try:
      for line in iter(pipe.readline, ""):
        sys.stderr.write(line)
    except (OSError, ValueError):
      pass

  def _ensure_started(self) -> subprocess.Popen[str]:
    if self._proc is None or self._proc.poll() is not None:
      if self._proc is not None:
        self.close()
      self._proc = subprocess.Popen(
          [self.binary, "--batch"],
          stdin=subprocess.PIPE,
          stdout=subprocess.PIPE,
          stderr=subprocess.PIPE,
          text=True,
          encoding="utf-8",
          bufsize=1,
      )
      self._stderr_thread = threading.Thread(
          target=self._drain_stderr,
          args=(self._proc.stderr,),
          daemon=True,
      )
      self._stderr_thread.start()
    return self._proc

  def call(self, cmd: Dict[str, Any]) -> Dict[str, Any]:
    proc = self._ensure_started()
    assert proc.stdin is not None and proc.stdout is not None
    try:
      proc.stdin.write(json.dumps(cmd) + "\n")
      proc.stdin.flush()
      line = proc.stdout.readline()
      if not line:
        rc = proc.poll()
        raise RuntimeError(f"{self.impl} harness exited unexpectedly (rc={rc})")
      return json.loads(line)
    except Exception:
      self.close()
      raise

  def close(self) -> None:
    if self._proc is not None:
      try:
        if self._proc.stdin:
          self._proc.stdin.close()
      except OSError:
        pass
      try:
        self._proc.wait(timeout=3)
      except subprocess.TimeoutExpired:
        self._proc.kill()
        self._proc.wait(timeout=3)
      if self._stderr_thread is not None:
        self._stderr_thread.join(timeout=1)
        self._stderr_thread = None
      for stream in (self._proc.stdout, self._proc.stderr):
        if stream is not None:
          try:
            stream.close()
          except OSError:
            pass
      self._proc = None


_CLIENTS: Dict[str, BatchHarnessClient] = {}


def _cleanup_clients() -> None:
  for client in _CLIENTS.values():
    client.close()
  _CLIENTS.clear()


atexit.register(_cleanup_clients)


def configured_impls() -> List[str]:
  raw = os.environ.get("TEMPLATE_ENGINE_CONFORMANCE_IMPLS", "KOTLIN").strip()
  return [s.strip().upper() for s in raw.split(",") if s.strip()]


def get_client(impl: str) -> BatchHarnessClient:
  if impl not in _CLIENTS:
    if impl == "KOTLIN":
      binary = _resolve_binary(
          "TEMPLATE_ENGINE_KOTLIN_HARNESS_BIN",
          "TEMPLATE_ENGINE_KOTLIN_HARNESS_RLOCATION",
      )
    elif impl == "RUST":
      binary = _resolve_binary(
          "TEMPLATE_ENGINE_RUST_HARNESS_BIN",
          "TEMPLATE_ENGINE_RUST_HARNESS_RLOCATION",
      )
    else:
      raise ValueError(f"Unsupported impl: {impl}")
    _CLIENTS[impl] = BatchHarnessClient(impl, binary)
  return _CLIENTS[impl]


def create_zip(zip_path: Path, files: Dict[str, bytes]) -> Path:
  """Writes a zip archive preserving exact entry names (including backslashes on Windows)."""
  zip_path.parent.mkdir(parents=True, exist_ok=True)
  with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
    for rel_path, content in files.items():
      zi = zipfile.ZipInfo(rel_path)
      zi.filename = rel_path
      zi.compress_type = zipfile.ZIP_DEFLATED
      zf.writestr(zi, content)
  return zip_path


def snapshot_dir(root: Path) -> Dict[str, Tuple[bytes, bool]]:
  """Returns {rel_posix_path: (bytes, is_owner_executable)} for all files under root."""
  if not root.exists():
    return {}
  result: Dict[str, Tuple[bytes, bool]] = {}
  is_windows = platform.system() == "Windows"
  for dirpath, _, filenames in os.walk(root):
    for fn in filenames:
      full = Path(dirpath) / fn
      rel = full.relative_to(root).as_posix()
      data = full.read_bytes()
      is_exec = False if is_windows else bool(full.stat().st_mode & stat.S_IXUSR)
      result[rel] = (data, is_exec)
  return result


def _normalize_message(msg: str, dest_dir: Optional[Path]) -> str:
  out = msg
  if dest_dir is not None:
    dest_str = str(dest_dir)
    out = out.replace(dest_str, "<DEST>")
    out = out.replace(dest_str.replace("\\", "/"), "<DEST>")
  # Normalize OS path separators only inside <DEST>... path tokens.
  out = re.sub(r"<DEST>[^'\"\s]*", lambda m: m.group(0).replace("\\", "/"), out)
  return out


def _normalize_messages(
    messages: List[Dict[str, str]], dest_dir: Optional[Path]
) -> List[Tuple[str, str]]:
  return [
      (m["severity"], _normalize_message(m["message"], dest_dir))
      for m in messages
  ]


class ConformanceTestCase(unittest.TestCase):
  """Base class running each scenario across all configured implementations and diffing."""

  def run_list(
      self,
      zips: List[Path],
      load_mode: str = "file",
      severity: str = "info",
      filter_tags: Optional[List[str]] = None,
      filter_short_names: Optional[List[str]] = None,
      copy_load: str = "none",
      read_extra_files: bool = False,
      fuzzy_error_messages: bool = False,
  ) -> Dict[str, Any]:
    impls = configured_impls()
    cmd: Dict[str, Any] = {
        "op": "list",
        "zips": [str(z) for z in zips],
        "load_mode": load_mode,
        "severity": severity,
        "copy_load": copy_load,
        "read_extra_files": read_extra_files,
    }
    if filter_tags is not None:
      cmd["filter_tags"] = filter_tags
    if filter_short_names is not None:
      cmd["filter_short_names"] = filter_short_names

    results: Dict[str, Dict[str, Any]] = {}
    for impl in impls:
      results[impl] = get_client(impl).call(cmd)

    ref_impl = impls[0]
    ref = results[ref_impl]
    for cand_impl in impls[1:]:
      cand = results[cand_impl]
      self.assertEqual(
          ref["ok"],
          cand["ok"],
          f"list ok diverged: {ref_impl}={ref} vs {cand_impl}={cand}",
      )
      if not ref["ok"]:
        self.assertTrue(bool(ref.get("error")), f"{ref_impl} missing error field: {ref}")
        self.assertTrue(bool(cand.get("error")), f"{cand_impl} missing error field: {cand}")
      self.assertEqual(
          ref["has_errors"],
          cand["has_errors"],
          f"list has_errors diverged: {ref_impl}={ref} vs {cand_impl}={cand}",
      )
      self.assertEqual(
          ref.get("templates"),
          cand.get("templates"),
          f"list templates diverged between {ref_impl} and {cand_impl}",
      )
      ref_msgs = _normalize_messages(ref.get("messages", []), None)
      cand_msgs = _normalize_messages(cand.get("messages", []), None)
      if fuzzy_error_messages:
        self.assertEqual(
            [s for s, _ in ref_msgs],
            [s for s, _ in cand_msgs],
            f"list message severities diverged: {ref_msgs} vs {cand_msgs}",
        )
      else:
        self.assertEqual(
            ref_msgs,
            cand_msgs,
            f"list messages diverged between {ref_impl} and {cand_impl}",
        )
    return ref

  def run_process(
      self,
      zips: List[Path],
      template: str,
      predefined: Optional[Dict[str, str]] = None,
      args: Optional[Dict[str, str]] = None,
      load_mode: str = "file",
      dry_run: bool = False,
      overwrite: bool = False,
      severity: str = "verbose",
      fail_sdk_install: Optional[str] = None,
      filter_tags: Optional[List[str]] = None,
      filter_short_names: Optional[List[str]] = None,
      setup_dest: Optional[Any] = None,
      fuzzy_error_messages: bool = False,
  ) -> Tuple[Dict[str, Any], Dict[str, Tuple[bytes, bool]]]:
    impls = configured_impls()
    results: Dict[str, Tuple[Dict[str, Any], Dict[str, Tuple[bytes, bool]], Path]] = {}

    with tempfile.TemporaryDirectory(prefix="te-conf-") as tmp_root:
      for impl in impls:
        dest = Path(tmp_root) / impl.lower() / "out"
        if setup_dest is not None:
          setup_dest(dest)
        cmd: Dict[str, Any] = {
            "op": "process",
            "zips": [str(z) for z in zips],
            "load_mode": load_mode,
            "template": template,
            "dest": str(dest),
            "predefined": predefined or {},
            "args": args or {},
            "dry_run": dry_run,
            "overwrite": overwrite,
            "severity": severity,
        }
        if fail_sdk_install is not None:
          cmd["fail_sdk_install"] = fail_sdk_install
        if filter_tags is not None:
          cmd["filter_tags"] = filter_tags
        if filter_short_names is not None:
          cmd["filter_short_names"] = filter_short_names

        resp = get_client(impl).call(cmd)
        tree = snapshot_dir(dest)
        results[impl] = (resp, tree, dest)

      ref_impl = impls[0]
      ref_resp, ref_tree, ref_dest = results[ref_impl]
      for cand_impl in impls[1:]:
        cand_resp, cand_tree, cand_dest = results[cand_impl]
        self.assertEqual(
            ref_resp["ok"],
            cand_resp["ok"],
            f"process ok diverged: {ref_impl}={ref_resp} vs {cand_impl}={cand_resp}",
        )
        if not ref_resp["ok"]:
          self.assertTrue(bool(ref_resp.get("error")), f"{ref_impl} missing error field: {ref_resp}")
          self.assertTrue(bool(cand_resp.get("error")), f"{cand_impl} missing error field: {cand_resp}")
        self.assertEqual(
            ref_resp["has_errors"],
            cand_resp["has_errors"],
            f"process has_errors diverged: {ref_impl}={ref_resp} vs {cand_impl}={cand_resp}",
        )
        self.assertEqual(
            ref_resp.get("installed_sdk_packages"),
            cand_resp.get("installed_sdk_packages"),
            f"installed_sdk_packages diverged between {ref_impl} and {cand_impl}",
        )
        self.assertEqual(
            ref_tree,
            cand_tree,
            f"output directory tree diverged between {ref_impl} and {cand_impl}",
        )
        ref_msgs = _normalize_messages(ref_resp.get("messages", []), ref_dest)
        cand_msgs = _normalize_messages(cand_resp.get("messages", []), cand_dest)
        if fuzzy_error_messages:
          self.assertEqual(
              [s for s, _ in ref_msgs],
              [s for s, _ in cand_msgs],
              f"process message severities diverged: {ref_msgs} vs {cand_msgs}",
          )
        else:
          self.assertEqual(
              ref_msgs,
              cand_msgs,
              f"process messages diverged between {ref_impl} and {cand_impl}",
          )
      return ref_resp, ref_tree
