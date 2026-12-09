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

//! Sans-IO parser for `reverse:list-forward`.

use crate::protocol::forward::find_three_space_separated_tokens;
use crate::types::{ErrorLine, ReverseSocketInfo, ReverseSocketList, SocketSpec};

/// Parses the output of `reverse:list-forward`, matching Kotlin's `ReverseSocketListParser`.
pub fn parse_reverse_socket_list(input: &str) -> ReverseSocketList {
    let mut entries = Vec::new();
    let mut errors = Vec::new();
    if input.is_empty() {
        return ReverseSocketList::new(entries, errors);
    }

    for (line_index, line) in input.split('\n').enumerate() {
        if line.is_empty() {
            continue;
        }
        match find_three_space_separated_tokens(line) {
            Some((transport_name, remote, local)) => {
                entries.push(ReverseSocketInfo {
                    transport_name: transport_name.to_string(),
                    remote: SocketSpec::from_query_string(remote),
                    local: SocketSpec::from_query_string(local),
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

    ReverseSocketList::new(entries, errors)
}
