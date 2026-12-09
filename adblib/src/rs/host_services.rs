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

use crate::channel::{CancelHandle, run_host_query, start_host_query};
use crate::error::Result;
use crate::protocol::devices::{parse_devices_proto, parse_devices_text};
use crate::protocol::{parse_feature_list, parse_version};
use crate::session::AdbSession;
use crate::types::{DeviceInfoFormat, DeviceList};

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
                // Mirrors Kotlin's AdbHostServicesImpl.devices(BINARY_PROTO_FORMAT):
                // calls trackDevices(BINARY_PROTO_FORMAT).first().
                let service = "host:track-devices-proto-binary";
                let mut channel = start_host_query(
                    self.session.provider(),
                    None,
                    service,
                    service,
                    timeout,
                    cancel,
                )?;
                // Once connected & OKAY received, track-devices reads length-prefixed payload
                // with no read deadline (matching Kotlin TrackDevicesService.INFINITE).
                channel.set_deadline(None);
                let payload = channel.read_length_prefixed_bytes()?;
                parse_devices_proto(&payload)
            }
        }
    }
}
