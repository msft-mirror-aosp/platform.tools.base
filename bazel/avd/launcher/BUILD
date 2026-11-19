load("@rules_java//java:defs.bzl", "java_binary")
load("//tools/base/bazel:kotlin.bzl", "kotlin_library", "kotlin_test")

_POSIX_ONLY = select({
    "@platforms//os:osx": [],
    "@platforms//os:linux": [],
    "//conditions:default": ["@platforms//:incompatible"],
})

java_binary(
    name = "emulator-launcher",
    main_class = "com.android.tools.bazel.avd.launcher.EmulatorLauncherKt",
    visibility = ["//tools/base/bazel/avd:__subpackages__"],
    runtime_deps = [":EmulatorLauncher"],
)

kotlin_library(
    name = "EmulatorLauncher",
    srcs = glob(["java/**/*.kt"]),
    deps = ["//tools/base/bazel/avd/snapshot:ProtoPatcher"],
)

kotlin_test(
    name = "LauncherConfigTest",
    srcs = ["javatests/com/android/tools/bazel/avd/launcher/LauncherConfigTest.kt"],
    tags = [
        "ci:studio-mac-arm",
        "cpu:1",
    ],
    test_class = "com.android.tools.bazel.avd.launcher.LauncherConfigTest",
    deps = [
        ":EmulatorLauncher",
        "@maven//:junit.junit",
    ],
)

kotlin_test(
    name = "LogTailerTest",
    srcs = ["javatests/com/android/tools/bazel/avd/launcher/LogTailerTest.kt"],
    tags = [
        "ci:studio-mac-arm",
        "cpu:1",
    ],
    test_class = "com.android.tools.bazel.avd.launcher.LogTailerTest",
    deps = [
        ":EmulatorLauncher",
        "@maven//:junit.junit",
    ],
)

kotlin_test(
    name = "SystemProcessOperationsTest",
    srcs = ["javatests/com/android/tools/bazel/avd/launcher/SystemProcessOperationsTest.kt"],
    tags = [
        "ci:studio-mac-arm",
        "cpu:1",
        "noci:studio-win",
    ],
    target_compatible_with = _POSIX_ONLY,
    test_class = "com.android.tools.bazel.avd.launcher.SystemProcessOperationsTest",
    deps = [
        ":EmulatorLauncher",
        "@maven//:junit.junit",
    ],
)

kotlin_test(
    name = "EmulatorLauncherTest",
    srcs = ["javatests/com/android/tools/bazel/avd/launcher/EmulatorLauncherTest.kt"],
    friends = [":EmulatorLauncher"],
    tags = [
        "ci:studio-mac-arm",
        "cpu:1",
        "noci:studio-win",
    ],
    target_compatible_with = _POSIX_ONLY,
    test_class = "com.android.tools.bazel.avd.launcher.EmulatorLauncherTest",
    deps = [
        ":EmulatorLauncher",
        "//tools/base/bazel/avd/snapshot:ProtoPatcher",
        "//tools/base/bazel/avd/snapshot:test_data_proto",
        "@maven//:com.google.protobuf.protobuf-java",
        "@maven//:junit.junit",
    ],
)
