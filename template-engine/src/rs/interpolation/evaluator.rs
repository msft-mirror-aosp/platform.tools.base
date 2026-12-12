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

//! Evaluator for string interpolation ASTs matching `StringInterpolationEvaluator.kt`.

use std::collections::HashMap;

use super::StringInterpolationError;
use super::handlers::{MethodHandler, find_method_handler};
use super::parser::{MethodCallNode, StringInterpolationNode, StringInterpolationParser};

/// Convenience helper to evaluate an interpolation `expression` against `variables`.
pub fn evaluate_interpolation(
    expression: &str,
    variables: &HashMap<String, String>,
) -> Result<String, StringInterpolationError> {
    StringInterpolationEvaluator::new(expression, variables).evaluate()
}

/// Evaluates string interpolation expressions given variable bindings (`name -> value`).
pub struct StringInterpolationEvaluator<'a> {
    expression: &'a str,
    variables: &'a HashMap<String, String>,
    find_handler: fn(&str) -> Option<&'static dyn MethodHandler>,
}

impl<'a> StringInterpolationEvaluator<'a> {
    pub fn new(expression: &'a str, variables: &'a HashMap<String, String>) -> Self {
        Self { expression, variables, find_handler: find_method_handler }
    }

    /// Creates an evaluator with a custom method handler lookup function.
    pub fn with_handler_lookup(
        expression: &'a str,
        variables: &'a HashMap<String, String>,
        find_handler: fn(&str) -> Option<&'static dyn MethodHandler>,
    ) -> Self {
        Self { expression, variables, find_handler }
    }

    /// Parses and evaluates `expression` with the current `variables`.
    pub fn evaluate(&self) -> Result<String, StringInterpolationError> {
        let mut parser = StringInterpolationParser::new(self.expression);
        let ast = parser.parse()?;
        self.evaluate_node(&StringInterpolationNode::Template(ast))
    }

    /// Evaluates a parsed [`StringInterpolationNode`] with the current `variables`.
    pub fn evaluate_node(
        &self,
        node: &StringInterpolationNode,
    ) -> Result<String, StringInterpolationError> {
        match node {
            StringInterpolationNode::Template(template) => {
                let mut out = String::new();
                for part in &template.parts {
                    out.push_str(&self.evaluate_node(part)?);
                }
                Ok(out)
            }
            StringInterpolationNode::Text(text) => Ok(text.text.clone()),
            StringInterpolationNode::Interpolation(interp) => {
                let mut value =
                    self.variables.get(&interp.identifier.name).cloned().ok_or_else(|| {
                        StringInterpolationError::new(
                            self.expression,
                            interp.identifier.start_token.start,
                            format!("Variable '{}' not found", interp.identifier.name),
                        )
                    })?;

                for method_call in &interp.method_calls {
                    value = self.apply_method_call(&value, method_call)?;
                }
                Ok(value)
            }
            other => Err(StringInterpolationError::new(
                self.expression,
                other.start_token().start,
                format!("Unexpected node type '{}' in evaluation", other.kotlin_type_name()),
            )),
        }
    }

    fn apply_method_call(
        &self,
        target: &str,
        method_call: &MethodCallNode,
    ) -> Result<String, StringInterpolationError> {
        let Some(handler) = (self.find_handler)(&method_call.method_name) else {
            return Err(StringInterpolationError::new(
                self.expression,
                method_call.start_token.start,
                format!("Unknown method '{}'", method_call.method_name),
            ));
        };

        let expected = handler.arg_count();
        if expected != method_call.arguments.len() {
            return Err(StringInterpolationError::new(
                self.expression,
                method_call.start_token.start,
                format!("Method '{}' expects {} arguments", method_call.method_name, expected),
            ));
        }

        let mut evaluated_args = Vec::with_capacity(method_call.arguments.len());
        for arg in &method_call.arguments {
            evaluated_args.push(self.evaluate_argument(arg)?);
        }
        Ok(handler.evaluate(target, &evaluated_args))
    }

    fn evaluate_argument(
        &self,
        arg: &StringInterpolationNode,
    ) -> Result<String, StringInterpolationError> {
        match arg {
            StringInterpolationNode::StringLiteral(lit) => Ok(lit.text.clone()),
            StringInterpolationNode::Identifier(id) => {
                self.variables.get(&id.name).cloned().ok_or_else(|| {
                    StringInterpolationError::new(
                        self.expression,
                        id.start_token.start,
                        format!("Variable '{}' not found", id.name),
                    )
                })
            }
            other => Err(StringInterpolationError::new(
                self.expression,
                other.start_token().start,
                format!("Unsupported node type '{}'", other.kotlin_type_name()),
            )),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn vars(pairs: &[(&str, &str)]) -> HashMap<String, String> {
        pairs.iter().map(|(k, v)| ((*k).to_string(), (*v).to_string())).collect()
    }

    #[test]
    fn evaluate_simple_and_multiple_interpolations() {
        let v = vars(&[("first", "Hello"), ("second", "World")]);
        assert_eq!(evaluate_interpolation("${first}, ${second}!", &v).unwrap(), "Hello, World!");
    }

    #[test]
    fn evaluate_chained_methods_and_identifier_args() {
        let v = vars(&[("pkg", "Com.Example.App"), ("sep", "/")]);
        assert_eq!(
            evaluate_interpolation("${pkg.toLower().replace('.', sep)}", &v).unwrap(),
            "com/example/app"
        );
    }

    #[test]
    fn evaluate_missing_variable_error() {
        let v = vars(&[]);
        let err = evaluate_interpolation("hi ${missing}", &v).unwrap_err();
        assert_eq!(
            err.to_string(),
            "Error evaluating expression 'hi ${missing}' at position 6: Variable 'missing' not found"
        );
    }

    #[test]
    fn evaluate_missing_argument_variable_error() {
        let v = vars(&[("x", "abc")]);
        let err = evaluate_interpolation("${x.replace('a', missingArg)}", &v).unwrap_err();
        assert_eq!(
            err.to_string(),
            "Error evaluating expression '${x.replace('a', missingArg)}' at position 18: Variable 'missingArg' not found"
        );
    }

    #[test]
    fn evaluate_unknown_method_error() {
        let v = vars(&[("x", "abc")]);
        let err = evaluate_interpolation("${x.noSuchMethod()}", &v).unwrap_err();
        assert_eq!(
            err.to_string(),
            "Error evaluating expression '${x.noSuchMethod()}' at position 4: Unknown method 'noSuchMethod'"
        );
    }

    #[test]
    fn evaluate_wrong_arg_count_error() {
        let v = vars(&[("x", "abc")]);
        let err = evaluate_interpolation("${x.replace('a')}", &v).unwrap_err();
        assert_eq!(
            err.to_string(),
            "Error evaluating expression '${x.replace('a')}' at position 4: Method 'replace' expects 2 arguments"
        );

        let err2 = evaluate_interpolation("${x.toLower('extra')}", &v).unwrap_err();
        assert_eq!(
            err2.to_string(),
            "Error evaluating expression '${x.toLower('extra')}' at position 4: Method 'toLower' expects 0 arguments"
        );
    }

    #[test]
    fn evaluate_all_seven_handlers_in_expressions() {
        let v = vars(&[("app", "My Cool-App"), ("pkg", "com.class.in"), ("prop", " a=b:c\n")]);
        assert_eq!(evaluate_interpolation("${app.toJavaClassName()}", &v).unwrap(), "MyCoolApp");
        assert_eq!(
            evaluate_interpolation("${app.toAndroidPackageSegment()}", &v).unwrap(),
            "mycool_app"
        );
        assert_eq!(
            evaluate_interpolation("${app.toJavaPackageSegment()}", &v).unwrap(),
            "mycool_app"
        );
        assert_eq!(
            evaluate_interpolation("${pkg.toKotlinIdentifier()}", &v).unwrap(),
            "com.`class`.`in`"
        );
        assert_eq!(
            evaluate_interpolation("${prop.toJavaPropertyValue()}", &v).unwrap(),
            "\\ a\\=b\\:c\\n"
        );
    }

    #[test]
    fn evaluate_unexpected_node_type_error() {
        let v = vars(&[]);
        let eval = StringInterpolationEvaluator::new("${x}", &v);
        let tok = super::super::lexer::StringInterpolationToken::new(
            super::super::lexer::TokenType::Identifier,
            "x",
            2,
            3,
        );
        let node = StringInterpolationNode::Identifier(super::super::parser::IdentifierNode {
            start_token: tok.clone(),
            end_token: tok,
            name: "x".to_string(),
        });
        let err = eval.evaluate_node(&node).unwrap_err();
        assert_eq!(
            err.to_string(),
            "Error evaluating expression '${x}' at position 3: Unexpected node type 'IdentifierNode' in evaluation"
        );
    }
}
