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

//! `TemplateEngine` trait and `TemplateEngineImpl` matching `TemplateEngine.kt` and
//! `TemplateEngineImpl.kt`.

use std::collections::HashMap;

use crate::definition::{SchemaVersion, TemplateDefinition, TemplateDependency, TemplateFile};
use crate::dependency::DependencyInstaller;
use crate::error::Result;
use crate::loader::with_loader;
use crate::sink::{Severity, TemplateMessageSink, log_message};
use crate::storage::TemplateFileStorage;
use crate::transformations::{
    TemplateFileContentProcessor, TransformationContext, TransformationRegistry,
};

/// Interface for processing a [`TemplateDefinition`] and its files, applying transformations
/// and writing output (or simulating in dry-run mode).
pub trait TemplateEngine {
    /// Processes all files of `template`, evaluating argument defaults, installing SDK
    /// dependencies, executing transformations, and saving output files.
    ///
    /// Arguments are passed as ordered `(key, value)` slices to preserve insertion order
    /// (matching Kotlin `LinkedHashMap` formatting).
    fn process_template(
        &mut self,
        template: &TemplateDefinition,
        predefined_arguments: &[(String, String)],
        explicit_arguments: &[(String, String)],
    );
}

/// Core implementation of [`TemplateEngine`] matching `TemplateEngineImpl.kt`.
pub struct TemplateEngineImpl<'a> {
    message_sink: &'a mut dyn TemplateMessageSink,
    registry: &'a TransformationRegistry,
    file_storage: Box<dyn TemplateFileStorage + 'a>,
    dependency_installer: Box<dyn DependencyInstaller + 'a>,
}

impl<'a> TemplateEngineImpl<'a> {
    pub(crate) fn new(
        message_sink: &'a mut dyn TemplateMessageSink,
        registry: &'a TransformationRegistry,
        file_storage: Box<dyn TemplateFileStorage + 'a>,
        dependency_installer: Box<dyn DependencyInstaller + 'a>,
    ) -> Self {
        Self { message_sink, registry, file_storage, dependency_installer }
    }

    fn has_errors(&self) -> bool {
        self.message_sink.has_errors()
    }

    fn max_schema_version_supported(&self) -> SchemaVersion {
        SchemaVersion::IMPLICIT_VERSION
    }

    fn process_template_worker(
        &mut self,
        template: &TemplateDefinition,
        predefined_arguments: &[(String, String)],
        explicit_arguments: &[(String, String)],
    ) {
        log_message(self.message_sink, Severity::Info, || {
            format!("Processing template '{}'", template.short_name())
        });

        self.check_schema_version(template);
        if self.has_errors() {
            return;
        }

        if let Err(err) = self.file_storage.check_destination_directory_is_empty() {
            log_message(self.message_sink, Severity::Error, || {
                format!("Cannot create template: {}", err.concat_messages())
            });
            return;
        }

        let mut transformation_context =
            self.create_transformation_context(template, predefined_arguments, explicit_arguments);
        if self.has_errors() {
            return;
        }

        for dependency in &template.metadata.dependencies {
            self.install_sdk_dependency(&mut transformation_context, dependency);
        }
        if self.has_errors() {
            return;
        }

        let new_files = match self.process_template_files(template, &mut transformation_context) {
            Ok(files) => files,
            Err(err) => {
                log_message(self.message_sink, Severity::Error, || {
                    format!("Error reading template files: {}", err.concat_messages())
                });
                return;
            }
        };
        if self.has_errors() {
            return;
        }

        if let Err(err) = self.file_storage.check_destination_directory_is_empty() {
            log_message(self.message_sink, Severity::Error, || {
                format!("Error creating template directory: {}", err.concat_messages())
            });
            return;
        }

        for template_file in &new_files {
            if let Err(err) = self.file_storage.save_file(self.message_sink, template_file) {
                log_message(self.message_sink, Severity::Error, || {
                    format!(
                        "Template file '{}': Error saving template file: {}",
                        template_file.relative_path,
                        err.concat_messages()
                    )
                });
            }
        }
    }

    fn check_schema_version(&mut self, template: &TemplateDefinition) {
        let max_ver = self.max_schema_version_supported();
        if template.metadata.schema_version > max_ver {
            log_message(self.message_sink, Severity::Error, || {
                format!(
                    "Template '{}' uses schema version '{}', but the current template engine only support versions up to '{}'. Use \"android update\" to update to the latest template engine.",
                    template.short_name(),
                    template.metadata.schema_version,
                    max_ver
                )
            });
        }
    }

    fn create_transformation_context(
        &mut self,
        template: &TemplateDefinition,
        predefined_arguments: &[(String, String)],
        explicit_arguments: &[(String, String)],
    ) -> TransformationContext<'a> {
        let effective = self.create_effective_argument_values(
            template,
            predefined_arguments,
            explicit_arguments,
        );
        let map: HashMap<String, String> = effective.into_iter().collect();
        TransformationContext::new(self.registry, map)
    }

    fn create_effective_argument_values(
        &mut self,
        template: &TemplateDefinition,
        predefined_arguments: &[(String, String)],
        explicit_arguments: &[(String, String)],
    ) -> Vec<(String, String)> {
        let explicit_map: HashMap<&str, &str> =
            explicit_arguments.iter().map(|(k, v)| (k.as_str(), v.as_str())).collect();

        let mut ordered: Vec<(String, String)> = Vec::new();
        for (k, v) in predefined_arguments {
            insert_ordered(&mut ordered, k.clone(), v.clone());
        }

        for arg_def in &template.metadata.arguments {
            let value = if let Some(&explicit_val) = explicit_map.get(arg_def.id.as_str()) {
                explicit_val.to_string()
            } else {
                let mut default_vars: HashMap<String, String> = template
                    .metadata
                    .arguments
                    .iter()
                    .map(|a| (a.id.clone(), a.default_value.clone()))
                    .collect();
                for (k, v) in explicit_arguments {
                    default_vars.insert(k.clone(), v.clone());
                }
                default_vars.remove(&arg_def.id);

                let mut ctx = TransformationContext::new(self.registry, default_vars);
                match ctx.evaluate_expression(&arg_def.default_value) {
                    Ok(evaluated) => evaluated,
                    Err(err) => {
                        log_message(self.message_sink, Severity::Error, || {
                            format!(
                                "{}: Error evaluating default expression for argument '{}': {}",
                                arg_def.source_location,
                                arg_def.id,
                                err.concat_messages()
                            )
                        });
                        arg_def.default_value.clone()
                    }
                }
            };
            insert_ordered(&mut ordered, arg_def.id.clone(), value);
        }

        if !self.has_errors() {
            log_message(self.message_sink, Severity::Verbose, || {
                format!("Effective arguments values: {}", format_ordered_map(&ordered))
            });
        }

        ordered
    }

    fn install_sdk_dependency(
        &mut self,
        transformation_context: &mut TransformationContext<'_>,
        dependency: &TemplateDependency,
    ) {
        match transformation_context.evaluate_expression(&dependency.sdk_package) {
            Err(err) => {
                log_message(self.message_sink, Severity::Error, || {
                    format!(
                        "{}: Error evaluating SDK package expression {}: {}",
                        dependency.source_location,
                        dependency.sdk_package,
                        err.concat_messages()
                    )
                });
            }
            Ok(actual_sdk_path) => {
                if let Err(err) =
                    self.dependency_installer.install_android_sdk_package(&actual_sdk_path)
                {
                    log_message(self.message_sink, Severity::Error, || {
                        format!(
                            "{}: Error installing SDK package {}: {}",
                            dependency.source_location,
                            actual_sdk_path,
                            err.concat_messages()
                        )
                    });
                }
            }
        }
    }

    fn process_template_files(
        &mut self,
        template: &TemplateDefinition,
        transformation_context: &mut TransformationContext<'_>,
    ) -> Result<Vec<TemplateFile>> {
        with_loader(template.loader.as_ref(), |active| {
            let mut results = Vec::with_capacity(template.files.len());
            for entry in &template.files {
                let template_file = active.load_file(entry)?;
                let new_template_file =
                    self.transform_template_file(template, transformation_context, &template_file);
                if template_file.content == new_template_file.content {
                    log_message(self.message_sink, Severity::Verbose, || {
                        format!(
                            "Template file '{}': Copying contents unchanged",
                            new_template_file.relative_path
                        )
                    });
                }
                results.push(new_template_file);
            }
            Ok(results)
        })
    }

    fn transform_template_file(
        &mut self,
        template: &TemplateDefinition,
        transformation_context: &mut TransformationContext<'_>,
        input_file: &TemplateFile,
    ) -> TemplateFile {
        let mut current = input_file.clone();
        for transformation_def in &template.metadata.transformations {
            log_message(self.message_sink, Severity::Debug, || {
                format!(
                    "Template file '{}': Running transformation '{transformation_def}'",
                    current.relative_path
                )
            });

            let Some(transformation) =
                transformation_context.registry.find_transform_for_operation(transformation_def)
            else {
                log_message(self.message_sink, Severity::Error, || {
                    format!(
                        "Template file '{}': Unknown transformation: '{}'",
                        current.relative_path,
                        transformation_def.name()
                    )
                });
                return current;
            };

            let mut processor = TemplateFileContentProcessor::new(self.message_sink);
            match transformation.execute(
                &mut processor,
                transformation_context,
                transformation_def,
                &current,
            ) {
                Ok(updated) => current = updated,
                Err(err) => {
                    log_message(self.message_sink, Severity::Error, || {
                        format!(
                            "Template file '{}': Error executing transformation '{}': {}",
                            current.relative_path,
                            transformation_def.name(),
                            err.concat_messages()
                        )
                    });
                }
            }
        }
        current
    }
}

impl TemplateEngine for TemplateEngineImpl<'_> {
    fn process_template(
        &mut self,
        template: &TemplateDefinition,
        predefined_arguments: &[(String, String)],
        explicit_arguments: &[(String, String)],
    ) {
        self.process_template_worker(template, predefined_arguments, explicit_arguments);
        if self.has_errors() {
            log_message(self.message_sink, Severity::Error, || {
                format!("Failed to create project '{}' due to previous error(s)", template.name())
            });
        } else {
            let dest = self.file_storage.destination_path().to_path_buf();
            log_message(self.message_sink, Severity::Info, || {
                format!(
                    "Successfully created project '{}' at '{}'",
                    template.name(),
                    dest.display()
                )
            });
        }
    }
}

fn insert_ordered(entries: &mut Vec<(String, String)>, key: String, value: String) {
    if let Some(existing) = entries.iter_mut().find(|(k, _)| *k == key) {
        existing.1 = value;
    } else {
        entries.push((key, value));
    }
}

fn format_ordered_map(entries: &[(String, String)]) -> String {
    let mut out = String::from("{");
    for (i, (k, v)) in entries.iter().enumerate() {
        if i > 0 {
            out.push_str(", ");
        }
        out.push_str(k);
        out.push('=');
        out.push_str(v);
    }
    out.push('}');
    out
}
