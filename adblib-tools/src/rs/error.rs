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

//! Error types for `adblib_tools` (`Install`, `ScreenRecord`, `EmulatorCommand`, `IllegalState`,
//! and underlying [`adblib::AdbError`]).

use std::fmt;
use std::io;

use adblib::AdbError;

/// Convenience result alias for `adblib_tools` operations.
pub type Result<T> = std::result::Result<T, ToolsError>;

/// Errors returned by `adblib_tools` APIs.
#[derive(Debug)]
pub enum ToolsError {
    /// Underlying `adblib` error (transport, protocol, fail response, timeout, cancel, I/O).
    Adb(AdbError),

    /// Precondition or invalid state violation (mirrors JVM `IllegalStateException`, e.g.
    /// multi-APK installation on API < 21).
    IllegalState(String),

    /// Package Manager rejected or failed an APK installation (mirrors `InstallException`).
    Install { error_code: String, error_message: String },

    /// The `screenrecord` command exited with a non-zero exit code (mirrors
    /// `AdbScreenRecordException`).
    ScreenRecord { message: String, command: String, command_error: Option<String>, exit_code: i32 },

    /// An emulator console command failed with `KO: ...` or invalid state (mirrors
    /// `EmulatorCommandException`).
    EmulatorCommand { message: String },
}

impl fmt::Display for ToolsError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Adb(err) => write!(f, "{err}"),
            Self::IllegalState(msg) => write!(f, "Illegal state: {msg}"),
            Self::Install { error_code, error_message } => {
                write!(f, "Error code: '{error_code}', message='{error_message}'")
            }
            Self::ScreenRecord { message, .. } => f.write_str(message),
            Self::EmulatorCommand { message } => f.write_str(message),
        }
    }
}

impl std::error::Error for ToolsError {
    fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
        match self {
            Self::Adb(err) => Some(err),
            _ => None,
        }
    }
}

impl From<AdbError> for ToolsError {
    fn from(err: AdbError) -> Self {
        Self::Adb(err)
    }
}

impl From<io::Error> for ToolsError {
    fn from(err: io::Error) -> Self {
        Self::Adb(AdbError::Io(err))
    }
}
