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

pub mod activity_manager;
pub mod channel;
pub mod config;
pub mod connected_device;
pub mod connected_devices_tracker;
pub mod device_services;
pub mod error;
pub mod host_services;
pub mod package_manager;
pub mod protocol;
pub mod server_controller;
pub mod session;
pub mod shell;
pub mod sync;
pub mod types;

pub use activity_manager::AdbActivityManagerServices;
pub use adb_server_proto_rust_proto as proto;
pub use channel::{
    AdbChannel, AdbServerSocket, CancelHandle, ChannelProvider, LocalHostChannelProvider,
};
pub use config::{AdbConfig, DEFAULT_BUFFER_SIZE};
pub use connected_device::{
    ActivityManager, ConnectedDevice, DeviceCache, DeviceInfoIter, FileSystemManager,
    PackageManager, ReverseForwardManager, ShellManager,
};
pub use connected_devices_tracker::{
    ConnectedDeviceList, ConnectedDeviceListIter, ConnectedDevicesTracker, DeviceInfoTrackerIter,
    TrackedDeviceListIter,
};
pub use device_services::{AdbDeviceServices, AppProcessTrackerIter, DeviceProperties};
pub use error::{AdbError, Result, is_command_not_supported_output};
pub use host_services::{AdbHostServices, DeviceTrackerIter, MdnsServicesTrackerIter};
pub use package_manager::AdbPackageManagerServices;
pub use protocol::sync::{
    DirectoryEntry, DirectoryEntryV2, FileStat, FileStatV2, ListOptions, ListV2Options,
    REMOTE_PATH_MAX_LENGTH, RemoteFileMode, SYNC_DATA_MAX, SendV2Compression, SendV2Options,
    StatV2Options, SyncFileTime,
};
pub use server_controller::{
    AdbServerConfiguration, AdbServerController, AdbServerStartup,
    ChannelProviderWithServerStartup, DEFAULT_ADB_HOST_PORT, DefaultAdbServerStartup,
    ProcessResult, ProcessRunner, SystemProcessRunner, find_adb_on_path, find_adb_on_path_with,
};
pub use session::AdbSession;
pub use shell::{
    AbbCommand, ByteArrayCommandResult, ByteArrayShellCollector, BytesShellCollector,
    BytesShellV2Collector, LegacyExecParams, LegacyToV2Adapter, LineShellCollector,
    LineShellV2Collector, ShellCollector, ShellCommand, ShellLineIter, ShellV2Collector,
    ShellV2ExecParams, TextShellCollector, TextShellV2Collector, V2ToLegacyAdapter,
    escape_device_file_name, escape_device_path,
};
pub use sync::{AdbDeviceSyncServices, SyncProgress};
pub use types::{
    AbbProtocol, AmCapabilitiesResult, AmVmInfo, AppProcessEntry, DeviceAddress,
    DeviceConnectionType, DeviceInfo, DeviceInfoFormat, DeviceList, DeviceProperty, DeviceSelector,
    DeviceSelectorKind, DeviceState, ErrorLine, ForwardSocketInfo, ForwardSocketList,
    InstructionSet, ListWithErrors, MdnsBackend, MdnsCheckResult, MdnsPairingService,
    MdnsServiceInfo, MdnsServiceList, MdnsServices, MdnsStatus, MdnsTcpService, MdnsTlsService,
    MdnsTrackServiceInfo, PairResult, RAW_DEVICE_STATE_VALUE_KEY, ReverseSocketInfo,
    ReverseSocketList, RootResult, ServerStatus, ServiceInstanceName, ShellLineEvent, ShellOptions,
    ShellOutput, ShellProtocol, ShellTerminalType, ShellTextOutput, ShellWindowSize, SocketSpec,
    StateFlowStatus, StateFlowStatusKind, TrackedDeviceList, UsbBackend, WaitForState,
    WaitForTransport, device_property_names, features,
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

    #[test]
    fn shell_v2_header_round_trip_and_window_size() {
        use crate::protocol::shell_v2::{
            ShellV2PacketKind, decode_shell_v2_header, encode_shell_v2_header,
            format_window_size_payload,
        };

        for kind in [
            ShellV2PacketKind::Stdin,
            ShellV2PacketKind::Stdout,
            ShellV2PacketKind::Stderr,
            ShellV2PacketKind::ExitCode,
            ShellV2PacketKind::CloseStdin,
            ShellV2PacketKind::WindowSizeChange,
            ShellV2PacketKind::Invalid,
        ] {
            let hdr = encode_shell_v2_header(kind, 0x0102_0304);
            assert_eq!(decode_shell_v2_header(hdr), (kind, 0x0102_0304));
        }
        assert_eq!(decode_shell_v2_header([99, 1, 0, 0, 0]), (ShellV2PacketKind::Invalid, 1));
        assert_eq!(
            format_window_size_payload(ShellWindowSize {
                row_count: 24,
                column_count: 80,
                x_pixel_count: 640,
                y_pixel_count: 480,
            }),
            "24x80,640x480"
        );
    }

    #[test]
    fn strip_crlf_processor_matches_across_arbitrary_chunk_splits() {
        use crate::protocol::shell_v2::StripCrLfProcessor;

        let samples: &[(&[u8], &[u8])] = &[
            (b"", b""),
            (b"hello\r\nworld\r\n", b"hello\nworld\n"),
            (b"a\r\r\nb", b"a\r\nb"),
            (b"trailing\r", b"trailing\r"),
            (b"\r\n\r\n\r", b"\n\n\r"),
            (b"no_crlf\nhere\rthere", b"no_crlf\nhere\rthere"),
        ];

        for &(input, expected) in samples {
            for chunk_size in 1..=input.len().max(1) {
                let mut proc = StripCrLfProcessor::new();
                let mut out = Vec::new();
                for chunk in input.chunks(chunk_size) {
                    proc.process_chunk(chunk, &mut out);
                }
                proc.finish(&mut out);
                assert_eq!(out, expected, "chunk_size={chunk_size}, input={input:?}");
            }
        }
    }

    #[test]
    fn utf8_stream_decoder_handles_split_multibyte_and_malformed_bytes() {
        use crate::protocol::shell_v2::Utf8StreamDecoder;

        // Multi-byte UTF-8 (2-byte, 3-byte, 4-byte) split 1 byte at a time.
        let valid = "café 日本語 🚀 ok";
        let bytes = valid.as_bytes();
        for chunk_size in 1..=bytes.len() {
            let mut dec = Utf8StreamDecoder::new();
            let mut out = String::new();
            for chunk in bytes.chunks(chunk_size) {
                dec.decode(chunk, &mut out);
            }
            assert_eq!(out, valid, "chunk_size={chunk_size}");
        }

        // Malformed UTF-8 bytes are replaced with "?" (matching Kotlin AdbBufferDecoder).
        let mixed: &[u8] = b"hi\xFF\xFEok\xC3(bad)end";
        for chunk_size in [1, 2, 3, mixed.len()] {
            let mut dec = Utf8StreamDecoder::new();
            let mut out = String::new();
            for chunk in mixed.chunks(chunk_size) {
                dec.decode(chunk, &mut out);
            }
            assert_eq!(out, "hi??ok?(bad)end", "chunk_size={chunk_size}");
        }
    }

    #[test]
    fn line_splitter_splits_across_chunks_and_emits_trailing_line() {
        use crate::protocol::shell_v2::LineSplitter;

        let mut sp = LineSplitter::new();
        let mut lines = Vec::new();
        sp.push("hel", &mut lines);
        assert!(lines.is_empty());
        sp.push("lo\nwor", &mut lines);
        assert_eq!(lines, vec!["hello"]);
        lines.clear();
        sp.push("ld\n\ntail", &mut lines);
        assert_eq!(lines, vec!["world", ""]);
        assert_eq!(sp.finish(), "tail");
        // After finish, next finish is empty.
        assert_eq!(sp.finish(), "");
    }

    #[test]
    fn device_properties_parser_handles_single_multiline_cr_and_brackets() {
        use crate::protocol::device_props::parse_device_properties;

        let raw = [
            "[ro.build.version.sdk]: [34]\r",
            "[ro.bracket.test]: [foo]bar]\r",
            "[ro.multiline]: [line 1\r",
            "line 2\r",
            "line 3]\r",
            "not a property line\r",
            "[]: [empty name ignored]\r",
            "[ro.empty.val]: []\r",
        ];
        let parsed = parse_device_properties(raw, true);
        assert_eq!(
            parsed,
            vec![
                DeviceProperty {
                    name: "ro.build.version.sdk".to_string(),
                    value: "34".to_string(),
                },
                DeviceProperty {
                    name: "ro.bracket.test".to_string(),
                    value: "foo]bar".to_string(),
                },
                DeviceProperty {
                    name: "ro.multiline".to_string(),
                    value: "line 1\nline 2\nline 3".to_string(),
                },
                DeviceProperty { name: "ro.empty.val".to_string(), value: "".to_string() },
            ]
        );
    }

    #[test]
    fn reverse_socket_list_and_app_process_parsers() {
        use crate::protocol::app_processes::parse_app_processes;
        use crate::protocol::reverse::parse_reverse_socket_list;
        use adb_server_proto_rust_proto::{AppProcesses, ProcessEntry};

        let rev = parse_reverse_socket_list("UsbFfs tcp:5000 localabstract:app\nbad\n");
        assert_eq!(rev.entries.len(), 1);
        assert_eq!(rev.entries[0].transport_name, "UsbFfs");
        assert_eq!(rev.entries[0].remote, SocketSpec::Tcp(5000));
        assert_eq!(rev.entries[0].local, SocketSpec::LocalAbstract("app".to_string()));
        assert_eq!(rev.errors.len(), 1);
        assert_eq!(rev.errors[0].line_index, 1);

        // Empty track-app payload returns empty list.
        assert!(parse_app_processes(&[]).unwrap().is_empty());

        // API 31 entry (no user_id -> package_names is None) + API 36 entry (user_id present).
        let mut msg = AppProcesses::new();
        let mut p31 = ProcessEntry::new();
        p31.set_pid(101);
        p31.set_debuggable(true);
        p31.set_profileable(false);
        p31.set_architecture("arm64");
        msg.process_mut().push(p31.as_view());

        let mut p36 = ProcessEntry::new();
        p36.set_pid(202);
        p36.set_debuggable(false);
        p36.set_profileable(true);
        p36.set_architecture("custom_isa");
        p36.set_user_id(0);
        p36.set_process_name("com.example.app");
        p36.package_names_mut().push("com.example.app");
        p36.set_waiting_for_debugger(true);
        p36.set_uid(10042);
        msg.process_mut().push(p36.as_view());

        let bytes = msg.serialize().unwrap();
        let entries = parse_app_processes(&bytes).unwrap();
        assert_eq!(entries.len(), 2);
        assert_eq!(entries[0].instruction_set, InstructionSet::Arm64);
        assert!(entries[0].instruction_set.is_64_bit());
        assert!(entries[0].instruction_set.is_arm());
        assert_eq!(entries[0].package_names, None);

        assert_eq!(entries[1].instruction_set, InstructionSet::Unknown("custom_isa".to_string()));
        assert!(entries[1].instruction_set.is_unknown());
        assert_eq!(entries[1].package_names, Some(vec!["com.example.app".to_string()]));
        assert_eq!(entries[1].waiting_for_debugger, Some(true));
        assert_eq!(entries[1].uid, Some(10042));

        // On Windows, `upb`'s C `longjmp` on malformed protobuf bytes trips `/GUARD:CF` fast-fail
        // in the current `goldfish_build` Windows toolchain. Keep coverage on Unix/macOS.
        #[cfg(not(windows))]
        assert!(matches!(parse_app_processes(&[0xFF, 0xFF, 0xFF]), Err(AdbError::ProtoDecode(_))));
    }

    #[test]
    fn shell_escape_and_am_pm_error_rules() {
        use crate::activity_manager::{check_am_output_for_error, validate_package_name};
        use crate::package_manager::check_pm_output_for_error;
        use crate::shell::{ExecService, format_exec_service_string, join_abb_args};

        assert_eq!(
            escape_device_path("/data/local/tmp/my file (1).apk"),
            "/data/local/tmp/my\\ file\\ \\(1\\).apk"
        );
        assert!(matches!(
            format_exec_service_string(ExecService::Shell, &["a,b".to_string()], "id"),
            Err(AdbError::InvalidArgument(_))
        ));
        assert!(matches!(
            join_abb_args(&["package", "bad\0arg"]),
            Err(AdbError::InvalidArgument(_))
        ));
        assert!(validate_package_name("com.example.app_1").is_ok());
        assert!(matches!(
            validate_package_name("com.bad;rm -rf /"),
            Err(AdbError::InvalidArgument(_))
        ));

        let dev = DeviceSelector::from_serial_number("emu-5554");

        // AM API 26+: non-zero exit code -> error from stdout (last 10 lines).
        let many_lines = (1..=15).map(|i| format!("line {i}")).collect::<Vec<_>>().join("\n");
        let err = check_am_output_for_error(
            &dev,
            "am crash foo",
            34,
            &ByteArrayCommandResult {
                stdout: many_lines.into_bytes(),
                stderr: String::new(),
                exit_code: 1,
            },
        )
        .unwrap_err();
        match &err {
            AdbError::ActivityManager { error_output, .. } => {
                assert_eq!(error_output.lines().count(), 10);
                assert!(error_output.starts_with("line 6\n"));
            }
            other => panic!("unexpected error: {other:?}"),
        }

        // AM API 24-25: non-empty stderr with exit_code 0 -> error.
        let err24 = check_am_output_for_error(
            &dev,
            "am capabilities --protobuf",
            25,
            &ByteArrayCommandResult {
                stdout: Vec::new(),
                stderr: "Error: unknown command 'capabilities'".to_string(),
                exit_code: 0,
            },
        )
        .unwrap_err();
        assert!(err24.is_command_not_supported());

        // PM API 23: "usage:" lines stripped after error header.
        let err_pm = check_pm_output_for_error(
            &dev,
            "pm clear com.missing",
            23,
            &ByteArrayCommandResult {
                stdout: b"Error: Unknown command: clear\nusage: pm list packages\nmore usage"
                    .to_vec(),
                stderr: String::new(),
                exit_code: 0,
            },
        )
        .unwrap_err();
        match &err_pm {
            AdbError::PackageManager { error_output, .. } => {
                assert_eq!(error_output, "Error: Unknown command: clear");
                assert!(err_pm.is_command_not_supported());
            }
            other => panic!("unexpected error: {other:?}"),
        }
    }

    #[test]
    fn shell_line_iter_cancel_and_drop_unblock_cleanly() {
        use std::io::Read;

        let listener =
            TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let port = listener.local_addr().unwrap().port();

        // Mock ADB server accepting `host:transport:s1` + `shell:stream` and emitting one line
        // then holding the socket open until the client disconnects.
        let server = thread::spawn(move || {
            let (mut conn, _) = listener.accept().unwrap();
            let mut len_buf = [0u8; 4];
            conn.read_exact(&mut len_buf).unwrap();
            let len = parse_hex_length(&len_buf).unwrap();
            let mut req = vec![0u8; len];
            conn.read_exact(&mut req).unwrap();
            conn.write_all(b"OKAY").unwrap();

            conn.read_exact(&mut len_buf).unwrap();
            let len = parse_hex_length(&len_buf).unwrap();
            let mut req2 = vec![0u8; len];
            conn.read_exact(&mut req2).unwrap();
            conn.write_all(b"OKAY").unwrap();

            conn.write_all(b"first-line\n").unwrap();
            conn.flush().unwrap();

            // Wait until client closes/cancels.
            let mut sink = [0u8; 16];
            let _ = conn.read(&mut sink);
        });

        let session = AdbSession::connect_localhost(port);
        let cancel = CancelHandle::new();
        let mut iter = session
            .device()
            .shell_command(&DeviceSelector::from_serial_number("s1"), "stream")
            .force_legacy_shell()
            .allow_strip_cr_lf_for_legacy_shell(false)
            .with_cancel(cancel.clone())
            .execute_lines()
            .unwrap();

        assert_eq!(
            iter.next().unwrap().unwrap(),
            ShellLineEvent::StdoutLine("first-line".to_string())
        );

        let cancel_clone = iter.cancel_handle();
        let killer = thread::spawn(move || {
            thread::sleep(Duration::from_millis(40));
            cancel_clone.cancel();
        });

        let second = iter.next().unwrap();
        assert!(matches!(second, Err(AdbError::Cancelled)));
        assert!(iter.next().is_none());
        drop(iter);
        killer.join().unwrap();
        server.join().unwrap();
    }

    #[test]
    fn device_cache_caches_ok_retries_err_and_clears_on_close() {
        use std::sync::atomic::{AtomicUsize, Ordering};

        let cache = DeviceCache::new();
        assert!(!cache.is_closed());
        assert!(cache.is_empty());

        let calls = AtomicUsize::new(0);
        // Failed compute is not cached; next call retries and succeeds.
        let res1: Result<String> = cache.get_or_try_put("k", || {
            let n = calls.fetch_add(1, Ordering::SeqCst);
            if n == 0 {
                Err(AdbError::Protocol("transient".to_string()))
            } else {
                Ok("cached-val".to_string())
            }
        });
        assert!(res1.is_err());
        assert!(cache.is_empty());

        let res2: String = cache
            .get_or_try_put("k", || {
                calls.fetch_add(1, Ordering::SeqCst);
                Ok("cached-val".to_string())
            })
            .unwrap();
        assert_eq!(res2, "cached-val");
        assert_eq!(calls.load(Ordering::SeqCst), 2);
        assert_eq!(cache.len(), 1);

        // Subsequent lookup hits cache without invoking compute closure.
        let res3: String = cache
            .get_or_try_put("k", || {
                calls.fetch_add(1, Ordering::SeqCst);
                Ok("should-not-run".to_string())
            })
            .unwrap();
        assert_eq!(res3, "cached-val");
        assert_eq!(calls.load(Ordering::SeqCst), 2);

        // Same key with a distinct type is stored independently.
        assert_eq!(cache.get_or_put::<i32, _>("k", || 42), 42);
        assert_eq!(cache.len(), 2);

        // Closing clears entries and rejects fallible lookups with Cancelled.
        cache.close_and_clear();
        assert!(cache.is_closed());
        assert!(cache.is_empty());
        assert!(matches!(
            cache.get_or_try_put::<String, _>("k", || Ok("x".to_string())),
            Err(AdbError::Cancelled)
        ));
    }

    #[test]
    fn cancel_handle_sleep_interruptible_wakes_immediately() {
        let cancel = CancelHandle::new();
        let c = cancel.clone();
        let t = thread::spawn(move || {
            thread::sleep(Duration::from_millis(30));
            c.cancel();
        });
        let started = Instant::now();
        assert!(!cancel.sleep_interruptible(Duration::from_secs(10)));
        assert!(started.elapsed() < Duration::from_secs(1));
        t.join().unwrap();
    }

    #[test]
    fn connected_devices_tracker_lifecycle_reconnect_waiters_and_drop_cleanup() {
        use std::io::Read;
        use std::sync::mpsc;

        let listener =
            TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let port = listener.local_addr().unwrap().port();
        let (phase_tx, phase_rx) = mpsc::channel::<&'static str>();

        let write_frame = |conn: &mut TcpStream, body: &str| {
            let pfx = encode_length_prefix(body.len()).unwrap();
            let _ = conn.write_all(&pfx);
            let _ = conn.write_all(body.as_bytes());
            let _ = conn.flush();
        };
        let read_req = |conn: &mut TcpStream| -> String {
            let mut len_buf = [0u8; 4];
            conn.read_exact(&mut len_buf).unwrap();
            let len = parse_hex_length(&len_buf).unwrap();
            let mut req = vec![0u8; len];
            conn.read_exact(&mut req).unwrap();
            String::from_utf8(req).unwrap()
        };

        let server = thread::spawn(move || {
            // Connection 1: host-features (long format fallback) -> track-devices-l
            let (mut c1_feat, _) = listener.accept().unwrap();
            assert_eq!(read_req(&mut c1_feat), "host:host-features");
            c1_feat.write_all(b"OKAY").unwrap();
            write_frame(&mut c1_feat, "shell_v2");
            drop(c1_feat);

            let (mut c1_track, _) = listener.accept().unwrap();
            assert_eq!(read_req(&mut c1_track), "host:track-devices-l");
            c1_track.write_all(b"OKAY").unwrap();
            write_frame(&mut c1_track, "dev-1 offline transport_id:1\n");

            assert_eq!(phase_rx.recv().unwrap(), "go_online");
            write_frame(&mut c1_track, "dev-1 device transport_id:1\n");

            assert_eq!(phase_rx.recv().unwrap(), "drop_conn");
            drop(c1_track);

            // Connection 2 after retry: reconnect with same serial -> new handle identity.
            let (mut c2_feat, _) = listener.accept().unwrap();
            assert_eq!(read_req(&mut c2_feat), "host:host-features");
            c2_feat.write_all(b"OKAY").unwrap();
            write_frame(&mut c2_feat, "shell_v2");
            drop(c2_feat);

            let (mut c2_track, _) = listener.accept().unwrap();
            assert_eq!(read_req(&mut c2_track), "host:track-devices-l");
            c2_track.write_all(b"OKAY").unwrap();
            write_frame(&mut c2_track, "dev-1 device transport_id:2\n");

            // Hold open until client session closes/drops.
            let mut sink = [0u8; 16];
            let _ = c2_track.read(&mut sink);
        });

        let cfg = AdbConfig {
            track_devices_retry_delay: Duration::from_millis(25),
            ..AdbConfig::default()
        };
        let session = AdbSession::connect_localhost_with_config(port, cfg);
        let tracker = session.connected_devices_tracker().unwrap();

        let dev1 = tracker.wait_for_device("dev-1", Some(Duration::from_secs(3))).unwrap();
        assert!(!dev1.is_online());
        assert!(dev1.is_connected());
        dev1.cache().get_or_put("marker", || 123_i32);

        // Spawn waiter for ONLINE, then trigger transition.
        let dev1_for_waiter = dev1.clone();
        let waiter =
            thread::spawn(move || dev1_for_waiter.wait_until_online(Some(Duration::from_secs(3))));
        phase_tx.send("go_online").unwrap();
        waiter.join().unwrap().unwrap();
        assert!(dev1.is_online());
        assert_eq!(dev1.cache().get::<i32>("marker"), Some(123));

        // Drop ADB tracking connection -> dev1 disconnects, cache clears, reconnect gets NEW handle.
        let dev1_for_disc = dev1.clone();
        let disc_waiter = thread::spawn(move || {
            dev1_for_disc.wait_until_state(DeviceState::Disconnected, Some(Duration::from_secs(3)))
        });
        phase_tx.send("drop_conn").unwrap();
        disc_waiter.join().unwrap().unwrap();
        assert!(!dev1.is_connected());
        assert!(dev1.cache().is_closed());
        assert_eq!(dev1.cache().get::<i32>("marker"), None);
        assert!(matches!(
            dev1.wait_until_online(Some(Duration::from_secs(1))),
            Err(AdbError::Io(_))
        ));

        // Wait for reconnect to produce a brand-new handle for dev-1.
        let deadline = Instant::now() + Duration::from_secs(3);
        let dev2 = loop {
            if let Some(candidate) = tracker.device_by_serial("dev-1")
                && candidate != dev1
            {
                break candidate;
            }
            assert!(Instant::now() < deadline, "timed out waiting for reconnect");
            thread::sleep(Duration::from_millis(10));
        };
        assert_ne!(dev1, dev2);
        assert!(dev2.is_online());
        assert!(!dev2.cache().is_closed());
        assert_eq!(dev2.cache().get::<i32>("marker"), None);

        // Dropping session + all handles without explicit close() must shut down tracker cleanly.
        let sub = tracker.subscribe();
        drop(dev1);
        drop(dev2);
        drop(tracker);
        drop(sub);
        drop(session);

        server.join().unwrap();
    }

    #[test]
    fn remote_file_mode_parsing_formatting_and_predicates() {
        assert_eq!(RemoteFileMode::DEFAULT.mode_bits(), 0o644);
        assert_eq!(RemoteFileMode::DEFAULT.posix_string(), "rw-r--r--");
        assert_eq!(RemoteFileMode::DEFAULT.file_type_prefix(), '?');

        let reg = RemoteFileMode::from_mode_bits(RemoteFileMode::S_IFREG | 0o755);
        assert!(reg.is_regular_file());
        assert!(!reg.is_directory());
        assert!(!reg.is_symbolic_link());
        assert_eq!(reg.file_type_prefix(), '-');
        assert_eq!(reg.posix_string(), "rwxr-xr-x");
        assert_eq!(reg.long_format_string(), "-rwxr-xr-x");
        assert_eq!(reg.to_string(), "RemoteFileMode(\"-rwxr-xr-x\")");

        let dir = RemoteFileMode::from_mode_bits(
            RemoteFileMode::S_IFDIR
                | RemoteFileMode::S_ISVTX
                | RemoteFileMode::S_ISUID
                | RemoteFileMode::S_ISGID
                | 0o777,
        );
        assert!(dir.is_directory());
        assert!(dir.has_sticky_bit());
        assert!(dir.has_set_user_id_bit());
        assert!(dir.has_set_group_id_bit());
        assert_eq!(dir.long_format_string(), "drwxrwxrwx");

        assert_eq!(
            RemoteFileMode::from_mode_bits(RemoteFileMode::S_IFLNK | 0o777).file_type_prefix(),
            'l'
        );
        assert_eq!(RemoteFileMode::from_mode_bits(RemoteFileMode::S_IFBLK).file_type_prefix(), 'b');
        assert_eq!(RemoteFileMode::from_mode_bits(RemoteFileMode::S_IFCHR).file_type_prefix(), 'c');
        assert_eq!(RemoteFileMode::from_mode_bits(RemoteFileMode::S_IFIFO).file_type_prefix(), 'p');
        assert_eq!(
            RemoteFileMode::from_mode_bits(RemoteFileMode::S_IFSOCK).file_type_prefix(),
            's'
        );

        let parsed = RemoteFileMode::from_posix_string("rwxr-x---").unwrap();
        assert_eq!(parsed.mode_bits(), 0o750);
        assert_eq!(parsed.posix_string(), "rwxr-x---");

        assert!(matches!(
            RemoteFileMode::from_posix_string("rwxr-x--"),
            Err(AdbError::InvalidArgument(_))
        ));
        assert!(matches!(
            RemoteFileMode::from_posix_string("xxxxxxxxx"),
            Err(AdbError::InvalidArgument(_))
        ));

        // Missing path returns None.
        assert!(
            RemoteFileMode::from_path(std::path::Path::new("/nonexistent/adblib/rust/test/path"))
                .is_none()
        );
    }

    #[test]
    fn sync_protocol_codecs_and_validation() {
        use crate::protocol::sync::{
            DATA_HEADER_SIZE, SEND_V2_FLAG_LZ4, SYNC_ID_SEND, encode_data_header,
            encode_done_request, encode_send_v2_request, encode_sync_request, parse_stat_payload,
            parse_stat_v2_payload, validate_remote_path, validate_send_buffer_size,
        };

        let req = encode_sync_request(SYNC_ID_SEND, "/data/a,420").unwrap();
        assert_eq!(&req[0..4], b"SEND");
        assert_eq!(u32::from_le_bytes(req[4..8].try_into().unwrap()), 11);
        assert_eq!(&req[8..], b"/data/a,420");

        let v2 = encode_send_v2_request("/data/a", 0o100644, SEND_V2_FLAG_LZ4).unwrap();
        assert_eq!(&v2[0..4], b"SND2");
        assert_eq!(u32::from_le_bytes(v2[4..8].try_into().unwrap()), 7);
        assert_eq!(&v2[8..15], b"/data/a");
        assert_eq!(&v2[15..19], b"SND2");
        assert_eq!(i32::from_le_bytes(v2[19..23].try_into().unwrap()), 0o100644);
        assert_eq!(u32::from_le_bytes(v2[23..27].try_into().unwrap()), 2);

        let data_hdr = encode_data_header(1234).unwrap();
        assert_eq!(&data_hdr[0..4], b"DATA");
        assert_eq!(u32::from_le_bytes(data_hdr[4..8].try_into().unwrap()), 1234);

        let done = encode_done_request(1_700_000_000);
        assert_eq!(&done[0..4], b"DONE");
        assert_eq!(i32::from_le_bytes(done[4..8].try_into().unwrap()), 1_700_000_000);

        // STAT v1: zero -> is_error, non-zero -> parsed.
        let zero_stat = parse_stat_payload(&[0u8; 12]);
        assert!(zero_stat.is_error());

        let mut stat_bytes = [0u8; 12];
        stat_bytes[0..4].copy_from_slice(&(RemoteFileMode::S_IFREG | 0o644).to_le_bytes());
        stat_bytes[4..8].copy_from_slice(&4096_i32.to_le_bytes());
        stat_bytes[8..12].copy_from_slice(&1_700_000_000_i32.to_le_bytes());
        let stat = parse_stat_payload(&stat_bytes);
        assert!(!stat.is_error());
        assert_eq!(stat.size, 4096);
        assert_eq!(stat.last_modified.epoch_secs, 1_700_000_000);
        let fallback_v2 = stat.to_file_stat_v2();
        assert_eq!(fallback_v2.errno, 0);
        assert_eq!(fallback_v2.size, 4096);
        assert_eq!(fallback_v2.last_modified_time.epoch_secs, 1_700_000_000);
        assert_eq!(fallback_v2.last_access_time, SyncFileTime::ZERO);

        // STA2 v2: all fields + timespec (seconds + nanos).
        let mut sta2 = [0u8; 68];
        sta2[0..4].copy_from_slice(&0_i32.to_le_bytes()); // errno
        sta2[4..12].copy_from_slice(&11_i64.to_le_bytes()); // dev
        sta2[12..20].copy_from_slice(&22_i64.to_le_bytes()); // inode
        sta2[20..24].copy_from_slice(&(RemoteFileMode::S_IFREG | 0o600).to_le_bytes()); // mode
        sta2[24..28].copy_from_slice(&2_i32.to_le_bytes()); // nlink
        sta2[28..32].copy_from_slice(&2000_i32.to_le_bytes()); // uid
        sta2[32..36].copy_from_slice(&2000_i32.to_le_bytes()); // gid
        sta2[36..44].copy_from_slice(&9_999_999_999_i64.to_le_bytes()); // size (> 4GB)
        sta2[44..48].copy_from_slice(&1_700_000_001_i32.to_le_bytes()); // atime sec
        sta2[48..52].copy_from_slice(&250_000_000_i32.to_le_bytes()); // atime nsec
        sta2[52..56].copy_from_slice(&1_700_000_002_i32.to_le_bytes()); // mtime sec
        sta2[56..60].copy_from_slice(&0_i32.to_le_bytes()); // mtime nsec
        sta2[60..64].copy_from_slice(&1_700_000_003_i32.to_le_bytes()); // ctime sec
        sta2[64..68].copy_from_slice(&500_000_000_i32.to_le_bytes()); // ctime nsec
        let v2_stat = parse_stat_v2_payload(&sta2);
        assert!(!v2_stat.is_error());
        assert_eq!(v2_stat.dev, 11);
        assert_eq!(v2_stat.inode, 22);
        assert_eq!(v2_stat.mode.posix_string(), "rw-------");
        assert_eq!(v2_stat.nlink, 2);
        assert_eq!(v2_stat.uid, 2000);
        assert_eq!(v2_stat.gid, 2000);
        assert_eq!(v2_stat.size, 9_999_999_999);
        assert_eq!(v2_stat.last_access_time.epoch_secs, 1_700_000_001);
        assert_eq!(v2_stat.last_access_time.nanos, 250_000_000);
        assert_eq!(v2_stat.last_modified_time.epoch_secs, 1_700_000_002);
        assert_eq!(v2_stat.creation_time.epoch_secs, 1_700_000_003);
        assert_eq!(v2_stat.creation_time.nanos, 500_000_000);

        assert!(FileStatV2::DEFAULT_ENOENT.is_error());
        assert_eq!(FileStatV2::DEFAULT_ENOENT.errno, 2);

        // Path & buffer size validation.
        assert!(validate_remote_path(&"a".repeat(REMOTE_PATH_MAX_LENGTH)).is_ok());
        assert!(matches!(
            validate_remote_path(&"a".repeat(REMOTE_PATH_MAX_LENGTH + 1)),
            Err(AdbError::InvalidArgument(_))
        ));
        // Supplementary plane char counts as 2 UTF-16 code units (matching Kotlin String.length).
        assert!(matches!(
            validate_remote_path(&format!("{}\u{1F600}", "a".repeat(REMOTE_PATH_MAX_LENGTH - 1))),
            Err(AdbError::InvalidArgument(_))
        ));
        assert!(matches!(
            validate_send_buffer_size(DATA_HEADER_SIZE),
            Err(AdbError::InvalidArgument(_))
        ));
        assert!(validate_send_buffer_size(DATA_HEADER_SIZE + 1).is_ok());
    }

    #[test]
    fn lz4_sync_frame_empty_and_multiblock_round_trip() {
        use std::io::Read as _;

        use lz4_flex::frame::{FrameDecoder, FrameEncoder};

        use crate::protocol::sync::lz4_sync_frame_info;

        // Empty input MUST emit the exact 11-byte LZ4 frame (7-byte header + 4-byte EndMark):
        // magic=04 22 4D 18, FLG=0x60 (v01, B.Indep=1, no checksums/size), BD=0x40 (64KB), HC=0x82.
        let encoder = FrameEncoder::with_frame_info(lz4_sync_frame_info(), Vec::new());
        let empty_frame = encoder.finish().unwrap();
        assert_eq!(
            empty_frame,
            vec![0x04, 0x22, 0x4D, 0x18, 0x60, 0x40, 0x82, 0x00, 0x00, 0x00, 0x00]
        );
        let mut decoded_empty = Vec::new();
        FrameDecoder::new(empty_frame.as_slice()).read_to_end(&mut decoded_empty).unwrap();
        assert!(decoded_empty.is_empty());

        // Multi-block payload (> 128 KiB, mixing compressible and pseudo-random segments).
        let mut payload = Vec::with_capacity(200_000);
        for i in 0..200_000u32 {
            let b = if (i / 4096) % 2 == 0 {
                b'A' + (i % 4) as u8
            } else {
                ((i.wrapping_mul(2_654_435_761)) >> 24) as u8
            };
            payload.push(b);
        }
        let mut enc = FrameEncoder::with_frame_info(lz4_sync_frame_info(), Vec::new());
        enc.write_all(&payload).unwrap();
        let compressed = enc.finish().unwrap();
        assert_eq!(&compressed[0..7], &[0x04, 0x22, 0x4D, 0x18, 0x60, 0x40, 0x82]);
        assert!(compressed.len() < payload.len());
        let mut decoded = Vec::new();
        FrameDecoder::new(compressed.as_slice()).read_to_end(&mut decoded).unwrap();
        assert_eq!(decoded, payload);
    }

    #[test]
    fn sync_progress_ordering_closed_handle_and_unexpected_shutdown_data() {
        use std::io::{Cursor, Read as _};

        struct EventLog(Vec<String>);
        impl SyncProgress for EventLog {
            fn transfer_started(&mut self, remote_path: &str) {
                self.0.push(format!("start:{remote_path}"));
            }
            fn transfer_progress(&mut self, remote_path: &str, total_bytes_so_far: u64) {
                self.0.push(format!("progress:{remote_path}:{total_bytes_so_far}"));
            }
            fn transfer_done(&mut self, remote_path: &str, total_bytes: u64) {
                self.0.push(format!("done:{remote_path}:{total_bytes}"));
            }
        }

        fn read_adb_req(stream: &mut TcpStream) -> String {
            let mut len_buf = [0u8; 4];
            stream.read_exact(&mut len_buf).unwrap();
            let len = usize::from_str_radix(std::str::from_utf8(&len_buf).unwrap(), 16).unwrap();
            let mut body = vec![0u8; len];
            stream.read_exact(&mut body).unwrap();
            String::from_utf8(body).unwrap()
        }

        let listener =
            TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let port = listener.local_addr().unwrap().port();

        let server = thread::spawn(move || {
            let (mut s, _) = listener.accept().unwrap();
            assert_eq!(read_adb_req(&mut s), "host:transport:emu-1");
            s.write_all(b"OKAY").unwrap();
            assert_eq!(read_adb_req(&mut s), "sync:");
            s.write_all(b"OKAY").unwrap();

            // Read SEND header + DATA chunks + DONE, then respond FAIL to prove transfer_done
            // fires right after DONE (before FAIL is read).
            let mut hdr = [0u8; 8];
            s.read_exact(&mut hdr).unwrap();
            assert_eq!(&hdr[0..4], b"SEND");
            let path_len = u32::from_le_bytes(hdr[4..8].try_into().unwrap()) as usize;
            let mut path_buf = vec![0u8; path_len];
            s.read_exact(&mut path_buf).unwrap();

            let mut received = Vec::new();
            loop {
                s.read_exact(&mut hdr).unwrap();
                if &hdr[0..4] == b"DATA" {
                    let n = u32::from_le_bytes(hdr[4..8].try_into().unwrap()) as usize;
                    let mut chunk = vec![0u8; n];
                    s.read_exact(&mut chunk).unwrap();
                    received.extend_from_slice(&chunk);
                } else {
                    assert_eq!(&hdr[0..4], b"DONE");
                    assert_eq!(i32::from_le_bytes(hdr[4..8].try_into().unwrap()), 1_700_000_000);
                    break;
                }
            }
            assert_eq!(received, b"hello world");
            let msg = b"disk full";
            s.write_all(b"FAIL").unwrap();
            s.write_all(&(msg.len() as u32).to_le_bytes()).unwrap();
            s.write_all(msg).unwrap();

            // Next request is QUIT: send unexpected trailing bytes so shutdown() returns Protocol.
            s.read_exact(&mut hdr).unwrap();
            assert_eq!(&hdr[0..4], b"QUIT");
            s.write_all(b"EXTRA").unwrap();
        });

        let cfg =
            AdbConfig { override_utc_now_epoch_secs: Some(1_700_000_000), ..AdbConfig::default() };
        let session = AdbSession::connect_localhost_with_config(port, cfg);
        let mut sync = session.device().sync(&DeviceSelector::from_serial_number("emu-1")).unwrap();

        let mut log = EventLog(Vec::new());
        let mut src = Cursor::new(b"hello world".as_slice());
        // buffer_size = 14 -> max payload = 6 bytes -> two DATA chunks (6 + 5).
        let err = sync
            .send(&mut src, "/data/tmp/a", RemoteFileMode::DEFAULT, None, Some(&mut log), 14)
            .unwrap_err();
        assert!(matches!(
            err,
            AdbError::DeviceFail { ref service, ref message, .. }
            if service == "sync-send('/data/tmp/a')" && message == "disk full"
        ));
        assert_eq!(
            log.0,
            vec![
                "start:/data/tmp/a",
                "progress:/data/tmp/a:6",
                "progress:/data/tmp/a:11",
                "done:/data/tmp/a:11",
            ]
        );

        // Orderly shutdown detects unexpected peer bytes as AdbError::Protocol.
        assert!(matches!(sync.shutdown(), Err(AdbError::Protocol(_))));

        // Once closed, all operations fail with AdbError::Io.
        sync.close();
        assert!(sync.is_closed());
        assert!(matches!(sync.stat("/data/tmp/a"), Err(AdbError::Io(_))));
        assert!(matches!(sync.shutdown(), Err(AdbError::Io(_))));

        server.join().unwrap();
    }
}
