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

//! Sans-IO ADB wire protocol encoders and parsers.

pub mod app_processes;
pub mod device_props;
pub mod devices;
pub mod forward;
pub mod mdns;
pub mod reverse;
pub mod shell_v2;
pub mod sync;

use crate::error::{AdbError, Result};

/// Standard 4-byte `OKAY` response prefix.
pub const OKAY: &[u8; 4] = b"OKAY";
/// Standard 4-byte `FAIL` response prefix.
pub const FAIL: &[u8; 4] = b"FAIL";

/// Maximum byte length encodable as a 4-hex-digit ADB service length prefix.
pub const MAX_SERVICE_LENGTH: usize = 0xFFFF;

/// Encodes `length` (`0..=0xFFFF`) as 4 uppercase ASCII hexadecimal bytes.
pub fn encode_length_prefix(length: usize) -> Result<[u8; 4]> {
    if length > MAX_SERVICE_LENGTH {
        return Err(AdbError::InvalidArgument(format!(
            "ADB length values are limited to 0..={MAX_SERVICE_LENGTH}, got {length}"
        )));
    }
    const HEX: &[u8; 16] = b"0123456789ABCDEF";
    Ok([
        HEX[(length >> 12) & 0xF],
        HEX[(length >> 8) & 0xF],
        HEX[(length >> 4) & 0xF],
        HEX[length & 0xF],
    ])
}

/// Encodes an ADB service request as `[4 uppercase hex digits][UTF-8 service bytes]`.
pub fn encode_service_request(service: &str) -> Result<Vec<u8>> {
    let payload = service.as_bytes();
    let prefix = encode_length_prefix(payload.len())?;
    let mut out = Vec::with_capacity(4 + payload.len());
    out.extend_from_slice(&prefix);
    out.extend_from_slice(payload);
    Ok(out)
}

/// Parses a 4-byte ASCII hexadecimal length prefix.
pub fn parse_hex_length(bytes: &[u8; 4]) -> Result<usize> {
    let s = std::str::from_utf8(bytes).map_err(|_| {
        AdbError::Protocol(format!(
            "Invalid format for ADB response length (\"{}\")",
            format_byte_dump(bytes, 4)
        ))
    })?;
    let value = i32::from_str_radix(s, 16).map_err(|_| {
        AdbError::Protocol(format!("Invalid format for ADB response length (\"{s}\")"))
    })?;
    if value < 0 {
        return Err(AdbError::Protocol(format!("Negative ADB response length (\"{s}\")")));
    }
    Ok(value as usize)
}

/// Parses the 4-digit hex response returned by `host:version`.
pub fn parse_version(version_str: &str) -> Result<i32> {
    i32::from_str_radix(version_str, 16).map_err(|_| {
        AdbError::Protocol(format!(
            "Invalid ADB response (expected 4 digit hex. number, got \"{version_str}\" instead)"
        ))
    })
}

/// Parses the comma-separated feature list returned by `host:host-features` or `<dev>:features`.
pub fn parse_feature_list(features_str: &str) -> Vec<String> {
    features_str.split(',').map(str::to_string).collect()
}

/// Formats up to `max_count` bytes as hex + printable ASCII for diagnostic messages.
pub fn format_byte_dump(bytes: &[u8], max_count: usize) -> String {
    let count = bytes.len().min(max_count);
    let mut hex = String::with_capacity(count * 2);
    let mut ascii = String::with_capacity(count);
    for &b in &bytes[..count] {
        use std::fmt::Write as _;
        let _ = write!(&mut hex, "{b:02x}");
        let ch = b as char;
        if ch.is_control() {
            ascii.push('.');
        } else {
            ascii.push(ch);
        }
    }
    if bytes.len() > max_count {
        format!("{hex} {ascii} [truncated]")
    } else {
        format!("{hex} {ascii}")
    }
}
