/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

//! Message sink abstraction matching `TemplateMessageSink.kt`.

use std::fmt;

/// Message severity levels, ordered from least to most severe.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum Severity {
    Debug,
    Verbose,
    Info,
    Warn,
    Error,
}

impl Severity {
    /// Returns the uppercase display label matching Kotlin `DefaultTemplateMessageSink`.
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Debug => "DEBUG",
            Self::Verbose => "VERBOSE",
            Self::Info => "INFO",
            Self::Warn => "WARN",
            Self::Error => "ERROR",
        }
    }
}

impl fmt::Display for Severity {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// A recorded message entry in [`DefaultTemplateMessageSink`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MessageEntry {
    pub severity: Severity,
    pub message: String,
}

/// A simple message sink trait used by the template engine.
pub trait TemplateMessageSink {
    /// Minimum severity level that callers should emit.
    fn output_severity(&self) -> Severity;

    /// Records a message with the given severity.
    fn message(&mut self, severity: Severity, message: &str);

    /// Returns `true` if any error-level message has been recorded.
    fn has_errors(&self) -> bool;
}

/// Emits a lazily computed message to `sink` only if `severity >= sink.output_severity()`.
///
/// Mirrors Kotlin's `inline fun TemplateMessageSink.message(severity, lazyMessage)`.
pub fn log_message<S: TemplateMessageSink + ?Sized>(
    sink: &mut S,
    severity: Severity,
    lazy_message: impl FnOnce() -> String,
) {
    if severity >= sink.output_severity() {
        let msg = lazy_message();
        sink.message(severity, &msg);
    }
}

/// Default in-memory [`TemplateMessageSink`] implementation matching `DefaultTemplateMessageSink`.
pub struct DefaultTemplateMessageSink {
    output_severity: Severity,
    messages: Vec<MessageEntry>,
    print_to_stdout: bool,
}

impl DefaultTemplateMessageSink {
    /// Creates a new sink that records messages and prints them to stdout
    /// (matching Kotlin `DefaultTemplateMessageSink`).
    pub fn new(output_severity: Severity) -> Self {
        Self { output_severity, messages: Vec::new(), print_to_stdout: true }
    }

    /// Creates a new sink that records messages without printing to stdout.
    pub fn new_silent(output_severity: Severity) -> Self {
        Self { output_severity, messages: Vec::new(), print_to_stdout: false }
    }

    /// Returns all recorded messages in order.
    pub fn messages(&self) -> &[MessageEntry] {
        &self.messages
    }
}

impl TemplateMessageSink for DefaultTemplateMessageSink {
    fn output_severity(&self) -> Severity {
        self.output_severity
    }

    fn message(&mut self, severity: Severity, message: &str) {
        let entry = MessageEntry { severity, message: message.to_string() };
        if self.print_to_stdout {
            println!("{}: {}", entry.severity.as_str(), entry.message);
        }
        self.messages.push(entry);
    }

    fn has_errors(&self) -> bool {
        self.messages.iter().any(|e| e.severity >= Severity::Error)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn severity_ordering() {
        assert!(Severity::Debug < Severity::Verbose);
        assert!(Severity::Verbose < Severity::Info);
        assert!(Severity::Info < Severity::Warn);
        assert!(Severity::Warn < Severity::Error);
    }

    #[test]
    fn lazy_logging_skips_below_threshold() {
        let mut sink = DefaultTemplateMessageSink::new_silent(Severity::Warn);
        let mut evaluated = false;
        log_message(&mut sink, Severity::Info, || {
            evaluated = true;
            "should not evaluate".to_string()
        });
        assert!(!evaluated);
        assert!(sink.messages().is_empty());
        assert!(!sink.has_errors());

        log_message(&mut sink, Severity::Warn, || "warning msg".to_string());
        assert_eq!(sink.messages().len(), 1);
        assert!(!sink.has_errors());

        log_message(&mut sink, Severity::Error, || "error msg".to_string());
        assert_eq!(sink.messages().len(), 2);
        assert!(sink.has_errors());
    }
}
