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
    AdbConfig, AdbError, AdbSession, CancelHandle, DeviceAddress, DeviceConnectionType, DeviceInfo,
    DeviceInfoFormat, DeviceList, DeviceSelector, DeviceSelectorKind, DeviceState,
    ForwardSocketList, LocalHostChannelProvider, MdnsBackend, MdnsCheckResult, MdnsServiceList,
    MdnsServices, MdnsStatus, MdnsTrackServiceInfo, PairResult, ServerStatus, SocketSpec,
    UsbBackend, WaitForState, WaitForTransport,
};
use harness_rust_proto::{
    BoolResponse, DeviceConnectionType as ProtoDeviceConnectionType, DeviceInfo as ProtoDeviceInfo,
    DeviceInfoFormat as ProtoDeviceInfoFormat, DeviceList as ProtoDeviceList,
    DeviceSelector as ProtoDeviceSelector, DeviceState as ProtoDeviceState, DeviceStateResponse,
    EmptyResponse, ErrorKind, ErrorLine as ProtoErrorLine,
    ForwardSocketInfo as ProtoForwardSocketInfo, ForwardSocketList as ProtoForwardSocketList,
    HarnessError, HarnessEvent, HarnessRequest, Int32Response, MdnsBackend as ProtoMdnsBackend,
    MdnsCheckResult as ProtoMdnsCheckResult, MdnsPairingService as ProtoMdnsPairingService,
    MdnsServiceInfo as ProtoMdnsServiceInfo, MdnsServiceList as ProtoMdnsServiceList,
    MdnsServices as ProtoMdnsServices, MdnsStatus as ProtoMdnsStatus,
    MdnsTcpService as ProtoMdnsTcpService, MdnsTlsService as ProtoMdnsTlsService,
    MdnsTrackServiceInfo as ProtoMdnsTrackServiceInfo, OkResponse, OpenSessionResponse,
    OptionalStringResponse, PairResult as ProtoPairResult, ServerStatus as ProtoServerStatus,
    ServiceInstanceName as ProtoServiceInstanceName, SocketSpec as ProtoSocketSpec, StreamEnd,
    StreamItem, StringListResponse, StringResponse, UsbBackend as ProtoUsbBackend,
    WaitForState as ProtoWaitForState, WaitForTransport as ProtoWaitForTransport, device_selector,
    harness_request, socket_spec,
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

    fn emit_stream_item(&self, request_id: u64, item: StreamItem) {
        let mut ev = HarnessEvent::new();
        ev.set_request_id(request_id);
        ev.set_stream_item(item);
        self.emit(ev);
    }

    fn emit_stream_end(&self, request_id: u64) {
        let mut ev = HarnessEvent::new();
        ev.set_request_id(request_id);
        ev.set_stream_end(StreamEnd::new());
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
    let host = handle.session.host();

    // Streaming ops emit 0..N StreamItem events followed by StreamEnd or Error directly.
    match request.op() {
        harness_request::OpOneof::HostTrackDevices(req) => {
            let format = match proto_device_info_format(req.format()) {
                Ok(f) => f,
                Err(e) => {
                    state.emit_error(req_id, map_adb_error(&e));
                    return;
                }
            };
            let max_items = req.max_items_opt().filter(|&n| n > 0);
            match host.track_devices_with_cancel(format, cancel) {
                Ok(iter) => collect_stream(state, req_id, iter, max_items, |list| {
                    let mut item = StreamItem::new();
                    item.set_device_list(device_list_to_proto(&list));
                    item
                }),
                Err(err) => state.emit_error(req_id, map_adb_error(&err)),
            }
            return;
        }
        harness_request::OpOneof::HostTrackMdnsServices(req) => {
            let max_items = req.max_items_opt().filter(|&n| n > 0);
            match host.track_mdns_services_with_cancel(cancel) {
                Ok(iter) => collect_stream(state, req_id, iter, max_items, |mdns| {
                    let mut item = StreamItem::new();
                    item.set_mdns_services(mdns_services_to_proto(&mdns));
                    item
                }),
                Err(err) => state.emit_error(req_id, map_adb_error(&err)),
            }
            return;
        }
        _ => {}
    }

    let result: Result<OkResponse, AdbError> = match request.op() {
        harness_request::OpOneof::HostVersion(_) => host.version_with_cancel(&cancel).map(|v| {
            let mut r = Int32Response::new();
            r.set_value(v);
            let mut ok = OkResponse::new();
            ok.set_int32_value(r);
            ok
        }),
        harness_request::OpOneof::HostFeatures(_) => {
            host.host_features_with_cancel(&cancel).map(ok_string_list)
        }
        harness_request::OpOneof::HostServerStatus(_) => {
            host.server_status_with_cancel(&cancel).map(|s| {
                let mut ok = OkResponse::new();
                ok.set_server_status(server_status_to_proto(&s));
                ok
            })
        }
        harness_request::OpOneof::HostDevices(req) => proto_device_info_format(req.format())
            .and_then(|format| {
                host.devices_with_cancel(format, &cancel).map(|list| {
                    let mut ok = OkResponse::new();
                    ok.set_device_list(device_list_to_proto(&list));
                    ok
                })
            }),
        harness_request::OpOneof::HostKill(_) => {
            host.kill_with_cancel(&cancel).map(|()| ok_empty())
        }
        harness_request::OpOneof::HostMdnsCheck(_) => {
            host.mdns_check_with_cancel(&cancel).map(|res| {
                let mut ok = OkResponse::new();
                ok.set_mdns_check(mdns_check_to_proto(&res));
                ok
            })
        }
        harness_request::OpOneof::HostMdnsServices(_) => {
            host.mdns_services_with_cancel(&cancel).map(|list| {
                let mut ok = OkResponse::new();
                ok.set_mdns_service_list(mdns_service_list_to_proto(&list));
                ok
            })
        }
        harness_request::OpOneof::HostPair(req) => {
            let addr = DeviceAddress::new(proto_str(req.device_address()));
            let code = proto_str(req.pairing_code());
            host.pair_with_cancel(&addr, &code, &cancel).map(|res| {
                let mut ok = OkResponse::new();
                ok.set_pair_result(pair_result_to_proto(&res));
                ok
            })
        }
        harness_request::OpOneof::HostGetState(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                host.get_state_with_cancel(&sel, &cancel).map(|st| {
                    let mut r = DeviceStateResponse::new();
                    r.set_state(device_state_to_proto(st));
                    let mut ok = OkResponse::new();
                    ok.set_device_state(r);
                    ok
                })
            }),
        harness_request::OpOneof::HostGetSerialNo(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                host.get_serial_no_with_cancel(&sel, req.force_round_trip(), &cancel).map(ok_string)
            }),
        harness_request::OpOneof::HostGetDevPath(req) => proto_device_selector(req.device())
            .and_then(|sel| host.get_dev_path_with_cancel(&sel, &cancel).map(ok_string)),
        harness_request::OpOneof::HostDeviceFeatures(req) => proto_device_selector(req.device())
            .and_then(|sel| host.features_with_cancel(&sel, &cancel).map(ok_string_list)),
        harness_request::OpOneof::HostAvailableFeatures(req) => proto_device_selector(req.device())
            .and_then(|sel| host.available_features_with_cancel(&sel, &cancel).map(ok_string_list)),
        harness_request::OpOneof::HostHasAvailableFeature(req) => {
            let feature = proto_str(req.feature());
            proto_device_selector(req.device()).and_then(|sel| {
                host.has_available_feature_with_cancel(&sel, &feature, &cancel).map(ok_bool)
            })
        }
        harness_request::OpOneof::HostIsKnownDevice(req) => {
            let serial = proto_str(req.serial_number());
            host.is_known_device_with_cancel(&serial, &cancel).map(ok_bool)
        }
        harness_request::OpOneof::HostListForward(_) => {
            host.list_forward_with_cancel(&cancel).map(|list| {
                let mut ok = OkResponse::new();
                ok.set_forward_socket_list(forward_socket_list_to_proto(&list));
                ok
            })
        }
        harness_request::OpOneof::HostForward(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                let local = proto_socket_spec(req.local())?;
                let remote = proto_socket_spec(req.remote())?;
                host.forward_with_cancel(&sel, &local, &remote, req.rebind(), &cancel).map(|port| {
                    let mut r = OptionalStringResponse::new();
                    if let Some(p) = port {
                        r.set_value(p.as_str());
                    }
                    let mut ok = OkResponse::new();
                    ok.set_optional_string(r);
                    ok
                })
            })
        }
        harness_request::OpOneof::HostKillForward(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                let local = proto_socket_spec(req.local())?;
                host.kill_forward_with_cancel(&sel, &local, &cancel).map(|()| ok_empty())
            }),
        harness_request::OpOneof::HostKillForwardAll(req) => proto_device_selector(req.device())
            .and_then(|sel| host.kill_forward_all_with_cancel(&sel, &cancel).map(|()| ok_empty())),
        harness_request::OpOneof::HostConnect(req) => {
            let addr = DeviceAddress::new(proto_str(req.device_address()));
            host.connect_with_cancel(&addr, &cancel).map(|()| ok_empty())
        }
        harness_request::OpOneof::HostDisconnect(req) => {
            let addr = DeviceAddress::new(proto_str(req.device_address()));
            host.disconnect_with_cancel(&addr, &cancel).map(|()| ok_empty())
        }
        harness_request::OpOneof::HostWaitFor(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                let st = proto_wait_for_state(req.state())?;
                let tr = proto_wait_for_transport(req.transport())?;
                host.wait_for_with_cancel(&sel, st, tr, &cancel).map(|()| ok_empty())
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

fn collect_stream<T, I, F>(
    state: &HarnessState,
    request_id: u64,
    iter: I,
    max_items: Option<u32>,
    to_item: F,
) where
    I: Iterator<Item = Result<T, AdbError>>,
    F: Fn(T) -> StreamItem,
{
    let mut emitted = 0u32;
    for res in iter {
        match res {
            Ok(val) => {
                state.emit_stream_item(request_id, to_item(val));
                emitted += 1;
                if let Some(limit) = max_items
                    && emitted >= limit
                {
                    state.emit_stream_end(request_id);
                    return;
                }
            }
            Err(err) => {
                state.emit_error(request_id, map_adb_error(&err));
                return;
            }
        }
    }
    state.emit_stream_end(request_id);
}

fn proto_str(s: &protobuf::ProtoStr) -> String {
    String::from_utf8_lossy(s.as_bytes()).into_owned()
}

fn ok_empty() -> OkResponse {
    let mut ok = OkResponse::new();
    ok.set_empty(EmptyResponse::new());
    ok
}

fn ok_bool(val: bool) -> OkResponse {
    let mut r = BoolResponse::new();
    r.set_value(val);
    let mut ok = OkResponse::new();
    ok.set_bool_value(r);
    ok
}

fn ok_string(val: String) -> OkResponse {
    let mut r = StringResponse::new();
    r.set_value(val.as_str());
    let mut ok = OkResponse::new();
    ok.set_string_value(r);
    ok
}

fn ok_string_list(vals: Vec<String>) -> OkResponse {
    let mut r = StringListResponse::new();
    for v in vals {
        r.values_mut().push(v.as_str());
    }
    let mut ok = OkResponse::new();
    ok.set_string_list(r);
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

fn proto_device_info_format(fmt: ProtoDeviceInfoFormat) -> Result<DeviceInfoFormat, AdbError> {
    match fmt {
        ProtoDeviceInfoFormat::Short => Ok(DeviceInfoFormat::Short),
        ProtoDeviceInfoFormat::Long => Ok(DeviceInfoFormat::Long),
        ProtoDeviceInfoFormat::BinaryProto => Ok(DeviceInfoFormat::BinaryProto),
        other => Err(AdbError::InvalidArgument(format!("Unsupported DeviceInfoFormat: {other:?}"))),
    }
}

fn proto_device_selector(
    sel: protobuf::View<'_, ProtoDeviceSelector>,
) -> Result<DeviceSelector, AdbError> {
    let base = match sel.kind() {
        device_selector::KindOneof::SerialNumber(sn) => {
            DeviceSelector::from_serial_number(proto_str(sn))
        }
        device_selector::KindOneof::TransportId(id) => DeviceSelector::from_transport_id(id),
        device_selector::KindOneof::Usb(_) => DeviceSelector::usb(),
        device_selector::KindOneof::Local(_) => DeviceSelector::local(),
        device_selector::KindOneof::Any(_) => DeviceSelector::any(),
        _ => {
            return Err(AdbError::InvalidArgument("DeviceSelector.kind is not set".to_string()));
        }
    };
    Ok(if sel.with_transport_id() { base.with_transport_id() } else { base })
}

fn proto_socket_spec(spec: protobuf::View<'_, ProtoSocketSpec>) -> Result<SocketSpec, AdbError> {
    match spec.kind() {
        socket_spec::KindOneof::TcpPort(p) => Ok(SocketSpec::Tcp(p)),
        socket_spec::KindOneof::LocalPath(p) => Ok(SocketSpec::Local(proto_str(p))),
        socket_spec::KindOneof::LocalAbstract(n) => Ok(SocketSpec::LocalAbstract(proto_str(n))),
        socket_spec::KindOneof::LocalReserved(n) => Ok(SocketSpec::LocalReserved(proto_str(n))),
        socket_spec::KindOneof::LocalFilesystem(n) => Ok(SocketSpec::LocalFileSystem(proto_str(n))),
        socket_spec::KindOneof::JdwpPid(pid) => Ok(SocketSpec::Jdwp(pid)),
        socket_spec::KindOneof::Vsock(v) => Ok(SocketSpec::VSock { cid: v.cid(), port: v.port() }),
        socket_spec::KindOneof::AcceptFd(fd) => Ok(SocketSpec::AcceptFd(fd)),
        socket_spec::KindOneof::Service(s) => Ok(SocketSpec::Service(proto_str(s))),
        socket_spec::KindOneof::PassThrough(s) => Ok(SocketSpec::PassThrough(proto_str(s))),
        _ => Err(AdbError::InvalidArgument("SocketSpec.kind is not set".to_string())),
    }
}

fn proto_wait_for_state(st: ProtoWaitForState) -> Result<WaitForState, AdbError> {
    match st {
        ProtoWaitForState::Online => Ok(WaitForState::Online),
        ProtoWaitForState::Recovery => Ok(WaitForState::Recovery),
        ProtoWaitForState::Rescue => Ok(WaitForState::Rescue),
        ProtoWaitForState::Sideload => Ok(WaitForState::Sideload),
        ProtoWaitForState::Bootloader => Ok(WaitForState::Bootloader),
        ProtoWaitForState::Any => Ok(WaitForState::Any),
        ProtoWaitForState::Disconnect => Ok(WaitForState::Disconnect),
        other => Err(AdbError::InvalidArgument(format!("Unsupported WaitForState: {other:?}"))),
    }
}

fn proto_wait_for_transport(tr: ProtoWaitForTransport) -> Result<WaitForTransport, AdbError> {
    match tr {
        ProtoWaitForTransport::Usb => Ok(WaitForTransport::Usb),
        ProtoWaitForTransport::Local => Ok(WaitForTransport::Local),
        ProtoWaitForTransport::Any => Ok(WaitForTransport::Any),
        other => Err(AdbError::InvalidArgument(format!("Unsupported WaitForTransport: {other:?}"))),
    }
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
    out.set_with_transport_id(sel.response_contains_transport_id());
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

fn server_status_to_proto(s: &ServerStatus) -> ProtoServerStatus {
    let mut out = ProtoServerStatus::new();
    out.set_usb_backend(match s.usb_backend {
        UsbBackend::Unknown => ProtoUsbBackend::Unknown,
        UsbBackend::Libusb => ProtoUsbBackend::Libusb,
        UsbBackend::Native => ProtoUsbBackend::Native,
        UsbBackend::UsbDisabled => ProtoUsbBackend::UsbDisabled,
        UsbBackend::Libadbusb => ProtoUsbBackend::Libadbusb,
    });
    out.set_usb_backend_forced(s.usb_backend_forced);
    out.set_mdns_backend(match s.mdns_backend {
        MdnsBackend::Unknown => ProtoMdnsBackend::Unknown,
        MdnsBackend::Bonjour => ProtoMdnsBackend::Bonjour,
        MdnsBackend::Openscreen => ProtoMdnsBackend::Openscreen,
        MdnsBackend::Libadbmdns => ProtoMdnsBackend::Libadbmdns,
        MdnsBackend::MdnsDisabled => ProtoMdnsBackend::MdnsDisabled,
    });
    out.set_mdns_backend_forced(s.mdns_backend_forced);
    out.set_version(s.version.as_str());
    out.set_build(s.build.as_str());
    out.set_absolute_log_path(s.absolute_log_path.as_str());
    out.set_absolute_executable_path(s.absolute_executable_path.as_str());
    out.set_os(s.os.as_str());
    if let Some(ref tl) = s.trace_level {
        out.set_trace_level(tl.as_str());
    }
    if let Some(bm) = s.burst_mode {
        out.set_burst_mode(bm);
    }
    if let Some(me) = s.mdns_enabled {
        out.set_mdns_enabled(me);
    }
    if let Some(ref kp) = s.keystore_path {
        out.set_keystore_path(kp.as_str());
    }
    if let Some(ref khp) = s.known_hosts_path {
        out.set_known_hosts_path(khp.as_str());
    }
    out
}

fn mdns_check_to_proto(res: &MdnsCheckResult) -> ProtoMdnsCheckResult {
    let mut out = ProtoMdnsCheckResult::new();
    out.set_status(match res.status {
        MdnsStatus::Enabled => ProtoMdnsStatus::Enabled,
        MdnsStatus::Disabled => ProtoMdnsStatus::Disabled,
    });
    out.set_raw_text(res.raw_text.as_str());
    out
}

fn mdns_service_list_to_proto(list: &MdnsServiceList) -> ProtoMdnsServiceList {
    let mut out = ProtoMdnsServiceList::new();
    for entry in &list.entries {
        let mut p = ProtoMdnsServiceInfo::new();
        p.set_instance_name(entry.instance_name.as_str());
        p.set_service_name(entry.service_name.as_str());
        p.set_device_address(entry.device_address.as_str());
        out.entries_mut().push(p.as_view());
    }
    for err in &list.errors {
        let mut e = ProtoErrorLine::new();
        e.set_message(err.message.as_str());
        e.set_line_index(err.line_index as i32);
        e.set_raw_line_text(err.raw_line_text.as_str());
        out.errors_mut().push(e.as_view());
    }
    out
}

fn mdns_track_info_to_proto(info: &MdnsTrackServiceInfo) -> ProtoMdnsTrackServiceInfo {
    let mut name = ProtoServiceInstanceName::new();
    name.set_instance(info.service_instance_name.instance.as_str());
    name.set_service(info.service_instance_name.service.as_str());
    name.set_domain(info.service_instance_name.domain.as_str());

    let mut out = ProtoMdnsTrackServiceInfo::new();
    out.set_service_instance_name(name);
    out.set_ipv4(info.ipv4.as_str());
    for ip in &info.ipv6 {
        out.ipv6_mut().push(ip.as_str());
    }
    out.set_port(info.port);
    if let Some(ref v) = info.device_model {
        out.set_device_model(v.as_str());
    }
    if let Some(ref v) = info.build_version_sdk_full {
        out.set_build_version_sdk_full(v.as_str());
    }
    if let Some(ref v) = info.given_name {
        out.set_given_name(v.as_str());
    }
    if let Some(ref v) = info.serial {
        out.set_serial(v.as_str());
    }
    if let Some(ref v) = info.mdns_service_version {
        out.set_mdns_service_version(v.as_str());
    }
    if let Some(ref v) = info.hostname {
        out.set_hostname(v.as_str());
    }
    out
}

fn mdns_services_to_proto(mdns: &MdnsServices) -> ProtoMdnsServices {
    let mut out = ProtoMdnsServices::new();
    for tcp in &mdns.tcp_mdns_services {
        let mut p = ProtoMdnsTcpService::new();
        p.set_mdns_service(mdns_track_info_to_proto(&tcp.mdns_service));
        out.tcp_mdns_services_mut().push(p.as_view());
    }
    for tls in &mdns.tls_mdns_services {
        let mut p = ProtoMdnsTlsService::new();
        p.set_service(mdns_track_info_to_proto(&tls.service));
        p.set_known_device(tls.known_device);
        out.tls_mdns_services_mut().push(p.as_view());
    }
    for pair in &mdns.pairing_mdns_services {
        let mut p = ProtoMdnsPairingService::new();
        p.set_mdns_service(mdns_track_info_to_proto(&pair.mdns_service));
        out.pairing_mdns_services_mut().push(p.as_view());
    }
    out
}

fn pair_result_to_proto(res: &PairResult) -> ProtoPairResult {
    let mut out = ProtoPairResult::new();
    out.set_success(res.success);
    out.set_raw_text(res.raw_text.as_str());
    if let Some(ref addr) = res.device_address {
        out.set_device_address(addr.as_str());
    }
    if let Some(ref guid) = res.service_guid {
        out.set_service_guid(guid.as_str());
    }
    out
}

fn forward_socket_list_to_proto(list: &ForwardSocketList) -> ProtoForwardSocketList {
    let mut out = ProtoForwardSocketList::new();
    for entry in &list.entries {
        let mut p = ProtoForwardSocketInfo::new();
        p.set_device_serial(entry.device_serial.as_str());
        p.set_local(entry.local.to_query_string().as_str());
        p.set_remote(entry.remote.to_query_string().as_str());
        out.entries_mut().push(p.as_view());
    }
    for err in &list.errors {
        let mut e = ProtoErrorLine::new();
        e.set_message(err.message.as_str());
        e.set_line_index(err.line_index as i32);
        e.set_raw_line_text(err.raw_line_text.as_str());
        out.errors_mut().push(e.as_view());
    }
    out
}
