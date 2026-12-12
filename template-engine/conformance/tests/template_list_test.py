"""Conformance tests for template listing, zip loading, metadata parsing, and filtering."""

import json
import tempfile
import unittest
from pathlib import Path

from conformance_lib import ConformanceTestCase, create_zip


class TemplateListConformanceTest(ConformanceTestCase):

  def _make_zip(self, tmp: Path, name: str, files: dict) -> Path:
    return create_zip(tmp / name, files)

  def test_load_from_zip_file_and_stream_with_extra_files(self):
    defn = json.dumps({
        "name": "My Great Template",
        "short-name": "my-great-template",
        "tags": ["tagA", "tagB"],
        "arguments": [{"id": "arg1", "default-value": "default1"}],
        "dependencies": [{"sdk-package": "platforms;android-35"}],
    }).encode("utf-8")
    files = {
        "my-template/.template/template-definition.json": defn,
        "my-template/.template/icon.png": bytes([0x89, 0x50, 0x4E, 0x47, 0x00, 0xFF]),
        "my-template/src/MainActivity.kt": b"class MainActivity\n",
        "my-template/README.md": b"# Hello\n",
        "unrelated/misc.txt": b"ignored",
    }
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "t.zip", files)
      for mode in ("file", "stream"):
        for copy_load in ("none", "extra", "template", "all"):
          res = self.run_list(
              [z],
              load_mode=mode,
              severity="debug",
              copy_load=copy_load,
              read_extra_files=True,
          )
          self.assertTrue(res["ok"])
          self.assertFalse(res["has_errors"])
          self.assertEqual(len(res["templates"]), 1)
          t = res["templates"][0]
          self.assertEqual(t["name"], "My Great Template")
          self.assertEqual(t["short_name"], "my-great-template")
          self.assertEqual(t["tags"], ["tagA", "tagB"])
          self.assertEqual(t["schema_version"], "0.1")
          # FileBeforeDirectoryComparator: root README.md before src/MainActivity.kt
          self.assertEqual(t["files"], ["README.md", "src/MainActivity.kt"])
          self.assertEqual(t["extra_files"], [".template/icon.png"])
          self.assertEqual(t["extra_file_hex"][".template/icon.png"], "89504e4700ff")

  def test_multiple_templates_and_multiple_zips(self):
    t1 = json.dumps({"name": "Alpha", "short-name": "alpha", "tags": ["compose"]}).encode()
    t2 = json.dumps({"name": "Beta", "short-name": "beta", "tags": ["views"]}).encode()
    t3 = json.dumps({"name": "Gamma", "short-name": "gamma", "tags": ["compose", "wear"]}).encode()
    with tempfile.TemporaryDirectory() as tmp:
      z1 = self._make_zip(Path(tmp), "z1.zip", {
          "a/.template/template-definition.json": t1,
          "a/a.txt": b"a",
          "b/.template/template-definition.json": t2,
          "b/b.txt": b"b",
      })
      z2 = self._make_zip(Path(tmp), "z2.zip", {
          "g/.template/template-definition.json": t3,
          "g/g.txt": b"g",
      })
      res = self.run_list([z1, z2], severity="debug")
      self.assertEqual([t["short_name"] for t in res["templates"]], ["alpha", "beta", "gamma"])

      filtered = self.run_list([z1, z2], filter_tags=["compose"], severity="info")
      self.assertEqual([t["short_name"] for t in filtered["templates"]], ["alpha", "gamma"])

      by_name = self.run_list([z1, z2], filter_short_names=["beta"], severity="info")
      self.assertEqual([t["short_name"] for t in by_name["templates"]], ["beta"])

  def test_file_before_directory_ordering(self):
    defn = json.dumps({"name": "Order", "short-name": "order"}).encode()
    files = {
        "t/.template/template-definition.json": defn,
        "t/z_root.txt": b"1",
        "t/a_dir/b.txt": b"2",
        "t/a_dir/sub/c.txt": b"3",
        "t/a_root.txt": b"4",
        "t/b_dir/a.txt": b"5",
    }
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "order.zip", files)
      res = self.run_list([z])
      self.assertEqual(
          res["templates"][0]["files"],
          ["a_root.txt", "z_root.txt", "a_dir/b.txt", "a_dir/sub/c.txt", "b_dir/a.txt"],
      )

  def test_schema_versions(self):
    for ver, expected in [("0.1", "0.1"), ("0.1.0", "0.1.0"), ("0.2", "0.2"), ("1.2.3", "1.2.3")]:
      defn = json.dumps({"name": "V", "short-name": "v", "schema-version": ver}).encode()
      with tempfile.TemporaryDirectory() as tmp:
        z = self._make_zip(Path(tmp), "v.zip", {
            "v/.template/template-definition.json": defn,
            "v/f.txt": b"x",
        })
        res = self.run_list([z])
        self.assertFalse(res["has_errors"])
        self.assertEqual(res["templates"][0]["schema_version"], expected)

  def test_non_string_tag_and_unknown_transformation_warnings(self):
    defn = (
        '{\n'
        '  "name": "Warn Template",\n'
        '  "short-name": "warn-template",\n'
        '  "tags": ["valid", 123, true],\n'
        '  "transformations": [\n'
        '    {"unknown-op": {"foo": "bar"}}\n'
        '  ]\n'
        '}\n'
    ).encode("utf-8")
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "w.zip", {
          "w/.template/template-definition.json": defn,
          "w/f.txt": b"hi",
      })
      res = self.run_list([z], severity="warn")
      self.assertFalse(res["has_errors"])
      self.assertEqual(res["templates"][0]["tags"], ["valid"])
      self.assertTrue(any(m["severity"] == "WARN" for m in res["messages"]))

  def test_missing_mandatory_fields_records_error_and_skips_templates(self):
    bad = b'{\n  "name": "Missing Short Name"\n}\n'
    good = b'{\n  "name": "Good",\n  "short-name": "good"\n}\n'
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "mixed.zip", {
          "a_bad/.template/template-definition.json": bad,
          "a_bad/f.txt": b"x",
          "b_good/.template/template-definition.json": good,
          "b_good/f.txt": b"y",
      })
      res = self.run_list([z], severity="warn")
      self.assertTrue(res["has_errors"])
      # Note: once messageSink.hasErrors() is true from a_bad, b_good is also skipped in Kotlin!
      self.assertEqual(res["templates"], [])

  def test_malformed_json_reports_error(self):
    bad_json = b'{\n  "name": "Bad",\n}\n'
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "badjson.zip", {
          "bad/.template/template-definition.json": bad_json,
          "bad/f.txt": b"x",
      })
      res = self.run_list([z], severity="error", fuzzy_error_messages=True)
      self.assertTrue(res["has_errors"])

  def test_non_object_dependency_and_missing_sdk_package(self):
    defn = (
        '{\n'
        '  "name": "Bad Dep",\n'
        '  "short-name": "bad-dep",\n'
        '  "dependencies": [\n'
        '    "not-an-object",\n'
        '    {}\n'
        '  ]\n'
        '}\n'
    ).encode("utf-8")
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "baddep.zip", {
          "d/.template/template-definition.json": defn,
          "d/f.txt": b"x",
      })
      res = self.run_list([z], severity="warn")
      self.assertTrue(res["has_errors"])
      self.assertEqual(res["templates"], [])

  def test_empty_zip_file_returns_zero_templates(self):
    with tempfile.TemporaryDirectory() as tmp:
      empty_file = Path(tmp) / "empty.zip"
      empty_file.write_bytes(b"")
      for mode in ("file", "stream"):
        res = self.run_list([empty_file], load_mode=mode, severity="warn")
        self.assertTrue(res["ok"])
        self.assertFalse(res["has_errors"])
        self.assertEqual(res["templates"], [])

  def test_non_zip_file_returns_zero_templates(self):
    with tempfile.TemporaryDirectory() as tmp:
      not_zip = Path(tmp) / "not_a_zip.zip"
      not_zip.write_bytes(b"this is definitely not a zip archive\n")
      for mode in ("file", "stream"):
        res = self.run_list([not_zip], load_mode=mode, severity="warn")
        self.assertTrue(res["ok"])
        self.assertFalse(res["has_errors"])
        self.assertEqual(res["templates"], [])

  def test_truncated_zip_returns_error(self):
    defn = json.dumps({"name": "Trunc", "short-name": "trunc"}).encode()
    payload = bytes((i * 73 + 19) & 0xFF for i in range(4096))
    with tempfile.TemporaryDirectory() as tmp:
      full_zip = self._make_zip(Path(tmp), "full.zip", {
          "t/.template/template-definition.json": defn,
          "t/f.bin": payload,
      })
      raw = full_zip.read_bytes()
      trunc_zip = Path(tmp) / "trunc.zip"
      trunc_zip.write_bytes(raw[: len(raw) // 2])
      for mode in ("file", "stream"):
        res = self.run_list([trunc_zip], load_mode=mode, severity="error", fuzzy_error_messages=True)
        self.assertFalse(res["ok"])

  def test_zip_entry_with_dot_dot_segment_rejected(self):
    defn = json.dumps({"name": "Evil", "short-name": "evil"}).encode()
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "evil.zip", {
          "t/.template/template-definition.json": defn,
          "t/../escaped.txt": b"boom",
      })
      for mode in ("file", "stream"):
        res = self.run_list([z], load_mode=mode, severity="error", fuzzy_error_messages=True)
        self.assertFalse(res["ok"])

  def test_zip_entry_with_dot_segment_rejected(self):
    defn = json.dumps({"name": "Dot", "short-name": "dot"}).encode()
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "dot.zip", {
          "t/.template/template-definition.json": defn,
          "t/./file.txt": b"x",
      })
      for mode in ("file", "stream"):
        res = self.run_list([z], load_mode=mode, severity="error", fuzzy_error_messages=True)
        self.assertFalse(res["ok"])

  def test_zip_entry_with_backslashes_yields_zero_templates(self):
    defn = json.dumps({"name": "BS", "short-name": "bs"}).encode()
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "bs.zip", {
          r"t\.template\template-definition.json": defn,
          r"t\f.txt": b"x",
      })
      for mode in ("file", "stream"):
        res = self.run_list([z], load_mode=mode, severity="warn")
        self.assertTrue(res["ok"])
        self.assertFalse(res["has_errors"])
        self.assertEqual(res["templates"], [])

  def test_zip_entry_with_leading_slash_preserved(self):
    defn = json.dumps({"name": "Lead", "short-name": "lead"}).encode()
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "lead.zip", {
          "/t/.template/template-definition.json": defn,
          "/t/f.txt": b"x",
      })
      for mode in ("file", "stream"):
        res = self.run_list([z], load_mode=mode, severity="debug")
        self.assertTrue(res["ok"])
        self.assertFalse(res["has_errors"])
        self.assertEqual(len(res["templates"]), 1)
        self.assertEqual(res["templates"][0]["short_name"], "lead")
        self.assertEqual(res["templates"][0]["files"], ["f.txt"])

  def test_json_with_leading_utf8_bom(self):
    defn = b'\xef\xbb\xbf{"name": "BOM", "short-name": "bom"}\n'
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "bom.zip", {
          "t/.template/template-definition.json": defn,
          "t/f.txt": b"x",
      })
      res = self.run_list([z], severity="warn")
      self.assertFalse(res["has_errors"])
      self.assertEqual(res["templates"][0]["short_name"], "bom")

  def test_json_with_raw_tab_and_newline_in_strings(self):
    defn = b'{\n  "name": "Tab\tAnd\nNewline",\n  "short-name": "ctrl-str"\n}\n'
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "ctrl.zip", {
          "t/.template/template-definition.json": defn,
          "t/f.txt": b"x",
      })
      res = self.run_list([z], severity="warn")
      self.assertFalse(res["has_errors"])
      self.assertEqual(res["templates"][0]["name"], "Tab\tAnd\nNewline")

  def test_json_with_single_quote_and_escaped_newline(self):
    defn = b'{\n  "name": "It\\\'s\\\nFine",\n  "short-name": "esc-lenient"\n}\n'
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "esc.zip", {
          "t/.template/template-definition.json": defn,
          "t/f.txt": b"x",
      })
      res = self.run_list([z], severity="warn")
      self.assertFalse(res["has_errors"])
      self.assertEqual(res["templates"][0]["name"], "It's\nFine")

  def test_json_with_case_insensitive_literals(self):
    defn = (
        b'{\n'
        b'  "name": "CaseLit",\n'
        b'  "short-name": "case-lit",\n'
        b'  "tags": ["ok", TRUE, fAlSe, Null]\n'
        b'}\n'
    )
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "caselit.zip", {
          "t/.template/template-definition.json": defn,
          "t/f.txt": b"x",
      })
      res = self.run_list([z], severity="warn")
      self.assertFalse(res["has_errors"])
      self.assertEqual(res["templates"][0]["tags"], ["ok"])

  def test_json_with_trailing_content(self):
    for suffix in (b" xyz", b'{"extra": 1}'):
      defn = b'{"name": "Trail", "short-name": "trail"}' + suffix
      with tempfile.TemporaryDirectory() as tmp:
        z = self._make_zip(Path(tmp), "trail.zip", {
            "t/.template/template-definition.json": defn,
            "t/f.txt": b"x",
        })
        res = self.run_list([z], severity="warn")
        self.assertFalse(res["has_errors"])
        self.assertEqual(res["templates"][0]["short_name"], "trail")

  def test_json_with_leading_blank_lines_root_error_line_number(self):
    defn = b'\n\n\n{\n  "name": "Missing Short Name"\n}\n'
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "blanklines.zip", {
          "t/.template/template-definition.json": defn,
          "t/f.txt": b"x",
      })
      res = self.run_list([z], severity="error")
      self.assertTrue(res["has_errors"])
      self.assertTrue(any(":0:" in m["message"] for m in res["messages"]))

  def test_json_with_lone_surrogate_escape(self):
    defn = b'{"name": "Surrogate", "short-name": "surrogate", "comment": "\\ud800"}\n'
    with tempfile.TemporaryDirectory() as tmp:
      z = self._make_zip(Path(tmp), "surrogate.zip", {
          "t/.template/template-definition.json": defn,
          "t/f.txt": b"x",
      })
      res = self.run_list([z], severity="warn")
      self.assertFalse(res["has_errors"])
      self.assertEqual(res["templates"][0]["short_name"], "surrogate")


if __name__ == "__main__":
  unittest.main()
