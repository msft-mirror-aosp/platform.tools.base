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

//! Template definition JSON parser matching `TemplateDefinitionParser.kt` and
//! `TemplateListBuilder.kt`'s `parseMetadata`.

use crate::definition::{
    FileSelector, SchemaVersion, SourceLocation, TemplateArgument, TemplateDependency,
    TemplateMetadata, TransformationDefinition,
};
use crate::error::{Result, TemplateError};
use crate::sink::{Severity, TemplateMessageSink, log_message};
use crate::utils::json::{JsonElement, parse_json};

/// Helper for extracting fields from a `template-definition.json` document while
/// reporting errors and warnings with 0-based line numbers to a [`TemplateMessageSink`].
pub struct TemplateDefinitionParser<'a> {
    message_sink: &'a mut dyn TemplateMessageSink,
    relative_path: String,
}

impl<'a> TemplateDefinitionParser<'a> {
    /// Creates a new parser for `relative_path` writing diagnostics to `message_sink`.
    pub fn new(
        message_sink: &'a mut dyn TemplateMessageSink,
        relative_path: impl Into<String>,
    ) -> Self {
        Self { message_sink, relative_path: relative_path.into() }
    }

    /// Returns the relative path of the JSON file being parsed.
    pub fn relative_path(&self) -> &str {
        &self.relative_path
    }

    /// Returns a mandatory JSON object member, or logs an error and returns `None`.
    pub fn get_mandatory_object<'b>(
        &mut self,
        obj: &'b JsonElement,
        member_name: &str,
    ) -> Option<&'b JsonElement> {
        match obj.get(member_name) {
            Some(child) if child.as_object().is_some() => Some(child),
            _ => {
                self.add_error_at_line(
                    obj.line_number,
                    &format!("Json object does not contain member named '{member_name}'"),
                );
                None
            }
        }
    }

    /// Returns a mandatory JSON string member, or logs an error and returns `None`.
    pub fn get_mandatory_string<'b>(
        &mut self,
        obj: &'b JsonElement,
        member_name: &str,
    ) -> Option<&'b str> {
        match obj.get(member_name).and_then(JsonElement::as_str) {
            Some(s) => Some(s),
            None => {
                self.add_error_at_line(
                    obj.line_number,
                    &format!("Json object does not contain member named '{member_name}'"),
                );
                None
            }
        }
    }

    /// Returns an optional JSON string member without emitting diagnostics if absent.
    pub fn get_optional_string<'b>(
        &self,
        obj: &'b JsonElement,
        member_name: &str,
    ) -> Option<&'b str> {
        obj.get(member_name).and_then(JsonElement::as_str)
    }

    /// Returns a mandatory non-empty JSON string member, or logs an error and returns `None`.
    pub fn get_mandatory_non_empty_string<'b>(
        &mut self,
        obj: &'b JsonElement,
        member_name: &str,
    ) -> Option<&'b str> {
        let Some(value) = obj.get(member_name).and_then(JsonElement::as_str) else {
            self.add_error_at_line(
                obj.line_number,
                &format!("Json object does not contain member named '{member_name}'"),
            );
            return None;
        };
        if value.is_empty() {
            self.add_error_at_line(
                obj.line_number,
                &format!("Json object member '{member_name}' cannot be empty"),
            );
            return None;
        }
        Some(value)
    }

    /// Converts a [`JsonElement`]'s line number into a [`SourceLocation`].
    pub fn to_source_location(&self, element: &JsonElement) -> SourceLocation {
        SourceLocation::file(self.relative_path.clone(), element.line_number)
    }

    /// Records an error at `element.line_number` (0-based, matching `TemplateDefinitionParser.kt`).
    pub fn add_error(&mut self, element: &JsonElement, message: &str) {
        self.add_error_at_line(element.line_number, message);
    }

    /// Records a warning at `element.line_number` (0-based, matching `TemplateDefinitionParser.kt`).
    pub fn add_warning(&mut self, element: &JsonElement, message: &str) {
        let path = self.relative_path.as_str();
        let line = element.line_number;
        log_message(self.message_sink, Severity::Warn, || format!("{path}:{line}: {message}"));
    }

    fn add_error_at_line(&mut self, line_number: usize, message: &str) {
        let path = self.relative_path.as_str();
        log_message(self.message_sink, Severity::Error, || {
            format!("{path}:{line_number}: {message}")
        });
    }

    /// Parses a `selector` object inside a transformation definition (matching `Transformation.parseSelector`).
    pub fn parse_selector(&mut self, obj: &JsonElement) -> Option<FileSelector> {
        let selector_obj = self.get_mandatory_object(obj, "selector")?;
        if selector_obj.has("glob") {
            let pattern = self.get_mandatory_string(selector_obj, "glob")?;
            Some(FileSelector::Glob(pattern.to_string()))
        } else {
            self.add_error(selector_obj, "Unknown selector: Only `glob` is supported");
            None
        }
    }

    /// Parses a full `template-definition.json` string into [`TemplateMetadata`],
    /// matching `TemplateListBuilderImpl.parseMetadata`.
    pub fn parse_metadata(&mut self, json: &str) -> Result<Option<TemplateMetadata>> {
        let json_doc = parse_json(json)?;
        if json_doc.as_object().is_none() {
            self.add_error(&json_doc, "Top-level element should be a json object");
            return Ok(None);
        }

        let Some(name) = self.get_mandatory_string(&json_doc, "name").map(str::to_string) else {
            return Ok(None);
        };
        let Some(short_name) =
            self.get_mandatory_string(&json_doc, "short-name").map(str::to_string)
        else {
            return Ok(None);
        };

        let mut tags = Vec::new();
        if let Some(tag_items) = json_doc.get("tags").and_then(JsonElement::as_array) {
            for item in tag_items {
                if let Some(tag) = item.as_str() {
                    tags.push(tag.to_string());
                } else {
                    self.add_warning(item, "Ignoring tag because it is not a string");
                }
            }
        }

        let mut arguments = Vec::new();
        if let Some(arg_items) = json_doc.get("arguments").and_then(JsonElement::as_array) {
            for step_json in arg_items {
                if step_json.as_object().is_none() {
                    self.add_error(step_json, "Json object expected");
                    continue;
                }
                let Some(id) = step_json.get("id").and_then(JsonElement::as_str) else {
                    continue;
                };
                let Some(default_value) =
                    step_json.get("default-value").and_then(JsonElement::as_str)
                else {
                    continue;
                };
                arguments.push(TemplateArgument {
                    source_location: self.to_source_location(step_json),
                    id: id.to_string(),
                    default_value: default_value.to_string(),
                });
            }
        }

        let mut dependencies = Vec::new();
        if let Some(dep_items) = json_doc.get("dependencies").and_then(JsonElement::as_array) {
            for step_json in dep_items {
                if step_json.as_object().is_none() {
                    self.add_error(step_json, "Json object expected");
                    continue;
                }
                let Some(sdk) = step_json.get("sdk-package").and_then(JsonElement::as_str) else {
                    self.add_error(step_json, "'sdk-package' expected");
                    continue;
                };
                dependencies.push(TemplateDependency {
                    source_location: self.to_source_location(step_json),
                    sdk_package: sdk.to_string(),
                });
            }
        }

        let mut transformations = Vec::new();
        if let Some(step_array) = json_doc.get("transformations").and_then(JsonElement::as_array) {
            for item in step_array {
                if item.as_object().is_some()
                    && let Some(def) = self.parse_transformation(item)?
                {
                    transformations.push(def);
                }
            }
        }

        let schema_version = self
            .get_optional_string(&json_doc, "schema-version")
            .map(SchemaVersion::parse)
            .unwrap_or(SchemaVersion::IMPLICIT_VERSION);

        Ok(Some(TemplateMetadata {
            source_location: self.to_source_location(&json_doc),
            name,
            short_name,
            tags,
            arguments,
            dependencies,
            transformations,
            schema_version,
        }))
    }

    fn parse_transformation(
        &mut self,
        step_obj: &JsonElement,
    ) -> Result<Option<TransformationDefinition>> {
        let parsed = if step_obj.has("string-replace") {
            self.parse_string_replace(step_obj)
        } else if step_obj.has("rename-file") {
            self.parse_rename_file(step_obj)?
        } else {
            None
        };

        if parsed.is_none() {
            // Matches Kotlin `registry.findTransformForJsonField(stepObj)?.parseJson(...) ?: parser.addWarning(...)`
            self.add_warning(step_obj, "Ignoring unknown transformation");
        }
        Ok(parsed)
    }

    fn parse_string_replace(&mut self, step_obj: &JsonElement) -> Option<TransformationDefinition> {
        let replace_obj = self.get_mandatory_object(step_obj, "string-replace")?;
        let selector = self.parse_selector(replace_obj)?;
        let from = self.get_mandatory_non_empty_string(replace_obj, "from")?.to_string();
        let to = self.get_mandatory_string(replace_obj, "to")?.to_string();
        Some(TransformationDefinition::StringReplace {
            source_location: self.to_source_location(replace_obj),
            selector,
            from,
            to,
        })
    }

    fn parse_rename_file(
        &mut self,
        step_obj: &JsonElement,
    ) -> Result<Option<TransformationDefinition>> {
        let Some(replace_obj) = self.get_mandatory_object(step_obj, "rename-file") else {
            return Ok(None);
        };
        let Some(selector) = self.parse_selector(replace_obj) else {
            return Ok(None);
        };
        let Some(source_path) =
            self.get_mandatory_string(replace_obj, "source-path").map(str::to_string)
        else {
            return Ok(None);
        };
        let Some(target_path) =
            self.get_mandatory_string(replace_obj, "target-path").map(str::to_string)
        else {
            return Ok(None);
        };
        if source_path.is_empty() {
            return Err(TemplateError::processing("'sourcePath' string cannot be empty"));
        }
        Ok(Some(TransformationDefinition::RenameFile {
            source_location: self.to_source_location(replace_obj),
            selector,
            source_path,
            target_path,
        }))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::sink::DefaultTemplateMessageSink;

    #[test]
    fn parse_valid_metadata() {
        let json = r#"{
  "name": "Empty Views Activity",
  "short-name": "empty-views",
  "schema-version": "0.1",
  "tags": ["android", "views"],
  "arguments": [
    { "id": "appName", "default-value": "My App" }
  ],
  "dependencies": [
    { "sdk-package": "platforms;android-35" }
  ],
  "transformations": [
    {
      "string-replace": {
        "selector": { "glob": "*.kt" },
        "from": "Old",
        "to": "${appName}"
      }
    },
    {
      "rename-file": {
        "selector": { "glob": "**/*.kt" },
        "source-path": "com/example",
        "target-path": "com/new"
      }
    }
  ]
}"#;
        let mut sink = DefaultTemplateMessageSink::new_silent(Severity::Debug);
        let mut parser =
            TemplateDefinitionParser::new(&mut sink, "t/.template/template-definition.json");
        let meta = parser.parse_metadata(json).unwrap().unwrap();
        assert!(!sink.has_errors());
        assert_eq!(meta.name, "Empty Views Activity");
        assert_eq!(meta.short_name, "empty-views");
        assert_eq!(meta.schema_version, SchemaVersion::new(0, 1, None));
        assert_eq!(meta.tags, vec!["android", "views"]);
        assert_eq!(meta.arguments.len(), 1);
        assert_eq!(meta.arguments[0].id, "appName");
        assert_eq!(meta.dependencies.len(), 1);
        assert_eq!(meta.dependencies[0].sdk_package, "platforms;android-35");
        assert_eq!(meta.transformations.len(), 2);
    }

    #[test]
    fn reports_top_level_not_object() {
        let mut sink = DefaultTemplateMessageSink::new_silent(Severity::Debug);
        let mut parser = TemplateDefinitionParser::new(&mut sink, "def.json");
        let res = parser.parse_metadata("[]").unwrap();
        assert!(res.is_none());
        assert!(sink.has_errors());
        assert_eq!(
            sink.messages()[0].message,
            "def.json:0: Top-level element should be a json object"
        );
    }

    #[test]
    fn reports_missing_mandatory_fields() {
        let mut sink = DefaultTemplateMessageSink::new_silent(Severity::Debug);
        let mut parser = TemplateDefinitionParser::new(&mut sink, "def.json");
        let res = parser.parse_metadata(r#"{"name": "Only Name"}"#).unwrap();
        assert!(res.is_none());
        assert_eq!(
            sink.messages()[0].message,
            "def.json:0: Json object does not contain member named 'short-name'"
        );
    }

    #[test]
    fn reports_non_string_tag_warning_and_unknown_transformation() {
        let json = r#"{
  "name": "T",
  "short-name": "t",
  "tags": ["ok", 123],
  "transformations": [
    { "unknown-op": {} }
  ]
}"#;
        let mut sink = DefaultTemplateMessageSink::new_silent(Severity::Debug);
        let mut parser = TemplateDefinitionParser::new(&mut sink, "def.json");
        let meta = parser.parse_metadata(json).unwrap().unwrap();
        assert!(!sink.has_errors());
        assert_eq!(meta.tags, vec!["ok"]);
        assert!(meta.transformations.is_empty());
        assert_eq!(sink.messages().len(), 2);
        assert_eq!(sink.messages()[0].severity, Severity::Warn);
        assert_eq!(
            sink.messages()[0].message,
            "def.json:3: Ignoring tag because it is not a string"
        );
        assert_eq!(sink.messages()[1].severity, Severity::Warn);
        assert_eq!(sink.messages()[1].message, "def.json:5: Ignoring unknown transformation");
    }

    #[test]
    fn reports_empty_from_and_unknown_selector() {
        let json = r#"{
  "name": "T",
  "short-name": "t",
  "transformations": [
    {
      "string-replace": {
        "selector": { "glob": "*.kt" },
        "from": "",
        "to": "x"
      }
    },
    {
      "string-replace": {
        "selector": { "regex": ".*" },
        "from": "a",
        "to": "b"
      }
    }
  ]
}"#;
        let mut sink = DefaultTemplateMessageSink::new_silent(Severity::Debug);
        let mut parser = TemplateDefinitionParser::new(&mut sink, "def.json");
        let _ = parser.parse_metadata(json).unwrap();
        assert!(sink.has_errors());
        assert!(
            sink.messages()
                .iter()
                .any(|m| m.message == "def.json:5: Json object member 'from' cannot be empty")
        );
        assert!(
            sink.messages()
                .iter()
                .any(|m| m.message == "def.json:13: Unknown selector: Only `glob` is supported")
        );
    }

    #[test]
    fn reports_bad_dependency_entries() {
        let json = r#"{
  "name": "T",
  "short-name": "t",
  "dependencies": [
    "not-an-object",
    { "wrong-key": "x" }
  ]
}"#;
        let mut sink = DefaultTemplateMessageSink::new_silent(Severity::Debug);
        let mut parser = TemplateDefinitionParser::new(&mut sink, "def.json");
        let meta = parser.parse_metadata(json).unwrap().unwrap();
        assert!(meta.dependencies.is_empty());
        assert!(sink.has_errors());
        assert_eq!(sink.messages()[0].message, "def.json:4: Json object expected");
        assert_eq!(sink.messages()[1].message, "def.json:5: 'sdk-package' expected");
    }

    #[test]
    fn defaults_schema_version_and_skips_incomplete_arguments() {
        let json = r#"{
  "name": "T",
  "short-name": "t",
  "arguments": [
    "bad",
    { "id": "onlyId" },
    { "default-value": "onlyDefault" },
    { "id": "ok", "default-value": "val" }
  ]
}"#;
        let mut sink = DefaultTemplateMessageSink::new_silent(Severity::Debug);
        let mut parser = TemplateDefinitionParser::new(&mut sink, "def.json");
        let meta = parser.parse_metadata(json).unwrap().unwrap();
        assert_eq!(meta.schema_version, SchemaVersion::IMPLICIT_VERSION);
        assert_eq!(meta.arguments.len(), 1);
        assert_eq!(meta.arguments[0].id, "ok");
        assert_eq!(sink.messages().len(), 1);
        assert_eq!(sink.messages()[0].message, "def.json:4: Json object expected");
    }

    #[test]
    fn rename_file_empty_source_path_returns_error() {
        let json = r#"{
  "name": "T",
  "short-name": "t",
  "transformations": [
    {
      "rename-file": {
        "selector": { "glob": "*.kt" },
        "source-path": "",
        "target-path": "b"
      }
    }
  ]
}"#;
        let mut sink = DefaultTemplateMessageSink::new_silent(Severity::Debug);
        let mut parser = TemplateDefinitionParser::new(&mut sink, "def.json");
        let err = parser.parse_metadata(json).unwrap_err();
        assert_eq!(err.to_string(), "'sourcePath' string cannot be empty");
    }
}
