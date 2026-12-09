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

//! Sans-IO ADB `sync:` protocol (v1 & v2) value types, binary packet codecs, and LZ4 framing.

use std::fmt;
use std::io;
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

use lz4_flex::frame::{BlockMode, BlockSize, FrameInfo};

use crate::error::{AdbError, Result};

/// Maximum payload size (64 KiB) for `DATA` packets in the ADB `sync:` protocol.
pub const SYNC_DATA_MAX: usize = 64 * 1024;

/// Maximum length (in UTF-16 code units, matching Kotlin `String.length`) of a remote sync path.
pub const REMOTE_PATH_MAX_LENGTH: usize = 1024;

/// Size in bytes of the header of a `DATA` packet (`b"DATA"` + 4-byte little-endian length).
pub const DATA_HEADER_SIZE: usize = 8;

/// Wire size of a `STAT` v1 response (`sync_stat_v1`), including its 4-byte ID.
pub const STAT_BUFFER_SIZE: usize = 16;

/// Wire size of a `DENT` v1 fixed header (`sync_dent_v1`), including its 4-byte ID.
pub const DENT_BUFFER_SIZE: usize = STAT_BUFFER_SIZE + 4;

/// Wire size of a `STA2` v2 response (`sync_stat_v2`), including its 4-byte ID.
pub const STAT_V2_BUFFER_SIZE: usize = 72;

/// Wire size of a `DNT2` v2 fixed header (`sync_dent_v2`), including its 4-byte ID.
pub const DENT_V2_BUFFER_SIZE: usize = STAT_V2_BUFFER_SIZE + 4;

/// Sync v2 send flag: uncompressed payload (`kSyncFlagNone`).
pub const SEND_V2_FLAG_NONE: u32 = 0;

/// Sync v2 send flag: LZ4 frame compressed payload (`kSyncFlagLZ4`).
pub const SEND_V2_FLAG_LZ4: u32 = 2;

/// 4-byte sync packet identifiers.
pub const SYNC_ID_SEND: &[u8; 4] = b"SEND";
pub const SYNC_ID_SEND_V2: &[u8; 4] = b"SND2";
pub const SYNC_ID_RECV: &[u8; 4] = b"RECV";
pub const SYNC_ID_DATA: &[u8; 4] = b"DATA";
pub const SYNC_ID_DONE: &[u8; 4] = b"DONE";
pub const SYNC_ID_STAT: &[u8; 4] = b"STAT";
pub const SYNC_ID_STAT_V2: &[u8; 4] = b"STA2";
pub const SYNC_ID_LIST: &[u8; 4] = b"LIST";
pub const SYNC_ID_LIST_V2: &[u8; 4] = b"LIS2";
pub const SYNC_ID_DENT: &[u8; 4] = b"DENT";
pub const SYNC_ID_DENT_V2: &[u8; 4] = b"DNT2";
pub const SYNC_ID_QUIT: &[u8; 4] = b"QUIT";
pub const SYNC_ID_OKAY: &[u8; 4] = b"OKAY";
pub const SYNC_ID_FAIL: &[u8; 4] = b"FAIL";

/// Linux-style file mode bits of a file on a remote Android device, mirroring Kotlin's
/// `RemoteFileMode`.
#[derive(Clone, Copy, PartialEq, Eq, Hash)]
pub struct RemoteFileMode {
    mode_bits: i32,
}

impl RemoteFileMode {
    /// Bitmask for the file type bitfields (`0170000`).
    pub const S_IFMT: i32 = 0xF000;
    /// Socket (`0140000`).
    pub const S_IFSOCK: i32 = 0xC000;
    /// Symbolic link (`0120000`).
    pub const S_IFLNK: i32 = 0xA000;
    /// Regular file (`0100000`).
    pub const S_IFREG: i32 = 0x8000;
    /// Block device (`0060000`).
    pub const S_IFBLK: i32 = 0x6000;
    /// Directory (`0040000`).
    pub const S_IFDIR: i32 = 0x4000;
    /// Character device (`0020000`).
    pub const S_IFCHR: i32 = 0x2000;
    /// FIFO / named pipe (`0010000`).
    pub const S_IFIFO: i32 = 0x1000;

    /// Set-user-ID bit (`0004000`).
    pub const S_ISUID: i32 = 0x0800;
    /// Set-group-ID bit (`0002000`).
    pub const S_ISGID: i32 = 0x0400;
    /// Sticky bit (`0001000`).
    pub const S_ISVTX: i32 = 0x0200;

    /// Owner permission mask (`00700`).
    pub const S_IRWXU: i32 = 0x01C0;
    /// Owner read (`00400`).
    pub const S_IRUSR: i32 = 0x0100;
    /// Owner write (`00200`).
    pub const S_IWUSR: i32 = 0x0080;
    /// Owner execute (`00100`).
    pub const S_IXUSR: i32 = 0x0040;

    /// Group permission mask (`00070`).
    pub const S_IRWXG: i32 = 0x0038;
    /// Group read (`00040`).
    pub const S_IRGRP: i32 = 0x0020;
    /// Group write (`00020`).
    pub const S_IWGRP: i32 = 0x0010;
    /// Group execute (`00010`).
    pub const S_IXGRP: i32 = 0x0008;

    /// Others permission mask (`00007`).
    pub const S_IRWXO: i32 = 0x0007;
    /// Others read (`00004`).
    pub const S_IROTH: i32 = 0x0004;
    /// Others write (`00002`).
    pub const S_IWOTH: i32 = 0x0002;
    /// Others execute (`00001`).
    pub const S_IXOTH: i32 = 0x0001;

    /// Default fallback permissions (`0o644`, `"rw-r--r--"`).
    pub const DEFAULT: Self = Self { mode_bits: 0o644 };

    /// Creates a [`RemoteFileMode`] directly from raw Linux mode bits.
    pub const fn from_mode_bits(mode_bits: i32) -> Self {
        Self { mode_bits }
    }

    /// Parses a 9-character POSIX permission string (e.g. `"rw-r--r--"` or `"rwxr-x---"`),
    /// matching `java.nio.file.attribute.PosixFilePermissions.fromString`.
    pub fn from_posix_string(value: &str) -> Result<Self> {
        let bytes = value.as_bytes();
        if bytes.len() != 9 {
            return Err(AdbError::InvalidArgument(format!(
                "Invalid POSIX mode string \"{value}\": expected 9 characters"
            )));
        }
        const EXPECTED: [(u8, i32); 9] = [
            (b'r', RemoteFileMode::S_IRUSR),
            (b'w', RemoteFileMode::S_IWUSR),
            (b'x', RemoteFileMode::S_IXUSR),
            (b'r', RemoteFileMode::S_IRGRP),
            (b'w', RemoteFileMode::S_IWGRP),
            (b'x', RemoteFileMode::S_IXGRP),
            (b'r', RemoteFileMode::S_IROTH),
            (b'w', RemoteFileMode::S_IWOTH),
            (b'x', RemoteFileMode::S_IXOTH),
        ];
        let mut bits = 0i32;
        for (idx, &(ch, bit)) in EXPECTED.iter().enumerate() {
            match bytes[idx] {
                b if b == ch => bits |= bit,
                b'-' => {}
                _ => {
                    return Err(AdbError::InvalidArgument(format!(
                        "Invalid POSIX mode string \"{value}\" at position {idx}"
                    )));
                }
            }
        }
        Ok(Self { mode_bits: bits })
    }

    /// Reads POSIX permission bits from a local filesystem `path`, returning `None` if the path
    /// cannot be accessed.
    pub fn from_path(path: &Path) -> Option<Self> {
        let metadata = std::fs::metadata(path).ok()?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let perm_bits = (metadata.permissions().mode() & 0o777) as i32;
            Some(Self::from_mode_bits(perm_bits))
        }
        #[cfg(not(unix))]
        {
            let mut bits = Self::S_IRUSR | Self::S_IRGRP | Self::S_IROTH;
            if !metadata.permissions().readonly() {
                bits |= Self::S_IWUSR;
            }
            Some(Self::from_mode_bits(bits))
        }
    }

    /// Returns the raw Linux mode bits.
    pub const fn mode_bits(self) -> i32 {
        self.mode_bits
    }

    const fn is_file_type(self, value: i32) -> bool {
        (self.mode_bits & Self::S_IFMT) == value
    }

    pub const fn is_regular_file(self) -> bool {
        self.is_file_type(Self::S_IFREG)
    }

    pub const fn is_directory(self) -> bool {
        self.is_file_type(Self::S_IFDIR)
    }

    pub const fn is_symbolic_link(self) -> bool {
        self.is_file_type(Self::S_IFLNK)
    }

    pub const fn is_block_device(self) -> bool {
        self.is_file_type(Self::S_IFBLK)
    }

    pub const fn is_socket(self) -> bool {
        self.is_file_type(Self::S_IFSOCK)
    }

    pub const fn is_character_device(self) -> bool {
        self.is_file_type(Self::S_IFCHR)
    }

    pub const fn is_fifo(self) -> bool {
        self.is_file_type(Self::S_IFIFO)
    }

    pub const fn has_sticky_bit(self) -> bool {
        (self.mode_bits & Self::S_ISVTX) != 0
    }

    pub const fn has_set_user_id_bit(self) -> bool {
        (self.mode_bits & Self::S_ISUID) != 0
    }

    pub const fn has_set_group_id_bit(self) -> bool {
        (self.mode_bits & Self::S_ISGID) != 0
    }

    /// Single-character `ls -l` file type prefix (`-`, `d`, `l`, `c`, `b`, `p`, `s`, or `?`).
    pub const fn file_type_prefix(self) -> char {
        if self.is_regular_file() {
            '-'
        } else if self.is_directory() {
            'd'
        } else if self.is_symbolic_link() {
            'l'
        } else if self.is_character_device() {
            'c'
        } else if self.is_block_device() {
            'b'
        } else if self.is_fifo() {
            'p'
        } else if self.is_socket() {
            's'
        } else {
            '?'
        }
    }

    /// 9-character POSIX permission string (e.g. `"rwxr-x---"`).
    pub fn posix_string(self) -> String {
        const BITS: [(i32, char); 9] = [
            (RemoteFileMode::S_IRUSR, 'r'),
            (RemoteFileMode::S_IWUSR, 'w'),
            (RemoteFileMode::S_IXUSR, 'x'),
            (RemoteFileMode::S_IRGRP, 'r'),
            (RemoteFileMode::S_IWGRP, 'w'),
            (RemoteFileMode::S_IXGRP, 'x'),
            (RemoteFileMode::S_IROTH, 'r'),
            (RemoteFileMode::S_IWOTH, 'w'),
            (RemoteFileMode::S_IXOTH, 'x'),
        ];
        let mut s = String::with_capacity(9);
        for (bit, ch) in BITS {
            s.push(if (self.mode_bits & bit) != 0 { ch } else { '-' });
        }
        s
    }

    /// 10-character `ls -l` mode string (e.g. `"-rw-r--r--"`).
    pub fn long_format_string(self) -> String {
        let mut s = String::with_capacity(10);
        s.push(self.file_type_prefix());
        s.push_str(&self.posix_string());
        s
    }
}

impl Default for RemoteFileMode {
    fn default() -> Self {
        Self::DEFAULT
    }
}

impl fmt::Debug for RemoteFileMode {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "RemoteFileMode(\"{}\", 0o{:o})", self.long_format_string(), self.mode_bits)
    }
}

impl fmt::Display for RemoteFileMode {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "RemoteFileMode(\"{}\")", self.long_format_string())
    }
}

/// Timestamp representation used by ADB sync operations (seconds since Unix epoch + nanoseconds).
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Default)]
pub struct SyncFileTime {
    pub epoch_secs: i64,
    pub nanos: u32,
}

impl SyncFileTime {
    /// Unix epoch zero (`1970-01-01T00:00:00Z`).
    pub const ZERO: Self = Self { epoch_secs: 0, nanos: 0 };

    /// Creates a timestamp from whole seconds since the Unix epoch.
    pub const fn from_epoch_secs(epoch_secs: i64) -> Self {
        Self { epoch_secs, nanos: 0 }
    }

    /// Parses a 64-bit `(tv_sec: i32, tv_nsec: i32)` timespec pair matching Kotlin's
    /// `SyncConnection.parseTimeSpec`.
    pub const fn from_timespec(seconds: i32, nanos: i32) -> Self {
        let full_nanos = (seconds as i64).wrapping_mul(1_000_000_000).wrapping_add(nanos as i64);
        Self {
            epoch_secs: full_nanos.div_euclid(1_000_000_000),
            nanos: full_nanos.rem_euclid(1_000_000_000) as u32,
        }
    }

    /// Converts a [`SystemTime`] to a [`SyncFileTime`].
    pub fn from_system_time(time: SystemTime) -> Self {
        match time.duration_since(UNIX_EPOCH) {
            Ok(dur) => Self { epoch_secs: dur.as_secs() as i64, nanos: dur.subsec_nanos() },
            Err(err) => {
                let dur = err.duration();
                let secs = dur.as_secs() as i64;
                let sub = dur.subsec_nanos();
                if sub == 0 {
                    Self { epoch_secs: -secs, nanos: 0 }
                } else {
                    Self { epoch_secs: -secs - 1, nanos: 1_000_000_000 - sub }
                }
            }
        }
    }

    /// Returns milliseconds since Unix epoch, matching Java `FileTime.toMillis()`.
    pub const fn to_millis(self) -> i64 {
        self.epoch_secs.saturating_mul(1_000).saturating_add((self.nanos / 1_000_000) as i64)
    }

    /// Returns the 32-bit epoch seconds value sent in sync `DONE` packets, matching Kotlin's
    /// `AdbProtocolUtils.convertFileTimeToEpochSeconds`.
    pub const fn to_epoch_secs_i32(self) -> i32 {
        (self.to_millis() / 1_000) as i32
    }
}

/// Return value of `AdbDeviceSyncServices::stat` (`STAT` v1).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FileStat {
    pub remote_file_mode: RemoteFileMode,
    pub size: i32,
    pub last_modified: SyncFileTime,
}

impl FileStat {
    /// Returns `true` if all v1 stat fields are zero (the ADB daemon's representation of ENOENT /
    /// stat failure in `STAT` v1).
    pub const fn is_error(&self) -> bool {
        self.remote_file_mode.mode_bits() == 0
            && self.size == 0
            && self.last_modified.to_millis() == 0
    }

    /// Converts a v1 [`FileStat`] to a [`FileStatV2`] for `stat_v2` / `list_v2` fallback.
    pub const fn to_file_stat_v2(&self) -> FileStatV2 {
        FileStatV2 {
            errno: 0,
            mode: self.remote_file_mode,
            size: self.size as i64,
            last_modified_time: self.last_modified,
            last_access_time: SyncFileTime::ZERO,
            creation_time: SyncFileTime::ZERO,
            dev: 0,
            inode: 0,
            nlink: 0,
            uid: 0,
            gid: 0,
        }
    }
}

/// Return value of `AdbDeviceSyncServices::stat_v2` (`STA2` v2).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FileStatV2 {
    pub errno: i32,
    pub mode: RemoteFileMode,
    pub size: i64,
    pub last_modified_time: SyncFileTime,
    pub last_access_time: SyncFileTime,
    pub creation_time: SyncFileTime,
    pub dev: i64,
    pub inode: i64,
    pub nlink: i32,
    pub uid: i32,
    pub gid: i32,
}

impl FileStatV2 {
    /// Default fallback error `FileStatV2` (`errno = 2` / `ENOENT`) returned by `stat_v2` when
    /// falling back to `stat` v1 and the remote file does not exist.
    pub const DEFAULT_ENOENT: Self = Self {
        errno: 2,
        mode: RemoteFileMode::from_mode_bits(0),
        size: 0,
        last_modified_time: SyncFileTime::ZERO,
        last_access_time: SyncFileTime::ZERO,
        creation_time: SyncFileTime::ZERO,
        dev: 0,
        inode: 0,
        nlink: 0,
        uid: 0,
        gid: 0,
    };

    /// Returns `true` if `errno != 0`.
    pub const fn is_error(&self) -> bool {
        self.errno != 0
    }
}

/// Directory entry returned by `AdbDeviceSyncServices::list` (`LIST` / `DENT`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DirectoryEntry {
    pub file_name: String,
    pub file_stat: FileStat,
}

impl DirectoryEntry {
    /// Converts a v1 [`DirectoryEntry`] to a [`DirectoryEntryV2`] for `list_v2` fallback.
    pub fn into_v2(self) -> DirectoryEntryV2 {
        DirectoryEntryV2 { file_name: self.file_name, file_stat: self.file_stat.to_file_stat_v2() }
    }
}

/// Directory entry returned by `AdbDeviceSyncServices::list_v2` (`LIS2` / `DNT2`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DirectoryEntryV2 {
    pub file_name: String,
    pub file_stat: FileStatV2,
}

/// Options for `AdbDeviceSyncServices::list`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ListOptions {
    /// Skip `"."` and `".."` directory entries (default: `true`).
    pub skip_dot_entries: bool,
}

impl Default for ListOptions {
    fn default() -> Self {
        Self { skip_dot_entries: true }
    }
}

/// Options for `AdbDeviceSyncServices::stat_v2`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct StatV2Options {
    /// Fall back to `STAT` v1 when `stat_v2` is not in `available_features` (default: `true`).
    pub fallback_to_stat_v1: bool,
}

impl Default for StatV2Options {
    fn default() -> Self {
        Self { fallback_to_stat_v1: true }
    }
}

/// Options for `AdbDeviceSyncServices::list_v2`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ListV2Options {
    /// Skip `"."` and `".."` directory entries (default: `true`).
    pub skip_dot_entries: bool,
    /// Skip entries with `file_stat.errno != 0` (default: `true`).
    pub skip_error_entries: bool,
    /// Fall back to `LIST` v1 when `ls_v2` is not in `available_features` (default: `true`).
    pub fallback_to_list_v1: bool,
}

impl Default for ListV2Options {
    fn default() -> Self {
        Self { skip_dot_entries: true, skip_error_entries: true, fallback_to_list_v1: true }
    }
}

/// Compression algorithm used by `AdbDeviceSyncServices::send_v2`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default)]
pub enum SendV2Compression {
    /// Select LZ4 if `sendrecv_v2_lz4` is in `available_features`, otherwise uncompressed.
    #[default]
    Auto,
    /// Transfer file contents uncompressed.
    None,
    /// Compress file contents using the LZ4 frame format.
    Lz4,
}

/// Options for `AdbDeviceSyncServices::send_v2`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SendV2Options {
    /// Compression algorithm to use (default: [`SendV2Compression::Auto`]).
    pub compression: SendV2Compression,
    /// Fall back to `SEND` v1 when `sendrecv_v2` is not in `available_features` (default: `true`).
    pub fallback_to_send_v1: bool,
}

impl Default for SendV2Options {
    fn default() -> Self {
        Self { compression: SendV2Compression::Auto, fallback_to_send_v1: true }
    }
}

/// Validates a remote path length against [`REMOTE_PATH_MAX_LENGTH`] (measured in UTF-16 code units
/// to match Kotlin `String.length`).
pub fn validate_remote_path(remote_file_path: &str) -> Result<()> {
    if remote_file_path.encode_utf16().count() > REMOTE_PATH_MAX_LENGTH {
        return Err(AdbError::InvalidArgument(format!(
            "Remote paths are limited to {REMOTE_PATH_MAX_LENGTH} characters"
        )));
    }
    Ok(())
}

/// Validates `buffer_size > DATA_HEADER_SIZE` for `SEND` / `SND2` transfers.
pub fn validate_send_buffer_size(buffer_size: usize) -> Result<()> {
    if buffer_size <= DATA_HEADER_SIZE {
        return Err(AdbError::InvalidArgument(format!(
            "Buffer size ({buffer_size}) must be greater than {DATA_HEADER_SIZE} bytes"
        )));
    }
    Ok(())
}

/// Encodes a standard sync request packet: `[4-byte id][u32 LE payload len][UTF-8 payload]`.
pub fn encode_sync_request(id: &[u8; 4], payload: &str) -> Result<Vec<u8>> {
    let payload_bytes = payload.as_bytes();
    let len = u32::try_from(payload_bytes.len()).map_err(|_| {
        AdbError::InvalidArgument(format!(
            "Sync request payload too large: {} bytes",
            payload_bytes.len()
        ))
    })?;
    let mut buf = Vec::with_capacity(8 + payload_bytes.len());
    buf.extend_from_slice(id);
    buf.extend_from_slice(&len.to_le_bytes());
    buf.extend_from_slice(payload_bytes);
    Ok(buf)
}

/// Encodes a `SND2` request header:
/// `[b"SND2"][u32 LE path len][path UTF-8][b"SND2"][u32 LE mode_bits][u32 LE flags]`.
pub fn encode_send_v2_request(
    remote_file_path: &str,
    mode_bits: i32,
    flags: u32,
) -> Result<Vec<u8>> {
    let path_bytes = remote_file_path.as_bytes();
    let len = u32::try_from(path_bytes.len()).map_err(|_| {
        AdbError::InvalidArgument(format!("Sync v2 path too large: {} bytes", path_bytes.len()))
    })?;
    let mut buf = Vec::with_capacity(8 + path_bytes.len() + 12);
    buf.extend_from_slice(SYNC_ID_SEND_V2);
    buf.extend_from_slice(&len.to_le_bytes());
    buf.extend_from_slice(path_bytes);
    buf.extend_from_slice(SYNC_ID_SEND_V2);
    buf.extend_from_slice(&mode_bits.to_le_bytes());
    buf.extend_from_slice(&flags.to_le_bytes());
    Ok(buf)
}

/// Encodes the 8-byte header of a `DATA` packet (`[b"DATA"][u32 LE payload_len]`).
pub fn encode_data_header(payload_len: usize) -> Result<[u8; DATA_HEADER_SIZE]> {
    let len = u32::try_from(payload_len).map_err(|_| {
        AdbError::InvalidArgument(format!("DATA payload length exceeds u32: {payload_len}"))
    })?;
    let mut hdr = [0u8; DATA_HEADER_SIZE];
    hdr[0..4].copy_from_slice(SYNC_ID_DATA);
    hdr[4..8].copy_from_slice(&len.to_le_bytes());
    Ok(hdr)
}

/// Encodes an 8-byte `DONE` packet (`[b"DONE"][i32 LE value]`).
pub fn encode_done_request(value: i32) -> [u8; 8] {
    let mut out = [0u8; 8];
    out[0..4].copy_from_slice(SYNC_ID_DONE);
    out[4..8].copy_from_slice(&value.to_le_bytes());
    out
}

/// Decodes the 12 bytes following a `STAT` or `DENT` packet ID into a [`FileStat`].
pub fn parse_stat_payload(bytes: &[u8; 12]) -> FileStat {
    let mode = i32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]);
    let size = i32::from_le_bytes([bytes[4], bytes[5], bytes[6], bytes[7]]);
    let last_modified_secs = i32::from_le_bytes([bytes[8], bytes[9], bytes[10], bytes[11]]);
    FileStat {
        remote_file_mode: RemoteFileMode::from_mode_bits(mode),
        size,
        last_modified: SyncFileTime::from_epoch_secs(last_modified_secs as i64),
    }
}

/// Decodes the 68 bytes following a `STA2` or `DNT2` packet ID into a [`FileStatV2`].
pub fn parse_stat_v2_payload(bytes: &[u8; 68]) -> FileStatV2 {
    let errno = read_i32_le(bytes, 0);
    let dev = read_i64_le(bytes, 4);
    let inode = read_i64_le(bytes, 12);
    let mode = read_i32_le(bytes, 20);
    let nlink = read_i32_le(bytes, 24);
    let uid = read_i32_le(bytes, 28);
    let gid = read_i32_le(bytes, 32);
    let size = read_i64_le(bytes, 36);
    let atime = SyncFileTime::from_timespec(read_i32_le(bytes, 44), read_i32_le(bytes, 48));
    let mtime = SyncFileTime::from_timespec(read_i32_le(bytes, 52), read_i32_le(bytes, 56));
    let ctime = SyncFileTime::from_timespec(read_i32_le(bytes, 60), read_i32_le(bytes, 64));
    FileStatV2 {
        errno,
        mode: RemoteFileMode::from_mode_bits(mode),
        size,
        last_modified_time: mtime,
        last_access_time: atime,
        creation_time: ctime,
        dev,
        inode,
        nlink,
        uid,
        gid,
    }
}

fn read_i32_le(buf: &[u8], offset: usize) -> i32 {
    i32::from_le_bytes([buf[offset], buf[offset + 1], buf[offset + 2], buf[offset + 3]])
}

fn read_i64_le(buf: &[u8], offset: usize) -> i64 {
    i64::from_le_bytes([
        buf[offset],
        buf[offset + 1],
        buf[offset + 2],
        buf[offset + 3],
        buf[offset + 4],
        buf[offset + 5],
        buf[offset + 6],
        buf[offset + 7],
    ])
}

/// Returns the [`FrameInfo`] matching Kotlin's `SyncSendV2Handler` LZ4 frame configuration:
/// 64 KiB max block size, independent blocks, no block checksums, no content checksum, no content
/// size.
pub fn lz4_sync_frame_info() -> FrameInfo {
    FrameInfo::new()
        .block_size(BlockSize::Max64KB)
        .block_mode(BlockMode::Independent)
        .block_checksums(false)
        .content_checksum(false)
        .content_size(None)
}

/// Accumulator buffer collecting compressed LZ4 frame output before emitting fixed-size `DATA`
/// packets, mirroring Kotlin's `CompressedBytesAccumulator`.
pub(crate) struct CompressedBytesAccumulator {
    buf: Vec<u8>,
    offset: usize,
}

impl CompressedBytesAccumulator {
    const INITIAL_CAPACITY: usize = 2 * SYNC_DATA_MAX + 1024;

    pub(crate) fn new() -> Self {
        Self { buf: Vec::with_capacity(Self::INITIAL_CAPACITY), offset: 0 }
    }

    pub(crate) fn len(&self) -> usize {
        self.buf.len() - self.offset
    }

    pub(crate) fn as_slice(&self) -> &[u8] {
        &self.buf[self.offset..]
    }

    pub(crate) fn consume(&mut self, count: usize) {
        let clamped = count.min(self.len());
        self.offset += clamped;
        if self.offset == self.buf.len() {
            self.buf.clear();
            self.offset = 0;
        }
    }
}

impl io::Write for CompressedBytesAccumulator {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        if self.offset > 0 && self.buf.len() + data.len() > self.buf.capacity() {
            let remaining = self.len();
            self.buf.copy_within(self.offset.., 0);
            self.buf.truncate(remaining);
            self.offset = 0;
        }
        self.buf.extend_from_slice(data);
        Ok(data.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}
