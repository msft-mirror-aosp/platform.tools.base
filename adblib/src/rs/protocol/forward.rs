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

//! Sans-IO parser for `host:list-forward`.

use crate::types::{ErrorLine, ForwardSocketInfo, ForwardSocketList, SocketSpec};

/// Parses the output of `host:list-forward`, matching Kotlin's `ForwardSocketListParser`.
pub fn parse_forward_socket_list(input: &str) -> ForwardSocketList {
    let mut entries = Vec::new();
    let mut errors = Vec::new();
    if input.is_empty() {
        return ForwardSocketList::new(entries, errors);
    }

    for (line_index, line) in input.split('\n').enumerate() {
        if line.is_empty() {
            continue;
        }
        match find_three_space_separated_tokens(line) {
            Some((serial, local, remote)) => {
                entries.push(ForwardSocketInfo {
                    device_serial: serial.to_string(),
                    local: SocketSpec::from_query_string(local),
                    remote: SocketSpec::from_query_string(remote),
                });
            }
            None => {
                errors.push(ErrorLine {
                    message: "Forward line format is not recognized".to_string(),
                    line_index,
                    raw_line_text: line.to_string(),
                });
            }
        }
    }

    ForwardSocketList::new(entries, errors)
}

/// Matches Kotlin's `Regex("([^ ]+) ([^ ]+) ([^ ]+)").find(line)`.
pub(crate) fn find_three_space_separated_tokens(line: &str) -> Option<(&str, &str, &str)> {
    let bytes = line.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b' ' {
            i += 1;
            continue;
        }
        let s1_start = i;
        while i < bytes.len() && bytes[i] != b' ' {
            i += 1;
        }
        let s1_end = i;
        if i >= bytes.len() || bytes[i] != b' ' {
            break;
        }
        let after_sp1 = i + 1;
        if after_sp1 >= bytes.len() || bytes[after_sp1] == b' ' {
            i = after_sp1;
            continue;
        }
        let s2_start = after_sp1;
        let mut j = s2_start;
        while j < bytes.len() && bytes[j] != b' ' {
            j += 1;
        }
        let s2_end = j;
        if j >= bytes.len() || bytes[j] != b' ' {
            i = j;
            continue;
        }
        let after_sp2 = j + 1;
        if after_sp2 >= bytes.len() || bytes[after_sp2] == b' ' {
            i = s2_start;
            continue;
        }
        let s3_start = after_sp2;
        let mut k = s3_start;
        while k < bytes.len() && bytes[k] != b' ' {
            k += 1;
        }
        return Some((&line[s1_start..s1_end], &line[s2_start..s2_end], &line[s3_start..k]));
    }
    None
}
