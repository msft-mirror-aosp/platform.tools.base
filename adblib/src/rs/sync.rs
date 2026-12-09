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

//! [`AdbDeviceSyncServices`]: ADB `sync:` v1/v2 file transfer (`SEND`, `SND2` + LZ4, `RECV`,
//! `STAT`, `STA2`, `LIST`, `LIS2`, `QUIT`).

use std::io::{self, Read, Write};
use std::time::SystemTime;

use lz4_flex::frame::FrameEncoder;

use crate::channel::{BufferedChannelReader, CancelHandle, start_daemon_service};
use crate::error::{AdbError, Result};
use crate::protocol::format_byte_dump;
use crate::protocol::sync::{
    CompressedBytesAccumulator, DATA_HEADER_SIZE, DENT_BUFFER_SIZE, DENT_V2_BUFFER_SIZE,
    DirectoryEntry, DirectoryEntryV2, FileStat, FileStatV2, ListOptions, ListV2Options,
    RemoteFileMode, SEND_V2_FLAG_LZ4, SEND_V2_FLAG_NONE, SYNC_ID_DATA, SYNC_ID_DENT,
    SYNC_ID_DENT_V2, SYNC_ID_DONE, SYNC_ID_FAIL, SYNC_ID_LIST, SYNC_ID_LIST_V2, SYNC_ID_OKAY,
    SYNC_ID_QUIT, SYNC_ID_RECV, SYNC_ID_SEND, SYNC_ID_STAT, SYNC_ID_STAT_V2, SendV2Compression,
    SendV2Options, StatV2Options, SyncFileTime, encode_data_header, encode_done_request,
    encode_send_v2_request, encode_sync_request, lz4_sync_frame_info, parse_stat_payload,
    parse_stat_v2_payload, validate_remote_path, validate_send_buffer_size,
};
use crate::session::AdbSession;
use crate::types::{DeviceSelector, features};

/// Progress callback for [`AdbDeviceSyncServices::send`], [`AdbDeviceSyncServices::send_v2`],
/// and [`AdbDeviceSyncServices::recv`], mirroring Kotlin's `SyncProgress`.
pub trait SyncProgress {
    /// Invoked just before the file transfer request is sent to the device.
    fn transfer_started(&mut self, remote_path: &str);

    /// Invoked after each chunk is read (for `send`/`send_v2`, uncompressed bytes) or written
    /// (for `recv`).
    fn transfer_progress(&mut self, remote_path: &str, total_bytes_so_far: u64);

    /// Invoked after the file transfer has finished (right after `DONE` on `send`/`send_v2` or
    /// after flushing the destination on `recv`).
    fn transfer_done(&mut self, remote_path: &str, total_bytes: u64);
}

/// Active ADB `sync:` session to a single device, mirroring Kotlin's `AdbDeviceSyncServices`.
///
/// Call [`Self::shutdown`] followed by [`Self::close`] when finished (or use
/// [`crate::AdbDeviceServices::with_sync_services`] to perform orderly shutdown automatically).
/// Dropping this handle closes the underlying socket immediately if not already closed.
pub struct AdbDeviceSyncServices {
    session: AdbSession,
    device: DeviceSelector,
    reader: Option<BufferedChannelReader>,
    cancel: CancelHandle,
    closed: bool,
}

impl AdbDeviceSyncServices {
    pub(crate) fn open(
        session: AdbSession,
        device: DeviceSelector,
        cancel: CancelHandle,
    ) -> Result<Self> {
        session.check_open()?;
        let (mut channel, _) = start_daemon_service(
            session.provider(),
            &device,
            "sync:",
            session.config().connect_timeout,
            &cancel,
        )?;
        // Connect timeout applies only to establishing the sync service; subsequent file transfers
        // may run indefinitely (matching Kotlin's `TimeoutTracker.INFINITE` in `SyncConnection`).
        channel.set_deadline(None);
        let buf_size = session.config().default_sync_buffer_size;
        let reader = BufferedChannelReader::new(channel, buf_size);
        Ok(Self { session, device, reader: Some(reader), cancel, closed: false })
    }

    /// Returns a clone of this sync session's [`CancelHandle`].
    pub fn cancel_handle(&self) -> CancelHandle {
        self.cancel.clone()
    }

    /// Returns `true` if [`Self::close`] has been called on this sync session.
    pub fn is_closed(&self) -> bool {
        self.closed
    }

    /// Sends a `QUIT` request, half-closes the write side, and waits for EOF from the device so
    /// all prior sync operations are acknowledged cleanly.
    pub fn shutdown(&mut self) -> Result<()> {
        let reader = self.check_not_closed()?;
        let quit_req = encode_sync_request(SYNC_ID_QUIT, "")?;
        reader.channel_mut().write_all_adb(&quit_req)?;

        match reader.channel_mut().shutdown_write() {
            Ok(()) => {}
            Err(AdbError::Io(e)) if e.kind() == io::ErrorKind::NotConnected => {}
            Err(e) => return Err(e),
        }

        let mut extra = [0u8; 16];
        let n = reader.read_chunk(&mut extra)?;
        if n > 0 {
            let dump = format_byte_dump(&extra[..n], 24);
            let msg =
                format!("The 'sync' service sent unexpected data when an EOF was expected: {dump}");
            log::warn!("{msg}");
            return Err(AdbError::Protocol(msg));
        }

        let _ = reader.channel_mut().shutdown_both();
        Ok(())
    }

    /// Closes the underlying sync channel immediately and marks this handle closed.
    pub fn close(&mut self) {
        if let Some(mut reader) = self.reader.take() {
            let _ = reader.channel_mut().shutdown_both();
        }
        self.closed = true;
    }

    /// Sends the contents of `source` to `remote_file_path` using the `SEND` (v1) protocol.
    pub fn send(
        &mut self,
        source: &mut dyn Read,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        mut progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
    ) -> Result<()> {
        self.check_not_closed()?;
        validate_remote_path(remote_file_path)?;
        validate_send_buffer_size(buffer_size)?;

        let remote_file_epoch = self.resolve_file_time(remote_file_time);

        if let Some(p) = progress.as_deref_mut() {
            p.transfer_started(remote_file_path);
        }
        let send_payload = format!("{remote_file_path},{}", remote_file_mode.mode_bits());
        let send_req = encode_sync_request(SYNC_ID_SEND, &send_payload)?;
        self.write_all(&send_req)?;

        let total_bytes =
            self.send_uncompressed_contents(source, remote_file_path, buffer_size, &mut progress)?;

        let done_req = encode_done_request(remote_file_epoch);
        self.write_all(&done_req)?;
        if let Some(p) = progress {
            p.transfer_done(remote_file_path, total_bytes);
        }

        let service = format!("sync-send('{remote_file_path}')");
        self.consume_sync_okay_fail(&service)
    }

    /// Sends the contents of `source` to `remote_file_path` using the `SND2` (v2) protocol, with
    /// optional LZ4 compression and automatic fallback to `SEND` v1 when configured.
    #[allow(clippy::too_many_arguments)]
    pub fn send_v2(
        &mut self,
        source: &mut dyn Read,
        remote_file_path: &str,
        remote_file_mode: RemoteFileMode,
        remote_file_time: Option<SyncFileTime>,
        mut progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
        options: SendV2Options,
    ) -> Result<()> {
        self.check_not_closed()?;
        if options.fallback_to_send_v1 && !self.can_use_feature(features::SENDRECV_V2)? {
            return self.send(
                source,
                remote_file_path,
                remote_file_mode,
                remote_file_time,
                progress,
                buffer_size,
            );
        }

        let compression = if remote_file_mode.is_symbolic_link() {
            // The ADB daemon never decompresses the contents of symbolic links.
            SendV2Compression::None
        } else if options.compression == SendV2Compression::Auto {
            if self.can_use_feature(features::SENDRECV_V2_LZ4)? {
                SendV2Compression::Lz4
            } else {
                SendV2Compression::None
            }
        } else {
            options.compression
        };

        validate_remote_path(remote_file_path)?;
        validate_send_buffer_size(buffer_size)?;

        let flags = match compression {
            SendV2Compression::None => SEND_V2_FLAG_NONE,
            SendV2Compression::Lz4 => SEND_V2_FLAG_LZ4,
            SendV2Compression::Auto => {
                return Err(AdbError::InvalidArgument(
                    "SendV2Compression::Auto should be resolved before sending".to_string(),
                ));
            }
        };
        let remote_file_epoch = self.resolve_file_time(remote_file_time);

        if let Some(p) = progress.as_deref_mut() {
            p.transfer_started(remote_file_path);
        }
        let header = encode_send_v2_request(remote_file_path, remote_file_mode.mode_bits(), flags)?;
        self.write_all(&header)?;

        let total_bytes = match compression {
            SendV2Compression::Lz4 => {
                self.send_lz4_contents(source, remote_file_path, buffer_size, &mut progress)?
            }
            SendV2Compression::None | SendV2Compression::Auto => self.send_uncompressed_contents(
                source,
                remote_file_path,
                buffer_size,
                &mut progress,
            )?,
        };

        let done_req = encode_done_request(remote_file_epoch);
        self.write_all(&done_req)?;
        if let Some(p) = progress {
            p.transfer_done(remote_file_path, total_bytes);
        }

        let service = format!("sync-send-v2('{remote_file_path}')");
        self.consume_sync_okay_fail(&service)
    }

    /// Receives `remote_file_path` from the device into `destination` (`RECV` command).
    pub fn recv(
        &mut self,
        remote_file_path: &str,
        destination: &mut dyn Write,
        mut progress: Option<&mut dyn SyncProgress>,
        buffer_size: usize,
    ) -> Result<()> {
        self.check_not_closed()?;
        validate_remote_path(remote_file_path)?;

        if let Some(p) = progress.as_deref_mut() {
            p.transfer_started(remote_file_path);
        }
        let req = encode_sync_request(SYNC_ID_RECV, remote_file_path)?;
        self.write_all(&req)?;

        let mut total_bytes = 0u64;
        let read_cap = buffer_size.clamp(1, crate::protocol::sync::SYNC_DATA_MAX);
        let mut chunk_buf = vec![0u8; read_cap];
        loop {
            let mut hdr = [0u8; 8];
            self.read_exact(&mut hdr)?;
            let id = &hdr[0..4];
            if id == SYNC_ID_DONE {
                break;
            } else if id == SYNC_ID_DATA {
                let raw_len = i32::from_le_bytes([hdr[4], hdr[5], hdr[6], hdr[7]]);
                let chunk_len = usize::try_from(raw_len).map_err(|_| {
                    AdbError::Protocol(format!("Negative RECV DATA chunk length: {raw_len}"))
                })?;
                let mut remaining = chunk_len;
                while remaining > 0 {
                    let to_read = remaining.min(chunk_buf.len());
                    self.read_exact(&mut chunk_buf[..to_read])?;
                    destination.write_all(&chunk_buf[..to_read])?;
                    remaining -= to_read;
                }
                total_bytes = total_bytes.checked_add(chunk_len as u64).ok_or_else(|| {
                    AdbError::Protocol("RECV byte count overflowed u64".to_string())
                })?;
                if let Some(p) = progress.as_deref_mut() {
                    p.transfer_progress(remote_file_path, total_bytes);
                }
            } else if id == SYNC_ID_FAIL {
                let msg_len = i32::from_le_bytes([hdr[4], hdr[5], hdr[6], hdr[7]]);
                let service = format!("sync-recv('{remote_file_path}')");
                return self.read_sync_fail_and_err(&service, msg_len);
            } else {
                let dump = format_byte_dump(&hdr, 8);
                return Err(AdbError::Protocol(format!(
                    "Received an invalid packet from a RECV sync query: {dump}"
                )));
            }
        }

        destination.flush()?;
        if let Some(p) = progress {
            p.transfer_done(remote_file_path, total_bytes);
        }
        Ok(())
    }

    /// Queries metadata for `remote_file_path` (`STAT` v1). Returns `Ok(None)` when the remote
    /// file does not exist (all stat fields zero).
    pub fn stat(&mut self, remote_file_path: &str) -> Result<Option<FileStat>> {
        self.check_not_closed()?;
        let req = encode_sync_request(SYNC_ID_STAT, remote_file_path)?;
        self.write_all(&req)?;

        let mut id = [0u8; 4];
        self.read_exact(&mut id)?;
        if &id == SYNC_ID_FAIL {
            let msg_len = self.read_i32_le()?;
            return self.read_sync_fail_and_err("STAT", msg_len);
        }
        if &id == SYNC_ID_STAT {
            let mut payload = [0u8; 12];
            self.read_exact(&mut payload)?;
            let stat = parse_stat_payload(&payload);
            return Ok(if stat.is_error() { None } else { Some(stat) });
        }
        Err(unexpected_sync_reply_id(id))
    }

    /// Queries metadata for `remote_file_path` (`STA2` v2), optionally falling back to `STAT` v1
    /// when `stat_v2` is not available.
    pub fn stat_v2(
        &mut self,
        remote_file_path: &str,
        options: StatV2Options,
    ) -> Result<FileStatV2> {
        self.check_not_closed()?;
        if options.fallback_to_stat_v1 && !self.can_use_feature(features::STAT_V2)? {
            return Ok(self
                .stat(remote_file_path)?
                .map(|s| s.to_file_stat_v2())
                .unwrap_or(FileStatV2::DEFAULT_ENOENT));
        }

        let req = encode_sync_request(SYNC_ID_STAT_V2, remote_file_path)?;
        self.write_all(&req)?;

        let mut id = [0u8; 4];
        self.read_exact(&mut id)?;
        if &id == SYNC_ID_FAIL {
            let msg_len = self.read_i32_le()?;
            return self.read_sync_fail_and_err("STA2", msg_len);
        }
        if &id == SYNC_ID_STAT_V2 {
            let mut payload = [0u8; 68];
            self.read_exact(&mut payload)?;
            return Ok(parse_stat_v2_payload(&payload));
        }
        Err(unexpected_sync_reply_id(id))
    }

    /// Lists entries in `remote_file_path` using the `LIST` (v1) command.
    pub fn list(
        &mut self,
        remote_file_path: &str,
        options: ListOptions,
    ) -> Result<Vec<DirectoryEntry>> {
        self.check_not_closed()?;
        let req = encode_sync_request(SYNC_ID_LIST, remote_file_path)?;
        self.write_all(&req)?;

        let mut entries = Vec::new();
        loop {
            let mut id = [0u8; 4];
            self.read_exact(&mut id)?;
            if &id == SYNC_ID_FAIL {
                let msg_len = self.read_i32_le()?;
                return self.read_sync_fail_and_err("LIST", msg_len);
            }
            if &id == SYNC_ID_DONE {
                let mut rest = [0u8; DENT_BUFFER_SIZE - 4];
                self.read_exact(&mut rest)?;
                break;
            }
            if &id == SYNC_ID_DENT {
                let mut rest = [0u8; DENT_BUFFER_SIZE - 4];
                self.read_exact(&mut rest)?;
                let mut stat_bytes = [0u8; 12];
                stat_bytes.copy_from_slice(&rest[0..12]);
                let file_stat = parse_stat_payload(&stat_bytes);
                let name_len = i32::from_le_bytes([rest[12], rest[13], rest[14], rest[15]]);
                let file_name = self.read_utf8_name(name_len)?;
                if options.skip_dot_entries && (file_name == "." || file_name == "..") {
                    continue;
                }
                entries.push(DirectoryEntry { file_name, file_stat });
            } else {
                return Err(unexpected_sync_reply_id(id));
            }
        }
        Ok(entries)
    }

    /// Lists entries in `remote_file_path` using the `LIS2` (v2) command, optionally falling back
    /// to `LIST` v1 when `ls_v2` is not available.
    pub fn list_v2(
        &mut self,
        remote_file_path: &str,
        options: ListV2Options,
    ) -> Result<Vec<DirectoryEntryV2>> {
        self.check_not_closed()?;
        if options.fallback_to_list_v1 && !self.can_use_feature(features::LS_V2)? {
            let v1 = self.list(
                remote_file_path,
                ListOptions { skip_dot_entries: options.skip_dot_entries },
            )?;
            return Ok(v1.into_iter().map(DirectoryEntry::into_v2).collect());
        }

        let req = encode_sync_request(SYNC_ID_LIST_V2, remote_file_path)?;
        self.write_all(&req)?;

        let mut entries = Vec::new();
        loop {
            let mut id = [0u8; 4];
            self.read_exact(&mut id)?;
            if &id == SYNC_ID_FAIL {
                let msg_len = self.read_i32_le()?;
                return self.read_sync_fail_and_err("LIS2", msg_len);
            }
            if &id == SYNC_ID_DONE {
                let mut rest = [0u8; DENT_V2_BUFFER_SIZE - 4];
                self.read_exact(&mut rest)?;
                break;
            }
            if &id == SYNC_ID_DENT_V2 {
                let mut rest = [0u8; DENT_V2_BUFFER_SIZE - 4];
                self.read_exact(&mut rest)?;
                let mut stat_bytes = [0u8; 68];
                stat_bytes.copy_from_slice(&rest[0..68]);
                let file_stat = parse_stat_v2_payload(&stat_bytes);
                let name_len = i32::from_le_bytes([rest[68], rest[69], rest[70], rest[71]]);
                let file_name = self.read_utf8_name(name_len)?;
                if options.skip_dot_entries && (file_name == "." || file_name == "..") {
                    continue;
                }
                if options.skip_error_entries && file_stat.is_error() {
                    continue;
                }
                entries.push(DirectoryEntryV2 { file_name, file_stat });
            } else {
                return Err(unexpected_sync_reply_id(id));
            }
        }
        Ok(entries)
    }

    // --- Internal helpers ---

    fn check_not_closed(&mut self) -> Result<&mut BufferedChannelReader> {
        self.session.check_open()?;
        if self.closed {
            return Err(closed_sync_error());
        }
        self.reader.as_mut().ok_or_else(closed_sync_error)
    }

    fn can_use_feature(&self, feature: &str) -> Result<bool> {
        let feats =
            self.session.host().available_features_with_cancel(&self.device, &self.cancel)?;
        Ok(feats.iter().any(|f| f == feature))
    }

    fn resolve_file_time(&self, remote_file_time: Option<SyncFileTime>) -> i32 {
        match remote_file_time {
            Some(ft) => ft.to_epoch_secs_i32(),
            None => match self.session.config().override_utc_now_epoch_secs {
                Some(secs) => secs as i32,
                None => SyncFileTime::from_system_time(SystemTime::now()).to_epoch_secs_i32(),
            },
        }
    }

    fn write_all(&mut self, bytes: &[u8]) -> Result<()> {
        let reader = self.check_not_closed()?;
        reader.channel_mut().write_all_adb(bytes)
    }

    fn read_exact(&mut self, buf: &mut [u8]) -> Result<()> {
        let reader = self.check_not_closed()?;
        reader.read_exact(buf)
    }

    fn read_i32_le(&mut self) -> Result<i32> {
        let mut buf = [0u8; 4];
        self.read_exact(&mut buf)?;
        Ok(i32::from_le_bytes(buf))
    }

    fn read_utf8_name(&mut self, raw_len: i32) -> Result<String> {
        const MAX_SYNC_NAME_LEN: usize = 1024 * 1024;
        let len = usize::try_from(raw_len).map_err(|_| {
            AdbError::Protocol(format!("Negative sync file name length: {raw_len}"))
        })?;
        if len > MAX_SYNC_NAME_LEN {
            return Err(AdbError::Protocol(format!(
                "Sync file name length {len} exceeds cap {MAX_SYNC_NAME_LEN}"
            )));
        }
        let mut buf = vec![0u8; len];
        self.read_exact(&mut buf)?;
        Ok(String::from_utf8_lossy(&buf).into_owned())
    }

    fn read_sync_fail_and_err<T>(&mut self, service: &str, raw_len: i32) -> Result<T> {
        const MAX_SYNC_FAIL_LEN: usize = 1024 * 1024;
        let len = usize::try_from(raw_len).map_err(|_| {
            AdbError::Protocol(format!("Negative sync FAIL message length: {raw_len}"))
        })?;
        if len > MAX_SYNC_FAIL_LEN {
            return Err(AdbError::Protocol(format!(
                "Sync FAIL message length {len} exceeds cap {MAX_SYNC_FAIL_LEN}"
            )));
        }
        let mut msg_buf = vec![0u8; len];
        self.read_exact(&mut msg_buf)?;
        let message = String::from_utf8_lossy(&msg_buf).into_owned();
        Err(AdbError::DeviceFail {
            device: self.device.clone(),
            service: service.to_string(),
            message,
        })
    }

    fn consume_sync_okay_fail(&mut self, service: &str) -> Result<()> {
        let mut hdr = [0u8; 8];
        self.read_exact(&mut hdr)?;
        let id = &hdr[0..4];
        if id == SYNC_ID_OKAY {
            Ok(())
        } else if id == SYNC_ID_FAIL {
            let msg_len = i32::from_le_bytes([hdr[4], hdr[5], hdr[6], hdr[7]]);
            self.read_sync_fail_and_err(service, msg_len)
        } else {
            let dump = format_byte_dump(&hdr, 8);
            Err(AdbError::Protocol(format!(
                "Expected \"OKAY\" or \"FAIL\" response header, got \"{dump}\" instead"
            )))
        }
    }

    fn send_uncompressed_contents(
        &mut self,
        source: &mut dyn Read,
        remote_file_path: &str,
        buffer_size: usize,
        progress: &mut Option<&mut dyn SyncProgress>,
    ) -> Result<u64> {
        let mut packet_buf = vec![0u8; buffer_size];
        let mut total_bytes = 0u64;
        loop {
            let n = read_chunk_retry_eintr(source, &mut packet_buf[DATA_HEADER_SIZE..])?;
            if n == 0 {
                break;
            }
            let hdr = encode_data_header(n)?;
            packet_buf[..DATA_HEADER_SIZE].copy_from_slice(&hdr);
            self.write_all(&packet_buf[..DATA_HEADER_SIZE + n])?;

            total_bytes += n as u64;
            if let Some(p) = progress.as_deref_mut() {
                p.transfer_progress(remote_file_path, total_bytes);
            }
        }
        Ok(total_bytes)
    }

    fn send_lz4_contents(
        &mut self,
        source: &mut dyn Read,
        remote_file_path: &str,
        buffer_size: usize,
        progress: &mut Option<&mut dyn SyncProgress>,
    ) -> Result<u64> {
        let max_payload_size = buffer_size - DATA_HEADER_SIZE;
        let mut encoder =
            FrameEncoder::with_frame_info(lz4_sync_frame_info(), CompressedBytesAccumulator::new());
        let mut read_buf = vec![0u8; max_payload_size];
        let mut packet_buf = vec![0u8; buffer_size];
        let mut total_bytes = 0u64;

        loop {
            let n = read_chunk_retry_eintr(source, &mut read_buf)?;
            if n == 0 {
                break;
            }
            encoder.write_all(&read_buf[..n])?;
            self.flush_compressed_bytes(
                encoder.get_mut(),
                &mut packet_buf,
                max_payload_size,
                false,
            )?;

            total_bytes += n as u64;
            if let Some(p) = progress.as_deref_mut() {
                p.transfer_progress(remote_file_path, total_bytes);
            }
        }

        // Write final block and 4-byte EndMark (for empty files, also writes the 7-byte header
        // followed by the 4-byte EndMark, totaling 11 bytes).
        let mut accumulator = encoder
            .finish()
            .map_err(|err| AdbError::Io(io::Error::other(format!("LZ4 finish failed: {err}"))))?;
        self.flush_compressed_bytes(&mut accumulator, &mut packet_buf, max_payload_size, true)?;
        Ok(total_bytes)
    }

    fn flush_compressed_bytes(
        &mut self,
        compressed: &mut CompressedBytesAccumulator,
        packet_buf: &mut [u8],
        max_payload_size: usize,
        send_all: bool,
    ) -> Result<()> {
        while compressed.len() >= max_payload_size || (send_all && compressed.len() > 0) {
            let payload_size = compressed.len().min(max_payload_size);
            let hdr = encode_data_header(payload_size)?;
            packet_buf[..DATA_HEADER_SIZE].copy_from_slice(&hdr);
            packet_buf[DATA_HEADER_SIZE..DATA_HEADER_SIZE + payload_size]
                .copy_from_slice(&compressed.as_slice()[..payload_size]);
            self.write_all(&packet_buf[..DATA_HEADER_SIZE + payload_size])?;
            compressed.consume(payload_size);
        }
        Ok(())
    }
}

impl Drop for AdbDeviceSyncServices {
    fn drop(&mut self) {
        self.close();
    }
}

fn read_chunk_retry_eintr(source: &mut dyn Read, buf: &mut [u8]) -> Result<usize> {
    loop {
        match source.read(buf) {
            Ok(n) => return Ok(n),
            Err(err) if err.kind() == io::ErrorKind::Interrupted => continue,
            Err(err) => return Err(AdbError::Io(err)),
        }
    }
}

fn closed_sync_error() -> AdbError {
    AdbError::Io(io::Error::new(io::ErrorKind::BrokenPipe, "AdbDeviceSyncServices has been closed"))
}

fn unexpected_sync_reply_id(id: [u8; 4]) -> AdbError {
    let raw = i32::from_le_bytes(id);
    AdbError::Protocol(format!(
        "Received an unexpected sync reply message ID: {raw} ({})",
        format_byte_dump(&id, 4)
    ))
}
