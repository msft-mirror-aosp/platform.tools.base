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

//! Device screenshot capture (`screencap -p [-d <display_id>]`), mirroring Kotlin
//! `CaptureScreenshot.kt`.

use std::io;

use adblib::{AdbDeviceServices, AdbError, CancelHandle, DeviceSelector};

use crate::error::{Result, ToolsError};

const PNG_SIGNATURE: &[u8; 8] = b"\x89PNG\r\n\x1a\n";

/// Builds the `screencap` command string for the given options.
pub fn build_screen_cap_command(png_encoding: bool, physical_display_id: Option<i64>) -> String {
    let mut cmd = String::from("screencap");
    if png_encoding {
        cmd.push_str(" -p");
    }
    if let Some(display_id) = physical_display_id {
        cmd.push_str(&format!(" -d {display_id}"));
    }
    cmd
}

/// Captures a PNG screenshot from `device` via `screencap -p [-d <physical_display_id>]`.
///
/// Validates the PNG container structure (signature, chunk framing, CRC32, `IHDR`, and `IEND`)
/// and returns [`AdbError::Io`] on unrecognized or corrupt image bytes, or
/// [`AdbError::DeviceFail`] if `screencap` exits with a non-zero exit code.
pub fn screen_cap_png(
    device_services: &AdbDeviceServices<'_>,
    device: &DeviceSelector,
    physical_display_id: Option<i64>,
    buffer_size: Option<usize>,
) -> Result<Vec<u8>> {
    screen_cap_png_with_cancel(
        device_services,
        device,
        physical_display_id,
        buffer_size,
        &CancelHandle::new(),
    )
}

/// Cancellable variant of [`screen_cap_png`].
pub fn screen_cap_png_with_cancel(
    device_services: &AdbDeviceServices<'_>,
    device: &DeviceSelector,
    physical_display_id: Option<i64>,
    buffer_size: Option<usize>,
    cancel: &CancelHandle,
) -> Result<Vec<u8>> {
    let command = build_screen_cap_command(true, physical_display_id);
    let mut cmd =
        device_services.shell_command(device, command.clone()).with_cancel(cancel.clone());
    if let Some(sz) = buffer_size
        && sz > 0
    {
        cmd = cmd.with_buffer_size(sz);
    }

    let (output, _protocol) = cmd.execute_bytes()?;
    if output.exit_code != 0 {
        let stderr = String::from_utf8_lossy(&output.stderr);
        let message = if stderr.is_empty() {
            format!("screencap exited with code: {}", output.exit_code)
        } else {
            format!("screencap exited with code: {}, {stderr}", output.exit_code)
        };
        return Err(ToolsError::Adb(AdbError::DeviceFail {
            device: device.clone(),
            service: command,
            message,
        }));
    }

    validate_png_bytes(&output.stdout)?;
    Ok(output.stdout)
}

/// Captures a PNG screenshot from `device` and writes it to `writer`.
pub fn screen_cap_to_writer(
    device_services: &AdbDeviceServices<'_>,
    device: &DeviceSelector,
    physical_display_id: Option<i64>,
    buffer_size: Option<usize>,
    writer: &mut dyn io::Write,
) -> Result<usize> {
    let png = screen_cap_png(device_services, device, physical_display_id, buffer_size)?;
    writer.write_all(&png)?;
    writer.flush()?;
    Ok(png.len())
}

/// Validates that `bytes` is a structurally sound PNG datastream (signature, `IHDR` with non-zero
/// dimensions, valid chunk boundaries & CRC32 checksums, and `IEND` terminator).
pub(crate) fn validate_png_bytes(bytes: &[u8]) -> Result<()> {
    if bytes.len() < PNG_SIGNATURE.len() || &bytes[..8] != PNG_SIGNATURE {
        return Err(invalid_png_error());
    }
    let mut pos = 8usize;
    let mut saw_ihdr = false;
    let mut saw_idat = false;
    let mut saw_iend = false;

    while pos < bytes.len() {
        if pos + 12 > bytes.len() {
            return Err(invalid_png_error());
        }
        let chunk_len =
            u32::from_be_bytes([bytes[pos], bytes[pos + 1], bytes[pos + 2], bytes[pos + 3]])
                as usize;
        let chunk_type = &bytes[pos + 4..pos + 8];
        let data_start = pos + 8;
        let data_end = data_start.checked_add(chunk_len).ok_or_else(invalid_png_error)?;
        let crc_end = data_end.checked_add(4).ok_or_else(invalid_png_error)?;
        if crc_end > bytes.len() {
            return Err(invalid_png_error());
        }

        let expected_crc = u32::from_be_bytes([
            bytes[data_end],
            bytes[data_end + 1],
            bytes[data_end + 2],
            bytes[data_end + 3],
        ]);
        let computed_crc = crc32_ieee(&bytes[pos + 4..data_end]);
        if computed_crc != expected_crc {
            return Err(invalid_png_error());
        }

        if !saw_ihdr {
            if chunk_type != b"IHDR" || chunk_len != 13 {
                return Err(invalid_png_error());
            }
            let width = u32::from_be_bytes([
                bytes[data_start],
                bytes[data_start + 1],
                bytes[data_start + 2],
                bytes[data_start + 3],
            ]);
            let height = u32::from_be_bytes([
                bytes[data_start + 4],
                bytes[data_start + 5],
                bytes[data_start + 6],
                bytes[data_start + 7],
            ]);
            if width == 0 || height == 0 {
                return Err(invalid_png_error());
            }
            saw_ihdr = true;
        } else if chunk_type == b"IDAT" {
            saw_idat = true;
        } else if chunk_type == b"IEND" {
            if chunk_len != 0 {
                return Err(invalid_png_error());
            }
            saw_iend = true;
            break;
        }
        pos = crc_end;
    }

    if !saw_ihdr || !saw_idat || !saw_iend {
        return Err(invalid_png_error());
    }
    Ok(())
}

fn invalid_png_error() -> ToolsError {
    ToolsError::Adb(AdbError::Io(io::Error::new(
        io::ErrorKind::InvalidData,
        "Unable to decode the image, probably due to unrecognized image format",
    )))
}

fn crc32_ieee(data: &[u8]) -> u32 {
    let mut crc = 0xFFFF_FFFFu32;
    for &byte in data {
        crc ^= u32::from(byte);
        for _ in 0..8 {
            let mask = (crc & 1).wrapping_neg();
            crc = (crc >> 1) ^ (0xEDB8_8320u32 & mask);
        }
    }
    !crc
}
