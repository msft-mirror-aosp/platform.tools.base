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

//! Synchronous Rust port of non-JDWP `adblib-tools`: APK Installer (`PMDriver` + `PMAbb` /
//! `PMCmd` / `PMPm` / `PMLegacy`), `CaptureScreenshot`, `ScreenRecord`, and `EmulatorConsole`.

#![forbid(unsafe_code)]

pub mod emulator_console;
pub mod error;
pub mod installer;
pub mod screen_record;
pub mod screenshot;

pub use emulator_console::{
    EmulatorCommandResult, EmulatorConsole, local_console_address, open_emulator_console,
    open_emulator_console_with_cancel,
};
pub use error::{Result, ToolsError};
pub use installer::{
    DEFAULT_INSTALL_TIMEOUT, INSTALL_APK_STAGING, InstallMetrics, InstallResult, install,
    install_with_cancel, parse_session_id, sanitize_apk_name,
};
pub use screen_record::{
    ScreenRecordOptions, ScreenRecordStopSignal, ScreenRecordingHandle, extract_error_message,
    get_screen_record_command, screen_record, screen_record_with_cancel, start_screen_record,
};
pub use screenshot::{
    build_screen_cap_command, screen_cap_png, screen_cap_png_with_cancel, screen_cap_to_writer,
};

#[cfg(test)]
mod tests {
    use std::io::{BufRead, Write};
    use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpListener, TcpStream};
    use std::thread;

    use adblib::{AdbChannel, AdbSession, CancelHandle};

    use super::*;
    use crate::emulator_console::{CrlfLineReader, read_auth_token_file, trim_quotes};
    use crate::screenshot::validate_png_bytes;

    #[test]
    fn install_result_parser_handles_success_failure_and_multiline_unknown() {
        let ok = InstallResult::parse("Success\n");
        assert!(ok.success);
        assert_eq!(ok.error_code, "");
        assert_eq!(ok.error_message, "");

        let streamed = InstallResult::parse("Success: streamed 13740091 bytes\n");
        assert!(streamed.success);

        let fail = InstallResult::parse("Failure [INSTALL_FAILED_TEST_ONLY: installPackageLI]\n");
        assert!(!fail.success);
        assert_eq!(fail.error_code, "INSTALL_FAILED_TEST_ONLY");
        assert_eq!(fail.error_message, "INSTALL_FAILED_TEST_ONLY: installPackageLI");

        let fail_no_detail = InstallResult::parse("Failure  [INSTALL_FAILED_OLDER_SDK]\n");
        assert!(!fail_no_detail.success);
        assert_eq!(fail_no_detail.error_code, "INSTALL_FAILED_OLDER_SDK");
        assert_eq!(fail_no_detail.error_message, "INSTALL_FAILED_OLDER_SDK");

        let multi = InstallResult::parse(
            "Failure [INSTALL_FAILED_VERIFICATION_FAILURE: bad]\nextra detail 1\nextra detail 2\n",
        );
        assert!(!multi.success);
        assert_eq!(multi.error_code, "INSTALL_FAILED_VERIFICATION_FAILURE");
        assert_eq!(
            multi.error_message,
            "INSTALL_FAILED_VERIFICATION_FAILURE: bad\n extra detail 1\n extra detail 2"
        );

        let unknown = InstallResult::parse("java.lang.SecurityException\nat com.android.Foo\n");
        assert!(!unknown.success);
        assert_eq!(unknown.error_code, "UNKNOWN");
        assert_eq!(
            unknown.error_message,
            "Unknown failure: 'java.lang.SecurityException'\n at com.android.Foo"
        );
    }

    #[test]
    fn parse_session_id_and_sanitize_apk_name() {
        assert_eq!(
            parse_session_id("Success: created install session [1731367907]\n").unwrap(),
            "1731367907"
        );
        assert_eq!(parse_session_id("Success: created install session []").unwrap(), "");
        let err = parse_session_id("Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE: no space]")
            .unwrap_err();
        assert!(matches!(
            err,
            ToolsError::Install { ref error_code, .. }
            if error_code == "INSTALL_FAILED_INSUFFICIENT_STORAGE"
        ));

        assert_eq!(sanitize_apk_name("my app (v1.2)-debug_01.apk"), "my_app__v1.2_-debug_01.apk");
    }

    #[test]
    fn screen_record_command_builder_and_error_extractor() {
        assert_eq!(
            get_screen_record_command(&ScreenRecordOptions::default(), "/sdcard/out.mp4"),
            "screenrecord /sdcard/out.mp4"
        );

        let opts = ScreenRecordOptions {
            video_size: Some((1280, 720)),
            bit_rate_mbps: Some(8),
            physical_display_id: Some(4619827259835644672),
            verbose: true,
            bugreport: true,
            time_limit_sec: Some(60),
        };
        assert_eq!(
            get_screen_record_command(&opts, "/sdcard/my video (1).mp4"),
            "screenrecord --display-id 4619827259835644672 --size 1280x720 --bit-rate 8000000 --time-limit 60 --verbose --bugreport /sdcard/my\\ video\\ \\(1\\).mp4"
        );

        assert_eq!(
            extract_error_message("info line\nERROR: unable to configure codec.\ntrailing\n"),
            Some("unable to configure codec".to_string())
        );
        assert_eq!(
            extract_error_message("line 1\nSomething went wrong...\n\n"),
            Some("Something went wrong".to_string())
        );
        assert_eq!(extract_error_message("\n\n"), None);
    }

    #[test]
    fn screenshot_command_and_png_validation() {
        assert_eq!(build_screen_cap_command(true, None), "screencap -p");
        assert_eq!(build_screen_cap_command(true, Some(12345)), "screencap -p -d 12345");
        assert_eq!(build_screen_cap_command(false, None), "screencap");

        assert!(validate_png_bytes(b"").is_err());
        assert!(validate_png_bytes(b"not a png").is_err());
        // Minimal valid 1x1 RGB PNG.
        let valid_png: &[u8] = &[
            0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, // signature
            0x00, 0x00, 0x00, 0x0D, b'I', b'H', b'D', b'R', // IHDR
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x02, 0x00, 0x00, 0x00, 0x90,
            0x77, 0x53, 0xDE, // IHDR CRC
            0x00, 0x00, 0x00, 0x0C, b'I', b'D', b'A', b'T', // IDAT
            0x08, 0xD7, 0x63, 0xF8, 0xCF, 0xC0, 0x00, 0x00, 0x03, 0x01, 0x01, 0x00, 0x18, 0xDD,
            0x8D, 0xB0, // IDAT CRC
            0x00, 0x00, 0x00, 0x00, b'I', b'E', b'N', b'D', // IEND
            0xAE, 0x42, 0x60, 0x82, // IEND CRC
        ];
        assert!(validate_png_bytes(valid_png).is_ok());

        // Corrupted CRC must fail validation.
        let mut bad_crc = valid_png.to_vec();
        *bad_crc.last_mut().unwrap() ^= 0x01;
        assert!(validate_png_bytes(&bad_crc).is_err());
    }

    #[test]
    fn emulator_console_parsing_quotes_and_auth_handshake() {
        assert_eq!(trim_quotes("'/tmp/.emulator_token'"), "/tmp/.emulator_token");
        assert_eq!(trim_quotes("/no/quotes"), "/no/quotes");

        let mut tmp_path = std::env::temp_dir();
        tmp_path.push(format!("adblib_tools_emu_token_{}.txt", std::process::id()));
        std::fs::write(&tmp_path, "  secret-token-42 \r\nsecond line\n").unwrap();
        assert_eq!(read_auth_token_file(&tmp_path).unwrap(), "secret-token-42");

        // Test CrlfLineReader split across arbitrary byte boundaries.
        let mut lr = CrlfLineReader::new();
        lr.push_bytes(b"line1\r");
        lr.push_bytes(b"\nline2\r\nOK\r\n");
        let listener =
            TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let addr = listener.local_addr().unwrap();
        let token_path_str = tmp_path.to_string_lossy().into_owned();

        let server = thread::spawn(move || {
            let (mut s, _) = listener.accept().unwrap();
            write!(
                s,
                "Android Console: type 'help' for a list of commands\r\n\
                 Android Console: Authentication required\r\n\
                 Android Console: type 'auth <auth_token>' to authenticate\r\n\
                 Android Console: you can find your <auth_token> in\r\n\
                 '{token_path_str}'\r\n\
                 OK\r\n"
            )
            .unwrap();
            let mut r = std::io::BufReader::new(s.try_clone().unwrap());
            let mut line = String::new();
            r.read_line(&mut line).unwrap();
            assert_eq!(line, "auth secret-token-42\r\n");
            s.write_all(b"OK\r\n").unwrap();

            line.clear();
            r.read_line(&mut line).unwrap();
            assert_eq!(line, "avd name\r\n");
            s.write_all(b"Pixel_8_API_35\r\nOK\r\n").unwrap();

            line.clear();
            r.read_line(&mut line).unwrap();
            assert_eq!(line, "badcmd\r\n");
            s.write_all(b"KO: unknown command\r\n").unwrap();
        });

        let session = AdbSession::connect_localhost(1);
        let mut console = open_emulator_console(&session, addr).unwrap();
        assert_eq!(console.avd_name().unwrap(), "Pixel_8_API_35");
        let ko = console.send_command("badcmd").unwrap();
        assert!(ko.is_error());
        assert_eq!(ko.error.as_deref(), Some("unknown command"));

        // Verify whitespace rejection in start_screen_recording without touching socket.
        assert!(matches!(
            console.start_screen_recording(
                std::path::Path::new("/tmp/has space.webm"),
                &[] as &[&str]
            ),
            Err(ToolsError::EmulatorCommand { .. })
        ));

        drop(console);
        server.join().unwrap();
        let _ = std::fs::remove_file(&tmp_path);

        // Smoke-check direct channel wrapping.
        let l2 = TcpListener::bind(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)).unwrap();
        let a2 = l2.local_addr().unwrap();
        let s2 = thread::spawn(move || {
            let (mut sock, _) = l2.accept().unwrap();
            sock.write_all(b"hello\r\nOK\r\n").unwrap();
        });
        let ch =
            AdbChannel::from_stream(TcpStream::connect(a2).unwrap(), None, CancelHandle::new())
                .unwrap();
        let mut c2 = EmulatorConsole::from_channel(ch);
        let r2 = c2.read_response().unwrap();
        assert!(r2.is_ok());
        assert_eq!(r2.output_lines, vec!["hello"]);
        s2.join().unwrap();
    }
}
