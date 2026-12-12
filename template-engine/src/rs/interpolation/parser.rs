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

//! AST nodes and parser for string interpolation expressions matching
//! `StringInterpolationNode.kt` and `StringInterpolationParser.kt`.

use super::StringInterpolationError;
use super::lexer::{StringInterpolationLexer, StringInterpolationToken, TokenType};

/// AST node for a parsed string interpolation expression.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum StringInterpolationNode {
    Template(TemplateNode),
    Text(TextNode),
    StringLiteral(StringLiteralNode),
    Identifier(IdentifierNode),
    MethodCall(MethodCallNode),
    Interpolation(InterpolationNode),
}

impl StringInterpolationNode {
    pub fn start_token(&self) -> &StringInterpolationToken {
        match self {
            Self::Template(n) => &n.start_token,
            Self::Text(n) => &n.start_token,
            Self::StringLiteral(n) => &n.start_token,
            Self::Identifier(n) => &n.start_token,
            Self::MethodCall(n) => &n.start_token,
            Self::Interpolation(n) => &n.start_token,
        }
    }

    pub fn end_token(&self) -> &StringInterpolationToken {
        match self {
            Self::Template(n) => &n.end_token,
            Self::Text(n) => &n.end_token,
            Self::StringLiteral(n) => &n.end_token,
            Self::Identifier(n) => &n.end_token,
            Self::MethodCall(n) => &n.end_token,
            Self::Interpolation(n) => &n.end_token,
        }
    }

    /// Returns the Kotlin simple class name used in evaluator error messages.
    pub fn kotlin_type_name(&self) -> &'static str {
        match self {
            Self::Template(_) => "TemplateNode",
            Self::Text(_) => "TextNode",
            Self::StringLiteral(_) => "StringLiteralNode",
            Self::Identifier(_) => "IdentifierNode",
            Self::MethodCall(_) => "MethodCallNode",
            Self::Interpolation(_) => "InterpolationNode",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TextNode {
    pub start_token: StringInterpolationToken,
    pub end_token: StringInterpolationToken,
    pub text: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StringLiteralNode {
    pub start_token: StringInterpolationToken,
    pub end_token: StringInterpolationToken,
    pub text: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct IdentifierNode {
    pub start_token: StringInterpolationToken,
    pub end_token: StringInterpolationToken,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MethodCallNode {
    pub start_token: StringInterpolationToken,
    pub end_token: StringInterpolationToken,
    pub method_name: String,
    pub arguments: Vec<StringInterpolationNode>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct InterpolationNode {
    pub start_token: StringInterpolationToken,
    pub end_token: StringInterpolationToken,
    pub identifier: IdentifierNode,
    pub method_calls: Vec<MethodCallNode>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TemplateNode {
    pub start_token: StringInterpolationToken,
    pub end_token: StringInterpolationToken,
    pub parts: Vec<StringInterpolationNode>,
}

/// Parser for Kotlin-style string interpolation expressions.
pub struct StringInterpolationParser {
    expression_text: String,
    pos: usize,
    tokens: Vec<StringInterpolationToken>,
}

impl StringInterpolationParser {
    pub fn new(expression_text: impl Into<String>) -> Self {
        Self { expression_text: expression_text.into(), pos: 0, tokens: Vec::new() }
    }

    fn peek(&self) -> StringInterpolationToken {
        self.tokens
            .get(self.pos)
            .cloned()
            .unwrap_or_else(|| StringInterpolationToken::new(TokenType::Eof, "", -1, -1))
    }

    fn consume(&mut self) -> StringInterpolationToken {
        let tok = self
            .tokens
            .get(self.pos)
            .cloned()
            .unwrap_or_else(|| StringInterpolationToken::new(TokenType::Eof, "", -1, -1));
        self.pos += 1;
        tok
    }

    fn consume_expected(
        &mut self,
        expected: TokenType,
    ) -> Result<StringInterpolationToken, StringInterpolationError> {
        let t = self.peek();
        if t.token_type == expected {
            return Ok(self.consume());
        }
        Err(StringInterpolationError::new(
            &self.expression_text,
            t.start,
            format!("Expected {expected} but got {}", t.token_type),
        ))
    }

    /// Parses `expression_text` into a [`TemplateNode`].
    pub fn parse(&mut self) -> Result<TemplateNode, StringInterpolationError> {
        let mut lexer = StringInterpolationLexer::new(&self.expression_text);
        self.pos = 0;
        self.tokens = lexer.tokenize()?;

        let start_token = self.peek();
        let mut parts = Vec::new();
        while self.peek().token_type != TokenType::Eof {
            let t = self.peek();
            match t.token_type {
                TokenType::Text => {
                    let text_token = self.consume();
                    let text = text_token.value.clone();
                    parts.push(StringInterpolationNode::Text(TextNode {
                        start_token: text_token.clone(),
                        end_token: text_token,
                        text,
                    }));
                }
                TokenType::StartInterpolation => {
                    parts.push(StringInterpolationNode::Interpolation(self.parse_interpolation()?));
                }
                _ => {
                    return Err(StringInterpolationError::new(
                        &self.expression_text,
                        t.start,
                        format!("Unexpected token outside interpolation: {}", t.token_type),
                    ));
                }
            }
        }
        let end_token = self.peek();
        Ok(TemplateNode { start_token, end_token, parts })
    }

    fn parse_interpolation(&mut self) -> Result<InterpolationNode, StringInterpolationError> {
        let start_token = self.consume_expected(TokenType::StartInterpolation)?;
        let id_token = self.consume_expected(TokenType::Identifier)?;
        let id_name = id_token.value.clone();
        let identifier =
            IdentifierNode { start_token: id_token.clone(), end_token: id_token, name: id_name };
        let mut method_calls = Vec::new();

        while self.peek().token_type == TokenType::Dot {
            let dot_token = self.consume_expected(TokenType::Dot)?;
            let method_token = self.consume_expected(TokenType::Identifier)?;
            self.consume_expected(TokenType::OpenParen)?;
            let mut args = Vec::new();
            if self.peek().token_type != TokenType::CloseParen {
                args.push(self.parse_argument()?);
                while self.peek().token_type == TokenType::Comma {
                    self.consume_expected(TokenType::Comma)?;
                    args.push(self.parse_argument()?);
                }
            }
            let close_paren_token = self.consume_expected(TokenType::CloseParen)?;
            method_calls.push(MethodCallNode {
                start_token: dot_token,
                end_token: close_paren_token,
                method_name: method_token.value,
                arguments: args,
            });
        }

        let end_token = self.consume_expected(TokenType::EndInterpolation)?;
        Ok(InterpolationNode { start_token, end_token, identifier, method_calls })
    }

    fn parse_argument(&mut self) -> Result<StringInterpolationNode, StringInterpolationError> {
        let t = self.peek();
        match t.token_type {
            TokenType::StringLiteral => {
                let token = self.consume();
                let text = token.value.clone();
                Ok(StringInterpolationNode::StringLiteral(StringLiteralNode {
                    start_token: token.clone(),
                    end_token: token,
                    text,
                }))
            }
            TokenType::Identifier => {
                let token = self.consume();
                let name = token.value.clone();
                Ok(StringInterpolationNode::Identifier(IdentifierNode {
                    start_token: token.clone(),
                    end_token: token,
                    name,
                }))
            }
            _ => Err(StringInterpolationError::new(
                &self.expression_text,
                t.start,
                format!("Expected argument but got {}", t.token_type),
            )),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_chained_methods() {
        let ast =
            StringInterpolationParser::new("prefix-${pkg.toLower().replace('.', '/')}-suffix")
                .parse()
                .unwrap();
        assert_eq!(ast.parts.len(), 3);
        match &ast.parts[1] {
            StringInterpolationNode::Interpolation(interp) => {
                assert_eq!(interp.identifier.name, "pkg");
                assert_eq!(interp.method_calls.len(), 2);
                assert_eq!(interp.method_calls[0].method_name, "toLower");
                assert!(interp.method_calls[0].arguments.is_empty());
                assert_eq!(interp.method_calls[1].method_name, "replace");
                assert_eq!(interp.method_calls[1].arguments.len(), 2);
            }
            other => panic!("Expected Interpolation, got {other:?}"),
        }
    }

    #[test]
    fn parse_missing_closing_brace_error() {
        let err = StringInterpolationParser::new("${foo").parse().unwrap_err();
        assert_eq!(
            err.to_string(),
            "Error evaluating expression '${foo' at position 6: Expected END_INTERPOLATION but got EOF"
        );
    }

    #[test]
    fn parse_empty_interpolation_error() {
        let err = StringInterpolationParser::new("${}").parse().unwrap_err();
        assert_eq!(
            err.to_string(),
            "Error evaluating expression '${}' at position 3: Expected IDENTIFIER but got END_INTERPOLATION"
        );
    }

    #[test]
    fn parse_invalid_argument_error() {
        let err = StringInterpolationParser::new("${foo.replace(,)}").parse().unwrap_err();
        assert_eq!(
            err.to_string(),
            "Error evaluating expression '${foo.replace(,)}' at position 15: Expected argument but got COMMA"
        );
    }

    #[test]
    fn parse_missing_parens_and_method_name_errors() {
        let err1 = StringInterpolationParser::new("${foo.toLower}").parse().unwrap_err();
        assert_eq!(
            err1.to_string(),
            "Error evaluating expression '${foo.toLower}' at position 14: Expected OPEN_PAREN but got END_INTERPOLATION"
        );

        let err2 = StringInterpolationParser::new("${foo.toLower(}").parse().unwrap_err();
        assert_eq!(
            err2.to_string(),
            "Error evaluating expression '${foo.toLower(}' at position 15: Expected argument but got END_INTERPOLATION"
        );

        let err3 = StringInterpolationParser::new("${foo.}").parse().unwrap_err();
        assert_eq!(
            err3.to_string(),
            "Error evaluating expression '${foo.}' at position 7: Expected IDENTIFIER but got END_INTERPOLATION"
        );
    }
}
