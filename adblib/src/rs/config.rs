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

//! Configuration knobs for [`crate::AdbSession`], mirroring Kotlin's `AdbLibProperties`.

use std::time::Duration;

/// Default buffer size (64 KiB) for shell and sync operations, matching `AdbLibProperties`.
pub const DEFAULT_BUFFER_SIZE: usize = 64 * 1024;

/// Configuration parameters for an [`crate::AdbSession`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AdbConfig {
    /// Timeout waiting for connections and standard host/device queries.
    /// Defaults to 10 seconds (`com.android.adblib.session.connection.timeout`).
    pub connect_timeout: Duration,

    /// Delay between reconnect attempts for `track-devices` in the tracker.
    /// Defaults to 2 seconds (`com.android.adblib.track.devices.retry.delay`).
    pub track_devices_retry_delay: Duration,

    /// Default buffer size for shell/exec/abb operations (default: 64 KiB).
    pub default_shell_buffer_size: usize,

    /// Default buffer size for sync operations (default: 64 KiB).
    pub default_sync_buffer_size: usize,

    /// Timeout waiting for the `am` service to become ready on a device (default: 10s).
    pub am_service_timeout: Duration,

    /// Retry delay between `am` readiness probes (default: 1s).
    pub am_service_retry_delay: Duration,

    /// Timeout waiting for the `pm` service to become ready on a device (default: 10s).
    pub pm_service_timeout: Duration,

    /// Retry delay between `pm` readiness probes (default: 1s).
    pub pm_service_retry_delay: Duration,

    /// Optional fixed UTC epoch seconds override used for deterministic timestamps (e.g. Sync send).
    pub override_utc_now_epoch_secs: Option<i64>,
}

impl Default for AdbConfig {
    fn default() -> Self {
        Self {
            connect_timeout: Duration::from_secs(10),
            track_devices_retry_delay: Duration::from_secs(2),
            default_shell_buffer_size: DEFAULT_BUFFER_SIZE,
            default_sync_buffer_size: DEFAULT_BUFFER_SIZE,
            am_service_timeout: Duration::from_secs(10),
            am_service_retry_delay: Duration::from_secs(1),
            pm_service_timeout: Duration::from_secs(10),
            pm_service_retry_delay: Duration::from_secs(1),
            override_utc_now_epoch_secs: None,
        }
    }
}
