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

//! Synchronous `AdbServerController`, `AdbServerStartup`, `ProcessRunner`, and `PATH` discovery.

use std::collections::BTreeMap;
use std::io;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpStream};
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant};

use crate::channel::{AdbChannel, CancelHandle, ChannelProvider, LocalHostChannelProvider};
use crate::error::{AdbError, Result};

/// Default TCP port used by the ADB server (`5037`).
pub const DEFAULT_ADB_HOST_PORT: u16 = 5037;

/// Captured stdout, stderr, and exit status from running an external command (e.g. `adb`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ProcessResult {
    pub stdout: Vec<String>,
    pub stderr: Vec<String>,
    pub exit_code: i32,
}

/// Abstraction over spawning subprocesses (allows unit-testing [`AdbServerController`] with fakes).
pub trait ProcessRunner: Send + Sync {
    /// Runs `executable` (must be an absolute path) with `args` and extra `env_vars`.
    fn run_process(
        &self,
        executable: &Path,
        args: &[String],
        env_vars: &BTreeMap<String, String>,
    ) -> Result<ProcessResult>;
}

/// Default [`ProcessRunner`] backed by [`std::process::Command`].
#[derive(Debug, Default, Clone, Copy)]
pub struct SystemProcessRunner;

impl ProcessRunner for SystemProcessRunner {
    fn run_process(
        &self,
        executable: &Path,
        args: &[String],
        env_vars: &BTreeMap<String, String>,
    ) -> Result<ProcessResult> {
        if !executable.is_absolute() {
            return Err(AdbError::InvalidArgument(format!(
                "Executable path must be absolute: `{}`",
                executable.display()
            )));
        }
        let mut cmd = Command::new(executable);
        cmd.args(args);
        if let Some(parent) = executable.parent() {
            cmd.current_dir(parent);
        }
        for (k, v) in env_vars {
            cmd.env(k, v);
        }
        log::debug!("run_process: '{} {}'", executable.display(), args.join(" "));
        let output = cmd.output()?;
        let exit_code = output.status.code().unwrap_or(-1);
        let stdout = split_output_lines(&output.stdout);
        let stderr = split_output_lines(&output.stderr);
        Ok(ProcessResult { stdout, stderr, exit_code })
    }
}

fn split_output_lines(bytes: &[u8]) -> Vec<String> {
    let text = String::from_utf8_lossy(bytes);
    text.lines().map(str::to_string).collect()
}

/// Locates `adb` (or `adb.exe` on Windows) on the current process's `PATH`.
pub fn find_adb_on_path() -> Result<PathBuf> {
    let path_env = std::env::var("PATH").ok();
    find_adb_on_path_with(cfg!(windows), path_env.as_deref())
}

/// Testable helper mirroring Kotlin's `AdbServerStartupUtils.findAdbOnPath`.
pub fn find_adb_on_path_with(is_windows: bool, path_env: Option<&str>) -> Result<PathBuf> {
    let Some(path_env) = path_env else {
        return Err(AdbError::Io(io::Error::new(
            io::ErrorKind::NotFound,
            "No PATH environment variable is defined",
        )));
    };
    let executable_name = if is_windows { "adb.exe" } else { "adb" };
    let sep = if is_windows { ';' } else { ':' };
    for raw_dir in path_env.split(sep) {
        let bin_dir = if is_windows {
            raw_dir.replace('"', "").trim().to_string()
        } else {
            raw_dir.to_string()
        };
        if bin_dir.trim().is_empty() {
            continue;
        }
        let candidate = PathBuf::from(&bin_dir).join(executable_name);
        let abs = if candidate.is_absolute() {
            candidate
        } else {
            match std::env::current_dir() {
                Ok(cwd) => cwd.join(candidate),
                Err(_) => candidate,
            }
        };
        if abs.is_file() {
            return Ok(abs);
        }
    }
    Err(AdbError::Io(io::Error::new(
        io::ErrorKind::NotFound,
        format!("Couldn't locate '{executable_name}' on PATH"),
    )))
}

/// Configuration for [`AdbServerController`].
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct AdbServerConfiguration {
    pub adb_path: Option<PathBuf>,
    pub server_port: Option<u16>,
    pub is_user_managed: bool,
    pub is_unit_test: bool,
    pub env_vars: BTreeMap<String, String>,
}

impl AdbServerConfiguration {
    /// Validates that `server_port`, if present, is positive (`> 0`).
    pub fn validate(&self) -> Result<()> {
        if self.server_port == Some(0) {
            return Err(AdbError::InvalidArgument(
                "If provided, a port value should be positive".to_string(),
            ));
        }
        Ok(())
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Phase {
    Initial,
    Starting,
    Started,
    Stopping,
    Stopped,
    Restarting,
    Closed,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum TransitionOutcome {
    InProgress,
    Ok,
    Failed,
    ConfigWaitAbandoned,
}

enum AwaitOutcome {
    Done(Result<()>),
    Retry,
}

#[derive(Debug, Clone)]
enum TransitionError {
    InvalidArgument(String),
    Timeout(String),
    ClosedSession,
    Cancelled,
    Protocol(String),
    Io(io::ErrorKind, String),
}

impl TransitionError {
    fn from_adb_error(err: &AdbError) -> Self {
        match err {
            AdbError::InvalidArgument(m) => Self::InvalidArgument(m.clone()),
            AdbError::Timeout { context } => Self::Timeout(context.clone()),
            AdbError::ClosedSession => Self::ClosedSession,
            AdbError::Cancelled => Self::Cancelled,
            AdbError::Protocol(m) => Self::Protocol(m.clone()),
            AdbError::Io(io_err) => Self::Io(io_err.kind(), io_err.to_string()),
            other => Self::Io(io::ErrorKind::Other, other.to_string()),
        }
    }

    fn to_adb_error(&self) -> AdbError {
        match self {
            Self::InvalidArgument(m) => AdbError::InvalidArgument(m.clone()),
            Self::Timeout(context) => AdbError::Timeout { context: context.clone() },
            Self::ClosedSession => AdbError::ClosedSession,
            Self::Cancelled => AdbError::Cancelled,
            Self::Protocol(m) => AdbError::Protocol(m.clone()),
            Self::Io(kind, m) => AdbError::Io(io::Error::new(*kind, m.clone())),
        }
    }
}

struct ControllerState {
    phase: Phase,
    is_started: bool,
    transition_outcome: TransitionOutcome,
    last_transition_error: Option<TransitionError>,
    generation: u64,
    config: AdbServerConfiguration,
    last_used_config: Option<AdbServerConfiguration>,
    last_known_remote_address: Option<SocketAddr>,
}

struct ControllerInner {
    process_runner: Arc<dyn ProcessRunner>,
    state: Mutex<ControllerState>,
    exec_lock: Mutex<()>,
    condvar: Condvar,
}

/// Synchronous controller managing ADB server lifecycle (`start`, `stop`, `restart`) and vending
/// a self-healing [`ChannelProvider`].
#[derive(Clone)]
pub struct AdbServerController {
    inner: Arc<ControllerInner>,
}

impl AdbServerController {
    /// Creates a new controller using the system [`SystemProcessRunner`].
    pub fn new(initial_config: AdbServerConfiguration) -> Result<Self> {
        Self::with_process_runner(initial_config, Arc::new(SystemProcessRunner))
    }

    /// Creates a new controller with a custom [`ProcessRunner`] (e.g. for unit tests).
    pub fn with_process_runner(
        initial_config: AdbServerConfiguration,
        process_runner: Arc<dyn ProcessRunner>,
    ) -> Result<Self> {
        initial_config.validate()?;
        Ok(Self {
            inner: Arc::new(ControllerInner {
                process_runner,
                state: Mutex::new(ControllerState {
                    phase: Phase::Initial,
                    is_started: false,
                    transition_outcome: TransitionOutcome::Ok,
                    last_transition_error: None,
                    generation: 0,
                    config: initial_config,
                    last_used_config: None,
                    last_known_remote_address: None,
                }),
                exec_lock: Mutex::new(()),
                condvar: Condvar::new(),
            }),
        })
    }

    /// Updates the desired [`AdbServerConfiguration`] and wakes any waiter waiting for a port.
    pub fn update_config(&self, config: AdbServerConfiguration) -> Result<()> {
        config.validate()?;
        let mut st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        st.config = config;
        self.inner.condvar.notify_all();
        Ok(())
    }

    /// Returns `true` if `start()` completed and `stop()` has not succeeded (or closed).
    pub fn is_started(&self) -> bool {
        let st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        st.is_started
    }

    /// Returns the last remote socket address successfully connected by [`Self::channel_provider`].
    pub fn last_known_remote_address(&self) -> Option<SocketAddr> {
        let st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        st.last_known_remote_address
    }

    /// Returns a [`ChannelProvider`] backed by this controller.
    pub fn channel_provider(&self) -> Arc<dyn ChannelProvider> {
        Arc::new(ControllerChannelProvider { controller: self.clone() })
    }

    /// Closes the controller, waking all blocked waiters with [`AdbError::ClosedSession`].
    pub fn close(&self) {
        let mut st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        st.phase = Phase::Closed;
        st.is_started = false;
        st.generation += 1;
        st.last_known_remote_address = None;
        self.inner.condvar.notify_all();
    }

    /// Starts the ADB server if not already started; no-op if already started.
    pub fn start(&self) -> Result<()> {
        self.start_with_timeout(None)
    }

    /// Starts the ADB server, waiting up to `timeout` for a non-`None` `server_port`.
    pub fn start_with_timeout(&self, timeout: Option<Duration>) -> Result<()> {
        let deadline = timeout.and_then(crate::channel::checked_deadline);
        loop {
            let my_gen = {
                let mut st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
                match st.phase {
                    Phase::Closed => return Err(AdbError::ClosedSession),
                    Phase::Started => return Ok(()),
                    Phase::Starting if st.transition_outcome == TransitionOutcome::InProgress => {
                        let wait_gen = st.generation;
                        match self.await_generation(st, wait_gen, deadline) {
                            AwaitOutcome::Done(res) => return res,
                            AwaitOutcome::Retry => continue,
                        }
                    }
                    Phase::Initial
                    | Phase::Starting
                    | Phase::Stopping
                    | Phase::Stopped
                    | Phase::Restarting => {
                        st.generation += 1;
                        st.phase = Phase::Starting;
                        st.transition_outcome = TransitionOutcome::InProgress;
                        st.last_transition_error = None;
                        st.last_known_remote_address = None;
                        self.inner.condvar.notify_all();
                        st.generation
                    }
                }
            };

            let config = match self.wait_for_config(my_gen, deadline) {
                Ok(cfg) => cfg,
                Err(err) => {
                    if matches!(err, AdbError::Timeout { .. }) {
                        self.abandon_config_wait(my_gen, Phase::Starting);
                    } else {
                        self.finish_transition(my_gen, Phase::Starting, Err(&err));
                    }
                    return Err(err);
                }
            };

            let res = self.perform_start(my_gen, &config);
            return self.finish_transition_ok_or_err(
                my_gen,
                Phase::Started,
                Phase::Starting,
                &config,
                res,
            );
        }
    }

    /// Stops the ADB server if started; no-op if initial or already stopped.
    pub fn stop(&self) -> Result<()> {
        self.stop_with_timeout(None)
    }

    /// Stops the ADB server, waiting up to `timeout` for a non-`None` `server_port`.
    pub fn stop_with_timeout(&self, timeout: Option<Duration>) -> Result<()> {
        let deadline = timeout.and_then(crate::channel::checked_deadline);
        loop {
            let my_gen = {
                let mut st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
                match st.phase {
                    Phase::Closed => return Err(AdbError::ClosedSession),
                    Phase::Initial | Phase::Stopped => return Ok(()),
                    Phase::Stopping if st.transition_outcome == TransitionOutcome::InProgress => {
                        let wait_gen = st.generation;
                        match self.await_generation(st, wait_gen, deadline) {
                            AwaitOutcome::Done(res) => return res,
                            AwaitOutcome::Retry => continue,
                        }
                    }
                    Phase::Starting | Phase::Started | Phase::Stopping | Phase::Restarting => {
                        st.generation += 1;
                        st.phase = Phase::Stopping;
                        st.transition_outcome = TransitionOutcome::InProgress;
                        st.last_transition_error = None;
                        st.last_known_remote_address = None;
                        self.inner.condvar.notify_all();
                        st.generation
                    }
                }
            };

            let config = match self.wait_for_config(my_gen, deadline) {
                Ok(cfg) => cfg,
                Err(err) => {
                    if matches!(err, AdbError::Timeout { .. }) {
                        self.abandon_config_wait(my_gen, Phase::Stopping);
                    } else {
                        self.finish_transition(my_gen, Phase::Stopping, Err(&err));
                    }
                    return Err(err);
                }
            };

            let res = self.perform_stop(my_gen, &config);
            return self.finish_stop(my_gen, res);
        }
    }

    /// Restarts the ADB server when a dropped connection is detected.
    pub fn restart(&self) -> Result<()> {
        self.restart_with_timeout(None)
    }

    /// Restarts the ADB server with an optional deadline.
    pub fn restart_with_timeout(&self, timeout: Option<Duration>) -> Result<()> {
        let deadline = timeout.and_then(crate::channel::checked_deadline);
        enum Action {
            Await(u64),
            StartFresh(u64),
            RestartFresh(u64),
        }

        loop {
            let action = {
                let mut st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
                match st.phase {
                    Phase::Closed => return Err(AdbError::ClosedSession),
                    Phase::Initial => {
                        return Err(AdbError::Io(io::Error::other(
                            "`AdbServerController` cannot be restarted when it's in a stopped state",
                        )));
                    }
                    Phase::Stopping | Phase::Stopped => {
                        return Err(AdbError::Io(io::Error::other(
                            "`AdbServerController` cannot be restarted when it's in a stopping/stopped state",
                        )));
                    }
                    Phase::Starting if st.transition_outcome == TransitionOutcome::InProgress => {
                        Action::Await(st.generation)
                    }
                    Phase::Starting => {
                        st.generation += 1;
                        st.phase = Phase::Starting;
                        st.transition_outcome = TransitionOutcome::InProgress;
                        st.last_transition_error = None;
                        st.last_known_remote_address = None;
                        self.inner.condvar.notify_all();
                        Action::StartFresh(st.generation)
                    }
                    Phase::Restarting if st.transition_outcome == TransitionOutcome::InProgress => {
                        Action::Await(st.generation)
                    }
                    Phase::Started | Phase::Restarting => {
                        st.generation += 1;
                        st.phase = Phase::Restarting;
                        st.transition_outcome = TransitionOutcome::InProgress;
                        st.last_transition_error = None;
                        st.last_known_remote_address = None;
                        self.inner.condvar.notify_all();
                        Action::RestartFresh(st.generation)
                    }
                }
            };

            match action {
                Action::Await(gen_id) => {
                    let st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
                    match self.await_generation(st, gen_id, deadline) {
                        AwaitOutcome::Done(res) => return res,
                        AwaitOutcome::Retry => continue,
                    }
                }
                Action::StartFresh(my_gen) => {
                    let config = match self.wait_for_config(my_gen, deadline) {
                        Ok(cfg) => cfg,
                        Err(err) => {
                            if matches!(err, AdbError::Timeout { .. }) {
                                self.abandon_config_wait(my_gen, Phase::Starting);
                            } else {
                                self.finish_transition(my_gen, Phase::Starting, Err(&err));
                            }
                            return Err(err);
                        }
                    };
                    let res = self.perform_start(my_gen, &config);
                    return self.finish_transition_ok_or_err(
                        my_gen,
                        Phase::Started,
                        Phase::Starting,
                        &config,
                        res,
                    );
                }
                Action::RestartFresh(my_gen) => {
                    let config = match self.wait_for_config(my_gen, deadline) {
                        Ok(cfg) => cfg,
                        Err(err) => {
                            if matches!(err, AdbError::Timeout { .. }) {
                                self.abandon_config_wait(my_gen, Phase::Restarting);
                            } else {
                                self.finish_transition(my_gen, Phase::Restarting, Err(&err));
                            }
                            return Err(err);
                        }
                    };
                    let res = self.perform_restart(my_gen, &config);
                    return self.finish_transition_ok_or_err(
                        my_gen,
                        Phase::Started,
                        Phase::Restarting,
                        &config,
                        res,
                    );
                }
            }
        }
    }

    /// Blocks until the controller is started, or returns an error if stopped/stopping/closed/timed out.
    pub fn wait_is_started(&self, timeout: Duration, cancel: &CancelHandle) -> Result<()> {
        let deadline = crate::channel::checked_deadline(timeout);
        let mut st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        loop {
            if cancel.is_cancelled() {
                return Err(AdbError::Cancelled);
            }
            match st.phase {
                Phase::Closed => return Err(AdbError::ClosedSession),
                Phase::Started | Phase::Restarting => return Ok(()),
                Phase::Stopping | Phase::Stopped => {
                    return Err(AdbError::Io(io::Error::other(
                        "`AdbServerController` is in a stopping/stopped state",
                    )));
                }
                Phase::Starting if st.is_started => return Ok(()),
                Phase::Initial | Phase::Starting => {}
            }
            let step = match deadline {
                Some(dl) => {
                    let remaining = dl.saturating_duration_since(Instant::now());
                    if remaining.is_zero() {
                        return Err(AdbError::Timeout {
                            context: "waiting for AdbServerController to start".to_string(),
                        });
                    }
                    remaining.min(Duration::from_millis(50))
                }
                None => Duration::from_millis(50),
            };
            let (next_st, _) =
                self.inner.condvar.wait_timeout(st, step).unwrap_or_else(|p| p.into_inner());
            st = next_st;
        }
    }

    fn abandon_config_wait(&self, my_gen: u64, expected_phase: Phase) {
        let mut st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        if st.generation == my_gen
            && st.phase == expected_phase
            && st.transition_outcome == TransitionOutcome::InProgress
        {
            st.transition_outcome = TransitionOutcome::ConfigWaitAbandoned;
            self.inner.condvar.notify_all();
        }
    }

    fn await_generation(
        &self,
        mut st: std::sync::MutexGuard<'_, ControllerState>,
        target_gen: u64,
        deadline: Option<Instant>,
    ) -> AwaitOutcome {
        loop {
            if st.phase == Phase::Closed {
                return AwaitOutcome::Done(Err(AdbError::ClosedSession));
            }
            if st.generation != target_gen {
                return AwaitOutcome::Done(Err(AdbError::Io(io::Error::other(
                    "`AdbServerController` operation was interrupted by another operation",
                ))));
            }
            match st.transition_outcome {
                TransitionOutcome::Ok => return AwaitOutcome::Done(Ok(())),
                TransitionOutcome::ConfigWaitAbandoned => return AwaitOutcome::Retry,
                TransitionOutcome::Failed => {
                    let err = st
                        .last_transition_error
                        .as_ref()
                        .map(TransitionError::to_adb_error)
                        .unwrap_or_else(|| {
                            AdbError::Io(io::Error::other("AdbServerController transition failed"))
                        });
                    return AwaitOutcome::Done(Err(err));
                }
                TransitionOutcome::InProgress => {}
            }
            if let Some(dl) = deadline {
                let remaining = dl.saturating_duration_since(Instant::now());
                if remaining.is_zero() {
                    return AwaitOutcome::Done(Err(AdbError::Timeout {
                        context: "waiting for AdbServerController transition".to_string(),
                    }));
                }
                let (next_st, _) = self
                    .inner
                    .condvar
                    .wait_timeout(st, remaining)
                    .unwrap_or_else(|p| p.into_inner());
                st = next_st;
            } else {
                st = self.inner.condvar.wait(st).unwrap_or_else(|p| p.into_inner());
            }
        }
    }

    fn wait_for_config(
        &self,
        my_gen: u64,
        deadline: Option<Instant>,
    ) -> Result<AdbServerConfiguration> {
        let mut st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        loop {
            if st.phase == Phase::Closed {
                return Err(AdbError::ClosedSession);
            }
            if st.generation != my_gen {
                return Err(AdbError::Io(io::Error::other(
                    "`AdbServerController` operation was interrupted by another operation",
                )));
            }
            if st.config.server_port.is_some() {
                return Ok(st.config.clone());
            }
            if let Some(dl) = deadline {
                let remaining = dl.saturating_duration_since(Instant::now());
                if remaining.is_zero() {
                    return Err(AdbError::Timeout {
                        context: "waiting for AdbServerConfiguration.server_port".to_string(),
                    });
                }
                let (next_st, _) = self
                    .inner
                    .condvar
                    .wait_timeout(st, remaining)
                    .unwrap_or_else(|p| p.into_inner());
                st = next_st;
            } else {
                st = self.inner.condvar.wait(st).unwrap_or_else(|p| p.into_inner());
            }
        }
    }

    fn check_generation(&self, my_gen: u64) -> Result<()> {
        let st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        if st.phase == Phase::Closed {
            return Err(AdbError::ClosedSession);
        }
        if st.generation != my_gen {
            return Err(AdbError::Io(io::Error::other(
                "`AdbServerController` operation was interrupted by another operation",
            )));
        }
        Ok(())
    }

    fn perform_start(&self, my_gen: u64, config: &AdbServerConfiguration) -> Result<()> {
        let _exec_guard = self.inner.exec_lock.lock().unwrap_or_else(|p| p.into_inner());
        self.check_generation(my_gen)?;
        let port = config
            .server_port
            .ok_or_else(|| AdbError::InvalidArgument("server_port must be set".to_string()))?;
        if !config.is_user_managed && !config.is_unit_test {
            let path = config.adb_path.as_deref().ok_or_else(|| {
                AdbError::InvalidArgument("adb path must be provided".to_string())
            })?;
            self.run_adb_command(path, &adb_launch_args(port), &config.env_vars)?;
        }
        Ok(())
    }

    fn perform_stop(&self, my_gen: u64, config: &AdbServerConfiguration) -> Result<()> {
        let _exec_guard = self.inner.exec_lock.lock().unwrap_or_else(|p| p.into_inner());
        self.check_generation(my_gen)?;
        let port = config
            .server_port
            .ok_or_else(|| AdbError::InvalidArgument("server_port must be set".to_string()))?;
        if !config.is_user_managed && !config.is_unit_test {
            let path = config.adb_path.as_deref().ok_or_else(|| {
                AdbError::InvalidArgument("adb path must be provided".to_string())
            })?;
            self.run_adb_command(path, &adb_stop_args(port), &config.env_vars)?;
        }
        Ok(())
    }

    fn perform_restart(&self, my_gen: u64, config: &AdbServerConfiguration) -> Result<()> {
        let _exec_guard = self.inner.exec_lock.lock().unwrap_or_else(|p| p.into_inner());
        self.check_generation(my_gen)?;
        let port = config
            .server_port
            .ok_or_else(|| AdbError::InvalidArgument("server_port must be set".to_string()))?;
        if config.is_user_managed || config.is_unit_test {
            return Ok(());
        }
        let path = config
            .adb_path
            .as_deref()
            .ok_or_else(|| AdbError::InvalidArgument("adb path must be provided".to_string()))?;
        self.run_adb_command(path, &adb_stop_args(port), &config.env_vars)?;
        self.check_generation(my_gen)?;
        self.run_adb_command(path, &adb_launch_args(port), &config.env_vars)?;
        Ok(())
    }

    fn run_adb_command(
        &self,
        path: &Path,
        args: &[String],
        env_vars: &BTreeMap<String, String>,
    ) -> Result<()> {
        let res = self.inner.process_runner.run_process(path, args, env_vars)?;
        if res.exit_code != 0 {
            // Non-zero exit codes are logged as warnings; downstream socket checks determine health.
            log::warn!(
                "'{} {}' exited with code {}\nStdout: {:?}\nStderr: {:?}",
                path.display(),
                args.join(" "),
                res.exit_code,
                res.stdout,
                res.stderr
            );
        }
        Ok(())
    }

    fn finish_transition(
        &self,
        my_gen: u64,
        fail_phase: Phase,
        res: std::result::Result<(), &AdbError>,
    ) {
        let mut st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        if st.generation != my_gen || st.phase == Phase::Closed {
            return;
        }
        st.last_known_remote_address = None;
        match res {
            Ok(()) => {
                st.transition_outcome = TransitionOutcome::Ok;
            }
            Err(err) => {
                st.phase = fail_phase;
                st.transition_outcome = TransitionOutcome::Failed;
                st.last_transition_error = Some(TransitionError::from_adb_error(err));
            }
        }
        self.inner.condvar.notify_all();
    }

    fn finish_transition_ok_or_err(
        &self,
        my_gen: u64,
        ok_phase: Phase,
        fail_phase: Phase,
        used_config: &AdbServerConfiguration,
        res: Result<()>,
    ) -> Result<()> {
        let mut st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        if st.phase == Phase::Closed {
            return Err(AdbError::ClosedSession);
        }
        if st.generation != my_gen {
            return Err(AdbError::Io(io::Error::other(
                "`AdbServerController` operation was interrupted by another operation",
            )));
        }
        st.last_known_remote_address = None;
        match res {
            Ok(()) => {
                st.last_used_config = Some(used_config.clone());
                st.phase = ok_phase;
                if ok_phase == Phase::Started {
                    st.is_started = true;
                }
                st.transition_outcome = TransitionOutcome::Ok;
                self.inner.condvar.notify_all();
                Ok(())
            }
            Err(err) => {
                st.phase = fail_phase;
                st.transition_outcome = TransitionOutcome::Failed;
                st.last_transition_error = Some(TransitionError::from_adb_error(&err));
                self.inner.condvar.notify_all();
                Err(err)
            }
        }
    }

    fn finish_stop(&self, my_gen: u64, res: Result<()>) -> Result<()> {
        let mut st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        if st.phase == Phase::Closed {
            return Err(AdbError::ClosedSession);
        }
        if st.generation != my_gen {
            return Err(AdbError::Io(io::Error::other(
                "`AdbServerController` operation was interrupted by another operation",
            )));
        }
        st.last_known_remote_address = None;
        match res {
            Ok(()) => {
                st.phase = Phase::Stopped;
                st.is_started = false;
                st.transition_outcome = TransitionOutcome::Ok;
                self.inner.condvar.notify_all();
                Ok(())
            }
            Err(err) => {
                st.phase = Phase::Stopping;
                st.transition_outcome = TransitionOutcome::Failed;
                st.last_transition_error = Some(TransitionError::from_adb_error(&err));
                self.inner.condvar.notify_all();
                Err(err)
            }
        }
    }

    fn last_used_port(&self) -> Result<u16> {
        let st = self.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        st.last_used_config.as_ref().and_then(|c| c.server_port).ok_or_else(|| {
            AdbError::Protocol("last_used_config server_port is not set".to_string())
        })
    }
}

struct ControllerChannelProvider {
    controller: AdbServerController,
}

impl ControllerChannelProvider {
    fn record_connected_channel(&self, channel: AdbChannel) -> Result<AdbChannel> {
        let remote = channel.peer_addr();
        let mut st = self.controller.inner.state.lock().unwrap_or_else(|p| p.into_inner());
        match st.phase {
            Phase::Closed => return Err(AdbError::ClosedSession),
            Phase::Stopping | Phase::Stopped => {}
            _ => {
                st.last_known_remote_address = remote;
            }
        }
        Ok(channel)
    }
}

impl ChannelProvider for ControllerChannelProvider {
    fn create_channel(&self, timeout: Duration, cancel: &CancelHandle) -> Result<AdbChannel> {
        let deadline = crate::channel::checked_deadline(timeout);
        self.controller.wait_is_started(timeout, cancel)?;

        let remaining_budget = |context: &str| -> Result<Option<Duration>> {
            match deadline {
                Some(dl) => {
                    let rem = dl.saturating_duration_since(Instant::now());
                    if rem.is_zero() {
                        Err(AdbError::Timeout { context: context.to_string() })
                    } else {
                        Ok(Some(rem))
                    }
                }
                None => Ok(None),
            }
        };

        let connect_once = || -> Result<AdbChannel> {
            let port = self.controller.last_used_port()?;
            let ctx = format!("connecting to managed ADB server on port {port}");
            let budget = remaining_budget(&ctx)?.unwrap_or(Duration::MAX);
            let provider = LocalHostChannelProvider::fixed_port(port);
            provider.create_channel(budget, cancel)
        };

        let channel = match connect_once() {
            Ok(ch) => ch,
            Err(AdbError::Io(first_err)) => {
                log::debug!(
                    "Managed create_channel failed ({first_err}); attempting AdbServerController::restart()"
                );
                let budget = remaining_budget("restarting AdbServerController")?;
                self.controller.restart_with_timeout(budget).map_err(|e| match e {
                    AdbError::Io(io_err) => AdbError::Io(io::Error::new(
                        io_err.kind(),
                        format!(
                            "`create_channel` failed to restart `AdbServerController` on failure: {io_err}"
                        ),
                    )),
                    other => other,
                })?;
                connect_once()?
            }
            Err(other) => return Err(other),
        };

        self.record_connected_channel(channel)
    }
}

fn adb_launch_args(adb_port: u16) -> Vec<String> {
    if adb_port == DEFAULT_ADB_HOST_PORT {
        vec!["start-server".to_string()]
    } else {
        vec!["-P".to_string(), adb_port.to_string(), "start-server".to_string()]
    }
}

fn adb_stop_args(adb_port: u16) -> Vec<String> {
    if adb_port == DEFAULT_ADB_HOST_PORT {
        vec!["kill-server".to_string()]
    } else {
        vec!["-P".to_string(), adb_port.to_string(), "kill-server".to_string()]
    }
}

/// Strategy for spinning up an ADB server on demand when no server is listening.
pub trait AdbServerStartup: Send + Sync {
    /// Starts an ADB server targeting `port`, returning the port it is listening on.
    fn start(&self, port: u16, timeout: Duration) -> Result<u16>;
}

/// Default [`AdbServerStartup`] locating `adb` on `PATH` and invoking [`AdbServerController`].
pub struct DefaultAdbServerStartup {
    controller: AdbServerController,
    start_lock: Mutex<()>,
}

impl DefaultAdbServerStartup {
    pub fn new() -> Result<Self> {
        Self::with_process_runner(Arc::new(SystemProcessRunner))
    }

    pub fn with_process_runner(process_runner: Arc<dyn ProcessRunner>) -> Result<Self> {
        Ok(Self {
            controller: AdbServerController::with_process_runner(
                AdbServerConfiguration::default(),
                process_runner,
            )?,
            start_lock: Mutex::new(()),
        })
    }

    pub(crate) fn start_with_adb_path(
        &self,
        adb_path: PathBuf,
        port: u16,
        timeout: Duration,
    ) -> Result<u16> {
        let _guard = self.start_lock.lock().unwrap_or_else(|p| p.into_inner());
        // If another caller concurrently started the server while we waited for `start_lock`,
        // avoid killing and restarting a healthy server that is already listening on `port`.
        if self.controller.is_started() {
            let probe_timeout = timeout.min(Duration::from_millis(50));
            let addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), port);
            if !probe_timeout.is_zero() && TcpStream::connect_timeout(&addr, probe_timeout).is_ok()
            {
                return Ok(port);
            }
        }
        self.controller.update_config(AdbServerConfiguration {
            adb_path: Some(adb_path),
            server_port: Some(port),
            is_user_managed: false,
            is_unit_test: false,
            env_vars: BTreeMap::new(),
        })?;
        if self.controller.is_started() {
            self.controller.restart_with_timeout(Some(timeout))?;
        } else {
            self.controller.start_with_timeout(Some(timeout))?;
        }
        Ok(port)
    }
}

impl AdbServerStartup for DefaultAdbServerStartup {
    fn start(&self, port: u16, timeout: Duration) -> Result<u16> {
        let adb_path = find_adb_on_path()?;
        self.start_with_adb_path(adb_path, port, timeout)
    }
}

/// [`ChannelProvider`] that tries connecting to `default_port`, and if that fails with an I/O
/// error, calls [`AdbServerStartup::start`] and retries connecting on the returned port.
pub struct ChannelProviderWithServerStartup {
    default_port: u16,
    startup: Arc<dyn AdbServerStartup>,
}

impl ChannelProviderWithServerStartup {
    pub fn new(default_port: u16, startup: Arc<dyn AdbServerStartup>) -> Self {
        Self { default_port, startup }
    }
}

impl ChannelProvider for ChannelProviderWithServerStartup {
    fn create_channel(&self, timeout: Duration, cancel: &CancelHandle) -> Result<AdbChannel> {
        let deadline = crate::channel::checked_deadline(timeout);
        let initial_provider = LocalHostChannelProvider::fixed_port(self.default_port);
        match initial_provider.create_channel(timeout, cancel) {
            Ok(ch) => return Ok(ch),
            Err(AdbError::Io(_)) => {
                log::debug!(
                    "Could not connect to ADB server on port {}; starting server",
                    self.default_port
                );
            }
            Err(other) => return Err(other),
        }

        let remaining_budget = |context: &str| -> Result<Duration> {
            match deadline {
                Some(dl) => {
                    let rem = dl.saturating_duration_since(Instant::now());
                    if rem.is_zero() {
                        Err(AdbError::Timeout { context: context.to_string() })
                    } else {
                        Ok(rem)
                    }
                }
                None => Ok(Duration::MAX),
            }
        };

        let start_budget = remaining_budget("starting ADB server")?;
        let port = self.startup.start(self.default_port, start_budget)?;
        let connect_budget =
            remaining_budget(&format!("connecting to started ADB server on port {port}"))?;
        LocalHostChannelProvider::fixed_port(port).create_channel(connect_budget, cancel)
    }
}

#[cfg(test)]
mod tests {
    use std::fs;
    use std::net::{IpAddr, Ipv4Addr, TcpListener, TcpStream};
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::thread;

    use super::*;

    #[cfg(unix)]
    static SUBPROCESS_TEST_LOCK: Mutex<()> = Mutex::new(());

    type CommandLog = Arc<Mutex<Vec<(PathBuf, Vec<String>, BTreeMap<String, String>)>>>;

    struct FakeProcessRunner {
        log: CommandLog,
        delay: Duration,
        exit_code: i32,
        fail_on_call: Mutex<Option<usize>>,
        call_count: AtomicUsize,
        entered: (Mutex<usize>, Condvar),
        on_start_server: Option<Arc<dyn Fn(u16) + Send + Sync>>,
    }

    impl FakeProcessRunner {
        fn new() -> Self {
            Self {
                log: Arc::new(Mutex::new(Vec::new())),
                delay: Duration::ZERO,
                exit_code: 0,
                fail_on_call: Mutex::new(None),
                call_count: AtomicUsize::new(0),
                entered: (Mutex::new(0), Condvar::new()),
                on_start_server: None,
            }
        }

        fn wait_until_entered(&self, min_calls: usize) {
            let (lock, cv) = &self.entered;
            let mut count = lock.lock().unwrap();
            while *count < min_calls {
                count = cv.wait(count).unwrap();
            }
        }

        fn with_delay(mut self, delay: Duration) -> Self {
            self.delay = delay;
            self
        }

        fn with_exit_code(mut self, code: i32) -> Self {
            self.exit_code = code;
            self
        }

        fn fail_call(self, one_based_idx: usize) -> Self {
            *self.fail_on_call.lock().unwrap() = Some(one_based_idx);
            self
        }

        fn commands(&self) -> Vec<(PathBuf, Vec<String>, BTreeMap<String, String>)> {
            self.log.lock().unwrap().clone()
        }
    }

    impl ProcessRunner for FakeProcessRunner {
        fn run_process(
            &self,
            executable: &Path,
            args: &[String],
            env_vars: &BTreeMap<String, String>,
        ) -> Result<ProcessResult> {
            let idx = self.call_count.fetch_add(1, Ordering::SeqCst) + 1;
            self.log.lock().unwrap().push((
                executable.to_path_buf(),
                args.to_vec(),
                env_vars.clone(),
            ));
            {
                let (lock, cv) = &self.entered;
                *lock.lock().unwrap() = idx;
                cv.notify_all();
            }
            if !self.delay.is_zero() {
                thread::sleep(self.delay);
            }
            if *self.fail_on_call.lock().unwrap() == Some(idx) {
                return Err(AdbError::Io(io::Error::other("injected runner failure")));
            }
            if args.iter().any(|a| a == "start-server")
                && let Some(cb) = &self.on_start_server
            {
                let port = args
                    .windows(2)
                    .find(|w| w[0] == "-P")
                    .and_then(|w| w[1].parse::<u16>().ok())
                    .unwrap_or(DEFAULT_ADB_HOST_PORT);
                cb(port);
            }
            Ok(ProcessResult { stdout: vec![], stderr: vec![], exit_code: self.exit_code })
        }
    }

    fn managed_config(port: u16) -> AdbServerConfiguration {
        AdbServerConfiguration {
            adb_path: Some(PathBuf::from("/fake/adb")),
            server_port: Some(port),
            is_user_managed: false,
            is_unit_test: false,
            env_vars: BTreeMap::from([("ANDROID_HOME".to_string(), "/sdk".to_string())]),
        }
    }

    #[test]
    fn config_rejects_port_zero() {
        let cfg =
            AdbServerConfiguration { server_port: Some(0), ..AdbServerConfiguration::default() };
        assert!(matches!(AdbServerController::new(cfg), Err(AdbError::InvalidArgument(_))));
    }

    #[test]
    fn start_default_port_omits_p_flag() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl = AdbServerController::with_process_runner(
            managed_config(DEFAULT_ADB_HOST_PORT),
            runner.clone(),
        )
        .unwrap();
        assert!(!ctrl.is_started());
        ctrl.start().unwrap();
        assert!(ctrl.is_started());
        let cmds = runner.commands();
        assert_eq!(cmds.len(), 1);
        assert_eq!(cmds[0].1, vec!["start-server"]);
        assert_eq!(cmds[0].2.get("ANDROID_HOME").map(String::as_str), Some("/sdk"));
    }

    #[test]
    fn start_custom_port_passes_p_flag() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        ctrl.start().unwrap();
        assert_eq!(runner.commands()[0].1, vec!["-P", "5555", "start-server"]);
    }

    #[test]
    fn start_is_idempotent_when_already_started() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        ctrl.start().unwrap();
        ctrl.start().unwrap();
        assert_eq!(runner.commands().len(), 1);
    }

    #[test]
    fn stop_before_start_is_noop() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        ctrl.stop().unwrap();
        assert!(!ctrl.is_started());
        assert!(runner.commands().is_empty());
    }

    #[test]
    fn stop_after_start_runs_kill_server_and_is_idempotent() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        ctrl.start().unwrap();
        ctrl.stop().unwrap();
        ctrl.stop().unwrap();
        assert!(!ctrl.is_started());
        let cmds = runner.commands();
        assert_eq!(cmds.len(), 2);
        assert_eq!(cmds[1].1, vec!["-P", "5555", "kill-server"]);
    }

    #[test]
    fn stop_default_port_omits_p_flag() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl = AdbServerController::with_process_runner(
            managed_config(DEFAULT_ADB_HOST_PORT),
            runner.clone(),
        )
        .unwrap();
        ctrl.start().unwrap();
        ctrl.stop().unwrap();
        assert_eq!(runner.commands()[1].1, vec!["kill-server"]);
    }

    #[test]
    fn user_managed_skips_process_spawning_for_start_stop_restart() {
        let runner = Arc::new(FakeProcessRunner::new());
        let mut cfg = managed_config(5555);
        cfg.is_user_managed = true;
        cfg.adb_path = None;
        let ctrl = AdbServerController::with_process_runner(cfg, runner.clone()).unwrap();
        ctrl.start().unwrap();
        assert!(ctrl.is_started());
        ctrl.restart().unwrap();
        assert!(ctrl.is_started());
        ctrl.stop().unwrap();
        assert!(!ctrl.is_started());
        assert!(runner.commands().is_empty());
    }

    #[test]
    fn unit_test_mode_skips_process_spawning() {
        let runner = Arc::new(FakeProcessRunner::new());
        let mut cfg = managed_config(5555);
        cfg.is_unit_test = true;
        cfg.adb_path = None;
        let ctrl = AdbServerController::with_process_runner(cfg, runner.clone()).unwrap();
        ctrl.start().unwrap();
        ctrl.restart().unwrap();
        ctrl.stop().unwrap();
        assert!(runner.commands().is_empty());
    }

    #[test]
    fn missing_adb_path_errors_when_managed() {
        let runner = Arc::new(FakeProcessRunner::new());
        let mut cfg = managed_config(5555);
        cfg.adb_path = None;
        let ctrl = AdbServerController::with_process_runner(cfg, runner).unwrap();
        assert!(matches!(ctrl.start(), Err(AdbError::InvalidArgument(_))));
        assert!(!ctrl.is_started());
    }

    #[test]
    fn nonzero_exit_code_is_tolerated_with_warning() {
        let runner = Arc::new(FakeProcessRunner::new().with_exit_code(1));
        let ctrl = AdbServerController::with_process_runner(managed_config(5555), runner).unwrap();
        ctrl.start().unwrap();
        assert!(ctrl.is_started());
        ctrl.stop().unwrap();
        assert!(!ctrl.is_started());
    }

    #[test]
    fn failed_start_can_be_retried() {
        let runner = Arc::new(FakeProcessRunner::new().fail_call(1));
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        assert!(ctrl.start().is_err());
        assert!(!ctrl.is_started());
        ctrl.start().unwrap();
        assert!(ctrl.is_started());
        assert_eq!(runner.commands().len(), 2);
    }

    #[test]
    fn restart_in_initial_or_stopped_state_fails() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl = AdbServerController::with_process_runner(managed_config(5555), runner).unwrap();
        assert!(matches!(ctrl.restart(), Err(AdbError::Io(_))));
        ctrl.start().unwrap();
        ctrl.stop().unwrap();
        assert!(matches!(ctrl.restart(), Err(AdbError::Io(_))));
    }

    #[test]
    fn restart_runs_kill_then_start() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        ctrl.start().unwrap();
        ctrl.restart().unwrap();
        let cmds = runner.commands();
        assert_eq!(cmds.len(), 3);
        assert_eq!(cmds[0].1, vec!["-P", "5555", "start-server"]);
        assert_eq!(cmds[1].1, vec!["-P", "5555", "kill-server"]);
        assert_eq!(cmds[2].1, vec!["-P", "5555", "start-server"]);
    }

    #[test]
    fn concurrent_start_calls_coalesce_to_single_process() {
        let runner = Arc::new(FakeProcessRunner::new().with_delay(Duration::from_millis(80)));
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        let c1 = ctrl.clone();
        let c2 = ctrl.clone();
        let t1 = thread::spawn(move || c1.start());
        thread::sleep(Duration::from_millis(15));
        let t2 = thread::spawn(move || c2.start());
        t1.join().unwrap().unwrap();
        t2.join().unwrap().unwrap();
        assert_eq!(runner.commands().len(), 1);
    }

    #[test]
    fn concurrent_restart_calls_coalesce() {
        let runner = Arc::new(FakeProcessRunner::new().with_delay(Duration::from_millis(60)));
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        ctrl.start().unwrap();
        let c1 = ctrl.clone();
        let c2 = ctrl.clone();
        let t1 = thread::spawn(move || c1.restart());
        thread::sleep(Duration::from_millis(15));
        let t2 = thread::spawn(move || c2.restart());
        t1.join().unwrap().unwrap();
        t2.join().unwrap().unwrap();
        // 1 start + 1 kill + 1 start (coalesced)
        assert_eq!(runner.commands().len(), 3);
    }

    #[test]
    fn start_waits_until_config_port_is_supplied() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl = AdbServerController::with_process_runner(
            AdbServerConfiguration::default(),
            runner.clone(),
        )
        .unwrap();
        let c_start = ctrl.clone();
        let handle = thread::spawn(move || c_start.start());
        thread::sleep(Duration::from_millis(30));
        assert!(!ctrl.is_started());
        ctrl.update_config(managed_config(6000)).unwrap();
        handle.join().unwrap().unwrap();
        assert!(ctrl.is_started());
        assert_eq!(runner.commands()[0].1, vec!["-P", "6000", "start-server"]);
    }

    #[test]
    fn wait_is_started_unblocks_on_start_and_fails_on_stop_or_close() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl = AdbServerController::with_process_runner(managed_config(5555), runner).unwrap();
        let c_wait = ctrl.clone();
        let t = thread::spawn(move || {
            c_wait.wait_is_started(Duration::from_secs(2), &CancelHandle::new())
        });
        thread::sleep(Duration::from_millis(30));
        ctrl.start().unwrap();
        t.join().unwrap().unwrap();

        ctrl.stop().unwrap();
        assert!(matches!(
            ctrl.wait_is_started(Duration::from_millis(200), &CancelHandle::new()),
            Err(AdbError::Io(_))
        ));

        ctrl.close();
        assert!(matches!(
            ctrl.wait_is_started(Duration::from_millis(200), &CancelHandle::new()),
            Err(AdbError::ClosedSession)
        ));
        assert!(matches!(ctrl.start(), Err(AdbError::ClosedSession)));
        assert!(matches!(ctrl.stop(), Err(AdbError::ClosedSession)));
    }

    #[test]
    fn wait_is_started_respects_timeout_and_cancel() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl = AdbServerController::with_process_runner(managed_config(5555), runner).unwrap();

        assert!(matches!(
            ctrl.wait_is_started(Duration::from_millis(40), &CancelHandle::new()),
            Err(AdbError::Timeout { .. })
        ));

        let cancel = CancelHandle::new();
        let cancel_clone = cancel.clone();
        thread::spawn(move || {
            thread::sleep(Duration::from_millis(30));
            cancel_clone.cancel();
        });
        assert!(matches!(
            ctrl.wait_is_started(Duration::from_secs(2), &cancel),
            Err(AdbError::Cancelled)
        ));
    }

    #[test]
    fn channel_provider_connects_tracks_remote_addr_and_restarts_on_failure() {
        let listener =
            TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let live_port = listener.local_addr().unwrap().port();
        let _accept = thread::spawn(move || {
            for stream in listener.incoming().flatten() {
                drop(stream);
            }
        });

        // Pick an unused dead port first so initial connect fails and triggers restart.
        let dead_port = {
            let tmp =
                TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
            tmp.local_addr().unwrap().port()
        };

        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl =
            AdbServerController::with_process_runner(managed_config(dead_port), runner.clone())
                .unwrap();
        ctrl.start().unwrap();
        // Update desired config to live_port so restart() picks up the live server port.
        ctrl.update_config(managed_config(live_port)).unwrap();

        let provider = ctrl.channel_provider();
        let ch = provider.create_channel(Duration::from_secs(10), &CancelHandle::new()).unwrap();
        assert_eq!(ch.peer_addr().unwrap().port(), live_port);
        assert_eq!(ctrl.last_known_remote_address().unwrap().port(), live_port);
        // Should have run: initial start (dead_port), kill (live_port), start (live_port).
        assert_eq!(runner.commands().len(), 3);

        ctrl.stop().unwrap();
        assert_eq!(ctrl.last_known_remote_address(), None);
    }

    #[test]
    fn channel_provider_with_server_startup_starts_on_connect_failure() {
        struct FakeStartup {
            live_port: u16,
            calls: AtomicUsize,
        }
        impl AdbServerStartup for FakeStartup {
            fn start(&self, _port: u16, _timeout: Duration) -> Result<u16> {
                self.calls.fetch_add(1, Ordering::SeqCst);
                Ok(self.live_port)
            }
        }

        let listener =
            TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let live_port = listener.local_addr().unwrap().port();
        let _accept = thread::spawn(move || {
            for stream in listener.incoming().flatten() {
                drop(stream);
            }
        });

        // Case 1: server already listening on default_port -> startup is NOT called.
        let startup1 = Arc::new(FakeStartup { live_port, calls: AtomicUsize::new(0) });
        let p1 = ChannelProviderWithServerStartup::new(live_port, startup1.clone());
        let ch1 = p1.create_channel(Duration::from_secs(2), &CancelHandle::new()).unwrap();
        assert_eq!(ch1.peer_addr().unwrap().port(), live_port);
        assert_eq!(startup1.calls.load(Ordering::SeqCst), 0);

        // Case 2: dead default_port -> startup IS called and connects to returned port.
        let dead_port = {
            let tmp =
                TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
            tmp.local_addr().unwrap().port()
        };
        let startup2 = Arc::new(FakeStartup { live_port, calls: AtomicUsize::new(0) });
        let p2 = ChannelProviderWithServerStartup::new(dead_port, startup2.clone());
        let ch2 = p2.create_channel(Duration::from_secs(10), &CancelHandle::new()).unwrap();
        assert_eq!(ch2.peer_addr().unwrap().port(), live_port);
        assert_eq!(startup2.calls.load(Ordering::SeqCst), 1);
    }

    #[test]
    fn find_adb_on_path_unix_and_windows_semantics() {
        let dir = std::env::temp_dir().join(format!("adblib-find-adb-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let adb_file = dir.join("adb");
        let adb_exe = dir.join("adb.exe");
        fs::write(&adb_file, b"").unwrap();
        fs::write(&adb_exe, b"").unwrap();

        // Missing PATH
        assert!(find_adb_on_path_with(false, None).is_err());

        // Unix PATH with empty segments
        let unix_path = format!("::{}::", dir.display());
        assert_eq!(find_adb_on_path_with(false, Some(&unix_path)).unwrap(), adb_file);

        // Windows PATH with quotes and whitespace
        let win_path = format!("; \" {} \" ;", dir.display());
        assert_eq!(find_adb_on_path_with(true, Some(&win_path)).unwrap(), adb_exe);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn system_process_runner_rejects_relative_path() {
        let res = SystemProcessRunner.run_process(Path::new("relative/adb"), &[], &BTreeMap::new());
        assert!(matches!(res, Err(AdbError::InvalidArgument(_))));
    }

    #[cfg(unix)]
    #[test]
    fn system_process_runner_executes_fake_adb_subprocess() {
        use std::os::unix::fs::PermissionsExt;

        let _guard = SUBPROCESS_TEST_LOCK.lock().unwrap_or_else(|p| p.into_inner());
        let dir =
            std::env::temp_dir().join(format!("adblib-fake-adb-script-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let script_path = dir.join("adb");
        let marker_path = dir.join("invoked.txt");
        let script = format!(
            "#!/bin/sh\necho \"$*:$CUSTOM_ENV\" >> \"{}\"\necho \"daemon started\"\nexit 0\n",
            marker_path.display()
        );
        fs::write(&script_path, script).unwrap();
        let mut perms = fs::metadata(&script_path).unwrap().permissions();
        perms.set_mode(0o755);
        fs::set_permissions(&script_path, perms).unwrap();

        let mut env_vars = BTreeMap::new();
        env_vars.insert("CUSTOM_ENV".to_string(), "ok42".to_string());
        let cfg = AdbServerConfiguration {
            adb_path: Some(script_path.clone()),
            server_port: Some(5099),
            is_user_managed: false,
            is_unit_test: false,
            env_vars,
        };

        let ctrl = AdbServerController::new(cfg).unwrap();
        ctrl.start().unwrap();
        ctrl.stop().unwrap();

        let recorded = fs::read_to_string(&marker_path).unwrap();
        let lines: Vec<&str> = recorded.lines().collect();
        assert_eq!(lines, vec!["-P 5099 start-server:ok42", "-P 5099 kill-server:ok42"]);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn start_interrupted_by_stop_fails_start_and_completes_stop() {
        let runner = Arc::new(FakeProcessRunner::new().with_delay(Duration::from_millis(120)));
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        let c1 = ctrl.clone();
        let start_thread = thread::spawn(move || c1.start());
        runner.wait_until_entered(1);
        ctrl.stop().unwrap();
        assert!(!ctrl.is_started());
        let start_res = start_thread.join().unwrap();
        assert!(matches!(start_res, Err(AdbError::Io(_))));
    }

    #[test]
    fn stop_interrupted_by_start_fails_stop_and_completes_start() {
        let runner = Arc::new(FakeProcessRunner::new().with_delay(Duration::from_millis(120)));
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        ctrl.start().unwrap();
        let c1 = ctrl.clone();
        let stop_thread = thread::spawn(move || c1.stop());
        runner.wait_until_entered(2);
        ctrl.start().unwrap();
        assert!(ctrl.is_started());
        let stop_res = stop_thread.join().unwrap();
        assert!(matches!(stop_res, Err(AdbError::Io(_))));
    }

    #[test]
    fn restart_interrupted_by_stop_fails_restart() {
        let runner = Arc::new(FakeProcessRunner::new().with_delay(Duration::from_millis(120)));
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        ctrl.start().unwrap();
        let c1 = ctrl.clone();
        let restart_thread = thread::spawn(move || c1.restart());
        runner.wait_until_entered(2);
        ctrl.stop().unwrap();
        assert!(!ctrl.is_started());
        assert!(matches!(restart_thread.join().unwrap(), Err(AdbError::Io(_))));
    }

    #[test]
    fn restart_after_failed_start_retries_start() {
        let runner = Arc::new(FakeProcessRunner::new().fail_call(1));
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        assert!(ctrl.start().is_err());
        ctrl.restart().unwrap();
        assert!(ctrl.is_started());
        let cmds = runner.commands();
        assert_eq!(cmds.len(), 2);
        assert_eq!(cmds[1].1, vec!["-P", "5555", "start-server"]);
    }

    #[test]
    fn stop_fails_without_adb_path_and_can_be_retried() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        ctrl.start().unwrap();
        let mut no_path = managed_config(5555);
        no_path.adb_path = None;
        ctrl.update_config(no_path).unwrap();
        assert!(matches!(ctrl.stop(), Err(AdbError::InvalidArgument(_))));

        ctrl.update_config(managed_config(5555)).unwrap();
        ctrl.stop().unwrap();
        assert!(!ctrl.is_started());
    }

    #[test]
    fn restart_fails_without_adb_path_when_managed() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl = AdbServerController::with_process_runner(managed_config(5555), runner).unwrap();
        ctrl.start().unwrap();
        let mut no_path = managed_config(5555);
        no_path.adb_path = None;
        ctrl.update_config(no_path).unwrap();
        assert!(matches!(ctrl.restart(), Err(AdbError::InvalidArgument(_))));
    }

    #[test]
    fn restart_aborts_if_kill_server_fails() {
        let runner = Arc::new(FakeProcessRunner::new().fail_call(2));
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        ctrl.start().unwrap();
        assert!(ctrl.restart().is_err());
        // Call 1 = start-server, Call 2 = kill-server (failed); start-server should not run.
        assert_eq!(runner.commands().len(), 2);
    }

    #[test]
    fn restart_propagates_start_server_failure() {
        let runner = Arc::new(FakeProcessRunner::new().fail_call(3));
        let ctrl =
            AdbServerController::with_process_runner(managed_config(5555), runner.clone()).unwrap();
        ctrl.start().unwrap();
        assert!(ctrl.restart().is_err());
        assert_eq!(runner.commands().len(), 3);
    }

    #[test]
    fn channel_provider_fails_fast_when_stopped() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl = AdbServerController::with_process_runner(managed_config(5555), runner).unwrap();
        ctrl.start().unwrap();
        ctrl.stop().unwrap();

        let started_at = Instant::now();
        let res =
            ctrl.channel_provider().create_channel(Duration::from_secs(5), &CancelHandle::new());
        assert!(matches!(res, Err(AdbError::Io(_))));
        assert!(started_at.elapsed() < Duration::from_secs(1));
    }

    #[test]
    fn channel_provider_waits_for_initial_start_then_connects() {
        let listener =
            TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let live_port = listener.local_addr().unwrap().port();
        let _accept = thread::spawn(move || {
            for stream in listener.incoming().flatten() {
                drop(stream);
            }
        });

        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl =
            AdbServerController::with_process_runner(managed_config(live_port), runner).unwrap();
        let provider = ctrl.channel_provider();
        let t = thread::spawn(move || {
            provider.create_channel(Duration::from_secs(2), &CancelHandle::new())
        });
        thread::sleep(Duration::from_millis(30));
        ctrl.start().unwrap();
        let ch = t.join().unwrap().unwrap();
        assert_eq!(ch.peer_addr().unwrap().port(), live_port);
    }

    #[test]
    fn channel_provider_user_managed_updates_port_without_spawning_adb() {
        let listener =
            TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let live_port = listener.local_addr().unwrap().port();
        let _accept = thread::spawn(move || {
            for stream in listener.incoming().flatten() {
                drop(stream);
            }
        });

        let dead_port = {
            let tmp =
                TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
            tmp.local_addr().unwrap().port()
        };

        let runner = Arc::new(FakeProcessRunner::new());
        let mut cfg = managed_config(dead_port);
        cfg.is_user_managed = true;
        let ctrl = AdbServerController::with_process_runner(cfg, runner.clone()).unwrap();
        ctrl.start().unwrap();

        let mut updated = managed_config(live_port);
        updated.is_user_managed = true;
        ctrl.update_config(updated).unwrap();

        let ch = ctrl
            .channel_provider()
            .create_channel(Duration::from_secs(10), &CancelHandle::new())
            .unwrap();
        assert_eq!(ch.peer_addr().unwrap().port(), live_port);
        assert!(runner.commands().is_empty());
    }

    #[test]
    fn channel_provider_wraps_restart_failure() {
        let dead_port = {
            let tmp =
                TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
            tmp.local_addr().unwrap().port()
        };
        let runner = Arc::new(FakeProcessRunner::new().fail_call(2));
        let ctrl =
            AdbServerController::with_process_runner(managed_config(dead_port), runner).unwrap();
        ctrl.start().unwrap();
        let err = ctrl
            .channel_provider()
            .create_channel(Duration::from_secs(10), &CancelHandle::new())
            .unwrap_err();
        assert!(matches!(err, AdbError::Io(_)));
        assert!(err.to_string().contains("failed to restart"));
    }

    #[test]
    fn channel_provider_with_server_startup_propagates_startup_error() {
        struct FailingStartup;
        impl AdbServerStartup for FailingStartup {
            fn start(&self, _port: u16, _timeout: Duration) -> Result<u16> {
                Err(AdbError::Io(io::Error::other("adb missing")))
            }
        }
        let dead_port = {
            let tmp =
                TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
            tmp.local_addr().unwrap().port()
        };
        let provider = ChannelProviderWithServerStartup::new(dead_port, Arc::new(FailingStartup));
        let err =
            provider.create_channel(Duration::from_secs(10), &CancelHandle::new()).unwrap_err();
        assert!(err.to_string().contains("adb missing"));
    }

    #[test]
    fn update_config_rejects_port_zero() {
        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl = AdbServerController::with_process_runner(managed_config(5555), runner).unwrap();
        let bad =
            AdbServerConfiguration { server_port: Some(0), ..AdbServerConfiguration::default() };
        assert!(matches!(ctrl.update_config(bad), Err(AdbError::InvalidArgument(_))));
    }

    #[cfg(unix)]
    #[test]
    fn system_process_runner_captures_stdout_stderr_and_exit_code() {
        use std::os::unix::fs::PermissionsExt;

        let _guard = SUBPROCESS_TEST_LOCK.lock().unwrap_or_else(|p| p.into_inner());
        let dir =
            std::env::temp_dir().join(format!("adblib-runner-output-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let script = dir.join("emit.sh");
        fs::write(&script, "#!/bin/sh\necho out1\necho out2\necho err1 >&2\nexit 7\n").unwrap();
        let mut perms = fs::metadata(&script).unwrap().permissions();
        perms.set_mode(0o755);
        fs::set_permissions(&script, perms).unwrap();

        let res = SystemProcessRunner.run_process(&script, &[], &BTreeMap::new()).unwrap();
        assert_eq!(res.exit_code, 7);
        assert_eq!(res.stdout, vec!["out1", "out2"]);
        assert_eq!(res.stderr, vec!["err1"]);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn transition_error_preserves_io_error_kind_without_double_prefix() {
        let orig = AdbError::Io(io::Error::new(io::ErrorKind::NotFound, "adb binary missing"));
        let round_trip = TransitionError::from_adb_error(&orig).to_adb_error();
        match &round_trip {
            AdbError::Io(err) => {
                assert_eq!(err.kind(), io::ErrorKind::NotFound);
                assert_eq!(err.to_string(), "adb binary missing");
            }
            other => panic!("expected AdbError::Io, got {other:?}"),
        }
        let formatted = round_trip.to_string();
        assert!(
            !formatted.contains("ADB I/O error: ADB I/O error:"),
            "double-prefixed error message: {formatted}"
        );
    }

    #[test]
    fn wait_is_started_succeeds_during_starting_when_already_started() {
        let gate = Arc::new((Mutex::new(false), Condvar::new()));
        let gate_for_runner = Arc::clone(&gate);
        struct GatedRunner {
            calls: AtomicUsize,
            gate: Arc<(Mutex<bool>, Condvar)>,
        }
        impl ProcessRunner for GatedRunner {
            fn run_process(
                &self,
                _executable: &Path,
                _args: &[String],
                _env_vars: &BTreeMap<String, String>,
            ) -> Result<ProcessResult> {
                let idx = self.calls.fetch_add(1, Ordering::SeqCst) + 1;
                match idx {
                    1 => Ok(ProcessResult { exit_code: 0, stdout: vec![], stderr: vec![] }),
                    2 => Err(AdbError::Io(io::Error::other("simulated stop failure"))),
                    _ => {
                        let (lock, cv) = &*self.gate;
                        let mut open = lock.lock().unwrap();
                        while !*open {
                            open = cv.wait(open).unwrap();
                        }
                        Ok(ProcessResult { exit_code: 0, stdout: vec![], stderr: vec![] })
                    }
                }
            }
        }

        let runner = Arc::new(GatedRunner { calls: AtomicUsize::new(0), gate: gate_for_runner });
        let ctrl = AdbServerController::with_process_runner(managed_config(5555), runner).unwrap();

        // 1) Initial start succeeds -> is_started == true.
        ctrl.start().unwrap();
        assert!(ctrl.is_started());

        // 2) Stop fails -> phase == Stopping, is_started remains true.
        assert!(ctrl.stop().is_err());
        assert!(ctrl.is_started());

        // 3) Re-start blocks in Phase::Starting with is_started == true.
        let ctrl_bg = ctrl.clone();
        let start_thread = std::thread::spawn(move || ctrl_bg.start());

        // Wait until the controller enters Phase::Starting.
        let deadline = Instant::now() + Duration::from_secs(2);
        loop {
            let phase = ctrl.inner.state.lock().unwrap().phase;
            if phase == Phase::Starting {
                break;
            }
            assert!(Instant::now() < deadline, "timed out waiting for Phase::Starting");
            std::thread::sleep(Duration::from_millis(5));
        }

        // wait_is_started must return Ok(()) immediately without waiting for blocked start().
        ctrl.wait_is_started(Duration::from_millis(200), &CancelHandle::new()).unwrap();

        {
            let (lock, cv) = &*gate;
            *lock.lock().unwrap() = true;
            cv.notify_all();
        }
        start_thread.join().unwrap().unwrap();
    }

    #[test]
    fn channel_provider_accepts_duration_max_without_overflow() {
        let listener =
            TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let port = listener.local_addr().unwrap().port();
        let accept_thread = std::thread::spawn(move || listener.accept().unwrap().0);

        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl = AdbServerController::with_process_runner(managed_config(port), runner).unwrap();
        ctrl.start().unwrap();

        let _ch =
            ctrl.channel_provider().create_channel(Duration::MAX, &CancelHandle::new()).unwrap();
        let _peer = accept_thread.join().unwrap();
    }

    #[test]
    fn record_connected_channel_ignores_stale_address_when_stopped_or_closed() {
        let listener =
            TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let port = listener.local_addr().unwrap().port();
        let accept_thread = std::thread::spawn(move || {
            let s1 = listener.accept().unwrap().0;
            let s2 = listener.accept().unwrap().0;
            (s1, s2)
        });

        let runner = Arc::new(FakeProcessRunner::new());
        let ctrl = AdbServerController::with_process_runner(managed_config(port), runner).unwrap();
        ctrl.start().unwrap();
        ctrl.stop().unwrap();
        assert_eq!(ctrl.last_known_remote_address(), None);

        let provider = ControllerChannelProvider { controller: ctrl.clone() };
        let stream1 = TcpStream::connect(("127.0.0.1", port)).unwrap();
        let ch1 = AdbChannel::from_stream(stream1, None, CancelHandle::new()).unwrap();
        assert!(provider.record_connected_channel(ch1).is_ok());
        assert_eq!(ctrl.last_known_remote_address(), None);

        ctrl.close();
        let stream2 = TcpStream::connect(("127.0.0.1", port)).unwrap();
        let ch2 = AdbChannel::from_stream(stream2, None, CancelHandle::new()).unwrap();
        assert!(matches!(provider.record_connected_channel(ch2), Err(AdbError::ClosedSession)));
        assert_eq!(ctrl.last_known_remote_address(), None);

        let _peers = accept_thread.join().unwrap();
    }

    #[test]
    fn wait_for_config_timeout_does_not_fail_coalesced_caller() {
        let runner = Arc::new(FakeProcessRunner::new());
        let no_port_cfg = AdbServerConfiguration {
            adb_path: Some(PathBuf::from("/fake/adb")),
            server_port: None,
            is_user_managed: false,
            is_unit_test: false,
            env_vars: BTreeMap::new(),
        };
        let ctrl = AdbServerController::with_process_runner(no_port_cfg, runner).unwrap();

        let ctrl_short = ctrl.clone();
        let short_t = std::thread::spawn(move || {
            ctrl_short.start_with_timeout(Some(Duration::from_millis(60)))
        });

        // Wait until short_t has entered Phase::Starting.
        let wait_dl = Instant::now() + Duration::from_secs(2);
        while ctrl.inner.state.lock().unwrap().phase != Phase::Starting {
            assert!(Instant::now() < wait_dl);
            std::thread::sleep(Duration::from_millis(5));
        }

        // Launch coalesced caller with unbounded timeout.
        let ctrl_long = ctrl.clone();
        let long_t = std::thread::spawn(move || ctrl_long.start());

        // Short caller must time out.
        assert!(matches!(short_t.join().unwrap(), Err(AdbError::Timeout { .. })));

        // Supplying server_port afterwards must let the coalesced long caller succeed.
        ctrl.update_config(managed_config(5555)).unwrap();
        long_t.join().unwrap().unwrap();
        assert!(ctrl.is_started());
    }

    #[test]
    fn channel_provider_with_server_startup_accepts_duration_max() {
        let listener =
            TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let live_port = listener.local_addr().unwrap().port();
        let accept_thread = std::thread::spawn(move || listener.accept().unwrap().0);

        struct LiveStartup(u16);
        impl AdbServerStartup for LiveStartup {
            fn start(&self, _port: u16, _timeout: Duration) -> Result<u16> {
                Ok(self.0)
            }
        }

        let dead_port = {
            let tmp =
                TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
            tmp.local_addr().unwrap().port()
        };
        let provider =
            ChannelProviderWithServerStartup::new(dead_port, Arc::new(LiveStartup(live_port)));
        let _ch = provider.create_channel(Duration::MAX, &CancelHandle::new()).unwrap();
        let _peer = accept_thread.join().unwrap();
    }

    #[test]
    fn default_adb_server_startup_restarts_when_already_started() {
        let dead_port = {
            let tmp =
                TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
            tmp.local_addr().unwrap().port()
        };
        let runner = Arc::new(FakeProcessRunner::new());
        let startup = DefaultAdbServerStartup::with_process_runner(runner.clone()).unwrap();

        let p1 = startup
            .start_with_adb_path(PathBuf::from("/fake/adb"), dead_port, Duration::from_secs(5))
            .unwrap();
        assert_eq!(p1, dead_port);
        assert!(startup.controller.is_started());

        // A second start() call (e.g. after an external `adb kill-server`) must restart
        // rather than returning early as a no-op.
        let p2 = startup
            .start_with_adb_path(PathBuf::from("/fake/adb"), dead_port, Duration::from_secs(5))
            .unwrap();
        assert_eq!(p2, dead_port);

        let cmds = runner.commands();
        let start_count =
            cmds.iter().filter(|(_, args, _)| args.iter().any(|a| a == "start-server")).count();
        assert_eq!(start_count, 2, "Expected start-server twice, got commands: {cmds:?}");
    }
}
