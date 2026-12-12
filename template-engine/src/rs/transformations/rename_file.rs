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

//! `rename-file` transformation matching `RenameFileTransformation.kt`.

use crate::definition::{FileSelector, TemplateFile, TransformationDefinition};
use crate::error::Result;
use crate::sink::{Severity, log_message};
use crate::transformations::{TemplateFileContentProcessor, Transformation, TransformationContext};

/// Transformation that renames matching template files using an interpolated target path.
pub struct RenameFileTransformation;

impl Transformation for RenameFileTransformation {
    fn can_execute(&self, transformation: &TransformationDefinition) -> bool {
        matches!(transformation, TransformationDefinition::RenameFile { .. })
    }

    fn execute(
        &self,
        processor: &mut TemplateFileContentProcessor<'_>,
        context: &mut TransformationContext<'_>,
        transformation: &TransformationDefinition,
        input_file: &TemplateFile,
    ) -> Result<TemplateFile> {
        let TransformationDefinition::RenameFile { selector, source_path, target_path, .. } =
            transformation
        else {
            return Ok(input_file.clone());
        };

        let should_process = match selector {
            FileSelector::Glob(pattern) => {
                context.match_glob(pattern, &input_file.relative_path)?
            }
        };

        if !should_process {
            return Ok(input_file.clone());
        }

        let replacement = context.evaluate_expression(target_path)?;
        let new_path = input_file.relative_path.replace(source_path, &replacement);
        if new_path != input_file.relative_path {
            log_message(processor.message_sink, Severity::Verbose, || {
                format!(
                    "Template file '{}': Renaming file to '{new_path}'",
                    input_file.relative_path
                )
            });
            Ok(TemplateFile::new(new_path, input_file.content.clone()))
        } else {
            Ok(input_file.clone())
        }
    }
}
