"""Constants and helpers for routing test actions to baremetal execution platform twins.

Usage in BUILD files:
    load("//tools/base/bazel/baremetal:defs.bzl", "BAREMETAL_COMPATIBLE", "BAREMETAL_EXEC_GROUPS", "baremetal_props")

    java_test(
        name = "foo_test",
        exec_group_compatible_with = BAREMETAL_EXEC_GROUPS,
        exec_properties = baremetal_props(gpu = True),
        target_compatible_with = BAREMETAL_COMPATIBLE,
    )

Skip and execution semantics:
- Under default (`//tools/base/bazel/baremetal=False`, i.e. RBE, plain local,
  and CI builds), twins are disabled via `required_settings` and
  `BAREMETAL_COMPATIBLE` evaluates to `@platforms//:incompatible`, short-circuiting
  before exec-platform resolution so opted-in tests are skipped.
- Under `--//tools/base/bazel/baremetal` (alone), the twin is enabled and runs
  the `test` exec group locally on the host.
- Under `--config=baremetal` (or `--config=ci --config=baremetal-exec`),
  `BAREMETAL_EXEC_GROUPS` routes the `test` exec group to the baremetal twin
  matching the target platform's OS and CPU while compile/build actions stay on
  the general execution platform. Correct routing relies on a twin matching the
  target platform being registered (as `platform_specific.bazelrc` does per host
  OS); if no registered platform matches the target, Bazel falls back to any
  registered platform satisfying the exec-group constraint and can mis-route
  cross-OS targets.

`BAREMETAL_COMPATIBLE` and `VIRTUALIZATION_COMPATIBLE` compose with existing
`target_compatible_with` lists or `select()`s via `+`.
"""

_INCOMPATIBLE = [Label("@platforms//:incompatible")]
_RESERVED_PROP_NAMES = ("OSFamily", "Arch", "backend")

# Constrains only the `test` exec group to baremetal platform twins.
BAREMETAL_EXEC_GROUPS = {"test": [Label("//tools/base/bazel/platforms/backend:baremetal")]}

# Gates opted-in tests on //tools/base/bazel/baremetal.
BAREMETAL_COMPATIBLE = select({
    str(Label("//tools/base/bazel/baremetal:enabled")): [],
    "//conditions:default": _INCOMPATIBLE,
})

# Constrains only the `test` exec group to platforms supporting nested
# virtualization (linux_x86_64_rbe on Linux x86_64, baremetal twins elsewhere).
VIRTUALIZATION_EXEC_GROUPS = {
    "test": [Label("//tools/base/bazel/platforms/virtualization:supported")],
}

# Compatible on linux-x86_64 always (RBE/local supports nested KVM), and on
# other platforms (macOS, Windows, Linux ARM64) only when
# //tools/base/bazel/baremetal is enabled. Both branches map to [], so Bazel
# allows both matching simultaneously on linux-x86_64 with baremetal=True.
VIRTUALIZATION_COMPATIBLE = select({
    str(Label("//tools/base/bazel/platforms:linux-x86_64")): [],
    str(Label("//tools/base/bazel/baremetal:enabled")): [],
    "//conditions:default": _INCOMPATIBLE,
})

def baremetal_props(**props):
    """Builds `exec_properties` scoped to the `test` exec group with `baremetal:` keys.

    Args:
        **props: Worker property key/value pairs. Values may be non-empty
            strings, bools (emitted as "true"/"false"), or ints. Keys go without
            `baremetal:` or `test.` prefixes. `OSFamily`, `Arch`, and `backend`
            are reserved because the baremetal platform twin sets them.

    Returns:
        Dict mapping `"test.baremetal:" + key` to `value`.
    """
    result = {}
    for name, value in props.items():
        if type(value) == "bool":
            value = "true" if value else "false"
        elif type(value) == "int":
            value = str(value)
        elif type(value) != "string" or not value:
            fail("Baremetal property '%s' value must be a non-empty string, bool, or int." % name)
        if name.startswith("baremetal:") or name.startswith("test."):
            fail("Baremetal property '%s' must not include a 'baremetal:' or 'test.' prefix." % name)
        if name in _RESERVED_PROP_NAMES:
            fail("Baremetal property '%s' is reserved and set by the baremetal platform twin." % name)
        result["test.baremetal:" + name] = value
    return result
