load("@bazel_skylib//rules:diff_test.bzl", "diff_test")
load("@rules_java//java:defs.bzl", "java_import", "java_library")
load("@rules_python//python:defs.bzl", "py_binary")
load("//tools/base/bazel:expand_template.bzl", "expand_template")
load("//tools/base/bazel:gradle.bzl", "gradle_build", "gradle_test")
load("//tools/base/bazel:maven/r8-version.bzl", "R8_VERSION")
load("//tools/base/bazel:maven.bzl", "maven_library", "maven_repository")
load("//tools/base/build-system/integration-test:common-dependencies.bzl", "KGP_FOR_TESTS", "KGP_VERSION_FOR_TESTS")
load("//tools/base/common:kotlin_version.bzl", "KOTLIN_VERSION_AGP_COMPILES_AGAINST", "KOTLIN_VERSION_AGP_DEFAULTS_TO")
load("//tools/base/common:version.bzl", "BUILD_VERSION", "GRADLE_LATEST_VERSION", "IS_AGP_RELEASE_BRANCH")
load("hybrid_build.bzl", "GRADLE_PROPERTIES")

exports_files(["convert_problems.py"])  # Needed for other BUILD files to be able to use "gradle_build"

py_binary(
    name = "convert_problems",
    srcs = ["convert_problems.py"],
    visibility = ["//visibility:public"],
)

maven_library(
    name = "tools.apksig",
    srcs = [],
    bundled_deps = [
        "//tools/apksig:apksig-all",
    ],
    coordinates = "com.android.tools.build:apksig",
    description = "Library for signing APKs and for checking that APK signatures verify on Android",
    notice = "//tools/apksig:LICENSE",
    version = BUILD_VERSION,
    visibility = ["//visibility:public"],
)

# The Gradle APIs to build against and run against.
GRADLE_VERSION = GRADLE_LATEST_VERSION

GRADLE_BASE_VERSION = GRADLE_VERSION.split("-")[0]

filegroup(
    name = "gradle-distrib",
    srcs = ["//tools/external/gradle:gradle-distrib-" + GRADLE_VERSION],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-latest-snapshot",
    srcs = ["//tools/external/gradle:gradle-distrib-latest-snapshot"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-declarative-snapshot",
    srcs = ["//tools/external/gradle:gradle-distrib-declarative-snapshot"],
    visibility = ["//visibility:public"],
)

# See https://docs.gradle.org/current/userguide/compatibility.html#kotlin
maven_repository(
    name = "gradle-runtime-maven",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.4.21",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.4.21",
    ],
    visibility = ["//visibility:public"],
)

# Gradle's bundled Kotlin plugins and their dependencies, for projects that
# apply `kotlin-dsl`.
# See https://docs.gradle.org/current/userguide/compatibility.html#kotlin
maven_repository(
    name = "gradle-bundled-kotlin-plugins",
    # keep sorted
    artifacts = [
        "@maven//:org.gradle.kotlin.kotlin-dsl.org.gradle.kotlin.kotlin-dsl.gradle.plugin_6.7.13",
        "@maven//:org.jetbrains.kotlin.kotlin-assignment-compiler-plugin-embeddable_2.4.21",
        "@maven//:org.jetbrains.kotlin.kotlin-build-tools-compat_2.4.21",
        "@maven//:org.jetbrains.kotlin.kotlin-build-tools-cri-impl_2.4.21",
        "@maven//:org.jetbrains.kotlin.kotlin-build-tools-impl_2.4.21",
        "@maven//:org.jetbrains.kotlin.kotlin-sam-with-receiver-compiler-plugin-embeddable_2.4.21",
        "@maven//:org.jetbrains.kotlin.kotlin-scripting-common_2.4.21",
        "@maven//:org.jetbrains.kotlin.kotlin-scripting-compiler-embeddable_2.4.21",
        "@maven//:org.jetbrains.kotlin.kotlin-scripting-compiler-impl-embeddable_2.4.21",
        "@maven//:org.jetbrains.kotlin.kotlin-scripting-jvm_2.4.21",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_2.4.21",
    ],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-9.9.3",
    srcs = ["//tools/external/gradle:gradle-distrib-9.9.3"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-9.8.2",
    srcs = ["//tools/external/gradle:gradle-distrib-9.8.2"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-9.7.1",
    srcs = ["//tools/external/gradle:gradle-distrib-9.7.1"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-9.6.0",
    srcs = ["//tools/external/gradle:gradle-distrib-9.6.0"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-9.5.0",
    srcs = ["//tools/external/gradle:gradle-distrib-9.5.0"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-9.5.0-milestone-7",
    srcs = ["//tools/external/gradle:gradle-distrib-9.5.0-milestone-7"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-9.5.0-milestone-5",
    srcs = ["//tools/external/gradle:gradle-distrib-9.5.0-milestone-5"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-9.4.1",
    srcs = ["//tools/external/gradle:gradle-distrib-9.4.1"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-9.4.0-rc-1",
    srcs = ["//tools/external/gradle:gradle-distrib-9.4.0-rc-1"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-9.3.1",
    srcs = ["//tools/external/gradle:gradle-distrib-9.3.1"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-9.2.1",
    srcs = ["//tools/external/gradle:gradle-distrib-9.2.1"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-9.1.0",
    srcs = ["//tools/external/gradle:gradle-distrib-9.1.0"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-9.0.0",
    srcs = ["//tools/external/gradle:gradle-distrib-9.0.0"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-8.13",
    srcs = ["//tools/external/gradle:gradle-distrib-8.13"],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "gradle-9.4.1-runtime-maven",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.3.10",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.3.10",
    ],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "gradle-9.3.1-runtime-maven",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.2.10",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.2.10",
    ],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "gradle-9.1-runtime-maven",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.2.0",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.2.0",
    ],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "gradle-8.13-runtime-maven",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.1.20",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_2.1.20",
    ],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-8.11.1",
    srcs = ["//tools/external/gradle:gradle-distrib-8.11.1"],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "gradle-8.11.1-runtime-maven",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.0.20",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_1.9.20",
    ],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-8.10.2",
    srcs = ["//tools/external/gradle:gradle-distrib-8.10.2"],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "gradle-8.10.2-runtime-maven",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_1.9.20",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_1.9.20",
    ],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-8.9",
    srcs = ["//tools/external/gradle:gradle-distrib-8.9"],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "gradle-8.9-runtime-maven",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_1.9.20",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_1.9.20",
    ],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-8.7",
    srcs = ["//tools/external/gradle:gradle-distrib-8.7"],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "gradle-8.7-runtime-maven",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_1.9.20",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_1.9.20",
    ],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-8.6",
    srcs = ["//tools/external/gradle:gradle-distrib-8.6"],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "gradle-8.6-runtime-maven",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_1.9.20",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_1.9.20",
    ],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-8.5",
    srcs = ["//tools/external/gradle:gradle-distrib-8.5"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-8.4",
    srcs = ["//tools/external/gradle:gradle-distrib-8.4"],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "gradle-8.4-runtime-maven",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_1.9.10",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib_1.9.10",
    ],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-8.2",
    srcs = ["//tools/external/gradle:gradle-distrib-8.2"],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "gradle-8.2-runtime-maven",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_1.8.20",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_1.8.20",
    ],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-8.1",
    srcs = ["//tools/external/gradle:gradle-distrib-8.1"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-8.0",
    srcs = ["//tools/external/gradle:gradle-distrib-8.0"],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "gradle-8.0-runtime-maven",
    # keep sorted
    artifacts = [
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_1.8.10",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_1.8.10",
    ],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-7.5",
    srcs = ["//tools/external/gradle:gradle-distrib-7.5"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-7.4",
    srcs = ["//tools/external/gradle:gradle-distrib-7.4"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-7.3.3",
    srcs = ["//tools/external/gradle:gradle-distrib-7.3.3"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-7.2",
    srcs = ["//tools/external/gradle:gradle-distrib-7.2"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-7.0.2",
    srcs = ["//tools/external/gradle:gradle-distrib-7.0.2"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-6.7.1",
    srcs = ["//tools/external/gradle:gradle-distrib-6.7.1"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-6.5",
    srcs = ["//tools/external/gradle:gradle-distrib-6.5"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-6.1.1",
    srcs = ["//tools/external/gradle:gradle-distrib-6.1.1"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-5.5",
    srcs = ["//tools/external/gradle:gradle-distrib-5.5"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "gradle-distrib-5.3.1",
    srcs = ["//tools/external/gradle:gradle-distrib-5.3.1"],
    visibility = ["//visibility:public"],
)

# Generates supported-versions.properties for Studio's rapid release workflows
# (https://rapid.corp.google.com/#/release/android_studio) to update
# developers.android.com release notes.
expand_template(
    name = "agp_supported_versions",
    out = "supported-versions.properties",
    substitutions = {
        "{GRADLE_DEFAULT_VERSION}": GRADLE_LATEST_VERSION,
        "{GRADLE_MINIMUM_VERSION}": GRADLE_LATEST_VERSION,
        "{KGP_DEFAULT_VERSION}": KOTLIN_VERSION_AGP_DEFAULTS_TO,
        "{KGP_MINIMUM_VERSION}": KOTLIN_VERSION_AGP_COMPILES_AGAINST,
        "{R8_DEFAULT_VERSION}": R8_VERSION,
    },
    template = "supported-versions.properties.template",
)

filegroup(
    name = "supported_versions_properties_file",
    srcs = [":agp_supported_versions"],
    visibility = ["//tools/base/common:__pkg__"],
)

java_library(
    name = "gradle-tooling-api",
    visibility = ["//tools/base/bazel:__subpackages__"],
    exports = ["@maven//:org.gradle.gradle-tooling-api"],
    runtime_deps = ["@maven//:org.slf4j.slf4j-api"],
)

GRADLE_API_JARS = {
    "gradle-api-" + GRADLE_VERSION + ".jar": "build/gradle-api-" + GRADLE_VERSION + ".jar",
    "gradle-installation-beacon-" + GRADLE_VERSION + ".jar": "build/lib/gradle-installation-beacon-" + GRADLE_BASE_VERSION + ".jar",
    "gradle-runtime-api-info-" + GRADLE_VERSION + ".jar": "build/lib/gradle-runtime-api-info-" + GRADLE_BASE_VERSION + ".jar",
}

gradle_build(
    name = "gradle_api_jar",
    build_file = "extract-gradle-api/build.gradle",
    data = [":gradle-distrib"],
    # Note that the Gradle API (the output of this Gradle build) consists of multiple jars:
    #   - gradle-api-<version>.jar
    #   - gradle-installation-beacon-<version>.jar
    #   - groovy jars
    #   - kotlin-stdlib jars
    #   - etc.
    # Currently, we extract only some of the jars that Gradle exposes as gradleApi:
    #    - gradle-api-<version>.jar and
    #    - gradle-installation-beacon-<version>.jar.
    # But we also extract
    #    - gradle-runtime-api-info-<version>.jar
    # which is not typically on the classpath for Gradle plugin tests, but Gradle's test infra
    # locates it by locating the installation beacon jar, and from that finding the
    # surrounding Gradle installation, and then finding that jar by name for Gradle 9.2.x
    #
    # Supporting that codepath requires preserving the extracted directory structure, which
    # isn't straightforward to model in Bazel. However, Gradle's internals will also work if
    # the runtime-info jar is on the classpath, so extract it here so it can be included on
    # the test runtime classpath.
    #
    # Below we expose the gradle-api jar for compilation only as gradle-api_neverlink
    # and all the jars together as runtime only for running the gradle-core unit tests.
    output_files = GRADLE_API_JARS,
    tasks = [":copyGradleApiJars"],
)

java_import(
    name = "gradle-api_neverlink",
    jars = [":gradle-api-" + GRADLE_VERSION + ".jar"],
    neverlink = 1,
    visibility = ["//visibility:public"],
)

java_import(
    name = "gradle-api_for_test_runtime",
    jars = [":" + f for f in GRADLE_API_JARS],
)

# Used for tests only.
java_library(
    name = "gradle-api",
    visibility = ["//visibility:public"],
    exports = [":gradle-api_neverlink"],  # only expose the gradle-api jar for compilation...
    runtime_deps = [":gradle-api_for_test_runtime"],  # ...but include the extra jars at runtime.
)

# Kotlin Gradle plugin dependencies for projects using Compose (these are typically used when the
# projects can't be upgraded to the latest version of the Kotlin Gradle plugin as there isn't a
# compatible Compose version yet).
# DO NOT MIX different versions in this list.
KGP_FOR_COMPOSE = [
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_1.7.20",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_1.7.20",
    "@maven//:org.jetbrains.kotlin.kotlin-android-extensions-runtime_1.7.20",
    "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_1.7.20",
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_1.7.20",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk7_1.7.20",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_1.7.20",
]

# m2 repository used by performance tests
maven_repository(
    name = "performance_test_repo",
    artifacts = KGP_FOR_TESTS + KGP_FOR_COMPOSE + [
        # todo: why are these needed?
        "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_1.6.10",
        "@maven//:org.jetbrains.kotlin.kotlin-android-extensions-runtime_1.6.10",
        "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_1.6.10",
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_1.6.10",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk7_1.6.10",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_1.6.10",
        "@maven//:org.jetbrains.kotlinx.kotlinx-coroutines-android_1.3.6",
        "@maven//:org.jetbrains.kotlinx.kotlinx-coroutines-core-common_1.3.6",
        "@maven//:androidx.activity.activity-compose_1.5.1",
        "@maven//:androidx.compose.compiler.compiler_1.3.2",
        "@maven//:androidx.compose.material.material_1.3.0",
        "@maven//:androidx.compose.animation.animation_1.3.0",
        "@maven//:androidx.compose.foundation.foundation_1.3.0",
        "@maven//:androidx.compose.material.material-icons-extended_1.3.0",
        "@maven//:androidx.compose.ui.ui-tooling_1.3.0",
        "@maven//:androidx.compose.runtime.runtime-livedata_1.3.0",
        "@maven//:androidx.appcompat.appcompat_1.3.0-beta01",
        "@maven//:androidx.lifecycle.lifecycle-livedata-ktx_2.2.0",
        "@maven//:androidx.lifecycle.lifecycle-common-java8_2.4.0",
        "@maven//:org.junit.junit-bom_5.9.2",
        "@maven//:org.junit.junit-bom_5.9.3",
        "@maven//:org.junit.junit-bom_5.10.2",
        "@maven//:org.junit.junit-bom_5.11.0-M2",
    ],
    visibility = ["//prebuilts/studio/buildbenchmarks:__subpackages__"],
)

filegroup(
    name = "agp_gradle_build_files",
    srcs = [
        "docs/build.gradle",
    ],
    visibility = ["//tools/base/build-system:__pkg__"],
)

# keep sorted
ANDROID_GRADLE_PLUGIN_SOURCE_FILES = [
    ":agp_gradle_build_files",
    "//prebuilts/tools/common/aapt/protos:agp_gradle_build_files",
    "//tools:agp_gradle_build_files",
    "//tools/base/build-analyzer/common:agp_gradle_build_files",
    "//tools/base/build-system/aapt2:agp_gradle_build_files",
    "//tools/base/build-system/aapt2-proto:agp_gradle_build_files",
    "//tools/base/build-system/aaptcompiler:agp_gradle_build_files",
    "//tools/base/build-system/builder:agp_gradle_build_files",
    "//tools/base/build-system/builder-model:agp_gradle_build_files",
    "//tools/base/build-system/builder-r8:agp_gradle_build_files",
    "//tools/base/build-system/builder-test-api:agp_gradle_build_files",
    "//tools/base/build-system/gradle-api:agp_gradle_build_files",
    "//tools/base/build-system/gradle-common-api:agp_gradle_build_files",
    "//tools/base/build-system/gradle-core:agp_gradle_build_files",
    "//tools/base/build-system/gradle-kotlin:agp_gradle_build_files",
    "//tools/base/build-system/gradle-settings:agp_gradle_build_files",
    "//tools/base/build-system/gradle-settings-api:agp_gradle_build_files",
    "//tools/base/build-system/manifest-merger:agp_gradle_build_files",
    "//tools/base/build-system/profile:agp_gradle_build_files",
    "//tools/base/build-system/shrinker:agp_gradle_build_files",
    "//tools/base/common:agp_gradle_build_files",
    "//tools/base/kotlin-multiplatform-models:agp_gradle_build_files",
    "//tools/base/kotlin-multiplatform-models/proto:agp_gradle_build_files",
    "//tools/base/mlkit-common:agp_gradle_build_files",
    "//tools/base/profgen/profgen:agp_gradle_build_files",
    "//tools/base/utp/gradle-work-action-api:agp_gradle_build_files",
    "//tools/buildSrc:agp_gradle_build_files",
    "//tools/buildSrc/base:agp_gradle_build_files",
]

gradle_build(
    name = "android_gradle_plugin",
    build_file = "//tools:agp_gradle_build_root_build_file",
    data = ANDROID_GRADLE_PLUGIN_SOURCE_FILES,
    gradle_properties = GRADLE_PROPERTIES,
    output_file = "android_gradle_plugin.zip",
    output_file_source = "dist/repo.zip",
    problems_report_path = "build/build/root/reports/problems/problems-report.html",
    repos = [
        "//tools/base:agp_dependencies",
        "//tools/base:agp_artifacts",
    ],
    tasks = [":zipPlugin"],
    visibility = ["//visibility:public"],
)

diff_test(
    name = "android_gradle_plugin_problems_test",
    failure_message = """
       Replace the known_problems.txt file in this directory with android_gradle_plugin_problems.txt from the artifacts of //tools/base/build-system:android_gradle_plugin target in this bazel invocation.

       Alternatively, run the following command to update (make sure build is executed remotely by adding --config=remote, or --config=remote-exec):
         bazel build --config=remote //tools/base/build-system:android_gradle_plugin_problems.txt && cp `bazel info bazel-genfiles`/tools/base/build-system/android_gradle_plugin_problems.txt `bazel info workspace`/tools/base/build-system/known_problems.txt
    """,
    file1 = ":android_gradle_plugin_problems.txt",
    file2 = "known_problems.txt",
    # Only run on linux, as the problems are uninterestingly different across platforms
    target_compatible_with = ["@platforms//os:linux"],
)

gradle_build(
    name = "android_gradle_plugin_9",
    build_file = "//tools:agp_gradle_build_root_build_file",
    data = ANDROID_GRADLE_PLUGIN_SOURCE_FILES,
    gradle_properties = select({
        "//tools/base/bazel:release": {
            "hybrid-build-embedded-in-bazel": "true",
            "release": IS_AGP_RELEASE_BRANCH,
            "nextMajor": "true",
        },
        "//conditions:default": {
            "hybrid-build-embedded-in-bazel": "true",
            "nextMajor": "true",
        },
    }),
    output_file = "android_gradle_plugin_9.zip",
    output_file_source = "dist/repo.zip",
    repos = [
        "//tools/base:agp_dependencies",
        "//tools/base:agp_artifacts",
    ],
    tasks = [":zipPlugin"],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "android_gradle_plugin_runtime_dependencies",
    # keep sorted
    artifacts = [
        "//prebuilts/tools/common/lint-psi/intellij-core",
        "//prebuilts/tools/common/lint-psi/kotlin-compiler",
        "//prebuilts/tools/common/lint-psi/uast",
        "//tools/analytics-library/crash:tools.analytics-crash",
        "//tools/analytics-library/protos/src/main/proto:proto",
        "//tools/analytics-library/shared:tools.analytics-shared",
        "//tools/analytics-library/tracker:tools.analytics-tracker",
        "//tools/apkzlib",
        "//tools/base/android-test/android-test-engine-result-listener:android-test-engine-result-listener",
        "//tools/base/android-test/android-test-junit-engine:android-test-engine",
        "//tools/base/android-test/coverage/agent/support:coverage-agent",
        "//tools/base/annotations:annotations",
        "//tools/base/build-system:tools.apksig",
        "//tools/base/build-system/standalone-tools",
        "//tools/base/common:tools.common",
        "//tools/base/ddmlib:tools.ddmlib",
        "//tools/base/device_validator:tools.dvlib",
        "//tools/base/emulator/proto",
        "//tools/base/layoutlib-api:tools.layoutlib-api",
        "//tools/base/lint:tools.lint-api",
        "//tools/base/lint:tools.lint-checks",
        "//tools/base/lint:tools.lint-gradle",
        "//tools/base/lint:tools.lint-model",
        "//tools/base/lint/cli",
        "//tools/base/lint/libs/lint-tests",
        "//tools/base/lint/libs/lint-typedef-remover",
        "//tools/base/repository:tools.repository",
        "//tools/base/sdk-common:tools.sdk-common",
        "//tools/base/sdklib:tools.sdklib",
        "//tools/base/signflinger",
        "//tools/base/zipflinger",
        "//tools/data-binding:tools.baseLibrary",
        "//tools/data-binding:tools.baseLibrarySupport",
        "//tools/data-binding:tools.compiler",
        "//tools/data-binding:tools.compilerCommon",
        "@maven//:androidx.lifecycle.lifecycle-runtime_2.6.1",
        "@maven//:androidx.multidex.multidex-instrumentation_2.0.0",
        "@maven//:androidx.multidex.multidex_2.0.0",
        "@maven//:com.android.tools.build.bundletool",
        "@maven//:com.android.tools.build.jetifier.jetifier-processor",
        "@maven//:com.android.tools.build.transform-api",
        "@maven//:com.android.tools.r8",
        "@maven//:com.github.javaparser.javaparser-core",
        "@maven//:com.google.api-client.google-api-client",
        "@maven//:com.google.apis.google-api-services-storage",
        "@maven//:com.google.auth.google-auth-library-bom_1.30.0",
        "@maven//:com.google.crypto.tink.tink",
        "@maven//:com.google.guava.guava",
        "@maven//:com.google.guava.guava-testlib",
        "@maven//:com.google.guava.guava_33.2.1-jre",  # Resolved by offline test projects (NowInAndroid benchmark, Wear tile screenshot tests)
        "@maven//:com.google.guava.guava_33.6.0-jre",
        "@maven//:com.google.guava.guava_33.7.2-android",
        "@maven//:com.google.http-client.google-http-client-bom_1.42.0",
        "@maven//:com.google.http-client.google-http-client-bom_1.42.3",
        "@maven//:com.google.http-client.google-http-client-bom_1.43.3",
        "@maven//:com.google.http-client.google-http-client-bom_1.45.0",
        "@maven//:com.google.http-client.google-http-client-bom_1.45.2",
        "@maven//:com.google.jimfs.jimfs",
        "@maven//:com.google.oauth-client.google-oauth-client-bom_1.34.1",
        "@maven//:com.google.oauth-client.google-oauth-client-bom_1.36.0",
        "@maven//:com.google.protobuf.protobuf-gradle-plugin",
        "@maven//:com.google.protobuf.protobuf-java-util",
        "@maven//:com.google.protobuf.protobuf-java_3.25.5",
        "@maven//:com.google.protobuf.protoc_3.25.5",
        "@maven//:com.google.truth.extensions.truth-java8-extension",
        "@maven//:com.googlecode.juniversalchardet.juniversalchardet",
        "@maven//:com.squareup.javapoet",
        "@maven//:commons-io.commons-io",
        "@maven//:gradle.plugin.org.jetbrains.gradle.plugin.idea-ext.gradle-idea-ext",
        "@maven//:io.grpc.grpc-testing",
        "@maven//:io.grpc.protoc-gen-grpc-java_1.57.0",
        "@maven//:io.netty.netty-all",
        "@maven//:javax.annotation.javax.annotation-api",
        "@maven//:net.java.dev.jna.jna-platform",
        "@maven//:net.sf.jopt-simple.jopt-simple",
        "@maven//:net.sf.proguard.proguard-gradle",
        "@maven//:nl.jqno.equalsverifier.equalsverifier",
        "@maven//:org.apache.commons.commons-compress",
        "@maven//:org.apache.groovy.groovy-all",
        "@maven//:org.apache.httpcomponents.httpmime",
        "@maven//:org.apache.maven.maven-aether-provider",
        "@maven//:org.bouncycastle.bc-jdk18on-bom",
        "@maven//:org.bouncycastle.bcpkix-jdk18on",
        "@maven//:org.bouncycastle.bcprov-jdk18on",
        "@maven//:org.eclipse.aether.aether-connector-basic",
        "@maven//:org.eclipse.aether.aether-transport-file",
        "@maven//:org.eclipse.aether.aether-transport-http",
        "@maven//:org.glassfish.jaxb.jaxb-xjc",
        "@maven//:org.gradle.gradle-tooling-api",
        "@maven//:org.gradle.plugin-compatibility.org.gradle.plugin-compatibility.gradle.plugin_1.1.0",
        "@maven//:org.jacoco.org.jacoco.agent",
        "@maven//:org.jacoco.org.jacoco.report",
        "@maven//:org.jetbrains.dokka.dokka-core",
        "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_2.5.0",
        "@maven//:org.jetbrains.kotlin.compose-compiler-gradle-plugin_2.5.0",
        "@maven//:org.jetbrains.kotlin.jvm.org.jetbrains.kotlin.jvm.gradle.plugin",
        "@maven//:org.jetbrains.kotlin.jvm.org.jetbrains.kotlin.jvm.gradle.plugin_2.5.0",
        "@maven//:org.jetbrains.kotlin.kapt.org.jetbrains.kotlin.kapt.gradle.plugin_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-annotation-processing-gradle_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-assignment-compiler-plugin-embeddable_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-build-tools-compat_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-build-tools-impl",
        "@maven//:org.jetbrains.kotlin.kotlin-build-tools-impl_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-compiler",
        "@maven//:org.jetbrains.kotlin.kotlin-compiler_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-compose-compiler-plugin-embeddable_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-compose-compiler-plugin_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-dom-api-compat_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api",
        "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-klib-commonizer-embeddable_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-parcelize-compiler_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-parcelize-runtime_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-sam-with-receiver-compiler-plugin-embeddable_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-scripting-compiler-embeddable_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-serialization-compiler-plugin-embeddable_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-serialization_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_2.1.21",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_2.2.10",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk7_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_1.8.0",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-js_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-test",
        "@maven//:org.jetbrains.kotlin.kotlin-test-junit_2.5.0",
        "@maven//:org.jetbrains.kotlin.kotlin-test_2.5.0",
        "@maven//:org.jetbrains.kotlin.multiplatform.org.jetbrains.kotlin.multiplatform.gradle.plugin_2.5.0",
        "@maven//:org.jetbrains.kotlin.plugin.compose.org.jetbrains.kotlin.plugin.compose.gradle.plugin_2.5.0",
        "@maven//:org.jetbrains.kotlin.plugin.parcelize.org.jetbrains.kotlin.plugin.parcelize.gradle.plugin_2.5.0",
        "@maven//:org.jetbrains.kotlin.plugin.serialization.org.jetbrains.kotlin.plugin.serialization.gradle.plugin_2.5.0",
        "@maven//:org.jetbrains.kotlinx.kotlinx-coroutines-android",
        "@maven//:org.jetbrains.markdown",
        "@maven//:org.junit.junit-bom_5.10.2",
        "@maven//:org.junit.junit-bom_5.11.0-M2",
        "@maven//:org.junit.junit-bom_5.14.2",
        "@maven//:org.junit.junit-bom_5.14.3",
        "@maven//:org.junit.junit-bom_5.14.4",
        "@maven//:org.junit.junit-bom_5.9.2",
        "@maven//:org.junit.junit-bom_5.9.3",
        "@maven//:org.mockito.mockito-bom_4.11.0",
        "@maven//:org.mockito.mockito-core",
        "@maven//:org.tensorflow.tensorflow-lite-metadata",
    ],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "android_gradle_plugin_gradle_api_test_repository",
    # keep sorted
    artifacts = [
        "//tools/base/sdk-common:tools.sdk-common",
        "//tools/base/testutils:tools.testutils",
        "@maven//:org.jetbrains.kotlin.kotlin-test-junit_" + KGP_VERSION_FOR_TESTS,
    ],
)

gradle_test(
    name = "android_gradle_plugin_gradle_api_test",
    build_file = "//tools:agp_gradle_build_root_build_file",
    # keep sorted
    data = [
        ":agp_gradle_build_files",
        "//tools:agp_gradle_build_files",
        "//tools/base/build-system/builder-model:agp_gradle_build_files",
        "//tools/base/build-system/builder-test-api:agp_gradle_build_files",
        "//tools/base/build-system/gradle-api:agp_gradle_build_files",
        "//tools/base/build-system/gradle-api:agp_gradle_test_files",
        "//tools/base/build-system/gradle-common-api:agp_gradle_build_files",
        "//tools/base/common:agp_gradle_build_files",
        "//tools/buildSrc:agp_gradle_build_files",
        "//tools/buildSrc/base:agp_gradle_build_files",
    ],
    gradle_properties = GRADLE_PROPERTIES,
    # keep sorted
    repos = [
        ":android_gradle_plugin_gradle_api_test_repository",
        "//tools/base:agp_artifacts",
        "//tools/base:agp_dependencies",
    ],
    tasks = [":base:gradle-api:test"],
    test_output_dir = "build/base/gradle-api/build/test-results/test",
    visibility = ["//visibility:public"],
)

gradle_build(
    name = "android_gradle_plugin_dackka_docs",
    build_file = "//tools:agp_gradle_build_root_build_file",
    data = [
        "//prebuilts/tools/common/dackka",
    ] + ANDROID_GRADLE_PLUGIN_SOURCE_FILES,
    gradle_properties = GRADLE_PROPERTIES,
    output_file = "documentation.zip",
    output_file_source = "dist/documentation.zip",
    repos = [
        "//tools/base:agp_dependencies",
        "//tools/base:agp_artifacts",
        ":metalava_tool",
    ],
    target_compatible_with = select({
        # TODO(b/202837927) Investigate getting Dackka to run on windows
        "@platforms//os:windows": ["@platforms//:incompatible"],
        "//conditions:default": [],
    }),
    tasks = [":base:build-system:docs:dackkaZip"],
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "metalava_tool",
    artifacts = [
        "@maven//:androidx.annotation.annotation_1.10.0",
        "@maven//:androidx.collection.collection_1.6.0",
        "@maven//:androidx.tracing.tracing-wire_2.0.3",
        "@maven//:ch.randelshofer.fastdoubleparser_0.8.0",
        "@maven//:com.android.tools.metalava.metalava_1.0.0-alpha16",
        "@maven//:com.google.protobuf.protobuf-bom_3.19.3",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_2.2.10",
    ],
)

gradle_build(
    name = "android_gradle_plugin_metalava_api",
    build_file = "//tools:agp_gradle_build_root_build_file",
    data = [
        "//prebuilts/tools/common/dackka",
    ] + ANDROID_GRADLE_PLUGIN_SOURCE_FILES,
    gradle_properties = GRADLE_PROPERTIES,
    output_file = "apis.zip",
    output_file_source = "dist/apis.zip",
    repos = [
        "//tools/base:agp_dependencies",
        "//tools/base:agp_artifacts",
        ":metalava_tool",
    ],
    target_compatible_with = select({
        # TODO(b/202837927) Investigate getting metalava to run on windows
        "@platforms//os:windows": ["@platforms//:incompatible"],
        "//conditions:default": [],
    }),
    tasks = [":base:gradle-api:distMetalavaApiZip"],
    visibility = ["//visibility:public"],
)

gradle_test(
    name = "android_gradle_plugin_gradle_api_metalava_test",
    build_file = "//tools:agp_gradle_build_root_build_file",
    # keep sorted
    data = [
        ":agp_gradle_build_files",
        "//tools:agp_gradle_build_files",
        "//tools/base/build-system/builder-model:agp_gradle_build_files",
        "//tools/base/build-system/builder-test-api:agp_gradle_build_files",
        "//tools/base/build-system/gradle-api:agp_gradle_build_files",
        "//tools/base/build-system/gradle-api:agp_gradle_metalava_test_files",
        "//tools/base/build-system/gradle-common-api:agp_gradle_build_files",
        "//tools/base/common:agp_gradle_build_files",
        "//tools/buildSrc:agp_gradle_build_files",
        "//tools/buildSrc/base:agp_gradle_build_files",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_2.2.10",  # Currently used by //tools/base/build-system:android_gradle_plugin_gradle_api_metalava_test
    ],
    gradle_properties = GRADLE_PROPERTIES,
    # keep sorted
    repos = [
        ":android_gradle_plugin_gradle_api_test_repository",
        ":metalava_tool",
        "//tools/base:agp_artifacts",
        "//tools/base:agp_dependencies",
    ],
    tasks = [":base:gradle-api:metalavaTest"],
    test_output_dir = "build/base/gradle-api/build/test-results/metalavaTest",
    visibility = ["//visibility:public"],
)

gradle_test(
    name = "android_gradle_plugin_gradle_common_api_metalava_test",
    build_file = "//tools:agp_gradle_build_root_build_file",
    # keep sorted
    data = [
        ":agp_gradle_build_files",
        "//tools:agp_gradle_build_files",
        "//tools/base/build-system/builder-model:agp_gradle_build_files",
        "//tools/base/build-system/builder-test-api:agp_gradle_build_files",
        "//tools/base/build-system/gradle-common-api:agp_gradle_build_files",
        "//tools/base/build-system/gradle-common-api:agp_gradle_metalava_test_files",
        "//tools/base/common:agp_gradle_build_files",
        "//tools/buildSrc:agp_gradle_build_files",
        "//tools/buildSrc/base:agp_gradle_build_files",
    ],
    gradle_properties = GRADLE_PROPERTIES,
    # keep sorted
    repos = [
        ":android_gradle_plugin_gradle_api_test_repository",
        ":metalava_tool",
        "//tools/base:agp_artifacts",
        "//tools/base:agp_dependencies",
    ],
    tasks = [":base:build-system:gradle-common-api:metalavaTest"],
    test_output_dir = "build/base/build-system/gradle-common-api/build/test-results/metalavaTest",
    visibility = ["//visibility:public"],
)

gradle_test(
    name = "android_gradle_plugin_gradle_settings_api_metalava_test",
    build_file = "//tools:agp_gradle_build_root_build_file",
    # keep sorted
    data = [
        ":agp_gradle_build_files",
        "//tools:agp_gradle_build_files",
        "//tools/base/build-system/builder-model:agp_gradle_build_files",
        "//tools/base/build-system/builder-test-api:agp_gradle_build_files",
        "//tools/base/build-system/gradle-common-api:agp_gradle_build_files",
        "//tools/base/build-system/gradle-settings-api:agp_gradle_build_files",
        "//tools/base/build-system/gradle-settings-api:agp_gradle_metalava_test_files",
        "//tools/base/common:agp_gradle_build_files",
        "//tools/buildSrc:agp_gradle_build_files",
        "//tools/buildSrc/base:agp_gradle_build_files",
    ],
    gradle_properties = GRADLE_PROPERTIES,
    # keep sorted
    repos = [
        ":android_gradle_plugin_gradle_api_test_repository",
        ":metalava_tool",
        "//tools/base:agp_artifacts",
        "//tools/base:agp_dependencies",
    ],
    tasks = [":base:build-system:gradle-settings-api:metalavaTest"],
    test_output_dir = "build/base/build-system/gradle-settings-api/build/test-results/metalavaTest",
    visibility = ["//visibility:public"],
)

# This should be kept in sync with
# tools/base/testutils/src/main/java/com/android/testutils/TestUtils.ANDROID_PLATFORM_FOR_AGP_UNIT_TESTS
filegroup(
    name = "android_platform_for_agp_unit_tests",
    srcs = ["//prebuilts/studio/sdk:platforms/android-36"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "android_platform_for_performance_tests",
    srcs = ["//prebuilts/studio/sdk:platforms/android-33_build_only"],
    visibility = [
        "//prebuilts/studio/buildbenchmarks:__pkg__",
    ],
)
