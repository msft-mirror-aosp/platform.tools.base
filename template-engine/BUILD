load("@rules_rust//rust:defs.bzl", "rust_library", "rust_test")
load("//tools/base/bazel:bazel.bzl", "iml_module")
load("//tools/base/bazel:kotlin.bzl", "kotlin_library", "kotlin_test")

# managed by go/iml_to_build
iml_module(
    name = "studio.android.sdktools.template-engine",
    srcs = ["src/kt"],
    iml_files = ["android.sdktools.template-engine.iml"],
    visibility = [
        "//tools/adt/idea/android-npw:__subpackages__",
        "//tools/adt/idea/studio:__subpackages__",
    ],
    # do not sort: must match IML order
    deps = ["@intellij//:intellij-sdk"],
)

# managed by go/iml_to_build
iml_module(
    name = "studio.android.sdktools.template-engine.tests",
    iml_files = ["android.sdktools.template-engine.tests.iml"],
    # do not sort: must match IML order
    test_deps = [
        "//tools/base/template-engine:studio.android.sdktools.template-engine",
        "@intellij//:intellij-sdk",
        "//tools/adt/idea/.idea/libraries:junit4",
        "//tools/adt/idea/.idea/libraries:truth",
        "//tools/adt/idea/.idea/libraries:jimfs",
        "//tools/base/testutils:studio.android.sdktools.testutils",
    ],
    test_friends = ["//tools/base/template-engine:studio.android.sdktools.template-engine"],
    test_srcs = ["test/src"],
    visibility = [
        "//tools/adt/idea/android-npw:__subpackages__",
        "//tools/adt/idea/studio:__subpackages__",
    ],
)

kotlin_library(
    name = "tools.template-engine",
    srcs = glob(["src/kt/**/*.kt"]),
    visibility = [
        "//tools/base/template-engine/conformance:__subpackages__",
        "//tools/vendor/google/android-cli:__subpackages__",
        "//tools/vendor/google/lume-release/lightbuild-cli:__subpackages__",
        "//tools/vendor/google/lume/lightbuild-cli:__subpackages__",
    ],
    deps = [
        "@maven//:com.google.code.gson.gson",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib",
    ],
)

kotlin_test(
    name = "tools.template-engine-test",
    srcs = glob([
        "test/**/*.java",
        "test/**/*.kt",
    ]),
    friends = [":tools.template-engine"],
    jvm_flags = ["-Dtest.suite.jar=tools.template-engine-test.jar"],
    test_class = "com.android.testutils.JarTestSuite",
    visibility = [
        "//tools/vendor/google/android-cli:__subpackages__",
    ],
    deps = [
        ":tools.template-engine",
        "//tools/base/testutils:tools.testutils",
        "@maven//:com.google.jimfs.jimfs",
        "@maven//:info.picocli.picocli",
        "@maven//:junit.junit",
    ],
)

rust_library(
    name = "template_engine_rust",
    srcs = glob(["src/rs/**/*.rs"]),
    crate_name = "template_engine",
    crate_root = "src/rs/lib.rs",
    visibility = [
        "//tools/base/template-engine/conformance:__subpackages__",
        "//tools/vendor/google/android-cli:__subpackages__",
    ],
    deps = [
        "@crates//:zip",
    ],
)

rust_test(
    name = "template_engine_rust_test",
    size = "small",
    crate = ":template_engine_rust",
    tags = [
        "ci:studio-mac",
        "ci:studio-mac-arm",
        "cpu:1",
    ],
)
