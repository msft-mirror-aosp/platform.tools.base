# Porting `template-engine` to Rust — Design & Implementation Plan

## TL;DR

- **Goal**: Port `tools/base/template-engine` to Rust for `android-cli`, matching Kotlin exactly. Keep the Kotlin and Rust implementations in sync over time, and test both on Linux, macOS, and Windows.
- **Step 0 – Kotlin cleanup**: Align `DryRunFileStorage.checkDestinationDirectoryIsEmpty()` with `DefaultFileStorage` (allow an existing empty directory when `overwriteExistingFiles == false`), and add path-traversal / zip `.`/`..` segment validation to `TemplateFileStorage` and `TemplateListBuilder`.
- **Step 1 – Layout & Conformance tests (Kotlin only)**: Move Kotlin sources to `src/kt/` and port the end-to-end Kotlin tests into a Python differential conformance suite driving `kotlin_harness`, keeping existing Kotlin unit tests in parallel to compare coverage, behavior, and flakiness.
- **Step 2 – Clean-room Rust conversion**: Implement `src/rs/` **by reading Kotlin `src/kt/` production code only** (never unit tests or conformance tests), wire `rust_harness`, and pass `[KOTLIN, RUST]` conformance tests plus native `rust_test` unit tests on Linux, macOS, and Windows.
- **Step 3 – `android-cli` integration**: Add Bazel visibility and integrate the Rust crate into the Rust rewrite of `android-cli` (Android Studio's `android-npw` and `lightbuild-cli` stay on Kotlin).

---

## 1. Decisions, Scope & Long-Term Fate

- **Why dual-binary conformance**: Most of the Rust port is agent-driven, where the main risk is correlated drift (agent-written Rust code and tests agreeing while diverging from Kotlin). Running identical differential tests against Kotlin and Rust prevents that.
- **Both libraries stay active**: Android Studio (`//tools/adt/idea/android-npw`) and `lightbuild-cli` remain on Kotlin `template-engine` while `android-cli` moves to Rust. The conformance suite keeps both implementations in sync.
- **Full scope**: All 38 Kotlin source files (~3,038 LOC) are in scope—JSON parsing with 0-based line numbers, `template-definition.json` schema/version validation, zip template loading (lazy `loadFromZipFile` + in-memory `loadFromZipStream`), `TemplateListBuilder`/`TemplateList`, string interpolation (lexer, parser, evaluator, all 7 method handlers), `string-replace` & `rename-file` transformations, dry-run & disk file storage (including `overwrite` and `gradlew` executable bit), `TemplateMessageSink`, and `DependencyInstaller`.

| Area | Decision |
|---|---|
| **Layout** | `tools/base/template-engine/src/kt/` (Kotlin), `tools/base/template-engine/src/rs/` (`template_engine` Rust crate), `tools/base/template-engine/conformance/`, `tools/base/template-engine/docs/rust-port-plan.md`. |
| **Toolchain & OSes** | Bazel (`rules_rust` 0.70.0, Rust 1.91.1, edition 2024) on **Linux** (x86_64, arm64), **macOS** (x86_64, arm64), **Windows** (x86_64 MSVC). |
| **Dependencies** | **Zero new crates** in `tools/base/bazel/toplevel.MODULE.bazel`. Uses existing `@crates//:zip` (`2.4.2`). Hand-written `Display`/`Error`/`From` (no proc-macros). |
| **Reusable `utils/`** | Self-contained line-tracking JSON parser (`src/rs/utils/json.rs`) and gitignore-style glob matcher (`src/rs/utils/glob.rs`) with zero dependency on `template-engine` types so they can be extracted into a shared crate later. |
| **Testing** | Layer 1: Python `py_test` differential conformance runner driving one-shot CLI binaries (`kotlin_harness` + `rust_harness`) with `--batch` mode to amortize JVM startup. Layer 2: Native `rust_test` unit tests for `utils/`, `interpolation/`, and idiomatic Rust traits. |

---

## 2. Repository & Bazel Layout

```text
tools/base/template-engine/
├── BUILD                                    # iml_module + kotlin_library (src/kt/**), rust_library (src/rs/**), rust_test
├── android.sdktools.template-engine.iml     # Updated sourceFolder -> src/kt
├── docs/
│   └── rust-port-plan.md                    # This plan
├── template-definition.schema.json          # Existing JSON schema
├── src/
│   ├── kt/com/android/template/engine/...   # Existing Kotlin sources (moved from src/com/...)
│   └── rs/
│       ├── lib.rs                           # Public API exports
│       ├── utils/                           # Zero-coupling utilities (extractable to a shared crate later)
│       │   ├── mod.rs
│       │   ├── json.rs                      # Recursive-descent JSON parser (0-based line numbers) + JSON serializer
│       │   └── glob.rs                      # Direct gitignore-style glob matcher (matches GlobToRegex.kt)
│       ├── error.rs                         # TemplateError / TemplateProcessingError (manual Display/Error/From)
│       ├── sink.rs                          # TemplateMessageSink trait + DefaultTemplateMessageSink + Severity
│       ├── dependency.rs                    # DependencyInstaller trait
│       ├── definition.rs                    # TemplateDefinition, TemplateMetadata, TemplateArgument, TemplateFile
│       ├── parser.rs                        # TemplateDefinitionParser (schema version, arguments, transformations)
│       ├── interpolation/                   # Lexer, parser, AST, evaluator + 7 method handlers
│       │   ├── mod.rs
│       │   ├── lexer.rs
│       │   ├── parser.rs
│       │   ├── evaluator.rs
│       │   └── handlers.rs                  # replace, toLower, toAndroidPackageSegment, toJavaClassName,
│       │                                    # toJavaPackageSegment, toJavaPropertyValue, toKotlinIdentifier
│       ├── transformations/                 # Transformation trait, StringReplace, RenameFile, registry
│       │   ├── mod.rs
│       │   ├── string_replace.rs
│       │   └── rename_file.rs
│       ├── storage.rs                       # DefaultFileStorage, DryRunFileStorage, FileBeforeDirectoryComparator
│       ├── zip_storage.rs                   # ZipFileTemplateStorage (via @crates//:zip)
│       ├── loader.rs                        # TemplateFileLoader, TemplateFileLoaderWithFallback
│       ├── list.rs                          # TemplateList, TemplateListBuilder
│       ├── engine.rs                        # TemplateEngine trait + TemplateEngineImpl
│       └── factory.rs                       # TemplateEngineFactory + FilterTemplateDefinitionStrategy
├── test/                                    # Existing Kotlin tests (kept in parallel initially)
└── conformance/
    ├── BUILD.bazel                          # kotlin_harness (java_binary), rust_harness (rust_binary), py_test targets
    ├── kotlin_harness/                      # Thin CLI/batch driver wrapping Kotlin tools.template-engine
    ├── rust_harness/                        # Thin CLI/batch driver wrapping Rust template_engine
    └── tests/                               # Python py_test differential suites (template_list, engine, dry_run,
                                             # zip_storage, transformations, errors)
```

---

## 3. Core Rust Architecture & API Sketch

### 3.1 Reusable `utils/` Submodule (`src/rs/utils/`)

Kept completely independent of `template-engine` domain types so it can be moved into a shared utility crate later:

- **`utils::json`** (~220–280 LOC):
  - Recursive-descent JSON parser matching Gson's `Strictness.LEGACY_STRICT` `JsonReader` (`JsonSourceParser.kt` without `END_DOCUMENT` check: leading UTF-8 BOM, raw control chars `U+0000`–`U+001F` in strings, `\'` and `\<newline>` escapes, case-insensitive `true`/`false`/`null`, lone UTF-16 surrogate escapes, trailing content after root value, root `line_number = 0` before leading blank lines — while rejecting `Strictness.LENIENT`-only syntax like comments, trailing commas, unquoted keys, and `NaN`/`Infinity`) with a maximum nesting depth bound (`MAX_DEPTH = 128`). Tracks **0-based** `line_number: usize` on every `JsonElement` (`Object`, `Array`, `String`, `Int(i64)`, `Float(f64)`, `Bool(bool)`, `Null`) matching `ToNumberPolicy.LONG_OR_DOUBLE` without reflection or `serde`.
  - Includes an iterative `to_json_string()` serializer (~40 LOC) so `rust_harness` can parse `--batch` JSON lines and emit JSON results with zero external JSON crates.
  - Preserves insertion order for object entries and reports syntax errors with line/column numbers.
- **`utils::glob`** (~180–220 LOC):
  - Non-backtracking Thompson NFA gitignore-style glob matcher ($O(N \cdot M)$ worst-case matching time, iterative state expansion, `MAX_BRACE_DEPTH = 64` nesting bound) matching `GlobToRegex.kt` (`*`, `?`, `**`, `/**/`, trailing `/**`, leading `/`, `{a,b}` brace alternation, `[abc]` / `[^a-z]` character classes, `\` escaping, anchoring rules, case sensitivity) without needing the `regex` crate.

### 3.2 Public `template_engine` API

Mirrors the small public surface used by `android-cli/create` (`TemplateEngineFactory`, `TemplateListBuilder`, `TemplateList`, `TemplateEngine`, `TemplateMessageSink`, `DependencyInstaller`):

```rust
pub trait TemplateMessageSink {
    fn output_severity(&self) -> Severity;
    fn message(&mut self, severity: Severity, message: &str);
    fn has_errors(&self) -> bool;
}

pub trait DependencyInstaller {
    fn install_android_sdk_package(&mut self, package_path: &str) -> crate::Result<()>;
}

pub struct TemplateEngineFactory { /* filter_strategy */ }

impl TemplateEngineFactory {
    pub fn default() -> Self;
    pub fn with_filter(filter: Box<dyn Fn(&TemplateDefinition) -> bool>) -> Self;
    pub fn create_template_list_builder<'a>(&self, sink: &'a mut dyn TemplateMessageSink) -> TemplateListBuilder<'a>;
    pub fn create_default_engine<'a>(
        &self,
        sink: &'a mut dyn TemplateMessageSink,
        installer: &'a mut dyn DependencyInstaller,
        destination_path_provider: Box<dyn FnOnce() -> PathBuf + 'a>,
        overwrite_existing_files: bool,
    ) -> DefaultTemplateEngine<'a>;
    pub fn create_dry_run_engine<'a>(
        &self,
        sink: &'a mut dyn TemplateMessageSink,
        destination_path_provider: Box<dyn FnOnce() -> PathBuf + 'a>,
        overwrite_existing_files: bool,
    ) -> DryRunTemplateEngine<'a>;
}
```

- **Template definitions & loaders (same as Kotlin)**: `TemplateDefinition` exposes `metadata`, `files`, `extra_files` (files under `.template/` other than `template-definition.json`), and `loader`, plus `copy_and_load_extra_files()`, `copy_and_load_template_files()`, `copy_and_load_all_files()`, and `copy_and_load_files(predicate)`. `TemplateDefinition` and `TemplateList` are `Clone + Send + Sync` (using `Arc<dyn TemplateFileLoader + Send + Sync>` and a `Mutex` inside `ZipFileTemplateStorage`, matching Kotlin's `synchronized(lock)`). `TemplateEngineFactory::create_*_engine` takes a lazy `destination_path_provider` matching Kotlin's `() -> Path`.
- **Error model (matches Kotlin's sink accumulation)**: `process_template` and `TemplateListBuilder::load_from_zip_file` / `load_from_zip_reader` record all errors and warnings into `TemplateMessageSink` and check `sink.has_errors()` between stages (stopping processing on errors, and skipping templates in `parse()` once `sink.has_errors()` is set from an earlier template's error). Internal errors use a typed `TemplateError` enum (`Processing`, `JsonParse`, `Interpolation`, `Zip`, `Io`) with hand-written `Display`/`Error`/`From` and a `concat_messages()` helper matching Kotlin's `Throwable.concatMessages()`.
- **Storage & Zip**:
  - `TemplateListBuilder` supports both `load_from_zip_file(&Path)` (lazy on-demand file loading via `ZipFileTemplateStorage`) and `load_from_zip_reader<R: Read + Seek>` / `load_from_zip_bytes(&[u8])` (in-memory loading, matching `loadFromZipStream` used by `android-cli`).
  - `DefaultFileStorage` and `DryRunFileStorage` both check that an existing destination is a directory (and empty unless `overwrite_existing_files` is set — after aligning `DryRunFileStorage` in Step 0), and reject unsafe/traversal targets (empty paths/segments, `.`/`..`, `\`, NUL bytes, leading `/`, or `:` anywhere in the path) with identical error text in both Kotlin and Rust. `DefaultFileStorage` creates parent directories, writes bytes, and adds the owner-execute bit (`mode | 0o100`) on `gradlew` / `*/gradlew` under `#[cfg(unix)]` (matching Kotlin's `PosixFilePermission.OWNER_EXECUTE`).
  - `ZipFileTemplateStorage` reads `.zip` templates via `@crates//:zip` (`ZipArchive`), preserving entry paths verbatim (no `\` rewriting or leading `/` stripping, matching Kotlin), rejecting `.`/`..` traversal entries in both load modes (matching Kotlin `ZipFile` + Step 0 stream-mode validation), treating empty files or files with no ZIP signature as 0 templates (while reporting truncated/corrupt zips as errors), and capping Rust decompression to 1 MiB header pre-allocation hint, 64 MiB per entry, and 256 MiB cumulative (intentional Rust-only zip-bomb safety cap; Kotlin has no size cap).
- **Text transformations & binary safety**:
  - `string-replace` decodes matched file bytes lossily (`String::from_utf8_lossy`, matching Kotlin's `bufferedReader()` / `String(bytes, UTF_8)` replacement behavior without throwing on non-UTF-8 bytes) and returns the **original byte slice unchanged** when `has_changes == false`, preserving CRLF vs. LF line endings and trailing newlines.
- **String Interpolation (`interpolation/`)**:
  - Direct port of `StringInterpolationLexer`, `StringInterpolationParser`, `StringInterpolationEvaluator`, and all 7 handlers (`replace`, `toLower`, `toAndroidPackageSegment`, `toJavaClassName`, `toJavaPackageSegment`, `toJavaPropertyValue`, `toKotlinIdentifier`).
  - `toJavaPropertyValue` mirrors `java.util.Properties.store(Writer, null)` value escaping (`escUnicode = false`: leading space `\ `, `=`, `:`, `#`, `!`, `\`, `\t`/`\n`/`\r`/`\f`, leaving non-ASCII UTF-8 characters unescaped).

---

## 4. Verification Strategy (2 Layers)

### Layer 1: Lightweight Dual-Binary Differential Conformance (`py_test`)

Because `template-engine` has no server, sockets, or concurrency, both harnesses are tiny CLI executables (`kotlin_harness` and `rust_harness`) that support two modes:

1. **One-shot CLI mode** (easy to run/debug manually from a shell):
   - `list --zip <path> [--zip ...] [--load-mode file|stream] [--severity <lvl>]` → prints discovered templates (metadata, arguments, errors/messages) as structured JSON to stdout.
   - `process --zip <path> [--load-mode file|stream] --template <short-name> --dest <dir> [--predefined k=v] [--arg k=v] [--dry-run] [--overwrite] [--severity <lvl>] [--fail-sdk-install <pkg>]` → processes the template and prints structured JSON to stdout (`ok`, `has_errors`, `messages[]`, `installed_sdk_packages[]`).
2. **`--batch` mode** (used by `py_test` to amortize Kotlin JVM startup across all cases in a test file):
   - Reads one JSON command line per case on stdin, writes one JSON result line per case on stdout (with `System.setOut(System.err)` redirect in `kotlin_harness` so stray prints cannot corrupt output; `rust_harness` uses `utils::json` so no `serde` crate is needed).

**What the Python `py_test` runner diffs between Kotlin and Rust for every case**:
- **Exit / error parity**: both succeed or both report `has_errors = true` with matching error categories (and matching 0-based line numbers for `template-definition.json` parse errors).
- **Output directory tree**: identical set of relative file paths, exact byte-for-byte file contents, and identical POSIX executable bits (`gradlew`) on Linux/macOS.
- **Side effects**: identical ordered list of `DependencyInstaller.installAndroidSdkPackage` calls.
- **Messages comparison contract**: exact match on `(severity, message)` across **all** severities (`Debug`, `Verbose`, `Info`, `Warn`, `Error`) for all library-authored messages (after normalizing temp-dir path prefixes and OS path separators)—Rust preserves insertion order for effective arguments (`{k=v, ...}`) and mirrors Kotlin's `TransformationDefinition` `toString()` format. Match by `(severity, error presence, line number if applicable)` for OS I/O errors, malformed-JSON syntax errors, and malformed-glob regex errors (where Kotlin embeds Java `PatternSyntaxException` text).

**Harness & oracle rules**:
- Both harnesses are mechanical pass-throughs—no retries, defaults, or error rewriting.
- In Step 1 (Kotlin only), each conformance test runs against `kotlin_harness` and asserts expected outputs/errors; in Step 2, each test runs against **both** `kotlin_harness` and `rust_harness` and asserts exact parity.
- Existing Kotlin unit tests (`tools.template-engine-test`) stay active alongside the conformance suite initially to compare code coverage, behavior, and flakiness.

### Layer 2: Native Rust Unit Tests (`rust_test`)

Covers internal pure modules and Rust-specific API ergonomics (~80 native unit tests written from `src/kt/` specs during clean-room implementation, then audited against Kotlin's `test/` coverage in a separate post-conformance pass so the clean-room boundary is preserved):
- `utils::glob` (covering all `GlobToRegex.kt` constructs including `{a,b}` and `[^...]`)
- `utils::json` (0-based line tracking, `i64`/`f64`, escapes, syntax errors)
- `interpolation` (lexer, parser, evaluator, and all 7 method handlers including `toJavaPropertyValue`)
- `FileBeforeDirectoryComparator` and `SchemaVersion`
- Idiomatic Rust trait tests (`TemplateMessageSink` lazy/severity filtering, `DependencyInstaller` error propagation, `FilterTemplateDefinitionStrategy`, `extra_files` / `copy_and_load_*`, zip cleanup).

### Coverage Breakdown (Existing 167 Kotlin `@Test`s)

| Bucket | Count | Strategy |
|---|---:|---|
| **A. End-to-end template loading, listing & processing** (`DefaultTemplateEngineTest` [7], `DryRunTemplateEngineTest` [6], `TemplateListBuilderTest` [5], `TemplateListTest` [5], `ZipFileTemplateStorageTest` [6], `DefaultFileStorageTest` [8], `StringReplaceTransformationTest` [27], `RenameFileTransformationTest` [11], `SchemaVersionTest` [3]) | 78 | **Layer 1**: Python `py_test` dual-binary conformance suite (plus extra cross-platform & edge cases). |
| **B. Pure parsers, glob, interpolation & helpers** (`GlobToRegexTest` [20], `StringInterpolation*Test` [40], `methodhandlers/*Test` [7], `JsonSourceParserTest` [8], `FileBeforeDirectoryComparatorTest` [4]) | 79 | **Layer 2**: Native Rust `#[test]` unit tests + exercised end-to-end via Layer 1. |
| **C. Overlapping/mixed cases** (e.g., Jimfs-specific or Kotlin-internal helpers) | ~10 | Covered across Layer 1 (real temp dirs) and Layer 2. |

---

## 5. Cross-Platform Requirements (Linux, macOS, Windows)

Every step must pass CI on Linux (x86_64 + arm64 cross-compile), macOS (x86_64 + arm64), and Windows (x86_64):
- **CI tags**: Every test target tagged `ci:studio-mac` / `ci:studio-mac-arm` **must** also include `"cpu:1"` (required by `studio-build-checks` `require_cpu_tags`).
- **Path separators**: Template relative paths (inside `.zip`, glob patterns, `rename-file` `source-path`/`target-path`) always use forward slashes `/`; only final disk I/O converts to OS `PathBuf`.
- **Executable bit**: `gradlew` owner-execute bit is set on Unix (`#[cfg(unix)]`) and skipped on Windows (matching `DefaultFileStorage.kt`).
- **Line endings & encodings**: Template file bytes are preserved verbatim unless transformed by `string-replace`; binary files (images, jars, etc.) must be copied without UTF-8 corruption (using `String::from_utf8_lossy` and returning original bytes if unchanged).
- **Runfiles**: Python `py_test` resolves both `kotlin_harness` and `rust_harness` via Bazel runfiles (handling `.exe` on Windows). Validate a minimal `py_test` invoking `kotlin_harness` on `studio-win` early in M2 (falling back to JUnit `kotlin_test` if `rules_python` runfiles have Windows friction).

---

## 6. Phased Implementation Plan

| Step | Milestones | Approx. Size | Outcome |
|---|---|---:|---|
| **0. Kotlin cleanup** | M0 | ~60 LOC | `DryRunFileStorage` aligned with `DefaultFileStorage`; path-traversal and zip `.`/`..` validation added with unit tests |
| **1. Layout & Conformance (Kotlin only)** | M1, M2 | ~1.5–2.0k LOC | Kotlin moved to `src/kt/`; `kotlin_harness` + Python conformance suite green on 3 OSes alongside existing Kotlin tests |
| **2. Clean-Room Rust Conversion** | M3, M4 | ~3.5–4.5k LOC | `src/rs/` (incl. `utils/json.rs`, `utils/glob.rs`) implemented from `src/kt/` only; `[KOTLIN, RUST]` conformance + native `rust_test`s green on 3 OSes |
| **3. `android-cli` Integration** | M5 | BUILD/CI only | Full CI matrix green; visibility + import verified from `android-cli` |

### Step 0 — Kotlin Prerequisite Cleanup
- **M0 (Kotlin prerequisite fixes)** — *~60 LOC, Risk: Low*. Update `DryRunFileStorage.checkDestinationDirectoryIsEmpty()` so an existing empty destination directory is accepted when `overwriteExistingFiles == false` (matching `DefaultFileStorage`), add destination path-traversal validation to `TemplateFileStorage` and `.`/`..` zip entry validation to `TemplateListBuilder`, and add Kotlin unit tests. *Exit gate*: `tools.template-engine-test` and `studio.android.sdktools.template-engine.tests` pass.

### Step 1 — Layout Reorganization & Conformance Suite (Kotlin Only)
- **M1 (Move Kotlin to `src/kt/`)** — *mechanical move, Risk: Low*. Move `src/com/...` → `src/kt/com/...`, update `BUILD` and `android.sdktools.template-engine.iml`. *Exit gate*: `tools.template-engine-test` and `studio.android.sdktools.template-engine.tests` pass.
- **M2 (Kotlin harness & Python conformance suite)** — *~1.5–2.0k LOC, ~78 Bucket A cases, Risk: Low–Medium*. Build `conformance/kotlin_harness` (CLI + `--batch`, `System.setOut(System.err)` guard) and `py_test` suites (`template_list_test.py`, `engine_test.py`, `transformations_test.py`, `storage_test.py`). *Exit gate*: all conformance targets green against Kotlin on Linux, macOS, and Windows; existing Kotlin tests kept running in parallel.

### Step 2 — Clean-Room Rust Conversion
**Clean-room rule**: Executed by a dedicated subagent that reads **only** Kotlin `src/kt/` production code—never `test/` or `conformance/tests/`—while the coordinator runs conformance tests and feeds back only failure diffs. Never weaken conformance tests to make Rust pass.
- **M3 (`utils/` + core parsing & interpolation)** — *~1.5–2.0k LOC, Risk: Low–Medium*. Implement `src/rs/utils/json.rs`, `src/rs/utils/glob.rs`, `error.rs`, `definition.rs`, `parser.rs`, `interpolation/*`, plus ~80 fresh Layer 2 native `rust_test`s written from `src/kt/` specs (post-conformance pass audits coverage against Kotlin `test/`).
- **M4 (Engine, transformations, storage, zip & `rust_harness`)** — *~2.0–2.5k LOC, Risk: Low–Medium*. Implement `transformations/*`, `storage.rs`, `zip_storage.rs`, `loader.rs`, `list.rs`, `engine.rs`, `factory.rs`, `sink.rs`, `dependency.rs`, and `conformance/rust_harness`. Enable `RUST` in all `py_test` conformance targets and add `//tools/vendor/google/android-cli:__subpackages__` visibility + `ci:studio-mac`/`ci:studio-mac-arm`/`cpu:1` tags. *Exit gate*: `[KOTLIN, RUST]` conformance + `rust_test`s green on Linux, macOS, and Windows.

### Step 3 — `android-cli` Integration
- **M5 (CI & hand-off)** — *BUILD/CI only, Risk: Low*. Confirm Linux/macOS/Windows CI matrix, add Bazel visibility for `//tools/vendor/google/android-cli:__subpackages__`, verify import from a Rust target in `android-cli`, and compare coverage/flakiness between Kotlin unit tests and conformance tests.

---

## 7. Key Risks & Mitigations

| Risk | Mitigation |
|---|---|
| Subtle glob edge-case mismatch or ReDoS between direct matcher (`utils/glob.rs`) and Java `Regex` (`GlobToRegex.kt`) | Use a linear-time Thompson NFA with iterative state expansion and `MAX_BRACE_DEPTH = 64`; port all 20 `GlobToRegexTest` cases + cross-check via conformance `string-replace` / `rename-file` selector tests. |
| JSON parse error line numbers or number formatting (`i64` vs `f64`) differing from Gson | `utils/json.rs` tracks 0-based line numbers matching Gson's `JsonReader.lineNumber` and distinguishes integers from floats; verified by `JsonSourceParserTest` ports + conformance error tests. |
| Binary file corruption during `string-replace` or zip extraction | Match Kotlin's UTF-8 decoding / selector behavior; include binary asset (e.g., PNG/icon) copy tests in conformance. |
| Windows path separator or `gradlew` permission differences | Normalize all template-internal paths to `/`; guard POSIX execute bit with `#[cfg(unix)]`; run conformance on Windows CI. |
| Moving `src/` → `src/kt/` breaking Studio `iml_module` or `android-npw` | Land M1 as a standalone mechanical CL first and verify `studio.android.sdktools.template-engine.tests` + `tools.template-engine-test` before M2. |
