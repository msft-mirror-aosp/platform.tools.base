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

//! Template metadata, file entries, schema versions, and transformation definitions
//! matching `TemplateDefinition.kt` and `TransformationDefinition.kt`.

use std::collections::{HashMap, HashSet};
use std::fmt;
use std::sync::Arc;

use crate::error::Result;
use crate::loader::{TemplateFileLoader, loader_for_map, loader_with_fallback, with_loader};

/// A template definition containing [`TemplateMetadata`], template files, extra files
/// (under `.template/`), and a [`TemplateFileLoader`].
#[derive(Clone)]
pub struct TemplateDefinition {
    /// Template metadata from `.template/template-definition.json`.
    pub metadata: TemplateMetadata,
    /// Template files from all directories except `.template`.
    pub files: Vec<TemplateFileEntry>,
    /// Extra files from `.template` directory (excluding `template-definition.json`).
    pub extra_files: Vec<TemplateFileEntry>,
    /// Loader used to access file contents for all entries in this template.
    pub loader: Arc<dyn TemplateFileLoader>,
}

impl fmt::Debug for TemplateDefinition {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("TemplateDefinition")
            .field("metadata", &self.metadata)
            .field("files", &self.files)
            .field("extra_files", &self.extra_files)
            .finish_non_exhaustive()
    }
}

impl TemplateDefinition {
    /// Shortcut for `self.metadata.name`.
    pub fn name(&self) -> &str {
        &self.metadata.name
    }

    /// Shortcut for `self.metadata.short_name`.
    pub fn short_name(&self) -> &str {
        &self.metadata.short_name
    }

    /// Returns a copy of this definition with all `extra_files` preloaded into memory.
    pub fn copy_and_load_extra_files(&self) -> Result<Self> {
        let file_set: HashSet<&TemplateFileEntry> = self.extra_files.iter().collect();
        self.copy_and_load_files(|entry| file_set.contains(entry))
    }

    /// Returns a copy of this definition with all primary `files` preloaded into memory.
    pub fn copy_and_load_template_files(&self) -> Result<Self> {
        let file_set: HashSet<&TemplateFileEntry> = self.files.iter().collect();
        self.copy_and_load_files(|entry| file_set.contains(entry))
    }

    /// Returns a copy of this definition with both `extra_files` and `files` preloaded into memory.
    pub fn copy_and_load_all_files(&self) -> Result<Self> {
        self.copy_and_load_files(|_| true)
    }

    /// Returns a copy of this definition with all entries matching `predicate` preloaded into memory.
    pub fn copy_and_load_files(
        &self,
        predicate: impl Fn(&TemplateFileEntry) -> bool,
    ) -> Result<Self> {
        let (loaded_files, any_file_skipped) = with_loader(self.loader.as_ref(), |active| {
            let mut loaded = HashMap::new();
            let mut skipped = false;
            for entry in self.extra_files.iter().chain(self.files.iter()) {
                if predicate(entry) {
                    let file = active.load_file(entry)?;
                    loaded.insert(entry.clone(), file);
                } else {
                    skipped = true;
                }
            }
            Ok((loaded, skipped))
        })?;

        let new_loader = if any_file_skipped {
            loader_with_fallback(loaded_files, Arc::clone(&self.loader))
        } else {
            loader_for_map(loaded_files)
        };

        Ok(Self {
            metadata: self.metadata.clone(),
            files: self.files.clone(),
            extra_files: self.extra_files.clone(),
            loader: new_loader,
        })
    }
}

/// Source location of an item inside a template definition file.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub enum SourceLocation {
    /// Location in a file with a 0-based `line_number`.
    ///
    /// Formats as `"{relative_path}:{line_number + 1}"` matching Kotlin `FileLocation.toString()`.
    File { relative_path: String, line_number: usize },
}

impl SourceLocation {
    /// Creates a `SourceLocation::File` with the given relative path and 0-based line number.
    pub fn file(relative_path: impl Into<String>, line_number: usize) -> Self {
        Self::File { relative_path: relative_path.into(), line_number }
    }
}

impl fmt::Display for SourceLocation {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::File { relative_path, line_number } => {
                write!(f, "{}:{}", relative_path, line_number + 1)
            }
        }
    }
}

/// The schema version of a template definition, matching `SchemaVersion.kt`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct SchemaVersion {
    pub major: i32,
    pub minor: i32,
    pub micro: Option<i32>,
}

impl SchemaVersion {
    /// Default schema version when `schema-version` is omitted (`0.1`).
    pub const IMPLICIT_VERSION: Self = Self { major: 0, minor: 1, micro: None };

    /// Creates a new `SchemaVersion`.
    pub const fn new(major: i32, minor: i32, micro: Option<i32>) -> Self {
        Self { major, minor, micro }
    }

    /// Parses a schema version string matching Kotlin `SchemaVersion.fromString`.
    ///
    /// Splits on `.`: missing or non-integer `major`/`minor` default to `0`;
    /// missing or non-integer `micro` is `None`.
    pub fn parse(version: &str) -> Self {
        let mut parts = version.split('.');
        let major = parts.next().and_then(|s| s.parse::<i32>().ok()).unwrap_or(0);
        let minor = parts.next().and_then(|s| s.parse::<i32>().ok()).unwrap_or(0);
        let micro = parts.next().and_then(|s| s.parse::<i32>().ok());
        Self { major, minor, micro }
    }
}

impl fmt::Display for SchemaVersion {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self.micro {
            Some(micro) => write!(f, "{}.{}.{}", self.major, self.minor, micro),
            None => write!(f, "{}.{}", self.major, self.minor),
        }
    }
}

/// Metadata parsed from `.template/template-definition.json`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TemplateMetadata {
    pub source_location: SourceLocation,
    pub name: String,
    pub short_name: String,
    pub tags: Vec<String>,
    pub arguments: Vec<TemplateArgument>,
    pub dependencies: Vec<TemplateDependency>,
    pub transformations: Vec<TransformationDefinition>,
    pub schema_version: SchemaVersion,
}

/// An argument declared in `template-definition.json`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TemplateArgument {
    pub source_location: SourceLocation,
    pub id: String,
    pub default_value: String,
}

/// An SDK dependency declared in `template-definition.json`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TemplateDependency {
    pub source_location: SourceLocation,
    pub sdk_package: String,
}

/// Reference to a template file by its container-relative path (e.g., `"app/build.gradle.kts"`).
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct TemplateFileEntry {
    pub relative_path: String,
}

impl TemplateFileEntry {
    pub fn new(relative_path: impl Into<String>) -> Self {
        Self { relative_path: relative_path.into() }
    }
}

/// A loaded template file with its relative path and raw byte contents.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct TemplateFile {
    pub relative_path: String,
    pub content: Vec<u8>,
}

impl TemplateFile {
    pub fn new(relative_path: impl Into<String>, content: Vec<u8>) -> Self {
        Self { relative_path: relative_path.into(), content }
    }
}

/// Specification of which template file(s) a transformation applies to.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum FileSelector {
    Glob(String),
}

impl fmt::Display for FileSelector {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Glob(pattern) => write!(f, "Glob(pattern={pattern})"),
        }
    }
}

/// Definition of a template transformation.
///
/// `Display` matches Kotlin's `data class` `toString()` for `StringReplaceDefinition`
/// and `RenameFileDefinition`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TransformationDefinition {
    StringReplace {
        source_location: SourceLocation,
        selector: FileSelector,
        from: String,
        to: String,
    },
    RenameFile {
        source_location: SourceLocation,
        selector: FileSelector,
        source_path: String,
        target_path: String,
    },
}

impl TransformationDefinition {
    /// Returns the transformation name (`"string-replace"` or `"rename-file"`).
    pub fn name(&self) -> &'static str {
        match self {
            Self::StringReplace { .. } => "string-replace",
            Self::RenameFile { .. } => "rename-file",
        }
    }

    /// Returns the source location of this transformation in `template-definition.json`.
    pub fn source_location(&self) -> &SourceLocation {
        match self {
            Self::StringReplace { source_location, .. }
            | Self::RenameFile { source_location, .. } => source_location,
        }
    }
}

impl fmt::Display for TransformationDefinition {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::StringReplace { source_location, selector, from, to } => write!(
                f,
                "StringReplaceDefinition(sourceLocation={source_location}, selector={selector}, from={from}, to={to})"
            ),
            Self::RenameFile { source_location, selector, source_path, target_path } => write!(
                f,
                "RenameFileDefinition(sourceLocation={source_location}, selector={selector}, sourcePath={source_path}, targetPath={target_path})"
            ),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn schema_version_parsing() {
        assert_eq!(SchemaVersion::parse("1.2"), SchemaVersion::new(1, 2, None));
        assert_eq!(SchemaVersion::parse("1.2.3"), SchemaVersion::new(1, 2, Some(3)));
        assert_eq!(SchemaVersion::parse("2"), SchemaVersion::new(2, 0, None));
        assert_eq!(SchemaVersion::parse(""), SchemaVersion::new(0, 0, None));
        assert_eq!(SchemaVersion::parse("abc.def.ghi"), SchemaVersion::new(0, 0, None));
        assert_eq!(SchemaVersion::parse("1.2.beta"), SchemaVersion::new(1, 2, None));
    }

    #[test]
    fn schema_version_ordering_and_display() {
        let v0_1 = SchemaVersion::IMPLICIT_VERSION;
        let v0_1_0 = SchemaVersion::new(0, 1, Some(0));
        let v0_1_1 = SchemaVersion::new(0, 1, Some(1));
        let v0_2 = SchemaVersion::new(0, 2, None);
        let v1_0 = SchemaVersion::new(1, 0, None);

        assert!(v0_1 < v0_1_0);
        assert!(v0_1_0 < v0_1_1);
        assert!(v0_1_1 < v0_2);
        assert!(v0_2 < v1_0);

        assert_eq!(v0_1.to_string(), "0.1");
        assert_eq!(v0_1_0.to_string(), "0.1.0");
    }

    #[test]
    fn transformation_definition_display_matches_kotlin() {
        let sr = TransformationDefinition::StringReplace {
            source_location: SourceLocation::file("t/.template/template-definition.json", 9),
            selector: FileSelector::Glob("*.kt".to_string()),
            from: "OLD".to_string(),
            to: "${new}".to_string(),
        };
        assert_eq!(
            sr.to_string(),
            "StringReplaceDefinition(sourceLocation=t/.template/template-definition.json:10, selector=Glob(pattern=*.kt), from=OLD, to=${new})"
        );

        let rf = TransformationDefinition::RenameFile {
            source_location: SourceLocation::file("t/.template/template-definition.json", 14),
            selector: FileSelector::Glob("**/*.kt".to_string()),
            source_path: "com/example".to_string(),
            target_path: "${pkg}".to_string(),
        };
        assert_eq!(
            rf.to_string(),
            "RenameFileDefinition(sourceLocation=t/.template/template-definition.json:15, selector=Glob(pattern=**/*.kt), sourcePath=com/example, targetPath=${pkg})"
        );
    }
}
