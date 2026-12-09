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

//! Sans-IO parsers for `host:devices`, `host:devices-l`, and `host:track-devices-proto-binary`.

use std::collections::BTreeMap;

use adb_server_proto_rust_proto::{ConnectionState, ConnectionType, Devices};
use protobuf::Parse;

use crate::error::{AdbError, Result};
use crate::types::{
    DeviceConnectionType, DeviceInfo, DeviceInfoFormat, DeviceList, DeviceState, ErrorLine,
};

const NO_SERIAL: &str = "(no serial number)";

/// Parses the text output of `host:devices` (`Short`) or `host:devices-l` (`Long`).
pub fn parse_devices_text(response_text: &str, format: DeviceInfoFormat) -> Result<DeviceList> {
    match format {
        DeviceInfoFormat::Short => Ok(parse_text_lines(response_text, parse_one_short_line)),
        DeviceInfoFormat::Long => Ok(parse_text_lines(response_text, parse_one_long_line)),
        DeviceInfoFormat::BinaryProto => Err(AdbError::InvalidArgument(
            "parse_devices_text does not support DeviceInfoFormat::BinaryProto".to_string(),
        )),
    }
}

/// Parses a binary protobuf payload from `host:track-devices-proto-binary`.
pub fn parse_devices_proto(bytes: &[u8]) -> Result<DeviceList> {
    let devices = Devices::parse(bytes)
        .map_err(|e| AdbError::ProtoDecode(format!("Failed to parse Devices protobuf: {e}")))?;

    let mut entries = Vec::with_capacity(devices.device().len());
    for dev in devices.device().iter() {
        let connection_type = match dev.connection_type() {
            ConnectionType::Usb => DeviceConnectionType::Usb,
            _ => DeviceConnectionType::Socket,
        };
        entries.push(DeviceInfo {
            serial_number: String::from_utf8_lossy(dev.serial().as_bytes()).into_owned(),
            device_state: map_proto_state(dev.state()),
            product: Some(String::from_utf8_lossy(dev.product().as_bytes()).into_owned()),
            model: Some(String::from_utf8_lossy(dev.model().as_bytes()).into_owned()),
            device: Some(String::from_utf8_lossy(dev.device().as_bytes()).into_owned()),
            transport_id: Some(dev.transport_id().to_string()),
            connection_type: Some(connection_type),
            negotiated_speed: Some(dev.negotiated_speed()),
            max_speed: Some(dev.max_speed()),
            additional_fields: BTreeMap::new(),
        });
    }

    Ok(DeviceList::new(entries, Vec::new()))
}

fn map_proto_state(state: ConnectionState) -> DeviceState {
    match state {
        ConnectionState::Connecting => DeviceState::Connecting,
        ConnectionState::Authorizing => DeviceState::Authorizing,
        ConnectionState::Unauthorized => DeviceState::Unauthorized,
        ConnectionState::Nopermission => DeviceState::NoPermissions,
        ConnectionState::Detached => DeviceState::Detached,
        ConnectionState::Offline => DeviceState::Offline,
        ConnectionState::Bootloader => DeviceState::Bootloader,
        ConnectionState::Device => DeviceState::Online,
        ConnectionState::Host => DeviceState::Host,
        ConnectionState::Recovery => DeviceState::Recovery,
        ConnectionState::Sideload => DeviceState::Sideload,
        ConnectionState::Rescue => DeviceState::Rescue,
        _ => DeviceState::Unknown,
    }
}

fn parse_text_lines<F>(response_text: &str, mut line_parser: F) -> DeviceList
where
    F: FnMut(&mut Vec<DeviceInfo>, &mut Vec<ErrorLine>, usize, &str),
{
    let mut entries = Vec::new();
    let mut errors = Vec::new();
    if response_text.is_empty() {
        return DeviceList::new(entries, errors);
    }

    for (line_index, line) in response_text.split('\n').enumerate() {
        if !line.is_empty() {
            line_parser(&mut entries, &mut errors, line_index, line);
        }
    }
    DeviceList::new(entries, errors)
}

/// Java regex `\s` is `[ \t\n\x0B\f\r]` (ASCII whitespace + VT `\x0B`).
fn is_java_whitespace(b: u8) -> bool {
    matches!(b, b' ' | b'\t' | b'\n' | 0x0B | 0x0C | b'\r')
}

/// Java regex `\w` (default ASCII mode) is `[a-zA-Z_0-9]`.
fn is_java_word_byte(b: u8) -> bool {
    b.is_ascii_alphanumeric() || b == b'_'
}

fn push_error(errors: &mut Vec<ErrorLine>, message: &str, line_index: usize, line: &str) {
    errors.push(ErrorLine {
        message: message.to_string(),
        line_index,
        raw_line_text: line.to_string(),
    });
}

/// Matches Kotlin's `SHORT_LINE_PATTERN = ([\S&&[^(]][^\t]*|\(no serial number\))\t(.*)$`.
fn parse_one_short_line(
    entries: &mut Vec<DeviceInfo>,
    errors: &mut Vec<ErrorLine>,
    line_index: usize,
    line: &str,
) {
    let Some((raw_serial, device_state)) = line.split_once('\t') else {
        push_error(errors, "Device line format is not recognized", line_index, line);
        return;
    };

    let valid_serial_token = if raw_serial == NO_SERIAL {
        true
    } else {
        raw_serial.as_bytes().first().is_some_and(|&b| !is_java_whitespace(b) && b != b'(')
    };
    if !valid_serial_token {
        push_error(errors, "Device line format is not recognized", line_index, line);
        return;
    }

    let serial = raw_serial.trim();
    if serial.is_empty() || serial == NO_SERIAL {
        push_error(errors, "Device serial number is empty", line_index, line);
        return;
    }
    if device_state.is_empty() {
        push_error(errors, "Device state is empty", line_index, line);
        return;
    }

    entries.push(DeviceInfo::from_parser_values(
        serial.to_string(),
        device_state,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        BTreeMap::new(),
    ));
}

/// Matches Kotlin's `LONG_LINE_PATTERN = ([\S&&[^(]]\S*|\(no serial number\))\s+(\S+)\s*(.*)$`
/// followed by scanning the full line with `(\w+):(\w+)`.
fn parse_one_long_line(
    entries: &mut Vec<DeviceInfo>,
    errors: &mut Vec<ErrorLine>,
    line_index: usize,
    line: &str,
) {
    let bytes = line.as_bytes();
    let serial_end = if line.starts_with(NO_SERIAL) {
        NO_SERIAL.len()
    } else if bytes.first().is_some_and(|&b| !is_java_whitespace(b) && b != b'(') {
        bytes.iter().position(|&b| is_java_whitespace(b)).unwrap_or(bytes.len())
    } else {
        push_error(errors, "Device line format is not recognized", line_index, line);
        return;
    };

    let raw_serial = &line[..serial_end];
    let after_serial = &bytes[serial_end..];
    let ws_len = after_serial.iter().take_while(|&&b| is_java_whitespace(b)).count();
    if ws_len == 0 {
        push_error(errors, "Device line format is not recognized", line_index, line);
        return;
    }

    let state_start = serial_end + ws_len;
    let state_len = bytes[state_start..].iter().take_while(|&&b| !is_java_whitespace(b)).count();
    if state_len == 0 {
        push_error(errors, "Device line format is not recognized", line_index, line);
        return;
    }

    let serial = raw_serial.trim();
    if serial.is_empty() || serial == NO_SERIAL {
        push_error(errors, "Device serial number is empty", line_index, line);
        return;
    }

    let device_state = &line[state_start..state_start + state_len];
    if device_state.is_empty() {
        push_error(errors, "Device state is empty", line_index, line);
        return;
    }

    let mut product = None;
    let mut model = None;
    let mut device = None;
    let mut transport_id = None;
    let mut more_fields = BTreeMap::new();

    // Match Kotlin's `Pattern.compile("(\\w+):(\\w+)").matcher(lineText).find()`.
    let mut pos = 0;
    while pos < bytes.len() {
        if !is_java_word_byte(bytes[pos]) {
            pos += 1;
            continue;
        }
        let name_start = pos;
        while pos < bytes.len() && is_java_word_byte(bytes[pos]) {
            pos += 1;
        }
        let name_end = pos;
        if pos < bytes.len() && bytes[pos] == b':' {
            let val_start = pos + 1;
            let mut val_end = val_start;
            while val_end < bytes.len() && is_java_word_byte(bytes[val_end]) {
                val_end += 1;
            }
            if val_end > val_start {
                let name = &line[name_start..name_end];
                let value = line[val_start..val_end].to_string();
                match name {
                    "product" => product = Some(value),
                    "model" => model = Some(value),
                    "device" => device = Some(value),
                    "transport_id" => transport_id = Some(value),
                    _ => {
                        more_fields.insert(name.to_string(), value);
                    }
                }
                pos = val_end;
                continue;
            }
        }
    }

    entries.push(DeviceInfo::from_parser_values(
        serial.to_string(),
        device_state,
        product,
        model,
        device,
        transport_id,
        None,
        None,
        None,
        more_fields,
    ));
}
