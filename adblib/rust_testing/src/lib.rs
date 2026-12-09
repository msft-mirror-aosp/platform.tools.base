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

//! Rust test support crate (`adblib_testing`) spawning `fakeadbserver_daemon` and providing
//! isolated per-test `FakeAdbServer` instances + real [`adblib::AdbSession`] handles.

#![forbid(unsafe_code)]

use std::io::{self, BufRead, BufReader, BufWriter, Read, Write};
use std::path::PathBuf;
use std::process::{Child, ChildStdin, ChildStdout, Command, Stdio};
use std::sync::atomic::{AtomicU16, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread;

use adblib::{AdbConfig, AdbSession, LocalHostChannelProvider};
use fake_adb_control_rust_proto::{
    ConnectDeviceRequest, ControlRequest, ControlResponse, CreateFileRequest, DeviceLogKind,
    DeviceStatus, DisconnectDeviceRequest, FailHostServiceRequest, FileKind, GetDeviceLogsRequest,
    GetFeaturesRequest, GetFileRequest, GetReceivedRequestsRequest, HostConnectionType, OkResponse,
    RestartServerRequest, SetDeviceStatusRequest, SetFeaturesRequest, StartServerRequest,
    StopServerRequest, control_response,
};
use protobuf::prelude::*;

pub use fake_adb_control_rust_proto as control_proto;

const MAX_FRAME_LEN: usize = 128 * 1024 * 1024;
const BAKED_DAEMON_RLOCATION: &str = env!("FAKE_ADB_DAEMON_RLOCATION");

/// Error returned by `adblib_testing` daemon control calls.
#[derive(Debug)]
pub enum DaemonError {
    Io(io::Error),
    Proto(String),
    Remote { message: String, stack_trace: String },
    Setup(String),
}

impl std::fmt::Display for DaemonError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            DaemonError::Io(e) => write!(f, "fakeadbserver_daemon I/O error: {e}"),
            DaemonError::Proto(e) => write!(f, "fakeadbserver_daemon proto error: {e}"),
            DaemonError::Remote { message, stack_trace } => write!(
                f,
                "fakeadbserver_daemon RPC error: {message}\n--- remote stack trace ---\n{stack_trace}"
            ),
            DaemonError::Setup(e) => write!(f, "fakeadbserver_daemon setup error: {e}"),
        }
    }
}

impl std::error::Error for DaemonError {}

impl From<io::Error> for DaemonError {
    fn from(err: io::Error) -> Self {
        DaemonError::Io(err)
    }
}

pub type DaemonResult<T> = std::result::Result<T, DaemonError>;

struct DaemonProcess {
    child: Child,
    stdin: BufWriter<ChildStdin>,
    stdout: BufReader<ChildStdout>,
}

impl DaemonProcess {
    fn spawn() -> DaemonResult<Self> {
        let bin = resolve_daemon_binary()?;
        let mut child = Command::new(&bin)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .map_err(|e| {
                DaemonError::Setup(format!(
                    "Failed to spawn fakeadbserver_daemon at '{}': {e}",
                    bin.display()
                ))
            })?;

        let stdin = BufWriter::new(
            child
                .stdin
                .take()
                .ok_or_else(|| DaemonError::Setup("Missing daemon stdin".to_string()))?,
        );
        let stdout = BufReader::new(
            child
                .stdout
                .take()
                .ok_or_else(|| DaemonError::Setup("Missing daemon stdout".to_string()))?,
        );
        if let Some(stderr) = child.stderr.take() {
            thread::Builder::new()
                .name("fakeadbserver-daemon-stderr".to_string())
                .spawn(move || {
                    let reader = BufReader::new(stderr);
                    for line in reader.lines().map_while(Result::ok) {
                        eprintln!("[fakeadbserver_daemon] {line}");
                    }
                })
                .ok();
        }
        Ok(Self { child, stdin, stdout })
    }

    fn kill(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

impl Drop for DaemonProcess {
    fn drop(&mut self) {
        self.kill();
    }
}

fn resolve_daemon_binary() -> DaemonResult<PathBuf> {
    if let Ok(env_path) = std::env::var("FAKE_ADB_DAEMON_BIN")
        && !env_path.is_empty()
    {
        let p = PathBuf::from(&env_path);
        if p.is_file() {
            return Ok(p);
        }
        return Err(DaemonError::Setup(format!("FAKE_ADB_DAEMON_BIN does not exist: {env_path}")));
    }

    let rlocation = std::env::var("FAKE_ADB_DAEMON_RLOCATION")
        .ok()
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| BAKED_DAEMON_RLOCATION.to_string());

    let rf = runfiles::Runfiles::create()
        .map_err(|e| DaemonError::Setup(format!("Failed to initialize Bazel runfiles: {e}")))?;

    let mut candidates = Vec::new();
    if let Some(p) = rf.rlocation(&rlocation) {
        candidates.push(p);
    }
    if !rlocation.ends_with(".exe")
        && let Some(p) = rf.rlocation(format!("{rlocation}.exe"))
    {
        candidates.push(p);
    }
    for path in &candidates {
        if path.is_file() {
            return Ok(path.clone());
        }
    }
    Err(DaemonError::Setup(format!(
        "Could not locate fakeadbserver_daemon from rlocation '{rlocation}' (checked: {candidates:?})"
    )))
}

/// Process-wide shared client for `fakeadbserver_daemon`.
pub struct FakeAdbDaemonClient {
    proc: Mutex<Option<DaemonProcess>>,
    next_request_id: AtomicU64,
}

impl FakeAdbDaemonClient {
    fn new() -> Self {
        Self { proc: Mutex::new(None), next_request_id: AtomicU64::new(1) }
    }

    /// Returns the shared process-wide daemon client (amortizing JVM startup across tests).
    pub fn shared() -> &'static Self {
        static SHARED: OnceLock<FakeAdbDaemonClient> = OnceLock::new();
        SHARED.get_or_init(FakeAdbDaemonClient::new)
    }

    /// Sends a unary [`ControlRequest`] and returns its [`OkResponse`].
    pub fn call(&self, mut request: ControlRequest) -> DaemonResult<OkResponse> {
        let request_id = self.next_request_id.fetch_add(1, Ordering::Relaxed);
        request.set_request_id(request_id);
        let wire = request
            .serialize()
            .map_err(|e| DaemonError::Proto(format!("Failed to serialize ControlRequest: {e}")))?;

        let response = {
            let mut guard = self.proc.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            let needs_spawn = match guard.as_mut() {
                None => true,
                Some(p) => matches!(p.child.try_wait(), Ok(Some(_))),
            };
            if needs_spawn {
                *guard = Some(DaemonProcess::spawn()?);
            }
            let proc = guard.as_mut().expect("daemon process spawned");

            let io_res = (|| -> io::Result<Vec<u8>> {
                write_frame(&mut proc.stdin, &wire)?;
                read_frame(&mut proc.stdout)?.ok_or_else(|| {
                    io::Error::new(
                        io::ErrorKind::UnexpectedEof,
                        "fakeadbserver_daemon exited unexpectedly",
                    )
                })
            })();

            let response_bytes = match io_res {
                Ok(bytes) => bytes,
                Err(err) => {
                    *guard = None;
                    return Err(DaemonError::Io(err));
                }
            };

            let response = match ControlResponse::parse(&response_bytes) {
                Ok(resp) => resp,
                Err(e) => {
                    *guard = None;
                    return Err(DaemonError::Proto(format!(
                        "Failed to parse ControlResponse: {e}"
                    )));
                }
            };
            if response.request_id() != request_id {
                *guard = None;
                return Err(DaemonError::Proto(format!(
                    "Mismatched request_id from fakeadbserver_daemon: expected {request_id}, got {}",
                    response.request_id()
                )));
            }
            response
        };

        match response.payload() {
            control_response::PayloadOneof::Ok(ok_view) => {
                // Re-serialize/parse to own an OkResponse cleanly.
                let ok_bytes = ok_view
                    .serialize()
                    .map_err(|e| DaemonError::Proto(format!("Failed to copy OkResponse: {e}")))?;
                OkResponse::parse(&ok_bytes)
                    .map_err(|e| DaemonError::Proto(format!("Failed to own OkResponse: {e}")))
            }
            control_response::PayloadOneof::Error(err_view) => Err(DaemonError::Remote {
                message: String::from_utf8_lossy(err_view.message().as_bytes()).into_owned(),
                stack_trace: String::from_utf8_lossy(err_view.stack_trace().as_bytes())
                    .into_owned(),
            }),
            _ => Err(DaemonError::Proto("Empty payload in ControlResponse".to_string())),
        }
    }
}

fn write_frame<W: Write>(writer: &mut W, payload: &[u8]) -> io::Result<()> {
    let len: u32 = payload.len().try_into().map_err(|_| {
        io::Error::new(io::ErrorKind::InvalidInput, "Frame payload exceeds u32::MAX")
    })?;
    writer.write_all(&len.to_le_bytes())?;
    writer.write_all(payload)?;
    writer.flush()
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
            return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "Truncated frame header"));
        }
        read += n;
    }
    let len = u32::from_le_bytes(len_buf) as usize;
    if len > MAX_FRAME_LEN {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("Frame length {len} exceeds maximum {MAX_FRAME_LEN}"),
        ));
    }
    let mut payload = vec![0u8; len];
    reader.read_exact(&mut payload)?;
    Ok(Some(payload))
}

/// Configuration for connecting a fake device to a [`FakeAdbServerHandle`].
#[derive(Debug, Clone)]
pub struct FakeDeviceConfig {
    pub serial: String,
    pub manufacturer: String,
    pub model: String,
    pub release: String,
    pub sdk_major: i32,
    pub sdk_minor: i32,
    pub connection_type: HostConnectionType,
    pub initial_status: DeviceStatus,
    pub is_root: bool,
    pub max_speed_mbps: i64,
    pub negotiated_speed_mbps: i64,
}

impl Default for FakeDeviceConfig {
    fn default() -> Self {
        Self {
            serial: "1234".to_string(),
            manufacturer: "test1".to_string(),
            model: "test2".to_string(),
            release: "model".to_string(),
            sdk_major: 31,
            sdk_minor: 0,
            connection_type: HostConnectionType::Usb,
            initial_status: DeviceStatus::Online,
            is_root: false,
            max_speed_mbps: 0,
            negotiated_speed_mbps: 0,
        }
    }
}

/// Isolated per-test `FakeAdbServer` instance hosted inside `fakeadbserver_daemon`.
///
/// Automatically stops the server when dropped.
pub struct FakeAdbServerHandle {
    client: &'static FakeAdbDaemonClient,
    server_id: u64,
    port: Arc<AtomicU16>,
    stopped: bool,
}

impl FakeAdbServerHandle {
    /// Starts a fresh `FakeAdbServer` on an ephemeral localhost port.
    pub fn start() -> DaemonResult<Self> {
        let client = FakeAdbDaemonClient::shared();
        let mut req = ControlRequest::new();
        req.set_start_server(StartServerRequest::new());
        let ok = client.call(req)?;
        let started = ok.start_server();
        Ok(Self {
            client,
            server_id: started.server_id(),
            port: Arc::new(AtomicU16::new(started.port() as u16)),
            stopped: false,
        })
    }

    /// Returns the daemon's `server_id` for this instance.
    pub fn server_id(&self) -> u64 {
        self.server_id
    }

    /// Returns the current localhost TCP port of this `FakeAdbServer`.
    pub fn port(&self) -> u16 {
        self.port.load(Ordering::SeqCst)
    }

    /// Creates a real [`AdbSession`] connected to this `FakeAdbServer` with default config.
    /// The session automatically tracks port changes across [`Self::restart`].
    pub fn session(&self) -> AdbSession {
        self.session_with_config(AdbConfig::default())
    }

    /// Creates a real [`AdbSession`] connected to this `FakeAdbServer` with custom [`AdbConfig`].
    pub fn session_with_config(&self, config: AdbConfig) -> AdbSession {
        let port = Arc::clone(&self.port);
        let provider =
            LocalHostChannelProvider::with_port_supplier(move || port.load(Ordering::SeqCst));
        AdbSession::new(Arc::new(provider), config)
    }

    /// Connects a fake device to this server.
    pub fn connect_device(&self, cfg: FakeDeviceConfig) -> DaemonResult<FakeDeviceHandle> {
        let mut connect = ConnectDeviceRequest::new();
        connect.set_server_id(self.server_id);
        connect.set_serial(cfg.serial.as_str());
        connect.set_manufacturer(cfg.manufacturer.as_str());
        connect.set_model(cfg.model.as_str());
        connect.set_release(cfg.release.as_str());
        connect.set_sdk_major(cfg.sdk_major);
        connect.set_sdk_minor(cfg.sdk_minor);
        connect.set_connection_type(cfg.connection_type);
        connect.set_initial_status(cfg.initial_status);
        connect.set_is_root(cfg.is_root);
        connect.set_max_speed_mbps(cfg.max_speed_mbps);
        connect.set_negotiated_speed_mbps(cfg.negotiated_speed_mbps);

        let mut req = ControlRequest::new();
        req.set_connect_device(connect);
        let ok = self.client.call(req)?;
        Ok(FakeDeviceHandle {
            client: self.client,
            server_id: self.server_id,
            serial: cfg.serial,
            initial_transport_id: ok.connect_device().transport_id(),
        })
    }

    /// Disconnects a fake device by serial number.
    pub fn disconnect_device(&self, serial: &str) -> DaemonResult<()> {
        let mut disc = DisconnectDeviceRequest::new();
        disc.set_server_id(self.server_id);
        disc.set_serial(serial);
        let mut req = ControlRequest::new();
        req.set_disconnect_device(disc);
        self.client.call(req)?;
        Ok(())
    }

    /// Returns the server's currently advertised host features.
    pub fn features(&self) -> DaemonResult<Vec<String>> {
        let mut get = GetFeaturesRequest::new();
        get.set_server_id(self.server_id);
        let mut req = ControlRequest::new();
        req.set_get_features(get);
        let ok = self.client.call(req)?;
        Ok(ok
            .string_list()
            .values()
            .iter()
            .map(|s| String::from_utf8_lossy(s.as_bytes()).into_owned())
            .collect())
    }

    /// Replaces the server's advertised host features.
    pub fn set_features(&self, features: &[&str]) -> DaemonResult<()> {
        let mut set = SetFeaturesRequest::new();
        set.set_server_id(self.server_id);
        for &f in features {
            set.features_mut().push(f);
        }
        let mut req = ControlRequest::new();
        req.set_set_features(set);
        self.client.call(req)?;
        Ok(())
    }

    /// Configures the server to fail a specific host service with `message`.
    pub fn fail_host_service(&self, service: &str, message: &str) -> DaemonResult<()> {
        let mut fail = FailHostServiceRequest::new();
        fail.set_server_id(self.server_id);
        fail.set_service(service);
        fail.set_message(message);
        let mut req = ControlRequest::new();
        req.set_fail_host_service(fail);
        self.client.call(req)?;
        Ok(())
    }

    /// Returns all raw ADB service requests recorded by this `FakeAdbServer`.
    pub fn received_requests(&self) -> DaemonResult<Vec<String>> {
        let mut get = GetReceivedRequestsRequest::new();
        get.set_server_id(self.server_id);
        let mut req = ControlRequest::new();
        req.set_get_received_requests(get);
        let ok = self.client.call(req)?;
        Ok(ok
            .string_list()
            .values()
            .iter()
            .map(|s| String::from_utf8_lossy(s.as_bytes()).into_owned())
            .collect())
    }

    /// Restarts this `FakeAdbServer` on a new ephemeral port and updates the port handle.
    pub fn restart(&self) -> DaemonResult<u16> {
        let mut restart = RestartServerRequest::new();
        restart.set_server_id(self.server_id);
        let mut req = ControlRequest::new();
        req.set_restart_server(restart);
        let ok = self.client.call(req)?;
        let new_port = ok.restart_server().port() as u16;
        self.port.store(new_port, Ordering::SeqCst);
        Ok(new_port)
    }

    /// Stops this `FakeAdbServer` immediately.
    pub fn stop(&mut self) {
        if self.stopped {
            return;
        }
        self.stopped = true;
        let mut stop = StopServerRequest::new();
        stop.set_server_id(self.server_id);
        let mut req = ControlRequest::new();
        req.set_stop_server(stop);
        let _ = self.client.call(req);
    }
}

impl Drop for FakeAdbServerHandle {
    fn drop(&mut self) {
        self.stop();
    }
}

/// Control handle for a fake device connected to a [`FakeAdbServerHandle`].
pub struct FakeDeviceHandle {
    client: &'static FakeAdbDaemonClient,
    server_id: u64,
    serial: String,
    initial_transport_id: i32,
}

impl FakeDeviceHandle {
    pub fn serial(&self) -> &str {
        &self.serial
    }

    pub fn initial_transport_id(&self) -> i32 {
        self.initial_transport_id
    }

    pub fn set_status(&self, status: DeviceStatus) -> DaemonResult<()> {
        let mut set = SetDeviceStatusRequest::new();
        set.set_server_id(self.server_id);
        set.set_serial(self.serial.as_str());
        set.set_status(status);
        let mut req = ControlRequest::new();
        req.set_set_device_status(set);
        self.client.call(req)?;
        Ok(())
    }

    pub fn create_file(
        &self,
        path: &str,
        permission: i32,
        modified_date_secs: i32,
        bytes: &[u8],
        kind: FileKind,
    ) -> DaemonResult<()> {
        let mut create = CreateFileRequest::new();
        create.set_server_id(self.server_id);
        create.set_serial(self.serial.as_str());
        create.set_path(path);
        create.set_permission(permission);
        create.set_modified_date(modified_date_secs);
        create.set_bytes(bytes);
        create.set_kind(kind);
        let mut req = ControlRequest::new();
        req.set_create_file(create);
        self.client.call(req)?;
        Ok(())
    }

    pub fn get_file(&self, path: &str) -> DaemonResult<Option<Vec<u8>>> {
        let mut get = GetFileRequest::new();
        get.set_server_id(self.server_id);
        get.set_serial(self.serial.as_str());
        get.set_path(path);
        let mut req = ControlRequest::new();
        req.set_get_file(get);
        let ok = self.client.call(req)?;
        let f = ok.file();
        if f.exists() { Ok(Some(f.bytes().to_vec())) } else { Ok(None) }
    }

    pub fn logs(&self, kind: DeviceLogKind) -> DaemonResult<Vec<String>> {
        let mut get = GetDeviceLogsRequest::new();
        get.set_server_id(self.server_id);
        get.set_serial(self.serial.as_str());
        get.set_kind(kind);
        let mut req = ControlRequest::new();
        req.set_get_device_logs(get);
        let ok = self.client.call(req)?;
        Ok(ok
            .string_list()
            .values()
            .iter()
            .map(|s| String::from_utf8_lossy(s.as_bytes()).into_owned())
            .collect())
    }
}

#[cfg(test)]
mod tests {
    use adblib::{AdbError, DeviceConnectionType, DeviceInfoFormat, DeviceState};

    use super::*;

    #[test]
    fn host_version_features_and_devices_against_daemon() {
        let fake_adb = FakeAdbServerHandle::start().expect("start FakeAdbServer");
        let session = fake_adb.session();

        let version = session.host().version().expect("host:version");
        assert_eq!(version, 40);

        let features = session.host().host_features().expect("host:host-features");
        assert!(!features.is_empty());
        assert!(features.iter().any(|f| f == "shell_v2"));

        let dev = fake_adb
            .connect_device(FakeDeviceConfig {
                serial: "rust-dev-1".to_string(),
                model: "Pixel_9".to_string(),
                sdk_major: 35,
                max_speed_mbps: 10000,
                negotiated_speed_mbps: 5000,
                ..FakeDeviceConfig::default()
            })
            .expect("connect_device");

        let short = session.host().devices(DeviceInfoFormat::Short).expect("devices short");
        assert_eq!(short.entries.len(), 1);
        assert_eq!(short.entries[0].serial_number, "rust-dev-1");
        assert_eq!(short.entries[0].device_state, DeviceState::Online);

        let long = session.host().devices(DeviceInfoFormat::Long).expect("devices long");
        assert_eq!(long.entries.len(), 1);
        assert_eq!(long.entries[0].model.as_deref(), Some("Pixel_9"));
        assert_eq!(
            long.entries[0].transport_id.as_deref(),
            Some(dev.initial_transport_id().to_string().as_str())
        );

        let proto = session.host().devices(DeviceInfoFormat::BinaryProto).expect("devices proto");
        assert_eq!(proto.entries.len(), 1);
        assert_eq!(proto.entries[0].serial_number, "rust-dev-1");
        assert_eq!(proto.entries[0].connection_type, Some(DeviceConnectionType::Usb));
        assert_eq!(proto.entries[0].max_speed, Some(10000));
        assert_eq!(proto.entries[0].negotiated_speed, Some(5000));

        fake_adb.fail_host_service("version", "boom").expect("fail_host_service");
        let err = session.host().version().expect_err("expected host fail");
        assert!(matches!(
            err,
            AdbError::HostFail { ref service, ref message }
                if service == "host:version" && message == "boom"
        ));

        let reqs = fake_adb.received_requests().expect("received_requests");
        assert!(reqs.iter().any(|r| r == "host:version"));
        assert!(reqs.iter().any(|r| r == "host:host-features"));
        assert!(reqs.iter().any(|r| r == "host:devices"));
        assert!(reqs.iter().any(|r| r == "host:devices-l"));
        assert!(reqs.iter().any(|r| r == "host:track-devices-proto-binary"));
    }
}
