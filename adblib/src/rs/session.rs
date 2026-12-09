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

use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use crate::activity_manager::AdbActivityManagerServices;
use crate::channel::{AdbChannel, CancelHandle, ChannelProvider, LocalHostChannelProvider};
use crate::config::AdbConfig;
use crate::connected_devices_tracker::{
    ConnectedDevicesTracker, ConnectedDevicesTrackerInner, DeviceInfoTrackerIter,
    SessionDeviceTrackerInner, TrackedDeviceListIter,
};
use crate::device_services::AdbDeviceServices;
use crate::error::{AdbError, Result};
use crate::host_services::AdbHostServices;
use crate::package_manager::AdbPackageManagerServices;
use crate::types::DeviceSelector;

/// Entry point to ADB host and device services.
///
/// `AdbSession` is cheaply cloneable (`Arc`-backed) and `Send + Sync`. Calling [`AdbSession::close`]
/// marks the session closed, stops any background device trackers, marks all tracked
/// [`crate::ConnectedDevice`] handles disconnected (clearing their caches), and causes subsequent
/// operations to return [`AdbError::ClosedSession`].
#[derive(Clone)]
pub struct AdbSession {
    inner: Arc<SessionInner>,
}

struct SessionChannelProvider {
    inner: Arc<dyn ChannelProvider>,
    session_cancel: CancelHandle,
}

impl ChannelProvider for SessionChannelProvider {
    fn create_channel(&self, timeout: Duration, cancel: &CancelHandle) -> Result<AdbChannel> {
        if self.session_cancel.is_cancelled() {
            return Err(AdbError::ClosedSession);
        }
        let op_cancel = CancelHandle::new();
        let op_for_caller = op_cancel.clone();
        let caller_guard = cancel.attach_waker(move || op_for_caller.cancel());
        let op_for_session = op_cancel.clone();
        let session_guard = self.session_cancel.attach_waker(move || op_for_session.cancel());
        let ch = self.inner.create_channel(timeout, &op_cancel)?;
        ch.attach_cancel_guard(caller_guard);
        ch.attach_cancel_guard(session_guard);
        Ok(ch)
    }
}

pub(crate) struct SessionInner {
    provider: SessionChannelProvider,
    config: AdbConfig,
    closed: AtomicBool,
    tracker_cancel: CancelHandle,
    device_trackers: Mutex<HashMap<Duration, Arc<SessionDeviceTrackerInner>>>,
    connected_devices_tracker: Mutex<Option<Arc<ConnectedDevicesTrackerInner>>>,
}

impl SessionInner {
    fn shutdown_trackers(&self) {
        self.tracker_cancel.cancel();
        let trackers: Vec<Arc<SessionDeviceTrackerInner>> = {
            let map = self.device_trackers.lock().unwrap_or_else(|p| p.into_inner());
            map.values().cloned().collect()
        };
        for tracker in trackers {
            tracker.join();
        }
    }
}

impl Drop for SessionInner {
    fn drop(&mut self) {
        self.closed.store(true, Ordering::SeqCst);
        self.shutdown_trackers();
    }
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
        let tracker_cancel = CancelHandle::new();
        let session_provider =
            SessionChannelProvider { inner: provider, session_cancel: tracker_cancel.clone() };
        Self {
            inner: Arc::new(SessionInner {
                provider: session_provider,
                config,
                closed: AtomicBool::new(false),
                tracker_cancel,
                device_trackers: Mutex::new(HashMap::new()),
                connected_devices_tracker: Mutex::new(None),
            }),
        }
    }

    pub(crate) fn from_inner(inner: Arc<SessionInner>) -> Self {
        Self { inner }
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

    /// Returns the lazily initialized [`ConnectedDevicesTracker`] for this session.
    ///
    /// Returns [`AdbError::ClosedSession`] if [`Self::close`] has already been called.
    pub fn connected_devices_tracker(&self) -> Result<ConnectedDevicesTracker> {
        self.check_open()?;
        let tracker_inner = {
            let mut slot =
                self.inner.connected_devices_tracker.lock().unwrap_or_else(|p| p.into_inner());
            if let Some(existing) = slot.as_ref() {
                Arc::clone(existing)
            } else {
                let upstream =
                    self.get_or_start_device_tracker(self.inner.config.track_devices_retry_delay)?;
                let created = ConnectedDevicesTrackerInner::new();
                let listener_target = Arc::clone(&created);
                upstream.register_listener(Arc::new(move |tracked| {
                    listener_target.on_tracked_device_list(tracked);
                }));
                *slot = Some(Arc::clone(&created));
                created
            }
        };
        Ok(ConnectedDevicesTracker::new(self.clone(), tracker_inner))
    }

    /// Subscribes to session-level [`crate::TrackedDeviceList`] updates using
    /// [`AdbConfig::track_devices_retry_delay`].
    pub fn track_devices(&self) -> Result<TrackedDeviceListIter> {
        self.track_devices_with_cancel(CancelHandle::new())
    }

    /// Cancellable variant of [`Self::track_devices`].
    pub fn track_devices_with_cancel(&self, cancel: CancelHandle) -> Result<TrackedDeviceListIter> {
        self.track_devices_with_retry_delay_and_cancel(
            self.inner.config.track_devices_retry_delay,
            cancel,
        )
    }

    /// Subscribes to session-level [`crate::TrackedDeviceList`] updates with a custom reconnect
    /// `retry_delay`.
    pub fn track_devices_with_retry_delay(
        &self,
        retry_delay: Duration,
    ) -> Result<TrackedDeviceListIter> {
        self.track_devices_with_retry_delay_and_cancel(retry_delay, CancelHandle::new())
    }

    /// Cancellable variant of [`Self::track_devices_with_retry_delay`].
    pub fn track_devices_with_retry_delay_and_cancel(
        &self,
        retry_delay: Duration,
        cancel: CancelHandle,
    ) -> Result<TrackedDeviceListIter> {
        self.check_open()?;
        let tracker = self.get_or_start_device_tracker(retry_delay)?;
        Ok(tracker.subscribe(cancel))
    }

    /// Tracks [`crate::DeviceInfo`] state transitions for a single `device` selector, terminating
    /// cleanly when the device disconnects or the ADB tracking connection ends/restarts.
    pub fn track_device_info(&self, device: &DeviceSelector) -> Result<DeviceInfoTrackerIter> {
        self.track_device_info_with_cancel(device, CancelHandle::new())
    }

    /// Cancellable variant of [`Self::track_device_info`].
    pub fn track_device_info_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: CancelHandle,
    ) -> Result<DeviceInfoTrackerIter> {
        let upstream = self.track_devices_with_cancel(cancel.clone())?;
        Ok(DeviceInfoTrackerIter::new(self.clone(), device.clone(), upstream, cancel))
    }

    fn get_or_start_device_tracker(
        &self,
        retry_delay: Duration,
    ) -> Result<Arc<SessionDeviceTrackerInner>> {
        let mut map = self.inner.device_trackers.lock().unwrap_or_else(|p| p.into_inner());
        if self.is_closed() {
            return Err(AdbError::ClosedSession);
        }
        if let Some(existing) = map.get(&retry_delay) {
            return Ok(Arc::clone(existing));
        }
        let started = SessionDeviceTrackerInner::start(
            Arc::downgrade(&self.inner),
            retry_delay,
            self.inner.tracker_cancel.clone(),
        );
        map.insert(retry_delay, Arc::clone(&started));
        Ok(started)
    }

    /// Reproduces Kotlin's `ConnectedDevicesDeviceCacheProvider.withDeviceCacheIfAvailable`:
    /// touches `connected_devices_tracker()`, resolves the device serial via `get_serial_no(false)`,
    /// and uses the `ConnectedDevice`'s cache if currently tracked (otherwise runs `compute` directly).
    pub(crate) fn with_device_cache_if_available<T, F>(
        &self,
        device: &DeviceSelector,
        key: &'static str,
        cancel: &CancelHandle,
        compute: F,
    ) -> Result<T>
    where
        T: Clone + Send + Sync + 'static,
        F: FnOnce() -> Result<T>,
    {
        if cancel.is_cancelled() {
            return Err(AdbError::Cancelled);
        }
        let tracker = self.connected_devices_tracker()?;
        if let Some(connected) = tracker.device_with_cancel(device, cancel)? {
            connected.cache().get_or_try_put(key, compute)
        } else {
            compute()
        }
    }

    /// Returns the configuration for this session.
    pub fn config(&self) -> &AdbConfig {
        &self.inner.config
    }

    /// Returns true if [`Self::close`] has been called on this session.
    pub fn is_closed(&self) -> bool {
        self.inner.closed.load(Ordering::SeqCst)
    }

    /// Marks this session closed, stops all background trackers, disconnects tracked devices
    /// (clearing their caches), and joins tracker threads. Calling `close()` more than once is a
    /// no-op.
    pub fn close(&self) {
        if !self.inner.closed.swap(true, Ordering::SeqCst) {
            log::debug!("Closing AdbSession");
            self.inner.shutdown_trackers();
        }
    }

    pub(crate) fn check_open(&self) -> Result<()> {
        if self.is_closed() { Err(AdbError::ClosedSession) } else { Ok(()) }
    }

    pub(crate) fn provider(&self) -> &dyn ChannelProvider {
        &self.inner.provider
    }

    /// Registers a waker invoked when this session is closed (or immediately if already closed).
    /// Dropping the returned guard unregisters the waker.
    pub fn attach_close_waker(
        &self,
        waker: impl Fn() + Send + Sync + 'static,
    ) -> crate::channel::CancelWakerGuard {
        self.inner.tracker_cancel.attach_waker(waker)
    }

    pub(crate) fn session_cancel(&self) -> &CancelHandle {
        &self.inner.tracker_cancel
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Read;
    use std::net::TcpListener;

    #[test]
    fn session_close_unblocks_in_flight_operation() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let (accepted_tx, accepted_rx) = std::sync::mpsc::channel();
        let server = std::thread::spawn(move || {
            let (mut s, _) = listener.accept().unwrap();
            let _ = accepted_tx.send(());
            let mut buf = [0u8; 64];
            while let Ok(n) = s.read(&mut buf) {
                if n == 0 {
                    break;
                }
            }
        });

        let session = AdbSession::connect_localhost_with_config(
            port,
            AdbConfig { connect_timeout: Duration::from_secs(10), ..AdbConfig::default() },
        );
        let session_bg = session.clone();
        let op_thread = std::thread::spawn(move || session_bg.host().version());

        accepted_rx.recv_timeout(Duration::from_secs(2)).unwrap();
        session.close();

        let err = op_thread.join().unwrap().unwrap_err();
        assert!(
            matches!(err, AdbError::Cancelled | AdbError::ClosedSession),
            "expected Cancelled or ClosedSession after session.close(), got {err:?}"
        );
        server.join().unwrap();
    }
}
