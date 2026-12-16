load("@com_google_protobuf//bazel:cc_proto_library.bzl", "cc_proto_library")
load("@rules_java//java:defs.bzl", "java_library")
load("@rules_proto//proto:defs.bzl", "proto_library")
load("//tools/base/bazel:kotlin.bzl", "kotlin_library", "kotlin_test")
load("//tools/base/bazel:maven.bzl", "maven_repository")
load("//tools/base/bazel:proto.bzl", "java_proto_library")
load("//tools/base/bazel:utils.bzl", "fileset")

fileset(
    name = "resources",
    srcs = glob([
        "src/main/resources/**",
        "src/fromGradle/resources/**",
    ]) + [
        "//prebuilts/tools/common/aapt:aapt2_version.properties",
        "//tools/base/common/agp-version/com/android:version.properties",
    ],
    mappings = {
        "src/main/resources/": "",
        "src/fromGradle/resources/": "",
        "//tools/base/common/agp-version/com/android:version.properties": "com/android/build/api/extension/impl/version.properties",
        "//prebuilts/tools/common/aapt:aapt2_version.properties": "com/android/build/gradle/internal/res/aapt2_version.properties",
    },
)

java_proto_library(
    name = "common_proto",
    srcs = ["src/main/proto/version_control_metadata.proto"],
    resource_strip_prefix = "tools/base/build-system/gradle-core/",
    visibility = ["//visibility:public"],
)

java_proto_library(
    name = "proto",
    srcs = glob(["src/main/proto/*.proto"]),
    resource_strip_prefix = "tools/base/build-system/gradle-core/",
    visibility = ["//visibility:public"],
)

proto_library(
    name = "coverage_metadata_proto",
    srcs = ["src/main/proto/coverage_metadata.proto"],
    visibility = ["//visibility:public"],
)

cc_proto_library(
    name = "coverage_metadata_cc_proto",
    visibility = ["//visibility:public"],
    deps = [":coverage_metadata_proto"],
)

kotlin_library(
    name = "gradle-core",
    srcs = glob([
        "src/fromGradle/java/**/*.kt",
        "src/fromGradle/java/**/*.java",
        "src/main/java/**/*.kt",
        "src/main/java/**/*.java",
    ]),
    lint_baseline = "lint_baseline.xml",
    lint_custom_rules = [
        "@maven//:androidx.lint.lint-gradle",  # For gradle-specific lint checks
    ],
    lint_extra_args = [
        "--disable",
        "InternalGradleApiUsage",
        "--disable",
        "InternalAgpApiUsage",
    ],
    lint_timeout = "long",
    module_name = "gradle_core",
    resource_strip_prefix = "tools/base/build-system/gradle-core",
    resources = [":resources"],
    visibility = ["//visibility:public"],
    exports = [
        "//tools/base/build-system/builder",
        "//tools/base/build-system/builder-model",
        "//tools/base/build-system/gradle-api",
    ],
    deps = [
        ":jacoco.core_neverlink",
        ":jacoco.report_neverlink",
        ":proto",
        "//tools/analytics-library/crash:tools.analytics-crash",
        "//tools/analytics-library/shared:tools.analytics-shared",
        "//tools/base/build-analyzer/common",
        "//tools/base/build-system:gradle-api_neverlink",
        "//tools/base/build-system/aapt2-proto",
        "//tools/base/build-system/aaptcompiler",
        "//tools/base/build-system/builder-r8",
        "//tools/base/build-system/builder-test-api:tools.builder-test-api",
        "//tools/base/build-system/gradle-settings-api",
        "//tools/base/build-system/standalone-tools",
        "//tools/base/common:tools.common",  # TODO: Not in the pom, but required to compile (?)
        "//tools/base/ddmlib:tools.ddmlib",
        "//tools/base/kotlin-multiplatform-models",
        "//tools/base/kotlin-multiplatform-models/proto:kotlin_multiplatform_android_models_proto_for_agp",
        "//tools/base/layoutlib-api:tools.layoutlib-api",
        "//tools/base/lint:tools.lint-model",
        "//tools/base/lint/libs/lint-typedef-remover",
        "//tools/base/mlkit-common:tools.mlkit-common",
        "//tools/base/profgen/profgen",
        "//tools/base/repository:tools.repository",
        "//tools/base/sdk-common:tools.sdk-common",
        "//tools/base/sdklib:tools.sdklib",
        "//tools/base/utp/gradle-work-action-api",
        "//tools/data-binding:tools.baseLibrary",
        "//tools/data-binding:tools.baseLibrarySupport",
        "//tools/data-binding:tools.compilerCommon",
        "@maven//:com.android.tools.build.bundletool",
        "@maven//:com.android.tools.build.jetifier.jetifier-core",
        "@maven//:com.android.tools.build.jetifier.jetifier-processor",
        "@maven//:com.android.tools.build.transform-api",
        "@maven//:com.google.code.gson.gson",
        "@maven//:com.google.crypto.tink.tink",
        "@maven//:com.google.flatbuffers.flatbuffers-java",  # For mlkit-common
        "@maven//:com.google.protobuf.protobuf-java",
        "@maven//:com.google.protobuf.protobuf-java-util",
        "@maven//:com.squareup.javapoet",
        "@maven//:commons-io.commons-io",  # TODO: remove?
        "@maven//:net.sf.jopt-simple.jopt-simple",
        "@maven//:org.apache.groovy.groovy-all",  # TODO: Not in the pom, but required to compile (?)
        "@maven//:org.apache.httpcomponents.httpmime",
        "@maven//:org.jetbrains.dokka.dokka-core",
        "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin",
        "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-idea",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8",
        "@maven//:org.jetbrains.markdown",
        "@maven//:org.ow2.asm.asm",
        "@maven//:org.ow2.asm.asm-analysis",
        "@maven//:org.ow2.asm.asm-commons",
        "@maven//:org.ow2.asm.asm-util",
        "@maven//:org.tensorflow.tensorflow-lite-metadata",  # For mlkit-common
    ],
)

java_library(
    name = "jacoco.core_neverlink",
    neverlink = 1,
    exports = ["@maven//:org.jacoco.org.jacoco.core"],
)

java_library(
    name = "jacoco.report_neverlink",
    neverlink = 1,
    exports = ["@maven//:org.jacoco.org.jacoco.report"],
)

fileset(
    name = "TestData",
    srcs = glob(["src/test/data/**"]),
    visibility = [
        ":__pkg__",
        "//tools/vendor/google/android-ndk:__pkg__",
    ],
)

maven_repository(
    name = "runtime_test_dependencies",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlinx.kotlinx-coroutines-android",
        "@maven//:org.jetbrains.kotlinx.kotlinx-coroutines-bom",
        "@maven//:org.jetbrains.kotlinx.kotlinx-coroutines-core",
    ],
    visibility = ["//visibility:private"],
)

kotlin_test(
    name = "tests",
    size = "large",
    timeout = "long",
    srcs = glob([
        "src/test/java/**/*.kt",
        "src/test/java/**/*.java",
    ]),
    add_opens = [
        "java.base/java.lang",
    ],
    data = [
        ":TestData",
        ":runtime_test_dependencies",
        "//prebuilts/studio/jdk/jdk11:jdk_runtime_files",
        "//prebuilts/studio/sdk:add-ons/addon-google_apis-google-latest",
        "//prebuilts/studio/sdk:build-tools/37.0.0",
        "//prebuilts/studio/sdk:build-tools/latest",
        "//prebuilts/studio/sdk:platform-tools",
        "//prebuilts/studio/sdk:platforms/android-24",
        "//prebuilts/studio/sdk:platforms/android-31",
        "//tools/base/build-system:android_platform_for_agp_unit_tests",
        "//tools/base/build-system/aapt2:aapt2_for_tests",
    ],
    friends = [":gradle-core"],
    jvm_flags = [
        "-Dtest.suite.jar=tests.jar",
        # TODO: Make it easier to configure AndroidLocation per project.
        "-DANDROID_PREFS_ROOT=/tmp/android_prefs_root",
    ],
    lint_baseline = "lint_baseline_tests.xml",
    resources = glob(["src/test/resources/**"]),
    tags = [
        "slow",
    ],
    # TODO: Remove the exclude list, once NDK is checked in.
    test_class = "com.android.build.gradle.internal.GradleCoreBazelSuite",
    # Specify gradle-api jar first, as kotlin-daemon-client contains older net.rubygrapefruit.platform classes
    deps = ["//tools/base/build-system:gradle-api"] + [
        ":gradle-core",
        ":proto",
        "//tools/analytics-library/crash:tools.analytics-crash",
        "//tools/analytics-library/protos/src/main/proto",
        "//tools/analytics-library/shared:tools.analytics-shared",
        "//tools/apkzlib",
        "//tools/base/annotations",
        "//tools/base/build-analyzer/common",
        "//tools/base/build-system/builder",
        "//tools/base/build-system/builder:fixtures",
        "//tools/base/build-system/builder-model",
        "//tools/base/build-system/builder-r8",
        "//tools/base/build-system/builder-test-api:tools.builder-test-api",
        "//tools/base/build-system/gradle-api",
        "//tools/base/build-system/gradle-common-api",
        "//tools/base/common:tools.common",
        "//tools/base/ddmlib:tools.ddmlib",
        "//tools/base/ddmlib:tools.ddmlib.test",
        "//tools/base/fakeadbserver:tools.fakeadbserver",
        "//tools/base/kotlin-multiplatform-models",
        "//tools/base/kotlin-multiplatform-models/proto:kotlin_multiplatform_android_models_proto_for_agp",
        "//tools/base/layoutlib-api:tools.layoutlib-api",
        "//tools/base/lint:tools.lint-model",
        "//tools/base/repository:tools.repository",
        "//tools/base/repository:tools.testlib",
        "//tools/base/sdk-common:tools.sdk-common",
        "//tools/base/sdklib:tools.sdklib",
        "//tools/base/testutils:tools.testutils",
        "//tools/base/utp/gradle-work-action-api",
        "//tools/base/zipflinger",
        "//tools/data-binding:tools.compilerCommon",
        "@maven//:com.android.tools.build.bundletool",
        "@maven//:com.android.tools.desugar_jdk_libs",
        "@maven//:com.android.tools.desugar_jdk_libs_configuration",
        "@maven//:com.android.tools.smali.smali-dexlib2",
        "@maven//:com.google.code.gson.gson",
        "@maven//:com.google.crypto.tink.tink",
        "@maven//:com.google.jimfs.jimfs",
        "@maven//:com.google.protobuf.protobuf-java",
        "@maven//:com.google.protobuf.protobuf-java-util",
        "@maven//:com.google.truth.extensions.truth-java8-extension",
        "@maven//:com.google.truth.truth",
        "@maven//:commons-io.commons-io",  # TODO: remove?
        "@maven//:junit.junit",
        "@maven//:nl.jqno.equalsverifier.equalsverifier",
        "@maven//:org.apache.groovy.groovy-all",  # required by //tools/base/build-system:gradle-api
        "@maven//:org.apache.httpcomponents.httpmime",
        "@maven//:org.jacoco.org.jacoco.core",
        "@maven//:org.jacoco.org.jacoco.report",
        "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin",
        "@maven//:org.jetbrains.kotlin.kotlin-reflect",
        "@maven//:org.jetbrains.kotlin.kotlin-test",
        "@maven//:org.jsoup.jsoup",
        "@maven//:org.mockito.kotlin.mockito-kotlin",
        "@maven//:org.mockito.mockito-core",
        "@maven//:org.ow2.asm.asm",
        "@maven//:org.ow2.asm.asm-commons",
        "@maven//:org.ow2.asm.asm-tree",
        "@maven//:org.ow2.asm.asm-util",
    ],
)

filegroup(
    name = "agp_gradle_build_files",
    srcs = glob([
        "src/main/**/*.java",
        "src/fromGradle/**/*.java",
        "src/fromGradle/**/*.kt",
        "src/fromGradle/resources/**",
        "src/main/**/*.kt",
        "src/main/proto/**/*.proto",
        "src/main/resources/**",
    ]) + [
        "NOTICE",
        "build.gradle",
    ],
    visibility = ["//tools/base/build-system:__pkg__"],
)

# The HTML, CSS and JavaScript of the HTML reports, for the tests in src/test/js.
filegroup(
    name = "coverage_report_renderer",
    srcs = glob(["src/main/resources/com/android/build/gradle/internal/coverage/renderer/**"]),
    visibility = ["//tools/base/build-system/gradle-core/src/test/js:__pkg__"],
)

filegroup(
    name = "test_report_renderer",
    srcs = glob(["src/main/resources/com/android/build/gradle/internal/test/report/renderer/**"]),
    visibility = ["//tools/base/build-system/gradle-core/src/test/js:__pkg__"],
)

# The coverage report data that CoverageReportContractTest pins, for the JavaScript tests in src/test/js.
filegroup(
    name = "coverage_report_contract_golden",
    srcs = glob(["src/test/data/coverage-report-contract/golden/**"]),
    visibility = ["//tools/base/build-system/gradle-core/src/test/js:__pkg__"],
)
