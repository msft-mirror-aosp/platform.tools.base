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

//! Minimal pass-through conformance harness wrapping Rust `adblib`.
//!
//! Strict pass-through rule: no retries, fallbacks, default synthesis, or error rewriting.
//! Every [`AdbError`] flows through a single `match` into [`HarnessError`].

#![forbid(unsafe_code)]

use std::collections::HashMap;
use std::io::{self, BufReader, BufWriter, Read, Write};
use std::sync::atomic::{AtomicU16, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

use adblib::{
    AdbConfig, AdbError, AdbSession, CancelHandle, DeviceConnectionType, DeviceInfo,
    DeviceInfoFormat, DeviceList, DeviceSelector, DeviceSelectorKind, DeviceState,
    LocalHostChannelProvider,
};
use harness_rust_proto::{
    DeviceConnectionType as ProtoDeviceConnectionType, DeviceInfo as ProtoDeviceInfo,
    DeviceInfoFormat as ProtoDeviceInfoFormat, DeviceList as ProtoDeviceList,
    DeviceSelector as ProtoDeviceSelector, DeviceState as ProtoDeviceState, EmptyResponse,
    ErrorKind, ErrorLine as ProtoErrorLine, HarnessError, HarnessEvent, HarnessRequest,
    Int32Response, OkResponse, OpenSessionResponse, StringListResponse, harness_request,
};
use protobuf::prelude::*;

const MAX_FRAME_LEN: usize = 128 * 1024 * 1024;

struct SessionHandle {
    session: AdbSession,
    port: Arc<AtomicU16>,
}

struct HarnessState {
    next_session_id: AtomicU64,
    sessions: Mutex<HashMap<u64, Arc<SessionHandle>>>,
    active_cancels: Mutex<HashMap<u64, (u64, CancelHandle)>>,
    writer: Mutex<BufWriter<io::Stdout>>,
}

impl HarnessState {
    fn new() -> Self {
        Self {
            next_session_id: AtomicU64::new(1),
            sessions: Mutex::new(HashMap::new()),
            active_cancels: Mutex::new(HashMap::new()),
            writer: Mutex::new(BufWriter::new(io::stdout())),
        }
    }

    fn emit(&self, event: HarnessEvent) {
        let bytes = match event.serialize() {
            Ok(b) => b,
            Err(e) => {
                eprintln!("[rust_harness] Failed to serialize HarnessEvent: {e}");
                return;
            }
        };
        let mut out = self.writer.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let len: u32 = match bytes.len().try_into() {
            Ok(l) => l,
            Err(_) => {
                eprintln!("[rust_harness] HarnessEvent exceeded u32::MAX bytes");
                return;
            }
        };
        if let Err(e) = out
            .write_all(&len.to_le_bytes())
            .and_then(|_| out.write_all(&bytes))
            .and_then(|_| out.flush())
        {
            eprintln!("[rust_harness] Failed to write HarnessEvent frame: {e}");
        }
    }

    fn emit_ok(&self, request_id: u64, ok: OkResponse) {
        let mut ev = HarnessEvent::new();
        ev.set_request_id(request_id);
        ev.set_ok(ok);
        self.emit(ev);
    }

    fn emit_error(&self, request_id: u64, err: HarnessError) {
        let mut ev = HarnessEvent::new();
        ev.set_request_id(request_id);
        ev.set_error(err);
        self.emit(ev);
    }

    fn require_session(&self, session_id: u64) -> Result<Arc<SessionHandle>, AdbError> {
        let sessions = self.sessions.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        sessions
            .get(&session_id)
            .cloned()
            .ok_or_else(|| AdbError::InvalidArgument(format!("Unknown session_id: {session_id}")))
    }

    fn shutdown_all(&self) {
        let cancels: Vec<CancelHandle> = {
            let mut guard =
                self.active_cancels.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            guard.drain().map(|(_, (_, c))| c).collect()
        };
        for c in cancels {
            c.cancel();
        }
        let sessions: Vec<Arc<SessionHandle>> = {
            let mut guard = self.sessions.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            guard.drain().map(|(_, s)| s).collect()
        };
        for s in sessions {
            s.session.close();
        }
    }
}

fn main() {
    let state = Arc::new(HarnessState::new());
    let mut stdin = BufReader::new(io::stdin());

    loop {
        let frame = match read_frame(&mut stdin) {
            Ok(Some(f)) => f,
            Ok(None) => break,
            Err(e) => {
                eprintln!("[rust_harness] Failed to read HarnessRequest frame: {e}");
                break;
            }
        };
        let request = match HarnessRequest::parse(&frame) {
            Ok(req) => req,
            Err(e) => {
                eprintln!("[rust_harness] Failed to parse HarnessRequest: {e}");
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
                "Truncated HarnessRequest header",
            ));
        }
        read += n;
    }
    let len = u32::from_le_bytes(len_buf) as usize;
    if len > MAX_FRAME_LEN {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("HarnessRequest frame length {len} exceeds max {MAX_FRAME_LEN}"),
        ));
    }
    let mut buf = vec![0u8; len];
    reader.read_exact(&mut buf)?;
    Ok(Some(buf))
}

fn dispatch(state: Arc<HarnessState>, request: HarnessRequest) {
    let req_id = request.request_id();
    let session_id = request.session_id();

    match request.op() {
        harness_request::OpOneof::OpenSession(req) => {
            let port_u16 = match u16::try_from(req.adb_port()) {
                Ok(p) => p,
                Err(_) => {
                    state.emit_error(
                        req_id,
                        map_adb_error(&AdbError::InvalidArgument(format!(
                            "Invalid adb_port: {}",
                            req.adb_port()
                        ))),
                    );
                    return;
                }
            };
            let port = Arc::new(AtomicU16::new(port_u16));
            let mut config = AdbConfig::default();
            if req.connect_timeout_ms() > 0 {
                config.connect_timeout = Duration::from_millis(req.connect_timeout_ms());
            }
            if req.track_devices_retry_delay_ms() > 0 {
                config.track_devices_retry_delay =
                    Duration::from_millis(req.track_devices_retry_delay_ms());
            }
            if req.am_service_timeout_ms() > 0 {
                config.am_service_timeout = Duration::from_millis(req.am_service_timeout_ms());
            }
            if req.am_service_retry_delay_ms() > 0 {
                config.am_service_retry_delay =
                    Duration::from_millis(req.am_service_retry_delay_ms());
            }
            if req.pm_service_timeout_ms() > 0 {
                config.pm_service_timeout = Duration::from_millis(req.pm_service_timeout_ms());
            }
            if req.pm_service_retry_delay_ms() > 0 {
                config.pm_service_retry_delay =
                    Duration::from_millis(req.pm_service_retry_delay_ms());
            }
            config.override_utc_now_epoch_secs = req.override_utc_now_epoch_secs_opt();

            let port_for_provider = Arc::clone(&port);
            let provider = LocalHostChannelProvider::with_port_supplier(move || {
                port_for_provider.load(Ordering::SeqCst)
            });
            let session = AdbSession::new(Arc::new(provider), config);
            let new_id = state.next_session_id.fetch_add(1, Ordering::Relaxed);
            state
                .sessions
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner())
                .insert(new_id, Arc::new(SessionHandle { session, port }));

            let mut resp = OpenSessionResponse::new();
            resp.set_session_id(new_id);
            let mut ok = OkResponse::new();
            ok.set_open_session(resp);
            state.emit_ok(req_id, ok);
        }
        harness_request::OpOneof::UpdateSessionPort(req) => {
            let port_u16 = match u16::try_from(req.adb_port()) {
                Ok(p) => p,
                Err(_) => {
                    state.emit_error(
                        req_id,
                        map_adb_error(&AdbError::InvalidArgument(format!(
                            "Invalid adb_port: {}",
                            req.adb_port()
                        ))),
                    );
                    return;
                }
            };
            match state.require_session(session_id) {
                Ok(handle) => {
                    handle.port.store(port_u16, Ordering::SeqCst);
                    state.emit_ok(req_id, ok_empty());
                }
                Err(e) => state.emit_error(req_id, map_adb_error(&e)),
            }
        }
        harness_request::OpOneof::CloseSession(req) => {
            let keep_handle = req.keep_handle();
            if !keep_handle {
                let cancels: Vec<CancelHandle> = {
                    let mut guard = state
                        .active_cancels
                        .lock()
                        .unwrap_or_else(|poisoned| poisoned.into_inner());
                    let matching_ids: Vec<u64> = guard
                        .iter()
                        .filter_map(|(&id, (sid, _))| (*sid == session_id).then_some(id))
                        .collect();
                    matching_ids
                        .into_iter()
                        .filter_map(|id| guard.remove(&id).map(|(_, c)| c))
                        .collect()
                };
                for c in cancels {
                    c.cancel();
                }
            }
            let handle = {
                let mut sessions =
                    state.sessions.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
                if keep_handle {
                    sessions.get(&session_id).cloned()
                } else {
                    sessions.remove(&session_id)
                }
            };
            if let Some(h) = handle {
                h.session.close();
            }
            state.emit_ok(req_id, ok_empty());
        }
        harness_request::OpOneof::Cancel(req) => {
            let target_id = req.target_request_id();
            let cancel = state
                .active_cancels
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner())
                .get(&target_id)
                .map(|(_, c)| c.clone());
            if let Some(c) = cancel {
                c.cancel();
            }
            state.emit_ok(req_id, ok_empty());
        }
        _ => {
            let cancel = CancelHandle::new();
            state
                .active_cancels
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner())
                .insert(req_id, (session_id, cancel.clone()));

            let state_clone = Arc::clone(&state);
            thread::spawn(move || {
                execute_operation(&state_clone, request, cancel);
                state_clone
                    .active_cancels
                    .lock()
                    .unwrap_or_else(|poisoned| poisoned.into_inner())
                    .remove(&req_id);
            });
        }
    }
}

fn execute_operation(state: &HarnessState, request: HarnessRequest, cancel: CancelHandle) {
    let req_id = request.request_id();
    let handle = match state.require_session(request.session_id()) {
        Ok(h) => h,
        Err(e) => {
            state.emit_error(req_id, map_adb_error(&e));
            return;
        }
    };
    let session = &handle.session;

    let result: Result<OkResponse, AdbError> = match request.op() {
        harness_request::OpOneof::HostVersion(_) => {
            session.host().version_with_cancel(&cancel).map(|v| {
                let mut r = Int32Response::new();
                r.set_value(v);
                let mut ok = OkResponse::new();
                ok.set_int32_value(r);
                ok
            })
        }
        harness_request::OpOneof::HostFeatures(_) => {
            session.host().host_features_with_cancel(&cancel).map(|vals| {
                let mut r = StringListResponse::new();
                for v in vals {
                    r.values_mut().push(v.as_str());
                }
                let mut ok = OkResponse::new();
                ok.set_string_list(r);
                ok
            })
        }
        harness_request::OpOneof::HostDevices(req) => {
            let format = match req.format() {
                ProtoDeviceInfoFormat::Short => DeviceInfoFormat::Short,
                ProtoDeviceInfoFormat::Long => DeviceInfoFormat::Long,
                ProtoDeviceInfoFormat::BinaryProto => DeviceInfoFormat::BinaryProto,
                other => {
                    let mut err = HarnessError::new();
                    err.set_kind(ErrorKind::InvalidArgument);
                    err.set_debug_message(format!("Unsupported DeviceInfoFormat: {other:?}"));
                    state.emit_error(req_id, err);
                    return;
                }
            };
            session.host().devices_with_cancel(format, &cancel).map(|list| {
                let mut ok = OkResponse::new();
                ok.set_device_list(device_list_to_proto(&list));
                ok
            })
        }
        other => {
            let mut err = HarnessError::new();
            err.set_kind(ErrorKind::Other);
            err.set_debug_message(format!("Unimplemented op in rust_harness: {other:?}"));
            state.emit_error(req_id, err);
            return;
        }
    };

    match result {
        Ok(ok) => state.emit_ok(req_id, ok),
        Err(err) => state.emit_error(req_id, map_adb_error(&err)),
    }
}

fn ok_empty() -> OkResponse {
    let mut ok = OkResponse::new();
    ok.set_empty(EmptyResponse::new());
    ok
}

fn map_adb_error(err: &AdbError) -> HarnessError {
    let mut out = HarnessError::new();
    out.set_debug_message(err.to_string());
    match err {
        AdbError::HostFail { service, message } => {
            out.set_kind(ErrorKind::HostFail);
            out.set_service(service.as_str());
            out.set_fail_message(message.as_str());
        }
        AdbError::DeviceFail { device, service, message } => {
            out.set_kind(ErrorKind::DeviceFail);
            out.set_device(device_selector_to_proto(device));
            out.set_service(service.as_str());
            out.set_fail_message(message.as_str());
        }
        AdbError::Protocol(_) => out.set_kind(ErrorKind::Protocol),
        AdbError::Timeout { .. } => out.set_kind(ErrorKind::Timeout),
        AdbError::Cancelled => out.set_kind(ErrorKind::Cancelled),
        AdbError::ClosedSession => out.set_kind(ErrorKind::ClosedSession),
        AdbError::ProtoDecode(_) => out.set_kind(ErrorKind::ProtoDecode),
        AdbError::InvalidArgument(_) => out.set_kind(ErrorKind::InvalidArgument),
        AdbError::Io(_) => out.set_kind(ErrorKind::Io),
    }
    out
}

fn device_selector_to_proto(sel: &DeviceSelector) -> ProtoDeviceSelector {
    let mut out = ProtoDeviceSelector::new();
    match sel.kind() {
        DeviceSelectorKind::SerialNumber(sn) => out.set_serial_number(sn.as_str()),
        DeviceSelectorKind::TransportId(id) => out.set_transport_id(*id),
        DeviceSelectorKind::Usb => out.set_usb(true),
        DeviceSelectorKind::Local => out.set_local(true),
        DeviceSelectorKind::Any => out.set_any(true),
    }
    out
}

fn device_state_to_proto(state: DeviceState) -> ProtoDeviceState {
    match state {
        DeviceState::Online => ProtoDeviceState::Online,
        DeviceState::Offline => ProtoDeviceState::Offline,
        DeviceState::Bootloader => ProtoDeviceState::Bootloader,
        DeviceState::Host => ProtoDeviceState::Host,
        DeviceState::Recovery => ProtoDeviceState::Recovery,
        DeviceState::Rescue => ProtoDeviceState::Rescue,
        DeviceState::NoPermissions => ProtoDeviceState::NoPermissions,
        DeviceState::Sideload => ProtoDeviceState::Sideload,
        DeviceState::Unauthorized => ProtoDeviceState::Unauthorized,
        DeviceState::Authorizing => ProtoDeviceState::Authorizing,
        DeviceState::Connecting => ProtoDeviceState::Connecting,
        DeviceState::Unknown => ProtoDeviceState::Unknown,
        DeviceState::Fastbootd => ProtoDeviceState::Fastbootd,
        DeviceState::Detached => ProtoDeviceState::Detached,
        DeviceState::Disconnected => ProtoDeviceState::Disconnected,
    }
}

fn device_info_to_proto(info: &DeviceInfo) -> ProtoDeviceInfo {
    let mut out = ProtoDeviceInfo::new();
    out.set_serial_number(info.serial_number.as_str());
    out.set_device_state(device_state_to_proto(info.device_state));
    if let Some(ref p) = info.product {
        out.set_product(p.as_str());
    }
    if let Some(ref m) = info.model {
        out.set_model(m.as_str());
    }
    if let Some(ref d) = info.device {
        out.set_device(d.as_str());
    }
    if let Some(ref tid) = info.transport_id {
        out.set_transport_id(tid.as_str());
    }
    if let Some(conn) = info.connection_type {
        out.set_connection_type(match conn {
            DeviceConnectionType::Usb => ProtoDeviceConnectionType::Usb,
            DeviceConnectionType::Socket => ProtoDeviceConnectionType::Socket,
        });
    }
    if let Some(neg) = info.negotiated_speed {
        out.set_negotiated_speed(neg);
    }
    if let Some(max) = info.max_speed {
        out.set_max_speed(max);
    }
    for (k, v) in &info.additional_fields {
        out.additional_fields_mut().insert(k.as_str(), v.as_str());
    }
    out
}

fn device_list_to_proto(list: &DeviceList) -> ProtoDeviceList {
    let mut out = ProtoDeviceList::new();
    for entry in &list.entries {
        let p = device_info_to_proto(entry);
        out.entries_mut().push(p.as_view());
    }
    for err in &list.errors {
        let mut e = ProtoErrorLine::new();
        e.set_message(err.message.as_str());
        e.set_line_index(i32::try_from(err.line_index).unwrap_or(i32::MAX));
        e.set_raw_line_text(err.raw_line_text.as_str());
        out.errors_mut().push(e.as_view());
    }
    out
}
