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

//! [`ConnectedDevice`], [`DeviceCache`], and per-device service facades (`ShellManager`,
//! `ReverseForwardManager`, `ActivityManager`, `PackageManager`).

use std::any::{Any, TypeId};
use std::collections::HashMap;
use std::fmt;
use std::io::{self, Read, Write};
use std::path::Path;
use std::sync::{Arc, Condvar, Mutex, Weak};
use std::time::{Duration, Instant};

use crate::channel::CancelHandle;
use crate::device_services::DeviceProperties;
use crate::error::{AdbError, Result};
use crate::protocol::sync::{RemoteFileMode, SYNC_DATA_MAX, SendV2Options, SyncFileTime};
use crate::session::AdbSession;
use crate::shell::{ShellCommand, ShellLineIter};
use crate::sync::{AdbDeviceSyncServices, SyncProgress};
use crate::types::{
    AmCapabilitiesResult, DeviceInfo, DeviceSelector, DeviceState, ReverseSocketList,
    ShellTextOutput, SocketSpec,
};

/// Internal `MutableStateFlow`-equivalent watch channel backed by `Mutex<(u64, T)>` + `Condvar`.
///
/// Guarantees zero lost wakeups on both state updates and cooperative [`CancelHandle`] cancellation.
pub(crate) struct StateWatch<T> {
    inner: Arc<StateWatchInner<T>>,
}

struct StateWatchInner<T> {
    state: Mutex<(u64, T)>,
    cv: Condvar,
}

impl<T> Clone for StateWatch<T> {
    fn clone(&self) -> Self {
        Self { inner: Arc::clone(&self.inner) }
    }
}

impl<T: Clone + Send + Sync + 'static> StateWatch<T> {
    pub(crate) fn new(initial: T) -> Self {
        Self {
            inner: Arc::new(StateWatchInner {
                state: Mutex::new((0, initial)),
                cv: Condvar::new(),
            }),
        }
    }

    pub(crate) fn get(&self) -> T {
        self.inner.state.lock().unwrap_or_else(|p| p.into_inner()).1.clone()
    }

    /// Updates value and increments version only if `new_val != current` (matching Kotlin
    /// `MutableStateFlow.value = ...` equality conflation).
    pub(crate) fn set(&self, new_val: T)
    where
        T: PartialEq,
    {
        let mut guard = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        if guard.1 != new_val {
            guard.1 = new_val;
            guard.0 = guard.0.wrapping_add(1);
            self.inner.cv.notify_all();
        }
    }

    /// Updates value unconditionally, incrementing version and notifying all waiters.
    pub(crate) fn set_always(&self, new_val: T) {
        let mut guard = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.1 = new_val;
        guard.0 = guard.0.wrapping_add(1);
        self.inner.cv.notify_all();
    }

    /// Atomically transforms the current value and notifies waiters if changed.
    pub(crate) fn update<F>(&self, f: F)
    where
        T: PartialEq,
        F: FnOnce(&T) -> T,
    {
        let mut guard = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        let next = f(&guard.1);
        if guard.1 != next {
            guard.1 = next;
            guard.0 = guard.0.wrapping_add(1);
            self.inner.cv.notify_all();
        }
    }

    fn attach_cancel_waker(&self, cancel: &CancelHandle) -> crate::channel::CancelWakerGuard {
        let weak: Weak<StateWatchInner<T>> = Arc::downgrade(&self.inner);
        cancel.attach_waker(move || {
            if let Some(inner) = weak.upgrade() {
                // Locking `state` before `notify_all()` eliminates lost-wakeup races between
                // checking `cancel.is_cancelled()` and entering `cv.wait()`.
                let _g = inner.state.lock().unwrap_or_else(|p| p.into_inner());
                inner.cv.notify_all();
            }
        })
    }

    /// Subscribes to this watch channel. The first `next()` immediately yields the current value;
    /// subsequent calls block until the value changes or `cancel` is triggered.
    pub(crate) fn subscribe(&self, cancel: CancelHandle) -> StateWatchIter<T> {
        let _waker_guard = self.attach_cancel_waker(&cancel);
        StateWatchIter {
            watch: self.clone(),
            cancel,
            _waker_guard,
            last_seen_version: None,
            done: false,
        }
    }

    /// Blocks until `predicate(&current)` returns `Some(R)`, `timeout` expires, or `cancel` is
    /// triggered.
    pub(crate) fn wait_until<R, F>(
        &self,
        mut predicate: F,
        timeout: Option<Duration>,
        cancel: &CancelHandle,
        timeout_context: &str,
    ) -> Result<R>
    where
        F: FnMut(&T) -> Option<R>,
    {
        let _waker_guard = self.attach_cancel_waker(cancel);
        let deadline = timeout.and_then(crate::channel::checked_deadline);
        let mut guard = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        loop {
            if cancel.is_cancelled() {
                return Err(AdbError::Cancelled);
            }
            if let Some(res) = predicate(&guard.1) {
                return Ok(res);
            }
            if let Some(dl) = deadline {
                let remaining = dl.saturating_duration_since(Instant::now());
                if remaining.is_zero() {
                    return Err(AdbError::Timeout { context: timeout_context.to_string() });
                }
                let (new_guard, _) =
                    self.inner.cv.wait_timeout(guard, remaining).unwrap_or_else(|p| p.into_inner());
                guard = new_guard;
            } else {
                guard = self.inner.cv.wait(guard).unwrap_or_else(|p| p.into_inner());
            }
        }
    }
}

/// Blocking iterator over updates from a [`StateWatch`].
pub(crate) struct StateWatchIter<T> {
    watch: StateWatch<T>,
    cancel: CancelHandle,
    _waker_guard: crate::channel::CancelWakerGuard,
    last_seen_version: Option<u64>,
    done: bool,
}

impl<T: Clone + Send + Sync + 'static> StateWatchIter<T> {
    pub(crate) fn cancel_handle(&self) -> CancelHandle {
        self.cancel.clone()
    }
}

impl<T: Clone + Send + Sync + 'static> Iterator for StateWatchIter<T> {
    type Item = Result<T>;

    fn next(&mut self) -> Option<Self::Item> {
        if self.done {
            return None;
        }
        let mut guard = self.watch.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        loop {
            if self.cancel.is_cancelled() {
                self.done = true;
                return Some(Err(AdbError::Cancelled));
            }
            if self.last_seen_version != Some(guard.0) {
                self.last_seen_version = Some(guard.0);
                return Some(Ok(guard.1.clone()));
            }
            guard = self.watch.inner.cv.wait(guard).unwrap_or_else(|p| p.into_inner());
        }
    }
}

/// Thread-safe per-device typed cache cleared automatically when a [`ConnectedDevice`] disconnects.
///
/// Mirrors the data-caching role of Kotlin's `CoroutineScopeCache` without spawning background
/// tasks. Failed computations are never cached.
#[derive(Default)]
pub struct DeviceCache {
    state: Mutex<DeviceCacheState>,
}

#[derive(Default)]
struct DeviceCacheState {
    closed: bool,
    entries: HashMap<(TypeId, &'static str), Box<dyn Any + Send + Sync>>,
}

impl fmt::Debug for DeviceCache {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        f.debug_struct("DeviceCache")
            .field("closed", &st.closed)
            .field("entry_count", &st.entries.len())
            .finish()
    }
}

impl DeviceCache {
    /// Creates an open, empty cache.
    pub fn new() -> Self {
        Self::default()
    }

    /// Returns `true` if this cache has been closed (the device disconnected).
    pub fn is_closed(&self) -> bool {
        self.state.lock().unwrap_or_else(|p| p.into_inner()).closed
    }

    /// Returns the number of cached entries currently held.
    pub fn len(&self) -> usize {
        self.state.lock().unwrap_or_else(|p| p.into_inner()).entries.len()
    }

    /// Returns `true` if no entries are cached.
    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    /// Returns a cloned cached value for `(T, key)` if present and cache is open.
    pub fn get<T: Clone + Send + Sync + 'static>(&self, key: &'static str) -> Option<T> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if st.closed {
            return None;
        }
        st.entries.get(&(TypeId::of::<T>(), key)).and_then(|v| v.downcast_ref::<T>()).cloned()
    }

    /// Gets the cached value for `(T, key)`, or computes and stores it if absent.
    ///
    /// If the cache is already closed, computes `f()` without storing (matching Kotlin's
    /// synchronous `CoroutineScopeCache.getOrPut`).
    pub fn get_or_put<T, F>(&self, key: &'static str, f: F) -> T
    where
        T: Clone + Send + Sync + 'static,
        F: FnOnce() -> T,
    {
        if let Some(existing) = self.get::<T>(key) {
            return existing;
        }
        let mut value = Some(f());
        let result = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if st.closed {
                None
            } else {
                use std::collections::hash_map::Entry;
                let entry = match st.entries.entry((TypeId::of::<T>(), key)) {
                    Entry::Vacant(v) => v.insert(Box::new(value.take().unwrap())),
                    Entry::Occupied(o) => o.into_mut(),
                };
                Some(
                    entry
                        .downcast_ref::<T>()
                        .cloned()
                        .unwrap_or_else(|| unreachable!("DeviceCache key includes TypeId")),
                )
            }
        };
        // Any discarded `value` (when closed or `Entry::Occupied`) is dropped outside `self.state`.
        result.unwrap_or_else(|| value.take().unwrap())
    }

    /// Fallible cache lookup mirroring Kotlin's `CoroutineScopeCache.getOrPutSuspending`:
    /// - If the cache is already closed (device disconnected), returns [`AdbError::Cancelled`].
    /// - If cached, returns the cached value without invoking `f`.
    /// - Runs `f()` without holding the cache lock; caches only `Ok(val)` (never `Err`), and
    ///   discards the result if the cache closed concurrently while `f` was running.
    pub fn get_or_try_put<T, F>(&self, key: &'static str, f: F) -> Result<T>
    where
        T: Clone + Send + Sync + 'static,
        F: FnOnce() -> Result<T>,
    {
        {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if st.closed {
                return Err(AdbError::Cancelled);
            }
            if let Some(existing) =
                st.entries.get(&(TypeId::of::<T>(), key)).and_then(|v| v.downcast_ref::<T>())
            {
                return Ok(existing.clone());
            }
        }

        let mut value = Some(f()?);
        let result = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if st.closed {
                Err(AdbError::Cancelled)
            } else {
                use std::collections::hash_map::Entry;
                let entry = match st.entries.entry((TypeId::of::<T>(), key)) {
                    Entry::Vacant(v) => v.insert(Box::new(value.take().unwrap())),
                    Entry::Occupied(o) => o.into_mut(),
                };
                Ok(entry
                    .downcast_ref::<T>()
                    .cloned()
                    .unwrap_or_else(|| unreachable!("DeviceCache key includes TypeId")))
            }
        };
        // Any discarded `value` (when closed or `Entry::Occupied`) is dropped outside `self.state`.
        drop(value);
        result
    }

    /// Marks the cache closed and drops all stored entries outside the lock.
    pub(crate) fn close_and_clear(&self) {
        let _drained = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.closed = true;
            std::mem::take(&mut st.entries)
        };
    }
}

pub(crate) struct ConnectedDeviceInner {
    serial_number: String,
    device_info: StateWatch<DeviceInfo>,
    cache: DeviceCache,
}

impl ConnectedDeviceInner {
    pub(crate) fn new(initial: DeviceInfo) -> Self {
        let serial_number = initial.serial_number.clone();
        Self { serial_number, device_info: StateWatch::new(initial), cache: DeviceCache::new() }
    }

    pub(crate) fn serial_number(&self) -> &str {
        &self.serial_number
    }

    pub(crate) fn device_info(&self) -> DeviceInfo {
        self.device_info.get()
    }

    pub(crate) fn update_device_info(&self, info: DeviceInfo) {
        self.device_info.set(info);
    }

    pub(crate) fn mark_disconnected(&self) {
        self.cache.close_and_clear();
        self.device_info.update(|cur| {
            let mut next = cur.clone();
            next.device_state = DeviceState::Disconnected;
            next
        });
    }

    pub(crate) fn cache(&self) -> &DeviceCache {
        &self.cache
    }
}

/// Handle to a device currently (or previously) tracked by [`crate::ConnectedDevicesTracker`].
///
/// Handles are cheaply cloneable (`Arc`-backed) and compare equal by handle identity (matching
/// Kotlin `ConnectedDeviceImpl` reference identity): if a device disconnects and reconnects, the
/// tracker creates a distinct [`ConnectedDevice`] handle with a fresh [`DeviceCache`].
#[derive(Clone)]
pub struct ConnectedDevice {
    session: AdbSession,
    inner: Arc<ConnectedDeviceInner>,
}

impl PartialEq for ConnectedDevice {
    fn eq(&self, other: &Self) -> bool {
        Arc::ptr_eq(&self.inner, &other.inner)
    }
}

impl Eq for ConnectedDevice {}

impl fmt::Debug for ConnectedDevice {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("ConnectedDevice")
            .field("serial_number", &self.inner.serial_number)
            .field("state", &self.device_info().device_state)
            .finish()
    }
}

impl fmt::Display for ConnectedDevice {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "ConnectedDevice(serial='{}')", self.inner.serial_number)
    }
}

impl ConnectedDevice {
    pub(crate) fn from_parts(session: AdbSession, inner: Arc<ConnectedDeviceInner>) -> Self {
        Self { session, inner }
    }

    /// Returns the parent [`AdbSession`].
    pub fn session(&self) -> &AdbSession {
        &self.session
    }

    /// Returns the serial number of this device.
    pub fn serial_number(&self) -> &str {
        self.inner.serial_number()
    }

    /// Returns a [`DeviceSelector`] targeting this device by serial number.
    pub fn selector(&self) -> DeviceSelector {
        DeviceSelector::from_serial_number(self.inner.serial_number.clone())
    }

    /// Returns the latest [`DeviceInfo`] observed for this device.
    /// Once disconnected, `device_state` is permanently [`DeviceState::Disconnected`].
    pub fn device_info(&self) -> DeviceInfo {
        self.inner.device_info()
    }

    /// Subscribes to [`DeviceInfo`] updates for this device (`StateFlow`-like: yields current
    /// snapshot immediately, then every distinct update).
    pub fn subscribe_device_info(&self) -> DeviceInfoIter {
        self.subscribe_device_info_with_cancel(CancelHandle::new())
    }

    /// Cancellable variant of [`Self::subscribe_device_info`].
    pub fn subscribe_device_info_with_cancel(&self, cancel: CancelHandle) -> DeviceInfoIter {
        DeviceInfoIter { inner: self.inner.device_info.subscribe(cancel) }
    }

    /// Returns `true` if the device is currently [`DeviceState::Online`].
    pub fn is_online(&self) -> bool {
        self.device_info().device_state == DeviceState::Online
    }

    /// Returns `true` if the device has not yet transitioned to [`DeviceState::Disconnected`].
    pub fn is_connected(&self) -> bool {
        self.device_info().device_state != DeviceState::Disconnected
    }

    /// Blocks until this device reaches `target_state`, disconnects, times out, or is cancelled.
    ///
    /// If the device disconnects while waiting for a state other than
    /// [`DeviceState::Disconnected`], returns [`AdbError::Io`].
    pub fn wait_until_state(
        &self,
        target_state: DeviceState,
        timeout: Option<Duration>,
    ) -> Result<()> {
        self.wait_until_state_with_cancel(target_state, timeout, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::wait_until_state`].
    pub fn wait_until_state_with_cancel(
        &self,
        target_state: DeviceState,
        timeout: Option<Duration>,
        cancel: &CancelHandle,
    ) -> Result<()> {
        let reached = self.inner.device_info.wait_until(
            |info| {
                if info.device_state == target_state
                    || info.device_state == DeviceState::Disconnected
                {
                    Some(info.device_state)
                } else {
                    None
                }
            },
            timeout,
            cancel,
            &format!("waiting for device {} to reach state {target_state:?}", self.serial_number()),
        )?;
        if reached == DeviceState::Disconnected && target_state != DeviceState::Disconnected {
            return Err(AdbError::Io(io::Error::other(format!(
                "Device {} disconnected while waiting for '{target_state:?}'",
                self.serial_number()
            ))));
        }
        Ok(())
    }

    /// Blocks until this device reaches [`DeviceState::Online`].
    pub fn wait_until_online(&self, timeout: Option<Duration>) -> Result<()> {
        self.wait_until_state(DeviceState::Online, timeout)
    }

    /// Cancellable variant of [`Self::wait_until_online`].
    pub fn wait_until_online_with_cancel(
        &self,
        timeout: Option<Duration>,
        cancel: &CancelHandle,
    ) -> Result<()> {
        self.wait_until_state_with_cancel(DeviceState::Online, timeout, cancel)
    }

    /// Returns the per-device [`DeviceCache`] cleared automatically when the device disconnects.
    pub fn cache(&self) -> &DeviceCache {
        self.inner.cache()
    }

    /// Returns a [`DeviceProperties`] facade for this device.
    pub fn device_properties(&self) -> DeviceProperties<'_> {
        self.session.device().device_properties(&self.selector())
    }

    /// Returns the intersection of host and device features (cached until disconnect).
    pub fn available_features(&self) -> Result<Vec<String>> {
        self.available_features_with_cancel(&CancelHandle::new())
    }

    /// Cancellable variant of [`Self::available_features`].
    pub fn available_features_with_cancel(&self, cancel: &CancelHandle) -> Result<Vec<String>> {
        self.session.host().available_features_with_cancel(&self.selector(), cancel)
    }

    /// Returns `true` if `feature` is supported by both the ADB host and this device.
    pub fn has_available_feature(&self, feature: &str) -> Result<bool> {
        self.has_available_feature_with_cancel(feature, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::has_available_feature`].
    pub fn has_available_feature_with_cancel(
        &self,
        feature: &str,
        cancel: &CancelHandle,
    ) -> Result<bool> {
        self.session.host().has_available_feature_with_cancel(&self.selector(), feature, cancel)
    }

    /// Returns `true` if `adbd` on this device is running with root permissions (`echo $USER_ID == "0"`).
    pub fn is_root(&self) -> Result<bool> {
        self.is_root_with_cancel(&CancelHandle::new())
    }

    /// Cancellable variant of [`Self::is_root`].
    pub fn is_root_with_cancel(&self, cancel: &CancelHandle) -> Result<bool> {
        let out =
            self.shell().execute_as_text_with_options("echo $USER_ID", None, None, None, cancel)?;
        let user_id = out.stdout.trim_matches(|c: char| c <= ' ');
        Ok(user_id == "0")
    }

    /// Returns the [`ShellManager`] facade for this device.
    pub fn shell(&self) -> ShellManager<'_> {
        ShellManager { device: self }
    }

    /// Returns the [`ReverseForwardManager`] facade for this device.
    pub fn reverse_forward(&self) -> ReverseForwardManager<'_> {
        ReverseForwardManager { device: self }
    }

    /// Returns the [`ActivityManager`] facade (with readiness waits and caching) for this device.
    pub fn activity_manager(&self) -> ActivityManager<'_> {
        ActivityManager { device: self }
    }

    /// Returns the [`PackageManager`] facade (with readiness waits) for this device.
    pub fn package_manager(&self) -> PackageManager<'_> {
        PackageManager { device: self }
    }

    /// Returns the [`FileSystemManager`] facade for file transfers on this device.
    pub fn file_system(&self) -> FileSystemManager<'_> {
        FileSystemManager { device: self }
    }
}

/// Blocking iterator yielding [`DeviceInfo`] state transitions for a [`ConnectedDevice`].
pub struct DeviceInfoIter {
    inner: StateWatchIter<DeviceInfo>,
}

impl DeviceInfoIter {
    pub fn cancel_handle(&self) -> CancelHandle {
        self.inner.cancel_handle()
    }
}

impl Iterator for DeviceInfoIter {
    type Item = Result<DeviceInfo>;

    fn next(&mut self) -> Option<Self::Item> {
        self.inner.next()
    }
}

/// Shell command execution facade for a [`ConnectedDevice`], mirroring Kotlin's `ShellManager`.
pub struct ShellManager<'a> {
    device: &'a ConnectedDevice,
}

impl<'a> ShellManager<'a> {
    pub fn command(&self, command: impl Into<String>) -> ShellCommand<'a> {
        self.device.session().device().shell_command(&self.device.selector(), command)
    }

    pub fn execute_as_text(&self, command: &str) -> Result<ShellTextOutput> {
        self.execute_as_text_with_options(command, None, None, None, &CancelHandle::new())
    }

    pub fn execute_as_text_with_options(
        &self,
        command: &str,
        stdin: Option<Vec<u8>>,
        command_timeout: Option<Duration>,
        buffer_size: Option<usize>,
        cancel: &CancelHandle,
    ) -> Result<ShellTextOutput> {
        let mut cmd = self.command(command).with_cancel(cancel.clone());
        if let Some(bytes) = stdin {
            cmd = cmd.with_stdin_bytes(bytes);
        }
        if let Some(timeout) = command_timeout {
            cmd = cmd.with_command_timeout(timeout);
        }
        if let Some(size) = buffer_size {
            cmd = cmd.with_buffer_size(size);
        }
        let (out, _) = cmd.execute_text()?;
        Ok(out)
    }

    pub fn execute_as_lines(&self, command: &str, cancel: CancelHandle) -> Result<ShellLineIter> {
        self.command(command).with_cancel(cancel).execute_lines()
    }
}

/// Reverse-forward management facade for a [`ConnectedDevice`], mirroring Kotlin's
/// `ReverseForwardManager`.
pub struct ReverseForwardManager<'a> {
    device: &'a ConnectedDevice,
}

impl ReverseForwardManager<'_> {
    pub fn list(&self) -> Result<ReverseSocketList> {
        self.list_with_cancel(&CancelHandle::new())
    }

    pub fn list_with_cancel(&self, cancel: &CancelHandle) -> Result<ReverseSocketList> {
        self.device
            .session()
            .device()
            .reverse_list_forward_with_cancel(&self.device.selector(), cancel)
    }

    pub fn add(
        &self,
        remote: &SocketSpec,
        local: &SocketSpec,
        rebind: bool,
    ) -> Result<Option<String>> {
        self.add_with_cancel(remote, local, rebind, &CancelHandle::new())
    }

    pub fn add_with_cancel(
        &self,
        remote: &SocketSpec,
        local: &SocketSpec,
        rebind: bool,
        cancel: &CancelHandle,
    ) -> Result<Option<String>> {
        self.device.session().device().reverse_forward_with_cancel(
            &self.device.selector(),
            remote,
            local,
            rebind,
            cancel,
        )
    }

    pub fn kill(&self, remote: &SocketSpec) -> Result<()> {
        self.kill_with_cancel(remote, &CancelHandle::new())
    }

    pub fn kill_with_cancel(&self, remote: &SocketSpec, cancel: &CancelHandle) -> Result<()> {
        self.device.session().device().reverse_kill_forward_with_cancel(
            &self.device.selector(),
            remote,
            cancel,
        )
    }

    pub fn kill_all(&self) -> Result<()> {
        self.kill_all_with_cancel(&CancelHandle::new())
    }

    pub fn kill_all_with_cancel(&self, cancel: &CancelHandle) -> Result<()> {
        self.device
            .session()
            .device()
            .reverse_kill_forward_all_with_cancel(&self.device.selector(), cancel)
    }
}

const AM_CAPABILITIES_CACHE_KEY: &str = "capabilitiesKey";

/// ActivityManager (`am`) facade on [`ConnectedDevice`] with online/service readiness retries
/// and capability caching, mirroring Kotlin's `ActivityManager`.
pub struct ActivityManager<'a> {
    device: &'a ConnectedDevice,
}

impl ActivityManager<'_> {
    pub fn force_stop(&self, package_name: &str) -> Result<()> {
        self.force_stop_with_cancel(package_name, &CancelHandle::new())
    }

    pub fn force_stop_with_cancel(&self, package_name: &str, cancel: &CancelHandle) -> Result<()> {
        self.run_when_service_ready(&format!("force-stop {package_name}"), cancel, |op_cancel| {
            self.device.session().activity_manager().force_stop_with_cancel(
                &self.device.selector(),
                package_name,
                op_cancel,
            )
        })
    }

    pub fn crash(&self, package_name: &str) -> Result<()> {
        self.crash_with_cancel(package_name, &CancelHandle::new())
    }

    pub fn crash_with_cancel(&self, package_name: &str, cancel: &CancelHandle) -> Result<()> {
        self.run_when_service_ready(&format!("crash {package_name}"), cancel, |op_cancel| {
            self.device.session().activity_manager().crash_with_cancel(
                &self.device.selector(),
                package_name,
                op_cancel,
            )
        })
    }

    pub fn gc(&self, pid: i32) -> Result<()> {
        self.gc_with_cancel(pid, &CancelHandle::new())
    }

    pub fn gc_with_cancel(&self, pid: i32, cancel: &CancelHandle) -> Result<()> {
        self.run_when_service_ready(&format!("gc {pid}"), cancel, |op_cancel| {
            self.device.session().activity_manager().gc_with_cancel(
                &self.device.selector(),
                pid,
                op_cancel,
            )
        })
    }

    pub fn capabilities(&self) -> Result<AmCapabilitiesResult> {
        self.capabilities_with_cancel(&CancelHandle::new())
    }

    pub fn capabilities_with_cancel(&self, cancel: &CancelHandle) -> Result<AmCapabilitiesResult> {
        self.device.session().check_open()?;
        if cancel.is_cancelled() {
            return Err(AdbError::Cancelled);
        }
        self.device.cache().get_or_try_put(AM_CAPABILITIES_CACHE_KEY, || {
            self.run_when_service_ready("capabilities", cancel, |op_cancel| {
                self.device
                    .session()
                    .activity_manager()
                    .capabilities_with_cancel(&self.device.selector(), op_cancel)
            })
        })
    }

    pub fn is_capabilities_supported(&self) -> Result<bool> {
        self.is_capabilities_supported_with_cancel(&CancelHandle::new())
    }

    pub fn is_capabilities_supported_with_cancel(&self, cancel: &CancelHandle) -> Result<bool> {
        Ok(self.device.device_properties().api_with_cancel(1, cancel)? >= 34)
    }

    pub fn is_crash_supported(&self) -> Result<bool> {
        self.is_crash_supported_with_cancel(&CancelHandle::new())
    }

    pub fn is_crash_supported_with_cancel(&self, cancel: &CancelHandle) -> Result<bool> {
        Ok(self.device.device_properties().api_with_cancel(1, cancel)? >= 26)
    }

    pub fn is_gc_supported(&self) -> Result<bool> {
        self.is_gc_supported_with_cancel(&CancelHandle::new())
    }

    pub fn is_gc_supported_with_cancel(&self, cancel: &CancelHandle) -> Result<bool> {
        if !self.is_capabilities_supported_with_cancel(cancel)? {
            return Ok(false);
        }
        Ok(self.capabilities_with_cancel(cancel)?.capabilities.iter().any(|c| c == "gc"))
    }

    fn run_when_service_ready<R, F>(
        &self,
        command_desc: &str,
        cancel: &CancelHandle,
        op: F,
    ) -> Result<R>
    where
        F: FnOnce(&CancelHandle) -> Result<R>,
    {
        self.device.session().check_open()?;
        let cfg = self.device.session().config();
        let deadline = crate::channel::checked_deadline(cfg.am_service_timeout);
        let remaining = deadline.map(|dl| dl.saturating_duration_since(Instant::now()));
        self.device.wait_until_online_with_cancel(remaining, cancel)?;
        run_with_deadline_cancel(self.device, deadline, cancel, command_desc, |op_cancel| {
            wait_until_service_ready(
                self.device,
                "activity",
                cfg.am_service_retry_delay,
                deadline,
                command_desc,
                op_cancel,
            )?;
            op(op_cancel)
        })
    }
}

/// PackageManager (`pm`) facade on [`ConnectedDevice`] with online/service readiness retries,
/// mirroring Kotlin's `PackageManager`.
pub struct PackageManager<'a> {
    device: &'a ConnectedDevice,
}

impl PackageManager<'_> {
    pub fn uninstall(&self, package_name: &str) -> Result<()> {
        self.uninstall_with_cancel(package_name, &CancelHandle::new())
    }

    pub fn uninstall_with_cancel(&self, package_name: &str, cancel: &CancelHandle) -> Result<()> {
        self.run_when_service_ready(&format!("uninstall {package_name}"), cancel, |op_cancel| {
            self.device.session().package_manager().uninstall_with_cancel(
                &self.device.selector(),
                package_name,
                op_cancel,
            )
        })
    }

    pub fn clear(&self, package_name: &str) -> Result<()> {
        self.clear_with_cancel(package_name, &CancelHandle::new())
    }

    pub fn clear_with_cancel(&self, package_name: &str, cancel: &CancelHandle) -> Result<()> {
        self.run_when_service_ready(&format!("clear {package_name}"), cancel, |op_cancel| {
            self.device.session().package_manager().clear_with_cancel(
                &self.device.selector(),
                package_name,
                op_cancel,
            )
        })
    }

    fn run_when_service_ready<R, F>(
        &self,
        command_desc: &str,
        cancel: &CancelHandle,
        op: F,
    ) -> Result<R>
    where
        F: FnOnce(&CancelHandle) -> Result<R>,
    {
        self.device.session().check_open()?;
        let cfg = self.device.session().config();
        let deadline = crate::channel::checked_deadline(cfg.pm_service_timeout);
        let remaining = deadline.map(|dl| dl.saturating_duration_since(Instant::now()));
        self.device.wait_until_online_with_cancel(remaining, cancel)?;
        run_with_deadline_cancel(self.device, deadline, cancel, command_desc, |op_cancel| {
            wait_until_service_ready(
                self.device,
                "package",
                cfg.pm_service_retry_delay,
                deadline,
                command_desc,
                op_cancel,
            )?;
            op(op_cancel)
        })
    }
}

fn run_with_deadline_cancel<R, F>(
    device: &ConnectedDevice,
    deadline: Option<Instant>,
    cancel: &CancelHandle,
    command_desc: &str,
    op: F,
) -> Result<R>
where
    F: FnOnce(&CancelHandle) -> Result<R>,
{
    let op_cancel = CancelHandle::new();
    let op_cancel_for_parent = op_cancel.clone();
    let _parent_guard = cancel.attach_waker(move || op_cancel_for_parent.cancel());
    let op_cancel_for_session = op_cancel.clone();
    let _session_guard =
        device.session().session_cancel().attach_waker(move || op_cancel_for_session.cancel());

    let Some(dl) = deadline else {
        return op(&op_cancel);
    };
    let remaining = dl.saturating_duration_since(Instant::now());
    if remaining.is_zero() {
        return Err(AdbError::Timeout {
            context: format!("Operation timed out executing `{command_desc}`"),
        });
    }
    let done_cancel = CancelHandle::new();
    let timed_out = Arc::new(std::sync::atomic::AtomicBool::new(false));
    let watchdog = {
        let done = done_cancel.clone();
        let target = op_cancel.clone();
        let timed_out = Arc::clone(&timed_out);
        std::thread::Builder::new()
            .name("adblib-service-watchdog".to_string())
            .spawn(move || {
                if done.sleep_interruptible(remaining) {
                    timed_out.store(true, std::sync::atomic::Ordering::SeqCst);
                    target.cancel();
                }
            })
            .map_err(AdbError::Io)?
    };
    let res = op(&op_cancel);
    done_cancel.cancel();
    let _ = watchdog.join();
    match res {
        Err(AdbError::Cancelled)
            if timed_out.load(std::sync::atomic::Ordering::SeqCst)
                && !cancel.is_cancelled()
                && !device.session().is_closed()
                && !device.cache().is_closed() =>
        {
            Err(AdbError::Timeout {
                context: format!("Operation timed out executing `{command_desc}`"),
            })
        }
        other => other,
    }
}

fn wait_until_service_ready(
    device: &ConnectedDevice,
    service_name: &str,
    retry_delay: Duration,
    deadline: Option<Instant>,
    command_desc: &str,
    cancel: &CancelHandle,
) -> Result<()> {
    let found_marker = format!("Service {service_name}: found");
    let not_found_marker = format!("Service {service_name}: not found");
    let check_cmd = format!("service check {service_name}");

    loop {
        if cancel.is_cancelled() {
            return Err(AdbError::Cancelled);
        }
        let remaining = match deadline {
            Some(dl) => {
                let rem = dl.saturating_duration_since(Instant::now());
                if rem.is_zero() {
                    return Err(AdbError::Timeout {
                        context: format!("Operation timed out executing `{command_desc}`"),
                    });
                }
                Some(rem)
            }
            None => None,
        };
        let check_output = device
            .shell()
            .execute_as_text_with_options(&check_cmd, None, remaining, None, cancel)?;
        if check_output.stdout.contains(&found_marker) {
            return Ok(());
        } else if check_output.stdout.contains(&not_found_marker) {
            log::debug!("'{service_name}' service is not running, retry after delay");
            let sleep_for = match deadline {
                Some(dl) => {
                    let rem_after = dl.saturating_duration_since(Instant::now());
                    if rem_after.is_zero() {
                        return Err(AdbError::Timeout {
                            context: format!("Operation timed out executing `{command_desc}`"),
                        });
                    }
                    retry_delay.min(rem_after)
                }
                None => retry_delay,
            };
            if !cancel.sleep_interruptible(sleep_for) {
                return Err(AdbError::Cancelled);
            }
        } else {
            return Err(AdbError::Io(io::Error::other(format!(
                "Unexpected output from '{check_cmd}': {}",
                check_output.stdout
            ))));
        }
    }
}

/// File transfer facade on [`ConnectedDevice`], mirroring Kotlin's `FileSystemManager`.
pub struct FileSystemManager<'a> {
    device: &'a ConnectedDevice,
}

impl FileSystemManager<'_> {
    /// Opens an [`AdbDeviceSyncServices`] session on this device for running one or more file
    /// operations inside `f`, followed by orderly shutdown and close.
    pub fn with_sync_services<R>(
        &self,
        f: impl FnOnce(&mut AdbDeviceSyncServices) -> Result<R>,
    ) -> Result<R> {
        self.device.session().device().with_sync_services(&self.device.selector(), f)
    }

    /// Copies the contents of `source` to `remote_file_path` using `SEND` (v1).
    pub fn send_file(
        &self,
        source: &mut dyn Read,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
    ) -> Result<()> {
        self.device.session().device().sync_send(
            &self.device.selector(),
            source,
            remote_file_path,
            remote_file_mode,
            remote_file_time,
            progress,
            buffer_size,
        )
    }

    /// Copies the local file at `source_path` to `remote_file_path` using `SEND` (v1).
    pub fn send_path(
        &self,
        source_path: &Path,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        progress: Option<&mut dyn SyncProgress>,
    ) -> Result<()> {
        self.device.session().device().sync_send_file(
            &self.device.selector(),
            source_path,
            remote_file_path,
            remote_file_mode,
            remote_file_time,
            progress,
            SYNC_DATA_MAX,
        )
    }

    /// Copies the contents of `source` to `remote_file_path` using `SND2` (v2).
    #[allow(clippy::too_many_arguments)]
    pub fn send_file_v2(
        &self,
        source: &mut dyn Read,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
        options: SendV2Options,
    ) -> Result<()> {
        self.device.session().device().sync_send_v2(
            &self.device.selector(),
            source,
            remote_file_path,
            remote_file_mode,
            remote_file_time,
            progress,
            buffer_size,
            options,
        )
    }

    /// Copies the local file at `source_path` to `remote_file_path` using `SND2` (v2).
    pub fn send_path_v2(
        &self,
        source_path: &Path,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        progress: Option<&mut dyn SyncProgress>,
        options: SendV2Options,
    ) -> Result<()> {
        self.device.session().device().sync_send_v2_file(
            &self.device.selector(),
            source_path,
            remote_file_path,
            remote_file_mode,
            remote_file_time,
            progress,
            SYNC_DATA_MAX,
            options,
        )
    }

    /// Copies `remote_file_path` from this device into `destination`.
    pub fn receive_file(
        &self,
        remote_file_path: &str,
        destination: &mut dyn Write,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
    ) -> Result<()> {
        self.device.session().device().sync_recv(
            &self.device.selector(),
            remote_file_path,
            destination,
            progress,
            buffer_size,
        )
    }

    /// Copies `remote_file_path` from this device to the local file at `destination_path`.
    pub fn receive_path(
        &self,
        remote_file_path: &str,
        destination_path: &Path,
        progress: Option<&mut dyn SyncProgress>,
    ) -> Result<()> {
        self.device.session().device().sync_recv_file(
            &self.device.selector(),
            remote_file_path,
            destination_path,
            progress,
            SYNC_DATA_MAX,
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::channel::LocalHostChannelProvider;
    use crate::config::AdbConfig;
    use std::collections::BTreeMap;
    use std::io::Read;
    use std::net::TcpListener;

    fn online_device_info(serial: &str) -> DeviceInfo {
        DeviceInfo::from_parser_values(
            serial.to_string(),
            "device",
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            BTreeMap::new(),
        )
    }

    #[test]
    fn mark_disconnected_closes_cache_before_waking_waiters() {
        let session = AdbSession::new(
            Arc::new(LocalHostChannelProvider::fixed_port(1)),
            AdbConfig::default(),
        );

        for i in 0..20 {
            let inner =
                Arc::new(ConnectedDeviceInner::new(online_device_info(&format!("dev-{i}"))));
            let device = ConnectedDevice::from_parts(session.clone(), inner);
            device.cache().get_or_put("test-key", || "cached".to_string());
            assert!(!device.cache().is_closed());

            let dev_wait = device.clone();
            let waiter = std::thread::spawn(move || {
                dev_wait
                    .wait_until_state(DeviceState::Disconnected, Some(Duration::from_secs(2)))
                    .unwrap();
                assert!(
                    dev_wait.cache().is_closed(),
                    "cache was still open when Disconnected state became visible"
                );
                assert_eq!(dev_wait.cache().get::<String>("test-key"), None);
            });

            device.inner.mark_disconnected();
            waiter.join().unwrap();
        }
    }

    #[test]
    fn wait_until_service_ready_bounds_stalled_transport_handshake() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let server = std::thread::spawn(move || {
            // Accept connection and stall forever without answering host:transport.
            let (mut s, _) = listener.accept().unwrap();
            let mut buf = [0u8; 64];
            while let Ok(n) = s.read(&mut buf) {
                if n == 0 {
                    break;
                }
            }
        });

        let config = AdbConfig {
            connect_timeout: Duration::from_secs(10),
            am_service_timeout: Duration::from_millis(120),
            ..AdbConfig::default()
        };
        let session = AdbSession::new(Arc::new(LocalHostChannelProvider::fixed_port(port)), config);
        let inner = Arc::new(ConnectedDeviceInner::new(online_device_info("1234")));
        let device = ConnectedDevice::from_parts(session, inner);

        let start = Instant::now();
        let err = device.activity_manager().capabilities().unwrap_err();
        let elapsed = start.elapsed();

        assert!(matches!(err, AdbError::Timeout { .. }), "expected Timeout, got {err:?}");
        assert!(
            elapsed < Duration::from_secs(3),
            "expected am_service_timeout (~120ms) to bound handshake, took {elapsed:?}"
        );
        server.join().unwrap();
    }

    #[test]
    fn device_cache_close_and_clear_drops_entries_outside_lock() {
        let session = AdbSession::new(
            Arc::new(LocalHostChannelProvider::fixed_port(1)),
            AdbConfig::default(),
        );
        let inner = Arc::new(ConnectedDeviceInner::new(online_device_info("1234")));
        let device = ConnectedDevice::from_parts(session, inner);

        #[derive(Clone)]
        struct ReentrantDrop(Arc<std::sync::atomic::AtomicBool>, ConnectedDevice);
        impl Drop for ReentrantDrop {
            fn drop(&mut self) {
                // Calling back into DeviceCache during Drop must not deadlock.
                if self.1.cache().is_closed() {
                    self.0.store(true, std::sync::atomic::Ordering::SeqCst);
                }
            }
        }

        let observed_closed = Arc::new(std::sync::atomic::AtomicBool::new(false));
        let _ = device.cache().get_or_put("reentrant", || {
            ReentrantDrop(Arc::clone(&observed_closed), device.clone())
        });
        device.cache().close_and_clear();
        assert!(observed_closed.load(std::sync::atomic::Ordering::SeqCst));
    }

    #[test]
    fn capabilities_checks_session_open_and_cancel_before_cache() {
        let session = AdbSession::new(
            Arc::new(LocalHostChannelProvider::fixed_port(1)),
            AdbConfig::default(),
        );
        let inner = Arc::new(ConnectedDeviceInner::new(online_device_info("1234")));
        let device = ConnectedDevice::from_parts(session.clone(), inner);

        // Pre-populate cache with a capabilities result.
        let cached = AmCapabilitiesResult {
            capabilities: vec!["gc".to_string()],
            vm_capabilities: vec![],
            framework_capabilities: vec![],
            vm_info: None,
        };
        device.cache().get_or_put(AM_CAPABILITIES_CACHE_KEY, || cached.clone());

        // Pre-cancelled handle must return Cancelled even on a cache hit.
        let cancel = CancelHandle::new();
        cancel.cancel();
        assert!(matches!(
            device.activity_manager().capabilities_with_cancel(&cancel),
            Err(AdbError::Cancelled)
        ));

        // Closed session must return ClosedSession (not Cancelled from closed DeviceCache).
        session.close();
        device.inner.mark_disconnected();
        assert!(matches!(device.activity_manager().capabilities(), Err(AdbError::ClosedSession)));
    }
}
