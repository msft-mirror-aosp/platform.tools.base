"""Conformance tests for string-replace, rename-file, globs, and interpolation handlers."""

import json
import tempfile
import unittest
from pathlib import Path

from conformance_lib import ConformanceTestCase, create_zip


def _make_transform_zip(tmp: Path, files: dict, arguments: list, transformations: list) -> Path:
  meta = {
      "name": "Transform Test",
      "short-name": "transform-test",
      "arguments": arguments,
      "transformations": transformations,
  }
  all_files = {"tpl/.template/template-definition.json": json.dumps(meta).encode("utf-8")}
  for k, v in files.items():
    all_files[f"tpl/{k}"] = v
  return create_zip(tmp / "transform.zip", all_files)


class TransformationsConformanceTest(ConformanceTestCase):

  def test_string_replace_preserves_lf_crlf_and_trailing_newline(self):
    args = [{"id": "val", "default-value": "NEW"}]
    transforms = [{
        "string-replace": {
            "selector": {"glob": "*.txt"},
            "from": "OLD",
            "to": "${val}",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(
          Path(tmp),
          {
              "lf_trailing.txt": b"line1 OLD\nline2 OLD\n",
              "lf_no_trailing.txt": b"line1 OLD\nline2 OLD",
              "crlf_trailing.txt": b"line1 OLD\r\nline2 OLD\r\n",
              "crlf_no_trailing.txt": b"line1 OLD\r\nline2 OLD",
              "unchanged.txt": b"nothing here\r\n",
          },
          args,
          transforms,
      )
      resp, tree = self.run_process([z], "transform-test", severity="verbose")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["lf_trailing.txt"][0], b"line1 NEW\nline2 NEW\n")
      self.assertEqual(tree["lf_no_trailing.txt"][0], b"line1 NEW\nline2 NEW")
      self.assertEqual(tree["crlf_trailing.txt"][0], b"line1 NEW\r\nline2 NEW\r\n")
      self.assertEqual(tree["crlf_no_trailing.txt"][0], b"line1 NEW\r\nline2 NEW")
      self.assertEqual(tree["unchanged.txt"][0], b"nothing here\r\n")

  def test_string_replace_multiline_from_and_to(self):
    args = [{"id": "body", "default-value": "lineA\nlineB"}]
    transforms = [
        {
            "string-replace": {
                "selector": {"glob": "a.txt"},
                "from": "start\nmiddle\nend",
                "to": "REPLACED",
            }
        },
        {
            "string-replace": {
                "selector": {"glob": "b.txt"},
                "from": "TOKEN",
                "to": "${body}",
            }
        },
    ]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(
          Path(tmp),
          {
              "a.txt": b"before\nstart\nmiddle\nend\nafter\n",
              "b.txt": b"x TOKEN y\n",
          },
          args,
          transforms,
      )
      resp, tree = self.run_process([z], "transform-test", severity="verbose")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["a.txt"][0], b"before\nREPLACED\nafter\n")
      self.assertEqual(tree["b.txt"][0], b"x lineA\nlineB y\n")

  def test_string_replace_on_binary_file_with_no_match_preserves_bytes(self):
    raw_bin = bytes([0xFF, 0xFE, 0x00, 0x80, 0x81, 0x82, 0x41, 0x42])
    transforms = [{
        "string-replace": {
            "selector": {"glob": "*"},
            "from": "NON_EXISTENT_NEEDLE",
            "to": "REPL",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"asset.bin": raw_bin}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="verbose")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["asset.bin"][0], raw_bin)

  def test_rename_file_and_chained_transformations(self):
    args = [{"id": "pkg", "default-value": "com.acme.demo"}]
    transforms = [
        {
            "rename-file": {
                "selector": {"glob": "app/src/main/java/com/example/template/*.kt"},
                "source-path": "com/example/template",
                "target-path": "${pkg.replace('.', '/')}",
            }
        },
        {
            "string-replace": {
                "selector": {"glob": "app/src/main/java/com/acme/demo/*.kt"},
                "from": "com.example.template",
                "to": "${pkg}",
            }
        },
    ]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(
          Path(tmp),
          {"app/src/main/java/com/example/template/Main.kt": b"package com.example.template\n"},
          args,
          transforms,
      )
      resp, tree = self.run_process([z], "transform-test", severity="verbose")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(
          tree["app/src/main/java/com/acme/demo/Main.kt"][0],
          b"package com.acme.demo\n",
      )

  def test_glob_selectors_braces_negated_class_and_double_star(self):
    transforms = [
        {
            "string-replace": {
                "selector": {"glob": "*.{kt,java}"},
                "from": "X",
                "to": "Y",
            }
        },
        {
            "string-replace": {
                "selector": {"glob": "a/**/b/[^0-9].txt"},
                "from": "1",
                "to": "2",
            }
        },
    ]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(
          Path(tmp),
          {
              "Main.kt": b"X",
              "Util.java": b"X",
              "Notes.md": b"X",
              "a/b/c.txt": b"1",
              "a/x/y/b/z.txt": b"1",
              "a/b/5.txt": b"1",
          },
          [],
          transforms,
      )
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["Main.kt"][0], b"Y")
      self.assertEqual(tree["Util.java"][0], b"Y")
      self.assertEqual(tree["Notes.md"][0], b"X")
      self.assertEqual(tree["a/b/c.txt"][0], b"2")
      self.assertEqual(tree["a/x/y/b/z.txt"][0], b"2")
      self.assertEqual(tree["a/b/5.txt"][0], b"1")

  def test_all_seven_interpolation_method_handlers(self):
    args = [
        {"id": "appName", "default-value": "My Cool ADT App"},
        {"id": "pkgRaw", "default-value": "com.class.123-app.in"},
        {"id": "propRaw", "default-value": "  a=b:c#d!e\\f\t\n\u00e9"},
    ]
    transforms = [
        {
            "string-replace": {
                "selector": {"glob": "out.txt"},
                "from": "REPLACE",
                "to": "${appName.replace('Cool', 'Fast')}",
            }
        },
        {
            "string-replace": {
                "selector": {"glob": "out.txt"},
                "from": "LOWER",
                "to": "${appName.toLower()}",
            }
        },
        {
            "string-replace": {
                "selector": {"glob": "out.txt"},
                "from": "ANDROID_PKG",
                "to": "${appName.toAndroidPackageSegment()}",
            }
        },
        {
            "string-replace": {
                "selector": {"glob": "out.txt"},
                "from": "JAVA_CLASS",
                "to": "${appName.toJavaClassName()}",
            }
        },
        {
            "string-replace": {
                "selector": {"glob": "out.txt"},
                "from": "JAVA_PKG",
                "to": "${appName.toJavaPackageSegment()}",
            }
        },
        {
            "string-replace": {
                "selector": {"glob": "out.txt"},
                "from": "JAVA_PROP",
                "to": "${propRaw.toJavaPropertyValue()}",
            }
        },
        {
            "string-replace": {
                "selector": {"glob": "out.txt"},
                "from": "KT_IDENT",
                "to": "${pkgRaw.toKotlinIdentifier()}",
            }
        },
    ]
    content = (
        "REPLACE\n"
        "LOWER\n"
        "ANDROID_PKG\n"
        "JAVA_CLASS\n"
        "JAVA_PKG\n"
        "JAVA_PROP\n"
        "KT_IDENT\n"
    ).encode("utf-8")
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"out.txt": content}, args, transforms)
      resp, tree = self.run_process([z], "transform-test", severity="verbose")
      self.assertFalse(resp["has_errors"])
      lines = tree["out.txt"][0].decode("utf-8").splitlines()
      self.assertEqual(lines[0], "My Fast ADT App")
      self.assertEqual(lines[1], "my cool adt app")
      self.assertEqual(lines[3], "MyCoolADTApp")
      self.assertEqual(lines[6], "com.`class`.123-app.`in`")

  def test_unknown_interpolation_method_produces_exact_error(self):
    args = [{"id": "name", "default-value": "My Template Name"}]
    transforms = [{
        "string-replace": {
            "selector": {"glob": "/file1.txt"},
            "from": "My Template Name",
            "to": "${name.replace2('a','b')}",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"file1.txt": b"test-My Template Name--test"}, args, transforms)
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertTrue(resp["has_errors"])
      self.assertEqual(tree, {})
      self.assertTrue(any("Unknown method 'replace2'" in m["message"] for m in resp["messages"]))

  def test_string_replace_single_occurrence(self):
    transforms = [{
        "string-replace": {"selector": {"glob": "*.txt"}, "from": "world", "to": "android"}
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"a.txt": b"hello world\n"}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="verbose")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["a.txt"][0], b"hello android\n")

  def test_string_replace_multiple_occurrences_same_line(self):
    transforms = [{
        "string-replace": {"selector": {"glob": "*.txt"}, "from": "foo", "to": "bar"}
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"a.txt": b"foo + foo = foo\n"}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="verbose")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["a.txt"][0], b"bar + bar = bar\n")

  def test_string_replace_multiple_occurrences_across_lines(self):
    transforms = [{
        "string-replace": {"selector": {"glob": "*.txt"}, "from": "X", "to": "YY"}
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"a.txt": b"X\nmid\nX X\n"}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="verbose")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["a.txt"][0], b"YY\nmid\nYY YY\n")

  def test_string_replace_no_match_leaves_file_unchanged(self):
    transforms = [{
        "string-replace": {"selector": {"glob": "*.txt"}, "from": "ABSENT", "to": "NEW"}
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"a.txt": b"unchanged content\n"}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="verbose")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["a.txt"][0], b"unchanged content\n")

  def test_string_replace_empty_replacement_deletes_match(self):
    transforms = [{
        "string-replace": {"selector": {"glob": "*.txt"}, "from": "REMOVE_ME", "to": ""}
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"a.txt": b"aREMOVE_MEbREMOVE_MEc\n"}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="verbose")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["a.txt"][0], b"abc\n")

  def test_string_replace_selector_excludes_non_matching_files(self):
    transforms = [{
        "string-replace": {"selector": {"glob": "src/*.kt"}, "from": "OLD", "to": "NEW"}
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(
          Path(tmp),
          {"src/A.kt": b"OLD", "src/sub/B.kt": b"OLD", "other/C.kt": b"OLD"},
          [],
          transforms,
      )
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["src/A.kt"][0], b"NEW")
      self.assertEqual(tree["src/sub/B.kt"][0], b"OLD")
      self.assertEqual(tree["other/C.kt"][0], b"OLD")

  def test_string_replace_overlapping_pattern_non_overlapping_replace(self):
    transforms = [{
        "string-replace": {"selector": {"glob": "*.txt"}, "from": "aa", "to": "b"}
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"a.txt": b"aaaaa"}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["a.txt"][0], b"bba")

  def test_string_replace_regex_metacharacters_in_from_and_to(self):
    transforms = [{
        "string-replace": {
            "selector": {"glob": "*.txt"},
            "from": ".*([a-z]+)\\$1",
            "to": "\\\\$0+^?",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"a.txt": b"prefix .*([a-z]+)\\$1 suffix"}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["a.txt"][0], b"prefix \\\\$0+^? suffix")

  def test_string_replace_unicode_content_and_replacement(self):
    args = [{"id": "greet", "default-value": "こんにちは 🌍"}]
    transforms = [{
        "string-replace": {"selector": {"glob": "*.txt"}, "from": "PLACEHOLDER", "to": "${greet}"}
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(
          Path(tmp), {"u.txt": "αβγ PLACEHOLDER ω\n".encode("utf-8")}, args, transforms
      )
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["u.txt"][0], "αβγ こんにちは 🌍 ω\n".encode("utf-8"))

  def test_string_replace_sequential_transforms_see_previous_output(self):
    transforms = [
        {"string-replace": {"selector": {"glob": "*.txt"}, "from": "STEP1", "to": "STEP2"}},
        {"string-replace": {"selector": {"glob": "*.txt"}, "from": "STEP2", "to": "FINAL"}},
    ]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"a.txt": b"STEP1"}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["a.txt"][0], b"FINAL")

  def test_string_replace_with_bare_dollar_in_to(self):
    transforms = [{
        "string-replace": {"selector": {"glob": "*.txt"}, "from": "PRICE", "to": "$100"}
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"a.txt": b"PRICE"}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["a.txt"][0], b"$100")

  def test_string_replace_with_chained_interpolation_methods(self):
    args = [{"id": "name", "default-value": "My Cool App"}]
    transforms = [{
        "string-replace": {
            "selector": {"glob": "*.txt"},
            "from": "ID",
            "to": "${name.toLower().replace(' ', '_')}",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"a.txt": b"ID"}, args, transforms)
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["a.txt"][0], b"my_cool_app")

  def test_string_replace_missing_variable_errors(self):
    transforms = [{
        "string-replace": {"selector": {"glob": "*.txt"}, "from": "X", "to": "${no_such_var}"}
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"a.txt": b"X"}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="error")
      self.assertTrue(resp["has_errors"])
      self.assertEqual(tree, {})

  def test_string_replace_wrong_method_arity_errors(self):
    args = [{"id": "name", "default-value": "hello"}]
    transforms = [{
        "string-replace": {
            "selector": {"glob": "*.txt"},
            "from": "X",
            "to": "${name.replace('only_one_arg')}",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"a.txt": b"X"}, args, transforms)
      resp, tree = self.run_process([z], "transform-test", severity="error")
      self.assertTrue(resp["has_errors"])
      self.assertEqual(tree, {})

  def test_rename_file_root_file_simple_rename(self):
    transforms = [{
        "rename-file": {
            "selector": {"glob": "/old.txt"},
            "source-path": "old.txt",
            "target-path": "new.txt",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"old.txt": b"content"}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="verbose")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(set(tree.keys()), {"new.txt"})
      self.assertEqual(tree["new.txt"][0], b"content")

  def test_rename_file_nested_directory_prefix_replacement(self):
    transforms = [{
        "rename-file": {
            "selector": {"glob": "src/old/**"},
            "source-path": "src/old",
            "target-path": "src/new/nested",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(
          Path(tmp),
          {"src/old/a.kt": b"a", "src/old/sub/b.kt": b"b", "src/keep/c.kt": b"c"},
          [],
          transforms,
      )
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(
          set(tree.keys()),
          {"src/new/nested/a.kt", "src/new/nested/sub/b.kt", "src/keep/c.kt"},
      )

  def test_rename_file_no_source_path_match_leaves_path_unchanged(self):
    transforms = [{
        "rename-file": {
            "selector": {"glob": "*.txt"},
            "source-path": "nonexistent/segment",
            "target-path": "other",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"keep.txt": b"ok"}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(set(tree.keys()), {"keep.txt"})

  def test_rename_file_preserves_binary_content(self):
    raw = bytes(range(256))
    transforms = [{
        "rename-file": {
            "selector": {"glob": "bin/*.dat"},
            "source-path": "bin",
            "target-path": "assets",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"bin/data.dat": raw}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["assets/data.dat"][0], raw)

  def test_rename_file_multiple_files_same_directory(self):
    transforms = [{
        "rename-file": {
            "selector": {"glob": "pkg/*.kt"},
            "source-path": "pkg",
            "target-path": "com/example/pkg",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(
          Path(tmp), {"pkg/One.kt": b"1", "pkg/Two.kt": b"2"}, [], transforms
      )
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["com/example/pkg/One.kt"][0], b"1")
      self.assertEqual(tree["com/example/pkg/Two.kt"][0], b"2")

  def test_rename_file_with_interpolated_target_path(self):
    args = [
        {"id": "dstDir", "default-value": "renamed"},
    ]
    transforms = [{
        "rename-file": {
            "selector": {"glob": "**/*.txt"},
            "source-path": "orig",
            "target-path": "${dstDir}",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"orig/a.txt": b"hi"}, args, transforms)
      resp, tree = self.run_process([z], "transform-test", severity="info")
      self.assertFalse(resp["has_errors"])
      self.assertEqual(tree["renamed/a.txt"][0], b"hi")

  def test_rename_file_invalid_interpolation_errors(self):
    transforms = [{
        "rename-file": {
            "selector": {"glob": "a.txt"},
            "source-path": "a.txt",
            "target-path": "${missing_var}",
        }
    }]
    with tempfile.TemporaryDirectory() as tmp:
      z = _make_transform_zip(Path(tmp), {"a.txt": b"hi"}, [], transforms)
      resp, tree = self.run_process([z], "transform-test", severity="error")
      self.assertTrue(resp["has_errors"])
      self.assertEqual(tree, {})

  def test_malformed_glob_patterns_rejected(self):
    bad_globs = ["[]", "[]a]", "[[:alpha:]]", r"\{", r"\{a,b\}", "[a", "{a,b", "a}b", "[z-a]"]
    for pattern in bad_globs:
      transforms = [{
          "string-replace": {"selector": {"glob": pattern}, "from": "A", "to": "B"}
      }]
      with tempfile.TemporaryDirectory() as tmp:
        z = _make_transform_zip(Path(tmp), {"a.txt": b"A"}, [], transforms)
        resp, tree = self.run_process(
            [z], "transform-test", severity="error", fuzzy_error_messages=True
        )
        self.assertTrue(resp["has_errors"], f"Expected glob error for pattern {pattern!r}")
        self.assertEqual(tree, {})

  def test_glob_table_driven_conformance(self):
    """Covers a broad matrix of gitignore-style glob patterns end-to-end against both engines."""
    sample_paths = [
        "Main.kt",
        "Main.java",
        "file1.txt",
        "file12.txt",
        "src/Main.kt",
        "src/sub/Deep.kt",
        "app/src/Main.kt",
        "a/b/c.txt",
        "a/x/y/b/c.txt",
        "build/out.txt",
        "build/sub/out.txt",
        "mybuild/out.txt",
        "special+file(1).txt",
    ]
    patterns = [
        ("*.kt", {"Main.kt", "src/Main.kt", "src/sub/Deep.kt", "app/src/Main.kt"}),
        ("/*.kt", {"Main.kt"}),
        ("src/*.kt", {"src/Main.kt"}),
        ("src/**/*.kt", {"src/Main.kt", "src/sub/Deep.kt"}),
        ("**/src/*.kt", {"src/Main.kt", "app/src/Main.kt"}),
        ("a/**/b/*.txt", {"a/b/c.txt", "a/x/y/b/c.txt"}),
        ("build/**", {"build/out.txt", "build/sub/out.txt"}),
        ("file?.txt", {"file1.txt"}),
        ("file[0-9].txt", {"file1.txt"}),
        ("file[^0-9].txt", set()),
        ("*.{kt,java}", {"Main.kt", "Main.java", "src/Main.kt", "src/sub/Deep.kt", "app/src/Main.kt"}),
        ("{src,app}/**/*.kt", {"src/Main.kt", "src/sub/Deep.kt", "app/src/Main.kt"}),
        ("special+file(1).txt", {"special+file(1).txt"}),
        ("**", set(sample_paths)),
        ("  *.java  ", {"Main.java"}),
    ]
    files = {p: b"TAG" for p in sample_paths}
    with tempfile.TemporaryDirectory() as tmp:
      for idx, (pat, expected_matches) in enumerate(patterns):
        transforms = [{
            "string-replace": {
                "selector": {"glob": pat},
                "from": "TAG",
                "to": f"HIT_{idx}",
            }
        }]
        z = _make_transform_zip(Path(tmp), files, [], transforms)
        resp, tree = self.run_process([z], "transform-test", severity="info")
        self.assertFalse(resp["has_errors"], f"Unexpected error for pattern {pat!r}")
        self.assertEqual(set(tree.keys()), set(sample_paths))
        expected_hit = f"HIT_{idx}".encode("utf-8")
        for p in sample_paths:
          expected_bytes = expected_hit if p in expected_matches else b"TAG"
          self.assertEqual(
              tree[p][0],
              expected_bytes,
              f"Pattern {pat!r} mismatch on {p!r}: got {tree[p][0]!r}, expected {expected_bytes!r}",
          )


if __name__ == "__main__":
  unittest.main()
