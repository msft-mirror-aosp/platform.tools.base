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

//! JSON parser tracking 0-based line numbers on every element (matching Gson's
//! default `JsonReader` leniency), plus a compact JSON serializer.

use std::fmt;

/// Maximum nesting depth for JSON objects and arrays.
const MAX_DEPTH: usize = 128;

/// Error returned when parsing invalid JSON.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct JsonParseError {
    /// 0-based line number where the error occurred.
    pub line: usize,
    /// 0-based column number (in bytes on the current line) where the error occurred.
    pub column: usize,
    /// Human-readable description of the syntax error.
    pub message: String,
}

impl fmt::Display for JsonParseError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            f,
            "JSON parse error at line {}, column {}: {}",
            self.line + 1,
            self.column + 1,
            self.message
        )
    }
}

impl std::error::Error for JsonParseError {}

/// A parsed JSON value paired with its 0-based source line number.
#[derive(Debug, Clone, PartialEq)]
pub struct JsonElement {
    /// 0-based line number in the input where this element starts.
    pub line_number: usize,
    /// The parsed JSON value.
    pub value: JsonValue,
}

/// The value variants of a JSON element.
#[derive(Debug, Clone, PartialEq)]
pub enum JsonValue {
    /// JSON object preserving insertion order of unique keys.
    Object(Vec<(String, JsonElement)>),
    /// JSON array.
    Array(Vec<JsonElement>),
    /// JSON string.
    String(String),
    /// JSON integer fitting in `i64`.
    Int(i64),
    /// JSON floating-point number (or integer overflowing `i64`).
    Float(f64),
    /// JSON boolean.
    Bool(bool),
    /// JSON `null`.
    Null,
}

impl JsonElement {
    /// Creates a new `JsonElement` with the given 0-based `line_number` and `value`.
    pub fn new(line_number: usize, value: JsonValue) -> Self {
        Self { line_number, value }
    }

    /// Returns object entries if this element is a JSON object.
    pub fn as_object(&self) -> Option<&[(String, JsonElement)]> {
        match &self.value {
            JsonValue::Object(entries) => Some(entries),
            _ => None,
        }
    }

    /// Returns array items if this element is a JSON array.
    pub fn as_array(&self) -> Option<&[JsonElement]> {
        match &self.value {
            JsonValue::Array(items) => Some(items),
            _ => None,
        }
    }

    /// Returns the string slice if this element is a JSON string.
    pub fn as_str(&self) -> Option<&str> {
        match &self.value {
            JsonValue::String(s) => Some(s),
            _ => None,
        }
    }

    /// Returns the `i64` value if this element is a JSON integer.
    pub fn as_i64(&self) -> Option<i64> {
        match self.value {
            JsonValue::Int(n) => Some(n),
            _ => None,
        }
    }

    /// Returns the `f64` value if this element is a JSON number (`Int` or `Float`).
    pub fn as_f64(&self) -> Option<f64> {
        match self.value {
            JsonValue::Int(n) => Some(n as f64),
            JsonValue::Float(f) => Some(f),
            _ => None,
        }
    }

    /// Returns the `bool` value if this element is a JSON boolean.
    pub fn as_bool(&self) -> Option<bool> {
        match self.value {
            JsonValue::Bool(b) => Some(b),
            _ => None,
        }
    }

    /// Returns `true` if this element is JSON `null`.
    pub fn is_null(&self) -> bool {
        matches!(self.value, JsonValue::Null)
    }

    /// Looks up a member by key if this element is a JSON object.
    pub fn get(&self, key: &str) -> Option<&JsonElement> {
        self.as_object()?.iter().find(|(k, _)| k == key).map(|(_, v)| v)
    }

    /// Returns `true` if this element is a JSON object containing `key`.
    pub fn has(&self, key: &str) -> bool {
        self.get(key).is_some()
    }

    /// Serializes this element to a compact RFC 8259 JSON string.
    pub fn to_json_string(&self) -> String {
        self.value.to_json_string()
    }
}

impl JsonValue {
    /// Serializes this value to a compact RFC 8259 JSON string.
    pub fn to_json_string(&self) -> String {
        let mut out = String::new();
        write_json_value(self, &mut out);
        out
    }
}

/// Parses a JSON document (matching Gson `JsonSourceParser` leniency), recording
/// 0-based line numbers on every element.
pub fn parse_json(input: &str) -> Result<JsonElement, JsonParseError> {
    let input = input.strip_prefix('\u{FEFF}').unwrap_or(input);
    let mut parser = Parser::new(input);
    let mut element = parser.parse_value(0)?;
    // Gson's JsonSourceParser reads reader.lineNumber before calling peek() on the root element,
    // so the root element is always reported at line 0 even when preceded by blank lines.
    element.line_number = 0;
    Ok(element)
}

/// Escapes a string as a quoted RFC 8259 JSON string literal.
pub fn escape_json_string(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    write_escaped_string(s, &mut out);
    out
}

fn write_json_value(root: &JsonValue, out: &mut String) {
    enum Frame<'a> {
        Value(&'a JsonValue),
        ObjectEntries { entries: &'a [(String, JsonElement)], index: usize },
        ArrayItems { items: &'a [JsonElement], index: usize },
    }

    let mut stack = vec![Frame::Value(root)];
    while let Some(frame) = stack.pop() {
        match frame {
            Frame::Value(value) => match value {
                JsonValue::Object(entries) => {
                    out.push('{');
                    stack.push(Frame::ObjectEntries { entries, index: 0 });
                }
                JsonValue::Array(items) => {
                    out.push('[');
                    stack.push(Frame::ArrayItems { items, index: 0 });
                }
                JsonValue::String(s) => write_escaped_string(s, out),
                JsonValue::Int(n) => out.push_str(&n.to_string()),
                JsonValue::Float(f) => {
                    if f.is_finite() {
                        let s = f.to_string();
                        out.push_str(&s);
                        if !s.contains('.') && !s.contains('e') && !s.contains('E') {
                            out.push_str(".0");
                        }
                    } else {
                        out.push_str("null");
                    }
                }
                JsonValue::Bool(b) => out.push_str(if *b { "true" } else { "false" }),
                JsonValue::Null => out.push_str("null"),
            },
            Frame::ObjectEntries { entries, index } => {
                if index < entries.len() {
                    if index > 0 {
                        out.push(',');
                    }
                    let (k, v) = &entries[index];
                    write_escaped_string(k, out);
                    out.push(':');
                    stack.push(Frame::ObjectEntries { entries, index: index + 1 });
                    stack.push(Frame::Value(&v.value));
                } else {
                    out.push('}');
                }
            }
            Frame::ArrayItems { items, index } => {
                if index < items.len() {
                    if index > 0 {
                        out.push(',');
                    }
                    stack.push(Frame::ArrayItems { items, index: index + 1 });
                    stack.push(Frame::Value(&items[index].value));
                } else {
                    out.push(']');
                }
            }
        }
    }
}

fn write_escaped_string(s: &str, out: &mut String) {
    out.push('"');
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\x08' => out.push_str("\\b"),
            '\x0c' => out.push_str("\\f"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => {
                use std::fmt::Write as _;
                let _ = write!(out, "\\u{:04x}", c as u32);
            }
            c => out.push(c),
        }
    }
    out.push('"');
}

struct Parser<'a> {
    input: &'a str,
    bytes: &'a [u8],
    pos: usize,
    line: usize,
    line_start: usize,
}

impl<'a> Parser<'a> {
    fn new(input: &'a str) -> Self {
        Self { input, bytes: input.as_bytes(), pos: 0, line: 0, line_start: 0 }
    }

    fn column(&self) -> usize {
        self.pos.saturating_sub(self.line_start)
    }

    fn error(&self, message: impl Into<String>) -> JsonParseError {
        JsonParseError { line: self.line, column: self.column(), message: message.into() }
    }

    fn peek(&self) -> Option<u8> {
        self.bytes.get(self.pos).copied()
    }

    fn advance(&mut self) -> Option<u8> {
        let b = self.peek()?;
        self.pos += 1;
        if b == b'\n' {
            self.line += 1;
            self.line_start = self.pos;
        }
        Some(b)
    }

    fn skip_whitespace(&mut self) {
        while let Some(b) = self.peek() {
            match b {
                b' ' | b'\t' | b'\r' | b'\n' => {
                    self.advance();
                }
                _ => break,
            }
        }
    }

    fn parse_value(&mut self, depth: usize) -> Result<JsonElement, JsonParseError> {
        if depth > MAX_DEPTH {
            return Err(self.error("JSON nesting depth exceeds maximum limit"));
        }
        self.skip_whitespace();
        let line = self.line;
        let b = self.peek().ok_or_else(|| self.error("Unexpected end of input"))?;
        match b {
            b'{' => self.parse_object(line, depth),
            b'[' => self.parse_array(line, depth),
            b'"' => {
                let s = self.parse_string()?;
                Ok(JsonElement::new(line, JsonValue::String(s)))
            }
            b't' | b'T' => {
                self.expect_literal_ignore_ascii_case(b"true")?;
                Ok(JsonElement::new(line, JsonValue::Bool(true)))
            }
            b'f' | b'F' => {
                self.expect_literal_ignore_ascii_case(b"false")?;
                Ok(JsonElement::new(line, JsonValue::Bool(false)))
            }
            b'n' | b'N' => {
                self.expect_literal_ignore_ascii_case(b"null")?;
                Ok(JsonElement::new(line, JsonValue::Null))
            }
            b'-' | b'0'..=b'9' => self.parse_number(line),
            _ => Err(self.error(format!("Unexpected character '{}'", b as char))),
        }
    }

    fn parse_object(&mut self, line: usize, depth: usize) -> Result<JsonElement, JsonParseError> {
        self.advance(); // consume '{'
        let mut entries: Vec<(String, JsonElement)> = Vec::new();
        self.skip_whitespace();
        if self.peek() == Some(b'}') {
            self.advance();
            return Ok(JsonElement::new(line, JsonValue::Object(entries)));
        }

        loop {
            self.skip_whitespace();
            if self.peek() != Some(b'"') {
                return Err(self.error("Expected string key in JSON object"));
            }
            let key = self.parse_string()?;
            self.skip_whitespace();
            if self.peek() != Some(b':') {
                return Err(self.error("Expected ':' after object key"));
            }
            self.advance(); // consume ':'
            let value = self.parse_value(depth + 1)?;
            if let Some(existing) = entries.iter_mut().find(|(k, _)| *k == key) {
                existing.1 = value;
            } else {
                entries.push((key, value));
            }
            self.skip_whitespace();
            match self.peek() {
                Some(b',') => {
                    self.advance();
                }
                Some(b'}') => {
                    self.advance();
                    break;
                }
                _ => return Err(self.error("Expected ',' or '}' in JSON object")),
            }
        }

        Ok(JsonElement::new(line, JsonValue::Object(entries)))
    }

    fn parse_array(&mut self, line: usize, depth: usize) -> Result<JsonElement, JsonParseError> {
        self.advance(); // consume '['
        let mut items = Vec::new();
        self.skip_whitespace();
        if self.peek() == Some(b']') {
            self.advance();
            return Ok(JsonElement::new(line, JsonValue::Array(items)));
        }

        loop {
            let item = self.parse_value(depth + 1)?;
            items.push(item);
            self.skip_whitespace();
            match self.peek() {
                Some(b',') => {
                    self.advance();
                }
                Some(b']') => {
                    self.advance();
                    break;
                }
                _ => return Err(self.error("Expected ',' or ']' in JSON array")),
            }
        }

        Ok(JsonElement::new(line, JsonValue::Array(items)))
    }

    fn parse_string(&mut self) -> Result<String, JsonParseError> {
        self.advance(); // consume opening '"'
        let mut out = String::new();
        loop {
            let b = self.peek().ok_or_else(|| self.error("Unterminated string literal"))?;
            match b {
                b'"' => {
                    self.advance();
                    return Ok(out);
                }
                b'\\' => {
                    self.advance(); // consume '\'
                    let esc =
                        self.advance().ok_or_else(|| self.error("Unterminated escape sequence"))?;
                    match esc {
                        b'"' => out.push('"'),
                        b'\'' => out.push('\''),
                        b'\\' => out.push('\\'),
                        b'/' => out.push('/'),
                        b'b' => out.push('\x08'),
                        b'f' => out.push('\x0c'),
                        b'n' => out.push('\n'),
                        b'r' => out.push('\r'),
                        b't' => out.push('\t'),
                        b'\n' => out.push('\n'),
                        b'u' => {
                            let code = self.parse_hex4()?;
                            if (0xD800..=0xDBFF).contains(&code) {
                                // High surrogate: combine with following \uXXXX low surrogate if
                                // present; otherwise emit U+FFFD (matching Gson's acceptance of
                                // lone surrogates).
                                if self.bytes.get(self.pos..self.pos + 2) == Some(b"\\u") {
                                    let saved_pos = self.pos;
                                    let saved_line = self.line;
                                    let saved_line_start = self.line_start;
                                    self.pos += 2;
                                    if let Ok(low) = self.parse_hex4()
                                        && (0xDC00..=0xDFFF).contains(&low)
                                    {
                                        let cp = 0x10000
                                            + (((code as u32 - 0xD800) << 10)
                                                | (low as u32 - 0xDC00));
                                        out.push(char::from_u32(cp).unwrap_or('\u{FFFD}'));
                                    } else {
                                        self.pos = saved_pos;
                                        self.line = saved_line;
                                        self.line_start = saved_line_start;
                                        out.push('\u{FFFD}');
                                    }
                                } else {
                                    out.push('\u{FFFD}');
                                }
                            } else if (0xDC00..=0xDFFF).contains(&code) {
                                out.push('\u{FFFD}');
                            } else {
                                let ch = char::from_u32(code as u32)
                                    .ok_or_else(|| self.error("Invalid Unicode scalar value"))?;
                                out.push(ch);
                            }
                        }
                        _ => {
                            return Err(
                                self.error(format!("Invalid escape character '\\{}'", esc as char))
                            );
                        }
                    }
                }
                0x00..=0x1F => {
                    // Gson's default JsonReader permits raw control characters (such as tabs and
                    // newlines) inside strings. Use advance() so raw '\n' updates line tracking.
                    self.advance();
                    out.push(b as char);
                }
                _ => {
                    // Valid UTF-8 character from `self.input`.
                    let ch = self.input[self.pos..]
                        .chars()
                        .next()
                        .ok_or_else(|| self.error("Unterminated string literal"))?;
                    out.push(ch);
                    self.pos += ch.len_utf8();
                }
            }
        }
    }

    fn parse_hex4(&mut self) -> Result<u16, JsonParseError> {
        let mut val: u16 = 0;
        for _ in 0..4 {
            let b =
                self.advance().ok_or_else(|| self.error("Incomplete \\uXXXX escape sequence"))?;
            let digit = match b {
                b'0'..=b'9' => (b - b'0') as u16,
                b'a'..=b'f' => (b - b'a' + 10) as u16,
                b'A'..=b'F' => (b - b'A' + 10) as u16,
                _ => return Err(self.error("Invalid hex digit in \\uXXXX escape")),
            };
            val = (val << 4) | digit;
        }
        Ok(val)
    }

    fn parse_number(&mut self, line: usize) -> Result<JsonElement, JsonParseError> {
        let start = self.pos;
        let mut is_float = false;

        if self.peek() == Some(b'-') {
            self.advance();
        }

        match self.peek() {
            Some(b'0') => {
                self.advance();
            }
            Some(b'1'..=b'9') => {
                self.advance();
                while matches!(self.peek(), Some(b'0'..=b'9')) {
                    self.advance();
                }
            }
            _ => return Err(self.error("Expected digit in number")),
        }

        if self.peek() == Some(b'.') {
            is_float = true;
            self.advance();
            if !matches!(self.peek(), Some(b'0'..=b'9')) {
                return Err(self.error("Expected digit after decimal point"));
            }
            while matches!(self.peek(), Some(b'0'..=b'9')) {
                self.advance();
            }
        }

        if matches!(self.peek(), Some(b'e' | b'E')) {
            is_float = true;
            self.advance();
            if matches!(self.peek(), Some(b'+' | b'-')) {
                self.advance();
            }
            if !matches!(self.peek(), Some(b'0'..=b'9')) {
                return Err(self.error("Expected digit in exponent"));
            }
            while matches!(self.peek(), Some(b'0'..=b'9')) {
                self.advance();
            }
        }

        let slice = &self.input[start..self.pos];
        if !is_float && let Ok(i) = slice.parse::<i64>() {
            return Ok(JsonElement::new(line, JsonValue::Int(i)));
        }

        let f =
            slice.parse::<f64>().map_err(|_| self.error(format!("Invalid number '{slice}'")))?;
        if !f.is_finite() {
            return Err(self.error(format!("Number out of range '{slice}'")));
        }
        Ok(JsonElement::new(line, JsonValue::Float(f)))
    }

    fn expect_literal_ignore_ascii_case(&mut self, expected: &[u8]) -> Result<(), JsonParseError> {
        for &eb in expected {
            match self.advance() {
                Some(b) if b.eq_ignore_ascii_case(&eb) => {}
                _ => {
                    return Err(self.error(format!(
                        "Expected '{}'",
                        std::str::from_utf8(expected).unwrap_or("")
                    )));
                }
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_primitives_and_line_numbers() {
        let json = "{\n  \"s\": \"hello\",\n  \"i\": 42,\n  \"f\": 3.25,\n  \"b\": true,\n  \"n\": null\n}";
        let root = parse_json(json).unwrap();
        assert_eq!(root.line_number, 0);
        assert_eq!(root.get("s").unwrap().line_number, 1);
        assert_eq!(root.get("s").unwrap().as_str(), Some("hello"));
        assert_eq!(root.get("i").unwrap().line_number, 2);
        assert_eq!(root.get("i").unwrap().as_i64(), Some(42));
        assert_eq!(root.get("i").unwrap().as_f64(), Some(42.0));
        assert_eq!(root.get("f").unwrap().line_number, 3);
        assert_eq!(root.get("f").unwrap().as_f64(), Some(3.25));
        assert_eq!(root.get("b").unwrap().line_number, 4);
        assert_eq!(root.get("b").unwrap().as_bool(), Some(true));
        assert_eq!(root.get("n").unwrap().line_number, 5);
        assert!(root.get("n").unwrap().is_null());
    }

    #[test]
    fn parse_nested_arrays_and_objects_track_lines() {
        let json = "{\n  \"items\": [\n    {\n      \"id\": \"a\"\n    },\n    {\n      \"id\": \"b\"\n    }\n  ]\n}";
        let root = parse_json(json).unwrap();
        let items = root.get("items").unwrap();
        assert_eq!(items.line_number, 1);
        let arr = items.as_array().unwrap();
        assert_eq!(arr.len(), 2);
        assert_eq!(arr[0].line_number, 2);
        assert_eq!(arr[0].get("id").unwrap().line_number, 3);
        assert_eq!(arr[1].line_number, 5);
        assert_eq!(arr[1].get("id").unwrap().line_number, 6);
    }

    #[test]
    fn parse_crlf_line_numbers() {
        let json = "{\r\n  \"a\": 1,\r\n  \"b\": 2\r\n}";
        let root = parse_json(json).unwrap();
        assert_eq!(root.line_number, 0);
        assert_eq!(root.get("a").unwrap().line_number, 1);
        assert_eq!(root.get("b").unwrap().line_number, 2);
    }

    #[test]
    fn preserves_object_key_insertion_order_and_overwrites_duplicates() {
        let json = r#"{"z": 1, "a": 2, "m": 3, "a": 99}"#;
        let root = parse_json(json).unwrap();
        let entries = root.as_object().unwrap();
        let keys: Vec<&str> = entries.iter().map(|(k, _)| k.as_str()).collect();
        assert_eq!(keys, vec!["z", "a", "m"]);
        assert_eq!(root.get("a").unwrap().as_i64(), Some(99));
    }

    #[test]
    fn parse_string_escapes_and_surrogate_pairs() {
        let json = r#""a\"b\\c\/d\be\ff\ng\rh\ti\u0041\uD83D\uDE00""#;
        let elem = parse_json(json).unwrap();
        assert_eq!(elem.as_str(), Some("a\"b\\c/d\x08e\x0cf\ng\rh\tiA\u{1F600}"));
    }

    #[test]
    fn parse_numbers_int_and_float_and_overflow() {
        assert_eq!(parse_json("-0").unwrap().as_i64(), Some(0));
        assert_eq!(parse_json("9223372036854775807").unwrap().as_i64(), Some(i64::MAX));
        assert_eq!(parse_json("-9223372036854775808").unwrap().as_i64(), Some(i64::MIN));
        assert_eq!(parse_json("1e5").unwrap().value, JsonValue::Float(100000.0));
        // Integer overflowing i64 falls back to Float (matching Gson LONG_OR_DOUBLE).
        assert!(matches!(parse_json("99999999999999999999").unwrap().value, JsonValue::Float(_)));
    }

    #[test]
    fn rejects_invalid_json() {
        assert!(parse_json("").is_err());
        assert!(parse_json("{\"a\": 1,}").is_err());
        assert!(parse_json("[1, 2,]").is_err());
        assert!(parse_json("[01]").is_err());
        assert!(parse_json("1.").is_err());
        assert!(parse_json("1e").is_err());
        assert!(parse_json("\"unterminated").is_err());
    }

    #[test]
    fn accepts_gson_lenient_features() {
        // Leading UTF-8 BOM.
        assert_eq!(parse_json("\u{FEFF}{\"a\": 1}").unwrap().get("a").unwrap().as_i64(), Some(1));
        // Trailing content ignored.
        assert_eq!(parse_json("{\"a\": 1} extra").unwrap().get("a").unwrap().as_i64(), Some(1));
        assert_eq!(parse_json("{\"a\": 1}{\"b\": 2}").unwrap().get("a").unwrap().as_i64(), Some(1));
        // Blank lines before root object still report line 0 on root.
        let elem = parse_json("\n\n\n{\n  \"a\": 1\n}").unwrap();
        assert_eq!(elem.line_number, 0);
        assert_eq!(elem.get("a").unwrap().line_number, 4);
        // Raw control characters (tab, newline) and \' / \<newline> escapes.
        assert_eq!(parse_json("\"a\tb\nc\"").unwrap().as_str(), Some("a\tb\nc"));
        assert_eq!(parse_json("\"a\\'b\\\nc\"").unwrap().as_str(), Some("a'b\nc"));
        // Case-insensitive literals.
        assert_eq!(parse_json("TRUE").unwrap().as_bool(), Some(true));
        assert_eq!(parse_json("fAlSe").unwrap().as_bool(), Some(false));
        assert!(parse_json("Null").unwrap().is_null());
        // Lone surrogates accepted without failing.
        assert_eq!(parse_json("\"\\uD800\"").unwrap().as_str(), Some("\u{FFFD}"));
        assert_eq!(parse_json("\"\\uDC00\"").unwrap().as_str(), Some("\u{FFFD}"));
    }

    #[test]
    fn rejects_excessive_nesting_depth() {
        let deep = format!("{}{}", "[".repeat(MAX_DEPTH + 2), "]".repeat(MAX_DEPTH + 2));
        assert!(parse_json(&deep).is_err());
    }

    #[test]
    fn serialize_round_trip() {
        let json = r#"{"name":"app","count":3,"ratio":1.5,"ok":false,"empty":null,"arr":[1,"a\"b\nc\t\\"]}"#;
        let parsed = parse_json(json).unwrap();
        let serialized = parsed.to_json_string();
        assert_eq!(serialized, json);
        let reparsed = parse_json(&serialized).unwrap();
        assert_eq!(parsed.value, reparsed.value);
    }

    #[test]
    fn serialize_control_chars_and_whole_float() {
        let elem = JsonElement::new(0, JsonValue::String("\x00\x08\x0c\x1f".to_string()));
        assert_eq!(elem.to_json_string(), r#""\u0000\b\f\u001f""#);
        let flt = JsonElement::new(0, JsonValue::Float(2.0));
        assert_eq!(flt.to_json_string(), "2.0");
    }

    #[test]
    fn parse_empty_containers_and_scientific_numbers() {
        let obj = parse_json("{}").unwrap();
        assert_eq!(obj.as_object().unwrap().len(), 0);
        let arr = parse_json("[]").unwrap();
        assert_eq!(arr.as_array().unwrap().len(), 0);
        assert_eq!(parse_json("1.5e+2").unwrap().as_f64(), Some(150.0));
        assert_eq!(parse_json("-3.25E-2").unwrap().as_f64(), Some(-0.0325));
    }

    #[test]
    fn parse_utf8_and_non_object_accessors() {
        let elem = parse_json("\"こんにちは 🌍\"").unwrap();
        assert_eq!(elem.as_str(), Some("こんにちは 🌍"));
        assert!(!elem.has("k"));
        assert!(elem.get("k").is_none());
        assert!(elem.as_object().is_none());
        assert!(elem.as_array().is_none());
    }

    #[test]
    fn parse_error_tracks_line_and_column() {
        let err = parse_json("{\n  \"a\": 1,\n  \"b\": @\n}").unwrap_err();
        assert_eq!(err.line, 2);
        assert_eq!(err.column, 7);
    }
}
