load("@com_google_protobuf//bazel:proto_library.bzl", "proto_library")
load("@rules_java//java:defs.bzl", "java_binary")
load("//tools/base/bazel:bazel.bzl", "iml_module")
load("//tools/base/bazel:jvm_import.bzl", "jvm_import")
load("//tools/base/bazel:kotlin.bzl", "kotlin_library", "kotlin_test")
load("//tools/base/bazel:maven.bzl", "maven_library")
load("//tools/base/bazel:proto.bzl", "kotlin_proto_library")
load("//tools/base/bazel:utils.bzl", "fileset")
load("//tools/base/common:version.bzl", "BASE_VERSION")

# managed by go/iml_to_build
iml_module(
    name = "studio.android.sdktools.sdk-common",
    srcs = ["src/main/java"],
    iml_files = ["android.sdktools.sdk-common.iml"],
    # b/477303448 - Fix BoxedPrimitiveEquality error
    javacopts = ["-Xep:BoxedPrimitiveEquality:OFF"],
    jvm_target = "11",
    lint_baseline = "lint_baseline.xml",
    resources = ["src/main/resources"],
    visibility = ["//visibility:public"],
    # do not sort: must match IML order
    exports = [
        "//tools/base/layoutlib-api:studio.android.sdktools.layoutlib-api",
        "//tools/base/build-system/builder-model:studio.android.sdktools.builder-model",
        "//tools/base/common:studio.android.sdktools.common",
        "//tools/base/sdklib:studio.android.sdktools.sdklib",
        "//tools/base/sdk-common/gradle:studio.android.sdktools.sdk-common.gradle",
        "//tools/adt/idea/.idea/libraries:kxml2",
    ],
    # do not sort: must match IML order
    deps = [
        "@intellij//:intellij-sdk",
        "@intellij//:com.intellij.java",
        "//tools/base/sdk-common:aia-proto",
        "//tools/base/layoutlib-api:studio.android.sdktools.layoutlib-api",
        "//tools/base/build-system/builder-model:studio.android.sdktools.builder-model",
        "//tools/base/common:studio.android.sdktools.common",
        "//tools/base/sdklib:studio.android.sdktools.sdklib",
        "//tools/base/sdk-common/gradle:studio.android.sdktools.sdk-common.gradle",
        "//tools/adt/idea/.idea/libraries:kxml2",
        "//tools/base/annotations:studio.android.sdktools.android-annotations",
        "//tools/adt/idea/.idea/libraries:javax-inject",
        "//tools/adt/idea/.idea/libraries:studio-analytics-proto",
        "//tools/adt/idea/.idea/libraries:studio-proto",
    ],
)

# managed by go/iml_to_build
iml_module(
    name = "studio.android.sdktools.sdk-common.tests",
    iml_files = ["android.sdktools.sdk-common.tests.iml"],
    # b/477303448 - Fix BoxedPrimitiveEquality error
    javacopts = ["-Xep:BoxedPrimitiveEquality:OFF"],
    jvm_target = "11",
    # do not sort: must match IML order
    test_deps = [
        "//tools/base/sdk-common:studio.android.sdktools.sdk-common",
        "@intellij//:intellij-sdk",
        "//tools/adt/idea/.idea/libraries:junit4",
        "//tools/adt/idea/.idea/libraries:kotlin-test",
        "//tools/base/testutils:studio.android.sdktools.testutils",
        "//tools/adt/idea/.idea/libraries:mockito",
        "//tools/adt/idea/.idea/libraries:truth",
        "//tools/adt/idea/.idea/libraries:jimfs",
        "//tools/adt/idea/.idea/libraries:equalsverifier",
    ],
    test_friends = ["//tools/base/sdk-common:studio.android.sdktools.sdk-common"],
    test_resources = ["src/test/resources"],
    test_srcs = ["src/test/java"],
    visibility = ["//visibility:public"],
)

fileset(
    name = "tools.resources",
    srcs = glob(["src/main/resources/**"]),
    mappings = {
        "src/main/resources/": "",
    },
)

maven_library(
    name = "tools.sdk-common",
    srcs = glob([
        "src/main/java/**/*.java",
        "src/main/java/**/*.kt",
    ]),
    bundled_deps = [
        "//tools/base/sdk-common/gradle:tools.sdk-common.gradle.lib",
    ],
    coordinates = "com.android.tools:sdk-common",
    description = "sdk-common library used by other Android tools libraries.",
    # b/477303448 - Fix BoxedPrimitiveEquality error
    javacopts = ["-Xep:BoxedPrimitiveEquality:OFF"],
    module_name = "sdk-common",
    notice = "NOTICE",
    resource_strip_prefix = "tools/base/sdk-common",
    resources = [":tools.resources"],
    version = BASE_VERSION,
    visibility = ["//visibility:public"],
    deps = [
        "//tools/analytics-library/shared:tools.analytics-shared",
        "//tools/base/common:tools.common",
        "//tools/base/layoutlib-api:tools.layoutlib-api",
        "//tools/base/sdklib:tools.sdklib",
        "@maven//:com.google.code.gson.gson",
        "@maven//:com.google.guava.guava",
        "@maven//:com.google.protobuf.protobuf-java",
        "@maven//:javax.inject.javax.inject",
        "@maven//:net.sf.kxml.kxml2",
        "@maven//:org.apache.commons.commons-compress",
        "@maven//:org.bouncycastle.bc-jdk18on-bom",
        "@maven//:org.bouncycastle.bcpkix-jdk18on",
        "@maven//:org.bouncycastle.bcprov-jdk18on",
        "@maven//:org.glassfish.jaxb.jaxb-runtime",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8",
    ],
)

java_binary(
    name = "update_google_maven_repository_cache",
    testonly = 1,
    main_class = "com.android.ide.common.repository.UpdateGoogleMavenRepositoryCache",
    runtime_deps = [":tools.tests.testlib"],
)

kotlin_test(
    name = "tools.tests",
    srcs = glob([
        "src/test/java/**",
        "gradle/src/test/java/**",
    ]),
    data = ["//prebuilts/studio/sdk:platform-tools"],
    friends = [":tools.sdk-common"],
    jvm_flags = ["-Dtest.suite.jar=tools.tests.jar"],
    lint_baseline = "lint_baseline_tests.xml",
    resources = glob(["src/test/resources/**"]),
    test_class = "com.android.testutils.JarTestSuite",
    visibility = ["//visibility:public"],
    runtime_deps = [
        "@maven//:org.bouncycastle.bcpkix-jdk18on",
    ],
    deps = [
        ":tools.sdk-common",
        "//tools/base/annotations",
        "//tools/base/build-system/builder-model",
        "//tools/base/common:tools.common",
        "//tools/base/layoutlib-api:tools.layoutlib-api",
        "//tools/base/repository:tools.repository",
        "//tools/base/repository:tools.testlib",
        "//tools/base/sdklib:tools.sdklib",
        "//tools/base/testutils:tools.testutils",
        "@maven//:com.google.code.gson.gson",
        "@maven//:com.google.jimfs.jimfs",
        "@maven//:com.google.protobuf.protobuf-java",
        "@maven//:com.google.truth.truth",
        "@maven//:net.sf.kxml.kxml2",
        "@maven//:nl.jqno.equalsverifier.equalsverifier",
        "@maven//:org.apache.commons.commons-compress",
        "@maven//:org.jetbrains.kotlin.kotlin-stdlib-jdk8",
        "@maven//:org.jetbrains.kotlin.kotlin-test",
        "@maven//:org.mockito.mockito-core",
    ],
)

kotlin_library(
    name = "tools.sdk-common.test.util",
    srcs = [
        "src/test/java/com/android/ide/common/resources/RecordingLogger.java",
    ],
    visibility = [
        "//tools/adt/idea/rendering:__pkg__",
    ],
    deps = [
        "//tools/base/annotations",
        "//tools/base/common:tools.common",
        "@maven//:com.google.guava.guava",
    ],
)

# managed by go/iml_to_build
jvm_import(
    name = "aia-proto",
    jars = ["//tools/base/sdk-common/aia-manifest-jar-generator:proto.jar"],
    visibility = ["//visibility:public"],
)

kotlin_proto_library(
    name = "sdk_catalog_proto",
    srcs = ["src/main/proto/index.proto"],
    proto_java_runtime_library = ["@maven//:com.google.protobuf.protobuf-java"],
    strip_prefix = "tools/base/sdk-common/src/main/proto",
    visibility = ["//visibility:public"],
)

# For the Python integration tests in android-cli, which construct test catalogs.
proto_library(
    name = "sdk_catalog_proto_lib",
    srcs = ["src/main/proto/index.proto"],
    strip_import_prefix = "src/main/proto",
    visibility = ["//tools/vendor/google/android-cli/integration/analyze:__pkg__"],
)
