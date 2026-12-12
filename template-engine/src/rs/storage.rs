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

//! Destination file storage (`DefaultFileStorage`, `DryRunFileStorage`) and
//! `FileBeforeDirectoryComparator` matching `TemplateFileStorage.kt` and
//! `FileBeforeDirectoryComparator.kt`.

use std::cmp::Ordering;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use crate::definition::TemplateFile;
use crate::error::Result;
use crate::sink::{Severity, TemplateMessageSink, log_message};

/// Comparator for relative forward-slash file paths that sorts files before directories
/// within the same directory, matching `FileBeforeDirectoryComparator.kt`.
pub struct FileBeforeDirectoryComparator;

impl FileBeforeDirectoryComparator {
    /// Compares two relative paths (`/`-separated), sorting files before directories
    /// at each shared directory level.
    pub fn compare(path1: &str, path2: &str) -> Ordering {
        if path1 == path2 {
            return Ordering::Equal;
        }

        let parts1: Vec<&str> = path1.split('/').collect();
        let parts2: Vec<&str> = path2.split('/').collect();
        let min_len = parts1.len().min(parts2.len());

        for i in 0..min_len {
            let is_part1_dir = i < parts1.len() - 1;
            let is_part2_dir = i < parts2.len() - 1;

            if is_part1_dir != is_part2_dir {
                return if is_part1_dir { Ordering::Greater } else { Ordering::Less };
            }

            let cmp = parts1[i].cmp(parts2[i]);
            if cmp != Ordering::Equal {
                return cmp;
            }
        }

        parts1.len().cmp(&parts2.len())
    }
}

/// Trait for saving transformed template files to a destination.
pub trait TemplateFileStorage {
    /// Lazily resolves and returns the destination directory path.
    fn destination_path(&mut self) -> &Path;

    /// Verifies that the destination path either does not exist or is a directory
    /// (and is empty unless `overwrite_existing_files` is enabled).
    fn check_destination_directory_is_empty(&mut self) -> Result<()>;

    /// Creates the destination directory.
    fn create_destination_directory(&mut self, sink: &mut dyn TemplateMessageSink) -> Result<()>;

    /// Saves `template_file` to the destination.
    fn save_file(
        &mut self,
        sink: &mut dyn TemplateMessageSink,
        template_file: &TemplateFile,
    ) -> Result<()>;
}

struct LazyPath<'a> {
    provider: Option<Box<dyn FnOnce() -> PathBuf + 'a>>,
    cached: Option<PathBuf>,
}

impl<'a> LazyPath<'a> {
    fn new(provider: Box<dyn FnOnce() -> PathBuf + 'a>) -> Self {
        Self { provider: Some(provider), cached: None }
    }

    fn get(&mut self) -> &Path {
        if self.cached.is_none() {
            let path = (self.provider.take().expect("provider already consumed"))();
            self.cached = Some(path);
        }
        self.cached.as_deref().expect("cached path must be set")
    }
}

/// Resolves a forward-slash relative path against `base` using native OS separators,
/// rejecting empty paths/segments, absolute paths, backslashes, NUL bytes, drive-letter colons,
/// and `.` / `..` traversal segments so output can never escape `base`.
fn resolve_relative(base: &Path, relative_path: &str) -> Result<PathBuf> {
    if relative_path.is_empty()
        || relative_path.contains('\0')
        || relative_path.contains('\\')
        || relative_path.starts_with('/')
    {
        return Err(io::Error::other(format!("Invalid relative path '{relative_path}'")).into());
    }
    let mut out = base.to_path_buf();
    for segment in relative_path.split('/') {
        if segment.is_empty() || segment == "." || segment == ".." || segment.contains(':') {
            return Err(io::Error::other(format!("Invalid relative path '{relative_path}'")).into());
        }
        out.push(segment);
    }
    Ok(out)
}

/// Disk-backed [`TemplateFileStorage`] matching `DefaultFileStorage` in `TemplateFileStorage.kt`.
pub struct DefaultFileStorage<'a> {
    destination_path: LazyPath<'a>,
    overwrite_existing_files: bool,
}

impl<'a> DefaultFileStorage<'a> {
    pub fn new(
        destination_path_provider: Box<dyn FnOnce() -> PathBuf + 'a>,
        overwrite_existing_files: bool,
    ) -> Self {
        Self {
            destination_path: LazyPath::new(destination_path_provider),
            overwrite_existing_files,
        }
    }
}

impl TemplateFileStorage for DefaultFileStorage<'_> {
    fn destination_path(&mut self) -> &Path {
        self.destination_path.get()
    }

    fn check_destination_directory_is_empty(&mut self) -> Result<()> {
        let dest = self.destination_path.get().to_path_buf();
        check_destination_directory_is_empty(&dest, self.overwrite_existing_files)
    }

    fn create_destination_directory(&mut self, sink: &mut dyn TemplateMessageSink) -> Result<()> {
        let dest = self.destination_path.get().to_path_buf();
        log_message(sink, Severity::Verbose, || {
            format!("Creating destination directory {}", dest.display())
        });
        fs::create_dir_all(&dest)?;
        Ok(())
    }

    fn save_file(
        &mut self,
        sink: &mut dyn TemplateMessageSink,
        template_file: &TemplateFile,
    ) -> Result<()> {
        let dest = self.destination_path.get().to_path_buf();
        let target_file = resolve_relative(&dest, &template_file.relative_path)?;

        if let Some(parent) = target_file.parent() {
            fs::create_dir_all(parent)?;
        }

        if !target_file.is_dir() {
            if target_file.exists() {
                log_message(sink, Severity::Info, || {
                    format!("Overwriting existing file '{}'", target_file.display())
                });
            }
            log_message(sink, Severity::Verbose, || {
                format!(
                    "Saving destination file '{}' ({} byte(s))",
                    target_file.display(),
                    template_file.content.len()
                )
            });
            fs::write(&target_file, &template_file.content)?;

            // Make gradlew executable on Unix platforms (matching POSIX view check in Kotlin).
            #[cfg(unix)]
            if template_file.relative_path == "gradlew"
                || template_file.relative_path.ends_with("/gradlew")
            {
                use std::os::unix::fs::PermissionsExt;
                log_message(sink, Severity::Verbose, || {
                    format!("Setting execution bit for file '{}'", target_file.display())
                });
                let mut perms = fs::metadata(&target_file)?.permissions();
                perms.set_mode(perms.mode() | 0o100);
                fs::set_permissions(&target_file, perms)?;
            }
        }
        Ok(())
    }
}

/// No-op dry-run [`TemplateFileStorage`] matching `DryRunFileStorage` in `TemplateFileStorage.kt`.
pub struct DryRunFileStorage<'a> {
    destination_path: LazyPath<'a>,
    overwrite_existing_files: bool,
}

impl<'a> DryRunFileStorage<'a> {
    pub fn new(
        destination_path_provider: Box<dyn FnOnce() -> PathBuf + 'a>,
        overwrite_existing_files: bool,
    ) -> Self {
        Self {
            destination_path: LazyPath::new(destination_path_provider),
            overwrite_existing_files,
        }
    }
}

impl TemplateFileStorage for DryRunFileStorage<'_> {
    fn destination_path(&mut self) -> &Path {
        self.destination_path.get()
    }

    fn check_destination_directory_is_empty(&mut self) -> Result<()> {
        let dest = self.destination_path.get().to_path_buf();
        check_destination_directory_is_empty(&dest, self.overwrite_existing_files)
    }

    fn create_destination_directory(&mut self, sink: &mut dyn TemplateMessageSink) -> Result<()> {
        let dest = self.destination_path.get().to_path_buf();
        log_message(sink, Severity::Verbose, || {
            format!("DryRun: Would create destination directory '{}'", dest.display())
        });
        Ok(())
    }

    fn save_file(
        &mut self,
        sink: &mut dyn TemplateMessageSink,
        template_file: &TemplateFile,
    ) -> Result<()> {
        let dest = self.destination_path.get().to_path_buf();
        let target_file = resolve_relative(&dest, &template_file.relative_path)?;

        if target_file.is_file() {
            log_message(sink, Severity::Info, || {
                format!("DryRun: Would overwrite existing file '{}'", target_file.display())
            });
        }
        log_message(sink, Severity::Verbose, || {
            format!(
                "DryRun: Would create file '{}' ({} byte(s))",
                target_file.display(),
                template_file.content.len()
            )
        });
        Ok(())
    }
}

fn check_destination_directory_is_empty(
    destination_path: &Path,
    overwrite_existing_files: bool,
) -> Result<()> {
    if destination_path.exists() {
        if !destination_path.is_dir() {
            return Err(io::Error::other(format!(
                "Path '{}' exists but is not a directory",
                destination_path.display()
            ))
            .into());
        }
        if overwrite_existing_files {
            return Ok(());
        }
        let is_not_empty = fs::read_dir(destination_path)?.next().is_some();
        if is_not_empty {
            return Err(io::Error::other(format!(
                "Directory '{}' is not empty",
                destination_path.display()
            ))
            .into());
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn comparator_sorts_files_before_directories() {
        let mut paths =
            vec!["a/b/file.txt", "z.txt", "a/file.txt", "a.txt", "b/file.txt", "a/a/file.txt"];
        paths.sort_by(|a, b| FileBeforeDirectoryComparator::compare(a, b));
        assert_eq!(
            paths,
            vec!["a.txt", "z.txt", "a/file.txt", "a/a/file.txt", "a/b/file.txt", "b/file.txt",]
        );
    }

    #[test]
    fn comparator_equal_and_prefix_paths() {
        assert_eq!(FileBeforeDirectoryComparator::compare("a/b", "a/b"), Ordering::Equal);
        assert_eq!(FileBeforeDirectoryComparator::compare("a", "a/b"), Ordering::Less);
        assert_eq!(FileBeforeDirectoryComparator::compare("a/b", "a"), Ordering::Greater);
    }

    #[test]
    fn comparator_dot_template_before_subdirectories() {
        let mut paths = vec![
            "my_template/src/Main.kt",
            "my_template/.template/template-definition.json",
            "my_template/build.gradle.kts",
        ];
        paths.sort_by(|a, b| FileBeforeDirectoryComparator::compare(a, b));
        assert_eq!(
            paths,
            vec![
                "my_template/build.gradle.kts",
                "my_template/.template/template-definition.json",
                "my_template/src/Main.kt",
            ]
        );
    }

    #[test]
    fn resolve_relative_rejects_traversal_and_invalid_paths() {
        let base = Path::new("/tmp/dest");
        assert_eq!(
            resolve_relative(base, "a/b/c.txt").unwrap(),
            base.join("a").join("b").join("c.txt")
        );
        assert!(resolve_relative(base, "").is_err());
        assert!(resolve_relative(base, "dir/").is_err());
        assert!(resolve_relative(base, "a//b.txt").is_err());
        assert!(resolve_relative(base, "../escaped.txt").is_err());
        assert!(resolve_relative(base, "x/../y/one.txt").is_err());
        assert!(resolve_relative(base, "./foo.txt").is_err());
        assert!(resolve_relative(base, "/abs/path.txt").is_err());
        assert!(resolve_relative(base, r"a\b.txt").is_err());
        assert!(resolve_relative(base, "C:foo.txt").is_err());
        assert!(resolve_relative(base, "a\0b.txt").is_err());
    }
}
