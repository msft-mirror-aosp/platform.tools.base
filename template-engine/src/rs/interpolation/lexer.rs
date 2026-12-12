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

//! Lexer for Kotlin-style string interpolation expressions matching `StringInterpolationLexer.kt`.

use std::fmt;

use super::StringInterpolationError;

/// Token types produced by [`StringInterpolationLexer`].
///
/// `Display` matches Kotlin's `TokenType` enum names verbatim so error messages match.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum TokenType {
    Text,
    StartInterpolation,
    EndInterpolation,
    Identifier,
    Dot,
    OpenParen,
    CloseParen,
    Comma,
    StringLiteral,
    Eof,
}

impl fmt::Display for TokenType {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let name = match self {
            Self::Text => "TEXT",
            Self::StartInterpolation => "START_INTERPOLATION",
            Self::EndInterpolation => "END_INTERPOLATION",
            Self::Identifier => "IDENTIFIER",
            Self::Dot => "DOT",
            Self::OpenParen => "OPEN_PAREN",
            Self::CloseParen => "CLOSE_PAREN",
            Self::Comma => "COMMA",
            Self::StringLiteral => "STRING_LITERAL",
            Self::Eof => "EOF",
        };
        f.write_str(name)
    }
}

/// A single token produced by [`StringInterpolationLexer`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StringInterpolationToken {
    pub token_type: TokenType,
    pub value: String,
    pub start: isize,
    pub end: isize,
}

impl StringInterpolationToken {
    pub fn new(token_type: TokenType, value: impl Into<String>, start: isize, end: isize) -> Self {
        Self { token_type, value: value.into(), start, end }
    }
}

/// Tokenizes a Kotlin-style string interpolation into a sequence of [`StringInterpolationToken`].
pub struct StringInterpolationLexer {
    input: String,
    chars: Vec<char>,
    pos: usize,
    in_interpolation: bool,
}

impl StringInterpolationLexer {
    pub fn new(input: impl Into<String>) -> Self {
        let input = input.into();
        let chars: Vec<char> = input.chars().collect();
        Self { input, chars, pos: 0, in_interpolation: false }
    }

    /// Reads the next token from the input.
    pub fn next_token(&mut self) -> Result<StringInterpolationToken, StringInterpolationError> {
        if self.pos >= self.chars.len() {
            let p = self.pos as isize;
            return Ok(StringInterpolationToken::new(TokenType::Eof, "", p, p));
        }

        if !self.in_interpolation {
            let start = self.pos;
            let end_idx = self.find_start_interpolation(start);
            return match end_idx {
                None => {
                    self.pos = self.chars.len();
                    let text: String = self.chars[start..self.pos].iter().collect();
                    Ok(StringInterpolationToken::new(
                        TokenType::Text,
                        text,
                        start as isize,
                        self.pos as isize,
                    ))
                }
                Some(idx) if idx == start => {
                    self.pos += 2;
                    self.in_interpolation = true;
                    Ok(StringInterpolationToken::new(
                        TokenType::StartInterpolation,
                        "${",
                        start as isize,
                        self.pos as isize,
                    ))
                }
                Some(idx) => {
                    self.pos = idx;
                    let text: String = self.chars[start..idx].iter().collect();
                    Ok(StringInterpolationToken::new(
                        TokenType::Text,
                        text,
                        start as isize,
                        self.pos as isize,
                    ))
                }
            };
        }

        self.skip_whitespace();
        if self.pos >= self.chars.len() {
            self.in_interpolation = false;
            let p = self.pos as isize;
            return Ok(StringInterpolationToken::new(TokenType::Eof, "", p, p));
        }

        let start = self.pos;
        let c = self.chars[self.pos];
        match c {
            '}' => {
                self.pos += 1;
                self.in_interpolation = false;
                Ok(StringInterpolationToken::new(
                    TokenType::EndInterpolation,
                    "}",
                    start as isize,
                    self.pos as isize,
                ))
            }
            '.' => {
                self.pos += 1;
                Ok(StringInterpolationToken::new(
                    TokenType::Dot,
                    ".",
                    start as isize,
                    self.pos as isize,
                ))
            }
            '(' => {
                self.pos += 1;
                Ok(StringInterpolationToken::new(
                    TokenType::OpenParen,
                    "(",
                    start as isize,
                    self.pos as isize,
                ))
            }
            ')' => {
                self.pos += 1;
                Ok(StringInterpolationToken::new(
                    TokenType::CloseParen,
                    ")",
                    start as isize,
                    self.pos as isize,
                ))
            }
            ',' => {
                self.pos += 1;
                Ok(StringInterpolationToken::new(
                    TokenType::Comma,
                    ",",
                    start as isize,
                    self.pos as isize,
                ))
            }
            '"' | '\'' => {
                let quote = c;
                self.pos += 1;
                let mut value = String::new();
                while self.pos < self.chars.len() && self.chars[self.pos] != quote {
                    if self.chars[self.pos] == '\\' && self.pos + 1 < self.chars.len() {
                        self.pos += 1;
                        value.push(self.chars[self.pos]);
                    } else {
                        value.push(self.chars[self.pos]);
                    }
                    self.pos += 1;
                }
                if self.pos >= self.chars.len() {
                    return Err(StringInterpolationError::new(
                        &self.input,
                        start as isize,
                        format!("Unclosed string literal starting with {quote}"),
                    ));
                }
                self.pos += 1; // skip closing quote
                Ok(StringInterpolationToken::new(
                    TokenType::StringLiteral,
                    value,
                    start as isize,
                    self.pos as isize,
                ))
            }
            _ => {
                if c.is_alphabetic() || c == '_' {
                    while self.pos < self.chars.len()
                        && (self.chars[self.pos].is_alphanumeric() || self.chars[self.pos] == '_')
                    {
                        self.pos += 1;
                    }
                    let ident: String = self.chars[start..self.pos].iter().collect();
                    Ok(StringInterpolationToken::new(
                        TokenType::Identifier,
                        ident,
                        start as isize,
                        self.pos as isize,
                    ))
                } else {
                    Err(StringInterpolationError::new(
                        &self.input,
                        self.pos as isize,
                        format!("Unexpected character '{c}'"),
                    ))
                }
            }
        }
    }

    /// Tokenizes the entire input up to and including the trailing `EOF` token.
    pub fn tokenize(&mut self) -> Result<Vec<StringInterpolationToken>, StringInterpolationError> {
        let mut tokens = Vec::new();
        loop {
            let token = self.next_token()?;
            let is_eof = token.token_type == TokenType::Eof;
            tokens.push(token);
            if is_eof {
                break;
            }
        }
        Ok(tokens)
    }

    fn find_start_interpolation(&self, from: usize) -> Option<usize> {
        let mut i = from;
        while i + 1 < self.chars.len() {
            if self.chars[i] == '$' && self.chars[i + 1] == '{' {
                return Some(i);
            }
            i += 1;
        }
        None
    }

    fn skip_whitespace(&mut self) {
        while self.pos < self.chars.len() && self.chars[self.pos].is_whitespace() {
            self.pos += 1;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tokenize_plain_text() {
        let tokens = StringInterpolationLexer::new("hello world").tokenize().unwrap();
        assert_eq!(
            tokens,
            vec![
                StringInterpolationToken::new(TokenType::Text, "hello world", 0, 11),
                StringInterpolationToken::new(TokenType::Eof, "", 11, 11),
            ]
        );
    }

    #[test]
    fn tokenize_empty_input() {
        let tokens = StringInterpolationLexer::new("").tokenize().unwrap();
        assert_eq!(tokens, vec![StringInterpolationToken::new(TokenType::Eof, "", 0, 0)]);
    }

    #[test]
    fn tokenize_interpolation_with_method_and_strings() {
        let tokens =
            StringInterpolationLexer::new("a ${foo.replace('.', \"/\")} b").tokenize().unwrap();
        let types: Vec<TokenType> = tokens.iter().map(|t| t.token_type).collect();
        assert_eq!(
            types,
            vec![
                TokenType::Text,
                TokenType::StartInterpolation,
                TokenType::Identifier,
                TokenType::Dot,
                TokenType::Identifier,
                TokenType::OpenParen,
                TokenType::StringLiteral,
                TokenType::Comma,
                TokenType::StringLiteral,
                TokenType::CloseParen,
                TokenType::EndInterpolation,
                TokenType::Text,
                TokenType::Eof,
            ]
        );
        assert_eq!(tokens[6].value, ".");
        assert_eq!(tokens[8].value, "/");
    }

    #[test]
    fn tokenize_escaped_quotes_in_string_literal() {
        let tokens =
            StringInterpolationLexer::new(r#"${x.replace('\'', "\\")}"#).tokenize().unwrap();
        assert_eq!(tokens[5].value, "'");
        assert_eq!(tokens[7].value, "\\");
    }

    #[test]
    fn tokenize_unclosed_string_error() {
        let err = StringInterpolationLexer::new("${x.replace('abc").tokenize().unwrap_err();
        assert_eq!(
            err.to_string(),
            "Error evaluating expression '${x.replace('abc' at position 13: Unclosed string literal starting with '"
        );
    }

    #[test]
    fn tokenize_unexpected_character_error() {
        let err = StringInterpolationLexer::new("${123}").tokenize().unwrap_err();
        assert_eq!(
            err.to_string(),
            "Error evaluating expression '${123}' at position 3: Unexpected character '1'"
        );
    }

    #[test]
    fn tokenize_dollar_without_brace_is_plain_text() {
        let tokens = StringInterpolationLexer::new("$foo $$ a$b$").tokenize().unwrap();
        assert_eq!(tokens.len(), 2);
        assert_eq!(tokens[0].token_type, TokenType::Text);
        assert_eq!(tokens[0].value, "$foo $$ a$b$");
    }

    #[test]
    fn tokenize_adjacent_interpolations_and_whitespace() {
        let tokens =
            StringInterpolationLexer::new("${  a . toLower ( )  }${b}").tokenize().unwrap();
        let types: Vec<TokenType> = tokens.iter().map(|t| t.token_type).collect();
        assert_eq!(
            types,
            vec![
                TokenType::StartInterpolation,
                TokenType::Identifier,
                TokenType::Dot,
                TokenType::Identifier,
                TokenType::OpenParen,
                TokenType::CloseParen,
                TokenType::EndInterpolation,
                TokenType::StartInterpolation,
                TokenType::Identifier,
                TokenType::EndInterpolation,
                TokenType::Eof,
            ]
        );
    }
}
