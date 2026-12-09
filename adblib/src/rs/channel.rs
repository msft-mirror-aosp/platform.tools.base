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

//! Synchronous TCP channel transport, deadline tracking, cancellation handles, and server sockets.

use std::io::{self, Read, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, Shutdown, SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex, Weak};
use std::time::{Duration, Instant};

/// Computes `Instant::now() + timeout` without panicking on overflow (returning `None` for
/// unbounded durations such as `Duration::MAX`).
pub(crate) fn checked_deadline(timeout: Duration) -> Option<Instant> {
    Instant::now().checked_add(timeout)
}

use crate::error::{AdbError, Result};
use crate::protocol::{FAIL, OKAY, encode_service_request, format_byte_dump, parse_hex_length};
use crate::types::DeviceSelector;

/// Thread-safe cooperative cancellation handle for blocking [`AdbChannel`] operations.
///
/// Calling [`CancelHandle::cancel`] sets the cancellation flag *before* calling
/// `TcpStream::shutdown(Shutdown::Both)` on all attached sockets so that blocked reads/writes
/// normalize EOF/reset errors to [`AdbError::Cancelled`] consistently on Linux, macOS, and Windows.
#[derive(Clone, Default)]
pub struct CancelHandle {
    state: Arc<CancelState>,
}

type WakerFn = Box<dyn Fn() + Send + Sync>;

/// RAII guard returned by [`CancelHandle::attach_waker`] that unregisters the waker on drop.
pub struct CancelWakerGuard {
    state: Weak<CancelState>,
    id: u64,
}

impl Drop for CancelWakerGuard {
    fn drop(&mut self) {
        if let Some(state) = self.state.upgrade() {
            let mut wakers = state.wakers.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            wakers.retain(|(id, _)| *id != self.id);
        }
    }
}

#[derive(Default)]
struct CancelState {
    cancelled: AtomicBool,
    next_waker_id: AtomicU64,
    streams: Mutex<Vec<Weak<TcpStream>>>,
    wakers: Mutex<Vec<(u64, WakerFn)>>,
}

impl std::fmt::Debug for CancelHandle {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("CancelHandle").field("cancelled", &self.is_cancelled()).finish()
    }
}

impl CancelHandle {
    /// Creates an uncancelled handle.
    pub fn new() -> Self {
        Self::default()
    }

    /// Returns true if [`Self::cancel`] has been called.
    pub fn is_cancelled(&self) -> bool {
        self.state.cancelled.load(Ordering::SeqCst)
    }

    /// Cancels all operations associated with this handle and shuts down any attached sockets.
    pub fn cancel(&self) {
        self.state.cancelled.store(true, Ordering::SeqCst);
        let streams: Vec<Weak<TcpStream>> = {
            let mut guard =
                self.state.streams.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            guard.drain(..).collect()
        };
        for weak in streams {
            if let Some(stream) = weak.upgrade() {
                let _ = stream.shutdown(Shutdown::Both);
            }
        }
        let wakers: Vec<WakerFn> = {
            let mut guard =
                self.state.wakers.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            guard.drain(..).map(|(_, f)| f).collect()
        };
        for waker in wakers {
            waker();
        }
    }

    /// Registers a socket with this handle. If already cancelled, immediately shuts down `stream`
    /// and returns [`AdbError::Cancelled`].
    pub(crate) fn attach_stream(&self, stream: &Arc<TcpStream>) -> Result<()> {
        let mut streams =
            self.state.streams.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        if self.is_cancelled() {
            let _ = stream.shutdown(Shutdown::Both);
            return Err(AdbError::Cancelled);
        }
        streams.retain(|w| w.strong_count() > 0);
        streams.push(Arc::downgrade(stream));
        Ok(())
    }

    /// Registers a wakeup closure invoked when [`Self::cancel`] is called (or immediately if
    /// already cancelled). Dropping the returned [`CancelWakerGuard`] unregisters the waker.
    pub fn attach_waker(&self, waker: impl Fn() + Send + Sync + 'static) -> CancelWakerGuard {
        let id = self.state.next_waker_id.fetch_add(1, Ordering::Relaxed);
        let mut wakers = self.state.wakers.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        if self.is_cancelled() {
            drop(wakers);
            waker();
            return CancelWakerGuard { state: Weak::new(), id };
        }
        wakers.push((id, Box::new(waker)));
        CancelWakerGuard { state: Arc::downgrade(&self.state), id }
    }

    /// Sleeps up to `duration`, waking immediately if [`Self::cancel`] is triggered.
    /// Returns `true` if the full duration elapsed, or `false` if cancelled.
    pub fn sleep_interruptible(&self, duration: Duration) -> bool {
        if self.is_cancelled() {
            return false;
        }
        if duration.is_zero() {
            return true;
        }
        let pair = Arc::new((Mutex::new(()), Condvar::new()));
        let pair_for_waker = Arc::clone(&pair);
        let _waker_guard = self.attach_waker(move || {
            let _g = pair_for_waker.0.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            pair_for_waker.1.notify_all();
        });

        let deadline = checked_deadline(duration);
        let mut guard = pair.0.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        loop {
            if self.is_cancelled() {
                return false;
            }
            match deadline {
                Some(dl) => {
                    let remaining = dl.saturating_duration_since(Instant::now());
                    if remaining.is_zero() {
                        return true;
                    }
                    let (new_guard, _) = pair
                        .1
                        .wait_timeout(guard, remaining)
                        .unwrap_or_else(|poisoned| poisoned.into_inner());
                    guard = new_guard;
                }
                None => {
                    guard = pair.1.wait(guard).unwrap_or_else(|poisoned| poisoned.into_inner());
                }
            }
        }
    }
}

/// Provider that opens new TCP connections to an ADB server.
pub trait ChannelProvider: Send + Sync {
    /// Opens a connected [`AdbChannel`] bounded by `timeout` and cancellable via `cancel`.
    fn create_channel(&self, timeout: Duration, cancel: &CancelHandle) -> Result<AdbChannel>;
}

/// Connects to an ADB server listening on `localhost` (`127.0.0.1`, falling back to `[::1]`)
/// using a lazily supplied port number.
pub struct LocalHostChannelProvider {
    port_supplier: Box<dyn Fn() -> u16 + Send + Sync>,
}

impl LocalHostChannelProvider {
    /// Creates a provider targeting a fixed localhost TCP port.
    pub fn fixed_port(port: u16) -> Self {
        Self::with_port_supplier(move || port)
    }

    /// Creates a provider that resolves the target localhost port dynamically on each connect.
    pub fn with_port_supplier<F>(port_supplier: F) -> Self
    where
        F: Fn() -> u16 + Send + Sync + 'static,
    {
        Self { port_supplier: Box::new(port_supplier) }
    }
}

impl ChannelProvider for LocalHostChannelProvider {
    fn create_channel(&self, timeout: Duration, cancel: &CancelHandle) -> Result<AdbChannel> {
        if cancel.is_cancelled() {
            return Err(AdbError::Cancelled);
        }
        if timeout.is_zero() {
            return Err(AdbError::Timeout {
                context: "connect timeout elapsed before connecting".to_string(),
            });
        }
        let deadline = checked_deadline(timeout);
        let port = (self.port_supplier)();
        let addresses = [
            SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), port),
            SocketAddr::new(IpAddr::V6(Ipv6Addr::LOCALHOST), port),
        ];

        let mut last_err: Option<io::Error> = None;
        for addr in addresses {
            if cancel.is_cancelled() {
                return Err(AdbError::Cancelled);
            }
            let connect_res = match deadline {
                Some(dl) => {
                    let remaining = dl.saturating_duration_since(Instant::now());
                    if remaining.is_zero() {
                        if let Some(err) = last_err
                            && !matches!(
                                err.kind(),
                                io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock
                            )
                        {
                            return Err(AdbError::Io(io::Error::new(
                                err.kind(),
                                format!(
                                    "Cannot connect to an active ADB server on localhost:{port}: {err}"
                                ),
                            )));
                        }
                        return Err(AdbError::Timeout {
                            context: format!("connecting to ADB server at {addr}"),
                        });
                    }
                    TcpStream::connect_timeout(&addr, remaining)
                }
                None => TcpStream::connect(addr),
            };
            match connect_res {
                Ok(stream) => {
                    let _ = stream.set_nodelay(true);
                    return AdbChannel::from_stream(stream, deadline, cancel.clone());
                }
                Err(err) => {
                    if matches!(err.kind(), io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock) {
                        return Err(AdbError::Timeout {
                            context: format!("connecting to ADB server at {addr}"),
                        });
                    }
                    log::debug!("Failed to connect to ADB server at {addr}: {err}");
                    last_err = Some(err);
                }
            }
        }

        if cancel.is_cancelled() {
            return Err(AdbError::Cancelled);
        }
        if let Some(err) = last_err {
            if matches!(err.kind(), io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock) {
                return Err(AdbError::Timeout {
                    context: format!("connecting to ADB server on localhost:{port}"),
                });
            }
            return Err(AdbError::Io(io::Error::new(
                err.kind(),
                format!("Cannot connect to an active ADB server on localhost:{port}: {err}"),
            )));
        }
        if let Some(dl) = deadline
            && Instant::now() >= dl
        {
            return Err(AdbError::Timeout {
                context: format!("connecting to ADB server on localhost:{port}"),
            });
        }
        Err(AdbError::Io(io::Error::new(
            io::ErrorKind::ConnectionRefused,
            format!("Cannot connect to an active ADB server on localhost:{port}"),
        )))
    }
}

/// Blocking TCP channel wrapping [`TcpStream`] with optional deadline tracking and cancellation.
pub struct AdbChannel {
    stream: Arc<TcpStream>,
    deadline: Option<Instant>,
    cancel_handle: CancelHandle,
    cancel_guards: Arc<Mutex<Vec<CancelWakerGuard>>>,
}

impl std::fmt::Debug for AdbChannel {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("AdbChannel")
            .field("peer_addr", &self.stream.peer_addr().ok())
            .field("deadline", &self.deadline)
            .field("cancelled", &self.cancel_handle.is_cancelled())
            .finish()
    }
}

impl AdbChannel {
    /// Wraps an already-connected [`TcpStream`], attaching it to `cancel_handle`.
    pub fn from_stream(
        stream: TcpStream,
        deadline: Option<Instant>,
        cancel_handle: CancelHandle,
    ) -> Result<Self> {
        let stream = Arc::new(stream);
        cancel_handle.attach_stream(&stream)?;
        Ok(Self {
            stream,
            deadline,
            cancel_handle,
            cancel_guards: Arc::new(Mutex::new(Vec::new())),
        })
    }

    pub(crate) fn attach_cancel_guard(&self, guard: CancelWakerGuard) {
        self.cancel_guards.lock().unwrap_or_else(|p| p.into_inner()).push(guard);
    }

    /// Returns the current deadline (if any).
    pub fn deadline(&self) -> Option<Instant> {
        self.deadline
    }

    /// Sets or clears the I/O deadline for subsequent reads and writes.
    pub fn set_deadline(&mut self, deadline: Option<Instant>) {
        self.deadline = deadline;
    }

    /// Returns a clone of this channel's [`CancelHandle`].
    pub fn cancel_handle(&self) -> CancelHandle {
        self.cancel_handle.clone()
    }

    /// Returns the remote socket address of this channel, if available.
    pub fn peer_addr(&self) -> Option<SocketAddr> {
        self.stream.peer_addr().ok()
    }

    /// Clones the underlying socket handle, sharing the same [`CancelHandle`].
    pub fn try_clone(&self) -> Result<Self> {
        Ok(Self {
            stream: Arc::clone(&self.stream),
            deadline: self.deadline,
            cancel_handle: self.cancel_handle.clone(),
            cancel_guards: Arc::clone(&self.cancel_guards),
        })
    }

    /// Splits this channel into two handles sharing the underlying socket for full-duplex I/O.
    pub fn split(&self) -> Result<(Self, Self)> {
        Ok((self.try_clone()?, self.try_clone()?))
    }

    /// Half-closes the write side of the TCP connection (`SHUT_WR`).
    pub fn shutdown_write(&self) -> Result<()> {
        self.stream.shutdown(Shutdown::Write)?;
        Ok(())
    }

    /// Shuts down both directions of the TCP connection.
    pub fn shutdown_both(&self) -> Result<()> {
        self.stream.shutdown(Shutdown::Both)?;
        Ok(())
    }

    fn map_timeout_err(&self, err: io::Error) -> AdbError {
        if self.cancel_handle.is_cancelled() { AdbError::Cancelled } else { AdbError::Io(err) }
    }

    fn apply_read_timeout(&self, context: &str) -> Result<()> {
        if self.cancel_handle.is_cancelled() {
            return Err(AdbError::Cancelled);
        }
        #[cfg(windows)]
        const WINDOWS_CANCEL_POLL_INTERVAL: Duration = Duration::from_millis(50);

        match self.deadline {
            Some(dl) => {
                let remaining = dl.saturating_duration_since(Instant::now());
                if remaining.is_zero() {
                    return Err(AdbError::Timeout { context: context.to_string() });
                }
                #[cfg(windows)]
                let timeout = remaining.min(WINDOWS_CANCEL_POLL_INTERVAL);
                #[cfg(not(windows))]
                let timeout = remaining;
                self.stream.set_read_timeout(Some(timeout)).map_err(|e| self.map_timeout_err(e))?;
            }
            None => {
                // On Windows, `TcpStream::shutdown` does not unblock a thread already stuck in
                // Winsock `recv()` with an infinite timeout. Poll in short slices so
                // `CancelHandle::cancel()` always unblocks streaming reads promptly.
                #[cfg(windows)]
                let timeout = Some(WINDOWS_CANCEL_POLL_INTERVAL);
                #[cfg(not(windows))]
                let timeout = None;
                self.stream.set_read_timeout(timeout).map_err(|e| self.map_timeout_err(e))?;
            }
        }
        Ok(())
    }

    fn apply_write_timeout(&self, context: &str) -> Result<()> {
        if self.cancel_handle.is_cancelled() {
            return Err(AdbError::Cancelled);
        }
        #[cfg(windows)]
        const WINDOWS_CANCEL_POLL_INTERVAL: Duration = Duration::from_millis(50);

        match self.deadline {
            Some(dl) => {
                let remaining = dl.saturating_duration_since(Instant::now());
                if remaining.is_zero() {
                    return Err(AdbError::Timeout { context: context.to_string() });
                }
                #[cfg(windows)]
                let timeout = remaining.min(WINDOWS_CANCEL_POLL_INTERVAL);
                #[cfg(not(windows))]
                let timeout = remaining;
                self.stream
                    .set_write_timeout(Some(timeout))
                    .map_err(|e| self.map_timeout_err(e))?;
            }
            None => {
                #[cfg(windows)]
                let timeout = Some(WINDOWS_CANCEL_POLL_INTERVAL);
                #[cfg(not(windows))]
                let timeout = None;
                self.stream.set_write_timeout(timeout).map_err(|e| self.map_timeout_err(e))?;
            }
        }
        Ok(())
    }

    /// Reads up to `buf.len()` bytes, respecting deadline and cancellation.
    /// Returns `Ok(0)` on clean EOF when not cancelled.
    pub fn read_adb(&mut self, buf: &mut [u8]) -> Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        loop {
            self.apply_read_timeout("reading from ADB channel")?;
            match (&*self.stream).read(buf) {
                Ok(0) => {
                    if self.cancel_handle.is_cancelled() {
                        return Err(AdbError::Cancelled);
                    }
                    return Ok(0);
                }
                Ok(n) => return Ok(n),
                Err(err) => {
                    if self.cancel_handle.is_cancelled() {
                        return Err(AdbError::Cancelled);
                    }
                    if err.kind() == io::ErrorKind::Interrupted {
                        continue;
                    }
                    if matches!(err.kind(), io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock) {
                        #[cfg(windows)]
                        if self.deadline.is_none_or(|dl| Instant::now() < dl) {
                            continue;
                        }
                        return Err(AdbError::Timeout {
                            context: "reading from ADB channel".to_string(),
                        });
                    }
                    return Err(AdbError::Io(err));
                }
            }
        }
    }

    /// Reads exactly `buf.len()` bytes, returning `AdbError::Io(UnexpectedEof)` on premature EOF.
    pub fn read_exact_adb(&mut self, mut buf: &mut [u8]) -> Result<()> {
        while !buf.is_empty() {
            let n = self.read_adb(buf)?;
            if n == 0 {
                return Err(AdbError::Io(io::Error::new(
                    io::ErrorKind::UnexpectedEof,
                    "Unexpected EOF while reading from ADB channel",
                )));
            }
            buf = &mut buf[n..];
        }
        Ok(())
    }

    /// Writes all bytes of `buf`, respecting deadline and cancellation.
    pub fn write_all_adb(&mut self, mut buf: &[u8]) -> Result<()> {
        while !buf.is_empty() {
            self.apply_write_timeout("writing to ADB channel")?;
            match (&*self.stream).write(buf) {
                Ok(0) => {
                    if self.cancel_handle.is_cancelled() {
                        return Err(AdbError::Cancelled);
                    }
                    return Err(AdbError::Io(io::Error::new(
                        io::ErrorKind::WriteZero,
                        "Failed to write whole buffer to ADB channel",
                    )));
                }
                Ok(n) => buf = &buf[n..],
                Err(err) => {
                    if self.cancel_handle.is_cancelled() {
                        return Err(AdbError::Cancelled);
                    }
                    if err.kind() == io::ErrorKind::Interrupted {
                        continue;
                    }
                    if matches!(err.kind(), io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock) {
                        #[cfg(windows)]
                        if self.deadline.is_none_or(|dl| Instant::now() < dl) {
                            continue;
                        }
                        return Err(AdbError::Timeout {
                            context: "writing to ADB channel".to_string(),
                        });
                    }
                    return Err(AdbError::Io(err));
                }
            }
        }
        Ok(())
    }

    /// Sends a 4-hex-length-prefixed ADB service string.
    pub(crate) fn send_service_request(&mut self, service: &str) -> Result<()> {
        let encoded = encode_service_request(service)?;
        log::debug!(
            "\"{}\" - sending service request ({} bytes)",
            redact_service_for_log(service),
            encoded.len()
        );
        self.write_all_adb(&encoded)
    }

    /// Reads an `OKAY` or `FAIL` 4-byte status header. On `FAIL`, reads the length-prefixed error
    /// message and returns [`AdbError::HostFail`] or [`AdbError::DeviceFail`].
    pub(crate) fn consume_okay_fail(
        &mut self,
        device: Option<&DeviceSelector>,
        service: &str,
    ) -> Result<()> {
        let mut status = [0u8; 4];
        self.read_exact_adb(&mut status)?;
        if &status == OKAY {
            Ok(())
        } else if &status == FAIL {
            let msg_bytes = self.read_length_prefixed_bytes()?;
            let message = String::from_utf8_lossy(&msg_bytes).into_owned();
            match device {
                None => Err(AdbError::HostFail { service: service.to_string(), message }),
                Some(dev) => Err(AdbError::DeviceFail {
                    device: dev.clone(),
                    service: service.to_string(),
                    message,
                }),
            }
        } else {
            Err(AdbError::Protocol(format!(
                "Expected \"OKAY\" or \"FAIL\" response header, got \"{}\" instead",
                format_byte_dump(&status, 4)
            )))
        }
    }

    /// Reads a 4-hex-digit length prefix followed by that many raw payload bytes.
    pub(crate) fn read_length_prefixed_bytes(&mut self) -> Result<Vec<u8>> {
        let mut len_buf = [0u8; 4];
        self.read_exact_adb(&mut len_buf)?;
        let len = parse_hex_length(&len_buf)?;
        let mut data = vec![0u8; len];
        self.read_exact_adb(&mut data)?;
        Ok(data)
    }

    /// Reads a 4-hex-digit length-prefixed UTF-8 string.
    pub(crate) fn read_length_prefixed_string(&mut self) -> Result<String> {
        let bytes = self.read_length_prefixed_bytes()?;
        Ok(String::from_utf8_lossy(&bytes).into_owned())
    }

    /// Reads all remaining bytes from the channel until clean EOF.
    pub fn read_to_end_adb(&mut self) -> Result<Vec<u8>> {
        let mut out = Vec::new();
        let mut buf = [0u8; 8192];
        loop {
            let n = self.read_adb(&mut buf)?;
            if n == 0 {
                break;
            }
            out.extend_from_slice(&buf[..n]);
        }
        Ok(out)
    }
}

/// Buffered reader wrapping [`AdbChannel`] while preserving full [`AdbError`] variants
/// (`Timeout`, `Cancelled`, `Io`).
pub(crate) struct BufferedChannelReader {
    channel: AdbChannel,
    buf: Vec<u8>,
    pos: usize,
    cap: usize,
}

impl BufferedChannelReader {
    pub(crate) fn new(channel: AdbChannel, capacity: usize) -> Self {
        Self { channel, buf: vec![0u8; capacity.max(1)], pos: 0, cap: 0 }
    }

    pub(crate) fn channel_mut(&mut self) -> &mut AdbChannel {
        &mut self.channel
    }

    pub(crate) fn into_channel(self) -> AdbChannel {
        self.channel
    }

    /// Reads up to `out.len()` bytes (from internal buffer first, otherwise from the channel).
    /// Returns `Ok(0)` on clean EOF.
    pub(crate) fn read_chunk(&mut self, out: &mut [u8]) -> Result<usize> {
        if out.is_empty() {
            return Ok(0);
        }
        if self.pos < self.cap {
            let avail = self.cap - self.pos;
            let n = avail.min(out.len());
            out[..n].copy_from_slice(&self.buf[self.pos..self.pos + n]);
            self.pos += n;
            return Ok(n);
        }
        if out.len() >= self.buf.len() {
            return self.channel.read_adb(out);
        }
        self.pos = 0;
        self.cap = self.channel.read_adb(&mut self.buf)?;
        if self.cap == 0 {
            return Ok(0);
        }
        let n = self.cap.min(out.len());
        out[..n].copy_from_slice(&self.buf[..n]);
        self.pos = n;
        Ok(n)
    }

    /// Reads exactly `out.len()` bytes, returning `UnexpectedEof` on premature EOF.
    pub(crate) fn read_exact(&mut self, mut out: &mut [u8]) -> Result<()> {
        while !out.is_empty() {
            let n = self.read_chunk(out)?;
            if n == 0 {
                return Err(AdbError::Io(io::Error::new(
                    io::ErrorKind::UnexpectedEof,
                    "Unexpected EOF while reading from ADB channel",
                )));
            }
            out = &mut out[n..];
        }
        Ok(())
    }
}

impl Read for AdbChannel {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.read_adb(buf).map_err(adb_error_to_io)
    }
}

impl Write for AdbChannel {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        loop {
            self.apply_write_timeout("writing to ADB channel").map_err(adb_error_to_io)?;
            match (&*self.stream).write(buf) {
                Ok(n) => {
                    if n == 0 && self.cancel_handle.is_cancelled() {
                        return Err(adb_error_to_io(AdbError::Cancelled));
                    }
                    return Ok(n);
                }
                Err(err) => {
                    if self.cancel_handle.is_cancelled() {
                        return Err(adb_error_to_io(AdbError::Cancelled));
                    }
                    if err.kind() == io::ErrorKind::Interrupted {
                        continue;
                    }
                    if matches!(err.kind(), io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock) {
                        return Err(io::Error::new(
                            io::ErrorKind::TimedOut,
                            "writing to ADB channel",
                        ));
                    }
                    return Err(err);
                }
            }
        }
    }

    fn flush(&mut self) -> io::Result<()> {
        (&*self.stream).flush()
    }
}

fn adb_error_to_io(err: AdbError) -> io::Error {
    match err {
        AdbError::Io(e) => e,
        AdbError::Timeout { context } => io::Error::new(io::ErrorKind::TimedOut, context),
        AdbError::Cancelled => {
            io::Error::new(io::ErrorKind::ConnectionAborted, "ADB operation cancelled")
        }
        other => io::Error::other(other.to_string()),
    }
}

/// Local loopback TCP server socket (used by `adb-proxy` and tests).
pub struct AdbServerSocket {
    listener: TcpListener,
}

impl AdbServerSocket {
    /// Binds a local server socket on `127.0.0.1:<port>` (pass `0` for an ephemeral port).
    pub fn bind_localhost(port: u16) -> Result<Self> {
        let listener = TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), port))?;
        Ok(Self { listener })
    }

    /// Returns the bound local socket address.
    pub fn local_addr(&self) -> Result<SocketAddr> {
        Ok(self.listener.local_addr()?)
    }

    /// Returns the bound local TCP port.
    pub fn local_port(&self) -> Result<u16> {
        Ok(self.listener.local_addr()?.port())
    }

    /// Accepts the next incoming TCP connection as an [`AdbChannel`].
    pub fn accept(&self, cancel: CancelHandle) -> Result<AdbChannel> {
        if cancel.is_cancelled() {
            return Err(AdbError::Cancelled);
        }
        let local_addr = self.listener.local_addr()?;
        let _waker_guard = cancel.attach_waker(move || {
            let _ = TcpStream::connect(local_addr);
        });
        let (stream, _) = self.listener.accept()?;
        if cancel.is_cancelled() {
            return Err(AdbError::Cancelled);
        }
        let _ = stream.set_nodelay(true);
        AdbChannel::from_stream(stream, None, cancel)
    }
}

fn redact_service_for_log(service: &str) -> std::borrow::Cow<'_, str> {
    if let Some(rest) = service.strip_prefix("host:pair:")
        && let Some((_, addr)) = rest.split_once(':')
    {
        return std::borrow::Cow::Owned(format!("host:pair:<redacted>:{addr}"));
    }
    std::borrow::Cow::Borrowed(service)
}

/// Whether a length-prefixed payload is expected after an `OKAY` response.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum OkayDataExpectation {
    Expected,
    NotExpected,
    Optional,
}

impl AdbChannel {
    pub(crate) fn read_okay_string(
        &mut self,
        expectation: OkayDataExpectation,
    ) -> Result<Option<String>> {
        match expectation {
            OkayDataExpectation::Expected => self.read_length_prefixed_string().map(Some),
            OkayDataExpectation::NotExpected => Ok(None),
            OkayDataExpectation::Optional => match self.read_length_prefixed_string() {
                Ok(s) => Ok(Some(s)),
                Err(err) if err.is_eof() => Ok(None),
                Err(err) => Err(err),
            },
        }
    }
}

/// Opens a channel, sends `service`, consumes `OKAY`/`FAIL`, and returns the open channel.
pub(crate) fn start_host_query(
    provider: &dyn ChannelProvider,
    device: Option<&DeviceSelector>,
    service: &str,
    short_service_description: &str,
    timeout: Duration,
    cancel: &CancelHandle,
) -> Result<AdbChannel> {
    let mut channel = provider.create_channel(timeout, cancel)?;
    channel.send_service_request(service)?;
    channel.consume_okay_fail(device, short_service_description)?;
    Ok(channel)
}

/// Runs a unary host query expecting a length-prefixed UTF-8 string after `OKAY`.
pub(crate) fn run_host_query(
    provider: &dyn ChannelProvider,
    service: &str,
    timeout: Duration,
    cancel: &CancelHandle,
) -> Result<String> {
    run_host_query_with_expectation(
        provider,
        service,
        timeout,
        cancel,
        OkayDataExpectation::Expected,
    )?
    .ok_or_else(|| AdbError::Protocol("Data segment expected after OKAY response".to_string()))
}

/// Runs a unary host query with configurable post-`OKAY` payload expectation.
pub(crate) fn run_host_query_with_expectation(
    provider: &dyn ChannelProvider,
    service: &str,
    timeout: Duration,
    cancel: &CancelHandle,
    expectation: OkayDataExpectation,
) -> Result<Option<String>> {
    let mut channel = start_host_query(provider, None, service, service, timeout, cancel)?;
    channel.read_okay_string(expectation)
}

/// Runs a unary host query expecting a length-prefixed binary payload after `OKAY`.
pub(crate) fn run_host_query_binary(
    provider: &dyn ChannelProvider,
    service: &str,
    timeout: Duration,
    cancel: &CancelHandle,
) -> Result<Vec<u8>> {
    let mut channel = start_host_query(provider, None, service, service, timeout, cancel)?;
    channel.read_length_prefixed_bytes()
}

/// Runs a device-scoped host query (`<host_prefix>:<query>`) expecting a single `OKAY` + string.
pub(crate) fn run_host_device_query(
    provider: &dyn ChannelProvider,
    device: &DeviceSelector,
    query: &str,
    timeout: Duration,
    cancel: &CancelHandle,
) -> Result<String> {
    let service = format!("{}:{query}", device.host_prefix());
    let mut channel =
        start_host_query(provider, Some(device), &service, &service, timeout, cancel)?;
    channel
        .read_okay_string(OkayDataExpectation::Expected)?
        .ok_or_else(|| AdbError::Protocol("Data segment expected after OKAY response".to_string()))
}

/// Runs a device-scoped host query that expects TWO `OKAY` responses (connect + status),
/// matching Kotlin's `AdbServiceRunner.runHostDeviceQuery2`.
pub(crate) fn run_host_device_query2(
    provider: &dyn ChannelProvider,
    device: &DeviceSelector,
    query: &str,
    timeout: Duration,
    cancel: &CancelHandle,
    expectation: OkayDataExpectation,
) -> Result<Option<String>> {
    let service = format!("{}:{query}", device.host_prefix());
    let mut channel =
        start_host_query(provider, Some(device), &service, &service, timeout, cancel)?;
    // 2nd OKAY/FAIL reports `query` (without hostPrefix) to match Kotlin AdbServiceRunner.kt:97.
    channel.consume_okay_fail(Some(device), query)?;
    channel.read_okay_string(expectation)
}

/// Switches a newly-opened ADB server socket to the device transport selected by `device`.
///
/// When `device.response_contains_transport_id()` is true (`host:tport:*`), consumes and returns
/// the 8-byte little-endian transport ID sent after `OKAY`.
///
/// Matches Kotlin `AdbServiceRunner.switchToTransport`, including formatting `FAIL` service
/// descriptions as `"(<transportPrefix>)<shortServiceDescription>"`.
pub(crate) fn switch_to_transport(
    provider: &dyn ChannelProvider,
    device: &DeviceSelector,
    short_service_description: &str,
    timeout: Duration,
    cancel: &CancelHandle,
) -> Result<(AdbChannel, Option<i64>)> {
    let transport_prefix = device.transport_prefix();
    let fail_desc = format!("({transport_prefix}){short_service_description}");
    let mut channel =
        start_host_query(provider, Some(device), &transport_prefix, &fail_desc, timeout, cancel)?;
    let transport_id = if device.response_contains_transport_id() {
        let mut id_buf = [0u8; 8];
        channel.read_exact_adb(&mut id_buf)?;
        Some(i64::from_le_bytes(id_buf))
    } else {
        device.transport_id()
    };
    Ok((channel, transport_id))
}

/// Switches transport to `device`, sends `service`, consumes `OKAY`/`FAIL`, and returns the open
/// channel (plus any resolved transport ID).
pub(crate) fn start_daemon_service(
    provider: &dyn ChannelProvider,
    device: &DeviceSelector,
    service: &str,
    timeout: Duration,
    cancel: &CancelHandle,
) -> Result<(AdbChannel, Option<i64>)> {
    let (mut channel, transport_id) =
        switch_to_transport(provider, device, service, timeout, cancel)?;
    channel.send_service_request(service)?;
    channel.consume_okay_fail(Some(device), service)?;
    Ok((channel, transport_id))
}

/// Runs a daemon query (`<transport>:<query>`) expecting `OKAY` + length-prefixed UTF-8 string.
pub(crate) fn run_daemon_query(
    provider: &dyn ChannelProvider,
    device: &DeviceSelector,
    query: &str,
    timeout: Duration,
    cancel: &CancelHandle,
) -> Result<String> {
    run_daemon_query_with_expectation(
        provider,
        device,
        query,
        timeout,
        cancel,
        OkayDataExpectation::Expected,
    )?
    .ok_or_else(|| AdbError::Protocol("Data segment expected after OKAY response".to_string()))
}

/// Runs a daemon query (`<transport>:<query>`) with configurable post-`OKAY` payload expectation.
pub(crate) fn run_daemon_query_with_expectation(
    provider: &dyn ChannelProvider,
    device: &DeviceSelector,
    query: &str,
    timeout: Duration,
    cancel: &CancelHandle,
    expectation: OkayDataExpectation,
) -> Result<Option<String>> {
    let (mut channel, _) = start_daemon_service(provider, device, query, timeout, cancel)?;
    channel.read_okay_string(expectation)
}

/// Runs a daemon query expecting TWO `OKAY` replies (connect + status), matching Kotlin's
/// `AdbServiceRunner.runDaemonQuery2`.
pub(crate) fn run_daemon_query2(
    provider: &dyn ChannelProvider,
    device: &DeviceSelector,
    query: &str,
    timeout: Duration,
    cancel: &CancelHandle,
    expectation: OkayDataExpectation,
) -> Result<Option<String>> {
    let (mut channel, _) = start_daemon_service(provider, device, query, timeout, cancel)?;
    channel.consume_okay_fail(Some(device), query)?;
    channel.read_okay_string(expectation)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn server_socket_accept_returns_cancelled_when_already_cancelled() {
        let server = AdbServerSocket::bind_localhost(0).unwrap();
        let cancel = CancelHandle::new();
        cancel.cancel();
        let err = server.accept(cancel).unwrap_err();
        assert!(matches!(err, AdbError::Cancelled), "expected Cancelled, got {err:?}");
    }

    #[test]
    fn local_host_provider_preserves_connection_refused_over_tight_deadline() {
        let dead_port = {
            let tmp = TcpListener::bind("127.0.0.1:0").unwrap();
            tmp.local_addr().unwrap().port()
        };
        let provider = LocalHostChannelProvider::fixed_port(dead_port);
        // Windows loopback TCP connect takes ~1-2s to return WSAECONNREFUSED; use a wider budget
        // on Windows while keeping the tight 50ms budget on Unix.
        let timeout =
            if cfg!(windows) { Duration::from_secs(5) } else { Duration::from_millis(50) };
        let err = provider.create_channel(timeout, &CancelHandle::new()).unwrap_err();
        assert!(
            matches!(err, AdbError::Io(ref e) if e.kind() == io::ErrorKind::ConnectionRefused),
            "expected ConnectionRefused Io error, got {err:?}"
        );
    }

    #[test]
    fn apply_timeouts_and_map_timeout_err_surface_cancelled() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let accept_thread = std::thread::spawn(move || listener.accept().unwrap().0);

        let stream = TcpStream::connect(("127.0.0.1", port)).unwrap();
        let _peer = accept_thread.join().unwrap();

        let cancel = CancelHandle::new();
        let ch = AdbChannel::from_stream(stream, None, cancel.clone()).unwrap();
        assert!(matches!(ch.map_timeout_err(io::Error::other("raw")), AdbError::Io(_)));

        cancel.cancel();
        assert!(matches!(ch.map_timeout_err(io::Error::other("shutdown")), AdbError::Cancelled));
        assert!(matches!(ch.apply_read_timeout("read"), Err(AdbError::Cancelled)));
        assert!(matches!(ch.apply_write_timeout("write"), Err(AdbError::Cancelled)));
    }

    #[test]
    fn server_socket_accept_unblocks_on_concurrent_cancel() {
        let server = AdbServerSocket::bind_localhost(0).unwrap();
        let cancel = CancelHandle::new();
        let cancel_bg = cancel.clone();
        let t = std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(30));
            cancel_bg.cancel();
        });
        let err = server.accept(cancel).unwrap_err();
        assert!(matches!(err, AdbError::Cancelled), "expected Cancelled, got {err:?}");
        t.join().unwrap();
    }

    #[test]
    fn redact_service_for_log_hides_pairing_code() {
        assert_eq!(
            redact_service_for_log("host:pair:123456:127.0.0.1:5555"),
            "host:pair:<redacted>:127.0.0.1:5555"
        );
        assert_eq!(redact_service_for_log("host:version"), "host:version");
    }
}
