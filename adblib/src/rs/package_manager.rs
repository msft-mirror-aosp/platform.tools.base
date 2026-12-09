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

//! [`AdbPackageManagerServices`]: `pm` shell commands (`uninstall`, `clear`).

use crate::activity_manager::validate_package_name;
use crate::channel::CancelHandle;
use crate::error::{AdbError, Result};
use crate::session::AdbSession;
use crate::shell::{ByteArrayCommandResult, ByteArrayShellCollector};
use crate::types::DeviceSelector;

/// Support for executing Android `pm` (PackageManager) shell commands on a device.
///
/// Mirrors Kotlin's `AdbPackageManagerServicesImpl`.
pub struct AdbPackageManagerServices<'a> {
    session: &'a AdbSession,
}

impl<'a> AdbPackageManagerServices<'a> {
    pub(crate) fn new(session: &'a AdbSession) -> Self {
        Self { session }
    }

    /// Returns the parent [`AdbSession`].
    pub fn session(&self) -> &'a AdbSession {
        self.session
    }

    /// Uninstalls an app via `pm uninstall <package_name>`.
    pub fn uninstall(&self, device: &DeviceSelector, package_name: &str) -> Result<()> {
        self.uninstall_with_cancel(device, package_name, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::uninstall`].
    pub fn uninstall_with_cancel(
        &self,
        device: &DeviceSelector,
        package_name: &str,
        cancel: &CancelHandle,
    ) -> Result<()> {
        validate_package_name(package_name)?;
        let pm_command = format!("pm uninstall {package_name}");
        let result = self.run_pm_command(device, &pm_command, cancel)?;
        let output = String::from_utf8_lossy(&result.stdout);
        if output.trim() != "Success" {
            return Err(make_pm_error(device, &pm_command, &output));
        }
        Ok(())
    }

    /// Clears app data via `pm clear <package_name>`.
    pub fn clear(&self, device: &DeviceSelector, package_name: &str) -> Result<()> {
        self.clear_with_cancel(device, package_name, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::clear`].
    pub fn clear_with_cancel(
        &self,
        device: &DeviceSelector,
        package_name: &str,
        cancel: &CancelHandle,
    ) -> Result<()> {
        validate_package_name(package_name)?;
        let pm_command = format!("pm clear {package_name}");
        let result = self.run_pm_command(device, &pm_command, cancel)?;
        let output = String::from_utf8_lossy(&result.stdout);
        if output.trim() != "Success" {
            return Err(make_pm_error(device, &pm_command, &output));
        }
        Ok(())
    }

    fn run_pm_command(
        &self,
        device: &DeviceSelector,
        pm_command: &str,
        cancel: &CancelHandle,
    ) -> Result<ByteArrayCommandResult> {
        self.session.check_open()?;
        let mut collector = ByteArrayShellCollector::new();
        self.session
            .device()
            .shell_command(device, pm_command)
            .with_cancel(cancel.clone())
            .execute_with_collector(&mut collector)?;
        let result = collector.into_result();
        self.check_output_for_error(device, pm_command, &result, cancel)?;
        Ok(result)
    }

    fn check_output_for_error(
        &self,
        device: &DeviceSelector,
        pm_command: &str,
        result: &ByteArrayCommandResult,
        cancel: &CancelHandle,
    ) -> Result<()> {
        let api =
            self.session.device().device_properties(device).api_with_cancel(i32::MAX, cancel)?;
        check_pm_output_for_error(device, pm_command, api, result)
    }
}

pub(crate) fn check_pm_output_for_error(
    device: &DeviceSelector,
    pm_command: &str,
    api: i32,
    result: &ByteArrayCommandResult,
) -> Result<()> {
    match api {
        28..=i32::MAX => {
            if result.exit_code != 0 {
                let stdout = String::from_utf8_lossy(&result.stdout);
                return Err(make_pm_error(device, pm_command, &stdout));
            }
        }
        24..=27 => {
            if result.exit_code != 0 {
                let stdout = String::from_utf8_lossy(&result.stdout);
                return Err(make_pm_error(
                    device,
                    pm_command,
                    &format!("{stdout} {}", result.stderr),
                ));
            }
            if !result.stderr.is_empty() {
                return Err(make_pm_error(device, pm_command, &result.stderr));
            }
        }
        _ => {
            let stdout = String::from_utf8_lossy(&result.stdout);
            let has_error = stdout
                .split('\n')
                .any(|line| line.get(..6).is_some_and(|p| p.eq_ignore_ascii_case("error:")));
            if has_error {
                return Err(make_pm_error(device, pm_command, &stdout));
            }
        }
    }
    Ok(())
}

pub(crate) fn make_pm_error(
    device: &DeviceSelector,
    pm_command: &str,
    error_output: &str,
) -> AdbError {
    let lines: Vec<&str> = error_output.split('\n').collect();
    let taken: Vec<&str> = lines
        .iter()
        .copied()
        .take(10)
        .take_while(|line| !line.trim().get(..6).is_some_and(|p| p.eq_ignore_ascii_case("usage:")))
        .collect();
    let error_message = if taken.is_empty() {
        lines.first().copied().unwrap_or("").trim().to_string()
    } else {
        taken.join("\n").trim().to_string()
    };
    AdbError::PackageManager {
        device: device.clone(),
        command: pm_command.to_string(),
        error_output: error_message,
    }
}
