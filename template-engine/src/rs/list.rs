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

//! `TemplateList` and `TemplateListBuilder` matching `TemplateList.kt` and
//! `TemplateListBuilder.kt`.

use std::collections::{HashMap, HashSet};
use std::io::{Cursor, Read, Seek};
use std::path::Path;
use std::sync::Arc;

use crate::definition::{TemplateDefinition, TemplateFile, TemplateFileEntry, TemplateMetadata};
use crate::error::Result;
use crate::loader::{loader_for_map, loader_for_zip_storage};
use crate::parser::TemplateDefinitionParser;
use crate::sink::{Severity, TemplateMessageSink, log_message};
use crate::zip_storage::{
    StorageHandle, TemplateDefinitionStorage, ZipFileTemplateStorage, enumerate_zip_reader,
};

const DOT_TEMPLATE_NAME: &str = ".template";
const TEMPLATE_JSON_FILE_LOCATION: &str = "/.template/template-definition.json";

/// Filter predicate deciding whether a discovered [`TemplateDefinition`] should be included
/// in a [`TemplateList`].
pub type FilterTemplateDefinitionStrategy = Arc<dyn Fn(&TemplateDefinition) -> bool + Send + Sync>;

/// Provides access to all loaded [`TemplateDefinition`]s.
#[derive(Clone, Debug)]
pub struct TemplateList {
    templates: Vec<TemplateDefinition>,
}

impl TemplateList {
    pub fn new(templates: Vec<TemplateDefinition>) -> Self {
        Self { templates }
    }

    /// Returns all templates in this list.
    pub fn templates(&self) -> &[TemplateDefinition] {
        &self.templates
    }

    /// Returns the deduplicated underlying storages backing the templates in this list.
    pub fn storages(&self) -> Vec<Arc<dyn TemplateDefinitionStorage>> {
        let mut seen = HashSet::new();
        let mut out = Vec::new();
        for t in &self.templates {
            let s = t.loader.storage();
            if seen.insert(s.storage_id()) {
                out.push(s);
            }
        }
        out
    }

    /// Preloads template files matching `predicate` into memory while batch-opening
    /// all underlying storages, matching `TemplateList.copyAndLoadFiles`.
    pub fn copy_and_load_files(
        &self,
        predicate: impl Fn(&TemplateDefinition, &TemplateFileEntry) -> bool,
    ) -> Result<Self> {
        let storages = self.storages();
        let mut handles: Vec<Box<dyn StorageHandle>> = Vec::with_capacity(storages.len());
        for storage in &storages {
            handles.push(storage.open()?);
        }

        let mut new_definitions = Vec::with_capacity(self.templates.len());
        for def in &self.templates {
            let loaded = def.copy_and_load_files(|entry| predicate(def, entry))?;
            new_definitions.push(loaded);
        }
        drop(handles);
        Ok(Self::new(new_definitions))
    }

    /// Preloads all extra files (under `.template/`) for all templates in this list.
    pub fn copy_and_load_extra_files(&self) -> Result<Self> {
        let extra_sets: Vec<HashSet<&TemplateFileEntry>> =
            self.templates.iter().map(|t| t.extra_files.iter().collect()).collect();
        self.copy_and_load_files(|def, entry| {
            self.templates
                .iter()
                .position(|t| t.short_name() == def.short_name() && std::ptr::eq(t, def))
                .map(|idx| extra_sets[idx].contains(entry))
                .unwrap_or_else(|| def.extra_files.contains(entry))
        })
    }

    /// Preloads all primary template files for all templates in this list.
    pub fn copy_and_load_template_files(&self) -> Result<Self> {
        let file_sets: Vec<HashSet<&TemplateFileEntry>> =
            self.templates.iter().map(|t| t.files.iter().collect()).collect();
        self.copy_and_load_files(|def, entry| {
            self.templates
                .iter()
                .position(|t| t.short_name() == def.short_name() && std::ptr::eq(t, def))
                .map(|idx| file_sets[idx].contains(entry))
                .unwrap_or_else(|| def.files.contains(entry))
        })
    }

    /// Preloads all files (primary and extra) for all templates in this list.
    pub fn copy_and_load_all_files(&self) -> Result<Self> {
        self.copy_and_load_files(|_, _| true)
    }
}

/// Builder for loading [`TemplateDefinition`]s from `.zip` files or streams into a
/// [`TemplateList`], matching `TemplateListBuilder.kt`.
pub struct TemplateListBuilder<'a> {
    message_sink: &'a mut dyn TemplateMessageSink,
    filter: FilterTemplateDefinitionStrategy,
    template_definitions: Vec<TemplateDefinition>,
}

impl<'a> TemplateListBuilder<'a> {
    pub(crate) fn new(
        message_sink: &'a mut dyn TemplateMessageSink,
        filter: FilterTemplateDefinitionStrategy,
    ) -> Self {
        Self { message_sink, filter, template_definitions: Vec::new() }
    }

    /// Loads all template definitions found in `zip_file` lazily (file contents are read
    /// on demand via [`ZipFileTemplateStorage`]).
    pub fn load_from_zip_file(&mut self, zip_file: &Path) -> Result<&mut Self> {
        let storage = ZipFileTemplateStorage::new(zip_file);
        let entries = storage.enumerate_entries(false, TEMPLATE_JSON_FILE_LOCATION)?;
        let definitions = self.parse_entries(&entries)?;
        for (dir, mut def) in definitions {
            def.loader = loader_for_zip_storage(Arc::clone(&storage), dir);
            self.template_definitions.push(def);
        }
        Ok(self)
    }

    /// Loads all template definitions found in a `Read + Seek` zip stream into memory.
    pub fn load_from_zip_reader<R: Read + Seek>(&mut self, reader: R) -> Result<&mut Self> {
        let entries = enumerate_zip_reader(reader, true, TEMPLATE_JSON_FILE_LOCATION)?;
        let definitions = self.parse_entries(&entries)?;
        for (_, def) in definitions {
            self.template_definitions.push(def);
        }
        Ok(self)
    }

    /// Loads all template definitions found in raw zip bytes into memory
    /// (matching Kotlin `loadFromZipStream`).
    pub fn load_from_zip_bytes(&mut self, bytes: &[u8]) -> Result<&mut Self> {
        self.load_from_zip_reader(Cursor::new(bytes))
    }

    /// Parses standalone `template-definition.json` metadata.
    pub fn parse_template_metadata(
        &mut self,
        relative_path: &str,
        json: &str,
    ) -> Result<Option<TemplateMetadata>> {
        let mut parser = TemplateDefinitionParser::new(self.message_sink, relative_path);
        parser.parse_metadata(json)
    }

    /// Builds the filtered [`TemplateList`].
    pub fn to_template_list(&self) -> TemplateList {
        let filtered =
            self.template_definitions.iter().filter(|def| (self.filter)(def)).cloned().collect();
        TemplateList::new(filtered)
    }

    fn parse_entries(
        &mut self,
        entries: &[(String, Vec<u8>)],
    ) -> Result<Vec<(String, TemplateDefinition)>> {
        // Find all template directories by locating `/.template/template-definition.json`.
        let template_dirs_set: HashSet<&str> = entries
            .iter()
            .filter_map(|(key, _)| key.strip_suffix(TEMPLATE_JSON_FILE_LOCATION))
            .collect();

        // Group files by template directory while preserving first-seen directory order.
        let mut dir_order: Vec<&str> = Vec::new();
        let mut files_by_dir: HashMap<&str, Vec<(&str, &[u8])>> = HashMap::new();
        for (key, bytes) in entries {
            let group_dir = find_template_dir(key, &template_dirs_set);
            if !files_by_dir.contains_key(group_dir) {
                dir_order.push(group_dir);
            }
            files_by_dir.entry(group_dir).or_default().push((key.as_str(), bytes.as_slice()));
        }

        let mut templates = Vec::new();
        for dir in dir_order {
            if dir.is_empty() {
                continue;
            }
            let dir_entries = &files_by_dir[dir];
            let Some((json_key, json_bytes)) =
                dir_entries.iter().find(|(k, _)| k.ends_with(TEMPLATE_JSON_FILE_LOCATION))
            else {
                continue;
            };

            let dot_template_prefix = format!("{dir}/{DOT_TEMPLATE_NAME}/");
            let dir_prefix = format!("{dir}/");
            let mut template_content: HashMap<TemplateFileEntry, TemplateFile> = HashMap::new();

            let mut extra_files = Vec::new();
            for &(key, bytes) in dir_entries {
                if key.starts_with(&dot_template_prefix)
                    && !key.ends_with(TEMPLATE_JSON_FILE_LOCATION)
                {
                    let rel = key.strip_prefix(&dir_prefix).unwrap_or(key);
                    let entry = TemplateFileEntry::new(rel);
                    template_content.insert(entry.clone(), TemplateFile::new(rel, bytes.to_vec()));
                    extra_files.push(entry);
                }
            }

            let json_content = String::from_utf8_lossy(json_bytes);
            let metadata = {
                let mut parser = TemplateDefinitionParser::new(self.message_sink, *json_key);
                parser.parse_metadata(&json_content)?
            };

            match metadata {
                Some(metadata) if !self.message_sink.has_errors() => {
                    let mut template_files = Vec::new();
                    for &(key, bytes) in dir_entries {
                        if !key.starts_with(&dot_template_prefix) {
                            let rel = key.strip_prefix(&dir_prefix).unwrap_or(key);
                            let entry = TemplateFileEntry::new(rel);
                            template_content
                                .insert(entry.clone(), TemplateFile::new(rel, bytes.to_vec()));
                            template_files.push(entry);
                        }
                    }

                    let loader = loader_for_map(template_content);
                    templates.push((
                        dir.to_string(),
                        TemplateDefinition { metadata, files: template_files, extra_files, loader },
                    ));
                }
                _ => {
                    log_message(self.message_sink, Severity::Error, || {
                        format!(
                            "Skipping template definition from '{json_key}' because of the errors above"
                        )
                    });
                }
            }
        }

        let count = templates.len();
        log_message(self.message_sink, Severity::Debug, || {
            format!("Successfully added {count} templates")
        });
        Ok(templates)
    }
}

fn find_template_dir<'a>(key: &'a str, template_dirs: &HashSet<&str>) -> &'a str {
    let mut parent = match key.rfind('/') {
        Some(idx) => &key[..idx],
        None => "",
    };
    while !parent.is_empty() {
        if template_dirs.contains(parent) {
            return parent;
        }
        parent = match parent.rfind('/') {
            Some(idx) => &parent[..idx],
            None => "",
        };
    }
    ""
}
