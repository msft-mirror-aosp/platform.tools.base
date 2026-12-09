# Porting `adblib` and `adblib-tools` to Rust — Design & Implementation Plan

## TL;DR

- **Goal**: Port adblib/adblib-tools to Rust for android-cli, matching Kotlin exactly. Keep the Kotlin and Rust implementations in sync over time, and test both on Linux, macOS and Windows.
- **Non-goals (for now)**: JDWP, DDMS, process inventory (`processinventory`), `tcpserver` and `aiglasses` are not converted.
- **Sync I/O (deliberate deviation from Kotlin)**: Rust `adblib` uses blocking I/O and OS threads where needed (`std::net::TcpStream`, `std::thread::scope`)—no `async` and no Tokio (unlike Kotlin `adblib`'s coroutine/NIO model).
- **Step 1 – `FakeAdbServer` as a prerequisite**: turn `FakeAdbServer` into a standalone binary controlled over a proto, and prove it works by running the existing Kotlin `adblib` tests against it.
- **Step 2 – Conformance tests**: port as many Kotlin `adblib` unit tests as possible into conformance tests that drive a library binary against the fake server, starting with Kotlin `adblib` alone. Keep both the original Kotlin unit tests and the conformance tests initially to compare code coverage, behavior, and flakiness before retiring any Kotlin tests.
- **Step 3 – Rust conversion**: write the Rust crates subsystem by subsystem **by looking at Kotlin `adblib` production source code only** (never the unit tests or conformance tests), then use the conformance tests (run against both Kotlin and Rust) as a blind oracle to prove identical behavior. Also convert/add native Rust unit tests for completeness and to test idiomatic Rust code.
- **Step 4 – `android-cli` integration**: use the Rust crates in the Rust rewrite of `android-cli`; packs stay on Kotlin `adblib`.
- **Step 5 – `android-cli` dependencies (separate effort)**: once (or as) `android-cli` converts to Rust, port the other `adblib`-dependent libraries compiled into the CLI (`ui-inspector/core`, `directaccess-client`, `adb-proxy`).
- **Scale**: ~15–20k LOC of new code (~1k in Step 1 plus refactoring ~330 Kotlin tests, ~6–9k in Step 2 for conformance infrastructure and tests, ~7.5–10k in Step 3 for the Rust crates and native Rust tests).

---

## 1. Decisions, Scope & Long-Term Fate

- **Why dual-binary conformance**: Most of the Rust port is agent-driven, where the main failure mode is correlated drift (agent-written code and tests agreeing with each other while diverging from Kotlin). Running identical conformance tests against Kotlin and Rust prevents that.
- **Both libraries stay active**: Android Studio and `android-cli` packs (profiler daemon, Device Hub sidecar; §9) stay on Kotlin `adblib`, while `android-cli` moves to Rust. The conformance suite is therefore permanent infrastructure keeping both implementations in sync.
- **Non-goals**: No JDWP (`trackJdwp`, `jdwp`, `adblib-tools/debugging`), DDMS, `processinventory`, `tcpserver`, `aiglasses`; no JNI/FFI; no async/Tokio (the sans-IO `protocol/` core keeps a future async wrapper possible); no Kotlin `StateFlow`, `CoroutineScopeCache`, per-device `CoroutineScope`, or `AdbSessionHost` dispatchers.

| Area | Decision |
|---|---|
| **Crates** | `tools/base/adblib/src/rs` (`adblib`), `tools/base/adblib/rust_testing` (`adblib_testing`, `testonly`), `tools/base/adblib-tools/src/rs` (`adblib_tools`). Existing Kotlin sources live alongside under `src/kt`. |
| **Toolchain & OSes** | Bazel (`rules_rust` 0.70.0, Rust 1.91.1, edition 2024) on **Linux** (x86_64, arm64), **macOS** (x86_64, arm64), **Windows** (x86_64 MSVC). |
| **Protobuf & deps** | `@com_google_protobuf` `rust_proto_library` (validated in Day-1 spike) for the 4 ADB protos and control/harness protos. Add only `lz4_flex` (`default_features = false`, `frame` only) to `MODULE.bazel` + `//tools/base/bazel:Cargo.lockfile`. Use existing `@crates//:log`. No `serde`, `thiserror`, or proc-macros. |
| **In-scope additions for CLI** | Synchronous `ConnectedDevicesTracker`/`ConnectedDevice` (§4.3), splittable raw channels + local server socket (`adb-proxy`), and `adblib_testing` replacing Kotlin's `adblib.testing` fakes (§9). |

---

## 2. Repository & Bazel Layout

```text
tools/base/fakeadbserver/daemon/     # fake_adb_control.proto, fakeadbserver_daemon (java_binary), client libs
tools/base/adblib/
├── BUILD                            # proto_library + rust_proto_library for proto/*.proto; parallel adblib.daemon.tests
├── proto/                           # Existing single source of truth: am_capabilities, app_processes, devices, mdns
├── src/
│   ├── kt/                          # Kotlin adblib sources (reorganized from src/com/...)
│   └── rs/                          # adblib crate (rust_library + rust_test):
│       ├── protocol/                #   Sans-IO parsers: mod, devices, shell_v2, sync, mdns, forward
│       └── ...                      #   error, config, types, channel, server_controller, session,
│                                    #   connected_device, connected_devices_tracker, host_services,
│                                    #   device_services, shell, sync, properties, activity_manager, package_manager
├── rust_testing/                    # adblib_testing (testonly): spawns fakeadbserver_daemon + returns connected AdbSession
└── conformance/                     # harness.proto, kotlin_harness, rust_harness, conformance_support,
                                     # targets: :host_services_test :shell_test :device_services_test
                                     #          :sync_test :am_pm_test :connected_device_test
tools/base/adblib-tools/
├── src/
│   ├── kt/                          # Kotlin adblib-tools sources (reorganized from src/com/...)
│   └── rs/                          # adblib_tools crate: error, installer/, screenshot, screen_record, emulator_console
└── conformance/                     # tools_harness.proto, kotlin/rust harnesses,
                                     # targets: :installer_test :screenshot_test :screen_record_test :emulator_console_test
```

---

## 3. Step 1 — Standalone `FakeAdbServer` Daemon (`fakeadbserver_daemon`)

Validating `fakeadbserver_daemon` against existing Kotlin tests before writing Rust ensures any Stage 0 failure is strictly a daemon bug or missing knob, and yields a language-neutral fake reusable by Kotlin, Rust, and Python tests.

- **Framing & process hygiene**: `u32` LE length + Protobuf (`ControlRequest`/`ControlResponse`) over raw binary stdin/stdout (binary mode on Windows). At JVM `main()` entry (both `fakeadbserver_daemon` and `kotlin_harness`), save `val protoOut = System.out` and immediately `System.setOut(System.err)` so stray prints never corrupt framing. Closing stdin shuts down all servers and exits immediately.
- **`fake_adb_control.proto` (~20 unary RPCs)**:
  - *Server*: `StartServer { features[], mdns_enabled, custom_host_presets[], ... } -> { server_id, port }` (new ephemeral-port `FakeAdbServer` per test, ~1–2ms), `StopServer`.
  - *Devices*: `ConnectDevice -> { transport_id }`, `DisconnectDevice`, `SetDeviceStatus`, `RegisterNetworkDevice`, `RestartDeviceAsync`, `SetIsRoot`, `AddMdnsService`.
  - *FS & sync*: `CreateFile`, `GetFile`, `GetSyncSendRequests`.
  - *Logs, forwards, processes & faults*: `GetAbbLogs`/`GetCmdLogs`/`GetPmLogs`, **`GetReceivedRequests { server_id }`** *(new recording hook in `FakeAdbServer` for server-side diffs)*, `GetPortForwarders`/`GetReversePortForwarders`, `StartClient`/`StartProfileableProcess`, `SetDelayStdout`, and declarative presets for common custom handlers (`RegisterStaticShellHandler`, `FailHostService`). Arbitrary JVM-lambda tests stay in-process.
  - *Emulator console* (`FakeEmulatorConsole.kt`): `StartEmulatorConsole -> { console_id, port }`, `StopEmulatorConsole`, `GetEmulatorConsoleCommands`.
- **Kotlin test migration**: Existing tests mutate `DeviceState` directly, so introduce `FakeAdbController` / `FakeDeviceController` with `InProcessFakeAdbController` (existing `adblib.tests` / `adblib.tools.tests`) and `DaemonFakeAdbController` (parallel `adblib.daemon.tests` / `adblib.tools.daemon.tests`).

---

## 4. Core Rust Architecture & API Sketch

### 4.1 Errors & Transport (`error.rs`, `channel.rs`, `server_controller.rs`)

```rust
#[derive(Debug)]
pub enum AdbError {
    HostFail { service: String, message: String },
    DeviceFail { device: DeviceSelector, service: String, message: String },
    Protocol(String), Timeout { context: String }, Cancelled,
    ClosedSession, ProtoDecode(String), Io(std::io::Error),
}
pub type Result<T> = std::result::Result<T, AdbError>;

pub trait ChannelProvider: Send + Sync {
    fn create_channel(&self, timeout: Duration) -> Result<AdbChannel>;
}
```

- Hand-written `Display`/`Error`/`From` (no proc-macros). Domain errors (`ActivityManagerError`, `PackageManagerError`, `InstallError`, `ScreenRecordError`, `EmulatorConsoleError`) wrap `AdbError` plus structured fields (`command`, `error_output`, `is_command_not_supported()`).
- **`AdbChannel`** wraps `TcpStream` + `Option<Instant>` deadline, recomputing remaining timeout before every `read`/`write` and mapping `TimedOut`/`WouldBlock` → `AdbError::Timeout`. Supports `Read`/`Write` and `try_clone()`/`split()` for full-duplex copying (needed by `adb-proxy`). Local server sockets (`AdbServerSocket`) map to `TcpListener::bind("127.0.0.1:0")` + wrapping accepted `TcpStream`.
- **`CancelHandle`** holds `Arc<AtomicBool>` + cloned `TcpStream`: sets the flag *before* `shutdown(Shutdown::Both)` and normalizes EOF/error to `AdbError::Cancelled` across all 3 OSes. Connect phase is bounded by `AdbConfig::connect_timeout` (cannot use `shutdown` pre-connect).
- **`AdbServerController` / `AdbServerStartup`**: Full sync port (`Mutex<State>` + `Condvar` for `wait_is_started`, serialized restart on connect failure when `!is_user_managed`, `adb`/`adb.exe` spawning via `Command` with `ANDROID_ADB_SERVER_PORT` and timeout polling).

### 4.2 `AdbSession` & Services (`session.rs`, `host_services.rs`, `device_services.rs`, `shell.rs`, `sync.rs`)

```rust
pub struct AdbSession { /* Arc<SessionInner> — cloneable, Send + Sync */ }
impl AdbSession {
    pub fn new(provider: Arc<dyn ChannelProvider>, config: AdbConfig) -> Self;
    pub fn connect_localhost(port: u16) -> Self;
    pub fn host(&self) -> AdbHostServices<'_>;
    pub fn device(&self) -> AdbDeviceServices<'_>;
    pub fn connected_devices_tracker(&self) -> ConnectedDevicesTracker;
    pub fn activity_manager(&self) -> AdbActivityManagerServices<'_>;
    pub fn package_manager(&self) -> AdbPackageManagerServices<'_>;
    pub fn close(&self);
}
```

- **Caching policy (matches Kotlin exactly)**: `SessionInner` caches `host_features` (`RwLock`). Session-level calls Kotlin routes through `deviceCacheProvider` (`available_features`, `device_properties().all_readonly()`, legacy-shell CR/LF probe) reproduce `ConnectedDevicesDeviceCacheProvider` step-for-step: send `host:get-serialno`, touch `ConnectedDevicesTracker` (starting its thread lazily), and hit the `ConnectedDevice` cache only if the tracker already reported that device. Exact parity preserves the conformance oracle; any cleanup lands in both libraries together (§8).
- **Streaming & full-duplex**: Streaming calls (`track_devices`, `track_mdns_services`, `track_app`, `sync.list*`, `shell_command.execute_lines()`) return blocking `Iterator<Item = Result<T>>` with `.cancel_handle()` and `Drop` closing the socket. `ShellCommand`/`AbbCommand` (`execute_text`, `execute_lines`, `execute_to_writers`) use `TcpStream::try_clone()` + `std::thread::scope` whenever `stdin` is attached to avoid TCP deadlocks on multi-MB inputs (e.g. APK streaming to `abb package install-write`).
- **Sync v1/v2**: `send`, `send_v2` (`AUTO`/`NONE`/`LZ4` via `lz4_flex` + v1 fallback), `recv`, `stat`/`stat_v2`, `list`/`list_v2`, `shutdown`, progress callbacks.
- **`adblib_testing`**: `testonly` crate spawning `fakeadbserver_daemon` and returning a control handle + real `AdbSession`, replacing Kotlin's `FakeAdbSession`/`FakeAdb*Services` for CLI and dependency tests.

### 4.3 `ConnectedDevicesTracker` & `ConnectedDevice`

Needed by `android-cli` (`android device list --track` and emulator stop-wait; ~270 LOC in Kotlin):

```rust
impl ConnectedDevicesTracker {
    pub fn devices(&self) -> Result<Vec<ConnectedDevice>>;             // blocks until first snapshot
    pub fn subscribe(&self) -> DeviceListUpdates;                     // Iterator<Item = Result<Vec<ConnectedDevice>>> + cancel_handle()
    pub fn device(&self, selector: &DeviceSelector) -> Result<Option<ConnectedDevice>>;
}
impl ConnectedDevice {
    pub fn session(&self) -> &AdbSession;
    pub fn serial_number(&self) -> &str;
    pub fn selector(&self) -> DeviceSelector;
    pub fn device_info(&self) -> DeviceInfo;
    pub fn is_online(&self) -> bool;
    pub fn is_connected(&self) -> bool;
    pub fn wait_until_state(&self, state: DeviceState, timeout: Duration) -> Result<()>;
    pub fn wait_until_online(&self, timeout: Duration) -> Result<()>;
    pub fn shell(&self) -> ShellManager<'_>;
    pub fn activity_manager(&self) -> ActivityManager<'_>;
    pub fn package_manager(&self) -> PackageManager<'_>;
    pub fn file_system(&self) -> FileSystemManager<'_>;
    pub fn reverse_forward(&self) -> ReverseForwardManager<'_>;
    pub fn device_properties(&self) -> DeviceProperties<'_>;          // cached until disconnect
    pub fn available_features(&self) -> Result<Vec<String>>;          // cached until disconnect
    pub fn has_available_feature(&self, feature: &str) -> Result<bool>;
    pub fn is_root(&self) -> Result<bool>;                            // cached until disconnect
    pub fn cache(&self) -> &DeviceCache;                              // typed map cleared on disconnect (no threads)
}
```

- One lazy background thread per session reading `host:track-devices`, reconnecting on stream failure (dropping all existing handles on each new connection, matching Kotlin's `connectionId` reset), and stopped by `AdbSession::close()`.
- Handles come only from the tracker. On disconnect, state becomes `DISCONNECTED`, caches clear, `Condvar` waiters wake (`wait_until_state` errors if waiting for another state), and reconnects get a **new** handle (this is the cache staleness policy).
- Per-device `CoroutineScope` (`scope`, `withScopeContext`) is not ported; consumers run their own thread and watch `is_connected()` / `wait_until_state(DISCONNECTED, ..)`.

### 4.4 `adblib_tools` Crate

- **`installer`**: `install(&device_services, &device, &[PathBuf], &options, timeout) -> Result<InstallMetrics>` (`PMDriver`, `PMAbb` → `PMCmd` → `PMPm` → `PMLegacy`).
- **`screenshot`**: `screen_cap_png(...) -> Result<Vec<u8>>` / `screen_cap_to_writer(...)` (raw PNG bytes; consumers bring their own PNG decoder).
- **`screen_record`**: `start_screen_record(...) -> Result<ScreenRecordingHandle>` (`.stop(timeout)`) and blocking `screen_record(..., stop_rx)`.
- **`emulator_console`**: `EmulatorConsole::open(...)` (`authenticate`, `avd_name`, `avd_path`, `is_vm_stopped`, `kill`, `start/stop_screen_recording`, `send_command`).

---

## 5. Verification Strategy (2 Layers)

### Layer 1: Dual-Binary Conformance Suite (`kotlin_harness` & `rust_harness`)

Each per-subsystem test target keeps `fakeadbserver_daemon` and the harness binary alive for the target (amortizing JVM startup) and creates a fresh `FakeAdbServer` (`StartServer`/`StopServer`) + `AdbSession` (`OpenSession`/`CloseSession`) per test, killing/respawning on crash or timeout. In Step 2 it runs `KOTLIN` only (twice per test to prove deterministic canonicalization); Step 3 enables `RUST` alongside `KOTLIN`.

- **Harness rules (strict)**: Both harnesses are mechanical pass-throughs—no retries, defaults, fallbacks, or error rewriting; error mapping is a single `match`/`when`. Any harness edit or `allowErrorKinds` use requires human review.
- **Canonical transcript diff (default-on in `conformance_support`)**:
  1. *Partition by `request_id`* so concurrent completion order doesn't flake.
  2. *Canonicalize streams*: coalesce `shell`/`exec`/`abb` chunks into `(stdout, stderr, exit_code)`; check `SyncProgress` invariants (`started` → monotonic `bytes_so_far` → `done(total)`); synchronize state streams (`track_*`, tracker) via `awaitUntil` barriers and diff sorted **converged snapshots**.
  3. *Errors*: payloads, structured fields (service, selector, exit code, command, server `FAIL` text), and `ErrorKind` match **exactly**; locally generated/OS error strings compare by kind only. Genuine ADB wire races (e.g. `SND2` rejection closing socket mid-write → `DEVICE_FAIL` or `IO`) may use a narrow, reviewed `allowErrorKinds(..., reason = "...")`.
  4. *Auto-normalize* ephemeral ports, session/request IDs, and local timestamps/durations.
- **Server-side diff**: Diff `GetReceivedRequests` (+ `abb`/`cmd`/`pm`/`sync` logs) between Kotlin and Rust—ordered for sequential tests, multiset/filtered (ignoring `track-devices` keepalives) for concurrent/tracker tests. For cache-backed calls (§4.2), require `get-serialno` and `track-devices` on both sides; use `SyncTracker(serial)` for deterministic warm-cache tests, and accept 0-or-1 inner requests on cold first calls (centralized in `conformance_support`).

### Layer 2: Native Rust Tests (`rust_test`)

Covers what the RPC harness cannot: `Iterator` early-drop closing sockets, `CancelHandle`, `Read`/`Write` streaming, `SyncProgress` callbacks, `Send + Sync` / `DeviceCache` / tracker shutdown races, `AdbServerController` trait fakes + fake `adb`/`adb.exe` subprocess tests, deterministic deadline math, and ~115 sans-IO `protocol/*` unit tests.

### Coverage Breakdown (~765 In-Scope Kotlin Tests, Re-Audited 2026-12-08)

| Bucket | Count | Strategy |
|---|---:|---|
| **A. `FakeAdbServer` service/protocol tests** (`AdbHostServices`, `AdbSession`, `AdbDeviceServices`, `AdbActivityManagerServices`, `ConnectedDevice` [56/65], `ConnectedDevicesTracker` [12], `AdbDeviceSyncServices*`, `TrackAppStateFlow`, `TestInstall*`, `ScreenRecord`, `EmulatorConsole`, `TestCaptureScreenshot`) | ~330 | **Layer 1**: Dual-binary conformance suites (+ >1MB stdin & mid-stream cancel). |
| **A2. Server controller/startup** (`AdbServerControllerImplTest` [35], `AdbChannelProviderWithServerStartupTest` [3]) | ~38 | **Layer 2**: Native Rust trait fakes + fake `adb` subprocess test. |
| **B. Pure parsers, types & collectors** (`AdbProtocolUtils`, `RemoteFileMode`, `DeviceListParser`, `LineShell*Collector`, `DeviceSelector`, etc.) | ~115 | **Layer 2**: Native Rust `#[test]` ports + exercised via Layer 1. |
| **C. Kotlin/JVM internals** (`CoroutineScopeCache`, `AdbBuffered*Channel`, `ResizableBuffer`, `JavaBridge`, 9 coroutine-scope tests in `ConnectedDeviceTest`, etc.) | ~280 | Replaced by **Layer 2** native Rust tests for `AdbChannel`, `CancelHandle`, `DeviceCache`. |

*Why this harness over alternatives*: Standalone proto daemon + dual harnesses beats Rust-only tests (no live Kotlin oracle against agent drift), in-process JUnit fake (couples runner to JVM), NDJSON (adds `serde` + base64, no compile-time schema parity), one-shot CLI (~400 JVM startups, poor streaming), gRPC (`tonic`/Tokio), and JNI (heavy async glue).

---

## 6. Cross-Platform Requirements (Linux, macOS, Windows)

Every milestone must pass CI on Linux (x86_64 + arm64 cross-compile), macOS (x86_64 + arm64), and Windows (x86_64):
- No POSIX-only transport assumptions; OS path handling (`PathBuf` vs remote `/...`, `adb.exe` vs `adb`, Windows `RemoteFileMode` bits); explicit `\r\n` vs `\n` (`shell` CR/LF stripping, `EmulatorConsole`).
- Raw binary stdio framing on Windows, `System.setOut(System.err)` in JVM binaries, Bazel `$(rlocationpath ...)` (`.exe` suffix), generous cross-process timeouts (1–2s with `SetDelayStdout(10_000)`), forced-kill subprocess teardown fallback.

---

## 7. Phased Implementation Plan

Conformance tests are built and proven against Kotlin **before** any Rust code exists, so Step 3 failures point strictly at Rust. Milestones are sized by approximate new LOC, source tests, risk, and human decisions (not days).

| Step | Milestones | Size (approx.) | Outcome |
|---|---|---:|---|
| 1. `FakeAdbServer` prerequisite | Spike, M0 | ~1k LOC (+ ~330 test edits) | `rust_proto_library` verified on 3 OSes; `fakeadbserver_daemon` proven by existing Kotlin tests |
| 2. Conformance tests (Kotlin only) | C1, C2 | ~6–9k LOC | Full conformance suite green against Kotlin, running alongside existing Kotlin unit tests |
| 3. Rust conversion | R1–R6 | ~7.5–10k LOC | Rust crates written from Kotlin `src/kt/` only, passing `[KOTLIN, RUST]` conformance + native Rust tests |
| 4. `android-cli` integration | I1 | BUILD/CI only | Full CI matrix green; visibility + import verified from `android-cli` |
| 5. `android-cli` dependencies *(separate)* | Separate effort | — | Port `ui-inspector/core`, `directaccess-client`, `adb-proxy` to Rust (§9.1) |

### Step 1 — `FakeAdbServer` Prerequisite
- **Day-1 Spike (parallel with M0)** — *~50–100 LOC, Risk: High uncertainty / low cost*. Validate `rust_proto_library` with `rules_rust 0.70.0` + `protobuf 35.1` on Linux/macOS/Windows using `tools/base/adblib/proto/devices.proto`. *Human decision*: fallback (`prost` or small decoder) if any OS fails.
- **Milestone 0 (`fakeadbserver_daemon`)** — *~850 LOC new + mechanical edits to ~330 Kotlin tests, Risk: High*. Build `fake_adb_control.proto`, `fakeadbserver_daemon` (with `GetReceivedRequests` hook and stdout redirect), `FakeAdbController`/`FakeDeviceController`, and parallel `adblib.daemon.tests` / `adblib.tools.daemon.tests` targets. *Human decisions*: review `FakeAdbController` (touches Studio CI test files); approve in-process-only test list. *Exit gate*: green on 3 OSes, `--runs_per_test=10` full + `--runs_per_test=100` streaming/cancel stress subset (respecting `TimeWaitSocketsThrottler` on Windows), and shuffled-order run.

### Step 2 — Conformance Suite (Kotlin Only, Parallel with Existing Unit Tests)
Both original Kotlin unit tests and ported conformance tests stay active side by side to compare coverage, behavior, and flakiness (recorded per-test mapping; retiring covered Kotlin tests is an optional later decision; Buckets A2/C always stay). Each test runs twice against Kotlin to verify transcript canonicalization is deterministic.
- **Milestone C1 (Infrastructure)** — *~1.2–1.7k LOC, Risk: Medium*. `harness.proto`, `kotlin_harness`, `conformance_support` (parametrization, canonical transcript + server diffs, Kotlin-vs-Kotlin self-check), initial `:host_services_test` subset. *Human decisions*: approve `harness.proto` + comparison contract; pick conformance runner language (§8).
- **Milestone C2 (Full suite)** — *~5–7k LOC, ~330 Bucket A tests, Risk: Medium–High*. Land targets one subsystem at a time (`:host_services_test`, `:shell_test`, `:device_services_test`, `:am_pm_test`, `:connected_device_test`, `:sync_test`, then `adblib-tools` `:installer_test`, `:screenshot_test`, `:screen_record_test`, `:emulator_console_test`), including >1MB stdin and mid-stream cancel. *Exit gate*: green on 3 OSes, M0 flake gate, clean Kotlin-vs-Kotlin diffs, full mapping recorded.

### Step 3 — Rust Conversion (Clean-Room Production-Source-Only)
**Clean-room rule**: Implementing agents read **only** Kotlin `src/kt/` and `proto/`—never Kotlin unit tests or conformance tests—using conformance failures/diffs as a blind oracle. Never weaken conformance tests to make Rust pass (fix genuine test bugs against Kotlin first). Each milestone enables `RUST` on its conformance targets and passes `[KOTLIN, RUST]` + Layer 2 native tests on all 3 OSes.
- **R1 (Vertical slice)** — *~0.8–1.1k LOC, Risk: Medium*: Add `lz4_flex`; scaffold `adblib/src/rs` (`version`, `devices`, `host_features`), `rust_harness`, and `adblib_testing`. Target: `:host_services_test` subset.
- **R2 (Host & ServerController)** — *~1.2–1.6k LOC, Risk: Medium*: Remaining `AdbHostServices`, `AdbServerController`/`AdbServerStartup`. Targets: `:host_services_test` + 38 Bucket A2 native tests + fake `adb` subprocess test.
- **R3 (Device services, Shell, ABB, AM/PM)** — *~2.0–2.5k LOC, Risk: High*: `shell`/`exec`/`raw_exec`/`shell_v2`/`abb`/`abb_exec`, builders, CR/LF stripping, scoped-thread stdin, `CancelHandle`, splittable raw channels, `reverse_*`, `root`/`unroot`, `track_app`, `device_properties`, AM/PM. Targets: `:shell_test`, `:device_services_test`, `:am_pm_test` + `Iterator`/`Drop`/`CancelHandle` native tests.
- **R4 (`ConnectedDevicesTracker` & `ConnectedDevice`)** — *~0.9–1.2k LOC, Risk: Medium–High*: Tracker thread/reconnect, `ConnectedDevice`, `DeviceCache`, Kotlin-equivalent cache-provider path (§4.2). *Human decision*: review §4.3 API against `android-cli` needs. Target: `:connected_device_test` + disconnect/waiter/shutdown native tests.
- **R5 (Sync v1/v2 + LZ4)** — *~1.1–1.5k LOC, Risk: Medium–High*: `send`/`send_v2` (`lz4_flex`), `recv`, `stat*`, `list*`, `shutdown`, progress callbacks. Target: `:sync_test`.
- **R6 (`adblib_tools`)** — *~1.5–2.0k LOC, Risk: Medium*: `installer` (`PM*`), `screenshot`, `screen_record`, `emulator_console`, `rust_tools_harness`. Targets: `:installer_test`, `:screenshot_test`, `:screen_record_test`, `:emulator_console_test`.

### Step 4 — `android-cli` Integration
- **Milestone I1** — *BUILD/CI only, Risk: Low–Medium*: Re-audit coverage table (§5), confirm full Linux/macOS/Windows CI pass, add Bazel visibility for `//tools/vendor/google/android-cli:__subpackages__`, verify import from a Rust target in `android-cli`. (Step 5—rewriting `android-cli` and porting `ui-inspector/core`, `directaccess-client`, `adb-proxy`—is separate work.)

---

## 8. Risks & Open Decisions

### Key Risks

| Risk | Mitigation |
|---|---|
| `rust_proto_library` quirks on Windows/macOS (`rules_rust` 0.70 / `protobuf` 35.1) | Day-1 spike across all 3 OSes before M0/C1 depend on it; fallback isolated behind `protocol/*.rs`. |
| Windows `TcpStream::shutdown` / connect-phase cancellation | Set `AtomicBool` before `shutdown(Both)` to normalize EOF/error → `Cancelled`; bound connect with `connect_timeout`. |
| Windows binary stdio, JVM `System.out` pollution, CI timing | Private stdout + `System.setOut(System.err)`; raw binary streams + Bazel runfiles; 1–2s cross-process timeouts (tight math in unit tests). |
| `FakeAdbServer` blind spots (notably LZ4 `sendV2` wire compatibility; no devices in CI) | Match `AdbLz4OutputChannel.kt` frame flags byte-for-byte + round-trip in `FakeAdbServer`; real-device validation happens when `android-cli` adopts the crates. |
| Full-duplex `shell_v2`/`abb` stdin TCP deadlock (e.g. APK streaming) | `TcpStream::try_clone()` + `std::thread::scope` whenever stdin is attached; >1MB stdin tests in C2/R3/R6. |
| Stage 0 test refactoring volume & custom JVM handlers | `FakeAdbController` facade + declarative presets in `fake_adb_control.proto`; JVM-lambda tests stay in-process. |
| Harness adapters or `allowErrorKinds` masking Rust divergence | Pass-through-only harness rule + human review on harness/`allowErrorKinds` changes + transcript & server-side diffs. |
| Stale per-device caches & tracker disconnect races | Match Kotlin's tracker-scoped cache lifetime (cleared on disconnect, new handle on reconnect); native tests for disconnect/waiter/shutdown. |
| Losing Kotlin coverage if unit tests are retired later | Run both suites in parallel initially; require human-reviewed mapping + coverage/flake parity before deleting any Kotlin test. |
| `harness.proto` encoding Kotlin-specific shapes (written before Rust) | Model behavior, not Kotlin types; review in C1 against §4; fix genuine test bugs against Kotlin first. |

### Open Decisions

1. **Tracker update throttling** *(by R4)*: `android-cli` throttles updates to 1s today; decide whether `subscribe()` coalesces or leaves it to callers.
2. **Conformance runner language** *(by C1)*: `kotlin_test` (easy assertion porting) vs `py_test` (matches `android-cli/integration/`).
3. **In-process-only tests** *(during M0)*: record per-test disposition (native Rust equivalent vs N/A) for tests needing arbitrary JVM lambdas.
4. **Kotlin `deviceCacheProvider` side effects** *(deferred)*: removing the extra `get-serialno` + lazy tracker start on cache-backed calls must land in Kotlin and Rust together if ever changed.

---

## 9. `android-cli` Dependency Audit (2026-12-08)

`android-cli` moves to Rust; its downloaded **packs** stay in Kotlin as separate processes. None of the CLI components use JDWP, DDMS, `processinventory`, `tcpserver`, or `aiglasses`.

### 9.1 Compiled into the CLI (needs Rust `adblib`)

| Component | Target | Key `adblib` usage | Status |
|---|---|---|---|
| CLI services (`AdbServiceImpl`, `DeviceServiceImpl`, `RemoteDeviceServiceImpl`, `Context`) + `adblib-tools` helpers | `//tools/vendor/google/android-cli/ui` | `devices` (proto+fallback), `shell*`, `syncSendV2`/`syncRecv`, `forward`/`killForward`, `disconnect`, `connectedDevicesTracker`, `deviceInfo`, `allReadonly()`, `waitUntilState`, per-device cache, custom channel provider/logger; `install`, `EmulatorConsole`, `screenCap` (PNG bytes) | Covered (coroutine scopes → threads + `DeviceCache`) |
| `InstallCLI`, `LayoutInspection` | `.../installcmd`, `.../debug` | Indirect via `AdbService` / passes `AdbSession` to `ui-inspector/core` | Covered |
| `ui-inspector/core` | `//tools/base/ui-inspector/core` | `shell`/`shellV2` (`ShellOptions`, `ShellWindowSize`), `syncSend`, `forward`, `stat`/`list` v1/v2, `DevicePropertyNames` | Covered *(separate Rust port, Step 5)* |
| `directaccess-client` | `//tools/vendor/google/directaccess-client` | `connect`/`disconnect`, `connectedDevicesTracker`, raw output channels | Covered *(separate Rust port, Step 5)* |
| `adb-proxy` | `//tools/base/adb-proxy` | `AdbServerSocket`, raw two-way channels, `shellCommand`, `syncSend`, `isKnownDevice`, `connectedDevicesTracker` | Covered via §4.1/§4.2 *(separate Rust port, Step 5)* |
| Profiler client | linked into `ui` | None (uses profiler daemon proto) | Unaffected |
| Unit tests for the above | various `test` targets | `FakeAdbSession` / `FakeAdb*Services` | Covered via `adblib_testing` |

### 9.2 Packs (stay in Kotlin) & Side-by-Side Execution

- **Uses Kotlin `adblib`**: `profiler_pack` (`//tools/profiler/profiler-daemon`, separate daemon: shell, `syncSend`, tracker) and `sidecars_pack` (`//tools/vendor/google/android-sidecars`, Device Hub mirroring & device APIs). This is why Kotlin and Rust `adblib` stay active and in sync.
- **No `adblib` usage**: `ui-inspector_pack` (device artifacts only), `preview_pack`, `optimization_pack`, `gradle_pack`, `device-hub_pack`.
- **Running side by side**: Rust CLI and Kotlin packs run as separate processes sharing the same adb server, which tolerates multiple clients and concurrent `adb start-server` calls.
