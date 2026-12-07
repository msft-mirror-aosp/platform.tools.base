"""
This module contains maven deps which are common between integration tests
and can be combined together
"""

load(
    "//tools/base/common:kotlin_version.bzl",
    "KOTLIN_VERSION_AGP_COMPILES_AGAINST",
    "KOTLIN_VERSION_AGP_DEFAULTS_TO",
)

# KGP version used in AGP tests
# when editing this consider making a copy below so that our recipe tests can use any versions of Kotlin
KGP_VERSION_FOR_TESTS = "2.5.0-RC2"

# Minimum Kotlin Gradle plugin version that AGP supports and compiles against
MINIMUM_BUILT_IN_KOTLIN_VERSION = KOTLIN_VERSION_AGP_COMPILES_AGAINST

# Default Kotlin Gradle plugin version that AGP recommends using
BUILT_IN_KOTLIN_VERSION = KOTLIN_VERSION_AGP_DEFAULTS_TO

# KSP version used in AGP tests
KSP_VERSION_FOR_TESTS = "2.3.10"

# KGP dependencies used in AGP tests
KGP_FOR_TESTS = [
    "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.compose-compiler-gradle-plugin_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.jvm.org.jetbrains.kotlin.jvm.gradle.plugin_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kapt.org.jetbrains.kotlin.kapt.gradle.plugin_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-annotation-processing-gradle_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-compat_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-impl_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-compiler_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-compose-compiler-plugin-embeddable_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-scripting-compiler-embeddable_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-js_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.kotlin-dom-api-compat_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.multiplatform.org.jetbrains.kotlin.multiplatform.gradle.plugin_" + KGP_VERSION_FOR_TESTS,
    "@maven//:org.jetbrains.kotlin.plugin.compose.org.jetbrains.kotlin.plugin.compose.gradle.plugin_" + KGP_VERSION_FOR_TESTS,
]

KGP_2_3_10 = [
    "@maven//:org.jetbrains.kotlin.kapt.org.jetbrains.kotlin.kapt.gradle.plugin_2.3.10",
    "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_2.3.10",
    "@maven//:org.jetbrains.kotlin.jvm.org.jetbrains.kotlin.jvm.gradle.plugin_2.3.10",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-impl_2.3.10",
    "@maven//:org.jetbrains.kotlin.kotlin-compiler_2.3.10",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_2.3.10",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_2.3.10",
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.3.0",
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.3.10",
    "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_2.3.10",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_2.3.10",
    "@maven//:org.jetbrains.kotlin.kotlin-annotation-processing-gradle_2.3.10",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.3.0",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.3.10",
    "@maven//:org.jetbrains.kotlin.kotlin-test_2.3.10",
    "@maven//:org.jetbrains.kotlin.kotlin-test-junit_2.3.10",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-compat_2.3.10",
    "@maven//:org.jetbrains.kotlin.kotlin-scripting-compiler-embeddable_2.3.10",
    "@maven//:org.jetbrains.kotlin.multiplatform.org.jetbrains.kotlin.multiplatform.gradle.plugin_2.3.10",
]

KGP_2_4_0 = [
    "@maven//:org.jetbrains.kotlin.kapt.org.jetbrains.kotlin.kapt.gradle.plugin_2.4.0",
    "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_2.4.0",
    "@maven//:org.jetbrains.kotlin.jvm.org.jetbrains.kotlin.jvm.gradle.plugin_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-impl_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-compiler_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk7_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-annotation-processing-gradle_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-compat_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-scripting-compiler-embeddable_2.4.0",
    "@maven//:org.jetbrains.kotlin.multiplatform.org.jetbrains.kotlin.multiplatform.gradle.plugin_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-test_2.4.0",
    "@maven//:org.jetbrains.kotlin.kotlin-test-junit_2.4.0",
]

KGP_2_4_10 = [
    "@maven//:org.jetbrains.kotlin.kapt.org.jetbrains.kotlin.kapt.gradle.plugin_2.4.10",
    "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_2.4.10",
    "@maven//:org.jetbrains.kotlin.jvm.org.jetbrains.kotlin.jvm.gradle.plugin_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-impl_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-compiler_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk7_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-annotation-processing-gradle_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-compat_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-scripting-compiler-embeddable_2.4.10",
    "@maven//:org.jetbrains.kotlin.multiplatform.org.jetbrains.kotlin.multiplatform.gradle.plugin_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-test_2.4.10",
    "@maven//:org.jetbrains.kotlin.kotlin-test-junit_2.4.10",
]

KGP_2_4_21 = [
    "@maven//:org.jetbrains.kotlin.kapt.org.jetbrains.kotlin.kapt.gradle.plugin_2.4.21",
    "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_2.4.21",
    "@maven//:org.jetbrains.kotlin.jvm.org.jetbrains.kotlin.jvm.gradle.plugin_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-impl_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-compiler_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk7_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-annotation-processing-gradle_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-compat_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-scripting-compiler-embeddable_2.4.21",
    "@maven//:org.jetbrains.kotlin.multiplatform.org.jetbrains.kotlin.multiplatform.gradle.plugin_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-test_2.4.21",
    "@maven//:org.jetbrains.kotlin.kotlin-test-junit_2.4.21",
]

KGP_2_4_20 = [
    "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_2.4.20",
    "@maven//:org.jetbrains.kotlin.compose-compiler-gradle-plugin_2.4.20",
    "@maven//:org.jetbrains.kotlin.jvm.org.jetbrains.kotlin.jvm.gradle.plugin_2.4.20",
    "@maven//:org.jetbrains.kotlin.kapt.org.jetbrains.kotlin.kapt.gradle.plugin_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-annotation-processing-gradle_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-compat_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-impl_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-compiler_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-compose-compiler-plugin-embeddable_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-dom-api-compat_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-scripting-compiler-embeddable_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk7_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-js_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-test_2.4.20",
    "@maven//:org.jetbrains.kotlin.kotlin-test-junit_2.4.20",
    "@maven//:org.jetbrains.kotlin.multiplatform.org.jetbrains.kotlin.multiplatform.gradle.plugin_2.4.20",
    "@maven//:org.jetbrains.kotlin.plugin.compose.org.jetbrains.kotlin.plugin.compose.gradle.plugin_2.4.20",
]

KGP_2_5_0 = [
    "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_2.5.0",
    "@maven//:org.jetbrains.kotlin.compose-compiler-gradle-plugin_2.5.0",
    "@maven//:org.jetbrains.kotlin.jvm.org.jetbrains.kotlin.jvm.gradle.plugin_2.5.0",
    "@maven//:org.jetbrains.kotlin.kapt.org.jetbrains.kotlin.kapt.gradle.plugin_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-annotation-processing-gradle_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-compat_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-impl_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-compiler_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-compose-compiler-plugin-embeddable_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-dom-api-compat_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-scripting-compiler-embeddable_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk7_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-js_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-test_2.5.0",
    "@maven//:org.jetbrains.kotlin.kotlin-test-junit_2.5.0",
    "@maven//:org.jetbrains.kotlin.multiplatform.org.jetbrains.kotlin.multiplatform.gradle.plugin_2.5.0",
    "@maven//:org.jetbrains.kotlin.plugin.compose.org.jetbrains.kotlin.plugin.compose.gradle.plugin_2.5.0",
]

# Previous versions of KGP. This is used for Gradle recipe testing
KGP_2_2_21 = [
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.2.21",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.2.21",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_2.2.21",
]

KGP_2_2_10 = [
    "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_2.2.10",
    "@maven//:org.jetbrains.kotlin.compose-compiler-gradle-plugin_2.2.10",
    "@maven//:org.jetbrains.kotlin.jvm.org.jetbrains.kotlin.jvm.gradle.plugin_2.2.10",
    "@maven//:org.jetbrains.kotlin.kapt.org.jetbrains.kotlin.kapt.gradle.plugin_2.2.10",
    "@maven//:org.jetbrains.kotlin.multiplatform.org.jetbrains.kotlin.multiplatform.gradle.plugin_2.2.10",
    "@maven//:org.jetbrains.kotlin.plugin.compose.org.jetbrains.kotlin.plugin.compose.gradle.plugin_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-impl_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-compiler_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-compose-compiler-plugin-embeddable_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-dom-api-compat_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk7_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-js_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-annotation-processing-gradle_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-test_2.2.10",
    "@maven//:org.jetbrains.kotlin.kotlin-test-junit_2.2.10",
]

KGP_2_2_0 = [
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_2.2.0",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_2.2.0",
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.2.0",
    "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_2.2.0",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_2.2.0",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.2.0",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_2.2.0",
]

KGP_2_1_20 = [
    "@maven//:org.jetbrains.kotlin.kapt.org.jetbrains.kotlin.kapt.gradle.plugin_2.1.20",
    "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_2.1.20",
    "@maven//:org.jetbrains.kotlin.jvm.org.jetbrains.kotlin.jvm.gradle.plugin_2.1.20",
    "@maven//:org.jetbrains.kotlin.multiplatform.org.jetbrains.kotlin.multiplatform.gradle.plugin_2.1.20",
    "@maven//:org.jetbrains.kotlin.kotlin-android-extensions-runtime_2.1.20",
    "@maven//:org.jetbrains.kotlin.kotlin-build-tools-impl_2.1.20",
    "@maven//:org.jetbrains.kotlin.kotlin-compiler_2.1.20",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_2.1.20",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_2.1.20",
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_2.1.20",
    "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_2.1.20",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_2.1.20",
    "@maven//:org.jetbrains.kotlin.kotlin-annotation-processing-gradle_2.1.20",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib_2.1.20",
]

KGP_1_9_22 = [
    "@maven//:org.jetbrains.kotlin.kapt.org.jetbrains.kotlin.kapt.gradle.plugin_1.9.22",
    "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_1.9.22",
    "@maven//:org.jetbrains.kotlin.jvm.org.jetbrains.kotlin.jvm.gradle.plugin_1.9.22",
    "@maven//:org.jetbrains.kotlin.kotlin-android-extensions-runtime_1.9.22",
    "@maven//:org.jetbrains.kotlin.kotlin-compiler_1.9.22",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_1.9.22",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_1.9.22",
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_1.9.22",
    "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_1.9.22",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_1.9.22",
    "@maven//:org.jetbrains.kotlin.kotlin-annotation-processing-gradle_1.9.22",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_1.9.22",
]

KGP_1_8_10 = [
    "@maven//:org.jetbrains.kotlin.android.org.jetbrains.kotlin.android.gradle.plugin_1.8.10",
    "@maven//:org.jetbrains.kotlin.jvm.org.jetbrains.kotlin.jvm.gradle.plugin_1.8.10",
    "@maven//:org.jetbrains.kotlin.kotlin-android-extensions-runtime_1.8.10",
    "@maven//:org.jetbrains.kotlin.kotlin-compiler_1.8.10",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin-api_1.8.10",
    "@maven//:org.jetbrains.kotlin.kotlin-gradle-plugin_1.8.10",
    "@maven//:org.jetbrains.kotlin.kotlin-reflect_1.8.10",
    "@maven//:org.jetbrains.kotlin.kotlin-script-runtime_1.8.10",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8_1.8.10",
    "@maven//:org.jetbrains.kotlin.kotlin-annotation-processing-gradle_1.8.10",
    "@maven//:org.jetbrains.kotlin.kotlin-stdlib-common_1.8.10",
]
