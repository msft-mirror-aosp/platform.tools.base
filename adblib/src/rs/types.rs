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

//! Core ADB value types (`DeviceSelector`, `DeviceState`, `DeviceInfo`, `ListWithErrors`, and feature names).

use std::collections::BTreeMap;
use std::fmt;

/// Key inserted into [`DeviceInfo::additional_fields`] when an unrecognized state string is parsed.
pub const RAW_DEVICE_STATE_VALUE_KEY: &str = "RAW_DEVICE_STATE_VALUE";

/// The targeting mechanism of a [`DeviceSelector`].
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub enum DeviceSelectorKind {
    SerialNumber(String),
    TransportId(i64),
    Usb,
    Local,
    Any,
}

/// Identifies a device (ADB "transport") when invoking a device-scoped ADB service.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct DeviceSelector {
    kind: DeviceSelectorKind,
    with_transport_id: bool,
}

impl DeviceSelector {
    /// Selects a device by its serial number.
    pub fn from_serial_number(serial_number: impl Into<String>) -> Self {
        Self {
            kind: DeviceSelectorKind::SerialNumber(serial_number.into()),
            with_transport_id: false,
        }
    }

    /// Selects a device by its ADB transport ID.
    pub fn from_transport_id(transport_id: i64) -> Self {
        Self { kind: DeviceSelectorKind::TransportId(transport_id), with_transport_id: false }
    }

    /// Selects the single connected USB device.
    pub fn usb() -> Self {
        Self { kind: DeviceSelectorKind::Usb, with_transport_id: false }
    }

    /// Selects the single connected local (emulator/TCP) device.
    pub fn local() -> Self {
        Self { kind: DeviceSelectorKind::Local, with_transport_id: false }
    }

    /// Selects the single connected device of any transport type.
    pub fn any() -> Self {
        Self { kind: DeviceSelectorKind::Any, with_transport_id: false }
    }

    /// Returns an equivalent selector requesting an 8-byte transport ID in `host:tport:*` replies.
    ///
    /// For [`DeviceSelectorKind::TransportId`], the transport ID is already known so the
    /// `host:transport-id:<id>` prefix is preserved without requesting an 8-byte reply.
    pub fn with_transport_id(mut self) -> Self {
        if !matches!(self.kind, DeviceSelectorKind::TransportId(_)) {
            self.with_transport_id = true;
        }
        self
    }

    /// Returns the selector variant.
    pub fn kind(&self) -> &DeviceSelectorKind {
        &self.kind
    }

    /// Returns the serial number if this selector targets a specific serial number.
    pub fn serial_number(&self) -> Option<&str> {
        match &self.kind {
            DeviceSelectorKind::SerialNumber(sn) => Some(sn.as_str()),
            _ => None,
        }
    }

    /// Returns the transport ID if this selector was created with [`Self::from_transport_id`].
    pub fn transport_id(&self) -> Option<i64> {
        match self.kind {
            DeviceSelectorKind::TransportId(id) => Some(id),
            _ => None,
        }
    }

    /// Returns true if switching transport with this selector returns an 8-byte little-endian
    /// transport ID after `OKAY`.
    pub fn response_contains_transport_id(&self) -> bool {
        self.with_transport_id && !matches!(self.kind, DeviceSelectorKind::TransportId(_))
    }

    /// Prefix used for host-level device queries (e.g. `host-serial:<sn>`, `host-usb`, `host`).
    pub fn host_prefix(&self) -> String {
        match &self.kind {
            DeviceSelectorKind::SerialNumber(sn) => format!("host-serial:{sn}"),
            DeviceSelectorKind::TransportId(id) => format!("host-transport-id:{id}"),
            DeviceSelectorKind::Usb => "host-usb".to_string(),
            DeviceSelectorKind::Local => "host-local".to_string(),
            DeviceSelectorKind::Any => "host".to_string(),
        }
    }

    /// Prefix used to switch the socket to a direct connection to the device's `adbd`.
    pub fn transport_prefix(&self) -> String {
        if self.response_contains_transport_id() {
            match &self.kind {
                DeviceSelectorKind::SerialNumber(sn) => format!("host:tport:serial:{sn}"),
                DeviceSelectorKind::TransportId(id) => format!("host:transport-id:{id}"),
                DeviceSelectorKind::Usb => "host:tport:usb".to_string(),
                DeviceSelectorKind::Local => "host:tport:local".to_string(),
                DeviceSelectorKind::Any => "host:tport:any".to_string(),
            }
        } else {
            match &self.kind {
                DeviceSelectorKind::SerialNumber(sn) => format!("host:transport:{sn}"),
                DeviceSelectorKind::TransportId(id) => format!("host:transport-id:{id}"),
                DeviceSelectorKind::Usb => "host:transport-usb".to_string(),
                DeviceSelectorKind::Local => "host:transport-local".to_string(),
                DeviceSelectorKind::Any => "host:transport-any".to_string(),
            }
        }
    }

    /// Human-readable description matching Kotlin's `DeviceSelector.shortDescription`.
    pub fn short_description(&self) -> String {
        match &self.kind {
            DeviceSelectorKind::SerialNumber(sn) => format!("device serial #{sn}"),
            DeviceSelectorKind::TransportId(id) => format!("device transport id {id}"),
            DeviceSelectorKind::Usb => "device 'usb'".to_string(),
            DeviceSelectorKind::Local => "device 'local'".to_string(),
            DeviceSelectorKind::Any => "device 'any'".to_string(),
        }
    }
}

impl fmt::Display for DeviceSelector {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match &self.kind {
            DeviceSelectorKind::SerialNumber(sn) => write!(f, "serial-{sn}"),
            DeviceSelectorKind::TransportId(id) => write!(f, "transport-{id}"),
            DeviceSelectorKind::Usb => f.write_str("usb"),
            DeviceSelectorKind::Local => f.write_str("local"),
            DeviceSelectorKind::Any => f.write_str("any"),
        }
    }
}

/// The state of a device as reported by ADB.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum DeviceState {
    Online,
    Offline,
    Bootloader,
    Host,
    Recovery,
    Rescue,
    NoPermissions,
    Sideload,
    Unauthorized,
    Authorizing,
    Connecting,
    Unknown,
    Fastbootd,
    Detached,
    /// Terminal local state for a disconnected `ConnectedDevice` handle (not emitted by ADB).
    Disconnected,
}

impl DeviceState {
    /// Returns the wire string representation of this state (e.g. `"device"` for [`Self::Online`]).
    pub fn as_str(self) -> &'static str {
        match self {
            DeviceState::Online => "device",
            DeviceState::Offline => "offline",
            DeviceState::Bootloader => "bootloader",
            DeviceState::Host => "host",
            DeviceState::Recovery => "recovery",
            DeviceState::Rescue => "rescue",
            DeviceState::NoPermissions => "no permissions",
            DeviceState::Sideload => "sideload",
            DeviceState::Unauthorized => "unauthorized",
            DeviceState::Authorizing => "authorizing",
            DeviceState::Connecting => "connecting",
            DeviceState::Unknown => "unknown",
            DeviceState::Fastbootd => "fastbootd",
            DeviceState::Detached => "detached",
            DeviceState::Disconnected => "[disconnected]",
        }
    }

    /// Parses a device state string, returning `None` if unrecognized.
    pub fn parse_state_or_none(state: &str) -> Option<Self> {
        match state {
            "device" => Some(DeviceState::Online),
            "offline" => Some(DeviceState::Offline),
            "bootloader" => Some(DeviceState::Bootloader),
            "host" => Some(DeviceState::Host),
            "recovery" => Some(DeviceState::Recovery),
            "rescue" => Some(DeviceState::Rescue),
            "no permissions" => Some(DeviceState::NoPermissions),
            "sideload" => Some(DeviceState::Sideload),
            "unauthorized" => Some(DeviceState::Unauthorized),
            "authorizing" => Some(DeviceState::Authorizing),
            "connecting" => Some(DeviceState::Connecting),
            "unknown" => Some(DeviceState::Unknown),
            "fastbootd" => Some(DeviceState::Fastbootd),
            "detached" => Some(DeviceState::Detached),
            "[disconnected]" => Some(DeviceState::Disconnected),
            _ => None,
        }
    }

    /// Parses a device state string, mapping unrecognized values to [`DeviceState::Unknown`].
    pub fn parse_state(state: &str) -> Self {
        Self::parse_state_or_none(state).unwrap_or(DeviceState::Unknown)
    }
}

/// Connection type between a device and the ADB server.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum DeviceConnectionType {
    Usb,
    Socket,
}

/// Wire format requested for `host:devices` / `host:track-devices`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default)]
pub enum DeviceInfoFormat {
    #[default]
    Short,
    Long,
    BinaryProto,
}

/// Device metadata returned by `AdbHostServices::devices` and `track_devices`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DeviceInfo {
    pub serial_number: String,
    pub device_state: DeviceState,
    pub product: Option<String>,
    pub model: Option<String>,
    pub device: Option<String>,
    pub transport_id: Option<String>,
    pub connection_type: Option<DeviceConnectionType>,
    pub negotiated_speed: Option<i64>,
    pub max_speed: Option<i64>,
    pub additional_fields: BTreeMap<String, String>,
}

impl DeviceInfo {
    /// Returns the raw state string as reported by ADB (preserving unrecognized values).
    pub fn device_state_string(&self) -> &str {
        self.additional_fields
            .get(RAW_DEVICE_STATE_VALUE_KEY)
            .map(String::as_str)
            .unwrap_or_else(|| self.device_state.as_str())
    }

    /// Constructs a [`DeviceInfo`] from parsed text fields, preserving unrecognized state strings
    /// under [`RAW_DEVICE_STATE_VALUE_KEY`] in `additional_fields` to match Kotlin `adblib`.
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_parser_values(
        serial_number: String,
        raw_device_state: &str,
        product: Option<String>,
        model: Option<String>,
        device: Option<String>,
        transport_id: Option<String>,
        connection_type: Option<DeviceConnectionType>,
        negotiated_speed: Option<i64>,
        max_speed: Option<i64>,
        mut additional_fields: BTreeMap<String, String>,
    ) -> Self {
        let device_state = match DeviceState::parse_state_or_none(raw_device_state) {
            Some(state) => state,
            None => {
                additional_fields
                    .insert(RAW_DEVICE_STATE_VALUE_KEY.to_string(), raw_device_state.to_string());
                DeviceState::Unknown
            }
        };
        Self {
            serial_number,
            device_state,
            product,
            model,
            device,
            transport_id,
            connection_type,
            negotiated_speed,
            max_speed,
            additional_fields,
        }
    }
}

/// A parse error collected for a single unrecognized line in a [`ListWithErrors`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ErrorLine {
    pub message: String,
    pub line_index: usize,
    pub raw_line_text: String,
}

/// Parsed list of entries alongside any per-line parse errors.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ListWithErrors<E> {
    pub entries: Vec<E>,
    pub errors: Vec<ErrorLine>,
}

impl<E> Default for ListWithErrors<E> {
    fn default() -> Self {
        Self { entries: Vec::new(), errors: Vec::new() }
    }
}

impl<E> ListWithErrors<E> {
    pub fn new(entries: Vec<E>, errors: Vec<ErrorLine>) -> Self {
        Self { entries, errors }
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    pub fn len(&self) -> usize {
        self.entries.len()
    }
}

/// List of devices returned by `AdbHostServices::devices` / `track_devices`.
pub type DeviceList = ListWithErrors<DeviceInfo>;

/// Abstraction over a device network address, typically `host:port`.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct DeviceAddress(pub String);

impl DeviceAddress {
    pub fn new(address: impl Into<String>) -> Self {
        Self(address.into())
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl fmt::Display for DeviceAddress {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

impl From<String> for DeviceAddress {
    fn from(s: String) -> Self {
        Self(s)
    }
}

impl From<&str> for DeviceAddress {
    fn from(s: &str) -> Self {
        Self(s.to_string())
    }
}

/// Format specification of a socket used in `forward` / `reverse` commands.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub enum SocketSpec {
    Tcp(i32),
    VSock { cid: i32, port: i32 },
    AcceptFd(i32),
    Local(String),
    LocalAbstract(String),
    LocalReserved(String),
    LocalFileSystem(String),
    Jdwp(i32),
    Service(String),
    PassThrough(String),
}

impl SocketSpec {
    /// Returns the ADB wire string for this socket specification.
    pub fn to_query_string(&self) -> String {
        match self {
            SocketSpec::Tcp(port) => format!("tcp:{port}"),
            SocketSpec::VSock { cid, port } => format!("vsock:{cid}:{port}"),
            SocketSpec::AcceptFd(fd) => format!("acceptfd:{fd}"),
            SocketSpec::Local(path) => format!("local:{path}"),
            SocketSpec::LocalAbstract(name) => format!("localabstract:{name}"),
            SocketSpec::LocalReserved(name) => format!("localreserved:{name}"),
            SocketSpec::LocalFileSystem(name) => format!("localfilesystem:{name}"),
            SocketSpec::Jdwp(pid) => format!("jdwp:{pid}"),
            SocketSpec::Service(service) => service.clone(),
            SocketSpec::PassThrough(raw) => raw.clone(),
        }
    }

    /// Parses an ADB socket specification string, mirroring Kotlin's `SocketSpec.fromQueryString`.
    pub fn from_query_string(value: &str) -> Self {
        let Some((prefix, suffix)) = value.split_once(':') else {
            return SocketSpec::PassThrough(value.to_string());
        };
        match prefix {
            "tcp" => suffix
                .parse::<i32>()
                .map(SocketSpec::Tcp)
                .unwrap_or_else(|_| SocketSpec::PassThrough(value.to_string())),
            "vsock" => {
                if let Some((cid_str, port_str)) = suffix.split_once(':')
                    && let (Ok(cid), Ok(port)) = (cid_str.parse::<i32>(), port_str.parse::<i32>())
                {
                    return SocketSpec::VSock { cid, port };
                }
                SocketSpec::PassThrough(value.to_string())
            }
            "acceptfd" => suffix
                .parse::<i32>()
                .map(SocketSpec::AcceptFd)
                .unwrap_or_else(|_| SocketSpec::PassThrough(value.to_string())),
            "local" => SocketSpec::Local(suffix.to_string()),
            "localabstract" => SocketSpec::LocalAbstract(suffix.to_string()),
            "localreserved" => SocketSpec::LocalReserved(suffix.to_string()),
            "localfilesystem" => SocketSpec::LocalFileSystem(suffix.to_string()),
            "jdwp" => suffix
                .parse::<i32>()
                .map(SocketSpec::Jdwp)
                .unwrap_or_else(|_| SocketSpec::PassThrough(value.to_string())),
            _ => SocketSpec::PassThrough(value.to_string()),
        }
    }
}

impl fmt::Display for SocketSpec {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "socket-spec: {}", self.to_query_string())
    }
}

/// Entry returned by `AdbHostServices::list_forward`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ForwardSocketInfo {
    pub device_serial: String,
    pub local: SocketSpec,
    pub remote: SocketSpec,
}

/// List of forwarded sockets returned by `AdbHostServices::list_forward`.
pub type ForwardSocketList = ListWithErrors<ForwardSocketInfo>;

/// USB backend reported by `host:server-status`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default)]
pub enum UsbBackend {
    #[default]
    Unknown,
    Libusb,
    Native,
    UsbDisabled,
    Libadbusb,
}

/// mDNS backend reported by `host:server-status`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default)]
pub enum MdnsBackend {
    #[default]
    Unknown,
    Bonjour,
    Openscreen,
    Libadbmdns,
    MdnsDisabled,
}

/// Status of the ADB server returned by `AdbHostServices::server_status`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ServerStatus {
    pub usb_backend: UsbBackend,
    pub usb_backend_forced: bool,
    pub mdns_backend: MdnsBackend,
    pub mdns_backend_forced: bool,
    pub version: String,
    pub build: String,
    pub absolute_log_path: String,
    pub absolute_executable_path: String,
    pub os: String,
    pub trace_level: Option<String>,
    pub burst_mode: Option<bool>,
    pub mdns_enabled: Option<bool>,
    pub keystore_path: Option<String>,
    pub known_hosts_path: Option<String>,
}

/// Whether mDNS is enabled on the ADB host (`host:mdns:check`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum MdnsStatus {
    Enabled,
    Disabled,
}

/// Result of `AdbHostServices::mdns_check`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MdnsCheckResult {
    pub status: MdnsStatus,
    pub raw_text: String,
}

/// Entry returned by `AdbHostServices::mdns_services`.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct MdnsServiceInfo {
    pub instance_name: String,
    pub service_name: String,
    pub device_address: DeviceAddress,
}

/// List of mDNS services returned by `AdbHostServices::mdns_services`.
pub type MdnsServiceList = ListWithErrors<MdnsServiceInfo>;

/// Qualified mDNS service instance name from `host:track-mdns-services`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ServiceInstanceName {
    pub instance: String,
    pub service: String,
    pub domain: String,
}

/// Detailed mDNS service metadata from `host:track-mdns-services`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MdnsTrackServiceInfo {
    pub service_instance_name: ServiceInstanceName,
    pub ipv4: String,
    pub ipv6: Vec<String>,
    pub port: i32,
    pub device_model: Option<String>,
    pub build_version_sdk_full: Option<String>,
    pub given_name: Option<String>,
    pub serial: Option<String>,
    pub mdns_service_version: Option<String>,
    pub hostname: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MdnsTcpService {
    pub mdns_service: MdnsTrackServiceInfo,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MdnsTlsService {
    pub service: MdnsTrackServiceInfo,
    pub known_device: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MdnsPairingService {
    pub mdns_service: MdnsTrackServiceInfo,
}

/// Snapshot emitted by `AdbHostServices::track_mdns_services`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MdnsServices {
    pub tcp_mdns_services: Vec<MdnsTcpService>,
    pub tls_mdns_services: Vec<MdnsTlsService>,
    pub pairing_mdns_services: Vec<MdnsPairingService>,
}

/// Result of `AdbHostServices::pair`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PairResult {
    pub success: bool,
    pub raw_text: String,
    pub device_address: Option<DeviceAddress>,
    pub service_guid: Option<String>,
}

/// Target device state for `AdbHostServices::wait_for`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum WaitForState {
    Online,
    Recovery,
    Rescue,
    Sideload,
    Bootloader,
    Any,
    Disconnect,
}

impl WaitForState {
    pub fn to_query_string(self) -> &'static str {
        match self {
            WaitForState::Online => "device",
            WaitForState::Recovery => "recovery",
            WaitForState::Rescue => "rescue",
            WaitForState::Sideload => "sideload",
            WaitForState::Bootloader => "bootloader",
            WaitForState::Any => "any",
            WaitForState::Disconnect => "disconnect",
        }
    }
}

/// Target transport filter for `AdbHostServices::wait_for`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default)]
pub enum WaitForTransport {
    Usb,
    Local,
    #[default]
    Any,
}

impl WaitForTransport {
    pub fn to_query_string(self) -> &'static str {
        match self {
            WaitForTransport::Usb => "usb",
            WaitForTransport::Local => "local",
            WaitForTransport::Any => "any",
        }
    }
}

/// Well-known ADB host and daemon feature identifiers, mirroring Kotlin `AdbFeatures`.
pub mod features {
    pub const ABB: &str = "abb";
    pub const ABB_EXEC: &str = "abb_exec";
    pub const SHELL_V2: &str = "shell_v2";
    pub const STAT_V2: &str = "stat_v2";
    pub const LS_V2: &str = "ls_v2";
    pub const DEVICE_LIST_BINARY_PROTO: &str = "devicetracker_proto_format";
    pub const TRACK_APP: &str = "track_app";
    pub const APP_INFO: &str = "app_info";
    pub const SERVER_STATUS: &str = "server_status";
    pub const TRACK_MDNS_SERVICE: &str = "track_mdns";
    pub const SENDRECV_V2: &str = "sendrecv_v2";
    pub const SENDRECV_V2_BROTLI: &str = "sendrecv_v2_brotli";
    pub const SENDRECV_V2_LZ4: &str = "sendrecv_v2_lz4";
    pub const SENDRECV_V2_ZSTD: &str = "sendrecv_v2_zstd";
    pub const SENDRECV_V2_DRY_RUN_SEND: &str = "sendrecv_v2_dry_run_send";
}
