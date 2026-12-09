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

pub use adb_server_proto_rust_proto as proto;

#[cfg(test)]
mod tests {
    use adb_server_proto_rust_proto::{
        AdbServerStatus, ConnectionState, ConnectionType, Device, Devices,
    };
    use protobuf::prelude::*;

    #[test]
    fn round_trip_devices_proto() {
        let mut device = Device::new();
        device.set_serial("emulator-5554");
        device.set_state(ConnectionState::Device);
        device.set_product("sdk_gphone64_x86_64");
        device.set_model("sdk_gphone64_x86_64");
        device.set_device("emu64xa");
        device.set_connection_type(ConnectionType::Socket);
        device.set_transport_id(42);

        let mut devices = Devices::new();
        devices.device_mut().push(device.as_view());

        let bytes = devices.serialize().expect("serialize Devices");
        let decoded = Devices::parse(&bytes).expect("parse Devices");

        assert_eq!(decoded.device().len(), 1);
        let d = decoded.device().get(0).expect("device[0]");
        assert_eq!(d.serial().to_str(), Ok("emulator-5554"));
        assert_eq!(d.state(), ConnectionState::Device);
        assert_eq!(d.model().to_str(), Ok("sdk_gphone64_x86_64"));
        assert_eq!(d.connection_type(), ConnectionType::Socket);
        assert_eq!(d.transport_id(), 42);
    }

    #[test]
    fn decode_wire_devices_proto() {
        // Hand-encoded Devices { device: [Device { serial: "1234", state: DEVICE (8), transport_id: 7 }] }
        // Device bytes:
        //   field 1 (serial, len-delimited, tag 0x0a): len 4, "1234"
        //   field 2 (state, varint, tag 0x10): 8
        //   field 10 (transport_id, varint, tag 0x50): 7
        let wire: &[u8] = &[
            0x0a, 0x0a, // Devices.device (field 1, length 10)
            0x0a, 0x04, b'1', b'2', b'3', b'4', // serial = "1234"
            0x10, 0x08, // state = DEVICE (8)
            0x50, 0x07, // transport_id = 7
        ];

        let decoded = Devices::parse(wire).expect("parse wire Devices");
        assert_eq!(decoded.device().len(), 1);
        let d = decoded.device().get(0).expect("device[0]");
        assert_eq!(d.serial().to_str(), Ok("1234"));
        assert_eq!(d.state(), ConnectionState::Device);
        assert_eq!(d.transport_id(), 7);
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
}
