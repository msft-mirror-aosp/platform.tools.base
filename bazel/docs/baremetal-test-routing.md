# Baremetal Test Routing

Routes test actions of opted-in targets to physical "baremetal" machines while
compile actions stay on the general RBE/local execution platform. Written for
people and agents changing or reviewing this setup: usage first, then the
contract with the proxy/scheduler and the decisions to preserve.

Code: `tools/base/bazel/baremetal/` (flag, `defs.bzl`),
`tools/base/bazel/platforms/` (twin platforms, `backend` constraint),
`common:baremetal` / `common:baremetal-exec` in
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
plain target with the same sources.

### Running

```shell
tools/base/bazel/bazel test --config=baremetal //path/to:foo_test
tools/base/bazel/bazel test --config=baremetal --platforms=//tools/base/bazel/platforms:linux-arm64 //path/to:foo_test
tools/base/bazel/bazel test --//tools/base/bazel/baremetal //path/to:foo_test  # on the host, no proxy
```

CI pipelines compose `--config=ci --config=baremetal-exec`. Baremetal pipelines
should run only opted-in targets; cross-arch targets that aren't opted in aren't
supported under `--config=baremetal`.

### Adding a dimension

-   Changes what gets built (new OS or CPU): add a twin. Define the constraint
    list (and cache silo key for a new OS) in `tools/base/bazel/platforms/BUILD`
    shared with the general platform, add its twin tuple in `platforms/BUILD`,
    and register it after the general platform in
    `tools/base/bazel/platform_specific.bazelrc`.
-   Only picks a machine (GPU, OS version, memory): no platform; targets use
    `baremetal_props(...)`.

### Pitfalls

Nothing checks plain rules, so these mistakes don't fail the build:

-   `BAREMETAL_COMPATIBLE` without `BAREMETAL_EXEC_GROUPS`: the test runs on RBE
    or the host under `--config=baremetal` instead of baremetal.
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
    constraints (OS, CPU, C++ compiler) plus `backend:baremetal`, or the default
    test toolchain rejects them.
-   No `parents` on twins: inheriting RBE container/docker/label properties
    would tie baremetal test cache keys to RBE image bumps. Twins carry only
    `backend`, `baremetal:OSFamily`/`Arch`, and the OS's `cache-silo-key`
    (shared via constants in `platforms/BUILD`).
-   Twins are gated by `required_settings` on
    `//tools/base/bazel/baremetal:enabled` so flag-off cross-arch builds are
    unaffected (unopted tests stay on `:linux`). With the flag on, unopted
    cross-arch tests still resolve to the matching twin because only twins match
    the target CPU, hence "opted-in targets only".
-   `BAREMETAL_COMPATIBLE` skips opted-in targets when
    `--//tools/base/bazel/baremetal` is off (`exec_group_compatible_with` isn't
    configurable and requesting an unavailable twin is an analysis error, not a
    skip). No arch guard is needed: if no twin matches the target platform's
    OS/CPU, Bazel aborts at execution with `No matching toolchain found for type
    @bazel_tools//tools/test:default_test_toolchain_type` rather than running on
    the wrong architecture.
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
