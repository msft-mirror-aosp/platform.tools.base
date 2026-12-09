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

//! Sans-IO parser for `getprop` shell command output.

use crate::types::DeviceProperty;

/// Parses `getprop` output lines into [`DeviceProperty`] entries, supporting both single-line
/// (`[name]: [value]`) and multi-line property values. Mirrors Kotlin's `DevicePropertiesParser`.
pub fn parse_device_properties<'a, I>(lines: I, remove_trailing_cr: bool) -> Vec<DeviceProperty>
where
    I: IntoIterator<Item = &'a str>,
{
    let mut iter = lines.into_iter().map(|line| {
        if remove_trailing_cr { line.strip_suffix('\r').unwrap_or(line) } else { line }
    });

    let mut result = Vec::new();
    while let Some(line) = iter.next() {
        if let Some(prop) = match_single_or_multiline(line, &mut iter) {
            result.push(prop);
        }
    }
    result
}

fn match_single_or_multiline<'a>(
    line: &'a str,
    iter: &mut impl Iterator<Item = &'a str>,
) -> Option<DeviceProperty> {
    let rest = line.strip_prefix('[')?;
    let close_bracket = rest.find(']')?;
    if close_bracket == 0 {
        // `[^]]+` requires at least 1 character for the property name.
        return None;
    }
    let name = &rest[..close_bracket];
    let after_name = &rest[close_bracket + 1..];
    let after_colon = after_name.strip_prefix(':')?;
    // Match Java regex `\s*` (`[ \t\n\x0B\f\r]*`) before opening `[`.
    let trimmed = after_colon.trim_start_matches(|c: char| c.is_ascii_whitespace() || c == '\x0B');
    let value_start = trimmed.strip_prefix('[')?;

    // Single-line: `^\[([^]]+)]:\s*\[(.*)]$`
    if let Some(single_value) = value_start.strip_suffix(']') {
        return Some(DeviceProperty { name: name.to_string(), value: single_value.to_string() });
    }

    // Multi-line: accumulate until a line matching `(.*)]$` or end of input.
    let mut value = String::from(value_start);
    for next_line in iter {
        value.push('\n');
        if let Some(end_part) = next_line.strip_suffix(']') {
            value.push_str(end_part);
            break;
        }
        value.push_str(next_line);
    }
    Some(DeviceProperty { name: name.to_string(), value })
}
