# Baremetal Test Routing

Routes test actions of opted-in targets to physical "baremetal" machines while
compile actions stay on the general RBE/local execution platform. Written for
people and agents changing or reviewing this setup: usage first, then the
contract with the proxy/scheduler and the decisions to preserve.

Code: `tools/base/bazel/baremetal/` (flag, `defs.bzl`),
`tools/base/bazel/platforms/` (twin platforms, `backend` and `virtualization`
constraints), `common:baremetal` / `common:baremetal-exec` in
`tools/base/bazel/common.bazelrc`, twin registration and macOS strategy filter
in `tools/base/bazel/platform_specific.bazelrc`.

## Usage

### Opting in a test rule

```python
load("//tools/base/bazel/baremetal:defs.bzl", "BAREMETAL_COMPATIBLE", "BAREMETAL_EXEC_GROUPS", "baremetal_props")

java_test(
    name = "foo_test",
    # Both are required: the exec group sends the test action to a baremetal
    # twin; BAREMETAL_COMPATIBLE skips the test unless baremetal is enabled.
    exec_group_compatible_with = BAREMETAL_EXEC_GROUPS,
    target_compatible_with = BAREMETAL_COMPATIBLE,  # composes with "+"
    # Optional worker requirements (keys/values must match what workers
    # advertise); test.-scoped so only the test action gets them.
    exec_properties = OTHER_EXEC_PROPERTIES | baremetal_props(gpu = True),
)
```

An opted-in test runs only on baremetal. To also run it on RBE, define a second,
plain target with the same sources, or use a capability constraint when the test
should stay on RBE for some OSes and run on baremetal for others (see below).

### Mixed-backend tests requiring nested virtualization (emulators)

Linux x86_64 RBE supports nested KVM, while Windows RBE, Linux ARM64 RBE, and
macOS (no RBE) do not. To keep Linux x86_64 emulator tests on RBE while routing
the remaining OSes to baremetal from a single target (avoiding per-OS target
splitting, see b/596694900), use `VIRTUALIZATION_EXEC_GROUPS` and
`VIRTUALIZATION_COMPATIBLE` (works on `java_test`, `iml_test`, and
`studio_test`):

```python
load(
    "//tools/base/bazel/baremetal:defs.bzl",
    "VIRTUALIZATION_COMPATIBLE",
    "VIRTUALIZATION_EXEC_GROUPS",
    "baremetal_props",
)

iml_test(
    name = "EmulatorTest",
    ...
    exec_group_compatible_with = VIRTUALIZATION_EXEC_GROUPS,
    target_compatible_with = VIRTUALIZATION_COMPATIBLE,
    # Optional per-OS baremetal worker requirements compose with select():
    exec_properties = select({
        "@platforms//os:macos": baremetal_props(gpu = True),
        "//conditions:default": {},
    }),
)
```

To restrict which OSes run (for example, Linux x86_64 RBE + macOS baremetal
while skipping Windows), keep `tags_windows = ["manual"]` or compose
`VIRTUALIZATION_COMPATIBLE` with an OS `select()` via `+`.

### Where the test action runs

Execution platform picked for the `test` exec group, by target platform and
`//tools/base/bazel/baremetal` (off by default and on RBE CI; on with
`--config=baremetal`). Compile actions always stay on the general platform
(`:linux`, `:macos`, `:windows`).

`BAREMETAL_EXEC_GROUPS` + `BAREMETAL_COMPATIBLE`:

Target platform | Flag off | Flag on
:-------------- | :------- | :-------------------------
`linux-x86_64`  | skipped  | `linux_x86_64_baremetal`
`linux-arm64`   | skipped  | `linux_arm64_baremetal`
`macos`         | skipped  | `macos_<cpu>_baremetal`
`windows`       | skipped  | `windows_x86_64_baremetal`

`VIRTUALIZATION_EXEC_GROUPS` + `VIRTUALIZATION_COMPATIBLE`:

Target platform | Flag off           | Flag on
:-------------- | :----------------- | :-------------------------
`linux-x86_64`  | `linux_x86_64_rbe` | `linux_x86_64_rbe`
`linux-arm64`   | skipped            | `linux_arm64_baremetal`
`macos`         | skipped            | `macos_<cpu>_baremetal`
`windows`       | skipped            | `windows_x86_64_baremetal`

`macos_<cpu>_baremetal` is `macos_arm64_baremetal` or `macos_x86_64_baremetal`.
A Windows variant restricted with `tags_windows = ["manual"]` (or an OS
`select()`) is skipped with the flag on too.

### Running

```shell
tools/base/bazel/bazel test --config=baremetal //path/to:foo_test
tools/base/bazel/bazel test --config=baremetal --platforms=//tools/base/bazel/platforms:linux-arm64 //path/to:foo_test
tools/base/bazel/bazel test --//tools/base/bazel/baremetal //path/to:foo_test  # on the host, no proxy
```

CI pipelines compose `--config=ci --config=baremetal-exec`. Baremetal pipelines
should run only opted-in targets; cross-arch targets that aren't opted in aren't
supported under `--config=baremetal`.

### Adding a dimension: routing constraints vs worker matching

Both platform constraints and `baremetal_props(...)` are enforced: the scheduler
matches `baremetal:` keys exactly against worker properties. Add a Bazel
platform constraint only for routing decisions Bazel has to make:

-   New OS or CPU (changes what gets built): add a twin. Define the constraint
    list (and cache silo key for a new OS) in `tools/base/bazel/platforms/BUILD`
    shared with the general platform, add its twin tuple in `platforms/BUILD`,
    and register it after the general platform in
    `tools/base/bazel/platform_specific.bazelrc`.
-   Capability RBE satisfies on some OSes and lacks on others (such as nested
    virtualization): add a `constraint_setting` under
    `tools/base/bazel/platforms/`, attach it to the supporting RBE exec platform
    and the baremetal twins, and pair it with `*_EXEC_GROUPS` / `*_COMPATIBLE`
    in `defs.bzl`.
-   Worker attributes with no RBE equivalent (such as a test needing a GPU and
    an attached Android device, an OS version, or memory): use
    `BAREMETAL_EXEC_GROUPS`, `BAREMETAL_COMPATIBLE`, and `baremetal_props(...)`
    (or wrap `baremetal_props(...)` in an OS `select()` for mixed-backend
    targets). These tests always go to baremetal, so they never pose a routing
    question; modeling them as constraints would require a twin per attribute
    combination and duplicate fleet inventory the scheduler already matches. If
    RBE gains one of these capabilities on some OS (such as GPU pools), promote
    it to a constraint.

`exec_properties` requirements are only as strict as the scheduler's behavior
when no worker matches; rejecting instead of waiting is tracked in b/597241700.

### Pitfalls

Nothing checks plain rules, so these mistakes don't fail the build:

-   `BAREMETAL_COMPATIBLE` without `BAREMETAL_EXEC_GROUPS`: the test runs on RBE
    or the host under `--config=baremetal` instead of baremetal.
-   `VIRTUALIZATION_EXEC_GROUPS` without `VIRTUALIZATION_COMPATIBLE`: on Linux
    hosts, a non-x86_64 target (such as `linux-arm64`) is not skipped when
    `//tools/base/bazel/baremetal` is off; instead its test action silently
    falls back to `linux_x86_64_rbe`.
-   `VIRTUALIZATION_COMPATIBLE` without `VIRTUALIZATION_EXEC_GROUPS`: the test
    stays on the general execution platform, which lacks nested virtualization
    outside Linux x86_64.
-   Raw `exec_properties` dicts setting `baremetal:*` keys without the `test.`
    prefix (use `baremetal_props()`): they also land on compile actions and cost
    their RBE cache hits.
-   Raw `exec_properties` dicts setting `backend`, `baremetal:OSFamily`, or
    `baremetal:Arch` (`baremetal_props()` rejects all three): they override
    worker matching or route compile actions too (`backend` without `test.`).

## Proxy and scheduler contract

This doc defines the contract; the proxy and scheduler implement it.

-   The proxy routes actions whose platform has `backend=baremetal` to the
    baremetal scheduler and everything else to RBE.
-   The scheduler strips `baremetal:` and matches the rest (`OSFamily`, `Arch`,
    `baremetal_props` keys) exactly and case-sensitively against advertised
    worker properties, ignoring keys without the `baremetal:` prefix.
-   Canonical property values: `OSFamily` is lowercase `linux`, `windows`, or
    `macos` (unlike RBE's `Linux`/`Windows`); `Arch` is `x86_64` or `arm64` (not
    `aarch64`/`amd64`).

## Decisions

-   Twin platforms, not target-level properties: OS and CPU come from the target
    platform, so the test toolchain picks the matching twin
    (`linux_x86_64_baremetal`, ...). Twins list all of the target platform's
    constraints (OS, CPU, C++ compiler) plus `backend:baremetal` and
    `virtualization:supported`, or the default test toolchain rejects them.
-   `linux_x86_64_rbe` sits after `:linux` and before baremetal twins in
    `platform_specific.bazelrc`: `:linux` inherits CPU from `@platforms//host`
    so `studio-linux-arm` can build natively on ARM64 hosts, which means
    `:linux` cannot advertise `virtualization:supported` (GCP ARM64 VMs lack
    nested KVM). Registering `linux_x86_64_rbe` after `:linux` keeps
    unconstrained builds and tests on `:linux` untouched while letting
    `virtualization:supported` test actions stay on RBE for x86_64 and fall
    through to `linux_arm64_baremetal` on ARM64.
-   No `parents` on twins: inheriting RBE container/docker/label properties
    would tie baremetal test cache keys to RBE image bumps. Twins carry only
    `backend`, `baremetal:OSFamily`/`Arch`, and the OS's `cache-silo-key`
    (shared via constants in `platforms/BUILD`).
-   Twins are gated by `required_settings` on
    `//tools/base/bazel/baremetal:enabled` so flag-off cross-arch builds are
    unaffected (unopted tests stay on `:linux`). With the flag on, unopted
    cross-arch tests still resolve to the matching twin because only twins match
    the target CPU, hence "opted-in targets only".
-   Constraints are used only for routing, not worker attributes:
    `exec_group_compatible_with` cannot take a `select()`, `exec_properties`
    cannot change the execution platform, and per-OS targets are being removed
    (b/596694900), so a constraint is the only way for one target to route to
    RBE on one OS and baremetal on another. Modeling worker attributes (GPU,
    attached device, OS version, memory) as constraints would require a twin per
    attribute combination and duplicate scheduler inventory, so those stay in
    `baremetal_props(...)` unless RBE gains them on some OS.
-   `BAREMETAL_COMPATIBLE` skips opted-in targets when
    `--//tools/base/bazel/baremetal` is off (`exec_group_compatible_with` isn't
    configurable and requesting an unavailable twin is an analysis error, not a
    skip). Correct routing relies on a matching twin being registered for the
    target platform (as `platform_specific.bazelrc` does per host OS): when no
    registered execution platform matches the target platform's OS/CPU, Bazel
    falls back to a registered platform that satisfies the exec-group constraint
    (for example, analyzing a macOS target on a Linux host with the flag on
    routes `BAREMETAL_*` tests to `linux_x86_64_baremetal` and
    `VIRTUALIZATION_*` tests to `linux_x86_64_rbe`, which also has no
    `required_settings`), so cross-OS targets analyzed from a host without that
    OS's twin registered can mis-route.
-   Default and `--config=remote-exec` configurations stay untouched so CI
    (`cquery --config=ci` then `--config=remote-exec`) keeps sharing the
    analysis cache. `common:baremetal-exec` mirrors `common:remote-exec`
    (without `_remote_base`) so CI composes
    `--config=ci --config=baremetal-exec` without resetting `bes_timeout=1200s`;
    `common:baremetal` composes `_remote_base`, `baremetal-exec`, and `sponge`.
-   `backend=baremetal` is the routing key (`backend` without `test.` routes
    compile actions too); worker-matching keys specific to baremetal always
    carry the `baremetal:` prefix.
-   `common:macos` restricts `:macos` to `worker,sandboxed,local` via
    `--allowed_strategies_by_exec_platform` (no Mac RBE; twins unrestricted),
    and `common:baremetal-exec` enables `--config=hermetic` so local Mac
    compiles do not upload host-SDK outputs to RBE cache.
-   `common:baremetal-exec` sets `--noremote_local_fallback` so a failed
    baremetal run fails loudly instead of running on the host (e.g. with
    `--config=rcache`).
-   Cache: compile actions keep their RBE cache keys. Test-group tools build
    once per twin in a separate exec configuration. RBE CI skips opted-in tests,
    so a baremetal run builds their own test jar first.
