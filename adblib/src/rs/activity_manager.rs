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

//! [`AdbActivityManagerServices`]: `am` shell commands (`force-stop`, `crash`, `gc`, `capabilities`).

use adb_server_proto_rust_proto::Capabilities;
use protobuf::Parse;

use crate::channel::CancelHandle;
use crate::error::{AdbError, Result};
use crate::session::AdbSession;
use crate::shell::{ByteArrayCommandResult, ByteArrayShellCollector};
use crate::types::{AmCapabilitiesResult, AmVmInfo, DeviceSelector};

/// Support for executing Android `am` (ActivityManager) shell commands on a device.
///
/// Mirrors Kotlin's `AdbActivityManagerServicesImpl`.
pub struct AdbActivityManagerServices<'a> {
    session: &'a AdbSession,
}

impl<'a> AdbActivityManagerServices<'a> {
    pub(crate) fn new(session: &'a AdbSession) -> Self {
        Self { session }
    }

    /// Returns the parent [`AdbSession`].
    pub fn session(&self) -> &'a AdbSession {
        self.session
    }

    /// Terminates an app via `am force-stop <package_name>`.
    pub fn force_stop(&self, device: &DeviceSelector, package_name: &str) -> Result<()> {
        self.force_stop_with_cancel(device, package_name, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::force_stop`].
    pub fn force_stop_with_cancel(
        &self,
        device: &DeviceSelector,
        package_name: &str,
        cancel: &CancelHandle,
    ) -> Result<()> {
        validate_package_name(package_name)?;
        self.run_am_command(device, &format!("am force-stop {package_name}"), cancel)?;
        Ok(())
    }

    /// Crashes an app via `am crash <package_name>` (API > 26).
    pub fn crash(&self, device: &DeviceSelector, package_name: &str) -> Result<()> {
        self.crash_with_cancel(device, package_name, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::crash`].
    pub fn crash_with_cancel(
        &self,
        device: &DeviceSelector,
        package_name: &str,
        cancel: &CancelHandle,
    ) -> Result<()> {
        validate_package_name(package_name)?;
        self.run_am_command(device, &format!("am crash {package_name}"), cancel)?;
        Ok(())
    }

    /// Triggers garbage collection on `pid` via `am gc <pid>`.
    pub fn gc(&self, device: &DeviceSelector, pid: i32) -> Result<()> {
        self.gc_with_cancel(device, pid, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::gc`].
    pub fn gc_with_cancel(
        &self,
        device: &DeviceSelector,
        pid: i32,
        cancel: &CancelHandle,
    ) -> Result<()> {
        self.run_am_command(device, &format!("am gc {pid}"), cancel)?;
        Ok(())
    }

    /// Queries device/VM capabilities via `am capabilities --protobuf` (API 34+).
    pub fn capabilities(&self, device: &DeviceSelector) -> Result<AmCapabilitiesResult> {
        self.capabilities_with_cancel(device, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::capabilities`].
    pub fn capabilities_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: &CancelHandle,
    ) -> Result<AmCapabilitiesResult> {
        let am_command = "am capabilities --protobuf";
        let result = self.run_am_command(device, am_command, cancel)?;
        let proto = Capabilities::parse(&result.stdout).map_err(|e| AdbError::ActivityManager {
            device: device.clone(),
            command: am_command.to_string(),
            error_output: format!("Error processing protobuf: {e}"),
        })?;

        let capabilities = proto
            .values()
            .iter()
            .map(|c| String::from_utf8_lossy(c.name().as_bytes()).into_owned())
            .collect();
        let vm_capabilities = proto
            .vm_capabilities()
            .iter()
            .map(|c| String::from_utf8_lossy(c.name().as_bytes()).into_owned())
            .collect();
        let framework_capabilities = proto
            .framework_capabilities()
            .iter()
            .map(|c| String::from_utf8_lossy(c.name().as_bytes()).into_owned())
            .collect();

        // Mirror Kotlin: `if (protoCapabilities.vmInfo == VMInfo.getDefaultInstance()) null else ...`
        let vm_info = {
            let vi = proto.vm_info();
            let name = String::from_utf8_lossy(vi.name().as_bytes()).into_owned();
            let version = String::from_utf8_lossy(vi.version().as_bytes()).into_owned();
            if name.is_empty() && version.is_empty() {
                None
            } else {
                Some(AmVmInfo { name, version })
            }
        };

        Ok(AmCapabilitiesResult { capabilities, vm_capabilities, framework_capabilities, vm_info })
    }

    fn run_am_command(
        &self,
        device: &DeviceSelector,
        am_command: &str,
        cancel: &CancelHandle,
    ) -> Result<ByteArrayCommandResult> {
        self.session.check_open()?;
        let mut collector = ByteArrayShellCollector::new();
        self.session
            .device()
            .shell_command(device, am_command)
            .with_cancel(cancel.clone())
            .execute_with_collector(&mut collector)?;
        let result = collector.into_result();
        self.check_output_for_error(device, am_command, &result, cancel)?;
        Ok(result)
    }

    fn check_output_for_error(
        &self,
        device: &DeviceSelector,
        am_command: &str,
        result: &ByteArrayCommandResult,
        cancel: &CancelHandle,
    ) -> Result<()> {
        let api =
            self.session.device().device_properties(device).api_with_cancel(i32::MAX, cancel)?;
        check_am_output_for_error(device, am_command, api, result)
    }
}

pub(crate) fn check_am_output_for_error(
    device: &DeviceSelector,
    am_command: &str,
    api: i32,
    result: &ByteArrayCommandResult,
) -> Result<()> {
    match api {
        26..=i32::MAX => {
            if result.exit_code != 0 {
                let stdout = String::from_utf8_lossy(&result.stdout);
                return Err(make_am_error(device, am_command, &stdout));
            }
        }
        24..=25 => {
            if !result.stderr.is_empty() {
                return Err(make_am_error(device, am_command, &result.stderr));
            }
        }
        _ => {
            let stdout = String::from_utf8_lossy(&result.stdout);
            let error_line = stdout
                .split('\n')
                .rfind(|line| line.get(..6).is_some_and(|p| p.eq_ignore_ascii_case("error:")));
            if let Some(line) = error_line {
                return Err(make_am_error(device, am_command, line));
            }
        }
    }
    Ok(())
}

fn make_am_error(device: &DeviceSelector, am_command: &str, error_output: &str) -> AdbError {
    let lines: Vec<&str> = error_output.split('\n').collect();
    let start = lines.len().saturating_sub(10);
    let error_message = lines[start..].join("\n");
    AdbError::ActivityManager {
        device: device.clone(),
        command: am_command.to_string(),
        error_output: error_message,
    }
}

/// Validates package names against `[a-zA-Z0-9._]+`, matching Kotlin's `PACKAGE_NAME_REGEX`.
pub(crate) fn validate_package_name(package_name: &str) -> Result<()> {
    let valid = !package_name.is_empty()
        && package_name.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'_');
    if !valid {
        return Err(AdbError::InvalidArgument(format!(
            "packageName `{package_name}` contains illegal characters"
        )));
    }
    Ok(())
}
