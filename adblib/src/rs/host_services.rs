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

//! ADB host-level services (`host:*`).

use std::collections::HashSet;

use crate::channel::{
    AdbChannel, CancelHandle, OkayDataExpectation, run_host_device_query, run_host_device_query2,
    run_host_query, run_host_query_binary, run_host_query_with_expectation, start_host_query,
};
use crate::error::{AdbError, Result};
use crate::protocol::devices::{parse_devices_proto, parse_devices_text};
use crate::protocol::forward::parse_forward_socket_list;
use crate::protocol::mdns::{
    parse_mdns_check, parse_mdns_services_proto, parse_mdns_services_text, parse_pair_result,
    parse_server_status,
};
use crate::protocol::{parse_feature_list, parse_version};
use crate::session::AdbSession;
use crate::types::{
    DeviceAddress, DeviceInfoFormat, DeviceList, DeviceSelector, DeviceState, ForwardSocketList,
    MdnsCheckResult, MdnsServiceList, MdnsServices, PairResult, ServerStatus, SocketSpec,
    WaitForState, WaitForTransport,
};

/// Exposes services specific to the ADB server ("host").
pub struct AdbHostServices<'a> {
    session: &'a AdbSession,
}

impl<'a> AdbHostServices<'a> {
    pub(crate) fn new(session: &'a AdbSession) -> Self {
        Self { session }
    }

    /// Returns the owning [`AdbSession`].
    pub fn session(&self) -> &'a AdbSession {
        self.session
    }

    /// Returns the internal protocol version of the ADB server (`host:version`).
    pub fn version(&self) -> Result<i32> {
        self.version_with_cancel(&CancelHandle::new())
    }

    /// Cancellable variant of [`Self::version`].
    pub fn version_with_cancel(&self, cancel: &CancelHandle) -> Result<i32> {
        self.session.check_open()?;
        let version_str = run_host_query(
            self.session.provider(),
            "host:version",
            self.session.config().connect_timeout,
            cancel,
        )?;
        parse_version(&version_str)
    }

    /// Returns the list of features supported by the ADB server (`host:host-features`).
    pub fn host_features(&self) -> Result<Vec<String>> {
        self.host_features_with_cancel(&CancelHandle::new())
    }

    /// Cancellable variant of [`Self::host_features`].
    pub fn host_features_with_cancel(&self, cancel: &CancelHandle) -> Result<Vec<String>> {
        self.session.check_open()?;
        let features_str = run_host_query(
            self.session.provider(),
            "host:host-features",
            self.session.config().connect_timeout,
            cancel,
        )?;
        Ok(parse_feature_list(&features_str))
    }

    /// Returns the status of the ADB server (`host:server-status`).
    pub fn server_status(&self) -> Result<ServerStatus> {
        self.server_status_with_cancel(&CancelHandle::new())
    }

    /// Cancellable variant of [`Self::server_status`].
    pub fn server_status_with_cancel(&self, cancel: &CancelHandle) -> Result<ServerStatus> {
        self.session.check_open()?;
        let bytes = run_host_query_binary(
            self.session.provider(),
            "host:server-status",
            self.session.config().connect_timeout,
            cancel,
        )?;
        parse_server_status(&bytes)
    }

    /// Returns the list of devices known to the ADB server (`host:devices`, `host:devices-l`, or
    /// the first snapshot of `host:track-devices-proto-binary`).
    pub fn devices(&self, format: DeviceInfoFormat) -> Result<DeviceList> {
        self.devices_with_cancel(format, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::devices`].
    pub fn devices_with_cancel(
        &self,
        format: DeviceInfoFormat,
        cancel: &CancelHandle,
    ) -> Result<DeviceList> {
        self.session.check_open()?;
        let timeout = self.session.config().connect_timeout;
        match format {
            DeviceInfoFormat::Short => {
                let text =
                    run_host_query(self.session.provider(), "host:devices", timeout, cancel)?;
                parse_devices_text(&text, DeviceInfoFormat::Short)
            }
            DeviceInfoFormat::Long => {
                let text =
                    run_host_query(self.session.provider(), "host:devices-l", timeout, cancel)?;
                parse_devices_text(&text, DeviceInfoFormat::Long)
            }
            DeviceInfoFormat::BinaryProto => {
                let mut iter = self.track_devices_with_cancel(format, cancel.clone())?;
                iter.next().unwrap_or_else(|| {
                    Err(AdbError::Protocol(
                        "track-devices ended before emitting first snapshot".to_string(),
                    ))
                })
            }
        }
    }

    /// Starts streaming device list updates (`host:track-devices*`).
    pub fn track_devices(&self, format: DeviceInfoFormat) -> Result<DeviceTrackerIter> {
        self.track_devices_with_cancel(format, CancelHandle::new())
    }

    /// Cancellable variant of [`Self::track_devices`].
    pub fn track_devices_with_cancel(
        &self,
        format: DeviceInfoFormat,
        cancel: CancelHandle,
    ) -> Result<DeviceTrackerIter> {
        self.session.check_open()?;
        let service = match format {
            DeviceInfoFormat::Short => "host:track-devices",
            DeviceInfoFormat::Long => "host:track-devices-l",
            DeviceInfoFormat::BinaryProto => "host:track-devices-proto-binary",
        };
        let mut channel = start_host_query(
            self.session.provider(),
            None,
            service,
            service,
            self.session.config().connect_timeout,
            &cancel,
        )?;
        // Streaming track queries wait indefinitely for updates until closed or cancelled.
        channel.set_deadline(None);
        Ok(DeviceTrackerIter { channel, format, done: false })
    }

    /// Kills the running ADB server (`host:kill`).
    pub fn kill(&self) -> Result<()> {
        self.kill_with_cancel(&CancelHandle::new())
    }

    /// Cancellable variant of [`Self::kill`].
    pub fn kill_with_cancel(&self, cancel: &CancelHandle) -> Result<()> {
        self.session.check_open()?;
        match start_host_query(
            self.session.provider(),
            None,
            "host:kill",
            "host:kill",
            self.session.config().connect_timeout,
            cancel,
        ) {
            Ok(_channel) => Ok(()),
            // ADB server may terminate immediately without sending OKAY.
            Err(err) if err.is_eof() => Ok(()),
            Err(err) => Err(err),
        }
    }

    /// Checks whether mDNS is supported on this ADB server (`host:mdns:check`).
    pub fn mdns_check(&self) -> Result<MdnsCheckResult> {
        self.mdns_check_with_cancel(&CancelHandle::new())
    }

    /// Cancellable variant of [`Self::mdns_check`].
    pub fn mdns_check_with_cancel(&self, cancel: &CancelHandle) -> Result<MdnsCheckResult> {
        self.session.check_open()?;
        let text = run_host_query(
            self.session.provider(),
            "host:mdns:check",
            self.session.config().connect_timeout,
            cancel,
        )?;
        Ok(parse_mdns_check(&text))
    }

    /// Returns mDNS services known to the ADB server (`host:mdns:services`).
    pub fn mdns_services(&self) -> Result<MdnsServiceList> {
        self.mdns_services_with_cancel(&CancelHandle::new())
    }

    /// Cancellable variant of [`Self::mdns_services`].
    pub fn mdns_services_with_cancel(&self, cancel: &CancelHandle) -> Result<MdnsServiceList> {
        self.session.check_open()?;
        let text = run_host_query(
            self.session.provider(),
            "host:mdns:services",
            self.session.config().connect_timeout,
            cancel,
        )?;
        Ok(parse_mdns_services_text(&text))
    }

    /// Starts streaming mDNS service updates (`host:track-mdns-services`).
    pub fn track_mdns_services(&self) -> Result<MdnsServicesTrackerIter> {
        self.track_mdns_services_with_cancel(CancelHandle::new())
    }

    /// Cancellable variant of [`Self::track_mdns_services`].
    pub fn track_mdns_services_with_cancel(
        &self,
        cancel: CancelHandle,
    ) -> Result<MdnsServicesTrackerIter> {
        self.session.check_open()?;
        let service = "host:track-mdns-services";
        let mut channel = start_host_query(
            self.session.provider(),
            None,
            service,
            service,
            self.session.config().connect_timeout,
            &cancel,
        )?;
        channel.set_deadline(None);
        Ok(MdnsServicesTrackerIter { channel, done: false })
    }

    /// Pairs the ADB server with a wireless device (`host:pair:<code?>:<address>`).
    pub fn pair(&self, device_address: &DeviceAddress, pairing_code: &str) -> Result<PairResult> {
        self.pair_with_cancel(device_address, pairing_code, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::pair`].
    pub fn pair_with_cancel(
        &self,
        device_address: &DeviceAddress,
        pairing_code: &str,
        cancel: &CancelHandle,
    ) -> Result<PairResult> {
        self.session.check_open()?;
        let service = format!("host:pair:{pairing_code}:{device_address}");
        let output = run_host_query(
            self.session.provider(),
            &service,
            self.session.config().connect_timeout,
            cancel,
        )?;
        Ok(parse_pair_result(&output))
    }

    /// Returns the [`DeviceState`] of `device` (`<host_prefix>:get-state`).
    pub fn get_state(&self, device: &DeviceSelector) -> Result<DeviceState> {
        self.get_state_with_cancel(device, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::get_state`].
    pub fn get_state_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: &CancelHandle,
    ) -> Result<DeviceState> {
        self.session.check_open()?;
        let state = run_host_device_query(
            self.session.provider(),
            device,
            "get-state",
            self.session.config().connect_timeout,
            cancel,
        )?;
        Ok(DeviceState::parse_state(&state))
    }

    /// Returns the serial number of `device` (`<host_prefix>:get-serialno`).
    ///
    /// When `force_round_trip` is `false` and `device` already contains a serial number,
    /// returns it directly without contacting the ADB server.
    pub fn get_serial_no(&self, device: &DeviceSelector, force_round_trip: bool) -> Result<String> {
        self.get_serial_no_with_cancel(device, force_round_trip, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::get_serial_no`].
    pub fn get_serial_no_with_cancel(
        &self,
        device: &DeviceSelector,
        force_round_trip: bool,
        cancel: &CancelHandle,
    ) -> Result<String> {
        self.session.check_open()?;
        if !force_round_trip && let Some(sn) = device.serial_number() {
            return Ok(sn.to_string());
        }
        run_host_device_query(
            self.session.provider(),
            device,
            "get-serialno",
            self.session.config().connect_timeout,
            cancel,
        )
    }

    /// Returns the `dev-path` of `device` (`<host_prefix>:get-devpath`).
    pub fn get_dev_path(&self, device: &DeviceSelector) -> Result<String> {
        self.get_dev_path_with_cancel(device, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::get_dev_path`].
    pub fn get_dev_path_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: &CancelHandle,
    ) -> Result<String> {
        self.session.check_open()?;
        run_host_device_query(
            self.session.provider(),
            device,
            "get-devpath",
            self.session.config().connect_timeout,
            cancel,
        )
    }

    /// Returns the raw list of features supported by `device` (`<host_prefix>:features`).
    pub fn features(&self, device: &DeviceSelector) -> Result<Vec<String>> {
        self.features_with_cancel(device, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::features`].
    pub fn features_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: &CancelHandle,
    ) -> Result<Vec<String>> {
        self.session.check_open()?;
        let features_str = run_host_device_query(
            self.session.provider(),
            device,
            "features",
            self.session.config().connect_timeout,
            cancel,
        )?;
        Ok(parse_feature_list(&features_str))
    }

    /// Returns the deduplicated list of features supported by both `device` and the ADB host,
    /// preserving host-feature order (matching Kotlin's `hostFeatures.toSet().intersect(...)`).
    pub fn available_features(&self, device: &DeviceSelector) -> Result<Vec<String>> {
        self.available_features_with_cancel(device, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::available_features`].
    pub fn available_features_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: &CancelHandle,
    ) -> Result<Vec<String>> {
        self.session.check_open()?;
        // Reproduce Kotlin's ConnectedDevicesDeviceCacheProvider probe: resolve serial number
        // via get_serial_no(force_round_trip=false), swallowing FAIL responses so non-serial
        // selectors emit the identical `:get-serialno` request on the wire.
        match self.get_serial_no_with_cancel(device, false, cancel) {
            Ok(_) | Err(AdbError::HostFail { .. }) | Err(AdbError::DeviceFail { .. }) => {}
            Err(err) => return Err(err),
        }

        let device_features: HashSet<String> =
            self.features_with_cancel(device, cancel)?.into_iter().collect();
        let host_features = self.host_features_with_cancel(cancel)?;
        let mut seen = HashSet::new();
        let mut out = Vec::new();
        for f in host_features {
            if device_features.contains(&f) && seen.insert(f.clone()) {
                out.push(f);
            }
        }
        Ok(out)
    }

    /// Returns true if `feature` is supported by both `device` and the ADB host.
    pub fn has_available_feature(&self, device: &DeviceSelector, feature: &str) -> Result<bool> {
        self.has_available_feature_with_cancel(device, feature, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::has_available_feature`].
    pub fn has_available_feature_with_cancel(
        &self,
        device: &DeviceSelector,
        feature: &str,
        cancel: &CancelHandle,
    ) -> Result<bool> {
        Ok(self.available_features_with_cancel(device, cancel)?.iter().any(|f| f == feature))
    }

    /// Returns true if a device with `serial_number` is currently known to the ADB server.
    pub fn is_known_device(&self, serial_number: &str) -> Result<bool> {
        self.is_known_device_with_cancel(serial_number, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::is_known_device`].
    pub fn is_known_device_with_cancel(
        &self,
        serial_number: &str,
        cancel: &CancelHandle,
    ) -> Result<bool> {
        let list = self.devices_with_cancel(DeviceInfoFormat::Short, cancel)?;
        Ok(list.entries.iter().any(|d| d.serial_number == serial_number))
    }

    /// Returns all active forward socket rules (`host:list-forward`).
    pub fn list_forward(&self) -> Result<ForwardSocketList> {
        self.list_forward_with_cancel(&CancelHandle::new())
    }

    /// Cancellable variant of [`Self::list_forward`].
    pub fn list_forward_with_cancel(&self, cancel: &CancelHandle) -> Result<ForwardSocketList> {
        self.session.check_open()?;
        let data = run_host_query(
            self.session.provider(),
            "host:list-forward",
            self.session.config().connect_timeout,
            cancel,
        )?;
        Ok(parse_forward_socket_list(&data))
    }

    /// Creates a forward socket rule from `local` to `remote` on `device`.
    /// Returns the server's optional reply string (e.g. bound TCP port when `local` is `tcp:0`).
    pub fn forward(
        &self,
        device: &DeviceSelector,
        local: &SocketSpec,
        remote: &SocketSpec,
        rebind: bool,
    ) -> Result<Option<String>> {
        self.forward_with_cancel(device, local, remote, rebind, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::forward`].
    pub fn forward_with_cancel(
        &self,
        device: &DeviceSelector,
        local: &SocketSpec,
        remote: &SocketSpec,
        rebind: bool,
        cancel: &CancelHandle,
    ) -> Result<Option<String>> {
        self.session.check_open()?;
        let rebind_part = if rebind { "" } else { "norebind:" };
        let query = format!(
            "forward:{rebind_part}{};{}",
            local.to_query_string(),
            remote.to_query_string()
        );
        run_host_device_query2(
            self.session.provider(),
            device,
            &query,
            self.session.config().connect_timeout,
            cancel,
            OkayDataExpectation::Optional,
        )
    }

    /// Removes a specific forward socket rule on `device`.
    pub fn kill_forward(&self, device: &DeviceSelector, local: &SocketSpec) -> Result<()> {
        self.kill_forward_with_cancel(device, local, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::kill_forward`].
    pub fn kill_forward_with_cancel(
        &self,
        device: &DeviceSelector,
        local: &SocketSpec,
        cancel: &CancelHandle,
    ) -> Result<()> {
        self.session.check_open()?;
        let query = format!("killforward:{}", local.to_query_string());
        run_host_device_query2(
            self.session.provider(),
            device,
            &query,
            self.session.config().connect_timeout,
            cancel,
            OkayDataExpectation::NotExpected,
        )?;
        Ok(())
    }

    /// Removes all forward socket rules for `device`.
    pub fn kill_forward_all(&self, device: &DeviceSelector) -> Result<()> {
        self.kill_forward_all_with_cancel(device, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::kill_forward_all`].
    pub fn kill_forward_all_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: &CancelHandle,
    ) -> Result<()> {
        self.session.check_open()?;
        run_host_device_query2(
            self.session.provider(),
            device,
            "killforward-all",
            self.session.config().connect_timeout,
            cancel,
            OkayDataExpectation::NotExpected,
        )?;
        Ok(())
    }

    /// Connects the ADB server to a network device (`host:connect:<addr>`).
    pub fn connect(&self, device_address: &DeviceAddress) -> Result<()> {
        self.connect_with_cancel(device_address, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::connect`].
    pub fn connect_with_cancel(
        &self,
        device_address: &DeviceAddress,
        cancel: &CancelHandle,
    ) -> Result<()> {
        self.session.check_open()?;
        let service = format!("host:connect:{device_address}");
        run_host_query_with_expectation(
            self.session.provider(),
            &service,
            self.session.config().connect_timeout,
            cancel,
            OkayDataExpectation::NotExpected,
        )?;
        Ok(())
    }

    /// Disconnects the ADB server from a network device (`host:disconnect:<addr>`).
    pub fn disconnect(&self, device_address: &DeviceAddress) -> Result<()> {
        self.disconnect_with_cancel(device_address, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::disconnect`].
    pub fn disconnect_with_cancel(
        &self,
        device_address: &DeviceAddress,
        cancel: &CancelHandle,
    ) -> Result<()> {
        self.session.check_open()?;
        let service = format!("host:disconnect:{device_address}");
        run_host_query_with_expectation(
            self.session.provider(),
            &service,
            self.session.config().connect_timeout,
            cancel,
            OkayDataExpectation::NotExpected,
        )?;
        Ok(())
    }

    /// Waits for `device` to reach `state` over `transport` (`<host_prefix>:wait-for-<transport>-<state>`).
    pub fn wait_for(
        &self,
        device: &DeviceSelector,
        state: WaitForState,
        transport: WaitForTransport,
    ) -> Result<()> {
        self.wait_for_with_cancel(device, state, transport, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::wait_for`].
    pub fn wait_for_with_cancel(
        &self,
        device: &DeviceSelector,
        state: WaitForState,
        transport: WaitForTransport,
        cancel: &CancelHandle,
    ) -> Result<()> {
        self.session.check_open()?;
        let query = format!("wait-for-{}-{}", transport.to_query_string(), state.to_query_string());
        run_host_device_query2(
            self.session.provider(),
            device,
            &query,
            self.session.config().connect_timeout,
            cancel,
            OkayDataExpectation::NotExpected,
        )?;
        Ok(())
    }
}

/// Blocking iterator yielding [`DeviceList`] updates from `host:track-devices*`.
///
/// Dropping this iterator closes the underlying TCP connection. Call [`Self::cancel_handle`]
/// from another thread to unblock a blocked `next()` call immediately.
pub struct DeviceTrackerIter {
    channel: AdbChannel,
    format: DeviceInfoFormat,
    done: bool,
}

impl DeviceTrackerIter {
    /// Returns a [`CancelHandle`] that cancels and unblocks this tracker stream.
    pub fn cancel_handle(&self) -> CancelHandle {
        self.channel.cancel_handle()
    }
}

impl Iterator for DeviceTrackerIter {
    type Item = Result<DeviceList>;

    fn next(&mut self) -> Option<Self::Item> {
        if self.done {
            return None;
        }
        let item = match self.channel.read_length_prefixed_bytes() {
            Ok(bytes) => match self.format {
                DeviceInfoFormat::BinaryProto => parse_devices_proto(&bytes),
                DeviceInfoFormat::Short | DeviceInfoFormat::Long => {
                    let text = String::from_utf8_lossy(&bytes);
                    parse_devices_text(&text, self.format)
                }
            },
            Err(err) => Err(err),
        };
        if item.is_err() {
            self.done = true;
        }
        Some(item)
    }
}

impl Drop for DeviceTrackerIter {
    fn drop(&mut self) {
        let _ = self.channel.shutdown_both();
    }
}

/// Blocking iterator yielding [`MdnsServices`] snapshots from `host:track-mdns-services`.
///
/// Dropping this iterator closes the underlying TCP connection. Call [`Self::cancel_handle`]
/// from another thread to unblock a blocked `next()` call immediately.
pub struct MdnsServicesTrackerIter {
    channel: AdbChannel,
    done: bool,
}

impl MdnsServicesTrackerIter {
    /// Returns a [`CancelHandle`] that cancels and unblocks this tracker stream.
    pub fn cancel_handle(&self) -> CancelHandle {
        self.channel.cancel_handle()
    }
}

impl Iterator for MdnsServicesTrackerIter {
    type Item = Result<MdnsServices>;

    fn next(&mut self) -> Option<Self::Item> {
        if self.done {
            return None;
        }
        let item = match self.channel.read_length_prefixed_bytes() {
            Ok(bytes) => parse_mdns_services_proto(&bytes),
            Err(err) => Err(err),
        };
        if item.is_err() {
            self.done = true;
        }
        Some(item)
    }
}

impl Drop for MdnsServicesTrackerIter {
    fn drop(&mut self) {
        let _ = self.channel.shutdown_both();
    }
}
