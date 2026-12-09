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

use std::collections::{BTreeMap, HashMap};
use std::fs::File;
use std::io::{self, BufReader, BufWriter, Cursor, Read, Write};
use std::path::Path;
use std::sync::atomic::{AtomicU16, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

use adblib::{
    AdbConfig, AdbDeviceSyncServices, AdbError, AdbSession, AmCapabilitiesResult, AppProcessEntry,
    BytesShellCollector, BytesShellV2Collector, CancelHandle, ConnectedDevice, ConnectedDeviceList,
    DeviceAddress, DeviceConnectionType, DeviceInfo, DeviceInfoFormat, DeviceList, DeviceProperty,
    DeviceSelector, DeviceSelectorKind, DeviceState, DirectoryEntry, DirectoryEntryV2, FileStat,
    FileStatV2, ForwardSocketList, LegacyExecParams, ListOptions, ListV2Options,
    LocalHostChannelProvider, MdnsBackend, MdnsCheckResult, MdnsServiceList, MdnsServices,
    MdnsStatus, MdnsTrackServiceInfo, PairResult, RemoteFileMode, ReverseSocketList, RootResult,
    SYNC_DATA_MAX, SendV2Compression, SendV2Options, ServerStatus, ShellLineEvent, ShellOptions,
    ShellOutput, ShellProtocol, ShellTerminalType, ShellV2ExecParams, SocketSpec, StatV2Options,
    StateFlowStatus, StateFlowStatusKind, SyncFileTime, SyncProgress, TrackedDeviceList,
    UsbBackend, WaitForState, WaitForTransport, is_command_not_supported_output,
};
use harness_rust_proto::{
    AbbProtocolChoice, AmCapabilitiesResult as ProtoAmCapabilitiesResult,
    AmVmInfo as ProtoAmVmInfo, AppProcessEntry as ProtoAppProcessEntry,
    AppProcessList as ProtoAppProcessList, BoolResponse, BytesResponse, ConnectedDeviceAmOp,
    ConnectedDeviceHandleResponse, ConnectedDevicePmOp, ConnectedDevicePropertiesOp,
    ConnectedDeviceReverseForwardOp, ConnectedDeviceStateResponse,
    DeviceConnectionType as ProtoDeviceConnectionType, DeviceInfo as ProtoDeviceInfo,
    DeviceInfoFormat as ProtoDeviceInfoFormat, DeviceList as ProtoDeviceList,
    DeviceProperty as ProtoDeviceProperty, DevicePropertyList as ProtoDevicePropertyList,
    DeviceSelector as ProtoDeviceSelector, DeviceState as ProtoDeviceState, DeviceStateResponse,
    DirectoryEntry as ProtoDirectoryEntry, DirectoryEntryList as ProtoDirectoryEntryList,
    DirectoryEntryV2 as ProtoDirectoryEntryV2, DirectoryEntryV2List as ProtoDirectoryEntryV2List,
    EmptyResponse, ErrorKind, ErrorLine as ProtoErrorLine, FileStat as ProtoFileStat,
    FileStatV2 as ProtoFileStatV2, ForwardSocketInfo as ProtoForwardSocketInfo,
    ForwardSocketList as ProtoForwardSocketList, HarnessError, HarnessEvent, HarnessRequest,
    Int32Response, MdnsBackend as ProtoMdnsBackend, MdnsCheckResult as ProtoMdnsCheckResult,
    MdnsPairingService as ProtoMdnsPairingService, MdnsServiceInfo as ProtoMdnsServiceInfo,
    MdnsServiceList as ProtoMdnsServiceList, MdnsServices as ProtoMdnsServices,
    MdnsStatus as ProtoMdnsStatus, MdnsTcpService as ProtoMdnsTcpService,
    MdnsTlsService as ProtoMdnsTlsService, MdnsTrackServiceInfo as ProtoMdnsTrackServiceInfo,
    OkResponse, OpenSessionResponse, OptionalStringResponse, PairResult as ProtoPairResult,
    ReverseSocketInfo as ProtoReverseSocketInfo, ReverseSocketList as ProtoReverseSocketList,
    RootResult as ProtoRootResult, SendV2Compression as ProtoSendV2Compression,
    ServerStatus as ProtoServerStatus, ServiceInstanceName as ProtoServiceInstanceName,
    ShellCommandResult as ProtoShellCommandResult, ShellLineEvent as ProtoShellLineEvent,
    ShellOptions as ProtoShellOptions, ShellOutput as ProtoShellOutput, ShellProtocolChoice,
    ShellTerminalType as ProtoShellTerminalType, SocketSpec as ProtoSocketSpec,
    StateFlowStatusKind as ProtoStateFlowStatusKind, StreamEnd, StreamItem, StringListResponse,
    StringMapResponse, StringResponse, SyncHandleResponse, SyncProgressSummary, SyncRecvResult,
    SyncStatResult, SyncTransferResult, TrackedDeviceListSnapshot, TrackerSnapshot,
    UsbBackend as ProtoUsbBackend, WaitForState as ProtoWaitForState,
    WaitForTransport as ProtoWaitForTransport, device_selector, harness_request, socket_spec,
};
use protobuf::prelude::*;

const MAX_FRAME_LEN: usize = 128 * 1024 * 1024;

type SyncSessionEntry = (CancelHandle, Arc<Mutex<AdbDeviceSyncServices>>);

struct SessionHandle {
    session: AdbSession,
    port: Arc<AtomicU16>,
    next_device_handle_id: AtomicU64,
    connected_devices: Mutex<HashMap<u64, ConnectedDevice>>,
    next_sync_handle_id: AtomicU64,
    sync_sessions: Mutex<HashMap<u64, SyncSessionEntry>>,
}

impl SessionHandle {
    fn require_connected_device(&self, handle_id: u64) -> Result<ConnectedDevice, AdbError> {
        self.connected_devices
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .get(&handle_id)
            .cloned()
            .ok_or_else(|| {
                AdbError::InvalidArgument(format!(
                    "Unknown connected device handle_id: {handle_id}"
                ))
            })
    }

    fn require_sync_session(
        &self,
        sync_handle_id: u64,
    ) -> Result<Arc<Mutex<AdbDeviceSyncServices>>, AdbError> {
        self.sync_sessions
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .get(&sync_handle_id)
            .map(|(_, s)| Arc::clone(s))
            .ok_or_else(|| {
                AdbError::InvalidArgument(format!("Unknown sync_handle_id: {sync_handle_id}"))
            })
    }

    fn remove_sync_session(
        &self,
        sync_handle_id: u64,
    ) -> Result<Arc<Mutex<AdbDeviceSyncServices>>, AdbError> {
        self.sync_sessions
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .remove(&sync_handle_id)
            .map(|(_, s)| s)
            .ok_or_else(|| {
                AdbError::InvalidArgument(format!("Unknown sync_handle_id: {sync_handle_id}"))
            })
    }

    fn close_all_sync_sessions(&self) {
        let sessions: Vec<(CancelHandle, Arc<Mutex<AdbDeviceSyncServices>>)> = {
            let mut guard = self.sync_sessions.lock().unwrap_or_else(|p| p.into_inner());
            guard.drain().map(|(_, entry)| entry).collect()
        };
        // Cancel every sync session before locking its mutex so blocked I/O cannot deadlock dispatch.
        for (c, _) in &sessions {
            c.cancel();
        }
        for (_, s) in sessions {
            s.lock().unwrap_or_else(|p| p.into_inner()).close();
        }
    }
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
            s.close_all_sync_sessions();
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
            state.sessions.lock().unwrap_or_else(|poisoned| poisoned.into_inner()).insert(
                new_id,
                Arc::new(SessionHandle {
                    session,
                    port,
                    next_device_handle_id: AtomicU64::new(1),
                    connected_devices: Mutex::new(HashMap::new()),
                    next_sync_handle_id: AtomicU64::new(1),
                    sync_sessions: Mutex::new(HashMap::new()),
                }),
            );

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
                h.close_all_sync_sessions();
                h.session.close();
            }
            if !keep_handle {
                let to_cancel: Vec<CancelHandle> = {
                    let cancels = state
                        .active_cancels
                        .lock()
                        .unwrap_or_else(|poisoned| poisoned.into_inner());
                    cancels
                        .values()
                        .filter(|(sid, _)| *sid == session_id)
                        .map(|(_, c)| c.clone())
                        .collect()
                };
                for c in to_cancel {
                    c.cancel();
                }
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
    let device = handle.session.device();
    let am = handle.session.activity_manager();
    let pm = handle.session.package_manager();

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
        harness_request::OpOneof::DeviceShellStream(req) => {
            let sel = match proto_device_selector(req.device()) {
                Ok(s) => s,
                Err(e) => {
                    state.emit_error(req_id, map_adb_error(&e));
                    return;
                }
            };
            let mut cmd = device.shell_command(&sel, proto_str(req.command())).with_cancel(cancel);
            if req.buffer_size() > 0 {
                cmd = cmd.with_buffer_size(req.buffer_size() as usize);
            }
            cmd = match req.force_protocol() {
                ShellProtocolChoice::ShellV2 => cmd.force_shell_v2(),
                ShellProtocolChoice::Exec => cmd.force_legacy_exec(),
                ShellProtocolChoice::Shell => cmd.force_legacy_shell(),
                _ => cmd,
            };
            let max_items = req.max_items_opt().filter(|&n| n > 0);
            match cmd.execute_lines() {
                Ok(iter) => collect_stream(state, req_id, iter, max_items, |ev| {
                    let mut item = StreamItem::new();
                    item.set_shell_line(shell_line_event_to_proto(&ev));
                    item
                }),
                Err(err) => state.emit_error(req_id, map_adb_error(&err)),
            }
            return;
        }
        harness_request::OpOneof::DeviceTrackApp(req) => {
            let sel = match proto_device_selector(req.device()) {
                Ok(s) => s,
                Err(e) => {
                    state.emit_error(req_id, map_adb_error(&e));
                    return;
                }
            };
            let max_items = req.max_items_opt().filter(|&n| n > 0);
            match device.track_app_with_cancel(&sel, cancel) {
                Ok(iter) => collect_stream(state, req_id, iter, max_items, |entries| {
                    let mut item = StreamItem::new();
                    item.set_app_process_list(app_process_list_to_proto(&entries));
                    item
                }),
                Err(err) => state.emit_error(req_id, map_adb_error(&err)),
            }
            return;
        }
        harness_request::OpOneof::TrackerSubscribe(req) => {
            let max_items = req.max_items_opt().filter(|&n| n > 0);
            match handle
                .session
                .connected_devices_tracker()
                .map(|t| t.subscribe_with_cancel(cancel))
            {
                Ok(iter) => collect_stream(state, req_id, iter, max_items, |list| {
                    let mut item = StreamItem::new();
                    item.set_tracker_snapshot(tracker_snapshot_to_proto(&list));
                    item
                }),
                Err(err) => state.emit_error(req_id, map_adb_error(&err)),
            }
            return;
        }
        harness_request::OpOneof::SessionTrackDevices(req) => {
            let max_items = req.max_items_opt().filter(|&n| n > 0);
            let iter_res = if req.retry_delay_ms() > 0 {
                handle.session.track_devices_with_retry_delay_and_cancel(
                    Duration::from_millis(req.retry_delay_ms()),
                    cancel,
                )
            } else {
                handle.session.track_devices_with_cancel(cancel)
            };
            match iter_res {
                Ok(iter) => collect_stream(state, req_id, iter, max_items, |tracked| {
                    let mut item = StreamItem::new();
                    item.set_tracked_device_list(tracked_device_list_to_proto(&tracked));
                    item
                }),
                Err(err) => state.emit_error(req_id, map_adb_error(&err)),
            }
            return;
        }
        harness_request::OpOneof::SessionTrackDeviceInfo(req) => {
            let sel = match proto_device_selector(req.device()) {
                Ok(s) => s,
                Err(e) => {
                    state.emit_error(req_id, map_adb_error(&e));
                    return;
                }
            };
            let max_items = req.max_items_opt().filter(|&n| n > 0);
            match handle.session.track_device_info_with_cancel(&sel, cancel) {
                Ok(iter) => collect_stream(state, req_id, iter, max_items, |info| {
                    let mut item = StreamItem::new();
                    item.set_device_info(device_info_to_proto(&info));
                    item
                }),
                Err(err) => state.emit_error(req_id, map_adb_error(&err)),
            }
            return;
        }
        harness_request::OpOneof::ConnectedDeviceInfoStream(req) => {
            let dev = match handle.require_connected_device(req.handle_id()) {
                Ok(d) => d,
                Err(e) => {
                    state.emit_error(req_id, map_adb_error(&e));
                    return;
                }
            };
            let max_items = req.max_items_opt().filter(|&n| n > 0);
            let iter = dev.subscribe_device_info_with_cancel(cancel);
            collect_stream(state, req_id, iter, max_items, |info| {
                let mut item = StreamItem::new();
                item.set_device_info(device_info_to_proto(&info));
                item
            });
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
        harness_request::OpOneof::DeviceShell(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                let mut collector = BytesShellCollector::new();
                let params = LegacyExecParams {
                    shell_options: if req.has_shell_options() {
                        Some(proto_shell_options(req.shell_options()))
                    } else {
                        None
                    },
                    stdin: req
                        .stdin_opt()
                        .map(|b| Box::new(Cursor::new(b.to_vec())) as Box<dyn Read + Send>),
                    command_timeout: (req.command_timeout_ms() > 0)
                        .then(|| Duration::from_millis(req.command_timeout_ms())),
                    command_output_timeout: None,
                    buffer_size: (req.buffer_size() > 0).then(|| req.buffer_size() as usize),
                    shutdown_output: req.shutdown_output_opt().unwrap_or(true),
                    strip_cr_lf: req.strip_cr_lf(),
                };
                device.shell_with_cancel(
                    &sel,
                    &proto_str(req.command()),
                    &mut collector,
                    params,
                    &cancel,
                )?;
                Ok(ok_bytes(&collector.into_bytes()))
            })
        }
        harness_request::OpOneof::DeviceExec(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                let mut collector = BytesShellCollector::new();
                let params = LegacyExecParams {
                    shell_options: None,
                    stdin: req
                        .stdin_opt()
                        .map(|b| Box::new(Cursor::new(b.to_vec())) as Box<dyn Read + Send>),
                    command_timeout: (req.command_timeout_ms() > 0)
                        .then(|| Duration::from_millis(req.command_timeout_ms())),
                    command_output_timeout: None,
                    buffer_size: (req.buffer_size() > 0).then(|| req.buffer_size() as usize),
                    shutdown_output: req.shutdown_output_opt().unwrap_or(true),
                    strip_cr_lf: false,
                };
                device.exec_with_cancel(
                    &sel,
                    &proto_str(req.command()),
                    &mut collector,
                    params,
                    &cancel,
                )?;
                Ok(ok_bytes(&collector.into_bytes()))
            })
        }
        harness_request::OpOneof::DeviceRawExec(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                let mut channel =
                    device.raw_exec_with_cancel(&sel, &proto_str(req.command()), &cancel)?;
                if let Some(stdin) = req.stdin_opt() {
                    let mut write_chan = channel.try_clone()?;
                    let stdin_vec = stdin.to_vec();
                    let read_res = thread::scope(|scope| {
                        let writer = scope.spawn(move || -> adblib::Result<()> {
                            write_chan.write_all_adb(&stdin_vec)?;
                            let _ = write_chan.shutdown_write();
                            Ok(())
                        });
                        let bytes = channel.read_to_end_adb();
                        if bytes.is_err() {
                            let _ = channel.shutdown_both();
                        }
                        let write_res = writer.join().unwrap_or_else(|_| {
                            Err(AdbError::Protocol(
                                "DeviceRawExec stdin writer panicked".to_string(),
                            ))
                        });
                        match bytes {
                            Ok(b) => match write_res {
                                Ok(()) => Ok(b),
                                Err(AdbError::Io(ref io_err))
                                    if matches!(
                                        io_err.kind(),
                                        io::ErrorKind::BrokenPipe
                                            | io::ErrorKind::ConnectionReset
                                            | io::ErrorKind::ConnectionAborted
                                    ) =>
                                {
                                    Ok(b)
                                }
                                Err(e) => Err(e),
                            },
                            Err(e) => Err(e),
                        }
                    })?;
                    Ok(ok_bytes(&read_res))
                } else {
                    let bytes = channel.read_to_end_adb()?;
                    Ok(ok_bytes(&bytes))
                }
            }),
        harness_request::OpOneof::DeviceShellV2(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                let mut collector = BytesShellV2Collector::new();
                let params = ShellV2ExecParams {
                    shell_options: if req.has_shell_options() {
                        Some(proto_shell_options(req.shell_options()))
                    } else {
                        None
                    },
                    stdin: req
                        .stdin_opt()
                        .map(|b| Box::new(Cursor::new(b.to_vec())) as Box<dyn Read + Send>),
                    command_timeout: (req.command_timeout_ms() > 0)
                        .then(|| Duration::from_millis(req.command_timeout_ms())),
                    command_output_timeout: None,
                    buffer_size: (req.buffer_size() > 0).then(|| req.buffer_size() as usize),
                };
                device.shell_v2_with_cancel(
                    &sel,
                    &proto_str(req.command()),
                    &mut collector,
                    params,
                    &cancel,
                )?;
                let mut ok = OkResponse::new();
                ok.set_shell_output(shell_output_to_proto(&collector.into_output()));
                Ok(ok)
            }),
        harness_request::OpOneof::DeviceShellCommand(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                let mut cmd = device
                    .shell_command(&sel, proto_str(req.command()))
                    .with_cancel(cancel.clone());
                if let Some(stdin) = req.stdin_opt() {
                    cmd = cmd.with_stdin_bytes(stdin.to_vec());
                }
                if req.command_timeout_ms() > 0 {
                    cmd = cmd.with_command_timeout(Duration::from_millis(req.command_timeout_ms()));
                }
                if req.command_output_timeout_ms() > 0 {
                    cmd = cmd.with_command_output_timeout(Duration::from_millis(
                        req.command_output_timeout_ms(),
                    ));
                }
                if req.buffer_size() > 0 {
                    cmd = cmd.with_buffer_size(req.buffer_size() as usize);
                }
                if let Some(v) = req.allow_shell_v2_opt() {
                    cmd = cmd.allow_shell_v2(v);
                }
                if let Some(v) = req.allow_legacy_exec_opt() {
                    cmd = cmd.allow_legacy_exec(v);
                }
                if let Some(v) = req.allow_legacy_shell_opt() {
                    cmd = cmd.allow_legacy_shell(v);
                }
                cmd = match req.force_protocol() {
                    ShellProtocolChoice::ShellV2 => cmd.force_shell_v2(),
                    ShellProtocolChoice::Exec => cmd.force_legacy_exec(),
                    ShellProtocolChoice::Shell => cmd.force_legacy_shell(),
                    _ => cmd,
                };
                if let Some(v) = req.shutdown_output_for_legacy_shell_opt() {
                    cmd = cmd.shutdown_output_for_legacy_shell(v);
                }
                if let Some(v) = req.allow_strip_cr_lf_for_legacy_shell_opt() {
                    cmd = cmd.allow_strip_cr_lf_for_legacy_shell(v);
                }
                if req.has_shell_options() {
                    cmd = cmd.with_shell_options(proto_shell_options(req.shell_options()));
                }

                let mut res = ProtoShellCommandResult::new();
                if req.collect_lines() {
                    let iter = cmd.execute_lines()?;
                    res.set_selected_protocol(shell_protocol_to_proto(iter.selected_protocol()));
                    for ev in iter {
                        let ev = ev?;
                        let p = shell_line_event_to_proto(&ev);
                        res.lines_mut().push(p.as_view());
                    }
                } else if req.legacy_collector() {
                    let mut collector = BytesShellCollector::new();
                    let protocol = cmd.execute_with_legacy_collector(&mut collector)?;
                    res.set_selected_protocol(shell_protocol_to_proto(protocol));
                    res.set_stdout(collector.into_bytes());
                    res.set_exit_code(0);
                } else {
                    let (output, protocol) = cmd.execute_bytes()?;
                    res.set_selected_protocol(shell_protocol_to_proto(protocol));
                    res.set_stdout(output.stdout);
                    res.set_stderr(output.stderr);
                    res.set_exit_code(output.exit_code);
                }
                let mut ok = OkResponse::new();
                ok.set_shell_command_result(res);
                Ok(ok)
            }),
        harness_request::OpOneof::DeviceAbbExec(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                let args: Vec<String> = req.args().iter().map(proto_str).collect();
                let mut collector = BytesShellCollector::new();
                let params = LegacyExecParams {
                    shell_options: None,
                    stdin: req
                        .stdin_opt()
                        .map(|b| Box::new(Cursor::new(b.to_vec())) as Box<dyn Read + Send>),
                    command_timeout: (req.command_timeout_ms() > 0)
                        .then(|| Duration::from_millis(req.command_timeout_ms())),
                    command_output_timeout: None,
                    buffer_size: (req.buffer_size() > 0).then(|| req.buffer_size() as usize),
                    shutdown_output: req.shutdown_output_opt().unwrap_or(true),
                    strip_cr_lf: false,
                };
                device.abb_exec_with_cancel(&sel, &args, &mut collector, params, &cancel)?;
                Ok(ok_bytes(&collector.into_bytes()))
            }),
        harness_request::OpOneof::DeviceAbb(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                let args: Vec<String> = req.args().iter().map(proto_str).collect();
                let mut collector = BytesShellV2Collector::new();
                let params = ShellV2ExecParams {
                    shell_options: None,
                    stdin: req
                        .stdin_opt()
                        .map(|b| Box::new(Cursor::new(b.to_vec())) as Box<dyn Read + Send>),
                    command_timeout: (req.command_timeout_ms() > 0)
                        .then(|| Duration::from_millis(req.command_timeout_ms())),
                    command_output_timeout: None,
                    buffer_size: (req.buffer_size() > 0).then(|| req.buffer_size() as usize),
                };
                device.abb_with_cancel(&sel, &args, &mut collector, params, &cancel)?;
                let mut ok = OkResponse::new();
                ok.set_shell_output(shell_output_to_proto(&collector.into_output()));
                Ok(ok)
            })
        }
        harness_request::OpOneof::DeviceAbbCommand(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                let args: Vec<String> = req.args().iter().map(proto_str).collect();
                let mut cmd = device.abb_command(&sel, args).with_cancel(cancel.clone());
                if let Some(stdin) = req.stdin_opt() {
                    cmd = cmd.with_stdin_bytes(stdin.to_vec());
                }
                if req.command_timeout_ms() > 0 {
                    cmd = cmd.with_command_timeout(Duration::from_millis(req.command_timeout_ms()));
                }
                if req.command_output_timeout_ms() > 0 {
                    cmd = cmd.with_command_output_timeout(Duration::from_millis(
                        req.command_output_timeout_ms(),
                    ));
                }
                if req.buffer_size() > 0 {
                    cmd = cmd.with_buffer_size(req.buffer_size() as usize);
                }
                if let Some(v) = req.allow_shell_v2_protocol_opt() {
                    cmd = cmd.allow_shell_v2_protocol(v);
                }
                if let Some(v) = req.allow_exec_protocol_opt() {
                    cmd = cmd.allow_exec_protocol(v);
                }
                cmd = match req.force_protocol() {
                    AbbProtocolChoice::Abb => cmd.force_shell_v2_protocol(),
                    AbbProtocolChoice::AbbExec => cmd.force_exec_protocol(),
                    _ => cmd,
                };
                if let Some(v) = req.shutdown_output_for_exec_protocol_opt() {
                    cmd = cmd.shutdown_output_for_exec_protocol(v);
                }

                let output = if req.legacy_collector() {
                    let mut collector = BytesShellCollector::new();
                    cmd.execute_with_legacy_collector(&mut collector)?;
                    ShellOutput { stdout: collector.into_bytes(), stderr: Vec::new(), exit_code: 0 }
                } else {
                    let (out, _) = cmd.execute_bytes()?;
                    out
                };
                let mut ok = OkResponse::new();
                ok.set_shell_output(shell_output_to_proto(&output));
                Ok(ok)
            }),
        harness_request::OpOneof::DeviceReverseForward(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                let remote = proto_socket_spec(req.remote())?;
                let local = proto_socket_spec(req.local())?;
                device
                    .reverse_forward_with_cancel(&sel, &remote, &local, req.rebind(), &cancel)
                    .map(|port| {
                        let mut r = OptionalStringResponse::new();
                        if let Some(p) = port {
                            r.set_value(p.as_str());
                        }
                        let mut ok = OkResponse::new();
                        ok.set_optional_string(r);
                        ok
                    })
            }),
        harness_request::OpOneof::DeviceReverseKillForward(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                let remote = proto_socket_spec(req.remote())?;
                device.reverse_kill_forward_with_cancel(&sel, &remote, &cancel).map(|()| ok_empty())
            })
        }
        harness_request::OpOneof::DeviceReverseKillForwardAll(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                device.reverse_kill_forward_all_with_cancel(&sel, &cancel).map(|()| ok_empty())
            })
        }
        harness_request::OpOneof::DeviceReverseListForward(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                device.reverse_list_forward_with_cancel(&sel, &cancel).map(|list| {
                    let mut ok = OkResponse::new();
                    ok.set_reverse_socket_list(reverse_socket_list_to_proto(&list));
                    ok
                })
            })
        }
        harness_request::OpOneof::DeviceRoot(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                device.root_with_cancel(&sel, &cancel).map(|res| {
                    let mut ok = OkResponse::new();
                    ok.set_root_result(root_result_to_proto(&res));
                    ok
                })
            })
        }
        harness_request::OpOneof::DeviceUnRoot(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                device.unroot_with_cancel(&sel, &cancel).map(|res| {
                    let mut ok = OkResponse::new();
                    ok.set_root_result(root_result_to_proto(&res));
                    ok
                })
            }),
        harness_request::OpOneof::DeviceRootAndWait(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                device.root_and_wait_with_cancel(&sel, &cancel).map(|res| {
                    let mut ok = OkResponse::new();
                    ok.set_root_result(root_result_to_proto(&res));
                    ok
                })
            }),
        harness_request::OpOneof::DeviceUnRootAndWait(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                device.unroot_and_wait_with_cancel(&sel, &cancel).map(|res| {
                    let mut ok = OkResponse::new();
                    ok.set_root_result(root_result_to_proto(&res));
                    ok
                })
            }),
        harness_request::OpOneof::DevicePropertiesAll(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                device.device_properties(&sel).all_with_cancel(&cancel).map(|props| {
                    let mut ok = OkResponse::new();
                    ok.set_device_property_list(device_property_list_to_proto(&props));
                    ok
                })
            }),
        harness_request::OpOneof::DevicePropertiesAllReadonly(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                device.device_properties(&sel).all_readonly_with_cancel(&cancel).map(ok_string_map)
            })
        }
        harness_request::OpOneof::DevicePropertiesApi(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                let default_val = req.default_value_opt().unwrap_or(1);
                device.device_properties(&sel).api_with_cancel(default_val, &cancel).map(|api| {
                    let mut r = Int32Response::new();
                    r.set_value(api);
                    let mut ok = OkResponse::new();
                    ok.set_int32_value(r);
                    ok
                })
            }),
        harness_request::OpOneof::AmForceStop(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                am.force_stop_with_cancel(&sel, &proto_str(req.package_name()), &cancel)
                    .map(|()| ok_empty())
            })
        }
        harness_request::OpOneof::AmCrash(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                am.crash_with_cancel(&sel, &proto_str(req.package_name()), &cancel)
                    .map(|()| ok_empty())
            })
        }
        harness_request::OpOneof::AmGc(req) => proto_device_selector(req.device())
            .and_then(|sel| am.gc_with_cancel(&sel, req.pid(), &cancel).map(|()| ok_empty())),
        harness_request::OpOneof::AmCapabilities(req) => proto_device_selector(req.device())
            .and_then(|sel| {
                am.capabilities_with_cancel(&sel, &cancel).map(|res| {
                    let mut ok = OkResponse::new();
                    ok.set_am_capabilities(am_capabilities_to_proto(&res));
                    ok
                })
            }),
        harness_request::OpOneof::PmUninstall(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                pm.uninstall_with_cancel(&sel, &proto_str(req.package_name()), &cancel)
                    .map(|()| ok_empty())
            })
        }
        harness_request::OpOneof::PmClear(req) => {
            proto_device_selector(req.device()).and_then(|sel| {
                pm.clear_with_cancel(&sel, &proto_str(req.package_name()), &cancel)
                    .map(|()| ok_empty())
            })
        }
        harness_request::OpOneof::TrackerDevices(_) => {
            handle.session.connected_devices_tracker().map(|t| {
                let snap = t.snapshot();
                let mut ok = OkResponse::new();
                ok.set_tracker_snapshot(tracker_snapshot_to_proto(&snap));
                ok
            })
        }
        harness_request::OpOneof::TrackerWaitForDevice(req) => {
            handle.session.connected_devices_tracker().and_then(|t| {
                let dev =
                    t.wait_for_device_with_cancel(&proto_str(req.serial_number()), None, &cancel)?;
                let info = dev.device_info();
                let handle_id = handle.next_device_handle_id.fetch_add(1, Ordering::Relaxed);
                handle
                    .connected_devices
                    .lock()
                    .unwrap_or_else(|p| p.into_inner())
                    .insert(handle_id, dev);
                let mut resp = ConnectedDeviceHandleResponse::new();
                resp.set_handle_id(handle_id);
                resp.set_device_info(device_info_to_proto(&info));
                let mut ok = OkResponse::new();
                ok.set_connected_device_handle(resp);
                Ok(ok)
            })
        }
        harness_request::OpOneof::ConnectedDeviceInfo(req) => {
            handle.require_connected_device(req.handle_id()).map(|dev| {
                let mut resp = ConnectedDeviceStateResponse::new();
                resp.set_device_info(device_info_to_proto(&dev.device_info()));
                resp.set_is_online(dev.is_online());
                let mut ok = OkResponse::new();
                ok.set_connected_device_state(resp);
                ok
            })
        }
        harness_request::OpOneof::ConnectedDeviceWaitUntilState(req) => {
            handle.require_connected_device(req.handle_id()).and_then(|dev| {
                let target = proto_device_state(req.target_state())?;
                dev.wait_until_state_with_cancel(target, None, &cancel).map(|()| ok_empty())
            })
        }
        harness_request::OpOneof::ConnectedDeviceIsRoot(req) => handle
            .require_connected_device(req.handle_id())
            .and_then(|dev| dev.is_root_with_cancel(&cancel).map(ok_bool)),
        harness_request::OpOneof::ConnectedDeviceAvailableFeatures(req) => {
            handle.require_connected_device(req.handle_id()).and_then(|dev| {
                if let Some(feat) = req.check_feature_opt() {
                    dev.has_available_feature_with_cancel(&proto_str(feat), &cancel).map(ok_bool)
                } else {
                    dev.available_features_with_cancel(&cancel).map(ok_string_list)
                }
            })
        }
        harness_request::OpOneof::ConnectedDeviceProperties(req) => {
            handle.require_connected_device(req.handle_id()).and_then(|dev| match req.op() {
                ConnectedDevicePropertiesOp::All => {
                    dev.device_properties().all_with_cancel(&cancel).map(|props| {
                        let mut ok = OkResponse::new();
                        ok.set_device_property_list(device_property_list_to_proto(&props));
                        ok
                    })
                }
                ConnectedDevicePropertiesOp::AllReadonly => {
                    dev.device_properties().all_readonly_with_cancel(&cancel).map(ok_string_map)
                }
                ConnectedDevicePropertiesOp::Api => {
                    let def = req.default_api_opt().unwrap_or(1);
                    dev.device_properties().api_with_cancel(def, &cancel).map(|api| {
                        let mut r = Int32Response::new();
                        r.set_value(api);
                        let mut ok = OkResponse::new();
                        ok.set_int32_value(r);
                        ok
                    })
                }
                other => Err(AdbError::InvalidArgument(format!(
                    "Unsupported ConnectedDevicePropertiesOp: {other:?}"
                ))),
            })
        }
        harness_request::OpOneof::ConnectedDeviceShellText(req) => {
            handle.require_connected_device(req.handle_id()).and_then(|dev| {
                let stdin = req.stdin_opt().map(|b| b.to_vec());
                let timeout = (req.command_timeout_ms() > 0)
                    .then(|| Duration::from_millis(req.command_timeout_ms()));
                let out = dev.shell().execute_as_text_with_options(
                    &proto_str(req.command()),
                    stdin,
                    timeout,
                    None,
                    &cancel,
                )?;
                let mut p = ProtoShellOutput::new();
                p.set_stdout(out.stdout.as_bytes());
                p.set_stderr(out.stderr.as_bytes());
                p.set_exit_code(out.exit_code);
                let mut ok = OkResponse::new();
                ok.set_shell_output(p);
                Ok(ok)
            })
        }
        harness_request::OpOneof::ConnectedDeviceReverseForward(req) => {
            handle.require_connected_device(req.handle_id()).and_then(|dev| match req.op() {
                ConnectedDeviceReverseForwardOp::Add => {
                    let remote = proto_socket_spec(req.remote())?;
                    let local = proto_socket_spec(req.local())?;
                    dev.reverse_forward()
                        .add_with_cancel(&remote, &local, req.rebind(), &cancel)
                        .map(|port| {
                            let mut r = OptionalStringResponse::new();
                            if let Some(p) = port {
                                r.set_value(p.as_str());
                            }
                            let mut ok = OkResponse::new();
                            ok.set_optional_string(r);
                            ok
                        })
                }
                ConnectedDeviceReverseForwardOp::Kill => {
                    let remote = proto_socket_spec(req.remote())?;
                    dev.reverse_forward().kill_with_cancel(&remote, &cancel).map(|()| ok_empty())
                }
                ConnectedDeviceReverseForwardOp::KillAll => {
                    dev.reverse_forward().kill_all_with_cancel(&cancel).map(|()| ok_empty())
                }
                ConnectedDeviceReverseForwardOp::List => {
                    dev.reverse_forward().list_with_cancel(&cancel).map(|list| {
                        let mut ok = OkResponse::new();
                        ok.set_reverse_socket_list(reverse_socket_list_to_proto(&list));
                        ok
                    })
                }
                other => Err(AdbError::InvalidArgument(format!(
                    "Unsupported ConnectedDeviceReverseForwardOp: {other:?}"
                ))),
            })
        }
        harness_request::OpOneof::ConnectedDeviceAm(req) => {
            handle.require_connected_device(req.handle_id()).and_then(|dev| match req.op() {
                ConnectedDeviceAmOp::Capabilities => {
                    dev.activity_manager().capabilities_with_cancel(&cancel).map(|res| {
                        let mut ok = OkResponse::new();
                        ok.set_am_capabilities(am_capabilities_to_proto(&res));
                        ok
                    })
                }
                ConnectedDeviceAmOp::ForceStop => dev
                    .activity_manager()
                    .force_stop_with_cancel(&proto_str(req.package_name()), &cancel)
                    .map(|()| ok_empty()),
                ConnectedDeviceAmOp::Crash => dev
                    .activity_manager()
                    .crash_with_cancel(&proto_str(req.package_name()), &cancel)
                    .map(|()| ok_empty()),
                ConnectedDeviceAmOp::Gc => {
                    dev.activity_manager().gc_with_cancel(req.pid(), &cancel).map(|()| ok_empty())
                }
                ConnectedDeviceAmOp::IsCapabilitiesSupported => dev
                    .activity_manager()
                    .is_capabilities_supported_with_cancel(&cancel)
                    .map(ok_bool),
                ConnectedDeviceAmOp::IsCrashSupported => {
                    dev.activity_manager().is_crash_supported_with_cancel(&cancel).map(ok_bool)
                }
                ConnectedDeviceAmOp::IsGcSupported => {
                    dev.activity_manager().is_gc_supported_with_cancel(&cancel).map(ok_bool)
                }
                other => Err(AdbError::InvalidArgument(format!(
                    "Unsupported ConnectedDeviceAmOp: {other:?}"
                ))),
            })
        }
        harness_request::OpOneof::ConnectedDevicePm(req) => {
            handle.require_connected_device(req.handle_id()).and_then(|dev| match req.op() {
                ConnectedDevicePmOp::Uninstall => dev
                    .package_manager()
                    .uninstall_with_cancel(&proto_str(req.package_name()), &cancel)
                    .map(|()| ok_empty()),
                ConnectedDevicePmOp::Clear => dev
                    .package_manager()
                    .clear_with_cancel(&proto_str(req.package_name()), &cancel)
                    .map(|()| ok_empty()),
                other => Err(AdbError::InvalidArgument(format!(
                    "Unsupported ConnectedDevicePmOp: {other:?}"
                ))),
            })
        }
        harness_request::OpOneof::SyncOpen(req) => {
            proto_device_selector(req.device()).and_then(|device| {
                let sync_cancel = cancel.clone();
                let sync = handle.session.device().sync_with_cancel(&device, cancel)?;
                let sync_id = handle.next_sync_handle_id.fetch_add(1, Ordering::Relaxed);
                handle
                    .sync_sessions
                    .lock()
                    .unwrap_or_else(|p| p.into_inner())
                    .insert(sync_id, (sync_cancel, Arc::new(Mutex::new(sync))));
                let mut r = SyncHandleResponse::new();
                r.set_sync_handle_id(sync_id);
                let mut ok = OkResponse::new();
                ok.set_sync_handle(r);
                Ok(ok)
            })
        }
        harness_request::OpOneof::SyncShutdown(req) => {
            let sync = if req.keep_closed_handle() {
                handle.require_sync_session(req.sync_handle_id())
            } else {
                handle.remove_sync_session(req.sync_handle_id())
            };
            sync.and_then(|sync_arc| {
                let mut guard = sync_arc.lock().unwrap_or_else(|p| p.into_inner());
                let res = guard.shutdown();
                guard.close();
                res.map(|()| ok_empty())
            })
        }
        harness_request::OpOneof::SyncSend(req) => {
            let mode = RemoteFileMode::from_mode_bits(req.remote_file_mode_bits());
            let file_time =
                req.remote_file_time_epoch_secs_opt().map(SyncFileTime::from_epoch_secs);
            let buffer_size =
                if req.buffer_size() > 0 { req.buffer_size() as usize } else { SYNC_DATA_MAX };
            let remote_path = proto_str(req.remote_file_path());
            let mut progress = req.record_progress().then(RecordingSyncProgress::new);
            let res = if req.sync_handle_id() > 0 {
                handle.require_sync_session(req.sync_handle_id()).and_then(|sync_arc| {
                    let mut sync = sync_arc.lock().unwrap_or_else(|p| p.into_inner());
                    let prog_ref = progress.as_mut().map(|p| p as &mut dyn SyncProgress);
                    if let Some(local_path) = req.local_file_path_opt() {
                        let path_str = proto_str(local_path);
                        let mut file = File::open(Path::new(&path_str))?;
                        sync.send(&mut file, &remote_path, mode, file_time, prog_ref, buffer_size)
                    } else {
                        let mut cursor = Cursor::new(req.data());
                        sync.send(&mut cursor, &remote_path, mode, file_time, prog_ref, buffer_size)
                    }
                })
            } else {
                proto_device_selector(req.device()).and_then(|device| {
                    let prog_ref = progress.as_mut().map(|p| p as &mut dyn SyncProgress);
                    if let Some(local_path) = req.local_file_path_opt() {
                        let path_str = proto_str(local_path);
                        handle.session.device().sync_send_file_with_cancel(
                            &device,
                            Path::new(&path_str),
                            &remote_path,
                            mode,
                            file_time,
                            prog_ref,
                            buffer_size,
                            cancel,
                        )
                    } else {
                        let mut cursor = Cursor::new(req.data());
                        handle.session.device().sync_send_with_cancel(
                            &device,
                            &mut cursor,
                            &remote_path,
                            mode,
                            file_time,
                            prog_ref,
                            buffer_size,
                            cancel,
                        )
                    }
                })
            };
            res.map(|()| {
                let mut r = SyncTransferResult::new();
                if let Some(p) = progress {
                    r.set_progress(p.to_proto());
                }
                let mut ok = OkResponse::new();
                ok.set_sync_transfer(r);
                ok
            })
        }
        harness_request::OpOneof::SyncSendV2(req) => {
            let mode = RemoteFileMode::from_mode_bits(req.remote_file_mode_bits());
            let file_time =
                req.remote_file_time_epoch_secs_opt().map(SyncFileTime::from_epoch_secs);
            let buffer_size =
                if req.buffer_size() > 0 { req.buffer_size() as usize } else { SYNC_DATA_MAX };
            let remote_path = proto_str(req.remote_file_path());
            let compression = match req.compression() {
                ProtoSendV2Compression::None => SendV2Compression::None,
                ProtoSendV2Compression::Lz4 => SendV2Compression::Lz4,
                _ => SendV2Compression::Auto,
            };
            let options = SendV2Options {
                compression,
                fallback_to_send_v1: req.fallback_to_send_v1_opt().unwrap_or(true),
            };
            let mut progress = req.record_progress().then(RecordingSyncProgress::new);
            let res = if req.sync_handle_id() > 0 {
                handle.require_sync_session(req.sync_handle_id()).and_then(|sync_arc| {
                    let mut sync = sync_arc.lock().unwrap_or_else(|p| p.into_inner());
                    let prog_ref = progress.as_mut().map(|p| p as &mut dyn SyncProgress);
                    if let Some(local_path) = req.local_file_path_opt() {
                        let path_str = proto_str(local_path);
                        let mut file = File::open(Path::new(&path_str))?;
                        sync.send_v2(
                            &mut file,
                            &remote_path,
                            mode,
                            file_time,
                            prog_ref,
                            buffer_size,
                            options,
                        )
                    } else {
                        let mut cursor = Cursor::new(req.data());
                        sync.send_v2(
                            &mut cursor,
                            &remote_path,
                            mode,
                            file_time,
                            prog_ref,
                            buffer_size,
                            options,
                        )
                    }
                })
            } else {
                proto_device_selector(req.device()).and_then(|device| {
                    let prog_ref = progress.as_mut().map(|p| p as &mut dyn SyncProgress);
                    if let Some(local_path) = req.local_file_path_opt() {
                        let path_str = proto_str(local_path);
                        handle.session.device().sync_send_v2_file_with_cancel(
                            &device,
                            Path::new(&path_str),
                            &remote_path,
                            mode,
                            file_time,
                            prog_ref,
                            buffer_size,
                            options,
                            cancel,
                        )
                    } else {
                        let mut cursor = Cursor::new(req.data());
                        handle.session.device().sync_send_v2_with_cancel(
                            &device,
                            &mut cursor,
                            &remote_path,
                            mode,
                            file_time,
                            prog_ref,
                            buffer_size,
                            options,
                            cancel,
                        )
                    }
                })
            };
            res.map(|()| {
                let mut r = SyncTransferResult::new();
                if let Some(p) = progress {
                    r.set_progress(p.to_proto());
                }
                let mut ok = OkResponse::new();
                ok.set_sync_transfer(r);
                ok
            })
        }
        harness_request::OpOneof::SyncRecv(req) => {
            let buffer_size =
                if req.buffer_size() > 0 { req.buffer_size() as usize } else { SYNC_DATA_MAX };
            let remote_path = proto_str(req.remote_file_path());
            let mut progress = req.record_progress().then(RecordingSyncProgress::new);
            let mut data_out: Option<Vec<u8>> = None;
            let res = if let Some(local_path) = req.local_file_path_opt() {
                let path_str = proto_str(local_path);
                let prog_ref = progress.as_mut().map(|p| p as &mut dyn SyncProgress);
                if req.sync_handle_id() > 0 {
                    handle.require_sync_session(req.sync_handle_id()).and_then(|sync_arc| {
                        let mut sync = sync_arc.lock().unwrap_or_else(|p| p.into_inner());
                        let mut file = File::create(Path::new(&path_str))?;
                        sync.recv(&remote_path, &mut file, prog_ref, buffer_size)
                    })
                } else {
                    proto_device_selector(req.device()).and_then(|device| {
                        handle.session.device().sync_recv_file_with_cancel(
                            &device,
                            &remote_path,
                            Path::new(&path_str),
                            prog_ref,
                            buffer_size,
                            cancel,
                        )
                    })
                }
            } else {
                let mut buf = Vec::new();
                let prog_ref = progress.as_mut().map(|p| p as &mut dyn SyncProgress);
                let r = if req.sync_handle_id() > 0 {
                    handle.require_sync_session(req.sync_handle_id()).and_then(|sync_arc| {
                        let mut sync = sync_arc.lock().unwrap_or_else(|p| p.into_inner());
                        sync.recv(&remote_path, &mut buf, prog_ref, buffer_size)
                    })
                } else {
                    proto_device_selector(req.device()).and_then(|device| {
                        handle.session.device().sync_recv_with_cancel(
                            &device,
                            &remote_path,
                            &mut buf,
                            prog_ref,
                            buffer_size,
                            cancel,
                        )
                    })
                };
                if r.is_ok() {
                    data_out = Some(buf);
                }
                r
            };
            res.map(|()| {
                let mut r = SyncRecvResult::new();
                if let Some(bytes) = data_out {
                    r.set_data(bytes.as_slice());
                }
                if let Some(p) = progress {
                    r.set_progress(p.to_proto());
                }
                let mut ok = OkResponse::new();
                ok.set_sync_recv(r);
                ok
            })
        }
        harness_request::OpOneof::SyncStat(req) => {
            let remote_path = proto_str(req.remote_file_path());
            let stat = if req.sync_handle_id() > 0 {
                handle.require_sync_session(req.sync_handle_id()).and_then(|sync_arc| {
                    sync_arc.lock().unwrap_or_else(|p| p.into_inner()).stat(&remote_path)
                })
            } else {
                proto_device_selector(req.device()).and_then(|device| {
                    handle.session.device().sync_stat_with_cancel(&device, &remote_path, cancel)
                })
            };
            stat.map(|opt| {
                let mut r = SyncStatResult::new();
                if let Some(s) = opt {
                    r.set_stat(file_stat_to_proto(&s));
                }
                let mut ok = OkResponse::new();
                ok.set_sync_stat(r);
                ok
            })
        }
        harness_request::OpOneof::SyncStatV2(req) => {
            let remote_path = proto_str(req.remote_file_path());
            let options = StatV2Options {
                fallback_to_stat_v1: req.fallback_to_stat_v1_opt().unwrap_or(true),
            };
            let stat = if req.sync_handle_id() > 0 {
                handle.require_sync_session(req.sync_handle_id()).and_then(|sync_arc| {
                    sync_arc
                        .lock()
                        .unwrap_or_else(|p| p.into_inner())
                        .stat_v2(&remote_path, options)
                })
            } else {
                proto_device_selector(req.device()).and_then(|device| {
                    handle.session.device().sync_stat_v2_with_cancel(
                        &device,
                        &remote_path,
                        options,
                        cancel,
                    )
                })
            };
            stat.map(|s| {
                let mut ok = OkResponse::new();
                ok.set_sync_stat_v2(file_stat_v2_to_proto(&s));
                ok
            })
        }
        harness_request::OpOneof::SyncList(req) => {
            let remote_path = proto_str(req.remote_file_path());
            let options =
                ListOptions { skip_dot_entries: req.skip_dot_entries_opt().unwrap_or(true) };
            let entries = if req.sync_handle_id() > 0 {
                handle.require_sync_session(req.sync_handle_id()).and_then(|sync_arc| {
                    sync_arc.lock().unwrap_or_else(|p| p.into_inner()).list(&remote_path, options)
                })
            } else {
                proto_device_selector(req.device()).and_then(|device| {
                    handle.session.device().sync_list_with_cancel(
                        &device,
                        &remote_path,
                        options,
                        cancel,
                    )
                })
            };
            entries.map(|list| {
                let mut r = ProtoDirectoryEntryList::new();
                for entry in &list {
                    let p = directory_entry_to_proto(entry);
                    r.entries_mut().push(p.as_view());
                }
                let mut ok = OkResponse::new();
                ok.set_sync_list(r);
                ok
            })
        }
        harness_request::OpOneof::SyncListV2(req) => {
            let remote_path = proto_str(req.remote_file_path());
            let options = ListV2Options {
                skip_dot_entries: req.skip_dot_entries_opt().unwrap_or(true),
                skip_error_entries: req.skip_error_entries_opt().unwrap_or(true),
                fallback_to_list_v1: req.fallback_to_list_v1_opt().unwrap_or(true),
            };
            let entries = if req.sync_handle_id() > 0 {
                handle.require_sync_session(req.sync_handle_id()).and_then(|sync_arc| {
                    sync_arc
                        .lock()
                        .unwrap_or_else(|p| p.into_inner())
                        .list_v2(&remote_path, options)
                })
            } else {
                proto_device_selector(req.device()).and_then(|device| {
                    handle.session.device().sync_list_v2_with_cancel(
                        &device,
                        &remote_path,
                        options,
                        cancel,
                    )
                })
            };
            entries.map(|list| {
                let mut r = ProtoDirectoryEntryV2List::new();
                for entry in &list {
                    let p = directory_entry_v2_to_proto(entry);
                    r.entries_mut().push(p.as_view());
                }
                let mut ok = OkResponse::new();
                ok.set_sync_list_v2(r);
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

fn ok_bytes(bytes: &[u8]) -> OkResponse {
    let mut r = BytesResponse::new();
    r.set_data(bytes);
    let mut ok = OkResponse::new();
    ok.set_bytes_value(r);
    ok
}

fn ok_string_map(entries: BTreeMap<String, String>) -> OkResponse {
    let mut r = StringMapResponse::new();
    for (k, v) in entries {
        r.entries_mut().insert(k.as_str(), v.as_str());
    }
    let mut ok = OkResponse::new();
    ok.set_string_map(r);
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
        AdbError::ActivityManager { device, command, error_output } => {
            out.set_kind(ErrorKind::ActivityManager);
            out.set_device(device_selector_to_proto(device));
            out.set_command(command.as_str());
            out.set_error_output(error_output.as_str());
            out.set_is_command_not_supported(is_command_not_supported_output(error_output));
        }
        AdbError::PackageManager { device, command, error_output } => {
            out.set_kind(ErrorKind::PackageManager);
            out.set_device(device_selector_to_proto(device));
            out.set_command(command.as_str());
            out.set_error_output(error_output.as_str());
            out.set_is_command_not_supported(is_command_not_supported_output(error_output));
        }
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

fn proto_shell_options(opts: protobuf::View<'_, ProtoShellOptions>) -> ShellOptions {
    let terminal_type = match opts.terminal_type() {
        ProtoShellTerminalType::Pty => Some(ShellTerminalType::Pty),
        ProtoShellTerminalType::Raw => Some(ShellTerminalType::Raw),
        _ => None,
    };
    let term_env = opts.term_env_opt().map(proto_str);
    ShellOptions { terminal_type, term_env }
}

fn shell_protocol_to_proto(protocol: ShellProtocol) -> ShellProtocolChoice {
    match protocol {
        ShellProtocol::ShellV2 => ShellProtocolChoice::ShellV2,
        ShellProtocol::Exec => ShellProtocolChoice::Exec,
        ShellProtocol::Shell => ShellProtocolChoice::Shell,
    }
}

fn shell_output_to_proto(out: &ShellOutput) -> ProtoShellOutput {
    let mut p = ProtoShellOutput::new();
    p.set_stdout(out.stdout.as_slice());
    p.set_stderr(out.stderr.as_slice());
    p.set_exit_code(out.exit_code);
    p
}

fn shell_line_event_to_proto(ev: &ShellLineEvent) -> ProtoShellLineEvent {
    let mut p = ProtoShellLineEvent::new();
    match ev {
        ShellLineEvent::StdoutLine(s) => p.set_stdout_line(s.as_str()),
        ShellLineEvent::StderrLine(s) => p.set_stderr_line(s.as_str()),
        ShellLineEvent::ExitCode(code) => p.set_exit_code(*code),
    }
    p
}

fn reverse_socket_list_to_proto(list: &ReverseSocketList) -> ProtoReverseSocketList {
    let mut out = ProtoReverseSocketList::new();
    for entry in &list.entries {
        let mut p = ProtoReverseSocketInfo::new();
        p.set_transport_name(entry.transport_name.as_str());
        p.set_remote(entry.remote.to_query_string().as_str());
        p.set_local(entry.local.to_query_string().as_str());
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

fn root_result_to_proto(res: &RootResult) -> ProtoRootResult {
    let mut out = ProtoRootResult::new();
    out.set_raw_status(res.raw_status.as_str());
    out.set_status(res.status());
    out.set_restarting(res.restarting());
    out
}

fn app_process_list_to_proto(entries: &[AppProcessEntry]) -> ProtoAppProcessList {
    let mut out = ProtoAppProcessList::new();
    for entry in entries {
        let mut p = ProtoAppProcessEntry::new();
        p.set_pid(entry.pid);
        p.set_debuggable(entry.debuggable);
        p.set_profileable(entry.profileable);
        p.set_instruction_set(entry.instruction_set.text());
        if let Some(uid) = entry.user_id {
            p.set_user_id(uid);
        }
        if let Some(ref name) = entry.process_name {
            p.set_process_name(name.as_str());
        }
        if let Some(ref pkgs) = entry.package_names {
            p.set_has_package_names_7(true);
            for pkg in pkgs {
                p.package_names_mut().push(pkg.as_str());
            }
        }
        if let Some(w) = entry.waiting_for_debugger {
            p.set_waiting_for_debugger(w);
        }
        if let Some(uid) = entry.uid {
            p.set_uid(uid);
        }
        out.entries_mut().push(p.as_view());
    }
    out
}

fn device_property_list_to_proto(props: &[DeviceProperty]) -> ProtoDevicePropertyList {
    let mut out = ProtoDevicePropertyList::new();
    for prop in props {
        let mut p = ProtoDeviceProperty::new();
        p.set_name(prop.name.as_str());
        p.set_value(prop.value.as_str());
        out.entries_mut().push(p.as_view());
    }
    out
}

fn am_capabilities_to_proto(res: &AmCapabilitiesResult) -> ProtoAmCapabilitiesResult {
    let mut out = ProtoAmCapabilitiesResult::new();
    for c in &res.capabilities {
        out.capabilities_mut().push(c.as_str());
    }
    for c in &res.vm_capabilities {
        out.vm_capabilities_mut().push(c.as_str());
    }
    for c in &res.framework_capabilities {
        out.framework_capabilities_mut().push(c.as_str());
    }
    if let Some(ref vi) = res.vm_info {
        let mut p = ProtoAmVmInfo::new();
        p.set_name(vi.name.as_str());
        p.set_version(vi.version.as_str());
        out.set_vm_info(p);
    }
    out
}

fn proto_device_state(state: ProtoDeviceState) -> Result<DeviceState, AdbError> {
    match state {
        ProtoDeviceState::Online => Ok(DeviceState::Online),
        ProtoDeviceState::Offline => Ok(DeviceState::Offline),
        ProtoDeviceState::Bootloader => Ok(DeviceState::Bootloader),
        ProtoDeviceState::Host => Ok(DeviceState::Host),
        ProtoDeviceState::Recovery => Ok(DeviceState::Recovery),
        ProtoDeviceState::Rescue => Ok(DeviceState::Rescue),
        ProtoDeviceState::NoPermissions => Ok(DeviceState::NoPermissions),
        ProtoDeviceState::Sideload => Ok(DeviceState::Sideload),
        ProtoDeviceState::Unauthorized => Ok(DeviceState::Unauthorized),
        ProtoDeviceState::Authorizing => Ok(DeviceState::Authorizing),
        ProtoDeviceState::Connecting => Ok(DeviceState::Connecting),
        ProtoDeviceState::Unknown => Ok(DeviceState::Unknown),
        ProtoDeviceState::Fastbootd => Ok(DeviceState::Fastbootd),
        ProtoDeviceState::Detached => Ok(DeviceState::Detached),
        ProtoDeviceState::Disconnected => Ok(DeviceState::Disconnected),
        other => Err(AdbError::InvalidArgument(format!("Unsupported DeviceState: {other:?}"))),
    }
}

fn flow_status_to_proto_kind(status: &StateFlowStatus) -> ProtoStateFlowStatusKind {
    match status.kind {
        StateFlowStatusKind::StartOfFlow => ProtoStateFlowStatusKind::StartOfFlow,
        StateFlowStatusKind::Active => ProtoStateFlowStatusKind::Active,
        StateFlowStatusKind::Retrying => ProtoStateFlowStatusKind::Retrying,
        StateFlowStatusKind::EndOfFlow => ProtoStateFlowStatusKind::EndOfFlow,
    }
}

fn tracker_snapshot_to_proto(list: &ConnectedDeviceList) -> TrackerSnapshot {
    let mut out = TrackerSnapshot::new();
    for dev in &list.devices {
        let p = device_info_to_proto(&dev.device_info());
        out.devices_mut().push(p.as_view());
    }
    out.set_flow_status(flow_status_to_proto_kind(&list.flow_status));
    out.set_has_error(list.flow_status.current_error.is_some());
    out
}

fn tracked_device_list_to_proto(tracked: &TrackedDeviceList) -> TrackedDeviceListSnapshot {
    let mut out = TrackedDeviceListSnapshot::new();
    out.set_device_list(device_list_to_proto(&tracked.device_list));
    out.set_flow_status(flow_status_to_proto_kind(&tracked.flow_status));
    out.set_has_error(tracked.flow_status.current_error.is_some());
    out.set_connection_id(tracked.connection_id);
    out
}

fn file_stat_to_proto(stat: &FileStat) -> ProtoFileStat {
    let mut out = ProtoFileStat::new();
    out.set_mode_bits(stat.remote_file_mode.mode_bits());
    let posix = stat.remote_file_mode.posix_string();
    out.set_posix_string(posix.as_str());
    out.set_size(stat.size);
    out.set_last_modified_epoch_secs(stat.last_modified.epoch_secs);
    out
}

fn file_stat_v2_to_proto(stat: &FileStatV2) -> ProtoFileStatV2 {
    let mut out = ProtoFileStatV2::new();
    out.set_errno(stat.errno);
    out.set_mode_bits(stat.mode.mode_bits());
    let posix = stat.mode.posix_string();
    out.set_posix_string(posix.as_str());
    out.set_size(stat.size);
    out.set_last_modified_epoch_secs(stat.last_modified_time.epoch_secs);
    out.set_last_access_epoch_secs(stat.last_access_time.epoch_secs);
    out.set_creation_epoch_secs(stat.creation_time.epoch_secs);
    out.set_dev(stat.dev);
    out.set_inode(stat.inode);
    out.set_nlink(stat.nlink);
    out.set_uid(stat.uid);
    out.set_gid(stat.gid);
    out
}

fn directory_entry_to_proto(entry: &DirectoryEntry) -> ProtoDirectoryEntry {
    let mut out = ProtoDirectoryEntry::new();
    out.set_file_name(entry.file_name.as_str());
    out.set_file_stat(file_stat_to_proto(&entry.file_stat));
    out
}

fn directory_entry_v2_to_proto(entry: &DirectoryEntryV2) -> ProtoDirectoryEntryV2 {
    let mut out = ProtoDirectoryEntryV2::new();
    out.set_file_name(entry.file_name.as_str());
    out.set_file_stat(file_stat_v2_to_proto(&entry.file_stat));
    out
}

struct RecordingSyncProgress {
    started: bool,
    started_path: String,
    has_progress: bool,
    progress_monotonic: bool,
    last_progress_bytes: i64,
    done: bool,
    done_total_bytes: i64,
}

impl RecordingSyncProgress {
    fn new() -> Self {
        Self {
            started: false,
            started_path: String::new(),
            has_progress: false,
            progress_monotonic: true,
            last_progress_bytes: 0,
            done: false,
            done_total_bytes: 0,
        }
    }

    fn to_proto(&self) -> SyncProgressSummary {
        let mut out = SyncProgressSummary::new();
        out.set_started(self.started);
        out.set_started_path(self.started_path.as_str());
        out.set_has_progress(self.has_progress);
        out.set_progress_monotonic(self.progress_monotonic);
        out.set_last_progress_bytes(self.last_progress_bytes);
        out.set_done(self.done);
        out.set_done_total_bytes(self.done_total_bytes);
        out
    }
}

impl SyncProgress for RecordingSyncProgress {
    fn transfer_started(&mut self, remote_path: &str) {
        self.started = true;
        self.started_path = remote_path.to_string();
    }

    fn transfer_progress(&mut self, _remote_path: &str, total_bytes_so_far: u64) {
        let bytes = total_bytes_so_far as i64;
        if self.has_progress && bytes < self.last_progress_bytes {
            self.progress_monotonic = false;
        }
        self.has_progress = true;
        self.last_progress_bytes = bytes;
    }

    fn transfer_done(&mut self, _remote_path: &str, total_bytes: u64) {
        self.done = true;
        self.done_total_bytes = total_bytes as i64;
    }
}
