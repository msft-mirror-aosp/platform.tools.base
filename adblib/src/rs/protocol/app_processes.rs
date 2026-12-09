// Copyright (C) 2026 The Android Open Source Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

//! Sans-IO protobuf parser for the `track-app` device service.

use adb_server_proto_rust_proto::AppProcesses;
use protobuf::Parse;

use crate::error::{AdbError, Result};
use crate::types::{AppProcessEntry, InstructionSet};

/// Parses a binary `adb.proto.AppProcesses` payload from `track-app`, matching Kotlin's
/// `AppProcessEntryListParser`.
pub fn parse_app_processes(bytes: &[u8]) -> Result<Vec<AppProcessEntry>> {
    if bytes.is_empty() {
        return Ok(Vec::new());
    }

    let proto = AppProcesses::parse(bytes).map_err(|e| {
        AdbError::ProtoDecode(format!("Failed to decode track-app AppProcesses proto: {e}"))
    })?;

    let mut result = Vec::with_capacity(proto.process().len());
    for entry in proto.process().iter() {
        let arch = String::from_utf8_lossy(entry.architecture().as_bytes());
        // Mirror Kotlin's AppProcessEntryListParser: `package_names` is repeated (not optional)
        // in proto3, so `has_user_id()` acts as the surrogate indicating `app_info` support.
        let package_names = if entry.has_user_id() {
            Some(
                entry
                    .package_names()
                    .iter()
                    .map(|p| String::from_utf8_lossy(p.as_bytes()).into_owned())
                    .collect(),
            )
        } else {
            None
        };

        result.push(AppProcessEntry {
            pid: entry.pid() as i32,
            debuggable: entry.debuggable(),
            profileable: entry.profileable(),
            instruction_set: InstructionSet::parse(&arch),
            user_id: entry.user_id_opt(),
            process_name: entry
                .process_name_opt()
                .map(|s| String::from_utf8_lossy(s.as_bytes()).into_owned()),
            package_names,
            waiting_for_debugger: entry.waiting_for_debugger_opt(),
            uid: entry.uid_opt(),
        });
    }

    Ok(result)
}
