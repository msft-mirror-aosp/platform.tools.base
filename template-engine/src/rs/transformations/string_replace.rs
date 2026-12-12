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

//! `string-replace` transformation matching `StringReplaceTransformation.kt`.

use crate::definition::{FileSelector, TemplateFile, TransformationDefinition};
use crate::error::Result;
use crate::transformations::{TemplateFileContentProcessor, Transformation, TransformationContext};

/// Transformation that replaces a string with an interpolated replacement in matching files.
pub struct StringReplaceTransformation;

impl Transformation for StringReplaceTransformation {
    fn can_execute(&self, transformation: &TransformationDefinition) -> bool {
        matches!(transformation, TransformationDefinition::StringReplace { .. })
    }

    fn execute(
        &self,
        processor: &mut TemplateFileContentProcessor<'_>,
        context: &mut TransformationContext<'_>,
        transformation: &TransformationDefinition,
        input_file: &TemplateFile,
    ) -> Result<TemplateFile> {
        let TransformationDefinition::StringReplace { selector, from, to, .. } = transformation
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

        let replacement = context.evaluate_expression(to)?;
        if from.contains('\n') || replacement.contains('\n') {
            Ok(processor
                .process_template_file_text(input_file, |text| text.replace(from, &replacement)))
        } else {
            Ok(processor.process_template_file_content(input_file, |_, line| {
                line.replace(from, &replacement)
            }))
        }
    }
}
