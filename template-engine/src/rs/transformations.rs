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

//! Template file transformations, execution context, content processor, and registry.

pub mod rename_file;
pub mod string_replace;

use std::collections::HashMap;

use crate::definition::{TemplateFile, TransformationDefinition};
use crate::error::{Result, TemplateError};
use crate::interpolation::evaluate_interpolation;
use crate::sink::{Severity, TemplateMessageSink, log_message};
use crate::utils::glob::GlobMatcher;

pub use rename_file::RenameFileTransformation;
pub use string_replace::StringReplaceTransformation;

/// Trait implemented by concrete template file transformations.
pub trait Transformation: Send + Sync {
    /// Returns `true` if this transformation handles the given [`TransformationDefinition`].
    fn can_execute(&self, transformation: &TransformationDefinition) -> bool;

    /// Executes `transformation` on `input_file`, returning the transformed [`TemplateFile`].
    fn execute(
        &self,
        processor: &mut TemplateFileContentProcessor<'_>,
        context: &mut TransformationContext<'_>,
        transformation: &TransformationDefinition,
        input_file: &TemplateFile,
    ) -> Result<TemplateFile>;
}

/// Helper for applying line-by-line or whole-text transformations to a [`TemplateFile`],
/// matching `TemplateFileContentProcessor` in `TemplateEngineImpl.kt`.
pub struct TemplateFileContentProcessor<'a> {
    pub(crate) message_sink: &'a mut dyn TemplateMessageSink,
}

impl<'a> TemplateFileContentProcessor<'a> {
    pub fn new(message_sink: &'a mut dyn TemplateMessageSink) -> Self {
        Self { message_sink }
    }

    /// Applies `line_transformer` to each line of `input_file.content`.
    ///
    /// Decodes UTF-8 lossily (matching Kotlin `bufferedReader()`), preserves CRLF vs. LF
    /// line endings and trailing newline, and returns the original bytes unchanged when
    /// no line was modified.
    pub fn process_template_file_content(
        &mut self,
        input_file: &TemplateFile,
        mut line_transformer: impl FnMut(usize, &str) -> String,
    ) -> TemplateFile {
        let bytes = &input_file.content;
        let is_crlf = bytes.windows(2).any(|w| w == b"\r\n");
        let separator = if is_crlf { "\r\n" } else { "\n" };
        let postfix = if bytes.last() == Some(&b'\n') { separator } else { "" };

        let decoded = String::from_utf8_lossy(bytes);
        let mut has_changes = false;
        let mut out_lines = Vec::new();

        for (index, line) in BufferedReaderLines::new(&decoded).enumerate() {
            let new_line = line_transformer(index, line);
            if new_line != line {
                has_changes = true;
                log_message(self.message_sink, Severity::Verbose, || {
                    format!(
                        "Template file '{}': Updating line {} from [{line}] to [{new_line}]",
                        input_file.relative_path,
                        index + 1
                    )
                });
            }
            out_lines.push(new_line);
        }

        if has_changes {
            let mut new_content = out_lines.join(separator);
            new_content.push_str(postfix);
            TemplateFile::new(input_file.relative_path.clone(), new_content.into_bytes())
        } else {
            input_file.clone()
        }
    }

    /// Applies `text_transformer` to the entire decoded content of `input_file`.
    ///
    /// Returns the original bytes unchanged if the transformed text equals the original text.
    pub fn process_template_file_text(
        &mut self,
        input_file: &TemplateFile,
        text_transformer: impl FnOnce(&str) -> String,
    ) -> TemplateFile {
        let old_content = String::from_utf8_lossy(&input_file.content);
        let new_content = text_transformer(&old_content);
        if new_content != old_content {
            log_message(self.message_sink, Severity::Verbose, || {
                format!("Template file '{}': Updating file content", input_file.relative_path)
            });
            TemplateFile::new(input_file.relative_path.clone(), new_content.into_bytes())
        } else {
            input_file.clone()
        }
    }
}

/// Line iterator matching Java `BufferedReader.readLine()` semantics (`\r\n`, `\n`, or `\r`).
struct BufferedReaderLines<'a> {
    remaining: &'a str,
}

impl<'a> BufferedReaderLines<'a> {
    fn new(s: &'a str) -> Self {
        Self { remaining: s }
    }
}

impl<'a> Iterator for BufferedReaderLines<'a> {
    type Item = &'a str;

    fn next(&mut self) -> Option<Self::Item> {
        if self.remaining.is_empty() {
            return None;
        }
        let bytes = self.remaining.as_bytes();
        for (i, &b) in bytes.iter().enumerate() {
            if b == b'\n' {
                let line = &self.remaining[..i];
                self.remaining = &self.remaining[i + 1..];
                return Some(line);
            }
            if b == b'\r' {
                let line = &self.remaining[..i];
                let skip = if bytes.get(i + 1) == Some(&b'\n') { 2 } else { 1 };
                self.remaining = &self.remaining[i + skip..];
                return Some(line);
            }
        }
        let line = self.remaining;
        self.remaining = "";
        Some(line)
    }
}

/// Context shared across all transformations of a template, caching compiled globs
/// and evaluated interpolation expressions (matching `TransformationContext.kt`).
pub struct TransformationContext<'a> {
    pub(crate) registry: &'a TransformationRegistry,
    template_arguments: HashMap<String, String>,
    glob_cache: HashMap<String, std::result::Result<GlobMatcher, String>>,
    expr_cache: HashMap<String, std::result::Result<String, String>>,
}

impl<'a> TransformationContext<'a> {
    pub fn new(
        registry: &'a TransformationRegistry,
        template_arguments: HashMap<String, String>,
    ) -> Self {
        Self {
            registry,
            template_arguments,
            glob_cache: HashMap::new(),
            expr_cache: HashMap::new(),
        }
    }

    /// Matches `value` against glob `pattern`, caching the compiled [`GlobMatcher`].
    pub fn match_glob(&mut self, pattern: &str, value: &str) -> Result<bool> {
        let entry = self
            .glob_cache
            .entry(pattern.to_string())
            .or_insert_with(|| GlobMatcher::new(pattern).map_err(|e| e.to_string()));
        match entry {
            Ok(matcher) => Ok(matcher.matches(value)),
            Err(msg) => Err(TemplateError::processing(format!(
                "Error matching glob '{pattern}' against '{value}': {msg}"
            ))),
        }
    }

    /// Evaluates a string interpolation `expression`, caching the result.
    pub fn evaluate_expression(&mut self, expression: &str) -> Result<String> {
        let entry = self.expr_cache.entry(expression.to_string()).or_insert_with(|| {
            evaluate_interpolation(expression, &self.template_arguments).map_err(|e| e.to_string())
        });
        match entry {
            Ok(val) => Ok(val.clone()),
            Err(msg) => Err(TemplateError::processing(msg.clone())),
        }
    }
}

/// Registry of all built-in [`Transformation`] implementations.
pub struct TransformationRegistry {
    transformations: Vec<Box<dyn Transformation>>,
}

impl Default for TransformationRegistry {
    fn default() -> Self {
        Self::new()
    }
}

impl TransformationRegistry {
    pub fn new() -> Self {
        Self {
            transformations: vec![
                Box::new(StringReplaceTransformation),
                Box::new(RenameFileTransformation),
            ],
        }
    }

    pub fn find_transform_for_operation(
        &self,
        transformation: &TransformationDefinition,
    ) -> Option<&dyn Transformation> {
        self.transformations.iter().find(|t| t.can_execute(transformation)).map(Box::as_ref)
    }
}
