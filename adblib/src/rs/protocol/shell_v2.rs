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

//! Sans-IO Shell v2 packet framing, CR/LF stripping, streaming UTF-8 decoding, and line splitting.

use crate::types::ShellWindowSize;

/// Size in bytes of a Shell v2 packet header (1 byte kind + 4 bytes little-endian length).
pub const SHELL_PACKET_HEADER_SIZE: usize = 5;

/// Packet kind byte in ADB Shell v2 / ABB protocol frames.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum ShellV2PacketKind {
    Stdin = 0,
    Stdout = 1,
    Stderr = 2,
    ExitCode = 3,
    CloseStdin = 4,
    WindowSizeChange = 5,
    Invalid = 255,
}

impl ShellV2PacketKind {
    pub fn from_byte(id: u8) -> Self {
        match id {
            0 => Self::Stdin,
            1 => Self::Stdout,
            2 => Self::Stderr,
            3 => Self::ExitCode,
            4 => Self::CloseStdin,
            5 => Self::WindowSizeChange,
            _ => Self::Invalid,
        }
    }
}

/// Encodes a 5-byte Shell v2 packet header (`[kind: u8][payload_len: u32 LE]`).
pub fn encode_shell_v2_header(kind: ShellV2PacketKind, payload_len: u32) -> [u8; 5] {
    let len_bytes = payload_len.to_le_bytes();
    [kind as u8, len_bytes[0], len_bytes[1], len_bytes[2], len_bytes[3]]
}

/// Decodes a 5-byte Shell v2 packet header into `(kind, payload_len)`.
pub fn decode_shell_v2_header(header: [u8; 5]) -> (ShellV2PacketKind, u32) {
    let kind = ShellV2PacketKind::from_byte(header[0]);
    let len = u32::from_le_bytes([header[1], header[2], header[3], header[4]]);
    (kind, len)
}

/// Formats a [`ShellWindowSize`] as the ASCII payload expected by ADB's `WINDOW_SIZE_CHANGE` packet.
pub fn format_window_size_payload(ws: ShellWindowSize) -> String {
    format!("{}x{},{}x{}", ws.row_count, ws.column_count, ws.x_pixel_count, ws.y_pixel_count)
}

/// Streaming filter that replaces `\r\n` with `\n` across arbitrary chunk boundaries,
/// mirroring Kotlin's `StdoutByteBufferProcessor.StripCrLfProcessor`.
#[derive(Debug, Default)]
pub struct StripCrLfProcessor {
    pending_cr: bool,
}

impl StripCrLfProcessor {
    pub fn new() -> Self {
        Self::default()
    }

    /// Processes `input`, appending stripped bytes into `out`.
    pub fn process_chunk(&mut self, input: &[u8], out: &mut Vec<u8>) {
        if input.is_empty() {
            return;
        }
        out.reserve(input.len() + usize::from(self.pending_cr));

        let mut idx = 0;
        if self.pending_cr {
            self.pending_cr = false;
            if input[0] != b'\n' {
                out.push(b'\r');
            }
        }

        while idx < input.len() {
            let b = input[idx];
            if b == b'\r' {
                if idx + 1 < input.len() {
                    if input[idx + 1] == b'\n' {
                        // Drop '\r', next iteration emits '\n'.
                        idx += 1;
                        continue;
                    }
                    out.push(b'\r');
                } else {
                    self.pending_cr = true;
                }
            } else {
                out.push(b);
            }
            idx += 1;
        }
    }

    /// Flushes any trailing `\r` buffered at the end of the stream.
    pub fn finish(&mut self, out: &mut Vec<u8>) {
        if self.pending_cr {
            self.pending_cr = false;
            out.push(b'\r');
        }
    }
}

/// Streaming UTF-8 decoder that buffers split multi-byte sequences across chunk boundaries
/// and replaces malformed sequences with `"?"`, mirroring Kotlin's `AdbBufferDecoder`.
#[derive(Debug, Default)]
pub struct Utf8StreamDecoder {
    pending: Vec<u8>,
}

impl Utf8StreamDecoder {
    pub fn new() -> Self {
        Self::default()
    }

    /// Decodes `chunk` and appends valid characters (plus `"?"` for malformed bytes) to `out`.
    pub fn decode(&mut self, mut chunk: &[u8], out: &mut String) {
        if chunk.is_empty() {
            return;
        }

        // First, resolve any incomplete multi-byte sequence carried over from the previous chunk.
        while !self.pending.is_empty() && !chunk.is_empty() {
            self.pending.push(chunk[0]);
            chunk = &chunk[1..];
            match std::str::from_utf8(&self.pending) {
                Ok(s) => {
                    out.push_str(s);
                    self.pending.clear();
                }
                Err(e) => {
                    let valid = e.valid_up_to();
                    if valid > 0
                        && let Ok(s) = std::str::from_utf8(&self.pending[..valid])
                    {
                        out.push_str(s);
                    }
                    match e.error_len() {
                        Some(bad_len) => {
                            out.push('?');
                            self.pending.drain(..valid + bad_len);
                            // Re-check any remaining bytes in `self.pending` before pulling more.
                            self.drain_pending_prefix(out);
                        }
                        None => {
                            if valid > 0 {
                                self.pending.drain(..valid);
                            }
                            // Still incomplete; loop to pull next byte from `chunk`.
                        }
                    }
                }
            }
        }

        // Decode the remainder of `chunk` directly.
        while !chunk.is_empty() {
            match std::str::from_utf8(chunk) {
                Ok(s) => {
                    out.push_str(s);
                    break;
                }
                Err(e) => {
                    let valid = e.valid_up_to();
                    if valid > 0
                        && let Ok(s) = std::str::from_utf8(&chunk[..valid])
                    {
                        out.push_str(s);
                    }
                    match e.error_len() {
                        Some(bad_len) => {
                            out.push('?');
                            chunk = &chunk[valid + bad_len..];
                        }
                        None => {
                            self.pending.extend_from_slice(&chunk[valid..]);
                            break;
                        }
                    }
                }
            }
        }
    }

    fn drain_pending_prefix(&mut self, out: &mut String) {
        while !self.pending.is_empty() {
            match std::str::from_utf8(&self.pending) {
                Ok(s) => {
                    out.push_str(s);
                    self.pending.clear();
                    break;
                }
                Err(e) => {
                    let valid = e.valid_up_to();
                    if valid > 0
                        && let Ok(s) = std::str::from_utf8(&self.pending[..valid])
                    {
                        out.push_str(s);
                    }
                    match e.error_len() {
                        Some(bad_len) => {
                            out.push('?');
                            self.pending.drain(..valid + bad_len);
                        }
                        None => {
                            if valid > 0 {
                                self.pending.drain(..valid);
                            }
                            break;
                        }
                    }
                }
            }
        }
    }
}

/// Splits streaming UTF-8 text chunks on `'\n'` (`ADB_NEW_LINE`), mirroring Kotlin's `LineCollector`.
#[derive(Debug, Default)]
pub struct LineSplitter {
    partial: String,
}

impl LineSplitter {
    pub fn new() -> Self {
        Self::default()
    }

    /// Consumes `text`, pushing every `'\n'`-terminated line into `out_lines` and buffering any
    /// trailing partial line.
    pub fn push(&mut self, mut text: &str, out_lines: &mut Vec<String>) {
        while let Some(idx) = text.find('\n') {
            self.partial.push_str(&text[..idx]);
            out_lines.push(std::mem::take(&mut self.partial));
            text = &text[idx + 1..];
        }
        self.partial.push_str(text);
    }

    /// Returns the buffered trailing partial line (or `""` if none), resetting internal state.
    pub fn finish(&mut self) -> String {
        std::mem::take(&mut self.partial)
    }
}
