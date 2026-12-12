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

//! Thread-safe zip-file template storage matching `TemplateDefinitionStorage.kt`
//! and `ZipFileTemplateStorage.kt`.

use std::fs::File;
use std::io::{self, Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use zip::ZipArchive;

use crate::error::{Result, TemplateError};
use crate::storage::FileBeforeDirectoryComparator;

/// Maximum pre-allocation hint trusted from a ZIP entry header (1 MiB).
const MAX_PREALLOC_BYTES: usize = 1024 * 1024;
/// Maximum decompressed bytes allowed for a single ZIP entry (64 MiB).
const MAX_ENTRY_DECOMPRESSED_BYTES: u64 = 64 * 1024 * 1024;
/// Maximum cumulative decompressed bytes allowed across a ZIP archive (256 MiB).
const MAX_TOTAL_DECOMPRESSED_BYTES: u64 = 256 * 1024 * 1024;

/// RAII handle keeping a [`TemplateDefinitionStorage`] open until dropped.
pub trait StorageHandle: Send {}

/// Abstraction over underlying template storage (e.g. a `.zip` file) supporting
/// reference-counted batch opening via [`TemplateDefinitionStorage::open`].
pub trait TemplateDefinitionStorage: Send + Sync {
    /// Opens the underlying storage for reading, returning a handle that closes it on drop.
    fn open(&self) -> Result<Box<dyn StorageHandle>>;

    /// Unique identity for deduplicating storages across a [`crate::TemplateList`].
    fn storage_id(&self) -> usize;
}

/// No-op storage used by in-memory / function-backed loaders.
pub(crate) struct NoStorage;

struct NoHandle;
impl StorageHandle for NoHandle {}

impl TemplateDefinitionStorage for NoStorage {
    fn open(&self) -> Result<Box<dyn StorageHandle>> {
        Ok(Box::new(NoHandle))
    }

    fn storage_id(&self) -> usize {
        self as *const Self as usize
    }
}

struct ZipState {
    archive: Option<ZipArchive<File>>,
    open_ref_count: usize,
}

/// Thread-safe reference-counted zip archive storage matching `ZipFileTemplateStorage.kt`.
pub struct ZipFileTemplateStorage {
    zip_path: PathBuf,
    state: Mutex<ZipState>,
}

struct ZipFileHandle {
    storage: Arc<ZipFileTemplateStorage>,
}

impl StorageHandle for ZipFileHandle {}

impl Drop for ZipFileHandle {
    fn drop(&mut self) {
        self.storage.release();
    }
}

impl ZipFileTemplateStorage {
    pub fn new(zip_path: impl Into<PathBuf>) -> Arc<Self> {
        Arc::new(Self {
            zip_path: zip_path.into(),
            state: Mutex::new(ZipState { archive: None, open_ref_count: 0 }),
        })
    }

    /// Opens the zip archive (incrementing refcount) and returns an RAII handle.
    pub fn open_arc(self: &Arc<Self>) -> Result<Box<dyn StorageHandle>> {
        self.acquire()?;
        Ok(Box::new(ZipFileHandle { storage: Arc::clone(self) }))
    }

    /// Opens the zip file (or reuses the active handle) and reads a single entry by normalized path.
    pub fn read_entry(&self, entry_path: &str) -> Result<Vec<u8>> {
        self.acquire()?;
        let result = self.read_entry_locked(entry_path);
        self.release();
        result
    }

    /// Enumerates all non-directory entries in this zip file, sorted by
    /// [`FileBeforeDirectoryComparator`].
    pub(crate) fn enumerate_entries(
        &self,
        load_file_content: bool,
        always_load_suffix: &str,
    ) -> Result<Vec<(String, Vec<u8>)>> {
        let file = File::open(&self.zip_path)?;
        enumerate_zip_reader(file, load_file_content, always_load_suffix)
    }

    /// Returns the path of this zip file.
    pub fn zip_path(&self) -> &Path {
        &self.zip_path
    }

    fn acquire(&self) -> Result<()> {
        let mut guard = self
            .state
            .lock()
            .map_err(|_| TemplateError::processing("ZipFileTemplateStorage mutex poisoned"))?;
        if guard.open_ref_count == 0 {
            let file = File::open(&self.zip_path)?;
            let archive = ZipArchive::new(file)?;
            guard.archive = Some(archive);
            guard.open_ref_count = 1;
        } else {
            guard.open_ref_count += 1;
        }
        Ok(())
    }

    fn release(&self) {
        if let Ok(mut guard) = self.state.lock()
            && guard.open_ref_count > 0
        {
            guard.open_ref_count -= 1;
            if guard.open_ref_count == 0 {
                guard.archive = None;
            }
        }
    }

    fn read_entry_locked(&self, entry_path: &str) -> Result<Vec<u8>> {
        let mut guard = self
            .state
            .lock()
            .map_err(|_| TemplateError::processing("ZipFileTemplateStorage mutex poisoned"))?;
        let archive = guard.archive.as_mut().ok_or_else(|| {
            TemplateError::processing(format!(
                "Internal error: archive for '{}' should be active",
                self.zip_path.display()
            ))
        })?;

        let mut entry = archive.by_name(entry_path).map_err(|_| {
            TemplateError::processing(format!(
                "Zip entry '{entry_path}' not found in '{}'",
                self.zip_path.display()
            ))
        })?;
        read_entry_bounded(&mut entry, MAX_ENTRY_DECOMPRESSED_BYTES)
    }
}

/// Wrapper implementing [`TemplateDefinitionStorage`] for `Arc<ZipFileTemplateStorage>`.
pub(crate) struct ArcZipStorage(pub(crate) Arc<ZipFileTemplateStorage>);

impl TemplateDefinitionStorage for ArcZipStorage {
    fn open(&self) -> Result<Box<dyn StorageHandle>> {
        self.0.open_arc()
    }

    fn storage_id(&self) -> usize {
        Arc::as_ptr(&self.0) as usize
    }
}

/// Rejects zip entry names containing `.` or `..` path segments (matching Java `ZipFile`).
fn validate_zip_entry_name(name: &str) -> Result<()> {
    if name.split('/').any(|seg| seg == "." || seg == "..") {
        return Err(io::Error::other(format!(
            "Invalid zip entry name '{name}': contains '.' or '..' segment"
        ))
        .into());
    }
    Ok(())
}

/// Reads a zip entry with a clamped capacity hint and a strict decompressed byte limit.
fn read_entry_bounded(entry: &mut zip::read::ZipFile<'_>, max_bytes: u64) -> Result<Vec<u8>> {
    let hint = usize::try_from(entry.size()).unwrap_or(0).min(MAX_PREALLOC_BYTES);
    let mut buf = Vec::with_capacity(hint);
    let limit = max_bytes.saturating_add(1);
    entry.take(limit).read_to_end(&mut buf)?;
    if (buf.len() as u64) > max_bytes {
        return Err(TemplateError::processing(format!(
            "Zip entry '{}' exceeds maximum allowed decompressed size of {} bytes",
            entry.name(),
            max_bytes
        )));
    }
    Ok(buf)
}

/// Enumerates all non-directory entries from any `Read + Seek` zip stream,
/// sorted by [`FileBeforeDirectoryComparator`].
///
/// An empty stream or one without a leading ZIP signature (`PK\x03\x04`, `PK\x05\x06`, or
/// `PK\x07\x08`) returns 0 entries without error (matching Kotlin `ZipInputStream`). A stream
/// that starts with a ZIP signature but is truncated or corrupt returns an error. Entry names
/// are preserved verbatim (no backslash or leading-`/` rewriting).
pub(crate) fn enumerate_zip_reader<R: Read + Seek>(
    mut reader: R,
    load_file_content: bool,
    always_load_suffix: &str,
) -> Result<Vec<(String, Vec<u8>)>> {
    let mut magic = [0u8; 4];
    let mut read_total = 0;
    while read_total < magic.len() {
        let n = reader.read(&mut magic[read_total..])?;
        if n == 0 {
            break;
        }
        read_total += n;
    }
    reader.seek(SeekFrom::Start(0))?;
    let has_zip_signature = read_total == 4
        && (magic == *b"PK\x03\x04" || magic == *b"PK\x05\x06" || magic == *b"PK\x07\x08");
    if !has_zip_signature {
        return Ok(Vec::new());
    }

    let mut archive = ZipArchive::new(reader)?;
    let mut entries = Vec::with_capacity(archive.len().min(4096));
    let mut total_bytes: u64 = 0;

    for i in 0..archive.len() {
        let mut entry = archive.by_index(i)?;
        let name = entry.name().to_string();
        validate_zip_entry_name(&name)?;
        if entry.is_dir() {
            continue;
        }
        let content = if load_file_content || name.ends_with(always_load_suffix) {
            let remaining = MAX_TOTAL_DECOMPRESSED_BYTES.saturating_sub(total_bytes);
            let limit = MAX_ENTRY_DECOMPRESSED_BYTES.min(remaining);
            let buf = read_entry_bounded(&mut entry, limit)?;
            total_bytes = total_bytes.saturating_add(buf.len() as u64);
            buf
        } else {
            Vec::new()
        };
        entries.push((name, content));
    }

    entries.sort_by(|(a, _), (b, _)| FileBeforeDirectoryComparator::compare(a, b));
    Ok(entries)
}

#[cfg(test)]
mod tests {
    use std::io::{Cursor, Write};

    use zip::write::SimpleFileOptions;

    use super::*;

    #[test]
    fn empty_and_non_zip_streams_return_no_entries() {
        assert!(
            enumerate_zip_reader(Cursor::new(Vec::<u8>::new()), true, ".json").unwrap().is_empty()
        );
        assert!(
            enumerate_zip_reader(Cursor::new(b"not a zip".to_vec()), true, ".json")
                .unwrap()
                .is_empty()
        );
    }

    #[test]
    fn truncated_zip_with_pk_signature_returns_error() {
        let truncated = b"PK\x03\x04truncated_payload".to_vec();
        assert!(enumerate_zip_reader(Cursor::new(truncated), true, ".json").is_err());
    }

    #[test]
    fn read_entry_bounded_rejects_entry_exceeding_limit() {
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut writer = zip::ZipWriter::new(&mut cursor);
            writer.start_file("big.txt", SimpleFileOptions::default()).unwrap();
            writer.write_all(&[b'a'; 128]).unwrap();
            writer.finish().unwrap();
        }
        cursor.set_position(0);
        let mut archive = ZipArchive::new(cursor).unwrap();
        let mut entry = archive.by_index(0).unwrap();
        let err = read_entry_bounded(&mut entry, 64).unwrap_err();
        assert!(err.to_string().contains("exceeds maximum allowed decompressed size"));
    }
}
