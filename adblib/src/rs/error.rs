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

//! Error types returned by `adblib` operations.

use std::fmt;
use std::io;

use crate::types::DeviceSelector;

/// Error returned by `adblib` operations.
#[derive(Debug)]
pub enum AdbError {
    /// The ADB host returned a `FAIL` response for a host-scoped service.
    HostFail { service: String, message: String },
    /// The ADB host or daemon returned a `FAIL` response for a device-scoped service.
    DeviceFail { device: DeviceSelector, service: String, message: String },
    /// Wire-level ADB protocol violation or unexpected response format.
    Protocol(String),
    /// An operation exceeded its deadline or I/O timeout.
    Timeout { context: String },
    /// The operation was explicitly cancelled via a [`crate::CancelHandle`].
    Cancelled,
    /// An operation was invoked on an [`crate::AdbSession`] after `close()`.
    ClosedSession,
    /// Failed to decode a binary Protobuf payload returned by the ADB server or daemon.
    ProtoDecode(String),
    /// Caller passed an invalid argument (e.g. service string exceeding 65535 bytes).
    InvalidArgument(String),
    /// An `am` (ActivityManager) shell command failed on the device.
    ActivityManager { device: DeviceSelector, command: String, error_output: String },
    /// A `pm` (PackageManager) shell command failed on the device.
    PackageManager { device: DeviceSelector, command: String, error_output: String },
    /// Underlying I/O error.
    Io(io::Error),
}

/// Convenience result alias for `adblib`.
pub type Result<T> = std::result::Result<T, AdbError>;

impl AdbError {
    /// Returns true if this error represents an underlying `UnexpectedEof` I/O error.
    pub fn is_eof(&self) -> bool {
        matches!(self, AdbError::Io(e) if e.kind() == io::ErrorKind::UnexpectedEof)
    }

    /// Returns true if an `ActivityManager` or `PackageManager` error indicates the device does
    /// not support the requested command.
    pub fn is_command_not_supported(&self) -> bool {
        match self {
            AdbError::ActivityManager { error_output, .. }
            | AdbError::PackageManager { error_output, .. } => {
                is_command_not_supported_output(error_output)
            }
            _ => false,
        }
    }
}

/// Returns true if `am`/`pm` error output indicates an unsupported command, matching Kotlin's
/// `AdbActivityManagerException.isCommandNotSupported` and
/// `AdbPackageManagerException.isCommandNotSupported`.
pub fn is_command_not_supported_output(error_output: &str) -> bool {
    let lower = error_output.to_ascii_lowercase();
    lower.contains("unknown command: ") || lower.contains("unknown command ")
}

impl fmt::Display for AdbError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            AdbError::HostFail { service, message } => {
                write!(f, "'{message}' error executing ADB service '{service}'")
            }
            AdbError::DeviceFail { device, service, message } => {
                let sanitized = service.replace('\0', "[NUL]");
                write!(
                    f,
                    "'{message}' error on {} executing service '{sanitized}'",
                    device.short_description()
                )
            }
            AdbError::Protocol(msg) => write!(f, "ADB protocol error: {msg}"),
            AdbError::Timeout { context } => write!(f, "ADB timeout: {context}"),
            AdbError::Cancelled => write!(f, "ADB operation cancelled"),
            AdbError::ClosedSession => write!(f, "Session has been closed"),
            AdbError::ProtoDecode(msg) => write!(f, "ADB protobuf decode error: {msg}"),
            AdbError::InvalidArgument(msg) => write!(f, "Invalid argument: {msg}"),
            AdbError::ActivityManager { device, command, error_output }
            | AdbError::PackageManager { device, command, error_output } => write!(
                f,
                "Error executing '{command}' on {}: {error_output}",
                device.short_description()
            ),
            AdbError::Io(err) => write!(f, "ADB I/O error: {err}"),
        }
    }
}

impl std::error::Error for AdbError {
    fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
        match self {
            AdbError::Io(err) => Some(err),
            _ => None,
        }
    }
}

impl From<io::Error> for AdbError {
    fn from(err: io::Error) -> Self {
        AdbError::Io(err)
    }
}
