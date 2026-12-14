load("//tools/base/bazel:bazel.bzl", "iml_module")
load("//tools/base/bazel:kotlin.bzl", "kotlin_library", "kotlin_test")

# managed by go/iml_to_build
iml_module(
    name = "studio.android.sdktools.uicheck.common",
    srcs = ["src/main/java"],
    iml_files = ["android.sdktools.uicheck.common.iml"],
    visibility = ["//visibility:public"],
    # do not sort: must match IML order
    deps = ["@intellij//:intellij-sdk"],
)

kotlin_library(
    name = "tools.uicheck.common",
    srcs = glob(["src/main/java/**/*.kt"]),
    visibility = ["//visibility:public"],
    deps = [
        "@maven//:com.google.code.gson.gson",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8",
    ],
)

kotlin_test(
    name = "tools.uicheck.common.tests",
    srcs = glob(["src/test/java/**/*.kt"]),
    friends = [":tools.uicheck.common"],
    jvm_flags = ["-Dtest.suite.jar=tools.uicheck.common.tests.jar"],
    test_class = "com.android.testutils.JarTestSuite",
    deps = [
        ":tools.uicheck.common",
        "//tools/base/testutils:tools.testutils",
        "@maven//:junit.junit",
    ],
)
