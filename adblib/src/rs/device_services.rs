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

//! [`AdbDeviceServices`]: device-scoped ADB daemon services (`shell`, `exec`, `abb`, `reverse`,
//! `root`/`unroot`, `track-app`, and `getprop` device properties).

use std::collections::BTreeMap;
use std::fs::File;
use std::io::{Read, Write};
use std::path::Path;

use crate::channel::{
    AdbChannel, CancelHandle, OkayDataExpectation, run_daemon_query, run_daemon_query2,
    start_daemon_service,
};
use crate::error::{AdbError, Result};
use crate::protocol::app_processes::parse_app_processes;
use crate::protocol::device_props::parse_device_properties;
use crate::protocol::reverse::parse_reverse_socket_list;
use crate::protocol::sync::{
    DirectoryEntry, DirectoryEntryV2, FileStat, FileStatV2, ListOptions, ListV2Options,
    RemoteFileMode, SendV2Options, StatV2Options, SyncFileTime,
};
use crate::session::AdbSession;
use crate::shell::{
    AbbCommand, ExecService, LegacyExecParams, LineShellCollector, LineShellV2Collector,
    ShellCollector, ShellCommand, ShellV2Collector, ShellV2ExecParams, TextShellCollector,
    format_exec_service_string, join_abb_args, run_legacy_service, run_v2_service,
};
use crate::sync::{AdbDeviceSyncServices, SyncProgress};
use crate::types::{
    AppProcessEntry, DeviceProperty, DeviceSelector, ReverseSocketList, RootResult, ShellLineEvent,
    ShellOptions, ShellTerminalType, ShellTextOutput, SocketSpec, WaitForState, WaitForTransport,
    device_property_names, features,
};

/// Device-scoped ADB services (`<transport>:*`).
///
/// Obtained via [`AdbSession::device`].
pub struct AdbDeviceServices<'a> {
    session: &'a AdbSession,
}

impl<'a> AdbDeviceServices<'a> {
    pub(crate) fn new(session: &'a AdbSession) -> Self {
        Self { session }
    }

    /// Returns the parent [`AdbSession`].
    pub fn session(&self) -> &'a AdbSession {
        self.session
    }

    // --- Shell, Exec & ABB ---

    /// Low-level legacy `shell` service (`shell[,args]:<command>`).
    pub fn shell(
        &self,
        device: &DeviceSelector,
        command: &str,
        collector: &mut impl ShellCollector,
        params: LegacyExecParams,
    ) -> Result<()> {
        self.shell_with_cancel(device, command, collector, params, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::shell`].
    pub fn shell_with_cancel(
        &self,
        device: &DeviceSelector,
        command: &str,
        collector: &mut impl ShellCollector,
        params: LegacyExecParams,
        cancel: &CancelHandle,
    ) -> Result<()> {
        run_legacy_service(
            self.session,
            device,
            ExecService::Shell,
            command,
            collector,
            params,
            cancel,
        )
    }

    /// Low-level `exec` service (`exec:<command>`).
    pub fn exec(
        &self,
        device: &DeviceSelector,
        command: &str,
        collector: &mut impl ShellCollector,
        params: LegacyExecParams,
    ) -> Result<()> {
        self.exec_with_cancel(device, command, collector, params, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::exec`].
    pub fn exec_with_cancel(
        &self,
        device: &DeviceSelector,
        command: &str,
        collector: &mut impl ShellCollector,
        mut params: LegacyExecParams,
        cancel: &CancelHandle,
    ) -> Result<()> {
        params.shell_options = None;
        params.strip_cr_lf = false;
        run_legacy_service(
            self.session,
            device,
            ExecService::Exec,
            command,
            collector,
            params,
            cancel,
        )
    }

    /// Opens a raw `exec:<command>` [`AdbChannel`] directly to the device daemon.
    pub fn raw_exec(&self, device: &DeviceSelector, command: &str) -> Result<AdbChannel> {
        self.raw_exec_with_cancel(device, command, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::raw_exec`].
    pub fn raw_exec_with_cancel(
        &self,
        device: &DeviceSelector,
        command: &str,
        cancel: &CancelHandle,
    ) -> Result<AdbChannel> {
        self.session.check_open()?;
        let service = format_exec_service_string(ExecService::Exec, &[], command)?;
        let (mut channel, _) = start_daemon_service(
            self.session.provider(),
            device,
            &service,
            self.session.config().connect_timeout,
            cancel,
        )?;
        // Connect timeout applies only to launching the command, not subsequent streaming I/O.
        channel.set_deadline(None);
        Ok(channel)
    }

    /// Low-level `shell,v2` service (`shell,v2[,args]:<command>`).
    pub fn shell_v2(
        &self,
        device: &DeviceSelector,
        command: &str,
        collector: &mut impl ShellV2Collector,
        params: ShellV2ExecParams,
    ) -> Result<()> {
        self.shell_v2_with_cancel(device, command, collector, params, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::shell_v2`].
    pub fn shell_v2_with_cancel(
        &self,
        device: &DeviceSelector,
        command: &str,
        collector: &mut impl ShellV2Collector,
        params: ShellV2ExecParams,
        cancel: &CancelHandle,
    ) -> Result<()> {
        run_v2_service(
            self.session,
            device,
            ExecService::ShellV2,
            command,
            collector,
            params,
            cancel,
        )
    }

    /// Low-level `abb_exec` service (`abb_exec:<NUL-joined args>`).
    pub fn abb_exec<S: AsRef<str>>(
        &self,
        device: &DeviceSelector,
        args: &[S],
        collector: &mut impl ShellCollector,
        params: LegacyExecParams,
    ) -> Result<()> {
        self.abb_exec_with_cancel(device, args, collector, params, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::abb_exec`].
    pub fn abb_exec_with_cancel<S: AsRef<str>>(
        &self,
        device: &DeviceSelector,
        args: &[S],
        collector: &mut impl ShellCollector,
        mut params: LegacyExecParams,
        cancel: &CancelHandle,
    ) -> Result<()> {
        let joined = join_abb_args(args)?;
        params.shell_options = None;
        params.strip_cr_lf = false;
        run_legacy_service(
            self.session,
            device,
            ExecService::AbbExec,
            &joined,
            collector,
            params,
            cancel,
        )
    }

    /// Low-level `abb` (Shell v2 framed) service (`abb:<NUL-joined args>`).
    pub fn abb<S: AsRef<str>>(
        &self,
        device: &DeviceSelector,
        args: &[S],
        collector: &mut impl ShellV2Collector,
        params: ShellV2ExecParams,
    ) -> Result<()> {
        self.abb_with_cancel(device, args, collector, params, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::abb`].
    pub fn abb_with_cancel<S: AsRef<str>>(
        &self,
        device: &DeviceSelector,
        args: &[S],
        collector: &mut impl ShellV2Collector,
        mut params: ShellV2ExecParams,
        cancel: &CancelHandle,
    ) -> Result<()> {
        let joined = join_abb_args(args)?;
        params.shell_options = None;
        run_v2_service(self.session, device, ExecService::Abb, &joined, collector, params, cancel)
    }

    /// Creates a [`ShellCommand`] builder for running `command` on `device`.
    pub fn shell_command(
        &self,
        device: &DeviceSelector,
        command: impl Into<String>,
    ) -> ShellCommand<'a> {
        ShellCommand::new(self.session, device.clone(), command.into())
    }

    /// Creates an interactive terminal [`ShellCommand`] (empty command) on `device`, mirroring
    /// Kotlin's `AdbDeviceServices.shellTerminalSession`.
    pub fn shell_terminal_session(
        &self,
        device: &DeviceSelector,
        terminal_type: Option<ShellTerminalType>,
    ) -> ShellCommand<'a> {
        ShellCommand::new(self.session, device.clone(), String::new())
            .with_shell_options(ShellOptions { terminal_type, ..ShellOptions::default() })
    }

    /// Convenience helper executing `command` and returning decoded UTF-8 output.
    pub fn shell_as_text(&self, device: &DeviceSelector, command: &str) -> Result<ShellTextOutput> {
        let (out, _) = self.shell_command(device, command).execute_text()?;
        Ok(out)
    }

    /// Creates an [`AbbCommand`] builder for running ABB `args` on `device`.
    pub fn abb_command(&self, device: &DeviceSelector, args: Vec<String>) -> AbbCommand<'a> {
        AbbCommand::new(self.session, device.clone(), args)
    }

    // --- Reverse forwarding ---

    /// Lists active reverse-forward socket rules (`reverse:list-forward`).
    pub fn reverse_list_forward(&self, device: &DeviceSelector) -> Result<ReverseSocketList> {
        self.reverse_list_forward_with_cancel(device, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::reverse_list_forward`].
    pub fn reverse_list_forward_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: &CancelHandle,
    ) -> Result<ReverseSocketList> {
        self.session.check_open()?;
        let data = run_daemon_query(
            self.session.provider(),
            device,
            "reverse:list-forward",
            self.session.config().connect_timeout,
            cancel,
        )?;
        Ok(parse_reverse_socket_list(&data))
    }

    /// Creates a reverse-forward socket rule (`reverse:forward[:norebind]:<remote>;<local>`).
    pub fn reverse_forward(
        &self,
        device: &DeviceSelector,
        remote: &SocketSpec,
        local: &SocketSpec,
        rebind: bool,
    ) -> Result<Option<String>> {
        self.reverse_forward_with_cancel(device, remote, local, rebind, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::reverse_forward`].
    pub fn reverse_forward_with_cancel(
        &self,
        device: &DeviceSelector,
        remote: &SocketSpec,
        local: &SocketSpec,
        rebind: bool,
        cancel: &CancelHandle,
    ) -> Result<Option<String>> {
        self.session.check_open()?;
        let service = format!(
            "reverse:forward:{}{};{}",
            if rebind { "" } else { "norebind:" },
            remote.to_query_string(),
            local.to_query_string(),
        );
        run_daemon_query2(
            self.session.provider(),
            device,
            &service,
            self.session.config().connect_timeout,
            cancel,
            OkayDataExpectation::Optional,
        )
    }

    /// Removes a specific reverse-forward rule (`reverse:killforward:<remote>`).
    pub fn reverse_kill_forward(&self, device: &DeviceSelector, remote: &SocketSpec) -> Result<()> {
        self.reverse_kill_forward_with_cancel(device, remote, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::reverse_kill_forward`].
    pub fn reverse_kill_forward_with_cancel(
        &self,
        device: &DeviceSelector,
        remote: &SocketSpec,
        cancel: &CancelHandle,
    ) -> Result<()> {
        self.session.check_open()?;
        let service = format!("reverse:killforward:{}", remote.to_query_string());
        run_daemon_query2(
            self.session.provider(),
            device,
            &service,
            self.session.config().connect_timeout,
            cancel,
            OkayDataExpectation::NotExpected,
        )?;
        Ok(())
    }

    /// Removes all reverse-forward rules on `device` (`reverse:killforward-all`).
    pub fn reverse_kill_forward_all(&self, device: &DeviceSelector) -> Result<()> {
        self.reverse_kill_forward_all_with_cancel(device, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::reverse_kill_forward_all`].
    pub fn reverse_kill_forward_all_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: &CancelHandle,
    ) -> Result<()> {
        self.session.check_open()?;
        run_daemon_query2(
            self.session.provider(),
            device,
            "reverse:killforward-all",
            self.session.config().connect_timeout,
            cancel,
            OkayDataExpectation::NotExpected,
        )?;
        Ok(())
    }

    // --- Root / Unroot ---

    /// Restarts `adbd` with root permissions (`root:`).
    pub fn root(&self, device: &DeviceSelector) -> Result<RootResult> {
        self.root_with_cancel(device, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::root`].
    pub fn root_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: &CancelHandle,
    ) -> Result<RootResult> {
        let (res, _) = self.root_impl(device, "root:", cancel)?;
        Ok(res)
    }

    /// Restarts `adbd` without root permissions (`unroot:`).
    pub fn unroot(&self, device: &DeviceSelector) -> Result<RootResult> {
        self.unroot_with_cancel(device, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::unroot`].
    pub fn unroot_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: &CancelHandle,
    ) -> Result<RootResult> {
        let (res, _) = self.root_impl(device, "unroot:", cancel)?;
        Ok(res)
    }

    /// Restarts `adbd` with root permissions and waits for disconnect + reconnect if restarting.
    pub fn root_and_wait(&self, device: &DeviceSelector) -> Result<RootResult> {
        self.root_and_wait_with_cancel(device, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::root_and_wait`].
    pub fn root_and_wait_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: &CancelHandle,
    ) -> Result<RootResult> {
        self.root_and_wait_impl(device, "root:", cancel)
    }

    /// Restarts `adbd` without root permissions and waits for disconnect + reconnect if restarting.
    pub fn unroot_and_wait(&self, device: &DeviceSelector) -> Result<RootResult> {
        self.unroot_and_wait_with_cancel(device, &CancelHandle::new())
    }

    /// Cancellable variant of [`Self::unroot_and_wait`].
    pub fn unroot_and_wait_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: &CancelHandle,
    ) -> Result<RootResult> {
        self.root_and_wait_impl(device, "unroot:", cancel)
    }

    fn root_impl(
        &self,
        device: &DeviceSelector,
        service: &str,
        cancel: &CancelHandle,
    ) -> Result<(RootResult, Option<i64>)> {
        self.session.check_open()?;
        let (mut channel, transport_id) = start_daemon_service(
            self.session.provider(),
            device,
            service,
            self.session.config().connect_timeout,
            cancel,
        )?;
        // Mirror Kotlin `channel.readRemaining(workBuffer)` which reads raw UTF-8 until EOF
        // without length prefix or connect-timeout limit.
        channel.set_deadline(None);
        let bytes = channel.read_to_end_adb()?;
        let raw_status = String::from_utf8_lossy(&bytes).into_owned();
        Ok((RootResult::new(raw_status), transport_id))
    }

    fn root_and_wait_impl(
        &self,
        device: &DeviceSelector,
        service: &str,
        cancel: &CancelHandle,
    ) -> Result<RootResult> {
        let device_with_tid = device.clone().with_transport_id();
        let (result, transport_id) = self.root_impl(&device_with_tid, service, cancel)?;
        if result.restarting() {
            let tid = transport_id.ok_or_else(|| {
                AdbError::Protocol("Transport ID is not present in device selector".to_string())
            })?;
            self.session.host().wait_for_with_cancel(
                &DeviceSelector::from_transport_id(tid),
                WaitForState::Disconnect,
                WaitForTransport::Any,
                cancel,
            )?;
            self.session.host().wait_for_with_cancel(
                device,
                WaitForState::Online,
                WaitForTransport::Any,
                cancel,
            )?;
        }
        Ok(result)
    }

    // --- Track App ---

    /// Streams active app processes from the `track-app` daemon service (API 31+).
    pub fn track_app(&self, device: &DeviceSelector) -> Result<AppProcessTrackerIter> {
        self.track_app_with_cancel(device, CancelHandle::new())
    }

    /// Cancellable variant of [`Self::track_app`].
    pub fn track_app_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: CancelHandle,
    ) -> Result<AppProcessTrackerIter> {
        self.session.check_open()?;
        let (mut channel, _) = start_daemon_service(
            self.session.provider(),
            device,
            "track-app",
            self.session.config().connect_timeout,
            &cancel,
        )?;
        channel.set_deadline(None);
        Ok(AppProcessTrackerIter { channel, done: false })
    }

    // --- Sync Services ---

    /// Opens an [`AdbDeviceSyncServices`] session (`sync:`) on `device`.
    pub fn sync(&self, device: &DeviceSelector) -> Result<AdbDeviceSyncServices> {
        self.sync_with_cancel(device, CancelHandle::new())
    }

    /// Cancellable variant of [`Self::sync`].
    pub fn sync_with_cancel(
        &self,
        device: &DeviceSelector,
        cancel: CancelHandle,
    ) -> Result<AdbDeviceSyncServices> {
        AdbDeviceSyncServices::open(self.session.clone(), device.clone(), cancel)
    }

    /// Opens an [`AdbDeviceSyncServices`] session, runs `f`, performs orderly [`AdbDeviceSyncServices::shutdown`]
    /// on success, and unconditionally calls [`AdbDeviceSyncServices::close`].
    pub fn with_sync_services<R>(
        &self,
        device: &DeviceSelector,
        f: impl FnOnce(&mut AdbDeviceSyncServices) -> Result<R>,
    ) -> Result<R> {
        self.with_sync_services_with_cancel(device, CancelHandle::new(), f)
    }

    /// Cancellable variant of [`Self::with_sync_services`].
    pub fn with_sync_services_with_cancel<R>(
        &self,
        device: &DeviceSelector,
        cancel: CancelHandle,
        f: impl FnOnce(&mut AdbDeviceSyncServices) -> Result<R>,
    ) -> Result<R> {
        let mut sync = self.sync_with_cancel(device, cancel)?;
        let res = f(&mut sync);
        let final_res = match res {
            Ok(val) => match sync.shutdown() {
                Ok(()) => Ok(val),
                Err(err) => Err(err),
            },
            Err(err) => Err(err),
        };
        sync.close();
        final_res
    }

    /// One-shot `SEND` (v1) transfer from `source` to `remote_file_path`.
    #[allow(clippy::too_many_arguments)]
    pub fn sync_send(
        &self,
        device: &DeviceSelector,
        source: &mut dyn Read,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
    ) -> Result<()> {
        self.sync_send_with_cancel(
            device,
            source,
            remote_file_path,
            remote_file_mode,
            remote_file_time,
            progress,
            buffer_size,
            CancelHandle::new(),
        )
    }

    /// Cancellable variant of [`Self::sync_send`].
    #[allow(clippy::too_many_arguments)]
    pub fn sync_send_with_cancel(
        &self,
        device: &DeviceSelector,
        source: &mut dyn Read,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
        cancel: CancelHandle,
    ) -> Result<()> {
        self.with_sync_services_with_cancel(device, cancel, |sync| {
            sync.send(
                source,
                remote_file_path,
                remote_file_mode,
                remote_file_time,
                progress,
                buffer_size,
            )
        })
    }

    /// One-shot `SEND` (v1) transfer from a local file `source_path` to `remote_file_path`.
    #[allow(clippy::too_many_arguments)]
    pub fn sync_send_file(
        &self,
        device: &DeviceSelector,
        source_path: &Path,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
    ) -> Result<()> {
        self.sync_send_file_with_cancel(
            device,
            source_path,
            remote_file_path,
            remote_file_mode,
            remote_file_time,
            progress,
            buffer_size,
            CancelHandle::new(),
        )
    }

    /// Cancellable variant of [`Self::sync_send_file`].
    #[allow(clippy::too_many_arguments)]
    pub fn sync_send_file_with_cancel(
        &self,
        device: &DeviceSelector,
        source_path: &Path,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
        cancel: CancelHandle,
    ) -> Result<()> {
        let mut file = File::open(source_path)?;
        self.sync_send_with_cancel(
            device,
            &mut file,
            remote_file_path,
            remote_file_mode,
            remote_file_time,
            progress,
            buffer_size,
            cancel,
        )
    }

    /// One-shot `SND2` (v2, optional LZ4 + v1 fallback) transfer from `source`.
    #[allow(clippy::too_many_arguments)]
    pub fn sync_send_v2(
        &self,
        device: &DeviceSelector,
        source: &mut dyn Read,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
        options: SendV2Options,
    ) -> Result<()> {
        self.sync_send_v2_with_cancel(
            device,
            source,
            remote_file_path,
            remote_file_mode,
            remote_file_time,
            progress,
            buffer_size,
            options,
            CancelHandle::new(),
        )
    }

    /// Cancellable variant of [`Self::sync_send_v2`].
    #[allow(clippy::too_many_arguments)]
    pub fn sync_send_v2_with_cancel(
        &self,
        device: &DeviceSelector,
        source: &mut dyn Read,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
        options: SendV2Options,
        cancel: CancelHandle,
    ) -> Result<()> {
        self.with_sync_services_with_cancel(device, cancel, |sync| {
            sync.send_v2(
                source,
                remote_file_path,
                remote_file_mode,
                remote_file_time,
                progress,
                buffer_size,
                options,
            )
        })
    }

    /// One-shot `SND2` (v2) transfer from a local file `source_path`.
    #[allow(clippy::too_many_arguments)]
    pub fn sync_send_v2_file(
        &self,
        device: &DeviceSelector,
        source_path: &Path,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
        options: SendV2Options,
    ) -> Result<()> {
        self.sync_send_v2_file_with_cancel(
            device,
            source_path,
            remote_file_path,
            remote_file_mode,
            remote_file_time,
            progress,
            buffer_size,
            options,
            CancelHandle::new(),
        )
    }

    /// Cancellable variant of [`Self::sync_send_v2_file`].
    #[allow(clippy::too_many_arguments)]
    pub fn sync_send_v2_file_with_cancel(
        &self,
        device: &DeviceSelector,
        source_path: &Path,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
        options: SendV2Options,
        cancel: CancelHandle,
    ) -> Result<()> {
        let mut file = File::open(source_path)?;
        self.sync_send_v2_with_cancel(
            device,
            &mut file,
            remote_file_path,
            remote_file_mode,
            remote_file_time,
            progress,
            buffer_size,
            options,
            cancel,
        )
    }

    /// One-shot `RECV` transfer from `remote_file_path` into `destination`.
    pub fn sync_recv(
        &self,
        device: &DeviceSelector,
        remote_file_path: &str,
        destination: &mut dyn Write,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
    ) -> Result<()> {
        self.sync_recv_with_cancel(
            device,
            remote_file_path,
            destination,
            progress,
            buffer_size,
            CancelHandle::new(),
        )
    }

    /// Cancellable variant of [`Self::sync_recv`].
    pub fn sync_recv_with_cancel(
        &self,
        device: &DeviceSelector,
        remote_file_path: &str,
        destination: &mut dyn Write,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
        cancel: CancelHandle,
    ) -> Result<()> {
        self.with_sync_services_with_cancel(device, cancel, |sync| {
            sync.recv(remote_file_path, destination, progress, buffer_size)
        })
    }

    /// One-shot `RECV` transfer from `remote_file_path` to a local file `destination_path`.
    pub fn sync_recv_file(
        &self,
        device: &DeviceSelector,
        remote_file_path: &str,
        destination_path: &Path,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
    ) -> Result<()> {
        self.sync_recv_file_with_cancel(
            device,
            remote_file_path,
            destination_path,
            progress,
            buffer_size,
            CancelHandle::new(),
        )
    }

    /// Cancellable variant of [`Self::sync_recv_file`].
    pub fn sync_recv_file_with_cancel(
        &self,
        device: &DeviceSelector,
        remote_file_path: &str,
        destination_path: &Path,
        progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
        cancel: CancelHandle,
    ) -> Result<()> {
        struct LazyFileWriter<'a> {
            path: &'a Path,
            file: Option<File>,
        }
        impl LazyFileWriter<'_> {
            fn ensure_open(&mut self) -> std::io::Result<&mut File> {
                if self.file.is_none() {
                    self.file = Some(File::create(self.path)?);
                }
                Ok(self.file.as_mut().expect("just initialized"))
            }
        }
        impl Write for LazyFileWriter<'_> {
            fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
                self.ensure_open()?.write(buf)
            }
            fn flush(&mut self) -> std::io::Result<()> {
                // On 0-byte remote files, `recv` calls `flush()` after `DONE`, creating the file
                // only once the remote transfer succeeded.
                self.ensure_open()?.flush()
            }
        }

        self.session.check_open()?;
        crate::protocol::sync::validate_remote_path(remote_file_path)?;
        let mut writer = LazyFileWriter { path: destination_path, file: None };
        self.sync_recv_with_cancel(
            device,
            remote_file_path,
            &mut writer,
            progress,
            buffer_size,
            cancel,
        )
    }

    /// One-shot `STAT` v1 query for `remote_file_path`.
    pub fn sync_stat(
        &self,
        device: &DeviceSelector,
        remote_file_path: &str,
    ) -> Result<Option<FileStat>> {
        self.sync_stat_with_cancel(device, remote_file_path, CancelHandle::new())
    }

    /// Cancellable variant of [`Self::sync_stat`].
    pub fn sync_stat_with_cancel(
        &self,
        device: &DeviceSelector,
        remote_file_path: &str,
        cancel: CancelHandle,
    ) -> Result<Option<FileStat>> {
        self.with_sync_services_with_cancel(device, cancel, |sync| sync.stat(remote_file_path))
    }

    /// One-shot `STA2` v2 query for `remote_file_path`.
    pub fn sync_stat_v2(
        &self,
        device: &DeviceSelector,
        remote_file_path: &str,
        options: StatV2Options,
    ) -> Result<FileStatV2> {
        self.sync_stat_v2_with_cancel(device, remote_file_path, options, CancelHandle::new())
    }

    /// Cancellable variant of [`Self::sync_stat_v2`].
    pub fn sync_stat_v2_with_cancel(
        &self,
        device: &DeviceSelector,
        remote_file_path: &str,
        options: StatV2Options,
        cancel: CancelHandle,
    ) -> Result<FileStatV2> {
        self.with_sync_services_with_cancel(device, cancel, |sync| {
            sync.stat_v2(remote_file_path, options)
        })
    }

    /// One-shot `LIST` v1 query for `remote_file_path`.
    pub fn sync_list(
        &self,
        device: &DeviceSelector,
        remote_file_path: &str,
        options: ListOptions,
    ) -> Result<Vec<DirectoryEntry>> {
        self.sync_list_with_cancel(device, remote_file_path, options, CancelHandle::new())
    }

    /// Cancellable variant of [`Self::sync_list`].
    pub fn sync_list_with_cancel(
        &self,
        device: &DeviceSelector,
        remote_file_path: &str,
        options: ListOptions,
        cancel: CancelHandle,
    ) -> Result<Vec<DirectoryEntry>> {
        self.with_sync_services_with_cancel(device, cancel, |sync| {
            sync.list(remote_file_path, options)
        })
    }

    /// One-shot `LIS2` v2 query for `remote_file_path`.
    pub fn sync_list_v2(
        &self,
        device: &DeviceSelector,
        remote_file_path: &str,
        options: ListV2Options,
    ) -> Result<Vec<DirectoryEntryV2>> {
        self.sync_list_v2_with_cancel(device, remote_file_path, options, CancelHandle::new())
    }

    /// Cancellable variant of [`Self::sync_list_v2`].
    pub fn sync_list_v2_with_cancel(
        &self,
        device: &DeviceSelector,
        remote_file_path: &str,
        options: ListV2Options,
        cancel: CancelHandle,
    ) -> Result<Vec<DirectoryEntryV2>> {
        self.with_sync_services_with_cancel(device, cancel, |sync| {
            sync.list_v2(remote_file_path, options)
        })
    }

    // --- Device Properties ---

    /// Returns a [`DeviceProperties`] accessor for reading `getprop` properties on `device`.
    pub fn device_properties(&self, device: &DeviceSelector) -> DeviceProperties<'a> {
        DeviceProperties { session: self.session, device: device.clone() }
    }
}

/// Blocking iterator yielding snapshots of [`AppProcessEntry`] from `track-app`.
///
/// Dropping this iterator closes the underlying TCP connection. Call [`Self::cancel_handle`]
/// from another thread to unblock a blocked `next()` call immediately.
pub struct AppProcessTrackerIter {
    channel: AdbChannel,
    done: bool,
}

impl AppProcessTrackerIter {
    /// Returns a [`CancelHandle`] that cancels and unblocks this tracker stream.
    pub fn cancel_handle(&self) -> CancelHandle {
        self.channel.cancel_handle()
    }
}

impl Iterator for AppProcessTrackerIter {
    type Item = Result<Vec<AppProcessEntry>>;

    fn next(&mut self) -> Option<Self::Item> {
        if self.done {
            return None;
        }
        let item = match self.channel.read_length_prefixed_bytes() {
            Ok(bytes) => parse_app_processes(&bytes),
            Err(err) => Err(err),
        };
        if item.is_err() {
            self.done = true;
        }
        Some(item)
    }
}

impl Drop for AppProcessTrackerIter {
    fn drop(&mut self) {
        let _ = self.channel.shutdown_both();
    }
}

/// Accessor for device system properties (`getprop`), mirroring Kotlin's `DevicePropertiesImpl`.
pub struct DeviceProperties<'a> {
    session: &'a AdbSession,
    device: DeviceSelector,
}

impl DeviceProperties<'_> {
    /// Executes `getprop` on the device and parses all returned properties.
    pub fn all(&self) -> Result<Vec<DeviceProperty>> {
        self.all_with_cancel(&CancelHandle::new())
    }

    /// Cancellable variant of [`Self::all`].
    pub fn all_with_cancel(&self, cancel: &CancelHandle) -> Result<Vec<DeviceProperty>> {
        self.session.check_open()?;
        let shell_v2_supported =
            match self.session.host().available_features_with_cancel(&self.device, cancel) {
                Ok(feats) => feats.iter().any(|f| f == features::SHELL_V2),
                Err(AdbError::Cancelled) => return Err(AdbError::Cancelled),
                Err(AdbError::ClosedSession) => return Err(AdbError::ClosedSession),
                Err(err) => {
                    log::info!("Error obtaining device features: {err}");
                    false
                }
            };

        if shell_v2_supported {
            let mut collector = LineShellV2Collector::new();
            self.session.device().shell_v2_with_cancel(
                &self.device,
                "getprop",
                &mut collector,
                ShellV2ExecParams::default(),
                cancel,
            )?;
            let lines: Vec<String> = collector
                .into_events()
                .into_iter()
                .filter_map(|ev| match ev {
                    ShellLineEvent::StdoutLine(s) => Some(s),
                    ShellLineEvent::StderrLine(_) | ShellLineEvent::ExitCode(_) => None,
                })
                .collect();
            Ok(parse_device_properties(lines.iter().map(String::as_str), false))
        } else {
            let strip_cr_lf = self.shell_outputs_crlf(cancel)?;
            let mut collector = LineShellCollector::new();
            self.session.device().shell_with_cancel(
                &self.device,
                "getprop",
                &mut collector,
                LegacyExecParams { strip_cr_lf, ..LegacyExecParams::default() },
                cancel,
            )?;
            let lines = collector.into_lines();
            Ok(parse_device_properties(lines.iter().map(String::as_str), false))
        }
    }

    /// Returns all properties whose names start with `"ro."`.
    pub fn all_readonly(&self) -> Result<BTreeMap<String, String>> {
        self.all_readonly_with_cancel(&CancelHandle::new())
    }

    /// Cancellable variant of [`Self::all_readonly`].
    pub fn all_readonly_with_cancel(
        &self,
        cancel: &CancelHandle,
    ) -> Result<BTreeMap<String, String>> {
        self.session.check_open()?;
        self.session.with_device_cache_if_available(&self.device, "allReadonly", cancel, || {
            let props = self.all_with_cancel(cancel)?;
            let mut map = BTreeMap::new();
            for prop in props {
                if prop.name.starts_with("ro.") {
                    map.insert(prop.name, prop.value);
                }
            }
            Ok(map)
        })
    }

    /// Returns the device's Android API level (`ro.build.version.sdk`), or `default` if absent
    /// or non-numeric.
    pub fn api(&self, default: i32) -> Result<i32> {
        self.api_with_cancel(default, &CancelHandle::new())
    }

    /// Convenience helper calling [`Self::api`] with Kotlin's default value of `1`.
    pub fn api_default(&self) -> Result<i32> {
        self.api(1)
    }

    /// Cancellable variant of [`Self::api`].
    pub fn api_with_cancel(&self, default: i32, cancel: &CancelHandle) -> Result<i32> {
        let readonly = self.all_readonly_with_cancel(cancel)?;
        let Some(raw) = readonly.get(device_property_names::RO_BUILD_VERSION_SDK) else {
            log::info!(
                "Property '{}' not found, returning {default} instead",
                device_property_names::RO_BUILD_VERSION_SDK
            );
            return Ok(default);
        };
        match raw.parse::<i32>() {
            Ok(v) => Ok(v),
            Err(_) => {
                log::info!(
                    "Property '{}' (\"{raw}\") is not a number, returning {default} instead",
                    device_property_names::RO_BUILD_VERSION_SDK
                );
                Ok(default)
            }
        }
    }

    fn shell_outputs_crlf(&self, cancel: &CancelHandle) -> Result<bool> {
        self.session.with_device_cache_if_available(
            &self.device,
            "shellOutputsCrLf",
            cancel,
            || {
                let mut collector = TextShellCollector::new();
                self.session.device().shell_with_cancel(
                    &self.device,
                    "echo foo",
                    &mut collector,
                    LegacyExecParams { strip_cr_lf: false, ..LegacyExecParams::default() },
                    cancel,
                )?;
                Ok(collector.into_string().ends_with("\r\n"))
            },
        )
    }
}
