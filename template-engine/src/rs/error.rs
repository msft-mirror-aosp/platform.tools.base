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

//! Error types and message formatting helpers for `template_engine`.

use std::fmt;

use crate::interpolation::StringInterpolationError;
use crate::utils::glob::GlobError;
use crate::utils::json::JsonParseError;

/// Convenience `Result` alias for `template_engine`.
pub type Result<T> = std::result::Result<T, TemplateError>;

/// Errors produced by `template_engine`.
#[derive(Debug)]
pub enum TemplateError {
    /// Processing error with optional underlying cause (matches `TemplateProcessingException`).
    Processing { message: String, source: Option<Box<dyn std::error::Error + Send + Sync>> },
    /// Strict JSON parsing error.
    JsonParse(JsonParseError),
    /// Glob pattern syntax error.
    Glob(GlobError),
    /// String interpolation lexer, parser, or evaluator error.
    Interpolation(StringInterpolationError),
    /// Zip archive error.
    Zip(zip::result::ZipError),
    /// I/O error.
    Io(std::io::Error),
}

impl TemplateError {
    /// Creates a `Processing` error with a message and no cause.
    pub fn processing(message: impl Into<String>) -> Self {
        Self::Processing { message: message.into(), source: None }
    }

    /// Creates a `Processing` error wrapping an underlying cause.
    pub fn with_source(
        message: impl Into<String>,
        source: impl std::error::Error + Send + Sync + 'static,
    ) -> Self {
        Self::Processing { message: message.into(), source: Some(Box::new(source)) }
    }

    /// Concatenates this error's message and up to 9 nested cause messages with `": "`
    /// (matching Kotlin `Throwable.concatMessages()`).
    pub fn concat_messages(&self) -> String {
        concat_messages(self)
    }
}

impl fmt::Display for TemplateError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Processing { message, .. } => f.write_str(message),
            Self::JsonParse(err) => err.fmt(f),
            Self::Glob(err) => err.fmt(f),
            Self::Interpolation(err) => err.fmt(f),
            Self::Zip(err) => err.fmt(f),
            Self::Io(err) => err.fmt(f),
        }
    }
}

impl std::error::Error for TemplateError {
    fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
        match self {
            Self::Processing { source, .. } => {
                source.as_deref().map(|e| e as &(dyn std::error::Error + 'static))
            }
            Self::JsonParse(err) => err.source(),
            Self::Glob(err) => err.source(),
            Self::Interpolation(err) => err.source(),
            Self::Zip(err) => err.source(),
            Self::Io(err) => err.source(),
        }
    }
}

impl From<JsonParseError> for TemplateError {
    fn from(err: JsonParseError) -> Self {
        Self::JsonParse(err)
    }
}

impl From<GlobError> for TemplateError {
    fn from(err: GlobError) -> Self {
        Self::Glob(err)
    }
}

impl From<StringInterpolationError> for TemplateError {
    fn from(err: StringInterpolationError) -> Self {
        Self::Interpolation(err)
    }
}

impl From<zip::result::ZipError> for TemplateError {
    fn from(err: zip::result::ZipError) -> Self {
        Self::Zip(err)
    }
}

impl From<std::io::Error> for TemplateError {
    fn from(err: std::io::Error) -> Self {
        Self::Io(err)
    }
}

/// Returns a human-readable error string by walking `err` and its `.source()` chain
/// (up to 10 levels), joining messages with `": "` — matching Kotlin `Throwable.concatMessages()`.
pub fn concat_messages(err: &(dyn std::error::Error + 'static)) -> String {
    let mut out = String::new();
    let mut last_msg: Option<String> = None;
    let mut current: Option<&dyn std::error::Error> = Some(err);
    let mut count = 0;
    while let Some(e) = current {
        if count >= 10 {
            break;
        }
        let msg = e.to_string();
        if last_msg.as_deref() != Some(msg.as_str()) {
            if !out.is_empty() {
                out.push_str(": ");
            }
            out.push_str(&msg);
            last_msg = Some(msg);
            count += 1;
        }
        current = e.source();
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn concat_messages_single_and_nested() {
        let single = TemplateError::processing("top failure");
        assert_eq!(single.concat_messages(), "top failure");

        let inner = TemplateError::processing("inner cause");
        let outer = TemplateError::with_source("outer error", inner);
        assert_eq!(outer.concat_messages(), "outer error: inner cause");
    }

    #[test]
    fn concat_messages_caps_at_ten_levels() {
        let mut err = TemplateError::processing("level 12");
        for i in (1..=11).rev() {
            err = TemplateError::with_source(format!("level {i}"), err);
        }
        let msg = err.concat_messages();
        let parts: Vec<&str> = msg.split(": ").collect();
        assert_eq!(parts.len(), 10);
        assert_eq!(parts[0], "level 1");
        assert_eq!(parts[9], "level 10");
    }

    #[test]
    fn concat_messages_does_not_duplicate_io_other_error() {
        let err: TemplateError = std::io::Error::other("Directory 'foo' is not empty").into();
        assert_eq!(err.concat_messages(), "Directory 'foo' is not empty");
    }
}
