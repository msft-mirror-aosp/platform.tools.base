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

//! Android Emulator Console client (`avd name`, `avd path`, `avd status`, `auth`, `kill`,
//! `screenrecord start/stop`, and raw commands), mirroring Kotlin `EmulatorConsole.kt`.

use std::collections::VecDeque;
use std::fs::File;
use std::io::{self, BufRead, BufReader};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpStream};
use std::path::{Path, PathBuf};

use adblib::channel::CancelWakerGuard;
use adblib::{AdbChannel, AdbError, AdbSession, CancelHandle};

use crate::error::{Result, ToolsError};

const AUTH_REQUIRED: &str = "Android Console: Authentication required";
const AUTH_TOKEN_PROMPT: &str = "you can find your <auth_token> in";
const EMULATOR_CONSOLE_NEWLINE: &str = "\r\n";

/// Returns a loopback [`SocketAddr`] (`127.0.0.1:port`) matching Kotlin `localConsoleAddress`.
pub fn local_console_address(port: u16) -> SocketAddr {
    SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), port)
}

/// Result of a single emulator console command, mirroring Kotlin `EmulatorCommandResult`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EmulatorCommandResult {
    /// Lines emitted prior to `OK` or `KO: <error>`, without line terminators.
    pub output_lines: Vec<String>,
    /// Error message if the console returned `KO: <msg>` or disconnected unexpectedly.
    pub error: Option<String>,
}

impl EmulatorCommandResult {
    pub fn is_ok(&self) -> bool {
        self.error.is_none()
    }

    pub fn is_error(&self) -> bool {
        self.error.is_some()
    }

    /// Consumes this result, returning `Err(ToolsError::EmulatorCommand)` if [`Self::error`] is
    /// `Some`.
    pub fn into_result(self) -> Result<Self> {
        if let Some(message) = self.error {
            return Err(ToolsError::EmulatorCommand { message });
        }
        Ok(self)
    }
}

/// Active TCP connection to an Android Emulator Console, mirroring Kotlin `EmulatorConsole`.
pub struct EmulatorConsole {
    channel: AdbChannel,
    reader: CrlfLineReader,
    _cancel_guards: Vec<CancelWakerGuard>,
}

impl EmulatorConsole {
    /// Connects to an Android Emulator Console at `addr` and performs the banner/auth handshake.
    pub fn open(session: &AdbSession, addr: SocketAddr) -> Result<Self> {
        open_emulator_console(session, addr)
    }

    /// Wraps an already-connected [`AdbChannel`] without running the banner/auth handshake.
    pub fn from_channel(channel: AdbChannel) -> Self {
        Self { channel, reader: CrlfLineReader::new(), _cancel_guards: Vec::new() }
    }

    /// Sends `auth <auth_token>` to the emulator console.
    pub fn authenticate(&mut self, auth_token: &str) -> Result<EmulatorCommandResult> {
        self.send_command(&format!("auth {auth_token}"))
    }

    /// Returns the AVD name (`avd name`).
    pub fn avd_name(&mut self) -> Result<String> {
        let res = self.send_command("avd name")?.into_result()?;
        res.output_lines.into_iter().next().ok_or_else(|| ToolsError::EmulatorCommand {
            message: "No output from \"avd name\"".to_string(),
        })
    }

    /// Returns the AVD filesystem path (`avd path`).
    pub fn avd_path(&mut self) -> Result<PathBuf> {
        let res = self.send_command("avd path")?.into_result()?;
        res.output_lines.into_iter().next().map(PathBuf::from).ok_or_else(|| {
            ToolsError::EmulatorCommand { message: "No output from \"avd path\"".to_string() }
        })
    }

    /// Checks whether the emulator VM is currently stopped (`avd status` ends with `" stopped"`).
    pub fn is_vm_stopped(&mut self) -> Result<bool> {
        let res = self.send_command("avd status")?.into_result()?;
        let status = res.output_lines.into_iter().next().ok_or_else(|| {
            ToolsError::EmulatorCommand { message: "No output from \"avd status\"".to_string() }
        })?;
        Ok(status.ends_with(" stopped"))
    }

    /// Sends `kill` to terminate the emulator, ignoring `KO` / EOF / socket reset errors from the
    /// exiting emulator.
    pub fn kill(&mut self) -> Result<()> {
        let mut wire = String::with_capacity("kill".len() + EMULATOR_CONSOLE_NEWLINE.len());
        wire.push_str("kill");
        wire.push_str(EMULATOR_CONSOLE_NEWLINE);
        self.channel.write_all_adb(wire.as_bytes())?;
        match self.read_response() {
            Ok(_) => Ok(()),
            Err(ToolsError::Adb(AdbError::Io(ref e)))
                if matches!(
                    e.kind(),
                    io::ErrorKind::ConnectionReset
                        | io::ErrorKind::BrokenPipe
                        | io::ErrorKind::UnexpectedEof
                ) =>
            {
                Ok(())
            }
            Err(err) => Err(err),
        }
    }

    /// Starts emulator-side screen recording (`screenrecord start <options> <path>`).
    pub fn start_screen_recording<S: AsRef<str>>(
        &mut self,
        path: &Path,
        options: &[S],
    ) -> Result<()> {
        let path_str = path.to_string_lossy();
        if path_str.chars().any(char::is_whitespace) {
            return Err(ToolsError::EmulatorCommand {
                message: "Whitespace not allowed in path string".to_string(),
            });
        }
        let opts: Vec<&str> = options.iter().map(AsRef::as_ref).collect();
        let cmd = format!("screenrecord start {} {path_str}", opts.join(" "));
        self.send_command(&cmd)?.into_result()?;
        Ok(())
    }

    /// Stops emulator-side screen recording (`screenrecord stop`).
    pub fn stop_screen_recording(&mut self) -> Result<()> {
        self.send_command("screenrecord stop")?.into_result()?;
        Ok(())
    }

    /// Sends a raw command followed by `\r\n` and reads lines until `OK`, `KO: ...`, or EOF.
    pub fn send_command(&mut self, command: &str) -> Result<EmulatorCommandResult> {
        let mut wire = String::with_capacity(command.len() + EMULATOR_CONSOLE_NEWLINE.len());
        wire.push_str(command);
        wire.push_str(EMULATOR_CONSOLE_NEWLINE);
        self.channel.write_all_adb(wire.as_bytes())?;
        self.read_response()
    }

    /// Reads response lines until `OK`, `KO: <error>`, or EOF.
    pub fn read_response(&mut self) -> Result<EmulatorCommandResult> {
        let mut output_lines = Vec::new();
        loop {
            match self.reader.read_line(&mut self.channel) {
                Ok(Some(line)) => {
                    if let Some(err_rest) = line.strip_prefix("KO: ") {
                        return Ok(EmulatorCommandResult {
                            output_lines,
                            error: Some(err_rest.trim().to_string()),
                        });
                    } else if line.starts_with("OK") {
                        return Ok(EmulatorCommandResult { output_lines, error: None });
                    } else {
                        output_lines.push(line);
                    }
                }
                Ok(None) => {
                    return Ok(EmulatorCommandResult {
                        output_lines,
                        error: Some("Connection closed unexpectedly".to_string()),
                    });
                }
                Err(AdbError::Cancelled) => return Err(ToolsError::Adb(AdbError::Cancelled)),
                Err(err) => return Err(ToolsError::Adb(err)),
            }
        }
    }

    /// Returns a [`CancelHandle`] that can shut down the underlying socket from another thread
    /// without requiring `&mut self`.
    pub fn cancel_handle(&self) -> CancelHandle {
        self.channel.cancel_handle()
    }

    /// Closes the underlying emulator console TCP connection.
    pub fn close(&mut self) {
        let _ = self.channel.shutdown_both();
    }
}

impl Drop for EmulatorConsole {
    fn drop(&mut self) {
        self.close();
    }
}

/// Connects to an Android Emulator Console at `addr`, reads its greeting banner, and authenticates
/// using the token file advertised by the emulator when authentication is required.
pub fn open_emulator_console(session: &AdbSession, addr: SocketAddr) -> Result<EmulatorConsole> {
    open_emulator_console_with_cancel(session, addr, &CancelHandle::new())
}

/// Cancellable variant of [`open_emulator_console`].
pub fn open_emulator_console_with_cancel(
    session: &AdbSession,
    addr: SocketAddr,
    cancel: &CancelHandle,
) -> Result<EmulatorConsole> {
    if session.is_closed() {
        return Err(ToolsError::Adb(AdbError::ClosedSession));
    }
    if cancel.is_cancelled() {
        return Err(ToolsError::Adb(AdbError::Cancelled));
    }

    let timeout = session.config().connect_timeout;
    if timeout.is_zero() {
        return Err(ToolsError::Adb(AdbError::Timeout {
            context: format!("connecting to emulator console at {addr}"),
        }));
    }
    let stream = TcpStream::connect_timeout(&addr, timeout).map_err(|err| {
        if matches!(err.kind(), io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock) {
            ToolsError::Adb(AdbError::Timeout {
                context: format!("connecting to emulator console at {addr}"),
            })
        } else {
            ToolsError::Adb(AdbError::Io(err))
        }
    })?;
    let _ = stream.set_nodelay(true);
    let combined_cancel = CancelHandle::new();
    let cancel_for_caller = combined_cancel.clone();
    // Only cancel on `cancel` during the open/handshake phase; drop `_caller_guard` on return.
    let _caller_guard = cancel.attach_waker(move || cancel_for_caller.cancel());
    let cancel_for_session = combined_cancel.clone();
    let session_guard = session.attach_close_waker(move || cancel_for_session.cancel());
    let channel = AdbChannel::from_stream(stream, None, combined_cancel)?;
    let mut console = EmulatorConsole {
        channel,
        reader: CrlfLineReader::new(),
        _cancel_guards: vec![session_guard],
    };

    let banner = console.read_response()?.into_result()?;
    if banner.output_lines.iter().any(|l| l.contains(AUTH_REQUIRED)) {
        let prompt_idx = banner.output_lines.iter().position(|l| l.contains(AUTH_TOKEN_PROMPT));
        if let Some(idx) = prompt_idx
            && idx + 1 < banner.output_lines.len()
        {
            let token_path = trim_quotes(&banner.output_lines[idx + 1]);
            let auth_token = read_auth_token_file(Path::new(token_path))?;
            console.authenticate(&auth_token)?.into_result()?;
        } else {
            return Err(ToolsError::EmulatorCommand {
                message: "Unable to authenticate to emulator: auth token location not provided by emulator"
                    .to_string(),
            });
        }
    }

    Ok(console)
}

/// Mirrors Kotlin `substringAfter('\'').substringBeforeLast('\'')`.
pub(crate) fn trim_quotes(s: &str) -> &str {
    let after = match s.find('\'') {
        Some(idx) => &s[idx + 1..],
        None => s,
    };
    match after.rfind('\'') {
        Some(idx) => &after[..idx],
        None => after,
    }
}

/// Reads the first line of `path` and trims leading/trailing whitespace, returning `""` on empty
/// files (matching Kotlin `channelFactory.openFile(path).use { it.toChannelReader().readLine()?.trim() ?: "" }`).
pub(crate) fn read_auth_token_file(path: &Path) -> Result<String> {
    let file = File::open(path)?;
    let mut reader = BufReader::new(file);
    let mut line = String::new();
    let n = reader.read_line(&mut line)?;
    if n == 0 {
        return Ok(String::new());
    }
    Ok(line.trim().to_string())
}

/// Incremental `\r\n`-delimited UTF-8 line reader over [`AdbChannel`], matching Kotlin's
/// `AdbInputChannelReader(..., newLine = "\r\n")`.
pub(crate) struct CrlfLineReader {
    pending_lines: VecDeque<String>,
    pending_bytes: Vec<u8>,
    eof: bool,
}

impl CrlfLineReader {
    pub(crate) fn new() -> Self {
        Self { pending_lines: VecDeque::new(), pending_bytes: Vec::new(), eof: false }
    }

    pub(crate) fn read_line(&mut self, channel: &mut AdbChannel) -> adblib::Result<Option<String>> {
        loop {
            if let Some(line) = self.pending_lines.pop_front() {
                return Ok(Some(line));
            }
            if self.eof {
                return Ok(None);
            }
            let mut buf = [0u8; 256];
            let n = channel.read_adb(&mut buf)?;
            if n == 0 {
                if !self.pending_bytes.is_empty() {
                    let tail = String::from_utf8_lossy(&self.pending_bytes).into_owned();
                    self.pending_bytes.clear();
                    self.pending_lines.push_back(tail);
                }
                self.eof = true;
            } else {
                self.push_bytes(&buf[..n]);
            }
        }
    }

    pub(crate) fn push_bytes(&mut self, data: &[u8]) {
        self.pending_bytes.extend_from_slice(data);
        let mut start = 0usize;
        while start + 1 < self.pending_bytes.len() {
            if let Some(rel) = self.pending_bytes[start..].windows(2).position(|w| w == b"\r\n") {
                let end = start + rel;
                let line = String::from_utf8_lossy(&self.pending_bytes[start..end]).into_owned();
                self.pending_lines.push_back(line);
                start = end + 2;
            } else {
                break;
            }
        }
        if start > 0 {
            self.pending_bytes.drain(..start);
        }
    }
}
