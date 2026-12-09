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

//! ADB shell, exec, shell v2, and ABB (`abb` / `abb_exec`) execution and builders.

use std::collections::VecDeque;
use std::io::{self, Cursor, Read};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use crate::channel::{
    AdbChannel, BufferedChannelReader, CancelHandle, checked_deadline, start_daemon_service,
};
use crate::error::{AdbError, Result};
use crate::protocol::shell_v2::{
    LineSplitter, SHELL_PACKET_HEADER_SIZE, ShellV2PacketKind, StripCrLfProcessor,
    Utf8StreamDecoder, decode_shell_v2_header, encode_shell_v2_header,
};
use crate::session::AdbSession;
use crate::types::{
    AbbProtocol, DeviceSelector, ShellLineEvent, ShellOptions, ShellOutput, ShellProtocol,
    ShellTextOutput, features,
};

const ABB_ARG_SEPARATOR: &str = "\0";

/// Collector for legacy `shell`, `exec`, and `abb_exec` output streams (stdout-only, no exit code).
pub trait ShellCollector {
    fn start(&mut self) -> Result<()> {
        Ok(())
    }

    fn collect(&mut self, stdout: &[u8]) -> Result<()>;

    fn end(&mut self) -> Result<()> {
        Ok(())
    }

    /// Always invoked once reading finishes (even on error) before joining any stdin writer thread.
    fn finish(&mut self) {}
}

/// Collector for `shell,v2` and `abb` output streams (separate stdout/stderr and exit code).
pub trait ShellV2Collector {
    fn start(&mut self) -> Result<()> {
        Ok(())
    }

    fn collect_stdout(&mut self, stdout: &[u8]) -> Result<()>;

    fn collect_stderr(&mut self, stderr: &[u8]) -> Result<()>;

    fn end(&mut self, exit_code: i32) -> Result<()> {
        let _ = exit_code;
        Ok(())
    }

    /// Always invoked once reading finishes (even on error) before joining any stdin writer thread.
    fn finish(&mut self) {}
}

/// Collects raw `stdout` bytes from a legacy shell/exec/abb_exec invocation.
#[derive(Debug, Default)]
pub struct BytesShellCollector {
    stdout: Vec<u8>,
}

impl BytesShellCollector {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn into_bytes(self) -> Vec<u8> {
        self.stdout
    }
}

impl ShellCollector for BytesShellCollector {
    fn collect(&mut self, stdout: &[u8]) -> Result<()> {
        self.stdout.extend_from_slice(stdout);
        Ok(())
    }
}

/// Collects raw `stdout`, `stderr`, and `exit_code` from a `shell,v2` or `abb` invocation.
#[derive(Debug, Default)]
pub struct BytesShellV2Collector {
    output: ShellOutput,
}

impl BytesShellV2Collector {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn into_output(self) -> ShellOutput {
        self.output
    }
}

impl ShellV2Collector for BytesShellV2Collector {
    fn collect_stdout(&mut self, stdout: &[u8]) -> Result<()> {
        self.output.stdout.extend_from_slice(stdout);
        Ok(())
    }

    fn collect_stderr(&mut self, stderr: &[u8]) -> Result<()> {
        self.output.stderr.extend_from_slice(stderr);
        Ok(())
    }

    fn end(&mut self, exit_code: i32) -> Result<()> {
        self.output.exit_code = exit_code;
        Ok(())
    }
}

/// Collects `stdout` as a UTF-8 string (decoding malformed sequences as `"?"`, matching
/// Kotlin's `TextShellCollector`).
#[derive(Debug, Default)]
pub struct TextShellCollector {
    decoder: Utf8StreamDecoder,
    text: String,
}

impl TextShellCollector {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn into_string(self) -> String {
        self.text
    }
}

impl ShellCollector for TextShellCollector {
    fn collect(&mut self, stdout: &[u8]) -> Result<()> {
        self.decoder.decode(stdout, &mut self.text);
        Ok(())
    }
}

/// Collects `stdout`, `stderr` (as UTF-8 strings), and `exit_code`, matching Kotlin's
/// `TextShellV2Collector`.
#[derive(Debug, Default)]
pub struct TextShellV2Collector {
    stdout_decoder: Utf8StreamDecoder,
    stderr_decoder: Utf8StreamDecoder,
    output: ShellTextOutput,
}

impl TextShellV2Collector {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn into_output(self) -> ShellTextOutput {
        self.output
    }
}

impl ShellV2Collector for TextShellV2Collector {
    fn collect_stdout(&mut self, stdout: &[u8]) -> Result<()> {
        self.stdout_decoder.decode(stdout, &mut self.output.stdout);
        Ok(())
    }

    fn collect_stderr(&mut self, stderr: &[u8]) -> Result<()> {
        self.stderr_decoder.decode(stderr, &mut self.output.stderr);
        Ok(())
    }

    fn end(&mut self, exit_code: i32) -> Result<()> {
        self.output.exit_code = exit_code;
        Ok(())
    }
}

/// Collects raw `stdout` bytes, UTF-8 decoded `stderr`, and `exit_code`, matching Kotlin's
/// `ByteArrayShellCollector` (used by ActivityManager and PackageManager services).
#[derive(Debug, Default)]
pub struct ByteArrayShellCollector {
    stdout: Vec<u8>,
    stderr_decoder: Utf8StreamDecoder,
    stderr: String,
    exit_code: i32,
}

/// Result produced by [`ByteArrayShellCollector`].
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct ByteArrayCommandResult {
    pub stdout: Vec<u8>,
    pub stderr: String,
    pub exit_code: i32,
}

impl ByteArrayShellCollector {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn into_result(self) -> ByteArrayCommandResult {
        ByteArrayCommandResult {
            stdout: self.stdout,
            stderr: self.stderr,
            exit_code: self.exit_code,
        }
    }
}

impl ShellV2Collector for ByteArrayShellCollector {
    fn collect_stdout(&mut self, stdout: &[u8]) -> Result<()> {
        self.stdout.extend_from_slice(stdout);
        Ok(())
    }

    fn collect_stderr(&mut self, stderr: &[u8]) -> Result<()> {
        self.stderr_decoder.decode(stderr, &mut self.stderr);
        Ok(())
    }

    fn end(&mut self, exit_code: i32) -> Result<()> {
        self.exit_code = exit_code;
        Ok(())
    }
}

/// Collects `stdout` as a vector of lines (including the final trailing line on EOF), matching
/// Kotlin's `LineShellCollector`.
#[derive(Debug, Default)]
pub struct LineShellCollector {
    decoder: Utf8StreamDecoder,
    splitter: LineSplitter,
    scratch: String,
    lines: Vec<String>,
}

impl LineShellCollector {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn into_lines(self) -> Vec<String> {
        self.lines
    }
}

impl ShellCollector for LineShellCollector {
    fn collect(&mut self, stdout: &[u8]) -> Result<()> {
        self.scratch.clear();
        self.decoder.decode(stdout, &mut self.scratch);
        self.splitter.push(&self.scratch, &mut self.lines);
        Ok(())
    }

    fn end(&mut self) -> Result<()> {
        self.lines.push(self.splitter.finish());
        Ok(())
    }
}

/// Collects `stdout` and `stderr` lines plus final `ExitCode`, matching Kotlin's
/// `LineShellV2Collector`.
#[derive(Debug, Default)]
pub struct LineShellV2Collector {
    stdout_decoder: Utf8StreamDecoder,
    stderr_decoder: Utf8StreamDecoder,
    stdout_splitter: LineSplitter,
    stderr_splitter: LineSplitter,
    scratch: String,
    line_scratch: Vec<String>,
    events: Vec<ShellLineEvent>,
}

impl LineShellV2Collector {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn into_events(self) -> Vec<ShellLineEvent> {
        self.events
    }
}

impl ShellV2Collector for LineShellV2Collector {
    fn collect_stdout(&mut self, stdout: &[u8]) -> Result<()> {
        self.scratch.clear();
        self.line_scratch.clear();
        self.stdout_decoder.decode(stdout, &mut self.scratch);
        self.stdout_splitter.push(&self.scratch, &mut self.line_scratch);
        for line in self.line_scratch.drain(..) {
            self.events.push(ShellLineEvent::StdoutLine(line));
        }
        Ok(())
    }

    fn collect_stderr(&mut self, stderr: &[u8]) -> Result<()> {
        self.scratch.clear();
        self.line_scratch.clear();
        self.stderr_decoder.decode(stderr, &mut self.scratch);
        self.stderr_splitter.push(&self.scratch, &mut self.line_scratch);
        for line in self.line_scratch.drain(..) {
            self.events.push(ShellLineEvent::StderrLine(line));
        }
        Ok(())
    }

    fn end(&mut self, exit_code: i32) -> Result<()> {
        // Mirror Kotlin LineShellV2Collector.end(): always emit stdout last line, then stderr
        // last line, then exit code (even if empty).
        self.events.push(ShellLineEvent::StdoutLine(self.stdout_splitter.finish()));
        self.events.push(ShellLineEvent::StderrLine(self.stderr_splitter.finish()));
        self.events.push(ShellLineEvent::ExitCode(exit_code));
        Ok(())
    }
}

/// Adapts a legacy [`ShellCollector`] into a [`ShellV2Collector`], forwarding both `stdout` and
/// `stderr` to `collect()` and ignoring `exit_code`, matching Kotlin `LegacyShellToShellV2Collector`.
pub struct LegacyToV2Adapter<'a, C: ShellCollector> {
    inner: &'a mut C,
}

impl<'a, C: ShellCollector> LegacyToV2Adapter<'a, C> {
    pub fn new(inner: &'a mut C) -> Self {
        Self { inner }
    }
}

impl<C: ShellCollector> ShellV2Collector for LegacyToV2Adapter<'_, C> {
    fn start(&mut self) -> Result<()> {
        self.inner.start()
    }

    fn collect_stdout(&mut self, stdout: &[u8]) -> Result<()> {
        self.inner.collect(stdout)
    }

    fn collect_stderr(&mut self, stderr: &[u8]) -> Result<()> {
        self.inner.collect(stderr)
    }

    fn end(&mut self, _exit_code: i32) -> Result<()> {
        self.inner.end()
    }

    fn finish(&mut self) {
        self.inner.finish();
    }
}

/// Adapts a [`ShellV2Collector`] into a legacy [`ShellCollector`], forwarding `stdout` to
/// `collect_stdout()` and calling `end(0)` on EOF, matching Kotlin `ShellV2ToLegacyCollector`.
pub struct V2ToLegacyAdapter<'a, C: ShellV2Collector> {
    inner: &'a mut C,
}

impl<'a, C: ShellV2Collector> V2ToLegacyAdapter<'a, C> {
    pub fn new(inner: &'a mut C) -> Self {
        Self { inner }
    }
}

impl<C: ShellV2Collector> ShellCollector for V2ToLegacyAdapter<'_, C> {
    fn start(&mut self) -> Result<()> {
        self.inner.start()
    }

    fn collect(&mut self, stdout: &[u8]) -> Result<()> {
        self.inner.collect_stdout(stdout)
    }

    fn end(&mut self) -> Result<()> {
        self.inner.end(0)
    }

    fn finish(&mut self) {
        self.inner.finish();
    }
}

/// Parameters for low-level legacy `shell`, `exec`, and `abb_exec` calls.
pub struct LegacyExecParams {
    pub shell_options: Option<ShellOptions>,
    pub stdin: Option<Box<dyn Read + Send>>,
    pub command_timeout: Option<Duration>,
    pub command_output_timeout: Option<Duration>,
    pub buffer_size: Option<usize>,
    pub shutdown_output: bool,
    pub strip_cr_lf: bool,
}

impl Default for LegacyExecParams {
    fn default() -> Self {
        Self {
            shell_options: None,
            stdin: None,
            command_timeout: None,
            command_output_timeout: None,
            buffer_size: None,
            shutdown_output: true,
            strip_cr_lf: false,
        }
    }
}

/// Parameters for low-level `shell,v2` and `abb` calls.
#[derive(Default)]
pub struct ShellV2ExecParams {
    pub shell_options: Option<ShellOptions>,
    pub stdin: Option<Box<dyn Read + Send>>,
    pub command_timeout: Option<Duration>,
    pub command_output_timeout: Option<Duration>,
    pub buffer_size: Option<usize>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum ExecService {
    Shell,
    Exec,
    ShellV2,
    AbbExec,
    Abb,
}

pub(crate) fn format_exec_service_string(
    service: ExecService,
    service_args: &[String],
    command: &str,
) -> Result<String> {
    let args = if service_args.is_empty() {
        String::new()
    } else {
        if service_args.iter().any(|a| a.contains(',')) {
            return Err(AdbError::InvalidArgument(
                "Invalid ',' separator in one or more shell service argument(s)".to_string(),
            ));
        }
        format!(",{}", service_args.join(","))
    };
    let prefix = match service {
        ExecService::Shell => "shell",
        ExecService::ShellV2 => "shell,v2",
        ExecService::Exec => "exec",
        ExecService::AbbExec => "abb_exec",
        ExecService::Abb => "abb",
    };
    Ok(format!("{prefix}{args}:{command}"))
}

pub(crate) fn join_abb_args<S: AsRef<str>>(args: &[S]) -> Result<String> {
    for arg in args {
        if arg.as_ref().contains('\0') {
            return Err(AdbError::InvalidArgument(
                "ABB Exec command argument cannot contain NUL separator".to_string(),
            ));
        }
    }
    let mut out = String::new();
    for (i, arg) in args.iter().enumerate() {
        if i > 0 {
            out.push_str(ABB_ARG_SEPARATOR);
        }
        out.push_str(arg.as_ref());
    }
    Ok(out)
}

fn min_deadline(a: Option<Instant>, b: Option<Instant>) -> Option<Instant> {
    match (a, b) {
        (Some(x), Some(y)) => Some(x.min(y)),
        (Some(x), None) => Some(x),
        (None, Some(y)) => Some(y),
        (None, None) => None,
    }
}

fn check_deadline_and_cancel(
    cmd_deadline: Option<Instant>,
    idle_deadline: Option<Instant>,
    cancel: &CancelHandle,
    context: &str,
) -> Result<()> {
    if cancel.is_cancelled() {
        return Err(AdbError::Cancelled);
    }
    if let Some(dl) = min_deadline(cmd_deadline, idle_deadline)
        && Instant::now() >= dl
    {
        return Err(AdbError::Timeout { context: context.to_string() });
    }
    Ok(())
}

enum StdinOutcome {
    Ok,
    LocalReadError(io::Error),
    WriteError(AdbError),
}

struct StdinTask {
    outcome: Arc<Mutex<Option<StdinOutcome>>>,
}

impl StdinTask {
    fn take_outcome(&self) -> Option<StdinOutcome> {
        self.outcome.lock().unwrap_or_else(|p| p.into_inner()).take()
    }
}

fn spawn_stdin_legacy(
    mut write_chan: AdbChannel,
    mut stdin: Box<dyn Read + Send>,
    buffer_size: usize,
    shutdown_output: bool,
) -> StdinTask {
    let outcome: Arc<Mutex<Option<StdinOutcome>>> = Arc::new(Mutex::new(None));
    let outcome_clone = Arc::clone(&outcome);
    // Detached thread: caller-supplied `Box<dyn Read + Send>` (e.g. an OS pipe or `std::io::stdin`)
    // cannot be interrupted by `TcpStream::shutdown`, so we never block indefinitely on `join()`.
    thread::spawn(move || {
        let mut buf = vec![0u8; buffer_size.max(1)];
        loop {
            match stdin.read(&mut buf) {
                Ok(0) => {
                    if shutdown_output {
                        let _ = write_chan.shutdown_write();
                    }
                    *outcome_clone.lock().unwrap_or_else(|p| p.into_inner()) =
                        Some(StdinOutcome::Ok);
                    return;
                }
                Ok(n) => {
                    if let Err(e) = write_chan.write_all_adb(&buf[..n]) {
                        *outcome_clone.lock().unwrap_or_else(|p| p.into_inner()) =
                            Some(StdinOutcome::WriteError(e));
                        return;
                    }
                }
                Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                Err(e) => {
                    *outcome_clone.lock().unwrap_or_else(|p| p.into_inner()) =
                        Some(StdinOutcome::LocalReadError(e));
                    let _ = write_chan.shutdown_both();
                    return;
                }
            }
        }
    });
    StdinTask { outcome }
}

fn spawn_stdin_v2(
    mut write_chan: AdbChannel,
    mut stdin: Box<dyn Read + Send>,
    buffer_size: usize,
) -> StdinTask {
    let outcome: Arc<Mutex<Option<StdinOutcome>>> = Arc::new(Mutex::new(None));
    let outcome_clone = Arc::clone(&outcome);
    thread::spawn(move || {
        let payload_cap =
            buffer_size.saturating_sub(SHELL_PACKET_HEADER_SIZE).clamp(1, u32::MAX as usize);
        let mut packet = vec![0u8; SHELL_PACKET_HEADER_SIZE + payload_cap];
        loop {
            match stdin.read(&mut packet[SHELL_PACKET_HEADER_SIZE..]) {
                Ok(0) => {
                    let close_hdr = encode_shell_v2_header(ShellV2PacketKind::CloseStdin, 0);
                    let res = match write_chan.write_all_adb(&close_hdr) {
                        Ok(()) => StdinOutcome::Ok,
                        Err(e) => StdinOutcome::WriteError(e),
                    };
                    *outcome_clone.lock().unwrap_or_else(|p| p.into_inner()) = Some(res);
                    return;
                }
                Ok(n) => {
                    let Ok(len_u32) = u32::try_from(n) else {
                        *outcome_clone.lock().unwrap_or_else(|p| p.into_inner()) =
                            Some(StdinOutcome::WriteError(AdbError::Protocol(
                                "stdin chunk exceeds u32::MAX".to_string(),
                            )));
                        let _ = write_chan.shutdown_both();
                        return;
                    };
                    let hdr = encode_shell_v2_header(ShellV2PacketKind::Stdin, len_u32);
                    packet[..SHELL_PACKET_HEADER_SIZE].copy_from_slice(&hdr);
                    if let Err(e) =
                        write_chan.write_all_adb(&packet[..SHELL_PACKET_HEADER_SIZE + n])
                    {
                        *outcome_clone.lock().unwrap_or_else(|p| p.into_inner()) =
                            Some(StdinOutcome::WriteError(e));
                        return;
                    }
                }
                Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                Err(e) => {
                    *outcome_clone.lock().unwrap_or_else(|p| p.into_inner()) =
                        Some(StdinOutcome::LocalReadError(e));
                    let _ = write_chan.shutdown_both();
                    return;
                }
            }
        }
    });
    StdinTask { outcome }
}

fn merge_reader_and_stdin_result(
    read_res: Result<()>,
    stdin_outcome: Option<StdinOutcome>,
    cancel: &CancelHandle,
) -> Result<()> {
    if cancel.is_cancelled() {
        return Err(AdbError::Cancelled);
    }
    if let Some(StdinOutcome::LocalReadError(e)) = stdin_outcome {
        return Err(AdbError::Io(e));
    }
    match (read_res, stdin_outcome) {
        (Err(err), _) => Err(err),
        (Ok(()), Some(StdinOutcome::WriteError(AdbError::Cancelled))) => Err(AdbError::Cancelled),
        // If stdout finished cleanly while stdin got BrokenPipe/ConnectionReset/Timeout
        // (e.g. command exited without reading all of stdin), treat the command as succeeded.
        (Ok(()), _) => Ok(()),
    }
}

/// Executes a legacy single-stream service (`shell`, `exec`, or `abb_exec`).
pub(crate) fn run_legacy_service(
    session: &AdbSession,
    device: &DeviceSelector,
    exec_service: ExecService,
    command: &str,
    collector: &mut impl ShellCollector,
    params: LegacyExecParams,
    cancel: &CancelHandle,
) -> Result<()> {
    session.check_open()?;
    let service_args =
        params.shell_options.as_ref().map(ShellOptions::to_service_args).unwrap_or_default();
    let service = format_exec_service_string(exec_service, &service_args, command)?;
    let buffer_size =
        params.buffer_size.unwrap_or(session.config().default_shell_buffer_size).max(1);

    let (mut channel, _) = start_daemon_service(
        session.provider(),
        device,
        &service,
        session.config().connect_timeout,
        cancel,
    )?;
    // Connect timeout applies only to starting the service, not command execution.
    channel.set_deadline(None);

    let cmd_deadline = params.command_timeout.and_then(checked_deadline);
    let idle_timeout = params.command_output_timeout;
    let shutdown_output = params.shutdown_output;
    let strip_cr_lf = params.strip_cr_lf;

    let stdin_task = if let Some(stdin) = params.stdin {
        let mut wc = channel.try_clone()?;
        wc.set_deadline(cmd_deadline);
        Some(spawn_stdin_legacy(wc, stdin, buffer_size, shutdown_output))
    } else {
        None
    };

    let read_res = (|| -> Result<()> {
        collector.start()?;
        let mut idle_deadline = idle_timeout.and_then(checked_deadline);
        let mut read_buf = vec![0u8; buffer_size];
        let mut crlf = if strip_cr_lf { Some(StripCrLfProcessor::new()) } else { None };
        let mut stripped = Vec::new();

        loop {
            let effective = min_deadline(cmd_deadline, idle_deadline);
            channel.set_deadline(effective);
            let n = channel.read_adb(&mut read_buf)?;
            if n == 0 {
                if let Some(ref mut proc) = crlf {
                    stripped.clear();
                    proc.finish(&mut stripped);
                    if !stripped.is_empty() {
                        collector.collect(&stripped)?;
                    }
                }
                break;
            }
            idle_deadline = idle_timeout.and_then(checked_deadline);
            if let Some(ref mut proc) = crlf {
                stripped.clear();
                proc.process_chunk(&read_buf[..n], &mut stripped);
                collector.collect(&stripped)?;
            } else {
                collector.collect(&read_buf[..n])?;
            }
        }
        collector.end()?;
        Ok(())
    })();

    // Notify collector (e.g. to close an interactive stdin pipe) and unblock stdin writer.
    collector.finish();
    if stdin_task.is_some() {
        let _ = channel.shutdown_both();
    }
    let stdin_outcome = stdin_task.as_ref().and_then(StdinTask::take_outcome);

    merge_reader_and_stdin_result(read_res, stdin_outcome, cancel)
}

/// Executes a Shell v2 framed service (`shell,v2` or `abb`).
pub(crate) fn run_v2_service(
    session: &AdbSession,
    device: &DeviceSelector,
    exec_service: ExecService,
    command: &str,
    collector: &mut impl ShellV2Collector,
    params: ShellV2ExecParams,
    cancel: &CancelHandle,
) -> Result<()> {
    session.check_open()?;
    let service_args =
        params.shell_options.as_ref().map(ShellOptions::to_service_args).unwrap_or_default();
    let service = format_exec_service_string(exec_service, &service_args, command)?;
    let buffer_size =
        params.buffer_size.unwrap_or(session.config().default_shell_buffer_size).max(1);

    let (mut channel, _) = start_daemon_service(
        session.provider(),
        device,
        &service,
        session.config().connect_timeout,
        cancel,
    )?;
    channel.set_deadline(None);

    let cmd_deadline = params.command_timeout.and_then(checked_deadline);
    let idle_timeout = params.command_output_timeout;

    let stdin_task = if let Some(stdin) = params.stdin {
        let mut wc = channel.try_clone()?;
        wc.set_deadline(cmd_deadline);
        Some(spawn_stdin_v2(wc, stdin, buffer_size))
    } else {
        None
    };

    let mut reader = BufferedChannelReader::new(channel, buffer_size);
    let read_res = (|| -> Result<()> {
        collector.start()?;
        let mut idle_deadline = idle_timeout.and_then(checked_deadline);
        let mut payload_buf = vec![0u8; buffer_size];

        loop {
            check_deadline_and_cancel(
                cmd_deadline,
                idle_deadline,
                cancel,
                "reading shell v2 packet header",
            )?;
            reader.channel_mut().set_deadline(min_deadline(cmd_deadline, idle_deadline));

            let mut hdr = [0u8; SHELL_PACKET_HEADER_SIZE];
            reader.read_exact(&mut hdr)?;
            let (kind, payload_len) = decode_shell_v2_header(hdr);
            let mut remaining = payload_len as usize;

            match kind {
                ShellV2PacketKind::Stdout => {
                    while remaining > 0 {
                        check_deadline_and_cancel(
                            cmd_deadline,
                            idle_deadline,
                            cancel,
                            "reading shell v2 stdout payload",
                        )?;
                        reader
                            .channel_mut()
                            .set_deadline(min_deadline(cmd_deadline, idle_deadline));
                        let to_read = remaining.min(payload_buf.len());
                        let n = reader.read_chunk(&mut payload_buf[..to_read])?;
                        if n == 0 {
                            return Err(AdbError::Io(io::Error::new(
                                io::ErrorKind::UnexpectedEof,
                                "Unexpected EOF while reading shell v2 stdout payload",
                            )));
                        }
                        remaining -= n;
                        idle_deadline = idle_timeout.and_then(checked_deadline);
                        collector.collect_stdout(&payload_buf[..n])?;
                    }
                }
                ShellV2PacketKind::Stderr => {
                    while remaining > 0 {
                        check_deadline_and_cancel(
                            cmd_deadline,
                            idle_deadline,
                            cancel,
                            "reading shell v2 stderr payload",
                        )?;
                        reader
                            .channel_mut()
                            .set_deadline(min_deadline(cmd_deadline, idle_deadline));
                        let to_read = remaining.min(payload_buf.len());
                        let n = reader.read_chunk(&mut payload_buf[..to_read])?;
                        if n == 0 {
                            return Err(AdbError::Io(io::Error::new(
                                io::ErrorKind::UnexpectedEof,
                                "Unexpected EOF while reading shell v2 stderr payload",
                            )));
                        }
                        remaining -= n;
                        idle_deadline = idle_timeout.and_then(checked_deadline);
                        collector.collect_stderr(&payload_buf[..n])?;
                    }
                }
                ShellV2PacketKind::ExitCode => {
                    if remaining == 0 {
                        return Err(AdbError::Protocol(
                            "Received empty shell v2 ExitCode packet".to_string(),
                        ));
                    }
                    let mut exit_code: Option<i32> = None;
                    while remaining > 0 {
                        check_deadline_and_cancel(
                            cmd_deadline,
                            idle_deadline,
                            cancel,
                            "reading shell v2 exit code payload",
                        )?;
                        reader
                            .channel_mut()
                            .set_deadline(min_deadline(cmd_deadline, idle_deadline));
                        let to_read = remaining.min(payload_buf.len());
                        let n = reader.read_chunk(&mut payload_buf[..to_read])?;
                        if n == 0 {
                            return Err(AdbError::Io(io::Error::new(
                                io::ErrorKind::UnexpectedEof,
                                "Unexpected EOF while reading shell v2 exit code",
                            )));
                        }
                        if exit_code.is_none() {
                            exit_code = Some(i32::from(payload_buf[0]));
                        }
                        remaining -= n;
                        idle_deadline = idle_timeout.and_then(checked_deadline);
                    }
                    if let Some(code) = exit_code {
                        collector.end(code)?;
                    }
                    break;
                }
                ShellV2PacketKind::Stdin
                | ShellV2PacketKind::CloseStdin
                | ShellV2PacketKind::WindowSizeChange
                | ShellV2PacketKind::Invalid => {
                    log::warn!("Skipping shell v2 packet (kind={kind:?}, len={payload_len})");
                    while remaining > 0 {
                        check_deadline_and_cancel(
                            cmd_deadline,
                            idle_deadline,
                            cancel,
                            "skipping shell v2 packet payload",
                        )?;
                        reader
                            .channel_mut()
                            .set_deadline(min_deadline(cmd_deadline, idle_deadline));
                        let to_read = remaining.min(payload_buf.len());
                        let n = reader.read_chunk(&mut payload_buf[..to_read])?;
                        if n == 0 {
                            return Err(AdbError::Io(io::Error::new(
                                io::ErrorKind::UnexpectedEof,
                                "Unexpected EOF while skipping shell v2 packet payload",
                            )));
                        }
                        remaining -= n;
                    }
                }
            }
        }
        Ok(())
    })();

    collector.finish();
    let channel = reader.into_channel();
    if stdin_task.is_some() {
        let _ = channel.shutdown_both();
    }
    let stdin_outcome = stdin_task.as_ref().and_then(StdinTask::take_outcome);

    merge_reader_and_stdin_result(read_res, stdin_outcome, cancel)
}

/// Blocking streaming iterator yielding [`ShellLineEvent`]s from a shell command as data arrives.
///
/// Dropping this iterator closes the underlying TCP socket and joins any stdin writer thread.
pub struct ShellLineIter {
    protocol: ShellProtocol,
    reader: Option<BufferedChannelReader>,
    cancel: CancelHandle,
    buffer_size: usize,
    cmd_deadline: Option<Instant>,
    idle_timeout: Option<Duration>,
    idle_deadline: Option<Instant>,
    stdout_decoder: Utf8StreamDecoder,
    stderr_decoder: Utf8StreamDecoder,
    stdout_splitter: LineSplitter,
    stderr_splitter: LineSplitter,
    strip_cr_lf: Option<StripCrLfProcessor>,
    current_v2_packet: Option<(ShellV2PacketKind, usize)>,
    pending_events: VecDeque<ShellLineEvent>,
    done: bool,
    stdin_task: Option<StdinTask>,
}

impl ShellLineIter {
    /// Returns the [`ShellProtocol`] selected for this command.
    pub fn selected_protocol(&self) -> ShellProtocol {
        self.protocol
    }

    /// Returns a [`CancelHandle`] that unblocks any in-progress `next()` call.
    pub fn cancel_handle(&self) -> CancelHandle {
        self.cancel.clone()
    }

    fn finish_and_cleanup(&mut self) -> Result<()> {
        self.done = true;
        if let Some(reader) = self.reader.take() {
            let ch = reader.into_channel();
            let _ = ch.shutdown_both();
        }
        if let Some(task) = self.stdin_task.take() {
            let outcome = task.take_outcome();
            if self.cancel.is_cancelled() {
                return Err(AdbError::Cancelled);
            }
            match outcome {
                Some(StdinOutcome::LocalReadError(e)) => return Err(AdbError::Io(e)),
                Some(StdinOutcome::WriteError(AdbError::Cancelled)) => {
                    return Err(AdbError::Cancelled);
                }
                _ => {}
            }
        }
        if self.cancel.is_cancelled() {
            return Err(AdbError::Cancelled);
        }
        Ok(())
    }

    fn pump_once(&mut self) -> Result<()> {
        check_deadline_and_cancel(
            self.cmd_deadline,
            self.idle_deadline,
            &self.cancel,
            "streaming shell command output",
        )?;

        let Some(ref mut reader) = self.reader else {
            self.done = true;
            return Ok(());
        };
        reader.channel_mut().set_deadline(min_deadline(self.cmd_deadline, self.idle_deadline));

        match self.protocol {
            ShellProtocol::ShellV2 => {
                let (kind, remaining) = match self.current_v2_packet.take() {
                    Some(pkt) => pkt,
                    None => {
                        let mut hdr = [0u8; SHELL_PACKET_HEADER_SIZE];
                        reader.read_exact(&mut hdr)?;
                        let (k, len) = decode_shell_v2_header(hdr);
                        (k, len as usize)
                    }
                };

                let mut buf = vec![0u8; self.buffer_size];
                match kind {
                    ShellV2PacketKind::Stdout => {
                        if remaining == 0 {
                            return Ok(());
                        }
                        let to_read = remaining.min(buf.len());
                        let n = reader.read_chunk(&mut buf[..to_read])?;
                        if n == 0 {
                            return Err(AdbError::Io(io::Error::new(
                                io::ErrorKind::UnexpectedEof,
                                "Unexpected EOF while streaming shell v2 stdout",
                            )));
                        }
                        if remaining > n {
                            self.current_v2_packet = Some((kind, remaining - n));
                        }
                        self.idle_deadline = self.idle_timeout.and_then(checked_deadline);
                        let mut text = String::new();
                        self.stdout_decoder.decode(&buf[..n], &mut text);
                        let mut lines = Vec::new();
                        self.stdout_splitter.push(&text, &mut lines);
                        for l in lines {
                            self.pending_events.push_back(ShellLineEvent::StdoutLine(l));
                        }
                    }
                    ShellV2PacketKind::Stderr => {
                        if remaining == 0 {
                            return Ok(());
                        }
                        let to_read = remaining.min(buf.len());
                        let n = reader.read_chunk(&mut buf[..to_read])?;
                        if n == 0 {
                            return Err(AdbError::Io(io::Error::new(
                                io::ErrorKind::UnexpectedEof,
                                "Unexpected EOF while streaming shell v2 stderr",
                            )));
                        }
                        if remaining > n {
                            self.current_v2_packet = Some((kind, remaining - n));
                        }
                        self.idle_deadline = self.idle_timeout.and_then(checked_deadline);
                        let mut text = String::new();
                        self.stderr_decoder.decode(&buf[..n], &mut text);
                        let mut lines = Vec::new();
                        self.stderr_splitter.push(&text, &mut lines);
                        for l in lines {
                            self.pending_events.push_back(ShellLineEvent::StderrLine(l));
                        }
                    }
                    ShellV2PacketKind::ExitCode => {
                        if remaining == 0 {
                            return Err(AdbError::Protocol(
                                "Received empty shell v2 ExitCode packet".to_string(),
                            ));
                        }
                        let mut rem = remaining;
                        let mut exit_code: Option<i32> = None;
                        while rem > 0 {
                            check_deadline_and_cancel(
                                self.cmd_deadline,
                                self.idle_deadline,
                                &self.cancel,
                                "reading shell v2 exit code",
                            )?;
                            reader
                                .channel_mut()
                                .set_deadline(min_deadline(self.cmd_deadline, self.idle_deadline));
                            let to_read = rem.min(buf.len());
                            let n = reader.read_chunk(&mut buf[..to_read])?;
                            if n == 0 {
                                return Err(AdbError::Io(io::Error::new(
                                    io::ErrorKind::UnexpectedEof,
                                    "Unexpected EOF while streaming shell v2 exit code",
                                )));
                            }
                            if exit_code.is_none() {
                                exit_code = Some(i32::from(buf[0]));
                            }
                            rem -= n;
                            self.idle_deadline = self.idle_timeout.and_then(checked_deadline);
                        }
                        if let Some(code) = exit_code {
                            self.pending_events.push_back(ShellLineEvent::StdoutLine(
                                self.stdout_splitter.finish(),
                            ));
                            self.pending_events.push_back(ShellLineEvent::StderrLine(
                                self.stderr_splitter.finish(),
                            ));
                            self.pending_events.push_back(ShellLineEvent::ExitCode(code));
                        }
                        self.finish_and_cleanup()?;
                    }
                    ShellV2PacketKind::Stdin
                    | ShellV2PacketKind::CloseStdin
                    | ShellV2PacketKind::WindowSizeChange
                    | ShellV2PacketKind::Invalid => {
                        if remaining > 0 {
                            let to_read = remaining.min(buf.len());
                            let n = reader.read_chunk(&mut buf[..to_read])?;
                            if n == 0 {
                                return Err(AdbError::Io(io::Error::new(
                                    io::ErrorKind::UnexpectedEof,
                                    "Unexpected EOF while skipping shell v2 packet",
                                )));
                            }
                            if remaining > n {
                                self.current_v2_packet = Some((kind, remaining - n));
                            }
                        }
                    }
                }
            }
            ShellProtocol::Exec | ShellProtocol::Shell => {
                let mut buf = vec![0u8; self.buffer_size];
                let n = reader.read_chunk(&mut buf)?;
                if n == 0 {
                    if let Some(ref mut proc) = self.strip_cr_lf {
                        let mut tail = Vec::new();
                        proc.finish(&mut tail);
                        if !tail.is_empty() {
                            let mut text = String::new();
                            self.stdout_decoder.decode(&tail, &mut text);
                            let mut lines = Vec::new();
                            self.stdout_splitter.push(&text, &mut lines);
                            for l in lines {
                                self.pending_events.push_back(ShellLineEvent::StdoutLine(l));
                            }
                        }
                    }
                    self.pending_events
                        .push_back(ShellLineEvent::StdoutLine(self.stdout_splitter.finish()));
                    self.pending_events
                        .push_back(ShellLineEvent::StderrLine(self.stderr_splitter.finish()));
                    self.pending_events.push_back(ShellLineEvent::ExitCode(0));
                    self.finish_and_cleanup()?;
                } else {
                    self.idle_deadline = self.idle_timeout.and_then(checked_deadline);
                    let mut text = String::new();
                    if let Some(ref mut proc) = self.strip_cr_lf {
                        let mut stripped = Vec::new();
                        proc.process_chunk(&buf[..n], &mut stripped);
                        self.stdout_decoder.decode(&stripped, &mut text);
                    } else {
                        self.stdout_decoder.decode(&buf[..n], &mut text);
                    }
                    let mut lines = Vec::new();
                    self.stdout_splitter.push(&text, &mut lines);
                    for l in lines {
                        self.pending_events.push_back(ShellLineEvent::StdoutLine(l));
                    }
                }
            }
        }
        Ok(())
    }
}

impl Iterator for ShellLineIter {
    type Item = Result<ShellLineEvent>;

    fn next(&mut self) -> Option<Self::Item> {
        loop {
            if let Some(ev) = self.pending_events.pop_front() {
                return Some(Ok(ev));
            }
            if self.done {
                return None;
            }
            if let Err(err) = self.pump_once() {
                self.pending_events.clear();
                if let Err(stdin_err) = self.finish_and_cleanup() {
                    return Some(Err(stdin_err));
                }
                return Some(Err(err));
            }
        }
    }
}

impl Drop for ShellLineIter {
    fn drop(&mut self) {
        let _ = self.finish_and_cleanup();
    }
}

type CommandOverrideFn<'a> = Box<dyn FnOnce(&str, ShellProtocol) -> String + 'a>;

/// Builder for executing shell commands with automatic protocol negotiation (`shell,v2`, `exec`,
/// or legacy `shell`), idle timeouts, CR/LF stripping, and command overrides.
///
/// Mirrors Kotlin's `ShellCommand`.
pub struct ShellCommand<'a> {
    session: &'a AdbSession,
    device: DeviceSelector,
    command: String,
    allow_shell_v2: bool,
    allow_legacy_exec: bool,
    allow_legacy_shell: bool,
    command_timeout: Option<Duration>,
    command_output_timeout: Option<Duration>,
    command_override: Option<CommandOverrideFn<'a>>,
    stdin: Option<Box<dyn Read + Send>>,
    shutdown_output_for_legacy_shell: bool,
    allow_strip_cr_lf_for_legacy_shell: bool,
    buffer_size: usize,
    shell_options: Option<ShellOptions>,
    cancel: CancelHandle,
}

impl<'a> ShellCommand<'a> {
    pub(crate) fn new(session: &'a AdbSession, device: DeviceSelector, command: String) -> Self {
        let buffer_size = session.config().default_shell_buffer_size;
        Self {
            session,
            device,
            command,
            allow_shell_v2: true,
            allow_legacy_exec: false,
            allow_legacy_shell: true,
            command_timeout: None,
            command_output_timeout: None,
            command_override: None,
            stdin: None,
            shutdown_output_for_legacy_shell: true,
            allow_strip_cr_lf_for_legacy_shell: true,
            buffer_size,
            shell_options: None,
            cancel: CancelHandle::new(),
        }
    }

    pub fn with_stdin_bytes(mut self, bytes: Vec<u8>) -> Self {
        self.stdin = Some(Box::new(Cursor::new(bytes)));
        self
    }

    pub fn with_stdin_reader(mut self, reader: impl Read + Send + 'static) -> Self {
        self.stdin = Some(Box::new(reader));
        self
    }

    pub fn with_command_timeout(mut self, timeout: Duration) -> Self {
        self.command_timeout = Some(timeout);
        self
    }

    pub fn with_command_output_timeout(mut self, timeout: Duration) -> Self {
        self.command_output_timeout = Some(timeout);
        self
    }

    pub fn with_shell_options(mut self, options: ShellOptions) -> Self {
        self.shell_options = Some(options);
        self
    }

    pub fn with_buffer_size(mut self, size: usize) -> Self {
        self.buffer_size = size;
        self
    }

    pub fn allow_shell_v2(mut self, value: bool) -> Self {
        self.allow_shell_v2 = value;
        self
    }

    pub fn allow_legacy_exec(mut self, value: bool) -> Self {
        self.allow_legacy_exec = value;
        self
    }

    pub fn allow_legacy_shell(mut self, value: bool) -> Self {
        self.allow_legacy_shell = value;
        self
    }

    pub fn force_shell_v2(mut self) -> Self {
        self.allow_shell_v2 = true;
        self.allow_legacy_exec = false;
        self.allow_legacy_shell = false;
        self
    }

    pub fn force_legacy_exec(mut self) -> Self {
        self.allow_shell_v2 = false;
        self.allow_legacy_exec = true;
        self.allow_legacy_shell = false;
        self
    }

    pub fn force_legacy_shell(mut self) -> Self {
        self.allow_shell_v2 = false;
        self.allow_legacy_exec = false;
        self.allow_legacy_shell = true;
        self
    }

    pub fn shutdown_output_for_legacy_shell(mut self, shutdown: bool) -> Self {
        self.shutdown_output_for_legacy_shell = shutdown;
        self
    }

    pub fn allow_strip_cr_lf_for_legacy_shell(mut self, value: bool) -> Self {
        self.allow_strip_cr_lf_for_legacy_shell = value;
        self
    }

    pub fn with_command_override<F>(mut self, f: F) -> Self
    where
        F: FnOnce(&str, ShellProtocol) -> String + 'a,
    {
        self.command_override = Some(Box::new(f));
        self
    }

    pub fn with_cancel(mut self, cancel: CancelHandle) -> Self {
        self.cancel = cancel;
        self
    }

    fn pick_protocol(&self) -> Result<ShellProtocol> {
        if self.allow_shell_v2 {
            let feats =
                self.session.host().available_features_with_cancel(&self.device, &self.cancel)?;
            if feats.iter().any(|f| f == features::SHELL_V2) {
                return Ok(ShellProtocol::ShellV2);
            }
        }
        if self.allow_legacy_exec && !self.command.is_empty() {
            let api = self
                .session
                .device()
                .device_properties(&self.device)
                .api_with_cancel(1, &self.cancel)?;
            if api >= 21 {
                return Ok(ShellProtocol::Exec);
            }
        }
        if self.allow_legacy_shell {
            return Ok(ShellProtocol::Shell);
        }
        Err(AdbError::InvalidArgument(
            "No compatible shell protocol is supported or allowed".to_string(),
        ))
    }

    fn should_strip_cr_lf(&self, protocol: ShellProtocol) -> Result<bool> {
        if protocol == ShellProtocol::Shell && self.allow_strip_cr_lf_for_legacy_shell {
            let api = self
                .session
                .device()
                .device_properties(&self.device)
                .api_with_cancel(1, &self.cancel)?;
            Ok(api <= 23)
        } else {
            Ok(false)
        }
    }

    /// Executes the command using a [`ShellV2Collector`], returning the selected [`ShellProtocol`].
    pub fn execute_with_collector(
        mut self,
        collector: &mut impl ShellV2Collector,
    ) -> Result<ShellProtocol> {
        self.session.check_open()?;
        let protocol = self.pick_protocol()?;
        let command = match self.command_override.take() {
            Some(f) => f(&self.command, protocol),
            None => self.command.clone(),
        };
        let strip_cr_lf = self.should_strip_cr_lf(protocol)?;

        match protocol {
            ShellProtocol::ShellV2 => {
                run_v2_service(
                    self.session,
                    &self.device,
                    ExecService::ShellV2,
                    &command,
                    collector,
                    ShellV2ExecParams {
                        shell_options: self.shell_options,
                        stdin: self.stdin,
                        command_timeout: self.command_timeout,
                        command_output_timeout: self.command_output_timeout,
                        buffer_size: Some(self.buffer_size),
                    },
                    &self.cancel,
                )?;
            }
            ShellProtocol::Exec => {
                let mut adapted = V2ToLegacyAdapter::new(collector);
                run_legacy_service(
                    self.session,
                    &self.device,
                    ExecService::Exec,
                    &command,
                    &mut adapted,
                    LegacyExecParams {
                        shell_options: None,
                        stdin: self.stdin,
                        command_timeout: self.command_timeout,
                        command_output_timeout: self.command_output_timeout,
                        buffer_size: Some(self.buffer_size),
                        shutdown_output: self.shutdown_output_for_legacy_shell,
                        strip_cr_lf: false,
                    },
                    &self.cancel,
                )?;
            }
            ShellProtocol::Shell => {
                let mut adapted = V2ToLegacyAdapter::new(collector);
                run_legacy_service(
                    self.session,
                    &self.device,
                    ExecService::Shell,
                    &command,
                    &mut adapted,
                    LegacyExecParams {
                        shell_options: self.shell_options,
                        stdin: self.stdin,
                        command_timeout: self.command_timeout,
                        command_output_timeout: self.command_output_timeout,
                        buffer_size: Some(self.buffer_size),
                        shutdown_output: self.shutdown_output_for_legacy_shell,
                        strip_cr_lf,
                    },
                    &self.cancel,
                )?;
            }
        }
        Ok(protocol)
    }

    /// Executes the command using a legacy [`ShellCollector`], merging `stderr` into `collect()`
    /// if `shell,v2` is selected (matching Kotlin's `withLegacyCollector`).
    pub fn execute_with_legacy_collector(
        self,
        collector: &mut impl ShellCollector,
    ) -> Result<ShellProtocol> {
        let mut adapted = LegacyToV2Adapter::new(collector);
        self.execute_with_collector(&mut adapted)
    }

    /// Executes the command and collects raw `stdout`/`stderr`/`exit_code`.
    pub fn execute_bytes(self) -> Result<(ShellOutput, ShellProtocol)> {
        let mut collector = BytesShellV2Collector::new();
        let protocol = self.execute_with_collector(&mut collector)?;
        Ok((collector.into_output(), protocol))
    }

    /// Executes the command and collects UTF-8 decoded `stdout`/`stderr`/`exit_code`.
    pub fn execute_text(self) -> Result<(ShellTextOutput, ShellProtocol)> {
        let mut collector = TextShellV2Collector::new();
        let protocol = self.execute_with_collector(&mut collector)?;
        Ok((collector.into_output(), protocol))
    }

    /// Starts streaming line-by-line execution, returning a [`ShellLineIter`].
    pub fn execute_lines(mut self) -> Result<ShellLineIter> {
        self.session.check_open()?;
        let protocol = self.pick_protocol()?;
        let command = match self.command_override.take() {
            Some(f) => f(&self.command, protocol),
            None => self.command.clone(),
        };
        let strip_cr_lf = self.should_strip_cr_lf(protocol)?;
        let buffer_size = self.buffer_size.max(1);

        let (exec_service, service_args) = match protocol {
            ShellProtocol::ShellV2 => (
                ExecService::ShellV2,
                self.shell_options.as_ref().map(ShellOptions::to_service_args).unwrap_or_default(),
            ),
            ShellProtocol::Exec => (ExecService::Exec, Vec::new()),
            ShellProtocol::Shell => (
                ExecService::Shell,
                self.shell_options.as_ref().map(ShellOptions::to_service_args).unwrap_or_default(),
            ),
        };
        let service = format_exec_service_string(exec_service, &service_args, &command)?;

        let (mut channel, _) = start_daemon_service(
            self.session.provider(),
            &self.device,
            &service,
            self.session.config().connect_timeout,
            &self.cancel,
        )?;
        channel.set_deadline(None);

        let cmd_deadline = self.command_timeout.and_then(checked_deadline);
        let idle_timeout = self.command_output_timeout;
        let idle_deadline = idle_timeout.and_then(checked_deadline);

        let stdin_task = if let Some(stdin) = self.stdin.take() {
            let mut write_chan = channel.try_clone()?;
            write_chan.set_deadline(cmd_deadline);
            let shutdown_output = self.shutdown_output_for_legacy_shell;
            Some(match protocol {
                ShellProtocol::ShellV2 => spawn_stdin_v2(write_chan, stdin, buffer_size),
                ShellProtocol::Exec | ShellProtocol::Shell => {
                    spawn_stdin_legacy(write_chan, stdin, buffer_size, shutdown_output)
                }
            })
        } else {
            None
        };

        Ok(ShellLineIter {
            protocol,
            reader: Some(BufferedChannelReader::new(channel, buffer_size)),
            cancel: self.cancel,
            buffer_size,
            cmd_deadline,
            idle_timeout,
            idle_deadline,
            stdout_decoder: Utf8StreamDecoder::new(),
            stderr_decoder: Utf8StreamDecoder::new(),
            stdout_splitter: LineSplitter::new(),
            stderr_splitter: LineSplitter::new(),
            strip_cr_lf: if strip_cr_lf { Some(StripCrLfProcessor::new()) } else { None },
            current_v2_packet: None,
            pending_events: VecDeque::new(),
            done: false,
            stdin_task,
        })
    }
}

/// Builder for executing ABB (`abb_exec` / `abb`) commands with automatic feature negotiation.
///
/// Mirrors Kotlin's `AbbCommand` (note: prefers `abb_exec` over `abb` when both are allowed and
/// supported, matching Kotlin `AbbCommandImpl.pickProtocol`).
pub struct AbbCommand<'a> {
    session: &'a AdbSession,
    device: DeviceSelector,
    args: Vec<String>,
    allow_exec: bool,
    allow_shell_v2: bool,
    command_timeout: Option<Duration>,
    command_output_timeout: Option<Duration>,
    stdin: Option<Box<dyn Read + Send>>,
    shutdown_output_for_exec_protocol: bool,
    buffer_size: usize,
    cancel: CancelHandle,
}

impl<'a> AbbCommand<'a> {
    pub(crate) fn new(session: &'a AdbSession, device: DeviceSelector, args: Vec<String>) -> Self {
        let buffer_size = session.config().default_shell_buffer_size;
        Self {
            session,
            device,
            args,
            allow_exec: true,
            allow_shell_v2: true,
            command_timeout: None,
            command_output_timeout: None,
            stdin: None,
            shutdown_output_for_exec_protocol: true,
            buffer_size,
            cancel: CancelHandle::new(),
        }
    }

    pub fn with_stdin_bytes(mut self, bytes: Vec<u8>) -> Self {
        self.stdin = Some(Box::new(Cursor::new(bytes)));
        self
    }

    pub fn with_stdin_reader(mut self, reader: impl Read + Send + 'static) -> Self {
        self.stdin = Some(Box::new(reader));
        self
    }

    pub fn with_command_timeout(mut self, timeout: Duration) -> Self {
        self.command_timeout = Some(timeout);
        self
    }

    pub fn with_command_output_timeout(mut self, timeout: Duration) -> Self {
        self.command_output_timeout = Some(timeout);
        self
    }

    pub fn with_buffer_size(mut self, size: usize) -> Self {
        self.buffer_size = size;
        self
    }

    pub fn allow_shell_v2_protocol(mut self, value: bool) -> Self {
        self.allow_shell_v2 = value;
        self
    }

    pub fn allow_exec_protocol(mut self, value: bool) -> Self {
        self.allow_exec = value;
        self
    }

    pub fn force_shell_v2_protocol(mut self) -> Self {
        self.allow_shell_v2 = true;
        self.allow_exec = false;
        self
    }

    pub fn force_exec_protocol(mut self) -> Self {
        self.allow_shell_v2 = false;
        self.allow_exec = true;
        self
    }

    pub fn shutdown_output_for_exec_protocol(mut self, shutdown: bool) -> Self {
        self.shutdown_output_for_exec_protocol = shutdown;
        self
    }

    pub fn with_cancel(mut self, cancel: CancelHandle) -> Self {
        self.cancel = cancel;
        self
    }

    fn pick_protocol(&self) -> Result<AbbProtocol> {
        // Mirror Kotlin AbbCommandImpl.pickProtocol: prefer abb_exec before abb.
        if self.allow_exec {
            let feats =
                self.session.host().available_features_with_cancel(&self.device, &self.cancel)?;
            if feats.iter().any(|f| f == features::ABB_EXEC) {
                return Ok(AbbProtocol::AbbExec);
            }
            if self.allow_shell_v2 && feats.iter().any(|f| f == features::ABB) {
                return Ok(AbbProtocol::Abb);
            }
        } else if self.allow_shell_v2 {
            let feats =
                self.session.host().available_features_with_cancel(&self.device, &self.cancel)?;
            if feats.iter().any(|f| f == features::ABB) {
                return Ok(AbbProtocol::Abb);
            }
        }
        Err(AdbError::InvalidArgument(
            "No compatible abb protocol is supported or allowed".to_string(),
        ))
    }

    /// Executes the ABB command using a [`ShellV2Collector`].
    pub fn execute_with_collector(
        self,
        collector: &mut impl ShellV2Collector,
    ) -> Result<AbbProtocol> {
        self.session.check_open()?;
        let protocol = self.pick_protocol()?;
        let joined = join_abb_args(&self.args)?;
        match protocol {
            AbbProtocol::Abb => {
                run_v2_service(
                    self.session,
                    &self.device,
                    ExecService::Abb,
                    &joined,
                    collector,
                    ShellV2ExecParams {
                        shell_options: None,
                        stdin: self.stdin,
                        command_timeout: self.command_timeout,
                        command_output_timeout: self.command_output_timeout,
                        buffer_size: Some(self.buffer_size),
                    },
                    &self.cancel,
                )?;
            }
            AbbProtocol::AbbExec => {
                let mut adapted = V2ToLegacyAdapter::new(collector);
                run_legacy_service(
                    self.session,
                    &self.device,
                    ExecService::AbbExec,
                    &joined,
                    &mut adapted,
                    LegacyExecParams {
                        shell_options: None,
                        stdin: self.stdin,
                        command_timeout: self.command_timeout,
                        command_output_timeout: self.command_output_timeout,
                        buffer_size: Some(self.buffer_size),
                        shutdown_output: self.shutdown_output_for_exec_protocol,
                        strip_cr_lf: false,
                    },
                    &self.cancel,
                )?;
            }
        }
        Ok(protocol)
    }

    /// Executes the ABB command using a legacy [`ShellCollector`].
    pub fn execute_with_legacy_collector(
        self,
        collector: &mut impl ShellCollector,
    ) -> Result<AbbProtocol> {
        let mut adapted = LegacyToV2Adapter::new(collector);
        self.execute_with_collector(&mut adapted)
    }

    /// Executes the ABB command and collects raw `stdout`/`stderr`/`exit_code`.
    pub fn execute_bytes(self) -> Result<(ShellOutput, AbbProtocol)> {
        let mut collector = BytesShellV2Collector::new();
        let protocol = self.execute_with_collector(&mut collector)?;
        Ok((collector.into_output(), protocol))
    }
}

/// Escapes special shell characters in a single filename, mirroring Kotlin's
/// `ShellCommand.escapeDeviceFileName`.
pub fn escape_device_file_name(filename: &str) -> String {
    let mut out = String::with_capacity(filename.len());
    for ch in filename.chars() {
        if matches!(ch, '\\' | '(' | ')' | '*' | '+' | '?' | '"' | '\'' | '&' | '$' | '#' | '/')
            || ch.is_ascii_whitespace()
            || ch == '\x0B'
        {
            out.push('\\');
        }
        out.push(ch);
    }
    out
}

/// Escapes each `/`-delimited path segment for use in ADB shell commands, mirroring Kotlin's
/// `ShellCommand.escapeDevicePath`.
pub fn escape_device_path(path: &str) -> String {
    path.split('/').map(escape_device_file_name).collect::<Vec<_>>().join("/")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::channel::LocalHostChannelProvider;
    use crate::config::AdbConfig;
    use std::io::{Read, Write};
    use std::net::TcpListener;
    use std::sync::Arc;

    fn read_adb_request(stream: &mut std::net::TcpStream) -> String {
        let mut len_buf = [0u8; 4];
        stream.read_exact(&mut len_buf).unwrap();
        let len = usize::from_str_radix(std::str::from_utf8(&len_buf).unwrap(), 16).unwrap();
        let mut payload = vec![0u8; len];
        stream.read_exact(&mut payload).unwrap();
        String::from_utf8(payload).unwrap()
    }

    #[test]
    fn shell_line_iter_does_not_yield_buffered_events_after_finish_error() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let (sent_tx, sent_rx) = std::sync::mpsc::channel();
        let (done_tx, done_rx) = std::sync::mpsc::channel();
        let server = std::thread::spawn(move || {
            let (mut s, _) = listener.accept().unwrap();
            assert_eq!(read_adb_request(&mut s), "host:transport:1234");
            s.write_all(b"OKAY").unwrap();
            assert_eq!(read_adb_request(&mut s), "shell:echo hi");
            s.write_all(b"OKAY").unwrap();
            s.write_all(b"line1\nline2").unwrap();
            s.flush().unwrap();
            let _ = sent_tx.send(());
            let _ = done_rx.recv();
        });

        struct FailingStdin(std::sync::mpsc::Receiver<()>);
        impl Read for FailingStdin {
            fn read(&mut self, _buf: &mut [u8]) -> io::Result<usize> {
                let _ = self.0.recv();
                Err(io::Error::other("local stdin failure"))
            }
        }

        let session = AdbSession::new(
            Arc::new(LocalHostChannelProvider::fixed_port(port)),
            AdbConfig::default(),
        );
        let mut iter = ShellCommand::new(
            &session,
            DeviceSelector::from_serial_number("1234"),
            "echo hi".to_string(),
        )
        .force_legacy_shell()
        .allow_strip_cr_lf_for_legacy_shell(false)
        .with_stdin_reader(FailingStdin(sent_rx))
        .execute_lines()
        .unwrap();

        let mut saw_err = false;
        for item in iter.by_ref() {
            if let Err(err) = item {
                assert!(matches!(err, AdbError::Io(_)), "expected Io error, got {err:?}");
                saw_err = true;
                break;
            }
        }
        assert!(saw_err, "expected LocalReadError from finish_and_cleanup");
        // Subsequent calls must return None, never buffered trailing Ok/ExitCode(0) events.
        assert!(iter.next().is_none(), "iterator yielded event after fatal error");
        let _ = done_tx.send(());
        server.join().unwrap();
    }

    #[test]
    fn shell_line_iter_finish_and_cleanup_prioritizes_cancelled_over_local_read_error() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let server = std::thread::spawn(move || {
            let (mut s, _) = listener.accept().unwrap();
            assert_eq!(read_adb_request(&mut s), "host:transport:1234");
            s.write_all(b"OKAY").unwrap();
            assert_eq!(read_adb_request(&mut s), "shell:cat");
            s.write_all(b"OKAY").unwrap();
            // Hold open until client closes.
            let mut drain = [0u8; 64];
            let _ = s.read(&mut drain);
        });

        struct CancelAndFailStdin(CancelHandle);
        impl Read for CancelAndFailStdin {
            fn read(&mut self, _buf: &mut [u8]) -> io::Result<usize> {
                self.0.cancel();
                Err(io::Error::other("local stdin failure after cancel"))
            }
        }

        let session = AdbSession::new(
            Arc::new(LocalHostChannelProvider::fixed_port(port)),
            AdbConfig::default(),
        );
        let cancel = CancelHandle::new();
        let mut iter = ShellCommand::new(
            &session,
            DeviceSelector::from_serial_number("1234"),
            "cat".to_string(),
        )
        .force_legacy_shell()
        .allow_strip_cr_lf_for_legacy_shell(false)
        .with_cancel(cancel.clone())
        .with_stdin_reader(CancelAndFailStdin(cancel))
        .execute_lines()
        .unwrap();

        let first = iter.next().expect("expected terminal error");
        assert!(
            matches!(first, Err(AdbError::Cancelled)),
            "expected Cancelled to win over LocalReadError, got {first:?}"
        );
        assert!(iter.next().is_none());
        server.join().unwrap();
    }
}
