load("@rules_java//java:defs.bzl", "java_binary", "java_import", "java_library")
load("//tools/base/bazel:kotlin.bzl", "kotlin_library", "kotlin_test")
load("//tools/base/bazel:maven.bzl", "maven_library", "maven_repository")
load("//tools/base/preview/screenshot:version.bzl", "SCREENSHOT_TEST_PLUGIN_VERSION")
load(":compose-preview-renderer-maven-utils.bzl", "merge_deps")

kotlin_library(
    name = "tools.compose-preview-renderer",
    srcs = glob([
        "src/**/*.kt",
    ]),
    visibility = ["//visibility:public"],
    deps = [
        "//prebuilts/tools/common/lint-psi/intellij-core",
        "//tools/adt/idea/preview-elements:tools.preview-elements",
        "//tools/adt/idea/render-resources:tools.render-resources",
        "//tools/adt/idea/rendering:tools.rendering",
        "//tools/adt/idea/wear-preview-elements:tools.wear-preview-elements",
        "//tools/base/layoutlib-api:tools.layoutlib-api",
        "//tools/base/multipreview-asm:tools.compose-preview-detector",
        "//tools/base/sdklib:tools.sdklib",
        "//tools/base/standalone-render/lib:tools.standalone-render.lib",
        "@maven//:org.jetbrains.kotlin.kotlin-reflect",
        "@maven//:org.ow2.asm.asm",
    ],
)

merge_deps(
    name = "bundled_deps",
    srcs = [
        ":tools.compose-preview-renderer",
        "//prebuilts/tools/common/lint-psi/intellij-core",
        "//tools/adt/idea/compose-designer:ui-animation-tooling-internal",
        "//tools/adt/idea/layoutlib:tools.layoutlib",
        "//tools/adt/idea/layoutlib-loader:tools.layoutlib-loader",
        "//tools/adt/idea/preview-elements:tools.preview-elements",
        "//tools/adt/idea/render-resources:tools.render-resources",
        "//tools/adt/idea/rendering:tools.rendering",
        "//tools/adt/idea/wear-preview-elements:tools.wear-preview-elements",
        "//tools/analytics-library/crash:tools.analytics-crash",
        "//tools/base/apkparser:tools.binary-resources",
        "//tools/base/apkparser/analyzer:tools.analyzer",
        "//tools/base/common:tools.common",
        "//tools/base/device_validator:tools.dvlib",
        "//tools/base/environment-services:tools.environment-services",
        "//tools/base/layoutlib-api:tools.layoutlib-api",
        "//tools/base/layoutlib-extensions:tools.layoutlib-extensions",
        "//tools/base/multipreview-asm:tools.compose-preview-detector",
        # Layoutlib draws nine-patch drawables with com.android.ninepatch.NinePatch from the host classpath.
        "//tools/base/ninepatch:tools.ninepatch",
        "//tools/base/repository:tools.repository",
        "//tools/base/resource-repository:tools.resource-repository",
        "//tools/base/sdk-common:tools.sdk-common",
        "//tools/base/sdklib:tools.sdklib",
        "//tools/base/standalone-render/lib:tools.standalone-render.lib",
        "//tools/base/zipflinger",
        "@maven//:com.google.code.gson.gson",
        "@maven//:com.google.guava.guava",
        "@maven//:jakarta.xml.bind.jakarta.xml.bind-api",
        "@maven//:net.sf.kxml.kxml2",
        "@maven//:org.glassfish.jaxb.jaxb-runtime",
        "@maven//:org.jetbrains.kotlin.kotlin-reflect",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8",
        "@maven//:org.ow2.asm.asm",
        "@maven//:org.ow2.asm.asm-commons",
    ],
)

java_import(
    name = "bundled_deps_java_library",
    jars = ["bundled_deps.jar"],
)

maven_library(
    name = "compose-preview-renderer",
    srcs = [],
    bundled_deps = [":bundled_deps_java_library"],
    coordinates = "com.android.tools.compose:compose-preview-renderer",
    description = "Compose screenshot rendering tools",
    module_name = "compose-preview-renderer",
    version = SCREENSHOT_TEST_PLUGIN_VERSION,
    visibility = ["//visibility:public"],
)

maven_repository(
    name = "compose_project_deps",
    # keep sorted: for buildifier
    artifacts = [
        "@maven//:androidx.activity.activity-compose_1.8.0",
        "@maven//:androidx.annotation.annotation-jvm_1.6.0",
        "@maven//:androidx.collection.collection-ktx_1.4.0",
        "@maven//:androidx.compose.animation.animation_1.5.0",
        "@maven//:androidx.compose.compiler.compiler_1.5.1",
        "@maven//:androidx.compose.compose-bom_2024.09.00",
        "@maven//:androidx.compose.foundation.foundation-layout_1.5.0",
        "@maven//:androidx.compose.foundation.foundation_1.5.0",
        "@maven//:androidx.compose.material.material-icons-core_1.5.0",
        "@maven//:androidx.compose.material.material-ripple_1.5.0",
        "@maven//:androidx.compose.material.material_1.7.0",  # Compose BOM 2024.09.00
        "@maven//:androidx.compose.material3.material3_1.3.0",  # Compose BOM 2024.09.09
        "@maven//:androidx.compose.ui.ui-graphics_1.5.0",
        "@maven//:androidx.compose.ui.ui-test-manifest_1.7.0",  # Compose BOM 2024.09.00
        "@maven//:androidx.compose.ui.ui-tooling-preview_1.5.0",
        "@maven//:androidx.compose.ui.ui-tooling_1.7.0",  # Compose BOM 2024.09.00
        "@maven//:androidx.compose.ui.ui_1.5.0",
        "@maven//:androidx.core.core-ktx_1.13.1",
        "@maven//:androidx.lifecycle.lifecycle-common-java8_2.8.3",
        "@maven//:androidx.lifecycle.lifecycle-process_2.8.3",
        "@maven//:androidx.lifecycle.lifecycle-runtime-compose_2.8.3",
        "@maven//:androidx.lifecycle.lifecycle-runtime-ktx_2.8.3",
        "@maven//:androidx.lifecycle.lifecycle-viewmodel-ktx_2.8.3",
        "@maven//:androidx.lifecycle.lifecycle-viewmodel-savedstate_2.8.3",
        "@maven//:androidx.lifecycle.lifecycle-viewmodel_2.8.3",
        "@maven//:org.apache.commons.commons-parent_69",
        "@maven//:org.apache.commons.commons-parent_72",
        "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_1.9.0",
        "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_2.3.10",
        "@maven//:org.jetbrains.kotlin.compose-compiler-gradle-plugin_2.3.10",
        "@maven//:org.jetbrains.kotlin.kotlin-build-tools-compat_2.3.10",
        "@maven//:org.jetbrains.kotlin.kotlin-build-tools-impl_2.3.10",
        "@maven//:org.jetbrains.kotlin.kotlin-compose-compiler-plugin-embeddable_2.3.10",
        "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_1.9.0",
        "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_2.3.10",
        "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_2.3.10",
        "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugins-bom_2.3.10",
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_1.6.10",  # This is for org.jetbrains.kotlin:kotlin-compiler-embeddable:1.9.0
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_1.8.20",
        "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.3.20",
        "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_1.9.0",
        "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_2.3.20",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_2.3.10",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk7_2.3.20",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_1.8.20",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_2.3.20",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib_1.8.20",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.3.20",
        "@maven//:org.jetbrains.kotlin.plugin.compose.org.jetbrains.kotlin.plugin.compose.gradle.plugin_2.3.10",
        "@maven//:org.junit.junit-bom_5.10.2",
        "@maven//:org.junit.junit-bom_5.11.0-M2",
    ],
)

# Performance tests for Compose CLI render
kotlin_test(
    name = "perfgate-compose-cli-render-tests",
    timeout = "eternal",
    srcs = glob([
        "perf/testSrc/**/*.kt",
        "testSrc/**/*.kt",
    ]),
    # keep sorted
    data = [
        ":compose-preview-renderer",
        ":compose-preview-renderer-cli_deploy.jar",
        ":compose_project_deps",
        "//prebuilts/studio/jdk/jbr-next:jdk_runtime_files",
        "//prebuilts/studio/layoutlib:runtime",
        "//prebuilts/studio/layoutlib/data:framework_res.jar",
        "//prebuilts/studio/sdk:build-tools/latest",
        "//prebuilts/studio/sdk:platforms/android-34",
        "//tools/base/build-system:android_gradle_plugin.zip",
        "//tools/base/build-system:android_gradle_plugin_runtime_dependencies",
        "//tools/base/build-system:gradle-distrib",  # This is actually "tools/external/gradle",
        "//tools/base/build-system:gradle-runtime-maven",
        "//tools/base/standalone-render/compose-cli/testData",
    ],
    friends = [":tools.compose-preview-renderer"],
    tags = [
        "ci:perfgate-linux",
        "noci:studio-linux",
        "noci:studio-win",
    ],
    test_class = "com.android.tools.render.compose.PerfMainTest",
    deps = [
        ":compose-preview-renderer-cli-lib",
        ":tools.compose-preview-renderer",
        "//tools/base/common:tools.common",
        "//tools/base/perf-logger:studio.perf-logger_testlib",
        "//tools/base/standalone-render/lib:tools.standalone-render.lib",
        "//tools/base/testutils:tools.testutils",
        "@maven//:com.google.truth.truth",
        "@maven//:junit.junit",
        "@maven//:org.ow2.asm.asm",
    ],
)

# Render tests for Compose CLI render
kotlin_test(
    name = "compose-cli-render-tests",
    timeout = "long",
    srcs = glob(["testSrc/**/*.kt"]),
    # keep sorted
    data = [
        ":compose-preview-renderer",
        ":compose-preview-renderer-cli_deploy.jar",
        ":compose_project_deps",
        "//prebuilts/studio/jdk/jbr-next:jdk_runtime_files",
        "//prebuilts/studio/layoutlib:runtime",
        "//prebuilts/studio/layoutlib/data:framework_res.jar",
        "//prebuilts/studio/sdk:build-tools/latest",
        "//prebuilts/studio/sdk:platforms/android-34",
        "//tools/base/build-system:android_gradle_plugin.zip",
        "//tools/base/build-system:android_gradle_plugin_runtime_dependencies",
        "//tools/base/build-system:gradle-distrib",  # This is actually "tools/external/gradle",
        "//tools/base/build-system:gradle-runtime-maven",
        "//tools/base/standalone-render/compose-cli/testData",
    ],
    friends = [":tools.compose-preview-renderer"],
    jvm_flags = ["-Dtest.suite.jar=compose-cli-render-tests.jar"],
    shard_count = 3,
    tags = [
        "noci:studio-win",
    ],
    test_class = "com.android.testutils.JarTestSuite",
    deps = [
        ":compose-preview-renderer-cli-lib",
        ":tools.compose-preview-renderer",
        "//tools/base/common:tools.common",
        "//tools/base/perf-logger:studio.perf-logger_testlib",
        "//tools/base/standalone-render/lib:tools.standalone-render.lib",
        "//tools/base/testutils:tools.testutils",
        "@maven//:com.google.truth.truth",
        "@maven//:junit.junit",
        "@maven//:org.ow2.asm.asm",
    ],
)

java_library(
    name = "compose-preview-renderer-cli-lib",
    visibility = ["//visibility:public"],
    exports = [
        ":tools.compose-preview-renderer",
        "//tools/base/standalone-render/lib:tools.standalone-render.lib",
    ],
    runtime_deps = [
        "//prebuilts/tools/common/lint-psi/intellij-core",
        "//tools/adt/idea/compose-designer:ui-animation-tooling-internal",
        "//tools/adt/idea/layoutlib:tools.layoutlib",
        "//tools/adt/idea/layoutlib-loader:tools.layoutlib-loader",
        "//tools/adt/idea/preview-elements:tools.preview-elements",
        "//tools/adt/idea/render-resources:tools.render-resources",
        "//tools/adt/idea/rendering:tools.rendering",
        "//tools/adt/idea/wear-preview-elements:tools.wear-preview-elements",
        "//tools/analytics-library/crash:tools.analytics-crash",
        "//tools/base/apkparser:tools.binary-resources",
        "//tools/base/apkparser/analyzer:tools.analyzer",
        "//tools/base/common:tools.common",
        "//tools/base/device_validator:tools.dvlib",
        "//tools/base/environment-services:tools.environment-services",
        "//tools/base/layoutlib-api:tools.layoutlib-api",
        "//tools/base/layoutlib-extensions:tools.layoutlib-extensions",
        "//tools/base/multipreview-asm:tools.compose-preview-detector",
        "//tools/base/repository:tools.repository",
        "//tools/base/resource-repository:tools.resource-repository",
        "//tools/base/sdk-common:tools.sdk-common",
        "//tools/base/sdklib:tools.sdklib",
        "//tools/base/zipflinger",
        "@maven//:com.google.code.gson.gson",
        "@maven//:com.google.guava.guava",
        "@maven//:jakarta.xml.bind.jakarta.xml.bind-api",
        "@maven//:net.sf.kxml.kxml2",
        "@maven//:org.glassfish.jaxb.jaxb-runtime",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8",
        "@maven//:org.ow2.asm.asm",
        "@maven//:org.ow2.asm.asm-commons",
    ],
)

java_binary(
    name = "compose-preview-renderer-cli",
    main_class = "com.android.tools.render.common.MainKt",
    visibility = ["//visibility:public"],
    runtime_deps = [
        ":compose-preview-renderer-cli-lib",
    ],
)
