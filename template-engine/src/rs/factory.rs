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

//! `TemplateEngineFactory` matching `TemplateEngineFactory.kt` and
//! `TemplateEngineFactoryImpl.kt`.

use std::cell::RefCell;
use std::path::PathBuf;
use std::rc::Rc;
use std::sync::Arc;

use crate::definition::TemplateDefinition;
use crate::dependency::DependencyInstaller;
use crate::engine::TemplateEngineImpl;
use crate::error::Result;
use crate::list::{FilterTemplateDefinitionStrategy, TemplateListBuilder};
use crate::sink::{Severity, TemplateMessageSink, log_message};
use crate::storage::{DefaultFileStorage, DryRunFileStorage};
use crate::transformations::TransformationRegistry;

/// Factory for creating [`TemplateListBuilder`] and [`crate::TemplateEngine`] instances.
pub struct TemplateEngineFactory {
    filter: FilterTemplateDefinitionStrategy,
    registry: TransformationRegistry,
}

impl Default for TemplateEngineFactory {
    fn default() -> Self {
        Self::new()
    }
}

impl TemplateEngineFactory {
    /// Creates a default factory that accepts all template definitions.
    pub fn new() -> Self {
        Self { filter: Arc::new(|_| true), registry: TransformationRegistry::new() }
    }

    /// Creates a factory with a custom filter predicate for discovered templates.
    pub fn with_filter(
        filter: impl Fn(&TemplateDefinition) -> bool + Send + Sync + 'static,
    ) -> Self {
        Self { filter: Arc::new(filter), registry: TransformationRegistry::new() }
    }

    /// Creates a [`TemplateListBuilder`] writing diagnostics to `sink`.
    pub fn create_template_list_builder<'a>(
        &self,
        sink: &'a mut dyn TemplateMessageSink,
    ) -> TemplateListBuilder<'a> {
        TemplateListBuilder::new(sink, Arc::clone(&self.filter))
    }

    /// Creates a [`TemplateEngineImpl`] that writes transformed template files to disk.
    pub fn create_default_engine<'a>(
        &'a self,
        sink: &'a mut dyn TemplateMessageSink,
        installer: &'a mut dyn DependencyInstaller,
        destination_path_provider: Box<dyn FnOnce() -> PathBuf + 'a>,
        overwrite_existing_files: bool,
    ) -> TemplateEngineImpl<'a> {
        let storage =
            Box::new(DefaultFileStorage::new(destination_path_provider, overwrite_existing_files));
        let installer_ref = Box::new(BorrowedInstaller(installer));
        TemplateEngineImpl::new(sink, &self.registry, storage, installer_ref)
    }

    /// Creates a [`TemplateEngineImpl`] that simulates template processing without writing to disk.
    ///
    /// Note: in dry-run mode, SDK package installation logs
    /// `"Dry run: Would install Android SDK package '<packagePath>'"` at `Severity::Info`
    /// to `sink` (matching `TemplateEngineFactoryImpl.kt`).
    pub fn create_dry_run_engine<'a>(
        &'a self,
        sink: &'a mut dyn TemplateMessageSink,
        destination_path_provider: Box<dyn FnOnce() -> PathBuf + 'a>,
        overwrite_existing_files: bool,
    ) -> DryRunTemplateEngine<'a> {
        DryRunTemplateEngine {
            sink,
            registry: &self.registry,
            storage: DryRunFileStorage::new(destination_path_provider, overwrite_existing_files),
        }
    }
}

struct BorrowedInstaller<'a>(&'a mut dyn DependencyInstaller);

impl DependencyInstaller for BorrowedInstaller<'_> {
    fn install_android_sdk_package(&mut self, package_path: &str) -> Result<()> {
        self.0.install_android_sdk_package(package_path)
    }
}

/// Dry-run engine wrapper that records simulated SDK install messages directly to the
/// shared [`TemplateMessageSink`] without double-borrowing `sink`.
pub struct DryRunTemplateEngine<'a> {
    sink: &'a mut dyn TemplateMessageSink,
    registry: &'a TransformationRegistry,
    storage: DryRunFileStorage<'a>,
}

impl crate::engine::TemplateEngine for DryRunTemplateEngine<'_> {
    fn process_template(
        &mut self,
        template: &TemplateDefinition,
        predefined_arguments: &[(String, String)],
        explicit_arguments: &[(String, String)],
    ) {
        let pending = Rc::new(RefCell::new(Vec::new()));
        let mut runner = DryRunInstallerSink { inner: self.sink, pending: Rc::clone(&pending) };
        let installer = DryRunRecordingInstaller(pending);
        let storage_box = Box::new(BorrowedStorage(&mut self.storage));
        let installer_box = Box::new(installer);
        let mut engine =
            TemplateEngineImpl::new(&mut runner, self.registry, storage_box, installer_box);
        engine.process_template(template, predefined_arguments, explicit_arguments);
        drop(engine);
        runner.flush_pending();
    }
}

struct BorrowedStorage<'a, 'b>(&'a mut DryRunFileStorage<'b>);

impl crate::storage::TemplateFileStorage for BorrowedStorage<'_, '_> {
    fn destination_path(&mut self) -> &std::path::Path {
        self.0.destination_path()
    }

    fn check_destination_directory_is_empty(&mut self) -> Result<()> {
        self.0.check_destination_directory_is_empty()
    }

    fn create_destination_directory(&mut self, sink: &mut dyn TemplateMessageSink) -> Result<()> {
        self.0.create_destination_directory(sink)
    }

    fn save_file(
        &mut self,
        sink: &mut dyn TemplateMessageSink,
        template_file: &crate::definition::TemplateFile,
    ) -> Result<()> {
        self.0.save_file(sink, template_file)
    }
}

struct DryRunInstallerSink<'a> {
    inner: &'a mut dyn TemplateMessageSink,
    pending: Rc<RefCell<Vec<String>>>,
}

impl DryRunInstallerSink<'_> {
    fn flush_pending(&mut self) {
        let packages: Vec<String> = self.pending.borrow_mut().drain(..).collect();
        for pkg in packages {
            log_message(self.inner, Severity::Info, || {
                format!("Dry run: Would install Android SDK package '{pkg}'")
            });
        }
    }
}

impl TemplateMessageSink for DryRunInstallerSink<'_> {
    fn output_severity(&self) -> Severity {
        self.inner.output_severity()
    }

    fn message(&mut self, severity: Severity, message: &str) {
        self.flush_pending();
        self.inner.message(severity, message);
    }

    fn has_errors(&self) -> bool {
        self.inner.has_errors()
    }
}

struct DryRunRecordingInstaller(Rc<RefCell<Vec<String>>>);

impl DependencyInstaller for DryRunRecordingInstaller {
    fn install_android_sdk_package(&mut self, package_path: &str) -> Result<()> {
        self.0.borrow_mut().push(package_path.to_string());
        Ok(())
    }
}
