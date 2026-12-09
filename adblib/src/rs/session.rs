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

//! [`AdbSession`]: shared, thread-safe entry point for ADB host and device services.

use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};

use crate::activity_manager::AdbActivityManagerServices;
use crate::channel::{ChannelProvider, LocalHostChannelProvider};
use crate::config::AdbConfig;
use crate::device_services::AdbDeviceServices;
use crate::error::{AdbError, Result};
use crate::host_services::AdbHostServices;
use crate::package_manager::AdbPackageManagerServices;

/// Entry point to ADB host and device services.
///
/// `AdbSession` is cheaply cloneable (`Arc`-backed) and `Send + Sync`. Calling [`AdbSession::close`]
/// marks the session closed so all subsequent operations return [`AdbError::ClosedSession`].
#[derive(Clone)]
pub struct AdbSession {
    inner: Arc<SessionInner>,
}

pub(crate) struct SessionInner {
    provider: Arc<dyn ChannelProvider>,
    config: AdbConfig,
    closed: AtomicBool,
}

impl std::fmt::Debug for AdbSession {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("AdbSession")
            .field("closed", &self.is_closed())
            .field("config", &self.inner.config)
            .finish()
    }
}

impl AdbSession {
    /// Creates a new session backed by a custom [`ChannelProvider`] and [`AdbConfig`].
    pub fn new(provider: Arc<dyn ChannelProvider>, config: AdbConfig) -> Self {
        Self { inner: Arc::new(SessionInner { provider, config, closed: AtomicBool::new(false) }) }
    }

    /// Creates a session connecting to an ADB server on `localhost:<port>` with default config.
    pub fn connect_localhost(port: u16) -> Self {
        Self::connect_localhost_with_config(port, AdbConfig::default())
    }

    /// Creates a session connecting to an ADB server on `localhost:<port>` with custom config.
    pub fn connect_localhost_with_config(port: u16, config: AdbConfig) -> Self {
        Self::new(Arc::new(LocalHostChannelProvider::fixed_port(port)), config)
    }

    /// Returns a handle to ADB host-level services (`host:*`).
    pub fn host(&self) -> AdbHostServices<'_> {
        AdbHostServices::new(self)
    }

    /// Returns a handle to ADB device-scoped services (`<transport>:*`).
    pub fn device(&self) -> AdbDeviceServices<'_> {
        AdbDeviceServices::new(self)
    }

    /// Returns a handle to ActivityManager (`am`) device services.
    pub fn activity_manager(&self) -> AdbActivityManagerServices<'_> {
        AdbActivityManagerServices::new(self)
    }

    /// Returns a handle to PackageManager (`pm`) device services.
    pub fn package_manager(&self) -> AdbPackageManagerServices<'_> {
        AdbPackageManagerServices::new(self)
    }

    /// Returns the configuration for this session.
    pub fn config(&self) -> &AdbConfig {
        &self.inner.config
    }

    /// Returns true if [`Self::close`] has been called on this session.
    pub fn is_closed(&self) -> bool {
        self.inner.closed.load(Ordering::SeqCst)
    }

    /// Marks this session closed. Calling `close()` more than once is a no-op.
    pub fn close(&self) {
        if !self.inner.closed.swap(true, Ordering::SeqCst) {
            log::debug!("Closing AdbSession");
        }
    }

    pub(crate) fn check_open(&self) -> Result<()> {
        if self.is_closed() { Err(AdbError::ClosedSession) } else { Ok(()) }
    }

    pub(crate) fn provider(&self) -> &dyn ChannelProvider {
        self.inner.provider.as_ref()
    }
}
