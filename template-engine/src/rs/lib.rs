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

//! Rust port of `tools/base/template-engine`.

#![forbid(unsafe_code)]

pub mod definition;
pub mod dependency;
pub mod error;
pub mod interpolation;
pub mod parser;
pub mod sink;
pub mod utils;

pub use definition::{
    FileSelector, SchemaVersion, SourceLocation, TemplateArgument, TemplateDependency,
    TemplateFile, TemplateFileEntry, TemplateMetadata, TransformationDefinition,
};
pub use dependency::DependencyInstaller;
pub use error::{Result, TemplateError, concat_messages};
pub use interpolation::{StringInterpolationError, evaluate_interpolation};
pub use parser::TemplateDefinitionParser;
pub use sink::{
    DefaultTemplateMessageSink, MessageEntry, Severity, TemplateMessageSink, log_message,
};
