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

//! Template file loader abstractions matching `TemplateFileLoader.kt` and
//! `TemplateFileLoaderWithFallback.kt`.

use std::collections::HashMap;
use std::sync::Arc;

use crate::definition::{TemplateFile, TemplateFileEntry};
use crate::error::{Result, TemplateError};
use crate::zip_storage::{
    ArcZipStorage, NoStorage, TemplateDefinitionStorage, ZipFileTemplateStorage,
};

/// Active loader handle passed to callbacks inside [`TemplateFileLoader::with_loader`].
pub trait ActiveLoader {
    fn load_file(&self, entry: &TemplateFileEntry) -> Result<TemplateFile>;
}

/// Provides access to [`TemplateFile`] contents for a template's [`TemplateFileEntry`] items.
pub trait TemplateFileLoader: Send + Sync {
    /// Returns the underlying [`TemplateDefinitionStorage`] used by this loader.
    fn storage(&self) -> Arc<dyn TemplateDefinitionStorage>;

    /// Opens the underlying storage for the duration of `block` and invokes `block` with an
    /// [`ActiveLoader`].
    fn with_loader_dyn(&self, block: &mut dyn FnMut(&dyn ActiveLoader) -> Result<()>)
    -> Result<()>;
}

/// Helper extension function providing ergonomic generic return values on top of
/// [`TemplateFileLoader::with_loader_dyn`].
pub fn with_loader<R>(
    loader: &dyn TemplateFileLoader,
    block: impl FnOnce(&dyn ActiveLoader) -> Result<R>,
) -> Result<R> {
    let mut block = Some(block);
    let mut result: Option<Result<R>> = None;
    loader.with_loader_dyn(&mut |active| {
        if let Some(f) = block.take() {
            match f(active) {
                Ok(val) => result = Some(Ok(val)),
                Err(e) => return Err(e),
            }
        }
        Ok(())
    })?;
    result.expect("with_loader_dyn must invoke callback once")
}

/// Creates a [`TemplateFileLoader`] backed by an in-memory map of preloaded files.
pub fn loader_for_map(
    map: HashMap<TemplateFileEntry, TemplateFile>,
) -> Arc<dyn TemplateFileLoader> {
    loader_for_function(move |entry| {
        map.get(entry).cloned().ok_or_else(|| {
            TemplateError::processing(format!(
                "Unknown template entry 'TemplateFileEntry(relativePath={})'",
                entry.relative_path
            ))
        })
    })
}

/// Creates a [`TemplateFileLoader`] backed by a thread-safe function.
pub fn loader_for_function<F>(func: F) -> Arc<dyn TemplateFileLoader>
where
    F: Fn(&TemplateFileEntry) -> Result<TemplateFile> + Send + Sync + 'static,
{
    Arc::new(FunctionTemplateFileLoader { func, storage: Arc::new(NoStorage) })
}

/// Creates a [`TemplateFileLoader`] reading lazily from a [`ZipFileTemplateStorage`].
pub fn loader_for_zip_storage(
    zip_storage: Arc<ZipFileTemplateStorage>,
    root_path: impl Into<String>,
) -> Arc<dyn TemplateFileLoader> {
    let storage: Arc<dyn TemplateDefinitionStorage> =
        Arc::new(ArcZipStorage(Arc::clone(&zip_storage)));
    Arc::new(ZipTemplateFileLoader { zip_storage, storage, root_path: root_path.into() })
}

/// Creates a [`TemplateFileLoader`] that checks `loaded_files` first and falls back to
/// `fallback_loader` for any uncached entry.
pub fn loader_with_fallback(
    loaded_files: HashMap<TemplateFileEntry, TemplateFile>,
    fallback_loader: Arc<dyn TemplateFileLoader>,
) -> Arc<dyn TemplateFileLoader> {
    Arc::new(TemplateFileLoaderWithFallback { loaded_files, fallback_loader })
}

struct FunctionTemplateFileLoader<F> {
    func: F,
    storage: Arc<dyn TemplateDefinitionStorage>,
}

impl<F> ActiveLoader for FunctionTemplateFileLoader<F>
where
    F: Fn(&TemplateFileEntry) -> Result<TemplateFile> + Send + Sync,
{
    fn load_file(&self, entry: &TemplateFileEntry) -> Result<TemplateFile> {
        (self.func)(entry)
    }
}

impl<F> TemplateFileLoader for FunctionTemplateFileLoader<F>
where
    F: Fn(&TemplateFileEntry) -> Result<TemplateFile> + Send + Sync + 'static,
{
    fn storage(&self) -> Arc<dyn TemplateDefinitionStorage> {
        Arc::clone(&self.storage)
    }

    fn with_loader_dyn(
        &self,
        block: &mut dyn FnMut(&dyn ActiveLoader) -> Result<()>,
    ) -> Result<()> {
        block(self)
    }
}

struct ZipTemplateFileLoader {
    zip_storage: Arc<ZipFileTemplateStorage>,
    storage: Arc<dyn TemplateDefinitionStorage>,
    root_path: String,
}

struct ZipActiveLoader<'a> {
    zip_storage: &'a ZipFileTemplateStorage,
    root_path: &'a str,
}

impl ActiveLoader for ZipActiveLoader<'_> {
    fn load_file(&self, entry: &TemplateFileEntry) -> Result<TemplateFile> {
        let full_path = if self.root_path.is_empty() {
            entry.relative_path.clone()
        } else {
            format!("{}/{}", self.root_path, entry.relative_path)
        };
        let content = self.zip_storage.read_entry(&full_path)?;
        Ok(TemplateFile::new(entry.relative_path.clone(), content))
    }
}

impl TemplateFileLoader for ZipTemplateFileLoader {
    fn storage(&self) -> Arc<dyn TemplateDefinitionStorage> {
        Arc::clone(&self.storage)
    }

    fn with_loader_dyn(
        &self,
        block: &mut dyn FnMut(&dyn ActiveLoader) -> Result<()>,
    ) -> Result<()> {
        let _handle = self.zip_storage.open_arc()?;
        let active = ZipActiveLoader { zip_storage: &self.zip_storage, root_path: &self.root_path };
        block(&active)
    }
}

/// Loader checking an in-memory map first and falling back to another loader,
/// matching `TemplateFileLoaderWithFallback.kt`.
pub struct TemplateFileLoaderWithFallback {
    loaded_files: HashMap<TemplateFileEntry, TemplateFile>,
    fallback_loader: Arc<dyn TemplateFileLoader>,
}

struct FallbackActiveLoader<'a> {
    loaded_files: &'a HashMap<TemplateFileEntry, TemplateFile>,
    fallback: &'a dyn ActiveLoader,
}

impl ActiveLoader for FallbackActiveLoader<'_> {
    fn load_file(&self, entry: &TemplateFileEntry) -> Result<TemplateFile> {
        if let Some(file) = self.loaded_files.get(entry) {
            return Ok(file.clone());
        }
        self.fallback.load_file(entry)
    }
}

impl TemplateFileLoader for TemplateFileLoaderWithFallback {
    fn storage(&self) -> Arc<dyn TemplateDefinitionStorage> {
        self.fallback_loader.storage()
    }

    fn with_loader_dyn(
        &self,
        block: &mut dyn FnMut(&dyn ActiveLoader) -> Result<()>,
    ) -> Result<()> {
        let loaded_files = &self.loaded_files;
        self.fallback_loader.with_loader_dyn(&mut |fallback| {
            let active = FallbackActiveLoader { loaded_files, fallback };
            block(&active)
        })
    }
}
