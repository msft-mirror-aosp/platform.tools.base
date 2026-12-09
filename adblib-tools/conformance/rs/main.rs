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

//! Minimal pass-through conformance harness wrapping Rust `adblib_tools`.
//!
//! Strict pass-through rule: no retries, fallbacks, default synthesis, or error rewriting.
//! Every [`ToolsError`] flows through a single `match` into [`ToolsHarnessError`].

#![forbid(unsafe_code)]

use std::collections::HashMap;
use std::io::{self, BufReader, BufWriter, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

use adblib::{
    AdbConfig, AdbError, AdbSession, CancelHandle, DeviceSelector, DeviceSelectorKind,
    LocalHostChannelProvider,
};
use adblib_tools::{
    DEFAULT_INSTALL_TIMEOUT, EmulatorConsole, ScreenRecordOptions, ScreenRecordStopSignal,
    ToolsError, install_with_cancel, local_console_address, open_emulator_console_with_cancel,
    screen_cap_png_with_cancel, screen_record_with_cancel,
};
use protobuf::prelude::*;
use tools_harness_rust_proto::{
    EmulatorCommandResult as ProtoEmulatorCommandResult, EmulatorHandleResponse, ToolsBoolResponse,
    ToolsDeviceSelector, ToolsEmptyResponse, ToolsErrorKind, ToolsHarnessError, ToolsHarnessEvent,
    ToolsHarnessRequest, ToolsOkResponse, ToolsOpenSessionResponse, ToolsScreenCapResponse,
    ToolsStringResponse, tools_device_selector, tools_harness_request,
};

const MAX_FRAME_LEN: usize = 64 * 1024 * 1024;

type ConsoleEntry = (CancelHandle, Arc<Mutex<EmulatorConsole>>);

struct SessionHandle {
    session: AdbSession,
    next_console_id: AtomicU64,
    consoles: Mutex<HashMap<u64, ConsoleEntry>>,
}

impl SessionHandle {
    fn require_console(&self, id: u64) -> Result<Arc<Mutex<EmulatorConsole>>, ToolsError> {
        self.consoles
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .get(&id)
            .map(|(_, c)| Arc::clone(c))
            .ok_or_else(|| {
                ToolsError::Adb(AdbError::InvalidArgument(format!(
                    "Unknown emulator console handle_id: {id}"
                )))
            })
    }

    fn close_all(&self) {
        let consoles: Vec<(CancelHandle, Arc<Mutex<EmulatorConsole>>)> = {
            let mut guard = self.consoles.lock().unwrap_or_else(|p| p.into_inner());
            guard.drain().map(|(_, c)| c).collect()
        };
        // Shut down console sockets via their CancelHandles without blocking on console mutexes.
        for (cancel, _) in &consoles {
            cancel.cancel();
        }
        self.session.close();
    }
}

struct HarnessState {
    next_session_id: AtomicU64,
    sessions: Mutex<HashMap<u64, Arc<SessionHandle>>>,
    active_cancels: Mutex<HashMap<u64, CancelHandle>>,
    screen_record_stops: Mutex<HashMap<u64, Arc<ScreenRecordStopSignal>>>,
    writer: Mutex<BufWriter<io::Stdout>>,
}

impl HarnessState {
    fn new() -> Self {
        Self {
            next_session_id: AtomicU64::new(1),
            sessions: Mutex::new(HashMap::new()),
            active_cancels: Mutex::new(HashMap::new()),
            screen_record_stops: Mutex::new(HashMap::new()),
            writer: Mutex::new(BufWriter::new(io::stdout())),
        }
    }

    fn emit(&self, event: ToolsHarnessEvent) {
        let bytes = match event.serialize() {
            Ok(b) => b,
            Err(e) => {
                eprintln!("[rust_tools_harness] Failed to serialize ToolsHarnessEvent: {e}");
                return;
            }
        };
        let mut out = self.writer.lock().unwrap_or_else(|p| p.into_inner());
        let len: u32 = match bytes.len().try_into() {
            Ok(l) => l,
            Err(_) => {
                eprintln!("[rust_tools_harness] ToolsHarnessEvent exceeded u32::MAX bytes");
                return;
            }
        };
        if let Err(e) = out
            .write_all(&len.to_le_bytes())
            .and_then(|_| out.write_all(&bytes))
            .and_then(|_| out.flush())
        {
            eprintln!("[rust_tools_harness] Failed to write ToolsHarnessEvent frame: {e}");
        }
    }

    fn emit_ok(&self, request_id: u64, ok: ToolsOkResponse) {
        let mut ev = ToolsHarnessEvent::new();
        ev.set_request_id(request_id);
        ev.set_ok(ok);
        self.emit(ev);
    }

    fn emit_error(&self, request_id: u64, err: ToolsHarnessError) {
        let mut ev = ToolsHarnessEvent::new();
        ev.set_request_id(request_id);
        ev.set_error(err);
        self.emit(ev);
    }

    fn require_session(&self, session_id: u64) -> Result<Arc<SessionHandle>, ToolsError> {
        self.sessions
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .get(&session_id)
            .cloned()
            .ok_or_else(|| {
                ToolsError::Adb(AdbError::InvalidArgument(format!(
                    "Unknown session_id: {session_id}"
                )))
            })
    }

    fn shutdown_all(&self) {
        let stops: Vec<Arc<ScreenRecordStopSignal>> = {
            let mut guard = self.screen_record_stops.lock().unwrap_or_else(|p| p.into_inner());
            guard.drain().map(|(_, s)| s).collect()
        };
        for s in stops {
            s.cancel();
        }
        let cancels: Vec<CancelHandle> = {
            let mut guard = self.active_cancels.lock().unwrap_or_else(|p| p.into_inner());
            guard.drain().map(|(_, c)| c).collect()
        };
        for c in cancels {
            c.cancel();
        }
        let sessions: Vec<Arc<SessionHandle>> = {
            let mut guard = self.sessions.lock().unwrap_or_else(|p| p.into_inner());
            guard.drain().map(|(_, s)| s).collect()
        };
        for s in sessions {
            s.close_all();
        }
    }
}

fn main() {
    let state = Arc::new(HarnessState::new());
    let mut stdin = BufReader::new(io::stdin());

    while let Ok(Some(frame)) = read_frame(&mut stdin) {
        let request = match ToolsHarnessRequest::parse(&frame) {
            Ok(req) => req,
            Err(e) => {
                eprintln!("[rust_tools_harness] Failed to parse ToolsHarnessRequest: {e}");
                break;
            }
        };
        dispatch(Arc::clone(&state), request);
    }

    state.shutdown_all();
}

fn read_frame<R: Read>(reader: &mut R) -> io::Result<Option<Vec<u8>>> {
    let mut len_buf = [0u8; 4];
    let mut read = 0;
    while read < 4 {
        let n = reader.read(&mut len_buf[read..])?;
        if n == 0 {
            if read == 0 {
                return Ok(None);
            }
            return Err(io::Error::new(
                io::ErrorKind::UnexpectedEof,
                "Truncated ToolsHarnessRequest header",
            ));
        }
        read += n;
    }
    let len = u32::from_le_bytes(len_buf) as usize;
    if len > MAX_FRAME_LEN {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("ToolsHarnessRequest frame length {len} exceeds max {MAX_FRAME_LEN}"),
        ));
    }
    let mut buf = vec![0u8; len];
    reader.read_exact(&mut buf)?;
    Ok(Some(buf))
}

fn dispatch(state: Arc<HarnessState>, request: ToolsHarnessRequest) {
    let req_id = request.request_id();
    let session_id = request.session_id();

    match request.op() {
        tools_harness_request::OpOneof::OpenSession(req) => {
            let mut config = AdbConfig::default();
            if req.connect_timeout_ms() > 0 {
                config.connect_timeout = Duration::from_millis(req.connect_timeout_ms());
            }
            let port_u16 = match u16::try_from(req.adb_port()) {
                Ok(p) => p,
                Err(_) => {
                    state.emit_error(
                        req_id,
                        map_tools_error(&ToolsError::Adb(AdbError::InvalidArgument(format!(
                            "Invalid adb_port: {}",
                            req.adb_port()
                        )))),
                    );
                    return;
                }
            };
            let provider = LocalHostChannelProvider::fixed_port(port_u16);
            let session = AdbSession::new(Arc::new(provider), config);
            let new_id = state.next_session_id.fetch_add(1, Ordering::Relaxed);
            state.sessions.lock().unwrap_or_else(|p| p.into_inner()).insert(
                new_id,
                Arc::new(SessionHandle {
                    session,
                    next_console_id: AtomicU64::new(1),
                    consoles: Mutex::new(HashMap::new()),
                }),
            );

            let mut resp = ToolsOpenSessionResponse::new();
            resp.set_session_id(new_id);
            let mut ok = ToolsOkResponse::new();
            ok.set_open_session(resp);
            state.emit_ok(req_id, ok);
        }
        tools_harness_request::OpOneof::CloseSession(_) => {
            let removed =
                state.sessions.lock().unwrap_or_else(|p| p.into_inner()).remove(&session_id);
            if let Some(h) = removed {
                h.close_all();
            }
            state.emit_ok(req_id, ok_empty());
        }
        tools_harness_request::OpOneof::Cancel(req) => {
            let target_id = req.target_request_id();
            if let Some(stop) = state
                .screen_record_stops
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .get(&target_id)
                .cloned()
            {
                stop.cancel();
            }
            if let Some(cancel) = state
                .active_cancels
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .get(&target_id)
                .cloned()
            {
                cancel.cancel();
            }
            state.emit_ok(req_id, ok_empty());
        }
        tools_harness_request::OpOneof::ScreenRecordStop(req) => {
            let target_id = req.target_request_id();
            if let Some(stop) = state
                .screen_record_stops
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .get(&target_id)
                .cloned()
            {
                stop.stop();
            }
            state.emit_ok(req_id, ok_empty());
        }
        _ => {
            let cancel = CancelHandle::new();
            state
                .active_cancels
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .insert(req_id, cancel.clone());

            // Pre-register the stop signal synchronously before spawning so an immediate
            // ScreenRecordStop or Cancel request can never race with thread startup.
            let stop_signal =
                if matches!(request.op(), tools_harness_request::OpOneof::ScreenRecord(_)) {
                    let sig = Arc::new(ScreenRecordStopSignal::new());
                    state
                        .screen_record_stops
                        .lock()
                        .unwrap_or_else(|p| p.into_inner())
                        .insert(req_id, Arc::clone(&sig));
                    Some(sig)
                } else {
                    None
                };

            let state_clone = Arc::clone(&state);
            thread::spawn(move || {
                execute_operation(&state_clone, request, cancel, stop_signal);
                state_clone
                    .active_cancels
                    .lock()
                    .unwrap_or_else(|p| p.into_inner())
                    .remove(&req_id);
                state_clone
                    .screen_record_stops
                    .lock()
                    .unwrap_or_else(|p| p.into_inner())
                    .remove(&req_id);
            });
        }
    }
}

fn execute_operation(
    state: &HarnessState,
    request: ToolsHarnessRequest,
    cancel: CancelHandle,
    stop_signal: Option<Arc<ScreenRecordStopSignal>>,
) {
    let req_id = request.request_id();
    let handle = match state.require_session(request.session_id()) {
        Ok(h) => h,
        Err(e) => {
            state.emit_error(req_id, map_tools_error(&e));
            return;
        }
    };
    let device_services = handle.session.device();

    let result: Result<ToolsOkResponse, ToolsError> = match request.op() {
        tools_harness_request::OpOneof::Install(req) => proto_device_selector(req.device())
            .and_then(|device| {
                let apks: Vec<PathBuf> =
                    req.apk_paths().iter().map(|p| PathBuf::from(proto_str(p))).collect();
                let options: Vec<String> = req.options().iter().map(proto_str).collect();
                let timeout = if req.timeout_ms() > 0 {
                    Duration::from_millis(req.timeout_ms())
                } else {
                    DEFAULT_INSTALL_TIMEOUT
                };
                install_with_cancel(&device_services, &device, &apks, &options, timeout, &cancel)
                    .map(|_| ok_empty())
            }),
        tools_harness_request::OpOneof::ScreenCap(req) => proto_device_selector(req.device())
            .and_then(|device| {
                let display_id = req.physical_display_id_opt();
                let buffer_size =
                    if req.buffer_size() > 0 { Some(req.buffer_size() as usize) } else { None };
                screen_cap_png_with_cancel(
                    &device_services,
                    &device,
                    display_id,
                    buffer_size,
                    &cancel,
                )
                .map(|png_bytes| {
                    let mut r = ToolsScreenCapResponse::new();
                    r.set_png_bytes(png_bytes.as_slice());
                    let mut ok = ToolsOkResponse::new();
                    ok.set_screen_cap(r);
                    ok
                })
            }),
        tools_harness_request::OpOneof::ScreenRecord(req) => proto_device_selector(req.device())
            .and_then(|device| {
                let sig = stop_signal.unwrap_or_else(|| Arc::new(ScreenRecordStopSignal::new()));
                let video_size = match (req.video_width_opt(), req.video_height_opt()) {
                    (Some(w), Some(h)) => Some((w, h)),
                    _ => None,
                };
                let options = ScreenRecordOptions {
                    video_size,
                    bit_rate_mbps: req.bit_rate_mbps_opt(),
                    physical_display_id: req.physical_display_id_opt(),
                    verbose: req.verbose(),
                    bugreport: req.bugreport(),
                    time_limit_sec: req.time_limit_sec_opt(),
                };
                let remote_path = proto_str(req.remote_path());
                screen_record_with_cancel(
                    &device_services,
                    &device,
                    &remote_path,
                    &options,
                    &sig,
                    &cancel,
                )
                .map(|()| ok_empty())
            }),
        tools_harness_request::OpOneof::EmulatorOpen(req) => u16::try_from(req.port())
            .map_err(|_| {
                ToolsError::Adb(AdbError::InvalidArgument(format!(
                    "Invalid emulator port: {}",
                    req.port()
                )))
            })
            .and_then(|port| {
                open_emulator_console_with_cancel(
                    &handle.session,
                    local_console_address(port),
                    &cancel,
                )
            })
            .map(|console| {
                let id = handle.next_console_id.fetch_add(1, Ordering::Relaxed);
                let console_cancel = console.cancel_handle();
                handle
                    .consoles
                    .lock()
                    .unwrap_or_else(|p| p.into_inner())
                    .insert(id, (console_cancel, Arc::new(Mutex::new(console))));
                let mut r = EmulatorHandleResponse::new();
                r.set_handle_id(id);
                let mut ok = ToolsOkResponse::new();
                ok.set_emulator_handle(r);
                ok
            }),
        tools_harness_request::OpOneof::EmulatorClose(req) => {
            if let Some((console_cancel, console)) =
                handle.consoles.lock().unwrap_or_else(|p| p.into_inner()).remove(&req.handle_id())
            {
                console_cancel.cancel();
                console.lock().unwrap_or_else(|p| p.into_inner()).close();
            }
            Ok(ok_empty())
        }
        tools_harness_request::OpOneof::EmulatorSendCommand(req) => {
            handle.require_console(req.handle_id()).and_then(|console| {
                let cmd = proto_str(req.command());
                let res = console.lock().unwrap_or_else(|p| p.into_inner()).send_command(&cmd)?;
                let mut r = ProtoEmulatorCommandResult::new();
                for line in &res.output_lines {
                    r.output_lines_mut().push(line.as_str());
                }
                if let Some(ref err) = res.error {
                    r.set_error(err.as_str());
                }
                let mut ok = ToolsOkResponse::new();
                ok.set_emulator_command_result(r);
                Ok(ok)
            })
        }
        tools_harness_request::OpOneof::EmulatorAvdName(req) => handle
            .require_console(req.handle_id())
            .and_then(|console| console.lock().unwrap_or_else(|p| p.into_inner()).avd_name())
            .map(ok_string),
        tools_harness_request::OpOneof::EmulatorAvdPath(req) => handle
            .require_console(req.handle_id())
            .and_then(|console| console.lock().unwrap_or_else(|p| p.into_inner()).avd_path())
            .map(|p| ok_string(p.to_string_lossy().into_owned())),
        tools_harness_request::OpOneof::EmulatorIsVmStopped(req) => handle
            .require_console(req.handle_id())
            .and_then(|console| console.lock().unwrap_or_else(|p| p.into_inner()).is_vm_stopped())
            .map(ok_bool),
        tools_harness_request::OpOneof::EmulatorStartScreenRecording(req) => {
            handle.require_console(req.handle_id()).and_then(|console| {
                let path = proto_str(req.path());
                let opts: Vec<String> = req.options().iter().map(proto_str).collect();
                console
                    .lock()
                    .unwrap_or_else(|p| p.into_inner())
                    .start_screen_recording(Path::new(&path), &opts)
                    .map(|()| ok_empty())
            })
        }
        tools_harness_request::OpOneof::EmulatorStopScreenRecording(req) => handle
            .require_console(req.handle_id())
            .and_then(|console| {
                console.lock().unwrap_or_else(|p| p.into_inner()).stop_screen_recording()
            })
            .map(|()| ok_empty()),
        tools_harness_request::OpOneof::EmulatorKill(req) => handle
            .require_console(req.handle_id())
            .and_then(|console| console.lock().unwrap_or_else(|p| p.into_inner()).kill())
            .map(|()| ok_empty()),
        other => Err(ToolsError::Adb(AdbError::InvalidArgument(format!(
            "Unexpected request op: {other:?}"
        )))),
    };

    match result {
        Ok(ok) => state.emit_ok(req_id, ok),
        Err(err) => state.emit_error(req_id, map_tools_error(&err)),
    }
}

fn proto_str(s: &protobuf::ProtoStr) -> String {
    String::from_utf8_lossy(s.as_bytes()).into_owned()
}

fn ok_empty() -> ToolsOkResponse {
    let mut ok = ToolsOkResponse::new();
    ok.set_empty(ToolsEmptyResponse::new());
    ok
}

fn ok_bool(val: bool) -> ToolsOkResponse {
    let mut r = ToolsBoolResponse::new();
    r.set_value(val);
    let mut ok = ToolsOkResponse::new();
    ok.set_bool_value(r);
    ok
}

fn ok_string(val: String) -> ToolsOkResponse {
    let mut r = ToolsStringResponse::new();
    r.set_value(val.as_str());
    let mut ok = ToolsOkResponse::new();
    ok.set_string_value(r);
    ok
}

fn proto_device_selector(
    sel: protobuf::View<'_, ToolsDeviceSelector>,
) -> Result<DeviceSelector, ToolsError> {
    match sel.kind() {
        tools_device_selector::KindOneof::SerialNumber(sn) => {
            Ok(DeviceSelector::from_serial_number(proto_str(sn)))
        }
        tools_device_selector::KindOneof::TransportId(id) => {
            Ok(DeviceSelector::from_transport_id(id))
        }
        tools_device_selector::KindOneof::Usb(_) => Ok(DeviceSelector::usb()),
        tools_device_selector::KindOneof::Local(_) => Ok(DeviceSelector::local()),
        tools_device_selector::KindOneof::Any(_) => Ok(DeviceSelector::any()),
        _ => Err(ToolsError::Adb(AdbError::InvalidArgument(
            "ToolsDeviceSelector.kind is not set".to_string(),
        ))),
    }
}

fn device_selector_to_proto(sel: &DeviceSelector) -> ToolsDeviceSelector {
    let mut out = ToolsDeviceSelector::new();
    match sel.kind() {
        DeviceSelectorKind::SerialNumber(sn) => out.set_serial_number(sn.as_str()),
        DeviceSelectorKind::TransportId(id) => out.set_transport_id(*id),
        DeviceSelectorKind::Usb => out.set_usb(true),
        DeviceSelectorKind::Local => out.set_local(true),
        DeviceSelectorKind::Any => out.set_any(true),
    }
    out
}

fn map_tools_error(err: &ToolsError) -> ToolsHarnessError {
    let mut out = ToolsHarnessError::new();
    out.set_debug_message(err.to_string());
    match err {
        ToolsError::Adb(adb_err) => match adb_err {
            AdbError::HostFail { service, message } => {
                out.set_kind(ToolsErrorKind::HostFail);
                out.set_service(service.as_str());
                out.set_fail_message(message.as_str());
            }
            AdbError::DeviceFail { device, service, message } => {
                out.set_kind(ToolsErrorKind::DeviceFail);
                out.set_device(device_selector_to_proto(device));
                out.set_service(service.as_str());
                out.set_fail_message(message.as_str());
            }
            AdbError::Protocol(_) => out.set_kind(ToolsErrorKind::Protocol),
            AdbError::Timeout { .. } => out.set_kind(ToolsErrorKind::Timeout),
            AdbError::Cancelled => out.set_kind(ToolsErrorKind::Cancelled),
            AdbError::ClosedSession => out.set_kind(ToolsErrorKind::ClosedSession),
            AdbError::InvalidArgument(_) => out.set_kind(ToolsErrorKind::InvalidArgument),
            AdbError::Io(_) => out.set_kind(ToolsErrorKind::Io),
            AdbError::ProtoDecode(_)
            | AdbError::ActivityManager { .. }
            | AdbError::PackageManager { .. } => out.set_kind(ToolsErrorKind::Other),
        },
        ToolsError::IllegalState(_) => out.set_kind(ToolsErrorKind::IllegalState),
        ToolsError::Install { error_code, error_message } => {
            out.set_kind(ToolsErrorKind::Install);
            out.set_error_code(error_code.as_str());
            out.set_error_output(error_message.as_str());
        }
        ToolsError::ScreenRecord { command, command_error, exit_code, .. } => {
            out.set_kind(ToolsErrorKind::ScreenRecord);
            out.set_command(command.as_str());
            out.set_error_output(command_error.as_deref().unwrap_or(""));
            out.set_exit_code(*exit_code);
        }
        ToolsError::EmulatorCommand { message } => {
            out.set_kind(ToolsErrorKind::EmulatorConsole);
            out.set_error_output(message.as_str());
        }
    }
    out
}
