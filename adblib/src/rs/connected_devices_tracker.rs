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

//! [`ConnectedDevicesTracker`], session-level `track_devices`, and `track_device_info`.

use std::collections::{BTreeMap, HashMap};
use std::sync::{Arc, Mutex, Weak};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use crate::channel::CancelHandle;
use crate::connected_device::{ConnectedDevice, ConnectedDeviceInner, StateWatch, StateWatchIter};
use crate::error::{AdbError, Result};
use crate::session::{AdbSession, SessionInner};
use crate::types::{
    DeviceInfo, DeviceInfoFormat, DeviceList, DeviceSelector, StateFlowStatus, TrackedDeviceList,
    features,
};

/// Snapshot of tracked [`ConnectedDevice`]s paired with [`StateFlowStatus`], mirroring Kotlin's
/// `ConnectedDeviceList`.
#[derive(Debug, Clone)]
pub struct ConnectedDeviceList {
    pub devices: Vec<ConnectedDevice>,
    pub flow_status: StateFlowStatus,
}

impl PartialEq for ConnectedDeviceList {
    fn eq(&self, other: &Self) -> bool {
        self.devices == other.devices && self.flow_status == other.flow_status
    }
}

impl Eq for ConnectedDeviceList {}

/// Internal snapshot storing `Arc<ConnectedDeviceInner>` (without strong `AdbSession` refs so
/// `SessionInner` has zero reference cycles).
#[derive(Clone)]
struct InternalConnectedDeviceList {
    devices: Vec<Arc<ConnectedDeviceInner>>,
    flow_status: StateFlowStatus,
}

impl PartialEq for InternalConnectedDeviceList {
    fn eq(&self, other: &Self) -> bool {
        self.flow_status == other.flow_status
            && self.devices.len() == other.devices.len()
            && self.devices.iter().zip(other.devices.iter()).all(|(a, b)| Arc::ptr_eq(a, b))
    }
}

impl Eq for InternalConnectedDeviceList {}

impl InternalConnectedDeviceList {
    fn into_public(self, session: &AdbSession) -> ConnectedDeviceList {
        ConnectedDeviceList {
            devices: self
                .devices
                .into_iter()
                .map(|inner| ConnectedDevice::from_parts(session.clone(), inner))
                .collect(),
            flow_status: self.flow_status,
        }
    }
}

type TrackListener = Arc<dyn Fn(&TrackedDeviceList) + Send + Sync>;

/// Per-`(session, retry_delay)` background device tracker shared by `AdbSession::track_devices`
/// and (for the default delay) [`ConnectedDevicesTracker`].
pub(crate) struct SessionDeviceTrackerInner {
    watch: StateWatch<TrackedDeviceList>,
    publish_lock: Mutex<()>,
    listeners: Mutex<Vec<TrackListener>>,
    join_handle: Mutex<Option<JoinHandle<()>>>,
}

impl SessionDeviceTrackerInner {
    pub(crate) fn start(
        session_weak: Weak<SessionInner>,
        retry_delay: Duration,
        cancel: CancelHandle,
    ) -> Arc<Self> {
        let initial = TrackedDeviceList {
            connection_id: 0,
            device_list: DeviceList::empty(),
            flow_status: StateFlowStatus::start_of_flow(),
        };
        let tracker = Arc::new(Self {
            watch: StateWatch::new(initial),
            publish_lock: Mutex::new(()),
            listeners: Mutex::new(Vec::new()),
            join_handle: Mutex::new(None),
        });

        let tracker_for_thread = Arc::clone(&tracker);
        let handle =
            thread::Builder::new().name("adblib-device-tracker".to_string()).spawn(move || {
                tracker_for_thread.run_loop(session_weak, retry_delay, cancel);
            });

        match handle {
            Ok(h) => {
                *tracker.join_handle.lock().unwrap_or_else(|p| p.into_inner()) = Some(h);
            }
            Err(err) => {
                log::error!("Failed to spawn adblib-device-tracker thread: {err}");
                tracker.publish(TrackedDeviceList {
                    connection_id: 0,
                    device_list: DeviceList::empty(),
                    flow_status: StateFlowStatus::end_of_flow(),
                });
            }
        }
        tracker
    }

    pub(crate) fn subscribe(&self, cancel: CancelHandle) -> TrackedDeviceListIter {
        TrackedDeviceListIter { inner: self.watch.subscribe(cancel) }
    }

    pub(crate) fn register_listener(&self, listener: TrackListener) {
        let _pub_guard = self.publish_lock.lock().unwrap_or_else(|p| p.into_inner());
        let snapshot = self.watch.get();
        if !snapshot.flow_status.is_start_of_flow() {
            listener(&snapshot);
        }
        self.listeners.lock().unwrap_or_else(|p| p.into_inner()).push(listener);
    }

    pub(crate) fn join(&self) {
        let handle = self.join_handle.lock().unwrap_or_else(|p| p.into_inner()).take();
        if let Some(h) = handle
            && h.thread().id() != thread::current().id()
        {
            let _ = h.join();
        }
    }

    fn publish(&self, tracked: TrackedDeviceList) {
        let _pub_guard = self.publish_lock.lock().unwrap_or_else(|p| p.into_inner());
        self.watch.set(tracked.clone());
        let listeners: Vec<TrackListener> =
            self.listeners.lock().unwrap_or_else(|p| p.into_inner()).clone();
        for listener in listeners {
            listener(&tracked);
        }
    }

    fn run_loop(
        &self,
        session_weak: Weak<SessionInner>,
        retry_delay: Duration,
        cancel: CancelHandle,
    ) {
        let mut connection_id: i32 = 0;

        loop {
            if cancel.is_cancelled() {
                break;
            }
            let Some(session_inner) = session_weak.upgrade() else {
                break;
            };
            let session = AdbSession::from_inner(session_inner);
            if session.is_closed() {
                break;
            }

            connection_id = connection_id.wrapping_add(1);
            log::debug!("trackDevices() is starting, connection id={connection_id}");

            let attempt_res = self.run_single_connection(session, connection_id, &cancel);

            match attempt_res {
                Ok(()) => {
                    // Clean iterator end without error shouldn't normally occur, treat as EOF retry.
                    if cancel.is_cancelled() {
                        break;
                    }
                    connection_id = connection_id.wrapping_add(1);
                    self.publish(TrackedDeviceList {
                        connection_id,
                        device_list: DeviceList::empty(),
                        flow_status: StateFlowStatus::retrying("Unexpected EOF"),
                    });
                }
                Err(AdbError::Cancelled | AdbError::ClosedSession) => break,
                Err(err) => {
                    if cancel.is_cancelled() {
                        break;
                    }
                    connection_id = connection_id.wrapping_add(1);
                    log::info!(
                        "trackDevices() failed ({err}), will retry in {}ms, connection id={connection_id}",
                        retry_delay.as_millis()
                    );
                    self.publish(TrackedDeviceList {
                        connection_id,
                        device_list: DeviceList::empty(),
                        flow_status: StateFlowStatus::retrying(err.to_string()),
                    });
                }
            }

            if !cancel.sleep_interruptible(retry_delay) {
                break;
            }
        }

        self.publish(TrackedDeviceList {
            connection_id,
            device_list: DeviceList::empty(),
            flow_status: StateFlowStatus::end_of_flow(),
        });
    }

    fn run_single_connection(
        &self,
        session: AdbSession,
        connection_id: i32,
        cancel: &CancelHandle,
    ) -> Result<()> {
        let host_features = session.host().host_features_with_cancel(cancel)?;
        let format = if host_features.iter().any(|f| f == features::DEVICE_LIST_BINARY_PROTO) {
            DeviceInfoFormat::BinaryProto
        } else {
            DeviceInfoFormat::Long
        };

        let iter = session.host().track_devices_with_cancel(format, cancel.clone())?;
        // Drop the strong AdbSession reference before blocking on `iter` so dropping all external
        // AdbSession handles runs `SessionInner::drop` and stops this background tracker cleanly.
        drop(session);
        for item in iter {
            let device_list = item?;
            self.publish(TrackedDeviceList {
                connection_id,
                device_list,
                flow_status: StateFlowStatus::active(),
            });
        }
        Ok(())
    }
}

/// Blocking iterator yielding [`TrackedDeviceList`] updates from `AdbSession::track_devices`.
pub struct TrackedDeviceListIter {
    inner: StateWatchIter<TrackedDeviceList>,
}

impl TrackedDeviceListIter {
    pub fn cancel_handle(&self) -> CancelHandle {
        self.inner.cancel_handle()
    }
}

impl Iterator for TrackedDeviceListIter {
    type Item = Result<TrackedDeviceList>;

    fn next(&mut self) -> Option<Self::Item> {
        self.inner.next()
    }
}

/// Blocking iterator yielding [`DeviceInfo`] updates for a single device selector from
/// `AdbSession::track_device_info`, terminating cleanly when the device disconnects or the
/// underlying ADB tracking connection ends/restarts.
///
/// Mirrors Kotlin's `DeviceInfoTracker`.
pub struct DeviceInfoTrackerIter {
    session: AdbSession,
    device: DeviceSelector,
    cancel: CancelHandle,
    upstream: TrackedDeviceListIter,
    resolved_serial: Option<String>,
    connection_id: Option<i32>,
    done: bool,
}

impl DeviceInfoTrackerIter {
    pub(crate) fn new(
        session: AdbSession,
        device: DeviceSelector,
        upstream: TrackedDeviceListIter,
        cancel: CancelHandle,
    ) -> Self {
        Self {
            session,
            device,
            cancel,
            upstream,
            resolved_serial: None,
            connection_id: None,
            done: false,
        }
    }

    pub fn cancel_handle(&self) -> CancelHandle {
        self.cancel.clone()
    }

    fn resolve_serial(&mut self) -> Result<Option<&str>> {
        if self.resolved_serial.is_none() {
            let serial = match self.session.host().get_serial_no_with_cancel(
                &self.device,
                false,
                &self.cancel,
            ) {
                Ok(s) => s,
                Err(AdbError::HostFail { .. } | AdbError::DeviceFail { .. }) => {
                    log::info!("Device '{}' not found, ending tracking", self.device);
                    return Ok(None);
                }
                Err(err) => return Err(err),
            };
            self.resolved_serial = Some(serial);
        }
        Ok(self.resolved_serial.as_deref())
    }
}

impl Iterator for DeviceInfoTrackerIter {
    type Item = Result<DeviceInfo>;

    fn next(&mut self) -> Option<Self::Item> {
        if self.done {
            return None;
        }
        loop {
            let tracked = match self.upstream.next()? {
                Ok(t) => t,
                Err(err) => {
                    self.done = true;
                    return Some(Err(err));
                }
            };
            if tracked.flow_status.is_start_of_flow() {
                continue;
            }
            if tracked.flow_status.is_retrying() || tracked.flow_status.is_end_of_flow() {
                self.done = true;
                return None;
            }
            match self.connection_id {
                None => self.connection_id = Some(tracked.connection_id),
                Some(cid) if cid != tracked.connection_id => {
                    self.done = true;
                    return None;
                }
                Some(_) => {}
            }
            let serial = match self.resolve_serial() {
                Ok(Some(s)) => s,
                Ok(None) => {
                    self.done = true;
                    return None;
                }
                Err(err) => {
                    self.done = true;
                    return Some(Err(err));
                }
            };
            match tracked.device_list.entries.into_iter().find(|d| d.serial_number == serial) {
                Some(info) => return Some(Ok(info)),
                None => {
                    self.done = true;
                    return None;
                }
            }
        }
    }
}

struct TrackerDeviceMapState {
    connection_id: Option<i32>,
    devices: BTreeMap<String, Arc<ConnectedDeviceInner>>,
}

pub(crate) struct ConnectedDevicesTrackerInner {
    watch: StateWatch<InternalConnectedDeviceList>,
    map_state: Mutex<TrackerDeviceMapState>,
}

impl ConnectedDevicesTrackerInner {
    pub(crate) fn new() -> Arc<Self> {
        Arc::new(Self {
            watch: StateWatch::new(InternalConnectedDeviceList {
                devices: Vec::new(),
                flow_status: StateFlowStatus::start_of_flow(),
            }),
            map_state: Mutex::new(TrackerDeviceMapState {
                connection_id: None,
                devices: BTreeMap::new(),
            }),
        })
    }

    pub(crate) fn on_tracked_device_list(&self, tracked: &TrackedDeviceList) {
        if tracked.flow_status.is_end_of_flow() {
            let to_close: Vec<Arc<ConnectedDeviceInner>> = {
                let mut st = self.map_state.lock().unwrap_or_else(|p| p.into_inner());
                let vals = st.devices.values().cloned().collect();
                st.devices.clear();
                vals
            };
            for dev in to_close {
                dev.mark_disconnected();
            }
            self.watch.set(InternalConnectedDeviceList {
                devices: Vec::new(),
                flow_status: StateFlowStatus::end_of_flow(),
            });
            return;
        }

        // Build serial -> last DeviceInfo map (matching Kotlin `associateBy { it.serialNumber }`).
        let mut active: HashMap<&str, &DeviceInfo> =
            HashMap::with_capacity(tracked.device_list.entries.len());
        for entry in &tracked.device_list.entries {
            active.insert(entry.serial_number.as_str(), entry);
        }

        let mut to_close: Vec<Arc<ConnectedDeviceInner>> = Vec::new();
        let mut to_update: Vec<(Arc<ConnectedDeviceInner>, DeviceInfo)> = Vec::new();
        let current_devices: Vec<Arc<ConnectedDeviceInner>> = {
            let mut st = self.map_state.lock().unwrap_or_else(|p| p.into_inner());

            // Connection ID reset: close all old handles without emitting an intermediate empty
            // snapshot (matching Kotlin ConnectedDevicesTrackerImpl.kt:57-62).
            if st.connection_id != Some(tracked.connection_id) {
                st.connection_id = Some(tracked.connection_id);
                to_close.extend(st.devices.values().cloned());
                st.devices.clear();
            }

            let removed_serials: Vec<String> =
                st.devices.keys().filter(|sn| !active.contains_key(sn.as_str())).cloned().collect();
            for sn in removed_serials {
                if let Some(dev) = st.devices.remove(&sn) {
                    to_close.push(dev);
                }
            }

            for (&sn, &info) in &active {
                if let Some(existing) = st.devices.get(sn) {
                    to_update.push((Arc::clone(existing), info.clone()));
                } else {
                    st.devices
                        .insert(sn.to_string(), Arc::new(ConnectedDeviceInner::new(info.clone())));
                }
            }

            st.devices.values().cloned().collect()
        };

        // Close and update devices outside `map_state` lock to prevent deadlocks.
        for dev in to_close {
            dev.mark_disconnected();
        }
        for (dev, info) in to_update {
            dev.update_device_info(info);
        }

        let snapshot = InternalConnectedDeviceList {
            devices: current_devices,
            flow_status: tracked.flow_status.clone(),
        };
        if snapshot.flow_status.is_retrying() {
            // In Kotlin each retry carries a distinct Throwable object, so StateFlow emits it.
            self.watch.set_always(snapshot);
        } else {
            self.watch.set(snapshot);
        }
    }

    pub(crate) fn device_inner_by_serial(&self, serial: &str) -> Option<Arc<ConnectedDeviceInner>> {
        self.watch.get().devices.into_iter().find(|d| d.serial_number() == serial)
    }
}

/// Tracks all [`ConnectedDevice`] instances currently connected to an [`AdbSession`].
///
/// Backed by one lazily started background thread per session running `host:track-devices*`
/// (binary proto with automatic fallback to long text), stopped cleanly when [`AdbSession::close`]
/// is called or the last session handle drops.
#[derive(Clone)]
pub struct ConnectedDevicesTracker {
    session: AdbSession,
    inner: Arc<ConnectedDevicesTrackerInner>,
}

impl ConnectedDevicesTracker {
    pub(crate) fn new(session: AdbSession, inner: Arc<ConnectedDevicesTrackerInner>) -> Self {
        Self { session, inner }
    }

    /// Returns the parent [`AdbSession`].
    pub fn session(&self) -> &AdbSession {
        &self.session
    }

    /// Returns the immediate current [`ConnectedDeviceList`] snapshot without blocking
    /// (mirrors Kotlin `ConnectedDevicesTracker.connectedDevices.value`).
    pub fn snapshot(&self) -> ConnectedDeviceList {
        self.inner.watch.get().into_public(&self.session)
    }

    /// Blocks until the tracker has received its first snapshot (non-`StartOfFlow`) and returns
    /// the connected devices.
    pub fn devices(&self) -> Result<Vec<ConnectedDevice>> {
        self.devices_with_cancel(None, &CancelHandle::new())
    }

    /// Cancellable, optionally timed variant of [`Self::devices`].
    pub fn devices_with_cancel(
        &self,
        timeout: Option<Duration>,
        cancel: &CancelHandle,
    ) -> Result<Vec<ConnectedDevice>> {
        let snap = self.inner.watch.wait_until(
            |list| {
                if list.flow_status.is_start_of_flow() { None } else { Some(list.clone()) }
            },
            timeout,
            cancel,
            "waiting for initial connected devices snapshot",
        )?;
        if snap.flow_status.is_end_of_flow() {
            return Err(AdbError::ClosedSession);
        }
        Ok(snap.into_public(&self.session).devices)
    }

    /// Subscribes to [`ConnectedDeviceList`] updates (`StateFlow`-like: yields current snapshot
    /// immediately, then every subsequent update).
    pub fn subscribe(&self) -> ConnectedDeviceListIter {
        self.subscribe_with_cancel(CancelHandle::new())
    }

    /// Cancellable variant of [`Self::subscribe`].
    pub fn subscribe_with_cancel(&self, cancel: CancelHandle) -> ConnectedDeviceListIter {
        ConnectedDeviceListIter {
            session: self.session.clone(),
            inner: self.inner.watch.subscribe(cancel),
        }
    }

    /// Looks up a currently tracked [`ConnectedDevice`] by serial number without blocking.
    pub fn device_by_serial(&self, serial_number: &str) -> Option<ConnectedDevice> {
        self.inner
            .device_inner_by_serial(serial_number)
            .map(|inner| ConnectedDevice::from_parts(self.session.clone(), inner))
    }

    /// Looks up a currently tracked [`ConnectedDevice`] matching `selector` (resolving serial
    /// number via `get_serial_no(false)` for non-serial selectors, returning `Ok(None)` on
    /// `HostFail`/`DeviceFail`).
    pub fn device(&self, selector: &DeviceSelector) -> Result<Option<ConnectedDevice>> {
        self.device_with_cancel(selector, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::device`].
    pub fn device_with_cancel(
        &self,
        selector: &DeviceSelector,
        cancel: &CancelHandle,
    ) -> Result<Option<ConnectedDevice>> {
        let serial = match self.session.host().get_serial_no_with_cancel(selector, false, cancel) {
            Ok(s) => s,
            Err(AdbError::HostFail { .. } | AdbError::DeviceFail { .. }) => return Ok(None),
            Err(err) => return Err(err),
        };
        Ok(self.device_by_serial(&serial))
    }

    /// Blocks until a device with `serial_number` appears in the tracked device list.
    pub fn wait_for_device(
        &self,
        serial_number: &str,
        timeout: Option<Duration>,
    ) -> Result<ConnectedDevice> {
        self.wait_for_device_with_cancel(serial_number, timeout, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::wait_for_device`].
    pub fn wait_for_device_with_cancel(
        &self,
        serial_number: &str,
        timeout: Option<Duration>,
        cancel: &CancelHandle,
    ) -> Result<ConnectedDevice> {
        let inner = self.inner.watch.wait_until(
            |list| {
                if let Some(dev) = list.devices.iter().find(|d| d.serial_number() == serial_number)
                {
                    return Some(Ok(dev.clone()));
                }
                if list.flow_status.is_end_of_flow() {
                    return Some(Err(AdbError::ClosedSession));
                }
                None
            },
            timeout,
            cancel,
            &format!("waiting for device '{serial_number}'"),
        )??;
        Ok(ConnectedDevice::from_parts(self.session.clone(), inner))
    }
}

/// Blocking iterator yielding [`ConnectedDeviceList`] snapshots from [`ConnectedDevicesTracker`].
pub struct ConnectedDeviceListIter {
    session: AdbSession,
    inner: StateWatchIter<InternalConnectedDeviceList>,
}

impl ConnectedDeviceListIter {
    pub fn cancel_handle(&self) -> CancelHandle {
        self.inner.cancel_handle()
    }
}

impl Iterator for ConnectedDeviceListIter {
    type Item = Result<ConnectedDeviceList>;

    fn next(&mut self) -> Option<Self::Item> {
        self.inner.next().map(|res| res.map(|snap| snap.into_public(&self.session)))
    }
}
