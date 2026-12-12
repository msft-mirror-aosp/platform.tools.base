"""Conformance tests for DefaultTemplateEngine, DryRunTemplateEngine, storage, and dependencies."""

import json
import platform
import tempfile
import unittest
from pathlib import Path

from conformance_lib import ConformanceTestCase, create_zip


def _simple_template_zip(tmp: Path, files: dict, extra_meta: dict = None) -> Path:
  meta = {
      "name": "Template Name",
      "short-name": "template-name",
      "tags": ["tag1"],
  }
  if extra_meta:
    meta.update(extra_meta)
  all_files = {"tpl/.template/template-definition.json": json.dumps(meta).encode("utf-8")}
  for k, v in files.items():
    all_files[f"tpl/{k}"] = v
  return create_zip(tmp / "tpl.zip", all_files)


class EngineConformanceTest(ConformanceTestCase):

  def test_default_engine_copies_files_and_sets_gradlew_executable(self):
    binary_png = bytes([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0xFE, 0xFF])
    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {
          "gradlew": b"#!/bin/sh\necho hi\n",
          "sub/gradlew": b"#!/bin/sh\necho sub\n",
          "gradlew.bat": b"@echo off\r\n",
          "res/icon.png": binary_png,
          "README.md": b"Hello\n",
      })
      for mode in ("file", "stream"):
        resp, tree = self.run_process([z], "template-name", load_mode=mode, severity="verbose")
        self.assertTrue(resp["ok"])
        self.assertFalse(resp["has_errors"])
        self.assertEqual(tree["res/icon.png"][0], binary_png)
        self.assertEqual(tree["gradlew.bat"][0], b"@echo off\r\n")
        if platform.system() != "Windows":
          self.assertTrue(tree["gradlew"][1])
          self.assertTrue(tree["sub/gradlew"][1])
          self.assertFalse(tree["gradlew.bat"][1])
          self.assertFalse(tree["README.md"][1])

  def test_existing_empty_directory_succeeds_in_default_and_dry_run(self):
    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {"file1.txt": b"hello"})
      for dry_run in (False, True):
        resp, tree = self.run_process(
            [z],
            "template-name",
            dry_run=dry_run,
            overwrite=False,
            setup_dest=lambda d: d.mkdir(parents=True, exist_ok=True),
        )
        self.assertTrue(resp["ok"])
        self.assertFalse(resp["has_errors"])
        if dry_run:
          self.assertEqual(tree, {})
        else:
          self.assertEqual(tree["file1.txt"][0], b"hello")

  def test_existing_non_empty_directory_errors_without_overwrite(self):
    def setup_non_empty(dest: Path):
      dest.mkdir(parents=True, exist_ok=True)
      (dest / "existing.txt").write_bytes(b"keep me")

    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {"file1.txt": b"new"})
      for dry_run in (False, True):
        resp, tree = self.run_process(
            [z],
            "template-name",
            dry_run=dry_run,
            overwrite=False,
            setup_dest=setup_non_empty,
        )
        self.assertTrue(resp["ok"])
        self.assertTrue(resp["has_errors"])
        self.assertEqual(set(tree.keys()), {"existing.txt"})

  def test_overwrite_replaces_existing_file_and_dry_run_leaves_disk_untouched(self):
    def setup_existing(dest: Path):
      dest.mkdir(parents=True, exist_ok=True)
      (dest / "file1.txt").write_bytes(b"old content")

    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {
          "file1.txt": b"new content",
          "file2.txt": b"file2 content",
      })
      resp_dry, tree_dry = self.run_process(
          [z], "template-name", dry_run=True, overwrite=True, setup_dest=setup_existing
      )
      self.assertFalse(resp_dry["has_errors"])
      self.assertEqual(tree_dry["file1.txt"][0], b"old content")
      self.assertNotIn("file2.txt", tree_dry)

      resp_real, tree_real = self.run_process(
          [z], "template-name", dry_run=False, overwrite=True, setup_dest=setup_existing
      )
      self.assertFalse(resp_real["has_errors"])
      self.assertEqual(tree_real["file1.txt"][0], b"new content")
      self.assertEqual(tree_real["file2.txt"][0], b"file2 content")

  def test_destination_is_regular_file_errors_even_with_overwrite(self):
    def setup_file(dest: Path):
      dest.parent.mkdir(parents=True, exist_ok=True)
      dest.write_bytes(b"I am a file")

    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {"file1.txt": b"new"})
      for dry_run in (False, True):
        resp, _ = self.run_process(
            [z],
            "template-name",
            dry_run=dry_run,
            overwrite=True,
            setup_dest=setup_file,
        )
        self.assertTrue(resp["has_errors"])

  def test_schema_version_too_new_errors(self):
    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(
          Path(tmp), {"file1.txt": b"hello"}, extra_meta={"schema-version": "0.2"}
      )
      for dry_run in (False, True):
        resp, tree = self.run_process([z], "template-name", dry_run=dry_run)
        self.assertTrue(resp["has_errors"])
        self.assertEqual(tree, {})

  def test_dependencies_installed_with_interpolation_and_dry_run_skips(self):
    meta = {
        "arguments": [{"id": "compileSdk", "default-value": "35"}],
        "dependencies": [
            {"sdk-package": "platforms;android-${compileSdk}"},
            {"sdk-package": "build-tools;35.0.0"},
        ],
    }
    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {"a.txt": b"a"}, extra_meta=meta)
      resp, tree = self.run_process([z], "template-name", args={"compileSdk": "36"})
      self.assertFalse(resp["has_errors"])
      self.assertEqual(
          resp["installed_sdk_packages"],
          ["platforms;android-36", "build-tools;35.0.0"],
      )
      self.assertEqual(tree["a.txt"][0], b"a")

      # Dry run uses a no-op DependencyInstaller
      resp_dry, _ = self.run_process([z], "template-name", dry_run=True)
      self.assertFalse(resp_dry["has_errors"])
      self.assertEqual(resp_dry["installed_sdk_packages"], [])

  def test_dependency_install_failure_stops_processing(self):
    meta = {
        "dependencies": [
            {"sdk-package": "platforms;android-35"},
            {"sdk-package": "build-tools;35.0.0"},
        ],
    }
    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {"a.txt": b"a"}, extra_meta=meta)
      resp, tree = self.run_process(
          [z], "template-name", fail_sdk_install="platforms;android-35"
      )
      self.assertTrue(resp["has_errors"])
      self.assertEqual(tree, {})
      # Note: Kotlin forEach still visits second dependency before checking hasErrors after loop
      self.assertEqual(
          resp["installed_sdk_packages"],
          ["platforms;android-35", "build-tools;35.0.0"],
      )

  def test_predefined_explicit_and_default_value_expressions(self):
    meta = {
        "arguments": [
            {"id": "name", "default-value": "My Template Name"},
            {"id": "name2", "default-value": "${name.replace('a', 'b')}"},
        ],
        "transformations": [
            {
                "string-replace": {
                    "selector": {"glob": "/file1.txt"},
                    "from": "PLACEHOLDER",
                    "to": "${predef}|${name}|${name2}",
                }
            }
        ],
    }
    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {"file1.txt": b"PLACEHOLDER\n"}, extra_meta=meta)
      resp, tree = self.run_process(
          [z],
          "template-name",
          predefined={"predef": "PRE"},
          severity="debug",
      )
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["file1.txt"][0], b"PRE|My Template Name|My Templbte Nbme\n")

      # Explicit override of 'name' propagates into 'name2' default expression
      resp2, tree2 = self.run_process(
          [z],
          "template-name",
          predefined={"predef": "PRE"},
          args={"name": "alpha"},
          severity="verbose",
      )
      self.assertFalse(resp2["has_errors"])
      self.assertEqual(tree2["file1.txt"][0], b"PRE|alpha|blphb\n")

  def test_default_value_expression_error_stops_processing(self):
    meta = {
        "arguments": [
            {"id": "name", "default-value": "${unknown-var}"},
        ],
    }
    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {"file1.txt": b"hi"}, extra_meta=meta)
      resp, tree = self.run_process([z], "template-name", severity="info")
      self.assertTrue(resp["has_errors"])
      self.assertEqual(tree, {})

  def test_missing_template_short_name_errors(self):
    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {"file1.txt": b"hi"})
      resp, tree = self.run_process([z], "does-not-exist", severity="error", fuzzy_error_messages=True)
      self.assertFalse(resp["ok"])
      self.assertEqual(tree, {})

  def test_empty_arguments_and_no_transformations_succeeds(self):
    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {"a.txt": b"alpha", "sub/b.txt": b"beta"})
      resp, tree = self.run_process([z], "template-name", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["a.txt"][0], b"alpha")
      self.assertEqual(tree["sub/b.txt"][0], b"beta")

  def test_predefined_variables_overridden_by_explicit_args(self):
    meta = {
        "arguments": [{"id": "foo", "default-value": "from-default"}],
        "transformations": [{
            "string-replace": {
                "selector": {"glob": "out.txt"},
                "from": "VAL",
                "to": "${foo}",
            }
        }],
    }
    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {"out.txt": b"VAL"}, extra_meta=meta)
      resp, tree = self.run_process(
          [z],
          "template-name",
          predefined={"foo": "from-predef"},
          args={"foo": "from-explicit"},
          severity="info",
      )
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["out.txt"][0], b"from-explicit")

  def test_severity_filtering_error_warn_info_verbose_debug(self):
    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {"file1.txt": b"hello"})
      allowed = {
          "error": {"ERROR"},
          "warn": {"ERROR", "WARN"},
          "info": {"ERROR", "WARN", "INFO"},
          "verbose": {"ERROR", "WARN", "INFO", "VERBOSE"},
          "debug": {"ERROR", "WARN", "INFO", "VERBOSE", "DEBUG"},
      }
      counts = {}
      for sev in ("error", "warn", "info", "verbose", "debug"):
        resp, tree = self.run_process([z], "template-name", severity=sev)
        self.assertFalse(resp["has_errors"])
        self.assertEqual(tree["file1.txt"][0], b"hello")
        sevs = {m["severity"] for m in resp["messages"]}
        self.assertTrue(sevs.issubset(allowed[sev]), f"Unexpected severities {sevs} at {sev}")
        counts[sev] = len(resp["messages"])
      self.assertEqual(counts["error"], 0)
      self.assertEqual(counts["warn"], 0)
      self.assertGreater(counts["verbose"], counts["info"])
      self.assertGreaterEqual(counts["debug"], counts["verbose"])

  def test_multiple_dependencies_all_installed_in_order(self):
    meta = {
        "dependencies": [
            {"sdk-package": "platforms;android-34"},
            {"sdk-package": "platforms;android-35"},
            {"sdk-package": "extras;google;m2repository"},
        ],
    }
    with tempfile.TemporaryDirectory() as tmp:
      z = _simple_template_zip(Path(tmp), {"a.txt": b"a"}, extra_meta=meta)
      resp, _ = self.run_process([z], "template-name", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(
          resp["installed_sdk_packages"],
          ["platforms;android-34", "platforms;android-35", "extras;google;m2repository"],
      )

  def test_extra_files_not_written_to_destination(self):
    meta = {"name": "Template Name", "short-name": "template-name"}
    with tempfile.TemporaryDirectory() as tmp:
      z = create_zip(
          Path(tmp) / "extra.zip",
          {
              "tpl/.template/template-definition.json": json.dumps(meta).encode("utf-8"),
              "tpl/.template/preview.png": b"\x89PNG\r\n",
              "tpl/.template/notes.txt": b"internal notes",
              "tpl/app.txt": b"app content",
          },
      )
      resp, tree = self.run_process([z], "template-name", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(set(tree.keys()), {"app.txt"})


if __name__ == "__main__":
  unittest.main()
