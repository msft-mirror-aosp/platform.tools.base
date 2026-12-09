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

//! APK installation strategies (`PMAbb`, `PMCmd`, `PMPm`, `PMLegacy`) and `PMDriver`, mirroring
//! Kotlin `Installer.kt`, `PMDriver.kt`, `InstallResult.kt`, and `PM*.kt`.

use std::fs::{self, File};
use std::path::Path;
use std::time::{Duration, Instant, SystemTime};

use adblib::{
    AdbDeviceServices, AdbError, CancelHandle, DeviceSelector, LegacyExecParams, RemoteFileMode,
    SYNC_DATA_MAX, TextShellCollector, features,
};

use crate::error::{Result, ToolsError};

/// Default timeout for [`install`] (5 minutes, matching Kotlin `Installer.kt`).
pub const DEFAULT_INSTALL_TIMEOUT: Duration = Duration::from_secs(5 * 60);

/// Staging path used by legacy (API < 21) single-APK push + `pm install`.
pub const INSTALL_APK_STAGING: &str = "/data/local/tmp/adblib_tmp.apk";

const SUCCESS_OUTPUT: &str = "Success";

/// Timing metrics collected during an APK installation, mirroring Kotlin `InstallMetrics`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct InstallMetrics {
    /// Timestamp when the install operation started.
    pub start_time: SystemTime,
    /// Total duration of the install operation.
    pub duration: Duration,
    /// Timestamp when uploading APKs to the package manager started.
    pub upload_start_time: SystemTime,
    /// Duration spent uploading APK files to the device.
    pub upload_duration: Duration,
}

/// Parsed outcome of a `pm` / `cmd package` / `abb` install subcommand, mirroring Kotlin
/// `InstallResult`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct InstallResult {
    pub success: bool,
    pub error_code: String,
    pub error_message: String,
}

impl InstallResult {
    /// Parses package manager stdout/stderr into an [`InstallResult`].
    pub fn parse(result: &str) -> Self {
        let mut tmp_error_message = String::new();
        let mut tmp_error_code = String::new();
        let mut tmp_success = true;

        for line in result.split('\n') {
            if line.is_empty() {
                continue;
            }
            if line.starts_with(SUCCESS_OUTPUT) {
                tmp_success = true;
                tmp_error_message.clear();
                continue;
            }

            tmp_success = false;
            if let Some((full_msg, code)) = parse_failure_line(line) {
                tmp_error_message = full_msg.to_string();
                tmp_error_code = code.to_string();
            } else if tmp_error_message.is_empty() {
                tmp_error_message = format!("Unknown failure: '{line}'");
                tmp_error_code = "UNKNOWN".to_string();
            } else {
                tmp_error_message.push_str("\n ");
                tmp_error_message.push_str(line);
            }
        }

        Self { success: tmp_success, error_code: tmp_error_code, error_message: tmp_error_message }
    }
}

/// Matches `Failure\s+\[(([^:]*)(:.*)?)\]` against a full single line.
fn parse_failure_line(line: &str) -> Option<(&str, &str)> {
    let rest = line.strip_prefix("Failure")?;
    let trimmed = rest.trim_start_matches(|c: char| c.is_ascii_whitespace());
    if trimmed.len() == rest.len() {
        // Require at least one whitespace character (`\s+`).
        return None;
    }
    let inner = trimmed.strip_prefix('[')?.strip_suffix(']')?;
    let code = match inner.find(':') {
        Some(idx) => &inner[..idx],
        None => inner,
    };
    Some((inner, code))
}

/// Replaces every character not in `[A-Za-z0-9_.-]` with `'_'`, matching Kotlin `sanitizeApkName`.
pub fn sanitize_apk_name(filename: &str) -> String {
    filename
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || matches!(c, '_' | '-' | '.') { c } else { '_' })
        .collect()
}

/// Extracts the numeric install session ID from `install-create` output, matching Kotlin
/// `PMDriver.parseSessionID` (`Success: .*\[(\d*)\].*`).
pub fn parse_session_id(output: &str) -> Result<String> {
    let trimmed = output.trim();
    if let Some(rest) = trimmed.strip_prefix("Success: ")
        && !rest.contains(['\n', '\r'])
    {
        // Match greedy `.*\[(\d*)\].*`: scan from the rightmost `[` to find `[digits]`.
        let bytes = rest.as_bytes();
        let mut search_end = bytes.len();
        while let Some(open_idx) = rest[..search_end].rfind('[') {
            if let Some(rel_close) = rest[open_idx + 1..].find(']') {
                let candidate = &rest[open_idx + 1..open_idx + 1 + rel_close];
                if candidate.bytes().all(|b| b.is_ascii_digit()) {
                    return Ok(candidate.to_string());
                }
            }
            search_end = open_idx;
        }
    }
    let res = InstallResult::parse(output);
    Err(ToolsError::Install { error_code: res.error_code, error_message: res.error_message })
}

fn check_install_result(output: &str) -> Result<()> {
    let res = InstallResult::parse(output);
    if !res.success {
        return Err(ToolsError::Install {
            error_code: res.error_code,
            error_message: res.error_message,
        });
    }
    Ok(())
}

/// Installs one or more APK files onto `device` using the optimal Package Manager strategy
/// (`abb_exec` -> `cmd package` -> `pm` -> legacy push+`pm install` for API < 21).
pub fn install<P, O>(
    device_services: &AdbDeviceServices<'_>,
    device: &DeviceSelector,
    apks: &[P],
    options: &[O],
    timeout: Duration,
) -> Result<InstallMetrics>
where
    P: AsRef<Path>,
    O: AsRef<str>,
{
    install_with_cancel(device_services, device, apks, options, timeout, &CancelHandle::new())
}

/// Cancellable variant of [`install`].
pub fn install_with_cancel<P, O>(
    device_services: &AdbDeviceServices<'_>,
    device: &DeviceSelector,
    apks: &[P],
    options: &[O],
    timeout: Duration,
    cancel: &CancelHandle,
) -> Result<InstallMetrics>
where
    P: AsRef<Path>,
    O: AsRef<str>,
{
    let install_start = SystemTime::now();
    let install_instant = Instant::now();
    let deadline = install_instant.checked_add(timeout);
    let option_strings: Vec<String> = options.iter().map(|o| o.as_ref().to_string()).collect();

    check_deadline(deadline, cancel, "starting install")?;

    // Strategy selection (matching Kotlin PMDriver.installOnIODispatcher), bounded by `deadline`.
    let avail_features = run_with_deadline(deadline, cancel, "querying available features", |c| {
        Ok(device_services.session().host().available_features_with_cancel(device, c)?)
    })?;
    let api = run_with_deadline(deadline, cancel, "querying device API level", |c| {
        Ok(device_services.device_properties(device).api_with_cancel(1, c)?)
    })?;

    let mut pm = if api < 21 {
        PmBackend::Legacy(PmLegacy { streamed: false, options: String::new() })
    } else if avail_features.iter().any(|f| f == features::ABB_EXEC) {
        PmBackend::Abb
    } else if avail_features.iter().any(|f| f == "cmd") {
        PmBackend::Cmd
    } else {
        PmBackend::Pm
    };

    log::info!("PMDriver installing via '{}'", pm.strategy_name());

    // Validate all local APK files before opening a Package Manager session.
    let mut apk_sizes = Vec::with_capacity(apks.len());
    for apk in apks {
        let path = apk.as_ref();
        match fs::metadata(path) {
            Ok(meta) => {
                if meta.is_dir() {
                    let res = InstallResult::parse(&format!(
                        "Cannot install '{}' (directory)",
                        path.display()
                    ));
                    return Err(ToolsError::Install {
                        error_code: res.error_code,
                        error_message: res.error_message,
                    });
                }
                apk_sizes.push(meta.len());
            }
            Err(_) => {
                let res = InstallResult::parse(&format!(
                    "Cannot install '{}' (does not exist)",
                    path.display()
                ));
                return Err(ToolsError::Install {
                    error_code: res.error_code,
                    error_message: res.error_message,
                });
            }
        }
    }

    let push_start = SystemTime::now();
    let push_instant = Instant::now();
    let total_size: u64 = apk_sizes.iter().sum();

    // 1. Create install session.
    let create_out =
        pm.create_session(device_services, device, &option_strings, total_size, deadline, cancel)?;
    let session_id = parse_session_id(&create_out)?;

    // 2. Stream all APKs; abandon session on any failure.
    let stream_res: Result<()> = (|| {
        for (idx, apk) in apks.iter().enumerate() {
            let path = apk.as_ref();
            let size = apk_sizes[idx];
            let file = File::open(path)?;
            let filename =
                path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
            let write_out = pm.stream_apk(
                device_services,
                device,
                &session_id,
                file,
                &filename,
                size,
                deadline,
                cancel,
            )?;
            check_install_result(&write_out)?;
        }
        Ok(())
    })();

    if let Err(err) = stream_res {
        // Best-effort abandon, preserving the original failure.
        let _ = pm.abandon(device_services, device, &session_id, deadline, cancel);
        return Err(err);
    }

    let upload_duration = push_instant.elapsed();

    // 3. Commit install session.
    let commit_out = pm.commit(device_services, device, &session_id, deadline, cancel)?;
    check_install_result(&commit_out)?;

    let install_duration = install_instant.elapsed();
    Ok(InstallMetrics {
        start_time: install_start,
        duration: install_duration,
        upload_start_time: push_start,
        upload_duration,
    })
}

fn check_deadline(
    deadline: Option<Instant>,
    cancel: &CancelHandle,
    context: &str,
) -> Result<Option<Duration>> {
    if cancel.is_cancelled() {
        return Err(ToolsError::Adb(AdbError::Cancelled));
    }
    match deadline {
        Some(dl) => {
            let remaining = dl.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err(ToolsError::Adb(AdbError::Timeout {
                    context: format!("install timed out while {context}"),
                }));
            }
            Ok(Some(remaining))
        }
        None => Ok(None),
    }
}

fn run_with_deadline<R, F>(
    deadline: Option<Instant>,
    cancel: &CancelHandle,
    context: &str,
    op: F,
) -> Result<R>
where
    F: FnOnce(&CancelHandle) -> Result<R>,
{
    let Some(remaining) = check_deadline(deadline, cancel, context)? else {
        return op(cancel);
    };
    let op_cancel = CancelHandle::new();
    let op_cancel_for_parent = op_cancel.clone();
    let _parent_guard = cancel.attach_waker(move || op_cancel_for_parent.cancel());
    let done_cancel = CancelHandle::new();
    let timed_out = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
    let watchdog = {
        let done = done_cancel.clone();
        let target = op_cancel.clone();
        let timed_out = std::sync::Arc::clone(&timed_out);
        std::thread::spawn(move || {
            if done.sleep_interruptible(remaining) {
                timed_out.store(true, std::sync::atomic::Ordering::SeqCst);
                target.cancel();
            }
        })
    };
    let res = op(&op_cancel);
    done_cancel.cancel();
    let _ = watchdog.join();
    match res {
        Err(ToolsError::Adb(AdbError::Cancelled))
            if timed_out.load(std::sync::atomic::Ordering::SeqCst) && !cancel.is_cancelled() =>
        {
            Err(ToolsError::Adb(AdbError::Timeout {
                context: format!("install timed out while {context}"),
            }))
        }
        other => other,
    }
}

enum PmBackend {
    Abb,
    Cmd,
    Pm,
    Legacy(PmLegacy),
}

struct PmLegacy {
    streamed: bool,
    options: String,
}

impl PmBackend {
    fn strategy_name(&self) -> &'static str {
        match self {
            Self::Abb => "abb",
            Self::Cmd => "cmd",
            Self::Pm => "pm",
            Self::Legacy(_) => "legacy",
        }
    }

    fn create_session(
        &mut self,
        device_services: &AdbDeviceServices<'_>,
        device: &DeviceSelector,
        options: &[String],
        total_size: u64,
        deadline: Option<Instant>,
        cancel: &CancelHandle,
    ) -> Result<String> {
        let remaining = check_deadline(deadline, cancel, "creating install session")?;
        let size_str = total_size.to_string();
        match self {
            Self::Abb => {
                let mut cmd = Vec::with_capacity(4 + options.len());
                cmd.push("package".to_string());
                cmd.push("install-create".to_string());
                cmd.extend(options.iter().cloned());
                cmd.push("-S".to_string());
                cmd.push(size_str);
                run_abb_exec_text(device_services, device, &cmd, None, true, remaining, cancel)
            }
            Self::Cmd => {
                let mut cmd = Vec::with_capacity(4 + options.len());
                cmd.push("cmd package".to_string());
                cmd.push("install-create".to_string());
                cmd.extend(options.iter().cloned());
                cmd.push("-S".to_string());
                cmd.push(size_str);
                run_shell_text(device_services, device, &cmd.join(" "), remaining, cancel)
            }
            Self::Pm => {
                let mut cmd = Vec::with_capacity(4 + options.len());
                cmd.push("pm".to_string());
                cmd.push("install-create".to_string());
                cmd.extend(options.iter().cloned());
                cmd.push("-S".to_string());
                cmd.push(size_str);
                run_shell_text(device_services, device, &cmd.join(" "), remaining, cancel)
            }
            Self::Legacy(legacy) => {
                legacy.options = options.join(" ").trim().to_string();
                Ok("Success: created install session [1986]".to_string())
            }
        }
    }

    // Mirrors Kotlin PMDriver.streamApk parameters; internal helper only.
    #[allow(clippy::too_many_arguments)]
    fn stream_apk(
        &mut self,
        device_services: &AdbDeviceServices<'_>,
        device: &DeviceSelector,
        session_id: &str,
        mut apk: File,
        filename: &str,
        size: u64,
        deadline: Option<Instant>,
        cancel: &CancelHandle,
    ) -> Result<String> {
        let remaining = check_deadline(deadline, cancel, "streaming APK")?;
        let size_str = size.to_string();
        match self {
            Self::Abb => {
                let cmd = [
                    "package",
                    "install-write",
                    "-S",
                    size_str.as_str(),
                    session_id,
                    filename,
                    "-",
                ];
                run_abb_exec_text(
                    device_services,
                    device,
                    &cmd,
                    Some(apk),
                    false,
                    remaining,
                    cancel,
                )
            }
            Self::Cmd => {
                let sanitized = sanitize_apk_name(filename);
                let cmd = format!("cmd package install-write -S {size} {session_id} {sanitized} -");
                run_exec_text(device_services, device, &cmd, apk, false, remaining, cancel)
            }
            Self::Pm => {
                let sanitized = sanitize_apk_name(filename);
                let cmd = format!("pm install-write -S {size} {session_id} {sanitized} -");
                run_exec_text(device_services, device, &cmd, apk, false, remaining, cancel)
            }
            Self::Legacy(legacy) => {
                if legacy.streamed {
                    return Err(ToolsError::IllegalState(
                        "Multiple APKs installation not supported on api < 20".to_string(),
                    ));
                }
                legacy.streamed = true;
                run_with_deadline(deadline, cancel, "pushing legacy APK via sync", |c| {
                    device_services.with_sync_services_with_cancel(device, c.clone(), |sync| {
                        sync.send(
                            &mut apk,
                            INSTALL_APK_STAGING,
                            RemoteFileMode::DEFAULT,
                            None,
                            None,
                            SYNC_DATA_MAX,
                        )
                    })?;
                    Ok(())
                })?;
                let remaining = check_deadline(deadline, cancel, "running legacy pm install")?;
                let mut params = vec!["pm", "install"];
                if !legacy.options.is_empty() {
                    params.push(&legacy.options);
                }
                params.push(INSTALL_APK_STAGING);
                run_shell_text(device_services, device, &params.join(" "), remaining, cancel)
            }
        }
    }

    fn commit(
        &mut self,
        device_services: &AdbDeviceServices<'_>,
        device: &DeviceSelector,
        session_id: &str,
        deadline: Option<Instant>,
        cancel: &CancelHandle,
    ) -> Result<String> {
        let remaining = check_deadline(deadline, cancel, "committing install session")?;
        match self {
            Self::Abb => {
                let cmd = ["package", "install-commit", session_id];
                run_abb_exec_text(device_services, device, &cmd, None, true, remaining, cancel)
            }
            Self::Cmd => {
                let cmd = format!("cmd package install-commit {session_id}");
                run_shell_text(device_services, device, &cmd, remaining, cancel)
            }
            Self::Pm => {
                let cmd = format!("pm install-commit {session_id}");
                run_shell_text(device_services, device, &cmd, remaining, cancel)
            }
            Self::Legacy(_) => {
                delete_legacy_tmp_apk(device_services, device, remaining, cancel)?;
                Ok("Success".to_string())
            }
        }
    }

    fn abandon(
        &mut self,
        device_services: &AdbDeviceServices<'_>,
        device: &DeviceSelector,
        session_id: &str,
        _deadline: Option<Instant>,
        cancel: &CancelHandle,
    ) -> Result<String> {
        if cancel.is_cancelled() {
            return Err(ToolsError::Adb(AdbError::Cancelled));
        }
        // Always give best-effort abandon a short bounded timeout even if the install deadline
        // already expired, so timed-out installs do not leak open pm sessions or staged APKs.
        let cleanup_timeout = Some(Duration::from_secs(5));
        match self {
            Self::Abb => {
                let cmd = ["package", "install-abandon", session_id];
                run_abb_exec_text(
                    device_services,
                    device,
                    &cmd,
                    None,
                    true,
                    cleanup_timeout,
                    cancel,
                )
            }
            Self::Cmd => {
                let cmd = format!("cmd package install-abandon {session_id}");
                run_shell_text(device_services, device, &cmd, cleanup_timeout, cancel)
            }
            Self::Pm => {
                let cmd = format!("pm install-abandon {session_id}");
                run_shell_text(device_services, device, &cmd, cleanup_timeout, cancel)
            }
            Self::Legacy(_) => {
                delete_legacy_tmp_apk(device_services, device, cleanup_timeout, cancel)?;
                Ok(String::new())
            }
        }
    }
}

fn delete_legacy_tmp_apk(
    device_services: &AdbDeviceServices<'_>,
    device: &DeviceSelector,
    timeout: Option<Duration>,
    cancel: &CancelHandle,
) -> Result<()> {
    let cmd = format!("rm -f {INSTALL_APK_STAGING}");
    let _ = run_shell_text(device_services, device, &cmd, timeout, cancel)?;
    Ok(())
}

fn run_abb_exec_text<S: AsRef<str>>(
    device_services: &AdbDeviceServices<'_>,
    device: &DeviceSelector,
    args: &[S],
    stdin: Option<File>,
    shutdown_output: bool,
    timeout: Option<Duration>,
    cancel: &CancelHandle,
) -> Result<String> {
    let deadline = timeout.and_then(|t| Instant::now().checked_add(t));
    run_with_deadline(deadline, cancel, "executing abb_exec install command", |op_cancel| {
        let mut collector = TextShellCollector::new();
        let params = LegacyExecParams {
            stdin: stdin.map(|f| Box::new(f) as Box<dyn std::io::Read + Send>),
            command_timeout: timeout,
            shutdown_output,
            ..LegacyExecParams::default()
        };
        device_services.abb_exec_with_cancel(device, args, &mut collector, params, op_cancel)?;
        Ok(collector.into_string())
    })
}

fn run_shell_text(
    device_services: &AdbDeviceServices<'_>,
    device: &DeviceSelector,
    command: &str,
    timeout: Option<Duration>,
    cancel: &CancelHandle,
) -> Result<String> {
    let deadline = timeout.and_then(|t| Instant::now().checked_add(t));
    run_with_deadline(deadline, cancel, "executing shell install command", |op_cancel| {
        let mut collector = TextShellCollector::new();
        let params = LegacyExecParams { command_timeout: timeout, ..LegacyExecParams::default() };
        device_services.shell_with_cancel(device, command, &mut collector, params, op_cancel)?;
        Ok(collector.into_string())
    })
}

fn run_exec_text(
    device_services: &AdbDeviceServices<'_>,
    device: &DeviceSelector,
    command: &str,
    stdin: File,
    shutdown_output: bool,
    timeout: Option<Duration>,
    cancel: &CancelHandle,
) -> Result<String> {
    let deadline = timeout.and_then(|t| Instant::now().checked_add(t));
    run_with_deadline(deadline, cancel, "executing exec install command", |op_cancel| {
        let mut collector = TextShellCollector::new();
        let params = LegacyExecParams {
            stdin: Some(Box::new(stdin)),
            command_timeout: timeout,
            shutdown_output,
            ..LegacyExecParams::default()
        };
        device_services.exec_with_cancel(device, command, &mut collector, params, op_cancel)?;
        Ok(collector.into_string())
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use adblib::{AdbConfig, AdbError, AdbSession, LocalHostChannelProvider};
    use std::io::Read;
    use std::net::TcpListener;
    use std::sync::Arc;

    #[test]
    fn install_helpers_bound_stalled_transport_handshake() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let server = std::thread::spawn(move || {
            for _ in 0..2 {
                if let Ok((mut s, _)) = listener.accept() {
                    let mut buf = [0u8; 64];
                    while let Ok(n) = s.read(&mut buf) {
                        if n == 0 {
                            break;
                        }
                    }
                }
            }
        });

        let config = AdbConfig { connect_timeout: Duration::from_secs(10), ..AdbConfig::default() };
        let session = AdbSession::new(Arc::new(LocalHostChannelProvider::fixed_port(port)), config);
        let device = DeviceSelector::from_serial_number("1234");
        let short_timeout = Some(Duration::from_millis(120));

        let start = Instant::now();
        let err = run_shell_text(
            &session.device(),
            &device,
            "pm install /tmp/a.apk",
            short_timeout,
            &CancelHandle::new(),
        )
        .unwrap_err();
        assert!(
            matches!(err, ToolsError::Adb(AdbError::Timeout { .. })),
            "expected Timeout from run_shell_text, got {err:?}"
        );
        assert!(start.elapsed() < Duration::from_secs(3));

        let start2 = Instant::now();
        let err2 = run_abb_exec_text(
            &session.device(),
            &device,
            &["package", "install-create"],
            None,
            true,
            short_timeout,
            &CancelHandle::new(),
        )
        .unwrap_err();
        assert!(
            matches!(err2, ToolsError::Adb(AdbError::Timeout { .. })),
            "expected Timeout from run_abb_exec_text, got {err2:?}"
        );
        assert!(start2.elapsed() < Duration::from_secs(3));

        server.join().unwrap();
    }
}
