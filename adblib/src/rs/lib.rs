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

//! Synchronous Rust port of `adblib` (see `docs/rust-port-plan.md`).

#![forbid(unsafe_code)]

pub mod channel;
pub mod config;
pub mod error;
pub mod host_services;
pub mod protocol;
pub mod server_controller;
pub mod session;
pub mod types;

pub use adb_server_proto_rust_proto as proto;
pub use channel::{
    AdbChannel, AdbServerSocket, CancelHandle, ChannelProvider, LocalHostChannelProvider,
};
pub use config::{AdbConfig, DEFAULT_BUFFER_SIZE};
pub use error::{AdbError, Result};
pub use host_services::{AdbHostServices, DeviceTrackerIter, MdnsServicesTrackerIter};
pub use server_controller::{
    AdbServerConfiguration, AdbServerController, AdbServerStartup,
    ChannelProviderWithServerStartup, DEFAULT_ADB_HOST_PORT, DefaultAdbServerStartup,
    ProcessResult, ProcessRunner, SystemProcessRunner, find_adb_on_path, find_adb_on_path_with,
};
pub use session::AdbSession;
pub use types::{
    DeviceAddress, DeviceConnectionType, DeviceInfo, DeviceInfoFormat, DeviceList, DeviceSelector,
    DeviceSelectorKind, DeviceState, ErrorLine, ForwardSocketInfo, ForwardSocketList,
    ListWithErrors, MdnsBackend, MdnsCheckResult, MdnsPairingService, MdnsServiceInfo,
    MdnsServiceList, MdnsServices, MdnsStatus, MdnsTcpService, MdnsTlsService,
    MdnsTrackServiceInfo, PairResult, RAW_DEVICE_STATE_VALUE_KEY, ServerStatus,
    ServiceInstanceName, SocketSpec, UsbBackend, WaitForState, WaitForTransport, features,
};

#[cfg(test)]
mod tests {
    use std::io::Write;
    use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpListener, TcpStream};
    use std::thread;
    use std::time::{Duration, Instant};

    use adb_server_proto_rust_proto::{
        AdbServerStatus, ConnectionState, ConnectionType, Device, Devices,
    };
    use protobuf::prelude::*;

    use super::*;
    use crate::protocol::devices::{parse_devices_proto, parse_devices_text};
    use crate::protocol::{
        encode_length_prefix, encode_service_request, format_byte_dump, parse_feature_list,
        parse_hex_length, parse_version,
    };

    #[test]
    fn encode_and_decode_length_prefix() {
        assert_eq!(encode_length_prefix(0).unwrap(), *b"0000");
        assert_eq!(encode_length_prefix(12).unwrap(), *b"000C");
        assert_eq!(encode_length_prefix(1000).unwrap(), *b"03E8");
        assert_eq!(encode_length_prefix(0xFFFF).unwrap(), *b"FFFF");
        assert!(matches!(encode_length_prefix(0x10000), Err(AdbError::InvalidArgument(_))));

        assert_eq!(parse_hex_length(b"0000").unwrap(), 0);
        assert_eq!(parse_hex_length(b"03e8").unwrap(), 1000);
        assert_eq!(parse_hex_length(b"03E8").unwrap(), 1000);
        assert_eq!(parse_hex_length(b"FFFF").unwrap(), 0xFFFF);
        assert!(matches!(parse_hex_length(b"ZZZZ"), Err(AdbError::Protocol(_))));
        assert!(matches!(parse_hex_length(b"-001"), Err(AdbError::Protocol(_))));
    }

    #[test]
    fn encode_service_request_formats_wire_bytes() {
        assert_eq!(encode_service_request("host:version").unwrap(), b"000Chost:version");
    }

    #[test]
    fn parse_version_handles_valid_and_invalid_hex() {
        assert_eq!(parse_version("0029").unwrap(), 41);
        assert_eq!(parse_version("002a").unwrap(), 42);
        assert!(matches!(parse_version("xyz!"), Err(AdbError::Protocol(_))));
    }

    #[test]
    fn parse_feature_list_preserves_comma_split_semantics() {
        assert_eq!(
            parse_feature_list("shell_v2,cmd,abb_exec"),
            vec!["shell_v2", "cmd", "abb_exec"]
        );
        assert_eq!(parse_feature_list(""), vec![""]);
    }

    #[test]
    fn format_byte_dump_truncates_and_masks_control_chars() {
        assert_eq!(format_byte_dump(b"OKAY", 24), "4f4b4159 OKAY");
        assert_eq!(format_byte_dump(b"\x00\nA", 24), "000a41 ..A");
        assert_eq!(format_byte_dump(b"ABCDEF", 3), "414243 ABC [truncated]");
    }

    #[test]
    fn device_selector_prefixes_and_descriptions() {
        let sn = DeviceSelector::from_serial_number("1234");
        assert_eq!(sn.to_string(), "serial-1234");
        assert_eq!(sn.host_prefix(), "host-serial:1234");
        assert_eq!(sn.transport_prefix(), "host:transport:1234");
        assert!(!sn.response_contains_transport_id());
        assert_eq!(sn.short_description(), "device serial #1234");

        let sn_tport = sn.clone().with_transport_id();
        assert_eq!(sn_tport.transport_prefix(), "host:tport:serial:1234");
        assert!(sn_tport.response_contains_transport_id());

        let tid = DeviceSelector::from_transport_id(42).with_transport_id();
        assert_eq!(tid.to_string(), "transport-42");
        assert_eq!(tid.host_prefix(), "host-transport-id:42");
        assert_eq!(tid.transport_prefix(), "host:transport-id:42");
        assert!(!tid.response_contains_transport_id());
        assert_eq!(tid.short_description(), "device transport id 42");

        assert_eq!(DeviceSelector::usb().transport_prefix(), "host:transport-usb");
        assert_eq!(DeviceSelector::usb().with_transport_id().transport_prefix(), "host:tport:usb");
        assert_eq!(DeviceSelector::local().transport_prefix(), "host:transport-local");
        assert_eq!(DeviceSelector::any().transport_prefix(), "host:transport-any");
    }

    #[test]
    fn device_list_short_parser_handles_valid_unknown_and_errors() {
        let input =
            "1234\tdevice\n\n(no serial number)\toffline\n5678\tcustom_state\nbad line\n9999\t\n";
        let list = parse_devices_text(input, DeviceInfoFormat::Short).unwrap();
        assert_eq!(list.entries.len(), 2);
        assert_eq!(list.entries[0].serial_number, "1234");
        assert_eq!(list.entries[0].device_state, DeviceState::Online);
        assert_eq!(list.entries[0].device_state_string(), "device");

        assert_eq!(list.entries[1].serial_number, "5678");
        assert_eq!(list.entries[1].device_state, DeviceState::Unknown);
        assert_eq!(list.entries[1].device_state_string(), "custom_state");
        assert_eq!(
            list.entries[1].additional_fields.get(RAW_DEVICE_STATE_VALUE_KEY),
            Some(&"custom_state".to_string())
        );

        assert_eq!(list.errors.len(), 3);
        assert_eq!(list.errors[0].line_index, 2);
        assert_eq!(list.errors[0].message, "Device serial number is empty");
        assert_eq!(list.errors[1].line_index, 4);
        assert_eq!(list.errors[1].message, "Device line format is not recognized");
        assert_eq!(list.errors[2].line_index, 5);
        assert_eq!(list.errors[2].message, "Device state is empty");
    }

    #[test]
    fn device_list_long_parser_matches_kotlin_field_scanning() {
        let input = "1234 device product:p1 model:m1 device:d1 transport_id:7 extra:val\n\
                     192.168.1.2:5555 offline model:net_m transport_id:9\n\
                     (no serial number) offline transport_id:10\n";
        let list = parse_devices_text(input, DeviceInfoFormat::Long).unwrap();
        assert_eq!(list.entries.len(), 2);
        assert_eq!(list.errors.len(), 1);
        assert_eq!(list.errors[0].line_index, 2);

        let d0 = &list.entries[0];
        assert_eq!(d0.serial_number, "1234");
        assert_eq!(d0.device_state, DeviceState::Online);
        assert_eq!(d0.product.as_deref(), Some("p1"));
        assert_eq!(d0.model.as_deref(), Some("m1"));
        assert_eq!(d0.device.as_deref(), Some("d1"));
        assert_eq!(d0.transport_id.as_deref(), Some("7"));
        assert_eq!(d0.additional_fields.get("extra"), Some(&"val".to_string()));

        // Kotlin's ONE_FIELD_PATTERN scans the full line, matching `2:5555` in `192.168.1.2:5555`.
        let d1 = &list.entries[1];
        assert_eq!(d1.serial_number, "192.168.1.2:5555");
        assert_eq!(d1.device_state, DeviceState::Offline);
        assert_eq!(d1.model.as_deref(), Some("net_m"));
        assert_eq!(d1.transport_id.as_deref(), Some("9"));
        assert_eq!(d1.additional_fields.get("2"), Some(&"5555".to_string()));
    }

    #[test]
    fn device_list_proto_parser_decodes_all_fields() {
        let mut device = Device::new();
        device.set_serial("emulator-5554");
        device.set_state(ConnectionState::Device);
        device.set_product("sdk_gphone64_x86_64");
        device.set_model("sdk_gphone64_x86_64");
        device.set_device("emu64xa");
        device.set_connection_type(ConnectionType::Usb);
        device.set_negotiated_speed(5000);
        device.set_max_speed(10000);
        device.set_transport_id(42);

        let mut devices = Devices::new();
        devices.device_mut().push(device.as_view());
        let bytes = devices.serialize().unwrap();

        let list = parse_devices_proto(&bytes).unwrap();
        assert_eq!(list.entries.len(), 1);
        assert!(list.errors.is_empty());
        let d = &list.entries[0];
        assert_eq!(d.serial_number, "emulator-5554");
        assert_eq!(d.device_state, DeviceState::Online);
        assert_eq!(d.product.as_deref(), Some("sdk_gphone64_x86_64"));
        assert_eq!(d.model.as_deref(), Some("sdk_gphone64_x86_64"));
        assert_eq!(d.device.as_deref(), Some("emu64xa"));
        assert_eq!(d.transport_id.as_deref(), Some("42"));
        assert_eq!(d.connection_type, Some(DeviceConnectionType::Usb));
        assert_eq!(d.negotiated_speed, Some(5000));
        assert_eq!(d.max_speed, Some(10000));
    }

    #[test]
    fn cancel_handle_unblocks_blocked_read() {
        let listener =
            TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let addr = listener.local_addr().unwrap();

        let server = thread::spawn(move || {
            let (_stream, _) = listener.accept().unwrap();
            // Keep socket open without writing until client cancels and disconnects.
            thread::sleep(Duration::from_secs(2));
        });

        let cancel = CancelHandle::new();
        let stream = TcpStream::connect(addr).unwrap();
        let mut channel = AdbChannel::from_stream(stream, None, cancel.clone()).unwrap();

        let cancel_clone = cancel.clone();
        let canceller = thread::spawn(move || {
            thread::sleep(Duration::from_millis(50));
            cancel_clone.cancel();
        });

        let mut buf = [0u8; 4];
        let res = channel.read_exact_adb(&mut buf);
        assert!(matches!(res, Err(AdbError::Cancelled)), "expected Cancelled, got {res:?}");

        canceller.join().unwrap();
        drop(channel);
        drop(server);
    }

    #[test]
    fn channel_read_respects_deadline_timeout() {
        let listener =
            TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let addr = listener.local_addr().unwrap();

        let _server = thread::spawn(move || {
            let (_stream, _) = listener.accept().unwrap();
            thread::sleep(Duration::from_secs(2));
        });

        let stream = TcpStream::connect(addr).unwrap();
        let mut channel = AdbChannel::from_stream(
            stream,
            Some(Instant::now() + Duration::from_millis(80)),
            CancelHandle::new(),
        )
        .unwrap();

        let mut buf = [0u8; 4];
        let res = channel.read_exact_adb(&mut buf);
        assert!(matches!(res, Err(AdbError::Timeout { .. })), "expected Timeout, got {res:?}");
    }

    #[test]
    fn adb_server_socket_accepts_and_echoes() {
        let server_sock = AdbServerSocket::bind_localhost(0).unwrap();
        let port = server_sock.local_port().unwrap();

        let client = thread::spawn(move || {
            let mut s =
                TcpStream::connect(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), port)).unwrap();
            s.write_all(b"ping").unwrap();
        });

        let mut accepted = server_sock.accept(CancelHandle::new()).unwrap();
        let mut buf = [0u8; 4];
        accepted.read_exact_adb(&mut buf).unwrap();
        assert_eq!(&buf, b"ping");
        client.join().unwrap();
    }

    #[test]
    fn closed_session_rejects_host_calls() {
        let session = AdbSession::connect_localhost(1);
        session.close();
        assert!(session.is_closed());
        assert!(matches!(session.host().version(), Err(AdbError::ClosedSession)));
        assert!(matches!(session.host().host_features(), Err(AdbError::ClosedSession)));
        assert!(matches!(
            session.host().devices(DeviceInfoFormat::Short),
            Err(AdbError::ClosedSession)
        ));
    }

    #[test]
    fn round_trip_server_status_optional_fields() {
        let mut status = AdbServerStatus::new();
        status.set_version("35.0.2");
        status.set_mdns_enabled(true);

        let bytes = status.serialize().expect("serialize AdbServerStatus");
        let decoded = AdbServerStatus::parse(&bytes).expect("parse AdbServerStatus");
        assert_eq!(decoded.version().to_str(), Ok("35.0.2"));
        assert_eq!(decoded.mdns_enabled_opt(), Some(true));
        assert_eq!(decoded.burst_mode_opt(), None);
    }

    #[test]
    fn round_trip_all_adblib_protos() {
        use adb_server_proto_rust_proto::{AppProcesses, Capabilities, MdnsServices, ProcessEntry};

        let mut proc_entry = ProcessEntry::new();
        proc_entry.set_pid(1234);
        proc_entry.set_debuggable(true);
        let mut procs = AppProcesses::new();
        procs.process_mut().push(proc_entry.as_view());
        let decoded_procs = AppProcesses::parse(&procs.serialize().unwrap()).unwrap();
        assert_eq!(decoded_procs.process().len(), 1);
        assert_eq!(decoded_procs.process().get(0).unwrap().pid(), 1234);

        let mdns = MdnsServices::new();
        assert_eq!(MdnsServices::parse(&mdns.serialize().unwrap()).unwrap().tcp().len(), 0);

        let caps = Capabilities::new();
        assert_eq!(Capabilities::parse(&caps.serialize().unwrap()).unwrap().values().len(), 0);
    }

    #[test]
    fn socket_spec_round_trips_all_variants() {
        let cases = [
            ("tcp:0", SocketSpec::Tcp(0)),
            ("tcp:8080", SocketSpec::Tcp(8080)),
            ("vsock:2:5555", SocketSpec::VSock { cid: 2, port: 5555 }),
            ("acceptfd:7", SocketSpec::AcceptFd(7)),
            ("local:/tmp/sock", SocketSpec::Local("/tmp/sock".to_string())),
            ("localabstract:my_abs", SocketSpec::LocalAbstract("my_abs".to_string())),
            ("localreserved:my_res", SocketSpec::LocalReserved("my_res".to_string())),
            ("localfilesystem:/dev/fs", SocketSpec::LocalFileSystem("/dev/fs".to_string())),
            ("jdwp:1234", SocketSpec::Jdwp(1234)),
            ("tcp:notanumber", SocketSpec::PassThrough("tcp:notanumber".to_string())),
            ("unknown", SocketSpec::PassThrough("unknown".to_string())),
        ];
        for (wire, expected) in cases {
            let parsed = SocketSpec::from_query_string(wire);
            assert_eq!(parsed, expected);
            assert_eq!(parsed.to_query_string(), wire);
        }
    }

    #[test]
    fn forward_mdns_and_pair_parsers() {
        use crate::protocol::forward::parse_forward_socket_list;
        use crate::protocol::mdns::{
            parse_mdns_check, parse_mdns_services_text, parse_pair_result,
        };

        let fwd = parse_forward_socket_list("1234 tcp:5000 tcp:6000\nbadline\n");
        assert_eq!(fwd.entries.len(), 1);
        assert_eq!(fwd.entries[0].device_serial, "1234");
        assert_eq!(fwd.entries[0].local, SocketSpec::Tcp(5000));
        assert_eq!(fwd.entries[0].remote, SocketSpec::Tcp(6000));
        assert_eq!(fwd.errors.len(), 1);

        let chk_ok = parse_mdns_check("mdns daemon version [Bonjour 1.0]\n");
        assert_eq!(chk_ok.status, MdnsStatus::Enabled);
        let chk_off = parse_mdns_check("mdns disabled\n");
        assert_eq!(chk_off.status, MdnsStatus::Disabled);

        let mdns = parse_mdns_services_text(
            "inst1\t_adb._tcp.\t192.168.1.2:5555\n\
             inst1\t_adb._tcp.\t192.168.1.2:5555\n\
             inst2\t_adb._tcp.\t0.0.0.0:5555\n\
             malformed\n",
        );
        assert_eq!(mdns.entries.len(), 1);
        assert_eq!(mdns.errors.len(), 3);

        let paired = parse_pair_result("Successfully paired to 192.168.1.2:37000 [guid=adb-123]\n");
        assert!(paired.success);
        assert_eq!(paired.device_address, Some(DeviceAddress::new("192.168.1.2:37000")));
        assert_eq!(paired.service_guid.as_deref(), Some("adb-123"));

        let failed_pair = parse_pair_result("Failed: Wrong password");
        assert!(!failed_pair.success);
        assert_eq!(failed_pair.device_address, None);
    }
}
