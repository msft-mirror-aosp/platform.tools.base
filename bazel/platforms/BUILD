load("@bazel_skylib//lib:dicts.bzl", "dicts")
load(
    "@bazel_toolchains//rules/exec_properties:exec_properties.bzl",
    "create_rbe_exec_properties_dict",
)

package(default_visibility = ["//visibility:public"])

# Hack to select on the host platform. It should be avoided whenever possible.
# https://bazel.build/docs/configurable-attributes#what_if_i_really_really_want_to_select_on_the_platform
config_setting(
    name = "windows_host",
    values = {
        "host_platform": "//tools/base/bazel/platforms:windows",
    },
    visibility = [
        "//tools/adt/idea/streaming/integration/event-logger:__pkg__",
        "//tools/adt/idea/streaming/integration/languages:__pkg__",
        "//tools/adt/idea/streaming/testSrc/testApp/src/main:__pkg__",
    ],
)

config_setting(
    name = "linux-aarch64",
    constraint_values = [
        "@platforms//os:linux",
        "@platforms//cpu:aarch64",
    ],
)

config_setting(
    name = "linux-x86_64",
    constraint_values = [
        "@platforms//os:linux",
        "@platforms//cpu:x86_64",
    ],
)

config_setting(
    name = "macos-arm64",
    constraint_values = [
        "@platforms//os:macos",
        "@platforms//cpu:aarch64",
    ],
)

config_setting(
    name = "macos-x86_64",
    constraint_values = [
        "@platforms//os:macos",
        "@platforms//cpu:x86_64",
    ],
)

_LINUX_X86_64_CONSTRAINTS = [
    "@platforms//cpu:x86_64",
    "@platforms//os:linux",
    "@bazel_tools//tools/cpp:clang",
]

_LINUX_ARM64_CONSTRAINTS = [
    "@platforms//cpu:aarch64",
    "@platforms//os:linux",
    "@bazel_tools//tools/cpp:clang",
]

_WINDOWS_X86_64_CONSTRAINTS = [
    "@platforms//cpu:x86_64",
    "@platforms//os:windows",
    "@bazel_tools//tools/cpp:clang-cl",
]

_MAC_ARM64_CONSTRAINTS = [
    "@platforms//os:macos",
    "@platforms//cpu:aarch64",
    "@bazel_tools//tools/cpp:clang",
]

_MAC_X86_64_CONSTRAINTS = [
    "@platforms//os:macos",
    "@platforms//cpu:x86_64",
    "@bazel_tools//tools/cpp:clang",
]

# cache-silo-key: this is essentially a "salt" added to the remote cache key.
# Change it to a new value when we want to create a new cache from scratch.
# Shared between general platforms and baremetal twins.
_LINUX_CACHE_SILO_KEY = "20211108"

_WINDOWS_CACHE_SILO_KEY = "20240716"

_MACOS_CACHE_SILO_KEY = "20260930"

_LINUX_RBE_EXEC_PROPERTIES = dicts.add(
    create_rbe_exec_properties_dict(
        container_image = "docker://us-central1-docker.pkg.dev/kokoro-container-bakery/android-devtools/android-studio-rbe-linux@sha256:c4a0d4e4bca3b5ac2c5a1679deec5b01bfbe24af11dd58379087ede24986f9f9",
        docker_add_capabilities = "SYS_NICE",
        docker_network = "off",
        docker_privileged = True,  # This is required to support emulators/nested KVM.
        docker_use_urandom = True,
        labels = {
            "machine-size": "default",
            "image-family": "default",
        },
        os_family = "Linux",
    ),
    {"cache-silo-key": _LINUX_CACHE_SILO_KEY},
)

platform(
    name = "linux",
    constraint_values = [
        "@platforms//os:linux",
        "@bazel_tools//tools/cpp:clang",
    ],
    exec_properties = _LINUX_RBE_EXEC_PROPERTIES,
    # N.B. we pick the CPU based on the host (x86_64 or arm64).
    parents = ["@platforms//host"],
)

# Linux x86_64 RBE exec platform advertising nested virtualization (KVM).
# Registered after :linux and before baremetal twins so unconstrained actions
# stay on :linux, while virtualization-constrained test actions on x86_64 stay
# on RBE (and on linux-arm64 hosts fall through to linux_arm64_baremetal, since
# GCP ARM64 VMs lack nested virtualization).
platform(
    name = "linux_x86_64_rbe",
    constraint_values = _LINUX_X86_64_CONSTRAINTS + [
        "//tools/base/bazel/platforms/virtualization:supported",
    ],
    exec_properties = _LINUX_RBE_EXEC_PROPERTIES,
)

platform(
    name = "linux-arm64",
    constraint_values = _LINUX_ARM64_CONSTRAINTS,
)

platform(
    name = "linux-x86",
    constraint_values = _LINUX_X86_64_CONSTRAINTS,
)

platform(
    name = "windows",
    constraint_values = _WINDOWS_X86_64_CONSTRAINTS,
    exec_properties = dicts.add(
        create_rbe_exec_properties_dict(
            container_image = "docker://us-central1-docker.pkg.dev/google.com/android-studio-alphasource/rbe/windows-2022-test@sha256:eaa19f67a1b92739a3d87e64bfa005bbedcbd217869efdd8c08d4070ac0ab52a",
            docker_network = "off",
            labels = {
                "machine-size": "default",
                "image-family": "2022",
            },
            os_family = "Windows",
        ),
        {"cache-silo-key": _WINDOWS_CACHE_SILO_KEY},
    ),
)

platform(
    name = "mac-arm64",
    constraint_values = _MAC_ARM64_CONSTRAINTS,
)

platform(
    name = "mac-x86_64",
    constraint_values = _MAC_X86_64_CONSTRAINTS,
)

platform(
    name = "macos",
    constraint_values = [
        "@platforms//os:macos",
        "@bazel_tools//tools/cpp:clang",
    ],
    exec_properties = {
        "cache-silo-key": _MACOS_CACHE_SILO_KEY,
    },
    # N.B. we pick the CPU based on the host (x86_64 or arm64).
    parents = ["@platforms//host"],
)

# Standalone baremetal twins for test actions only (registered after general platforms).
# Each twin uses all of the matching target platform's constraints (needed by Bazel's
# default test toolchain) plus backend:baremetal, omits RBE image/docker properties so
# RBE image bumps don't change baremetal test cache keys, and shares the OS's cache-silo-key.
[
    platform(
        name = name,
        constraint_values = constraints + [
            "//tools/base/bazel/platforms/backend:baremetal",
            "//tools/base/bazel/platforms/virtualization:supported",
        ],
        exec_properties = {
            "backend": "baremetal",
            "baremetal:OSFamily": os_family,
            "baremetal:Arch": arch,
            "cache-silo-key": silo_key,
        },
        required_settings = ["//tools/base/bazel/baremetal:enabled"],
    )
    for name, constraints, os_family, arch, silo_key in [
        ("linux_x86_64_baremetal", _LINUX_X86_64_CONSTRAINTS, "linux", "x86_64", _LINUX_CACHE_SILO_KEY),
        ("linux_arm64_baremetal", _LINUX_ARM64_CONSTRAINTS, "linux", "arm64", _LINUX_CACHE_SILO_KEY),
        ("windows_x86_64_baremetal", _WINDOWS_X86_64_CONSTRAINTS, "windows", "x86_64", _WINDOWS_CACHE_SILO_KEY),
        ("macos_arm64_baremetal", _MAC_ARM64_CONSTRAINTS, "macos", "arm64", _MACOS_CACHE_SILO_KEY),
        ("macos_x86_64_baremetal", _MAC_X86_64_CONSTRAINTS, "macos", "x86_64", _MACOS_CACHE_SILO_KEY),
    ]
]
