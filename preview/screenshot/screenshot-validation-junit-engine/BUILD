load("//tools/base/bazel:kotlin.bzl", "kotlin_test")
load("//tools/base/bazel:maven.bzl", "maven_library")
load("//tools/base/preview/screenshot:version.bzl", "SCREENSHOT_TEST_PLUGIN_VERSION")

maven_library(
    name = "screenshot-validation-junit-engine",
    srcs = glob([
        "src/main/java/**/*.java",
        "src/main/java/**/*.kt",
    ]),
    coordinates = "com.android.tools.screenshot:screenshot-validation-junit-engine",
    data_deps = [
        "//tools/base/layoutlib-api:tools.layoutlib-api",
        "@maven//:com.android.tools.layoutlib.layoutlib_16.1.0-jdk17",
        "@maven//:com.android.tools.layoutlib.layoutlib-resources_16.1.0-jdk17",
        "@maven//:com.android.tools.layoutlib.layoutlib-runtime_16.1.0-jdk17",
    ],
    resource_strip_prefix = "tools/base/preview/screenshot/screenshot-validation-junit-engine/src/main/resources/",
    resources = glob(["src/main/resources/**"]),
    version = SCREENSHOT_TEST_PLUGIN_VERSION,
    visibility = ["//visibility:public"],
    deps = [
        "//tools/base/multipreview-asm:compose-preview-detector",
        "//tools/base/preview/screenshot/screenshot-validation-api",
        "//tools/base/standalone-render/compose-cli:compose-preview-renderer",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8",
        "@maven//:org.junit.platform.junit-platform-engine",
        "@maven//:org.junit.platform.junit-platform-reporting",
    ],
)

kotlin_test(
    name = "screenshot-validation-junit-engine-tests",
    srcs = glob([
        "src/main/java/**/*.java",
        "src/test/java/**/*.kt",
    ]),
    friends = [":screenshot-validation-junit-engine"],
    jvm_flags = ["-Dtest.suite.jar=tests.jar"],
    resources = glob(["src/test/resources/**"]),
    test_class = "com.android.testutils.JarTestSuite",
    deps = [
        ":screenshot-validation-junit-engine",
        "//tools/base/common:tools.common",
        "//tools/base/multipreview-asm:compose-preview-detector",
        "//tools/base/preview/screenshot/screenshot-validation-api",
        "//tools/base/sdk-common:tools.sdk-common",
        "//tools/base/sdklib:tools.sdklib",
        "//tools/base/standalone-render/lib:tools.standalone-render.lib",
        "//tools/base/testutils:tools.testutils",
        "@maven//:junit.junit",
        "@maven//:org.jetbrains.kotlin.kotlin-test",
        "@maven//:org.junit.platform.junit-platform-engine",
        "@maven//:org.junit.platform.junit-platform-reporting",
    ],
)
