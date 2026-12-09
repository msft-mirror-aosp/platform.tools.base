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
