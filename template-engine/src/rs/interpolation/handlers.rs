/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

//! Built-in string interpolation method handlers matching `impl/methodhandlers/*.kt`.

/// A string interpolation method handler.
pub trait MethodHandler: Sync {
    /// Method name as used in interpolation expressions.
    fn name(&self) -> &'static str;

    /// Number of arguments expected by this method.
    fn arg_count(&self) -> usize;

    /// Evaluates the method on `target` with already-evaluated `args`.
    fn evaluate(&self, target: &str, args: &[String]) -> String;
}

struct ReplaceHandler;
impl MethodHandler for ReplaceHandler {
    fn name(&self) -> &'static str {
        "replace"
    }
    fn arg_count(&self) -> usize {
        2
    }
    fn evaluate(&self, target: &str, args: &[String]) -> String {
        target.replace(&args[0], &args[1])
    }
}

struct ToLowerHandler;
impl MethodHandler for ToLowerHandler {
    fn name(&self) -> &'static str {
        "toLower"
    }
    fn arg_count(&self) -> usize {
        0
    }
    fn evaluate(&self, target: &str, _args: &[String]) -> String {
        target.to_lowercase()
    }
}

struct ToAndroidPackageSegmentHandler;
impl MethodHandler for ToAndroidPackageSegmentHandler {
    fn name(&self) -> &'static str {
        "toAndroidPackageSegment"
    }
    fn arg_count(&self) -> usize {
        0
    }
    fn evaluate(&self, target: &str, _args: &[String]) -> String {
        string_to_java_package_segment(target)
    }
}

struct ToJavaPackageSegmentHandler;
impl MethodHandler for ToJavaPackageSegmentHandler {
    fn name(&self) -> &'static str {
        "toJavaPackageSegment"
    }
    fn arg_count(&self) -> usize {
        0
    }
    fn evaluate(&self, target: &str, _args: &[String]) -> String {
        string_to_java_package_segment(target)
    }
}

struct ToJavaClassNameHandler;
impl MethodHandler for ToJavaClassNameHandler {
    fn name(&self) -> &'static str {
        "toJavaClassName"
    }
    fn arg_count(&self) -> usize {
        0
    }
    fn evaluate(&self, target: &str, _args: &[String]) -> String {
        string_to_java_class_name(target)
    }
}

struct ToJavaPropertyValueHandler;
impl MethodHandler for ToJavaPropertyValueHandler {
    fn name(&self) -> &'static str {
        "toJavaPropertyValue"
    }
    fn arg_count(&self) -> usize {
        0
    }
    fn evaluate(&self, target: &str, _args: &[String]) -> String {
        escape_java_property_value(target)
    }
}

struct ToKotlinIdentifierHandler;
impl MethodHandler for ToKotlinIdentifierHandler {
    fn name(&self) -> &'static str {
        "toKotlinIdentifier"
    }
    fn arg_count(&self) -> usize {
        0
    }
    fn evaluate(&self, target: &str, _args: &[String]) -> String {
        string_to_kotlin_identifier(target)
    }
}

static REPLACE: ReplaceHandler = ReplaceHandler;
static TO_LOWER: ToLowerHandler = ToLowerHandler;
static TO_ANDROID_PACKAGE_SEGMENT: ToAndroidPackageSegmentHandler = ToAndroidPackageSegmentHandler;
static TO_JAVA_PACKAGE_SEGMENT: ToJavaPackageSegmentHandler = ToJavaPackageSegmentHandler;
static TO_JAVA_CLASS_NAME: ToJavaClassNameHandler = ToJavaClassNameHandler;
static TO_JAVA_PROPERTY_VALUE: ToJavaPropertyValueHandler = ToJavaPropertyValueHandler;
static TO_KOTLIN_IDENTIFIER: ToKotlinIdentifierHandler = ToKotlinIdentifierHandler;

/// Looks up a built-in [`MethodHandler`] by name.
pub fn find_method_handler(name: &str) -> Option<&'static dyn MethodHandler> {
    match name {
        "replace" => Some(&REPLACE),
        "toLower" => Some(&TO_LOWER),
        "toAndroidPackageSegment" => Some(&TO_ANDROID_PACKAGE_SEGMENT),
        "toJavaPackageSegment" => Some(&TO_JAVA_PACKAGE_SEGMENT),
        "toJavaClassName" => Some(&TO_JAVA_CLASS_NAME),
        "toJavaPropertyValue" => Some(&TO_JAVA_PROPERTY_VALUE),
        "toKotlinIdentifier" => Some(&TO_KOTLIN_IDENTIFIER),
        _ => None,
    }
}

/// Converts a string to a valid Java/Android package segment (`[0-9a-z_]`),
/// matching `ToJavaPackageSegment.stringToJavaPackageSegment`.
pub fn string_to_java_package_segment(value: &str) -> String {
    value
        .to_lowercase()
        .replace('-', "_")
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '_')
        .collect()
}

/// Converts a string to a valid Java class name (PascalCase),
/// matching `ToJavaClassName.stringToJavaClassName`.
pub fn string_to_java_class_name(value: &str) -> String {
    let mut result = String::new();
    for part in value.split(|c: char| !c.is_ascii_alphanumeric()) {
        if part.is_empty() {
            continue;
        }
        let mut chars = part.chars();
        if let Some(first) = chars.next() {
            result.push(first.to_ascii_uppercase());
            result.push_str(chars.as_str());
        }
    }
    if result.starts_with(|c: char| c.is_ascii_digit()) {
        result.insert(0, '_');
    }
    result
}

/// Escapes a string for writing to a Java `.properties` file as a value,
/// matching `java.util.Properties.store` (`saveConvert(val, escapeSpace=false, escapeUnicode=true)`).
pub fn escape_java_property_value(value: &str) -> String {
    use std::fmt::Write as _;

    let mut out = String::with_capacity(value.len());
    for (idx, code_unit) in value.encode_utf16().enumerate() {
        if code_unit > 61 && code_unit < 127 {
            if code_unit == b'\\' as u16 {
                out.push_str("\\\\");
            } else {
                out.push(code_unit as u8 as char);
            }
            continue;
        }
        match code_unit {
            0x0020 => {
                // Only escape the leading space at index 0 (escapeSpace == false).
                if idx == 0 {
                    out.push('\\');
                }
                out.push(' ');
            }
            0x0009 => out.push_str("\\t"),
            0x000A => out.push_str("\\n"),
            0x000D => out.push_str("\\r"),
            0x000C => out.push_str("\\f"),
            0x003D | 0x003A | 0x0023 | 0x0021 => {
                // '=', ':', '#', '!'
                out.push('\\');
                out.push(code_unit as u8 as char);
            }
            c if !(0x0020..=0x007E).contains(&c) => {
                let _ = write!(out, "\\u{c:04X}");
            }
            c => {
                out.push(c as u8 as char);
            }
        }
    }
    out
}

const KOTLIN_HARD_KEYWORDS: &[&str] = &[
    "package",
    "as",
    "typealias",
    "class",
    "this",
    "super",
    "val",
    "var",
    "fun",
    "for",
    "null",
    "true",
    "false",
    "is",
    "in",
    "throw",
    "return",
    "break",
    "continue",
    "object",
    "if",
    "try",
    "else",
    "while",
    "do",
    "when",
    "interface",
    "typeof",
];

/// Escapes any Kotlin hard keyword segments in a dot-separated identifier with backticks,
/// matching `ToKotlinIdentifier.stringToKotlinIdentifier`.
pub fn string_to_kotlin_identifier(identifier: &str) -> String {
    identifier
        .split('.')
        .map(
            |seg| {
                if KOTLIN_HARD_KEYWORDS.contains(&seg) {
                    format!("`{seg}`")
                } else {
                    seg.to_string()
                }
            },
        )
        .collect::<Vec<_>>()
        .join(".")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn handler_replace() {
        let h = find_method_handler("replace").unwrap();
        assert_eq!(h.arg_count(), 2);
        assert_eq!(
            h.evaluate("com.example.app", &[".".to_string(), "/".to_string()]),
            "com/example/app"
        );
    }

    #[test]
    fn handler_to_lower() {
        let h = find_method_handler("toLower").unwrap();
        assert_eq!(h.arg_count(), 0);
        assert_eq!(h.evaluate("HelloWorld", &[]), "helloworld");
    }

    #[test]
    fn handler_to_java_and_android_package_segment() {
        let j = find_method_handler("toJavaPackageSegment").unwrap();
        let a = find_method_handler("toAndroidPackageSegment").unwrap();
        for h in [j, a] {
            assert_eq!(h.evaluate("My-App Name! 123", &[]), "my_appname123");
            assert_eq!(h.evaluate("foo_bar-baz", &[]), "foo_bar_baz");
            assert_eq!(h.evaluate("café", &[]), "caf");
        }
    }

    #[test]
    fn handler_to_java_class_name() {
        let h = find_method_handler("toJavaClassName").unwrap();
        assert_eq!(h.evaluate("my-cool_app name", &[]), "MyCoolAppName");
        assert_eq!(h.evaluate("my ADT app", &[]), "MyADTApp");
        assert_eq!(h.evaluate("123app", &[]), "_123app");
        assert_eq!(h.evaluate("___", &[]), "");
    }

    #[test]
    fn handler_to_java_property_value() {
        let h = find_method_handler("toJavaPropertyValue").unwrap();
        assert_eq!(h.evaluate("simple value", &[]), "simple value");
        assert_eq!(h.evaluate("  leading spaces", &[]), "\\  leading spaces");
        assert_eq!(h.evaluate("a=b:c#d!e\\f", &[]), "a\\=b\\:c\\#d\\!e\\\\f");
        assert_eq!(h.evaluate("a\tb\nc\rd\x0ce", &[]), "a\\tb\\nc\\rd\\fe");
        assert_eq!(h.evaluate("café", &[]), "caf\\u00E9");
        assert_eq!(h.evaluate("\x01", &[]), "\\u0001");
        // Supplementary code point (U+1F600) encodes as UTF-16 surrogate pair in Java.
        assert_eq!(h.evaluate("\u{1F600}", &[]), "\\uD83D\\uDE00");
    }

    #[test]
    fn handler_to_kotlin_identifier() {
        let h = find_method_handler("toKotlinIdentifier").unwrap();
        assert_eq!(
            h.evaluate("com.example.class.in.fun.app", &[]),
            "com.example.`class`.`in`.`fun`.app"
        );
        assert_eq!(h.evaluate("com.example.normal", &[]), "com.example.normal");
        assert_eq!(h.evaluate("package", &[]), "`package`");
    }

    #[test]
    fn handler_to_kotlin_identifier_all_hard_keywords() {
        for &kw in KOTLIN_HARD_KEYWORDS {
            assert_eq!(string_to_kotlin_identifier(kw), format!("`{kw}`"));
        }
        assert_eq!(KOTLIN_HARD_KEYWORDS.len(), 28);
    }

    #[test]
    fn handler_to_java_property_value_edge_cases() {
        assert_eq!(escape_java_property_value(""), "");
        assert_eq!(escape_java_property_value(" "), "\\ ");
        assert_eq!(escape_java_property_value("a b "), "a b ");
        assert_eq!(escape_java_property_value("\x7f"), "\\u007F");
    }
}
