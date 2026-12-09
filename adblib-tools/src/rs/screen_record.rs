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

//! Device screen recording (`screenrecord`), mirroring Kotlin `ScreenRecord.kt` and
//! `impl/ScreenRecordImpl.kt`.

use std::collections::VecDeque;
use std::io::{self, Read};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;

use adblib::{
    AdbDeviceServices, AdbError, CancelHandle, DeviceSelector, ShellTerminalType, ShellTextOutput,
    ShellV2Collector, TextShellV2Collector, escape_device_path,
};

use crate::error::{Result, ToolsError};

/// Options for [`screen_record`], mirroring Kotlin `ScreenRecordOptions`.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct ScreenRecordOptions {
    /// Video dimensions `(width, height)`, e.g. `(1280, 720)`.
    pub video_size: Option<(i32, i32)>,
    /// Bit rate in Mbps (converted to bps via `* 1_000_000`).
    pub bit_rate_mbps: Option<i32>,
    /// Physical display ID (`--display-id`, API 30+).
    pub physical_display_id: Option<i64>,
    /// Emit verbose output (`--verbose`).
    pub verbose: bool,
    /// Include bugreport overlay (`--bugreport`, API 21+).
    pub bugreport: bool,
    /// Maximum recording duration in seconds (`--time-limit`).
    pub time_limit_sec: Option<i32>,
}

/// Cooperative stop/cancel handle passed to [`screen_record`] so another thread can stop the
/// recording cleanly (`Ctrl-C` + `exit\r`) or abort it via cancellation.
#[derive(Clone, Default)]
pub struct ScreenRecordStopSignal {
    inner: Arc<(Mutex<StopState>, Condvar)>,
    cancel_handle: CancelHandle,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
enum StopState {
    #[default]
    Running,
    Stopped,
    Cancelled,
    TerminalFinished,
}

impl ScreenRecordStopSignal {
    /// Creates a new unsignalled [`ScreenRecordStopSignal`].
    pub fn new() -> Self {
        Self::default()
    }

    /// Signals `screen_record` to stop recording gracefully (`Ctrl-C` + `exit\r`) and wait for the
    /// remote `screenrecord` process to finalize the `.mp4` file.
    pub fn stop(&self) {
        let mut st = self.inner.0.lock().unwrap_or_else(|p| p.into_inner());
        if *st == StopState::Running {
            *st = StopState::Stopped;
            self.inner.1.notify_all();
        }
    }

    /// Cancels `screen_record` immediately, returning [`AdbError::Cancelled`].
    pub fn cancel(&self) {
        {
            let mut st = self.inner.0.lock().unwrap_or_else(|p| p.into_inner());
            if *st != StopState::Cancelled {
                *st = StopState::Cancelled;
                self.inner.1.notify_all();
            }
        }
        // Trigger attached cancel wakers so cancellation also aborts post-stop finalization.
        self.cancel_handle.cancel();
    }

    fn mark_terminal_finished(&self) {
        let mut st = self.inner.0.lock().unwrap_or_else(|p| p.into_inner());
        if *st == StopState::Running {
            *st = StopState::TerminalFinished;
            self.inner.1.notify_all();
        }
    }

    fn is_cancelled(&self) -> bool {
        *self.inner.0.lock().unwrap_or_else(|p| p.into_inner()) == StopState::Cancelled
    }

    fn wait_for_change(&self) -> StopState {
        let mut st = self.inner.0.lock().unwrap_or_else(|p| p.into_inner());
        while *st == StopState::Running {
            st = self.inner.1.wait(st).unwrap_or_else(|p| p.into_inner());
        }
        *st
    }
}

/// Builds the `screenrecord` command string matching Kotlin `ScreenRecordImpl.getScreenRecordCommand`.
pub fn get_screen_record_command(options: &ScreenRecordOptions, path: &str) -> String {
    let mut buf = String::from("screenrecord");
    if let Some(display_id) = options.physical_display_id {
        buf.push_str(" --display-id ");
        buf.push_str(&display_id.to_string());
    }
    if let Some((w, h)) = options.video_size {
        buf.push_str(" --size ");
        buf.push_str(&w.to_string());
        buf.push('x');
        buf.push_str(&h.to_string());
    }
    if let Some(mbps) = options.bit_rate_mbps {
        buf.push_str(" --bit-rate ");
        buf.push_str(&(i64::from(mbps) * 1_000_000).to_string());
    }
    if let Some(sec) = options.time_limit_sec {
        buf.push_str(" --time-limit ");
        buf.push_str(&sec.to_string());
    }
    if options.verbose {
        buf.push_str(" --verbose");
    }
    if options.bugreport {
        buf.push_str(" --bugreport");
    }
    if !path.is_empty() {
        buf.push(' ');
        buf.push_str(&escape_device_path(path));
    }
    buf
}

/// Extracts a concise error message from `screenrecord` output, matching Kotlin
/// `ScreenRecordImpl.extractErrorMessageOrNull`.
pub fn extract_error_message(output: &str) -> Option<String> {
    let lines: Vec<&str> = output.split('\n').collect();

    if let Some(line) = lines.iter().rev().find(|l| l.starts_with("ERROR:")) {
        return Some(line[6..].trim().trim_end_matches('.').to_string());
    }
    if let Some(line) = lines.iter().rev().find(|l| !l.is_empty()) {
        return Some(line.trim().trim_end_matches('.').to_string());
    }
    None
}

/// Records the device's display to `remote_path` until `stop_signal.stop()` is called or the
/// remote command terminates.
pub fn screen_record(
    device_services: &AdbDeviceServices<'_>,
    device: &DeviceSelector,
    remote_path: &str,
    options: &ScreenRecordOptions,
    stop_signal: &ScreenRecordStopSignal,
) -> Result<()> {
    screen_record_with_cancel(
        device_services,
        device,
        remote_path,
        options,
        stop_signal,
        &CancelHandle::new(),
    )
}

/// Cancellable variant of [`screen_record`].
pub fn screen_record_with_cancel(
    device_services: &AdbDeviceServices<'_>,
    device: &DeviceSelector,
    remote_path: &str,
    options: &ScreenRecordOptions,
    stop_signal: &ScreenRecordStopSignal,
    cancel: &CancelHandle,
) -> Result<()> {
    if cancel.is_cancelled() || stop_signal.is_cancelled() {
        return Err(ToolsError::Adb(AdbError::Cancelled));
    }

    let command = get_screen_record_command(options, remote_path);
    let (pipe_writer, pipe_reader) = sync_pipe();
    let shell_cancel = CancelHandle::new();

    // Link both `stop_signal.cancel()` (including post-stop cancellation) and external `cancel`
    // to `shell_cancel` and `pipe_writer`, holding RAII guards so wakers are unregistered on exit.
    let _stop_cancel_guard = {
        let sc = shell_cancel.clone();
        let pw = pipe_writer.clone();
        stop_signal.cancel_handle.attach_waker(move || {
            pw.close();
            sc.cancel();
        })
    };
    let _ext_cancel_guard = {
        let sc = shell_cancel.clone();
        let pw = pipe_writer.clone();
        let ss = stop_signal.clone();
        cancel.attach_waker(move || {
            ss.cancel();
            pw.close();
            sc.cancel();
        })
    };

    // Queue the command immediately before spawning the shell terminal session.
    pipe_writer.write_bytes(format!("{command} || exit\r").as_bytes());

    let session = device_services.session().clone();
    let device_clone = device.clone();
    let pipe_for_collector = pipe_writer.clone();
    let stop_for_terminal = stop_signal.clone();
    let shell_cancel_for_thread = shell_cancel.clone();

    let terminal_result: adblib::Result<ShellTextOutput> = thread::scope(|scope| {
        let terminal_handle = scope.spawn(move || {
            let mut collector = ScreenRecordCollector {
                inner: TextShellV2Collector::new(),
                pipe: pipe_for_collector,
                stop_signal: stop_for_terminal,
            };
            let res = session
                .device()
                .shell_terminal_session(&device_clone, Some(ShellTerminalType::Pty))
                .with_stdin_reader(pipe_reader)
                .with_cancel(shell_cancel_for_thread)
                .execute_with_collector(&mut collector);
            // Ensure stop waiter wakes even if start_daemon_service failed before reading.
            collector.pipe.close();
            collector.stop_signal.mark_terminal_finished();
            res.map(|_| collector.inner.into_output())
        });

        match stop_signal.wait_for_change() {
            StopState::Stopped => {
                // Graceful stop: send Ctrl-C followed by `exit\r` and wait for screenrecord to exit.
                pipe_writer.write_bytes(b"\x03exit\r");
            }
            StopState::Cancelled => {
                pipe_writer.close();
                shell_cancel.cancel();
            }
            StopState::TerminalFinished | StopState::Running => {
                // Terminal session ended on its own (e.g. error exit or --time-limit).
                pipe_writer.close();
            }
        }

        let res = terminal_handle.join().unwrap_or_else(|_| {
            Err(AdbError::Protocol("screenrecord thread panicked".to_string()))
        });
        pipe_writer.close();
        res
    });

    // Cancellation always wins over secondary EOF / broken pipe errors (matching Kotlin).
    if cancel.is_cancelled() || stop_signal.is_cancelled() {
        return Err(ToolsError::Adb(AdbError::Cancelled));
    }

    let output = terminal_result?;
    if output.exit_code != 0 {
        let command_error =
            extract_error_message(&output.stderr).or_else(|| extract_error_message(&output.stdout));
        let title = match &command_error {
            None => format!("Screen recording terminated with exit code {}", output.exit_code),
            Some(err) => format!(
                "Screen recording terminated with the error \"{err}\" (exit code {})",
                output.exit_code
            ),
        };
        return Err(ToolsError::ScreenRecord {
            message: format!("{title}. Try to reduce video resolution or unlock the device."),
            command,
            command_error,
            exit_code: output.exit_code,
        });
    }

    Ok(())
}

/// Handle to an active background screen recording started via [`start_screen_record`].
pub struct ScreenRecordingHandle {
    stop_signal: ScreenRecordStopSignal,
    cancel: CancelHandle,
    join_handle: Option<thread::JoinHandle<Result<()>>>,
}

impl ScreenRecordingHandle {
    /// Signals `screenrecord` to stop gracefully (`Ctrl-C` + `exit\r`) and waits for the remote
    /// recording file to be finalized.
    pub fn stop(mut self) -> Result<()> {
        self.stop_signal.stop();
        match self.join_handle.take() {
            Some(handle) => handle.join().unwrap_or_else(|_| {
                Err(ToolsError::Adb(AdbError::Protocol("screenrecord thread panicked".to_string())))
            }),
            None => Ok(()),
        }
    }

    /// Cancels the recording immediately and joins the background thread.
    pub fn cancel(mut self) -> Result<()> {
        self.stop_signal.cancel();
        self.cancel.cancel();
        match self.join_handle.take() {
            Some(handle) => handle.join().unwrap_or_else(|_| {
                Err(ToolsError::Adb(AdbError::Protocol("screenrecord thread panicked".to_string())))
            }),
            None => Ok(()),
        }
    }
}

impl Drop for ScreenRecordingHandle {
    fn drop(&mut self) {
        if let Some(handle) = self.join_handle.take() {
            self.stop_signal.cancel();
            self.cancel.cancel();
            let _ = handle.join();
        }
    }
}

/// Starts `screenrecord` on a background thread and returns a [`ScreenRecordingHandle`] to stop
/// or cancel the recording later.
pub fn start_screen_record(
    device_services: &AdbDeviceServices<'_>,
    device: &DeviceSelector,
    remote_path: impl Into<String>,
    options: ScreenRecordOptions,
) -> Result<ScreenRecordingHandle> {
    let session = device_services.session().clone();
    let device_clone = device.clone();
    let remote_path = remote_path.into();
    let stop_signal = ScreenRecordStopSignal::new();
    let cancel = CancelHandle::new();

    let stop_for_thread = stop_signal.clone();
    let cancel_for_thread = cancel.clone();
    let join_handle = thread::Builder::new()
        .name("adblib-screenrecord".to_string())
        .spawn(move || {
            let ds = session.device();
            screen_record_with_cancel(
                &ds,
                &device_clone,
                &remote_path,
                &options,
                &stop_for_thread,
                &cancel_for_thread,
            )
        })
        .map_err(|err| ToolsError::Adb(AdbError::Io(err)))?;

    Ok(ScreenRecordingHandle { stop_signal, cancel, join_handle: Some(join_handle) })
}

struct ScreenRecordCollector {
    inner: TextShellV2Collector,
    pipe: PipeWriter,
    stop_signal: ScreenRecordStopSignal,
}

impl ShellV2Collector for ScreenRecordCollector {
    fn start(&mut self) -> adblib::Result<()> {
        self.inner.start()
    }

    fn collect_stdout(&mut self, stdout: &[u8]) -> adblib::Result<()> {
        self.inner.collect_stdout(stdout)
    }

    fn collect_stderr(&mut self, stderr: &[u8]) -> adblib::Result<()> {
        self.inner.collect_stderr(stderr)
    }

    fn end(&mut self, exit_code: i32) -> adblib::Result<()> {
        self.inner.end(exit_code)
    }

    fn finish(&mut self) {
        self.pipe.close();
        self.stop_signal.mark_terminal_finished();
    }
}

/// Thread-safe in-memory byte pipe used as interactive stdin for `screenrecord`.
fn sync_pipe() -> (PipeWriter, PipeReader) {
    let inner = Arc::new((Mutex::new(PipeState::default()), Condvar::new()));
    (PipeWriter { inner: Arc::clone(&inner) }, PipeReader { inner })
}

#[derive(Default)]
struct PipeState {
    buf: VecDeque<u8>,
    closed: bool,
}

#[derive(Clone)]
struct PipeWriter {
    inner: Arc<(Mutex<PipeState>, Condvar)>,
}

struct PipeReader {
    inner: Arc<(Mutex<PipeState>, Condvar)>,
}

impl PipeWriter {
    fn write_bytes(&self, bytes: &[u8]) {
        let mut st = self.inner.0.lock().unwrap_or_else(|p| p.into_inner());
        if !st.closed {
            st.buf.extend(bytes);
            self.inner.1.notify_all();
        }
    }

    fn close(&self) {
        let mut st = self.inner.0.lock().unwrap_or_else(|p| p.into_inner());
        if !st.closed {
            st.closed = true;
            self.inner.1.notify_all();
        }
    }
}

impl Read for PipeReader {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        if out.is_empty() {
            return Ok(0);
        }
        let mut st = self.inner.0.lock().unwrap_or_else(|p| p.into_inner());
        while st.buf.is_empty() && !st.closed {
            st = self.inner.1.wait(st).unwrap_or_else(|p| p.into_inner());
        }
        if st.buf.is_empty() {
            return Ok(0);
        }
        let n = out.len().min(st.buf.len());
        for slot in &mut out[..n] {
            if let Some(b) = st.buf.pop_front() {
                *slot = b;
            }
        }
        Ok(n)
    }
}
