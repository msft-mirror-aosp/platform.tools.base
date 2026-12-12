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

//! Direct gitignore-style glob matcher matching `GlobToRegex.kt` semantics
//! without any external regex crate.

use std::fmt;

/// Maximum nested brace depth (`{a,{b,...}}`) allowed in a glob pattern.
const MAX_BRACE_DEPTH: usize = 64;

/// Error returned when a glob pattern has invalid syntax (e.g., unclosed `[` or `{`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct GlobError {
    pub pattern: String,
    pub message: String,
}

impl fmt::Display for GlobError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "Invalid glob pattern '{}': {}", self.pattern, self.message)
    }
}

impl std::error::Error for GlobError {}

/// A compiled gitignore-style glob matcher backed by a linear-time Thompson NFA.
#[derive(Debug, Clone)]
pub struct GlobMatcher {
    states: Vec<State>,
    start: usize,
    case_sensitive: bool,
}

#[derive(Debug, Clone)]
enum State {
    Match,
    Jump(usize),
    Split(usize, usize),
    Literal(char, usize),
    AnyNonNewline(usize),
    AnyNonSlash(usize),
    CharClass { negated: bool, items: Vec<ClassItem>, next: usize },
}

#[derive(Debug, Clone)]
enum ClassItem {
    Single(char),
    Range(char, char),
}

/// Convenience helper: compiles `pattern` (case-sensitive) and tests `input`.
pub fn glob_match(pattern: &str, input: &str) -> Result<bool, GlobError> {
    Ok(GlobMatcher::new(pattern)?.matches(input))
}

impl GlobMatcher {
    /// Compiles a case-sensitive gitignore-style glob pattern.
    pub fn new(pattern: &str) -> Result<Self, GlobError> {
        Self::with_case_sensitivity(pattern, true)
    }

    /// Compiles a gitignore-style glob pattern with configurable case sensitivity.
    pub fn with_case_sensitivity(pattern: &str, case_sensitive: bool) -> Result<Self, GlobError> {
        let mut p = pattern.trim();

        let mut anchored = false;
        if let Some(rest) = p.strip_prefix('/') {
            anchored = true;
            p = rest;
        }

        let has_slash = p.trim_end_matches('/').contains('/');
        if has_slash && !p.starts_with("**/") {
            anchored = true;
        }

        if let Some(rest) = p.strip_prefix("**/") {
            anchored = false;
            p = rest;
        }

        let chars: Vec<char> = p.chars().collect();
        let mut compiler = Compiler {
            original_pattern: pattern.to_string(),
            chars,
            pos: 0,
            states: Vec::new(),
            brace_depth: 0,
        };

        let body = compiler.compile_alternation(false)?;
        if compiler.pos < compiler.chars.len() {
            return Err(GlobError {
                pattern: pattern.to_string(),
                message: format!("Unexpected '{}' in glob pattern", compiler.chars[compiler.pos]),
            });
        }

        let full = if anchored {
            body
        } else {
            // Prepend `(?:.*/)?`
            let prefix = compiler.compile_optional_dir_prefix();
            compiler.concat(prefix, body)
        };

        let match_state = compiler.push(State::Match);
        compiler.patch(full.outs, match_state);

        Ok(Self { states: compiler.states, start: full.start, case_sensitive })
    }

    /// Returns `true` if the entire `input` matches this glob pattern.
    pub fn matches(&self, input: &str) -> bool {
        let num_states = self.states.len();
        let mut visited = vec![0u32; num_states];
        let mut gen_id: u32 = 1;
        let mut current = Vec::new();
        let mut next = Vec::new();
        let mut worklist = Vec::new();

        self.add_state(self.start, &mut current, &mut visited, gen_id, &mut worklist);

        for ch in input.chars() {
            gen_id = gen_id.wrapping_add(1);
            if gen_id == 0 {
                visited.fill(0);
                gen_id = 1;
            }
            next.clear();

            for &state_idx in &current {
                match &self.states[state_idx] {
                    State::Literal(expected, target) => {
                        if self.chars_equal(*expected, ch) {
                            self.add_state(*target, &mut next, &mut visited, gen_id, &mut worklist);
                        }
                    }
                    State::AnyNonNewline(target) => {
                        if ch != '\n' && ch != '\r' {
                            self.add_state(*target, &mut next, &mut visited, gen_id, &mut worklist);
                        }
                    }
                    State::AnyNonSlash(target) => {
                        if ch != '/' {
                            self.add_state(*target, &mut next, &mut visited, gen_id, &mut worklist);
                        }
                    }
                    State::CharClass { negated, items, next: target } => {
                        let matched = self.matches_class(items, ch);
                        if matched != *negated {
                            self.add_state(*target, &mut next, &mut visited, gen_id, &mut worklist);
                        }
                    }
                    State::Match | State::Jump(_) | State::Split(_, _) => {}
                }
            }

            std::mem::swap(&mut current, &mut next);
            if current.is_empty() {
                return false;
            }
        }

        current.iter().any(|&idx| matches!(self.states[idx], State::Match))
    }

    fn add_state(
        &self,
        start_idx: usize,
        list: &mut Vec<usize>,
        visited: &mut [u32],
        gen_id: u32,
        worklist: &mut Vec<usize>,
    ) {
        worklist.clear();
        worklist.push(start_idx);
        while let Some(idx) = worklist.pop() {
            if visited[idx] == gen_id {
                continue;
            }
            visited[idx] = gen_id;
            match self.states[idx] {
                State::Jump(target) => worklist.push(target),
                State::Split(a, b) => {
                    worklist.push(b);
                    worklist.push(a);
                }
                _ => list.push(idx),
            }
        }
    }

    fn chars_equal(&self, a: char, b: char) -> bool {
        if self.case_sensitive {
            a == b
        } else if a.is_ascii() && b.is_ascii() {
            a.eq_ignore_ascii_case(&b)
        } else {
            a.to_lowercase().eq(b.to_lowercase())
        }
    }

    fn matches_class(&self, items: &[ClassItem], ch: char) -> bool {
        for item in items {
            match *item {
                ClassItem::Single(c) => {
                    if self.chars_equal(c, ch) {
                        return true;
                    }
                }
                ClassItem::Range(lo, hi) => {
                    if self.case_sensitive {
                        if ch >= lo && ch <= hi {
                            return true;
                        }
                    } else {
                        if ch >= lo && ch <= hi {
                            return true;
                        }
                        if ch.is_ascii() && lo.is_ascii() && hi.is_ascii() {
                            let c_low = ch.to_ascii_lowercase();
                            let c_up = ch.to_ascii_uppercase();
                            if (c_low >= lo && c_low <= hi) || (c_up >= lo && c_up <= hi) {
                                return true;
                            }
                        } else {
                            let lo_l = lo.to_lowercase().next().unwrap_or(lo);
                            let hi_l = hi.to_lowercase().next().unwrap_or(hi);
                            let c_l = ch.to_lowercase().next().unwrap_or(ch);
                            if c_l >= lo_l && c_l <= hi_l {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        false
    }
}

struct Frag {
    start: usize,
    outs: Vec<OutPtr>,
}

#[derive(Clone, Copy)]
enum OutPtr {
    Jump(usize),
    SplitB(usize),
    Next(usize),
}

struct Compiler {
    original_pattern: String,
    chars: Vec<char>,
    pos: usize,
    states: Vec<State>,
    brace_depth: usize,
}

impl Compiler {
    fn push(&mut self, state: State) -> usize {
        let idx = self.states.len();
        self.states.push(state);
        idx
    }

    fn patch(&mut self, outs: Vec<OutPtr>, target: usize) {
        for out in outs {
            match out {
                OutPtr::Jump(idx) => {
                    if let State::Jump(t) = &mut self.states[idx] {
                        *t = target;
                    }
                }
                OutPtr::SplitB(idx) => {
                    if let State::Split(_, b) = &mut self.states[idx] {
                        *b = target;
                    }
                }
                OutPtr::Next(idx) => match &mut self.states[idx] {
                    State::Literal(_, t)
                    | State::AnyNonNewline(t)
                    | State::AnyNonSlash(t)
                    | State::CharClass { next: t, .. } => *t = target,
                    _ => {}
                },
            }
        }
    }

    fn empty_frag(&mut self) -> Frag {
        let idx = self.push(State::Jump(0));
        Frag { start: idx, outs: vec![OutPtr::Jump(idx)] }
    }

    fn concat(&mut self, a: Frag, b: Frag) -> Frag {
        self.patch(a.outs, b.start);
        Frag { start: a.start, outs: b.outs }
    }

    fn alternate(&mut self, mut branches: Vec<Frag>) -> Frag {
        if branches.is_empty() {
            return self.empty_frag();
        }
        if branches.len() == 1 {
            return branches.pop().unwrap();
        }
        let mut iter = branches.into_iter();
        let mut acc = iter.next().unwrap();
        for branch in iter {
            let split = self.push(State::Split(acc.start, branch.start));
            let mut outs = acc.outs;
            outs.extend(branch.outs);
            acc = Frag { start: split, outs };
        }
        acc
    }

    fn optional(&mut self, inner: Frag) -> Frag {
        let split = self.push(State::Split(inner.start, 0));
        let mut outs = inner.outs;
        outs.push(OutPtr::SplitB(split));
        Frag { start: split, outs }
    }

    fn zero_or_more(&mut self, inner: Frag) -> Frag {
        let split = self.push(State::Split(inner.start, 0));
        self.patch(inner.outs, split);
        Frag { start: split, outs: vec![OutPtr::SplitB(split)] }
    }

    fn one_or_more(&mut self, inner: Frag) -> Frag {
        let split = self.push(State::Split(inner.start, 0));
        self.patch(inner.outs, split);
        Frag { start: inner.start, outs: vec![OutPtr::SplitB(split)] }
    }

    fn literal(&mut self, c: char) -> Frag {
        let idx = self.push(State::Literal(c, 0));
        Frag { start: idx, outs: vec![OutPtr::Next(idx)] }
    }

    fn any_non_newline(&mut self) -> Frag {
        let idx = self.push(State::AnyNonNewline(0));
        Frag { start: idx, outs: vec![OutPtr::Next(idx)] }
    }

    fn any_non_slash(&mut self) -> Frag {
        let idx = self.push(State::AnyNonSlash(0));
        Frag { start: idx, outs: vec![OutPtr::Next(idx)] }
    }

    /// Compiles `(?:.*/)?`
    fn compile_optional_dir_prefix(&mut self) -> Frag {
        let dot = self.any_non_newline();
        let dot_star = self.zero_or_more(dot);
        let slash = self.literal('/');
        let dir = self.concat(dot_star, slash);
        self.optional(dir)
    }

    fn starts_with(&self, s: &str) -> bool {
        let target: Vec<char> = s.chars().collect();
        self.pos + target.len() <= self.chars.len()
            && self.chars[self.pos..self.pos + target.len()] == target[..]
    }

    fn compile_alternation(&mut self, in_braces: bool) -> Result<Frag, GlobError> {
        let mut branches = Vec::new();
        branches.push(self.compile_sequence(in_braces)?);
        while self.pos < self.chars.len() && self.chars[self.pos] == ',' {
            self.pos += 1;
            branches.push(self.compile_sequence(in_braces)?);
        }
        Ok(self.alternate(branches))
    }

    fn compile_sequence(&mut self, in_braces: bool) -> Result<Frag, GlobError> {
        let mut acc: Option<Frag> = None;

        while self.pos < self.chars.len() {
            let c = self.chars[self.pos];
            if c == ',' || (in_braces && c == '}') {
                break;
            }
            if !in_braces && c == '}' {
                return Err(GlobError {
                    pattern: self.original_pattern.clone(),
                    message: "Unmatched '}' in glob pattern".to_string(),
                });
            }

            let frag = if self.starts_with("/**/") {
                self.pos += 4;
                // (?:/|/.+/)
                let slash_only = self.literal('/');
                let s1 = self.literal('/');
                let dot = self.any_non_newline();
                let dot_plus = self.one_or_more(dot);
                let s2 = self.literal('/');
                let mid = self.concat(s1, dot_plus);
                let slash_mid_slash = self.concat(mid, s2);
                self.alternate(vec![slash_only, slash_mid_slash])
            } else if self.starts_with("/**") && self.pos + 3 == self.chars.len() {
                self.pos += 3;
                // (?:/.*)?
                let s = self.literal('/');
                let dot = self.any_non_newline();
                let dot_star = self.zero_or_more(dot);
                let slash_any = self.concat(s, dot_star);
                self.optional(slash_any)
            } else if self.starts_with("**") {
                self.pos += 2;
                let dot = self.any_non_newline();
                self.zero_or_more(dot)
            } else if c == '*' {
                self.pos += 1;
                let ns = self.any_non_slash();
                self.zero_or_more(ns)
            } else if c == '?' {
                self.pos += 1;
                self.any_non_slash()
            } else if c == '{' {
                if self.brace_depth >= MAX_BRACE_DEPTH {
                    return Err(GlobError {
                        pattern: self.original_pattern.clone(),
                        message: "Glob brace nesting depth exceeds maximum limit".to_string(),
                    });
                }
                self.brace_depth += 1;
                self.pos += 1;
                let inner = self.compile_alternation(true)?;
                self.brace_depth -= 1;
                if self.pos >= self.chars.len() || self.chars[self.pos] != '}' {
                    return Err(GlobError {
                        pattern: self.original_pattern.clone(),
                        message: "Unclosed '{' in glob pattern".to_string(),
                    });
                }
                self.pos += 1;
                inner
            } else if c == '[' {
                self.compile_char_class()?
            } else if c == '\\' && self.pos + 1 < self.chars.len() {
                let next = self.chars[self.pos + 1];
                self.pos += 2;
                if matches!(next, '*' | '?' | '[' | ']' | '\\') {
                    self.literal(next)
                } else if next == '{' {
                    // GlobToRegex.kt emits `\\{`, which Java Pattern.compile rejects as an
                    // illegal repetition. Match Kotlin by rejecting it as an invalid glob.
                    return Err(GlobError {
                        pattern: self.original_pattern.clone(),
                        message: "Escaped '{' is invalid in glob pattern".to_string(),
                    });
                } else {
                    // Matches GlobToRegex.kt: sb.append("\\\\").append(next)
                    let bs = self.literal('\\');
                    let ch = self.literal(next);
                    self.concat(bs, ch)
                }
            } else {
                self.pos += 1;
                self.literal(c)
            };

            acc = Some(match acc {
                Some(prev) => self.concat(prev, frag),
                None => frag,
            });
        }

        Ok(acc.unwrap_or_else(|| self.empty_frag()))
    }

    fn compile_char_class(&mut self) -> Result<Frag, GlobError> {
        self.pos += 1; // consume '['
        let negated = if self.pos < self.chars.len() && self.chars[self.pos] == '^' {
            self.pos += 1;
            true
        } else {
            false
        };

        let mut items = Vec::new();
        let mut closed = false;

        while self.pos < self.chars.len() {
            let c = self.chars[self.pos];
            if c == ']' {
                if items.is_empty() {
                    // Matches Java Pattern.compile rejecting empty `[]` / `[]a]` classes.
                    return Err(GlobError {
                        pattern: self.original_pattern.clone(),
                        message: "Empty character class '[]' in glob pattern".to_string(),
                    });
                }
                self.pos += 1;
                closed = true;
                break;
            }
            if c == '[' {
                // Matches Java Pattern.compile rejecting nested/POSIX classes like `[[:alpha:]]`
                // produced by GlobToRegex.kt.
                return Err(GlobError {
                    pattern: self.original_pattern.clone(),
                    message: "Nested '[' inside character class is not supported".to_string(),
                });
            }
            let ch = if c == '\\' && self.pos + 1 < self.chars.len() {
                let escaped = self.chars[self.pos + 1];
                self.pos += 2;
                escaped
            } else {
                self.pos += 1;
                c
            };

            // Check for range `ch-end` when `-` is followed by a char other than `]`.
            if self.pos + 1 < self.chars.len()
                && self.chars[self.pos] == '-'
                && self.chars[self.pos + 1] != ']'
            {
                self.pos += 1; // consume '-'
                let end = if self.chars[self.pos] == '\\' && self.pos + 1 < self.chars.len() {
                    let escaped = self.chars[self.pos + 1];
                    self.pos += 2;
                    escaped
                } else {
                    let e = self.chars[self.pos];
                    self.pos += 1;
                    e
                };
                if ch > end {
                    return Err(GlobError {
                        pattern: self.original_pattern.clone(),
                        message: format!("Invalid character range '{ch}-{end}'"),
                    });
                }
                items.push(ClassItem::Range(ch, end));
            } else {
                items.push(ClassItem::Single(ch));
            }
        }

        if !closed {
            return Err(GlobError {
                pattern: self.original_pattern.clone(),
                message: "Unclosed '[' in glob pattern".to_string(),
            });
        }

        let idx = self.push(State::CharClass { negated, items, next: 0 });
        Ok(Frag { start: idx, outs: vec![OutPtr::Next(idx)] })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn simple_filename_unanchored_matches_any_directory() {
        let m = GlobMatcher::new("*.kt").unwrap();
        assert!(m.matches("Main.kt"));
        assert!(m.matches("src/main/Main.kt"));
        assert!(m.matches("a/b/c/Main.kt"));
        assert!(!m.matches("Main.java"));
        assert!(!m.matches("Main.kt.bak"));
    }

    #[test]
    fn leading_slash_anchors_to_root() {
        let m = GlobMatcher::new("/*.kt").unwrap();
        assert!(m.matches("Main.kt"));
        assert!(!m.matches("src/Main.kt"));
    }

    #[test]
    fn internal_slash_anchors_to_root() {
        let m = GlobMatcher::new("src/*.kt").unwrap();
        assert!(m.matches("src/Main.kt"));
        assert!(!m.matches("app/src/Main.kt"));
        assert!(!m.matches("src/sub/Main.kt"));
    }

    #[test]
    fn leading_double_star_slash_unanchors() {
        let m = GlobMatcher::new("**/src/*.kt").unwrap();
        assert!(m.matches("src/Main.kt"));
        assert!(m.matches("app/src/Main.kt"));
        assert!(m.matches("a/b/src/Main.kt"));
        assert!(!m.matches("src/sub/Main.kt"));
    }

    #[test]
    fn middle_double_star_slash_matches_zero_or_more_dirs() {
        let m = GlobMatcher::new("a/**/b").unwrap();
        assert!(m.matches("a/b"));
        assert!(m.matches("a/x/b"));
        assert!(m.matches("a/x/y/z/b"));
        assert!(!m.matches("x/a/b"));
        assert!(!m.matches("ab"));
    }

    #[test]
    fn trailing_slash_double_star_matches_dir_and_children() {
        let m = GlobMatcher::new("build/**").unwrap();
        assert!(m.matches("build"));
        assert!(m.matches("build/"));
        assert!(m.matches("build/a.txt"));
        assert!(m.matches("build/a/b/c.txt"));
        assert!(!m.matches("mybuild/a.txt"));
        assert!(!m.matches("app/build/a.txt"));
    }

    #[test]
    fn bare_double_star_matches_everything() {
        let m = GlobMatcher::new("**").unwrap();
        assert!(m.matches(""));
        assert!(m.matches("a"));
        assert!(m.matches("a/b/c.kt"));
    }

    #[test]
    fn question_mark_matches_single_non_slash() {
        let m = GlobMatcher::new("file?.txt").unwrap();
        assert!(m.matches("file1.txt"));
        assert!(m.matches("dir/fileA.txt"));
        assert!(!m.matches("file.txt"));
        assert!(!m.matches("file12.txt"));
        assert!(!m.matches("file/.txt"));
    }

    #[test]
    fn brace_alternation_and_nested_braces() {
        let m = GlobMatcher::new("*.{kt,java,xml}").unwrap();
        assert!(m.matches("Main.kt"));
        assert!(m.matches("src/Main.java"));
        assert!(m.matches("res/strings.xml"));
        assert!(!m.matches("Main.rs"));

        let nested = GlobMatcher::new("src/{main,test}/{kt,java}/*.{kt,java}").unwrap();
        assert!(nested.matches("src/main/kt/Foo.kt"));
        assert!(nested.matches("src/test/java/Bar.java"));
        assert!(!nested.matches("src/other/kt/Foo.kt"));
    }

    #[test]
    fn character_classes_and_negation() {
        let m = GlobMatcher::new("file[0-9].txt").unwrap();
        assert!(m.matches("file0.txt"));
        assert!(m.matches("file9.txt"));
        assert!(!m.matches("filea.txt"));

        let neg = GlobMatcher::new("file[^0-9].txt").unwrap();
        assert!(neg.matches("filea.txt"));
        assert!(!neg.matches("file5.txt"));
    }

    #[test]
    fn backslash_escaping_matches_glob_to_regex() {
        let m = GlobMatcher::new(r"a\*b\?c\[d\]e\\f").unwrap();
        assert!(m.matches(r"a*b?c[d]e\f"));
        assert!(!m.matches("axbycde\\f"));

        // Escaping non-special char keeps the backslash (matching GlobToRegex.kt).
        let other = GlobMatcher::new(r"a\nb").unwrap();
        assert!(other.matches(r"a\nb"));
        assert!(!other.matches("anb"));
    }

    #[test]
    fn regex_metacharacters_are_literal() {
        let m = GlobMatcher::new("a+b(c)$^|.txt").unwrap();
        assert!(m.matches("a+b(c)$^|.txt"));
        assert!(!m.matches("aab(c)$^|.txt"));
    }

    #[test]
    fn case_sensitivity() {
        let cs = GlobMatcher::with_case_sensitivity("*.KT", true).unwrap();
        assert!(cs.matches("Main.KT"));
        assert!(!cs.matches("Main.kt"));

        let ci = GlobMatcher::with_case_sensitivity("*.KT", false).unwrap();
        assert!(ci.matches("Main.KT"));
        assert!(ci.matches("Main.kt"));
        assert!(ci.matches("src/Main.Kt"));

        let ci_class = GlobMatcher::with_case_sensitivity("[a-c].txt", false).unwrap();
        assert!(ci_class.matches("A.txt"));
        assert!(ci_class.matches("b.txt"));
        assert!(!ci_class.matches("D.txt"));
    }

    #[test]
    fn invalid_glob_patterns_return_error() {
        assert!(GlobMatcher::new("foo[abc").is_err());
        assert!(GlobMatcher::new("foo{a,b").is_err());
        assert!(GlobMatcher::new("foo}bar").is_err());
        assert!(GlobMatcher::new("foo[z-a]").is_err());
        assert!(GlobMatcher::new("[]").is_err());
        assert!(GlobMatcher::new("[]a]").is_err());
        assert!(GlobMatcher::new("[[:alpha:]]").is_err());
        assert!(GlobMatcher::new(r"\{").is_err());
        assert!(GlobMatcher::new(r"\{a,b\}").is_err());
        let deep =
            format!("{}a{}", "{".repeat(MAX_BRACE_DEPTH + 2), "}".repeat(MAX_BRACE_DEPTH + 2));
        assert!(GlobMatcher::new(&deep).is_err());
    }

    #[test]
    fn leading_whitespace_trimmed() {
        assert!(glob_match("  *.kt  ", "src/App.kt").unwrap());
    }

    #[test]
    fn leading_slash_double_star_slash_unanchors() {
        let m = GlobMatcher::new("/**/foo.kt").unwrap();
        assert!(m.matches("foo.kt"));
        assert!(m.matches("a/foo.kt"));
        assert!(m.matches("a/b/foo.kt"));
    }

    #[test]
    fn multiple_middle_double_stars() {
        let m = GlobMatcher::new("a/**/b/**/c").unwrap();
        assert!(m.matches("a/b/c"));
        assert!(m.matches("a/x/b/c"));
        assert!(m.matches("a/b/y/c"));
        assert!(m.matches("a/x/y/b/z/w/c"));
        assert!(!m.matches("a/b/d"));
    }

    #[test]
    fn char_class_escaped_bracket_and_literal_dash() {
        let m = GlobMatcher::new(r"a[x\]y]b").unwrap();
        assert!(m.matches("axb"));
        assert!(m.matches("a]b"));
        assert!(m.matches("ayb"));
        assert!(!m.matches("azb"));

        let dash = GlobMatcher::new("a[a-]b").unwrap();
        assert!(dash.matches("aab"));
        assert!(dash.matches("a-b"));
        assert!(!dash.matches("abb"));
    }

    #[test]
    fn trailing_slash_and_empty_pattern() {
        let dir = GlobMatcher::new("build/").unwrap();
        assert!(dir.matches("build/"));
        assert!(dir.matches("app/build/"));
        assert!(!dir.matches("build/out"));

        let empty = GlobMatcher::new("").unwrap();
        assert!(empty.matches(""));
        assert!(empty.matches("a/"));
        assert!(!empty.matches("a"));
    }
}
