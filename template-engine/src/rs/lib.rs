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
pub mod engine;
pub mod error;
pub mod factory;
pub mod interpolation;
pub mod list;
pub mod loader;
pub mod parser;
pub mod sink;
pub mod storage;
pub mod transformations;
pub mod utils;
pub mod zip_storage;

pub use definition::{
    FileSelector, SchemaVersion, SourceLocation, TemplateArgument, TemplateDefinition,
    TemplateDependency, TemplateFile, TemplateFileEntry, TemplateMetadata,
    TransformationDefinition,
};
pub use dependency::DependencyInstaller;
pub use engine::{TemplateEngine, TemplateEngineImpl};
pub use error::{Result, TemplateError, concat_messages};
pub use factory::{DryRunTemplateEngine, TemplateEngineFactory};
pub use interpolation::{StringInterpolationError, evaluate_interpolation};
pub use list::{FilterTemplateDefinitionStrategy, TemplateList, TemplateListBuilder};
pub use loader::{
    ActiveLoader, TemplateFileLoader, TemplateFileLoaderWithFallback, loader_for_function,
    loader_for_map, loader_for_zip_storage, loader_with_fallback, with_loader,
};
pub use parser::TemplateDefinitionParser;
pub use sink::{
    DefaultTemplateMessageSink, MessageEntry, Severity, TemplateMessageSink, log_message,
};
pub use storage::{
    DefaultFileStorage, DryRunFileStorage, FileBeforeDirectoryComparator, TemplateFileStorage,
};
pub use zip_storage::{StorageHandle, TemplateDefinitionStorage, ZipFileTemplateStorage};

#[cfg(test)]
mod tests {
    use std::io::{Cursor, Write};
    use std::sync::Arc;

    use zip::write::SimpleFileOptions;

    use super::*;

    fn assert_send_sync<T: Send + Sync>() {}

    #[test]
    fn public_data_types_are_send_and_sync() {
        assert_send_sync::<TemplateDefinition>();
        assert_send_sync::<TemplateList>();
        assert_send_sync::<TemplateMetadata>();
        assert_send_sync::<TemplateFile>();
        assert_send_sync::<TemplateFileEntry>();
        assert_send_sync::<ZipFileTemplateStorage>();
    }

    fn build_sample_zip() -> Vec<u8> {
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut writer = zip::ZipWriter::new(&mut cursor);
            let opts = SimpleFileOptions::default();

            writer.start_file("tpl1/.template/template-definition.json", opts).unwrap();
            writer
                .write_all(
                    br#"{
  "name": "Template One",
  "short-name": "tpl-one",
  "tags": ["kotlin", "views"],
  "arguments": [{ "id": "pkg", "default-value": "com.example" }],
  "dependencies": [{ "sdk-package": "platforms;android-35" }]
}"#,
                )
                .unwrap();

            writer.start_file("tpl1/.template/icon.png", opts).unwrap();
            writer.write_all(&[0x89, 0x50, 0x4E, 0x47]).unwrap();

            writer.start_file("tpl1/Main.kt", opts).unwrap();
            writer.write_all(b"package com.example\n").unwrap();

            writer.start_file("tpl2/.template/template-definition.json", opts).unwrap();
            writer
                .write_all(
                    br#"{
  "name": "Template Two",
  "short-name": "tpl-two",
  "tags": ["compose"]
}"#,
                )
                .unwrap();
            writer.start_file("tpl2/App.kt", opts).unwrap();
            writer.write_all(b"fun main() {}\n").unwrap();

            writer.finish().unwrap();
        }
        cursor.into_inner()
    }

    #[test]
    fn filter_strategy_filters_templates() {
        let zip_bytes = build_sample_zip();
        let factory = TemplateEngineFactory::with_filter(|def| {
            def.metadata.tags.iter().any(|t| t == "compose")
        });
        let mut sink = DefaultTemplateMessageSink::new_silent(Severity::Debug);
        let mut builder = factory.create_template_list_builder(&mut sink);
        builder.load_from_zip_bytes(&zip_bytes).unwrap();
        let list = builder.to_template_list();
        assert_eq!(list.templates().len(), 1);
        assert_eq!(list.templates()[0].short_name(), "tpl-two");
    }

    #[test]
    fn copy_and_load_extra_and_template_files() {
        let zip_bytes = build_sample_zip();
        let factory = TemplateEngineFactory::new();
        let mut sink = DefaultTemplateMessageSink::new_silent(Severity::Debug);
        let mut builder = factory.create_template_list_builder(&mut sink);
        builder.load_from_zip_bytes(&zip_bytes).unwrap();
        let list = builder.to_template_list();

        let with_extra = list.copy_and_load_extra_files().unwrap();
        let tpl1 = with_extra.templates().iter().find(|t| t.short_name() == "tpl-one").unwrap();
        assert_eq!(tpl1.extra_files.len(), 1);
        assert_eq!(tpl1.extra_files[0].relative_path, ".template/icon.png");

        let loaded_extra =
            with_loader(tpl1.loader.as_ref(), |active| active.load_file(&tpl1.extra_files[0]))
                .unwrap();
        assert_eq!(loaded_extra.content, vec![0x89, 0x50, 0x4E, 0x47]);

        // Primary file still loads via fallback loader.
        let loaded_main =
            with_loader(tpl1.loader.as_ref(), |active| active.load_file(&tpl1.files[0])).unwrap();
        assert_eq!(loaded_main.content, b"package com.example\n");

        let with_all = list.copy_and_load_all_files().unwrap();
        assert_eq!(with_all.templates().len(), 2);
    }

    #[test]
    fn dependency_installer_error_propagates_to_sink() {
        struct FailingInstaller;
        impl DependencyInstaller for FailingInstaller {
            fn install_android_sdk_package(&mut self, package_path: &str) -> Result<()> {
                Err(TemplateError::processing(format!("failed to install {package_path}")))
            }
        }

        let zip_bytes = build_sample_zip();
        let factory = TemplateEngineFactory::new();
        let mut sink = DefaultTemplateMessageSink::new_silent(Severity::Info);
        let mut builder = factory.create_template_list_builder(&mut sink);
        builder.load_from_zip_bytes(&zip_bytes).unwrap();
        let list = builder.to_template_list();
        let tpl = list.templates().iter().find(|t| t.short_name() == "tpl-one").unwrap().clone();

        let mut installer = FailingInstaller;
        let dest = std::env::temp_dir().join("template_engine_rust_dep_err_test_nonexistent");
        let mut engine =
            factory.create_default_engine(&mut sink, &mut installer, Box::new(move || dest), false);
        engine.process_template(&tpl, &[], &[]);
        drop(engine);
        assert!(sink.has_errors());
        assert!(sink.messages().iter().any(|m| {
            m.severity == Severity::Error
                && m.message
                    .contains("Error installing SDK package platforms;android-35: failed to install platforms;android-35")
        }));
    }

    #[test]
    fn dry_run_engine_logs_sdk_install_and_files_without_writing() {
        let zip_bytes = build_sample_zip();
        let factory = TemplateEngineFactory::new();
        let mut sink = DefaultTemplateMessageSink::new_silent(Severity::Verbose);
        let mut builder = factory.create_template_list_builder(&mut sink);
        builder.load_from_zip_bytes(&zip_bytes).unwrap();
        let list = builder.to_template_list();
        let tpl = list.templates().iter().find(|t| t.short_name() == "tpl-one").unwrap().clone();

        let dest = std::env::temp_dir().join("template_engine_rust_dry_run_nonexistent");
        let dest_check = dest.clone();
        let mut engine = factory.create_dry_run_engine(&mut sink, Box::new(move || dest), false);
        engine.process_template(&tpl, &[], &[]);
        drop(engine);
        assert!(!sink.has_errors());
        assert!(!dest_check.exists());
        assert!(sink.messages().iter().any(|m| {
            m.severity == Severity::Info
                && m.message == "Dry run: Would install Android SDK package 'platforms;android-35'"
        }));
    }

    #[test]
    fn loader_for_function_works() {
        let loader: Arc<dyn TemplateFileLoader> = loader_for_function(|entry| {
            Ok(TemplateFile::new(entry.relative_path.clone(), b"hello".to_vec()))
        });
        let file = with_loader(loader.as_ref(), |active| {
            active.load_file(&TemplateFileEntry::new("a.txt"))
        })
        .unwrap();
        assert_eq!(file.content, b"hello");
    }
}
