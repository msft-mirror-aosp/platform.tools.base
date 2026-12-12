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

//! Thin pass-through conformance harness wrapping Rust `template_engine`.
//!
//! Matches `KotlinHarnessMain.kt`'s exact `--batch` JSON-lines protocol and one-shot CLI
//! (`list` and `process` subcommands) using `template_engine::utils::json`.

#![forbid(unsafe_code)]

use std::collections::HashSet;
use std::fs;
use std::io::{self, BufRead, Write};
use std::path::PathBuf;

use template_engine::utils::json::{JsonElement, JsonValue, parse_json};
use template_engine::{
    DefaultTemplateMessageSink, DependencyInstaller, MessageEntry, Result, Severity,
    TemplateDefinition, TemplateEngine, TemplateEngineFactory, TemplateList, TemplateMessageSink,
    with_loader,
};

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let stdout = io::stdout();
    let mut out = io::BufWriter::new(stdout.lock());

    if args.len() == 1 && args[0] == "--batch" {
        let stdin = io::stdin();
        for line_res in stdin.lock().lines() {
            let Ok(line) = line_res else {
                break;
            };
            let trimmed = line.trim();
            if trimmed.is_empty() {
                continue;
            }
            let resp = handle_json_line(trimmed);
            let _ = writeln!(out, "{}", resp.to_json_string());
            let _ = out.flush();
        }
        return;
    }

    let resp = match parse_cli_args(&args) {
        Ok(cmd) => execute_command(&cmd),
        Err(msg) => error_json(&msg),
    };
    let _ = writeln!(out, "{}", resp.to_json_string());
    let _ = out.flush();
}

fn handle_json_line(line: &str) -> JsonValue {
    match parse_json(line) {
        Ok(elem) if elem.as_object().is_some() => execute_command(&elem),
        Ok(_) => error_json("Harness error: expected JSON object"),
        Err(err) => error_json(&format!("Harness error: {err}")),
    }
}

fn execute_command(cmd: &JsonElement) -> JsonValue {
    let Some(op) = cmd.get("op").and_then(JsonElement::as_str) else {
        return error_json("Missing 'op'");
    };
    match op {
        "list" => handle_list(cmd),
        "process" => handle_process(cmd),
        other => error_json(&format!("Unknown op: {other}")),
    }
}

fn build_factory(cmd: &JsonElement) -> TemplateEngineFactory {
    let filter_tags: Option<HashSet<String>> = cmd
        .get("filter_tags")
        .and_then(JsonElement::as_array)
        .map(|arr| arr.iter().filter_map(|e| e.as_str().map(str::to_string)).collect());
    let filter_short_names: Option<HashSet<String>> = cmd
        .get("filter_short_names")
        .and_then(JsonElement::as_array)
        .map(|arr| arr.iter().filter_map(|e| e.as_str().map(str::to_string)).collect());

    if filter_tags.is_none() && filter_short_names.is_none() {
        return TemplateEngineFactory::new();
    }

    TemplateEngineFactory::with_filter(move |def| {
        let tags_ok = match &filter_tags {
            None => true,
            Some(wanted) => wanted.iter().any(|tag| def.metadata.tags.iter().any(|t| t == tag)),
        };
        let name_ok = match &filter_short_names {
            None => true,
            Some(wanted) => wanted.contains(def.short_name()),
        };
        tags_ok && name_ok
    })
}

fn load_templates(
    cmd: &JsonElement,
    factory: &TemplateEngineFactory,
    sink: &mut dyn TemplateMessageSink,
) -> std::result::Result<TemplateList, String> {
    let zips: Vec<&str> = cmd
        .get("zips")
        .and_then(JsonElement::as_array)
        .map(|arr| arr.iter().filter_map(JsonElement::as_str).collect())
        .unwrap_or_default();
    let load_mode = cmd.get("load_mode").and_then(JsonElement::as_str).unwrap_or("file");

    let mut builder = factory.create_template_list_builder(sink);
    for zip_str in zips {
        let zip_path = PathBuf::from(zip_str);
        match load_mode {
            "file" => {
                builder.load_from_zip_file(&zip_path).map_err(|e| e.to_string())?;
            }
            "stream" => {
                let bytes = fs::read(&zip_path).map_err(|e| e.to_string())?;
                builder.load_from_zip_bytes(&bytes).map_err(|e| e.to_string())?;
            }
            other => return Err(format!("Unknown load_mode: {other}")),
        }
    }

    let mut list = builder.to_template_list();
    let copy_load = cmd.get("copy_load").and_then(JsonElement::as_str).unwrap_or("none");
    match copy_load {
        "extra" => list = list.copy_and_load_extra_files().map_err(|e| e.to_string())?,
        "template" => list = list.copy_and_load_template_files().map_err(|e| e.to_string())?,
        "all" => list = list.copy_and_load_all_files().map_err(|e| e.to_string())?,
        "none" => {}
        other => return Err(format!("Unknown copy_load: {other}")),
    }
    Ok(list)
}

fn handle_list(cmd: &JsonElement) -> JsonValue {
    let severity_str = cmd.get("severity").and_then(JsonElement::as_str).unwrap_or("info");
    let severity = match parse_severity(severity_str) {
        Ok(s) => s,
        Err(msg) => return error_json(&msg),
    };
    let mut sink = DefaultTemplateMessageSink::new_silent(severity);
    let factory = build_factory(cmd);
    let read_extra_files =
        cmd.get("read_extra_files").and_then(JsonElement::as_bool).unwrap_or(false);

    match load_templates(cmd, &factory, &mut sink) {
        Ok(list) => {
            let mut templates_arr = Vec::new();
            for t in list.templates() {
                match serialize_template(t, read_extra_files) {
                    Ok(obj) => templates_arr.push(je(obj)),
                    Err(err) => {
                        return json_obj(vec![
                            ("ok", JsonValue::Bool(false)),
                            ("has_errors", JsonValue::Bool(true)),
                            ("error", JsonValue::String(err)),
                            ("messages", serialize_messages(sink.messages())),
                        ]);
                    }
                }
            }
            json_obj(vec![
                ("ok", JsonValue::Bool(true)),
                ("has_errors", JsonValue::Bool(sink.has_errors())),
                ("messages", serialize_messages(sink.messages())),
                ("templates", JsonValue::Array(templates_arr)),
            ])
        }
        Err(err) => json_obj(vec![
            ("ok", JsonValue::Bool(false)),
            ("has_errors", JsonValue::Bool(true)),
            ("error", JsonValue::String(err)),
            ("messages", serialize_messages(sink.messages())),
        ]),
    }
}

struct RecordingInstaller {
    installed: Vec<String>,
    fail_pkg: Option<String>,
}

impl DependencyInstaller for RecordingInstaller {
    fn install_android_sdk_package(&mut self, package_path: &str) -> Result<()> {
        self.installed.push(package_path.to_string());
        if let Some(fail) = &self.fail_pkg
            && (fail == "*" || fail == package_path)
        {
            return Err(io::Error::other(format!(
                "Simulated SDK install failure for {package_path}"
            ))
            .into());
        }
        Ok(())
    }
}

fn handle_process(cmd: &JsonElement) -> JsonValue {
    let severity_str = cmd.get("severity").and_then(JsonElement::as_str).unwrap_or("info");
    let severity = match parse_severity(severity_str) {
        Ok(s) => s,
        Err(msg) => return error_json(&msg),
    };
    let mut sink = DefaultTemplateMessageSink::new_silent(severity);
    let factory = build_factory(cmd);

    let Some(template_short_name) = cmd.get("template").and_then(JsonElement::as_str) else {
        return error_json("Missing 'template'");
    };
    let Some(dest_str) = cmd.get("dest").and_then(JsonElement::as_str) else {
        return error_json("Missing 'dest'");
    };
    let dry_run = cmd.get("dry_run").and_then(JsonElement::as_bool).unwrap_or(false);
    let overwrite = cmd.get("overwrite").and_then(JsonElement::as_bool).unwrap_or(false);
    let fail_sdk_pkg =
        cmd.get("fail_sdk_install").and_then(JsonElement::as_str).map(str::to_string);
    let predefined = parse_string_map(cmd.get("predefined"));
    let explicit_args = parse_string_map(cmd.get("args"));

    let mut installer = RecordingInstaller { installed: Vec::new(), fail_pkg: fail_sdk_pkg };

    let list = match load_templates(cmd, &factory, &mut sink) {
        Ok(l) => l,
        Err(err) => {
            return json_obj(vec![
                ("ok", JsonValue::Bool(false)),
                ("has_errors", JsonValue::Bool(true)),
                ("error", JsonValue::String(err)),
                ("messages", serialize_messages(sink.messages())),
                ("installed_sdk_packages", JsonValue::Array(Vec::new())),
            ]);
        }
    };

    let Some(template) =
        list.templates().iter().find(|t| t.short_name() == template_short_name).cloned()
    else {
        return json_obj(vec![
            ("ok", JsonValue::Bool(false)),
            ("has_errors", JsonValue::Bool(true)),
            ("error", JsonValue::String(format!("Template not found: {template_short_name}"))),
            ("messages", serialize_messages(sink.messages())),
            ("installed_sdk_packages", JsonValue::Array(Vec::new())),
        ]);
    };

    let dest_path = PathBuf::from(dest_str);
    if dry_run {
        let mut engine =
            factory.create_dry_run_engine(&mut sink, Box::new(move || dest_path), overwrite);
        engine.process_template(&template, &predefined, &explicit_args);
    } else {
        let mut engine = factory.create_default_engine(
            &mut sink,
            &mut installer,
            Box::new(move || dest_path),
            overwrite,
        );
        engine.process_template(&template, &predefined, &explicit_args);
    }

    let pkgs = installer.installed.into_iter().map(|p| je(JsonValue::String(p))).collect();
    json_obj(vec![
        ("ok", JsonValue::Bool(true)),
        ("has_errors", JsonValue::Bool(sink.has_errors())),
        ("messages", serialize_messages(sink.messages())),
        ("installed_sdk_packages", JsonValue::Array(pkgs)),
    ])
}

fn serialize_template(
    t: &TemplateDefinition,
    read_extra_files: bool,
) -> std::result::Result<JsonValue, String> {
    let tags = t.metadata.tags.iter().map(|tag| je(JsonValue::String(tag.clone()))).collect();

    let args = t
        .metadata
        .arguments
        .iter()
        .map(|arg| {
            je(json_obj(vec![
                ("id", JsonValue::String(arg.id.clone())),
                ("default_value", JsonValue::String(arg.default_value.clone())),
                ("source_location", JsonValue::String(arg.source_location.to_string())),
            ]))
        })
        .collect();

    let deps = t
        .metadata
        .dependencies
        .iter()
        .map(|dep| {
            je(json_obj(vec![
                ("sdk_package", JsonValue::String(dep.sdk_package.clone())),
                ("source_location", JsonValue::String(dep.source_location.to_string())),
            ]))
        })
        .collect();

    let files = t.files.iter().map(|f| je(JsonValue::String(f.relative_path.clone()))).collect();

    let extra_files =
        t.extra_files.iter().map(|f| je(JsonValue::String(f.relative_path.clone()))).collect();

    let mut entries = vec![
        ("name".to_string(), je(JsonValue::String(t.name().to_string()))),
        ("short_name".to_string(), je(JsonValue::String(t.short_name().to_string()))),
        ("tags".to_string(), je(JsonValue::Array(tags))),
        (
            "schema_version".to_string(),
            je(JsonValue::String(t.metadata.schema_version.to_string())),
        ),
        (
            "source_location".to_string(),
            je(JsonValue::String(t.metadata.source_location.to_string())),
        ),
        ("arguments".to_string(), je(JsonValue::Array(args))),
        ("dependencies".to_string(), je(JsonValue::Array(deps))),
        ("files".to_string(), je(JsonValue::Array(files))),
        ("extra_files".to_string(), je(JsonValue::Array(extra_files))),
    ];

    if read_extra_files && !t.extra_files.is_empty() {
        let hex_entries = with_loader(t.loader.as_ref(), |active| {
            let mut out = Vec::new();
            for entry in &t.extra_files {
                let loaded = active.load_file(entry)?;
                out.push((
                    entry.relative_path.clone(),
                    je(JsonValue::String(to_hex(&loaded.content))),
                ));
            }
            Ok(out)
        })
        .map_err(|e| e.to_string())?;
        entries.push(("extra_file_hex".to_string(), je(JsonValue::Object(hex_entries))));
    }

    Ok(JsonValue::Object(entries))
}

fn serialize_messages(messages: &[MessageEntry]) -> JsonValue {
    let arr = messages
        .iter()
        .map(|m| {
            je(json_obj(vec![
                ("severity", JsonValue::String(m.severity.as_str().to_string())),
                ("message", JsonValue::String(m.message.clone())),
            ]))
        })
        .collect();
    JsonValue::Array(arr)
}

fn parse_severity(s: &str) -> std::result::Result<Severity, String> {
    match s.to_lowercase().as_str() {
        "debug" => Ok(Severity::Debug),
        "verbose" => Ok(Severity::Verbose),
        "info" => Ok(Severity::Info),
        "warn" => Ok(Severity::Warn),
        "error" => Ok(Severity::Error),
        other => Err(format!("Unknown severity: {other}")),
    }
}

fn parse_string_map(elem: Option<&JsonElement>) -> Vec<(String, String)> {
    let Some(entries) = elem.and_then(JsonElement::as_object) else {
        return Vec::new();
    };
    entries.iter().filter_map(|(k, v)| v.as_str().map(|s| (k.clone(), s.to_string()))).collect()
}

fn to_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0F) as usize] as char);
    }
    out
}

fn je(value: JsonValue) -> JsonElement {
    JsonElement::new(0, value)
}

fn json_obj(entries: Vec<(&str, JsonValue)>) -> JsonValue {
    JsonValue::Object(entries.into_iter().map(|(k, v)| (k.to_string(), je(v))).collect())
}

fn error_json(message: &str) -> JsonValue {
    json_obj(vec![
        ("ok", JsonValue::Bool(false)),
        ("has_errors", JsonValue::Bool(true)),
        ("error", JsonValue::String(message.to_string())),
        ("messages", JsonValue::Array(Vec::new())),
    ])
}

fn parse_cli_args(args: &[String]) -> std::result::Result<JsonElement, String> {
    if args.is_empty() {
        return Err("Expected subcommand: list | process | --batch".to_string());
    }
    let mut entries: Vec<(String, JsonElement)> = Vec::new();
    entries.push(("op".to_string(), je(JsonValue::String(args[0].clone()))));

    let mut zips: Vec<JsonElement> = Vec::new();
    let mut predefined: Vec<(String, JsonElement)> = Vec::new();
    let mut explicit: Vec<(String, JsonElement)> = Vec::new();

    let mut i = 1;
    while i < args.len() {
        let flag = args[i].as_str();
        let next_val = |idx: &mut usize| -> std::result::Result<String, String> {
            *idx += 1;
            args.get(*idx).cloned().ok_or_else(|| format!("Missing value for flag {flag}"))
        };
        match flag {
            "--zip" => {
                zips.push(je(JsonValue::String(next_val(&mut i)?)));
            }
            "--load-mode" => {
                entries.push(("load_mode".to_string(), je(JsonValue::String(next_val(&mut i)?))));
            }
            "--severity" => {
                entries.push(("severity".to_string(), je(JsonValue::String(next_val(&mut i)?))));
            }
            "--template" => {
                entries.push(("template".to_string(), je(JsonValue::String(next_val(&mut i)?))));
            }
            "--dest" => {
                entries.push(("dest".to_string(), je(JsonValue::String(next_val(&mut i)?))));
            }
            "--dry-run" => {
                entries.push(("dry_run".to_string(), je(JsonValue::Bool(true))));
            }
            "--overwrite" => {
                entries.push(("overwrite".to_string(), je(JsonValue::Bool(true))));
            }
            "--fail-sdk-install" => {
                entries.push((
                    "fail_sdk_install".to_string(),
                    je(JsonValue::String(next_val(&mut i)?)),
                ));
            }
            "--predefined" => {
                let raw = next_val(&mut i)?;
                let (k, v) = raw.split_once('=').unwrap_or((raw.as_str(), ""));
                predefined.push((k.to_string(), je(JsonValue::String(v.to_string()))));
            }
            "--arg" => {
                let raw = next_val(&mut i)?;
                let (k, v) = raw.split_once('=').unwrap_or((raw.as_str(), ""));
                explicit.push((k.to_string(), je(JsonValue::String(v.to_string()))));
            }
            other => return Err(format!("Unknown CLI flag: {other}")),
        }
        i += 1;
    }

    entries.push(("zips".to_string(), je(JsonValue::Array(zips))));
    entries.push(("predefined".to_string(), je(JsonValue::Object(predefined))));
    entries.push(("args".to_string(), je(JsonValue::Object(explicit))));
    Ok(je(JsonValue::Object(entries)))
}
