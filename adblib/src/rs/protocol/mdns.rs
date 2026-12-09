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

//! Sans-IO parsers for `host:mdns:check`, `host:mdns:services`, `host:track-mdns-services`,
//! `host:pair`, and `host:server-status`.

use std::collections::HashSet;

use adb_server_proto_rust_proto::{
    AdbServerStatus, MdnsService as ProtoMdnsService, MdnsServices as ProtoMdnsServices,
    adb_server_status,
};
use protobuf::Parse;

use crate::error::{AdbError, Result};
use crate::types::{
    DeviceAddress, ErrorLine, MdnsBackend, MdnsCheckResult, MdnsPairingService, MdnsServiceInfo,
    MdnsServiceList, MdnsServices, MdnsStatus, MdnsTcpService, MdnsTlsService,
    MdnsTrackServiceInfo, PairResult, ServerStatus, ServiceInstanceName, UsbBackend,
};

/// Parses the output of `host:mdns:check`, matching Kotlin's `MdnsCheckParser`.
pub fn parse_mdns_check(text: &str) -> MdnsCheckResult {
    for line in text.split('\n') {
        if line.starts_with("mdns daemon version") {
            return MdnsCheckResult { status: MdnsStatus::Enabled, raw_text: line.to_string() };
        }
    }
    MdnsCheckResult { status: MdnsStatus::Disabled, raw_text: text.to_string() }
}

/// Parses the output of `host:mdns:services`, matching Kotlin's `MdnsServiceListParser`.
pub fn parse_mdns_services_text(text: &str) -> MdnsServiceList {
    let mut entries = Vec::new();
    let mut errors = Vec::new();
    let mut seen: HashSet<MdnsServiceInfo> = HashSet::new();

    for (line_index, line) in text.split('\n').enumerate() {
        if line.trim().is_empty() {
            continue;
        }
        let Some((instance, service, addr)) = find_three_tab_separated_tokens(line) else {
            errors.push(ErrorLine {
                message: "mDNS service entry format not recognized".to_string(),
                line_index,
                raw_line_text: line.to_string(),
            });
            continue;
        };

        let info = MdnsServiceInfo {
            instance_name: instance.to_string(),
            service_name: service.to_string(),
            device_address: DeviceAddress::new(addr),
        };

        // Ignore erroneous IP address "0.0.0.0" (see b/390429989).
        if info.device_address.as_str().starts_with("0.0.0.0:") {
            errors.push(ErrorLine {
                message: "Invalid IP address `0.0.0.0` detected".to_string(),
                line_index,
                raw_line_text: line.to_string(),
            });
            continue;
        }

        if !seen.insert(info.clone()) {
            errors.push(ErrorLine {
                message: "Duplicate mDNS service entry detected".to_string(),
                line_index,
                raw_line_text: line.to_string(),
            });
            continue;
        }

        entries.push(info);
    }

    MdnsServiceList::new(entries, errors)
}

/// Matches Kotlin's `Regex("([^\t]+)\t([^\t]+)\t([^\t]+)").find(line)`.
fn find_three_tab_separated_tokens(line: &str) -> Option<(&str, &str, &str)> {
    let bytes = line.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'\t' {
            i += 1;
            continue;
        }
        let s1_start = i;
        while i < bytes.len() && bytes[i] != b'\t' {
            i += 1;
        }
        let s1_end = i;
        if i >= bytes.len() || bytes[i] != b'\t' {
            break;
        }
        let after_tab1 = i + 1;
        if after_tab1 >= bytes.len() || bytes[after_tab1] == b'\t' {
            i = after_tab1;
            continue;
        }
        let s2_start = after_tab1;
        let mut j = s2_start;
        while j < bytes.len() && bytes[j] != b'\t' {
            j += 1;
        }
        let s2_end = j;
        if j >= bytes.len() || bytes[j] != b'\t' {
            i = j;
            continue;
        }
        let after_tab2 = j + 1;
        if after_tab2 >= bytes.len() || bytes[after_tab2] == b'\t' {
            i = s2_start;
            continue;
        }
        let s3_start = after_tab2;
        let mut k = s3_start;
        while k < bytes.len() && bytes[k] != b'\t' {
            k += 1;
        }
        return Some((&line[s1_start..s1_end], &line[s2_start..s2_end], &line[s3_start..k]));
    }
    None
}

/// Parses a binary `MdnsServices` protobuf payload from `host:track-mdns-services`.
pub fn parse_mdns_services_proto(bytes: &[u8]) -> Result<MdnsServices> {
    let mdns = ProtoMdnsServices::parse(bytes).map_err(|e| {
        AdbError::ProtoDecode(format!("Failed to parse MdnsServices protobuf: {e}"))
    })?;

    let tcp_mdns_services = mdns
        .tcp()
        .iter()
        .map(|item| MdnsTcpService { mdns_service: proto_mdns_service_to_info(item.service()) })
        .collect();
    let tls_mdns_services = mdns
        .tls()
        .iter()
        .map(|item| MdnsTlsService {
            service: proto_mdns_service_to_info(item.service()),
            known_device: item.known_device(),
        })
        .collect();
    let pairing_mdns_services = mdns
        .pair()
        .iter()
        .map(|item| MdnsPairingService { mdns_service: proto_mdns_service_to_info(item.service()) })
        .collect();

    Ok(MdnsServices { tcp_mdns_services, tls_mdns_services, pairing_mdns_services })
}

fn proto_mdns_service_to_info(s: protobuf::View<'_, ProtoMdnsService>) -> MdnsTrackServiceInfo {
    MdnsTrackServiceInfo {
        service_instance_name: ServiceInstanceName {
            instance: String::from_utf8_lossy(s.instance().as_bytes()).into_owned(),
            service: String::from_utf8_lossy(s.service().as_bytes()).into_owned(),
            domain: String::from_utf8_lossy(s.domain().as_bytes()).into_owned(),
        },
        ipv4: String::from_utf8_lossy(s.ipv4().as_bytes()).into_owned(),
        ipv6: s
            .ipv6()
            .iter()
            .map(|ip| String::from_utf8_lossy(ip.as_bytes()).into_owned())
            .collect(),
        port: s.port() as i32,
        device_model: s
            .device_model_opt()
            .map(|v| String::from_utf8_lossy(v.as_bytes()).into_owned()),
        build_version_sdk_full: s
            .build_version_sdk_full_opt()
            .map(|v| String::from_utf8_lossy(v.as_bytes()).into_owned()),
        given_name: s.given_name_opt().map(|v| String::from_utf8_lossy(v.as_bytes()).into_owned()),
        serial: s.serial_opt().map(|v| String::from_utf8_lossy(v.as_bytes()).into_owned()),
        mdns_service_version: s
            .mdns_service_version_opt()
            .map(|v| String::from_utf8_lossy(v.as_bytes()).into_owned()),
        hostname: s.hostname_opt().map(|v| String::from_utf8_lossy(v.as_bytes()).into_owned()),
    }
}

/// Parses the response text of `host:pair`, matching Kotlin's
/// `Regex("Successfully paired to (.*) \\[guid=([^]]*)]").find(outputString)`.
pub fn parse_pair_result(output: &str) -> PairResult {
    const PREFIX: &str = "Successfully paired to ";
    const GUID_MARKER: &str = " [guid=";

    // Java Regex `.` does not match line terminators (`\n`, `\r`), so scan line-by-line.
    for line in output.split(['\n', '\r']) {
        if let Some(prefix_idx) = line.find(PREFIX) {
            let after_prefix = &line[prefix_idx + PREFIX.len()..];
            // Greedy `(.*)` matches the rightmost ` [guid=` that has a closing `]`.
            let mut search_end = after_prefix.len();
            while let Some(marker_idx) = after_prefix[..search_end].rfind(GUID_MARKER) {
                let guid_start = marker_idx + GUID_MARKER.len();
                if let Some(close_rel) = after_prefix[guid_start..].find(']') {
                    let addr = &after_prefix[..marker_idx];
                    let guid = &after_prefix[guid_start..guid_start + close_rel];
                    return PairResult {
                        success: true,
                        raw_text: output.to_string(),
                        device_address: Some(DeviceAddress::new(addr)),
                        service_guid: Some(guid.to_string()),
                    };
                }
                search_end = marker_idx;
            }
        }
    }

    PairResult {
        success: false,
        raw_text: output.to_string(),
        device_address: None,
        service_guid: None,
    }
}

/// Parses the binary `AdbServerStatus` protobuf payload from `host:server-status`.
pub fn parse_server_status(bytes: &[u8]) -> Result<ServerStatus> {
    let status = AdbServerStatus::parse(bytes).map_err(|e| {
        AdbError::ProtoDecode(format!("Failed to parse AdbServerStatus protobuf: {e}"))
    })?;

    let usb_backend = match status.usb_backend() {
        adb_server_status::UsbBackend::Native => UsbBackend::Native,
        adb_server_status::UsbBackend::Libusb => UsbBackend::Libusb,
        adb_server_status::UsbBackend::UsbDisabled => UsbBackend::UsbDisabled,
        adb_server_status::UsbBackend::Libadbusb => UsbBackend::Libadbusb,
        _ => UsbBackend::Unknown,
    };

    let mdns_backend = match status.mdns_backend() {
        adb_server_status::MdnsBackend::Bonjour => MdnsBackend::Bonjour,
        adb_server_status::MdnsBackend::Openscreen => MdnsBackend::Openscreen,
        adb_server_status::MdnsBackend::Libadbmdns => MdnsBackend::Libadbmdns,
        adb_server_status::MdnsBackend::MdnsDisabled => MdnsBackend::MdnsDisabled,
        _ => MdnsBackend::Unknown,
    };

    // Match Kotlin AdbHostServicesImpl.serverStatus(): passes proto getters directly
    // (producing default "" / false wrapped in Some(...) even when unset on the wire).
    Ok(ServerStatus {
        usb_backend,
        usb_backend_forced: status.usb_backend_forced(),
        mdns_backend,
        mdns_backend_forced: status.mdns_backend_forced(),
        version: String::from_utf8_lossy(status.version().as_bytes()).into_owned(),
        build: String::from_utf8_lossy(status.build().as_bytes()).into_owned(),
        absolute_log_path: String::from_utf8_lossy(status.log_absolute_path().as_bytes())
            .into_owned(),
        absolute_executable_path: String::from_utf8_lossy(
            status.executable_absolute_path().as_bytes(),
        )
        .into_owned(),
        os: String::from_utf8_lossy(status.os().as_bytes()).into_owned(),
        trace_level: Some(String::from_utf8_lossy(status.trace_level().as_bytes()).into_owned()),
        burst_mode: Some(status.burst_mode()),
        mdns_enabled: Some(status.mdns_enabled()),
        keystore_path: Some(
            String::from_utf8_lossy(status.keystore_path().as_bytes()).into_owned(),
        ),
        known_hosts_path: Some(
            String::from_utf8_lossy(status.known_hosts_path().as_bytes()).into_owned(),
        ),
    })
}
