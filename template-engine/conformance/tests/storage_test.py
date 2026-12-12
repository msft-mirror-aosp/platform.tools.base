"""Conformance tests for DefaultFileStorage, DryRunFileStorage, and path safety."""

import json
import platform
import tempfile
import unittest
from pathlib import Path

from conformance_lib import ConformanceTestCase, create_zip


def _make_storage_zip(tmp: Path, files: dict, arguments: list = None, transformations: list = None) -> Path:
  meta = {
      "name": "Storage Test",
      "short-name": "storage-test",
  }
  if arguments:
    meta["arguments"] = arguments
  if transformations:
    meta["transformations"] = transformations
  all_files = {"tpl/.template/template-definition.json": json.dumps(meta).encode("utf-8")}
  for k, v in files.items():
    all_files[f"tpl/{k}"] = v
  return create_zip(tmp / "storage.zip", all_files)


class StorageConformanceTest(ConformanceTestCase):

  def test_save_to_non_existent_directory_creates_directory_and_files(self):
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_storage_zip(Path(tmp), {"hello.txt": b"hello world\n"})
      resp, tree = self.run_process([z], "storage-test", severity="verbose")
      self.assertTrue(resp["ok"])
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["hello.txt"][0], b"hello world\n")

  def test_save_to_nested_subdirectories_creates_parents(self):
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_storage_zip(
          Path(tmp),
          {
              "a/b/c/deep.txt": b"deep",
              "a/shallow.txt": b"shallow",
              "root.txt": b"root",
          },
      )
      resp, tree = self.run_process([z], "storage-test", severity="verbose")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["a/b/c/deep.txt"][0], b"deep")
      self.assertEqual(tree["a/shallow.txt"][0], b"shallow")
      self.assertEqual(tree["root.txt"][0], b"root")

  def test_save_to_existing_empty_directory_succeeds(self):
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_storage_zip(Path(tmp), {"f.txt": b"data"})
      resp, tree = self.run_process(
          [z],
          "storage-test",
          overwrite=False,
          setup_dest=lambda d: d.mkdir(parents=True, exist_ok=True),
      )
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["f.txt"][0], b"data")

  def test_save_to_existing_non_empty_directory_fails_without_overwrite(self):
    def setup(dest: Path):
      dest.mkdir(parents=True, exist_ok=True)
      (dest / "preexisting.txt").write_bytes(b"keep")

    with tempfile.TemporaryDirectory() as tmp:
      z = _make_storage_zip(Path(tmp), {"f.txt": b"new"})
      resp, tree = self.run_process([z], "storage-test", overwrite=False, setup_dest=setup)
      self.assertTrue(resp["has_errors"])
      self.assertEqual(set(tree.keys()), {"preexisting.txt"})
      self.assertEqual(tree["preexisting.txt"][0], b"keep")

  def test_save_to_existing_non_empty_directory_succeeds_with_overwrite(self):
    def setup(dest: Path):
      dest.mkdir(parents=True, exist_ok=True)
      (dest / "other.txt").write_bytes(b"other")

    with tempfile.TemporaryDirectory() as tmp:
      z = _make_storage_zip(Path(tmp), {"f.txt": b"new"})
      resp, tree = self.run_process([z], "storage-test", overwrite=True, setup_dest=setup)
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["other.txt"][0], b"other")
      self.assertEqual(tree["f.txt"][0], b"new")

  def test_save_overwrites_existing_file_content_and_logs_info(self):
    def setup(dest: Path):
      dest.mkdir(parents=True, exist_ok=True)
      (dest / "dup.txt").write_bytes(b"old")

    with tempfile.TemporaryDirectory() as tmp:
      z = _make_storage_zip(Path(tmp), {"dup.txt": b"updated"})
      resp, tree = self.run_process(
          [z], "storage-test", overwrite=True, severity="info", setup_dest=setup
      )
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["dup.txt"][0], b"updated")
      self.assertTrue(any("Overwriting existing file" in m["message"] for m in resp["messages"]))

  def test_save_to_regular_file_destination_fails_even_with_overwrite(self):
    def setup(dest: Path):
      dest.parent.mkdir(parents=True, exist_ok=True)
      dest.write_bytes(b"not a dir")

    with tempfile.TemporaryDirectory() as tmp:
      z = _make_storage_zip(Path(tmp), {"f.txt": b"x"})
      resp, _ = self.run_process([z], "storage-test", overwrite=True, setup_dest=setup)
      self.assertTrue(resp["has_errors"])

  def test_gradlew_and_nested_gradlew_executable_bit_set_on_unix(self):
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_storage_zip(
          Path(tmp),
          {
              "gradlew": b"#!/bin/sh\n",
              "nested/dir/gradlew": b"#!/bin/sh\n",
              "gradlew_other": b"#!/bin/sh\n",
              "plain.txt": b"hi\n",
          },
      )
      resp, tree = self.run_process([z], "storage-test", severity="verbose")
      self.assertFalse(resp["has_errors"])
      if platform.system() != "Windows":
        self.assertTrue(tree["gradlew"][1])
        self.assertTrue(tree["nested/dir/gradlew"][1])
        self.assertFalse(tree["gradlew_other"][1])
        self.assertFalse(tree["plain.txt"][1])

  def test_dry_run_never_creates_or_modifies_files(self):
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_storage_zip(Path(tmp), {"a/b.txt": b"hello", "gradlew": b"#!/bin/sh\n"})
      resp, tree = self.run_process([z], "storage-test", dry_run=True, severity="verbose")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree, {})

  def test_dry_run_reports_overwrite_info_for_existing_files(self):
    def setup(dest: Path):
      dest.mkdir(parents=True, exist_ok=True)
      (dest / "dup.txt").write_bytes(b"old")

    with tempfile.TemporaryDirectory() as tmp:
      z = _make_storage_zip(Path(tmp), {"dup.txt": b"new", "fresh.txt": b"fresh"})
      resp, tree = self.run_process(
          [z], "storage-test", dry_run=True, overwrite=True, severity="info", setup_dest=setup
      )
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["dup.txt"][0], b"old")
      self.assertNotIn("fresh.txt", tree)
      self.assertTrue(
          any("DryRun: Would overwrite existing file" in m["message"] for m in resp["messages"])
      )

  def test_rename_file_dot_dot_traversal_rejected(self):
    for bad_target in ("../escaped.txt", "x/../y/one.txt"):
      transforms = [{
          "rename-file": {
              "selector": {"glob": "file.txt"},
              "source-path": "file.txt",
              "target-path": bad_target,
          }
      }]
      with tempfile.TemporaryDirectory() as tmp:
        z = _make_storage_zip(Path(tmp), {"file.txt": b"secret"}, transformations=transforms)
        for dry_run in (False, True):
          resp, tree = self.run_process(
              [z],
              "storage-test",
              dry_run=dry_run,
              severity="error",
          )
          self.assertTrue(resp["has_errors"], f"Expected error for target-path={bad_target!r}")
          self.assertEqual(tree, {})

  def test_rename_file_argument_dot_dot_traversal_rejected(self):
    args = [{"id": "subdir", "default-value": "safe"}]
    transforms = [{
        "rename-file": {
            "selector": {"glob": "dir/file.txt"},
            "source-path": "dir",
            "target-path": "${subdir}",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_storage_zip(
          Path(tmp), {"dir/file.txt": b"data"}, arguments=args, transformations=transforms
      )
      resp, tree = self.run_process(
          [z],
          "storage-test",
          args={"subdir": "../escaped"},
          severity="error",
      )
      self.assertTrue(resp["has_errors"])
      self.assertEqual(tree, {})


if __name__ == "__main__":
  unittest.main()
