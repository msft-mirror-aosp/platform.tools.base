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

//! Kotlin-style string interpolation engine (`${var.method('arg')}`).
//!
//! Direct port of `StringInterpolationLexer.kt`, `StringInterpolationParser.kt`,
//! `StringInterpolationNode.kt`, `StringInterpolationEvaluator.kt`,
//! `StringInterpolationException.kt`, and all 7 method handlers.

pub mod evaluator;
pub mod handlers;
pub mod lexer;
pub mod parser;

use std::fmt;

pub use evaluator::{StringInterpolationEvaluator, evaluate_interpolation};
pub use handlers::{MethodHandler, find_method_handler};
pub use lexer::{StringInterpolationLexer, StringInterpolationToken, TokenType};
pub use parser::{
    IdentifierNode, InterpolationNode, MethodCallNode, StringInterpolationNode,
    StringInterpolationParser, StringLiteralNode, TemplateNode, TextNode,
};

/// Error returned when lexing, parsing, or evaluating a string interpolation expression.
///
/// Mirrors Kotlin `StringInterpolationException`:
/// `"Error evaluating expression '{expression}' at position {pos + 1}: {detail}"`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StringInterpolationError {
    pub expression: String,
    /// 0-based character position in `expression` (or `-1` for synthetic EOF sentinel).
    pub pos: isize,
    pub detail: String,
}

impl StringInterpolationError {
    pub fn new(expression: impl Into<String>, pos: isize, detail: impl Into<String>) -> Self {
        Self { expression: expression.into(), pos, detail: detail.into() }
    }
}

impl fmt::Display for StringInterpolationError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            f,
            "Error evaluating expression '{}' at position {}: {}",
            self.expression,
            self.pos + 1,
            self.detail
        )
    }
}

impl std::error::Error for StringInterpolationError {}
