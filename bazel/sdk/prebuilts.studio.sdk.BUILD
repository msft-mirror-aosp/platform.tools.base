load("@rules_java//java:defs.bzl", "java_import")
load("//tools/base/bazel/sdk:sdk_utils.bzl", "platform_filegroup", "sdk_glob")

filegroup(
    name = "licenses",
    srcs = sdk_glob(
        include = ["licenses/**"],
    ),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "build-tools/latest",
    srcs = [":build-tools/37.0.0"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "build-tools/37.0.0",
    srcs = glob(
        include = ["*/build-tools/37.0.0/**"],
    ),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "build-tools/36.0.0",
    srcs = glob(
        include = ["*/build-tools/36.0.0/**"],
    ),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "build-tools/35.0.0",
    srcs = glob(
        include = ["*/build-tools/35.0.0/**"],
    ),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "build-tools/34.0.0",
    srcs = glob(
        include = ["*/build-tools/34.0.0/**"],
    ),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "build-tools/33.0.1",
    srcs = glob(
        include = ["*/build-tools/33.0.1/**"],
    ),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "build-tools/30.0.3",
    srcs = sdk_glob(
        include = ["build-tools/30.0.3/**"],
    ),
    visibility = [
        "//tools/adt/idea/android/integration:__pkg__",
        "//tools/adt/idea/apkanalyzer/gradle/integration-tests:__pkg__",
        "//tools/adt/idea/app-inspection/integration:__pkg__",
        "//tools/adt/idea/build-attribution:__pkg__",
        "//tools/adt/idea/compose-designer:__pkg__",
        "//tools/adt/idea/designer:__pkg__",
        "//tools/adt/idea/layout-inspector:__pkg__",
        "//tools/adt/idea/old-agp-tests:__pkg__",
        "//tools/adt/idea/profilers-integration:__pkg__",
        "//tools/adt/idea/project-system-gradle:__pkg__",
        "//tools/adt/idea/project-system-gradle-upgrade:__pkg__",
        "//tools/adt/idea/sync-perf-tests:__pkg__",
        "//tools/gradle-recipes:__pkg__",
        "//tools/vendor/google/android-ndk:__pkg__",
    ],
)

filegroup(
    name = "build-tools/30.0.2",
    srcs = glob(
        include = ["*/build-tools/30.0.2/**"],
    ),
    visibility = [
        "//tools/adt/idea/apkanalyzer/gradle/integration-tests:__pkg__",
        "//tools/adt/idea/old-agp-tests:__pkg__",
        "//tools/adt/idea/project-system-gradle-upgrade:__pkg__",
    ],
)

filegroup(
    name = "build-tools/29.0.2",
    srcs = sdk_glob(
        include = ["build-tools/29.0.2/**"],
    ),
    visibility = [
        "//prebuilts/studio/buildbenchmarks:__pkg__",
        "//tools/adt/idea/apkanalyzer/gradle/integration-tests:__pkg__",
        "//tools/adt/idea/old-agp-tests:__pkg__",
        "//tools/adt/idea/project-system-gradle-upgrade:__pkg__",
        "//tools/adt/idea/sync-perf-tests:__pkg__",
        "//tools/base/build-system/previous-versions:__pkg__",
    ],
)

filegroup(
    name = "build-tools/28.0.3",
    srcs = sdk_glob(
        include = ["build-tools/28.0.3/**"],
    ),
    visibility = [
        "//prebuilts/studio/buildbenchmarks:__pkg__",
        "//tools/adt/idea/apkanalyzer/gradle/integration-tests:__pkg__",
        "//tools/adt/idea/old-agp-tests:__pkg__",
        "//tools/adt/idea/sync-perf-tests:__pkg__",
    ],
)

filegroup(
    name = "build-tools/28.0.0",
    srcs = sdk_glob(
        include = ["build-tools/28.0.0/**"],
    ),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "build-tools/27.0.3",
    srcs = sdk_glob(
        include = ["build-tools/27.0.3/**"],
    ),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "build-tools/27.0.1",
    srcs = sdk_glob(
        include = ["build-tools/27.0.1/**"],
    ),
    visibility = [
        "//tools/base/build-system/integration-test:__subpackages__",
    ],
)

filegroup(
    name = "build-tools/27.0.0",
    srcs = sdk_glob(
        include = ["build-tools/27.0.0/**"],
    ),
    visibility = [
        "//tools/base/build-system/integration-test:__subpackages__",
    ],
)

filegroup(
    name = "build-tools/26.0.2",
    srcs = sdk_glob(
        include = ["build-tools/26.0.2/**"],
    ),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "build-tools/26.0.0",
    srcs = sdk_glob(
        include = ["build-tools/26.0.0/**"],
    ),
    visibility = [
        "//tools/base/build-system/gradle-core:__pkg__",
    ],
)

filegroup(
    name = "platform-tools",
    srcs = sdk_glob(
        include = ["platform-tools/**"],
    ),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "platforms/latest_build_only",
    srcs = [":platforms/android-34_build_only"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "platforms/latest",
    srcs = [":platforms/android-36"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "platforms/latest-preview",
    srcs = [":platforms/android-34"],  # Currently there isn't a preview available
    visibility = ["//visibility:public"],
)

filegroup(
    name = "platforms/latest/framework.aidl",
    srcs = ["@androidsdk//:platforms/android-34/framework.aidl"],
    visibility = ["//visibility:public"],
)

# Use this target to compile against.
# Note: these stubbed classes will not be available at runtime.
java_import(
    name = "platforms/latest_jar",
    jars = ["@androidsdk//:platforms/android-34/android.jar"],
    neverlink = 1,
    visibility = [
        "//tools/adt/idea/streaming/screen-sharing-agent:__pkg__",
        "//tools/base/adb-proxy/reverse-daemon:__pkg__",
        "//tools/base/app-inspection/agent:__pkg__",
        "//tools/base/app-inspection/inspectors:__subpackages__",
        "//tools/base/deploy/agent/runtime:__pkg__",
        "//tools/base/dynamic-layout-inspector/agent:__subpackages__",
        "//tools/base/experimental/live-sql-inspector:__pkg__",
        "//tools/base/profiler/app:__pkg__",
        "//tools/base/studio-leakcanary:__subpackages__",
        "//tools/base/ui-inspector/agent:__subpackages__",
        "//tools/base/ui-inspector/art-tooling:__subpackages__",
        "//tools/vendor/google/android-cli/interact:__pkg__",
    ],
)

# Use this target for tests that need the presence of the android classes during test runs.
# Note: these are stubbed classes.
java_import(
    name = "platforms/latest_runtime_jar",
    testonly = 1,
    jars = ["@androidsdk//:platforms/android-34/android.jar"],
    visibility = [
        "//tools/base/app-inspection/inspectors:__subpackages__",
        "//tools/base/dynamic-layout-inspector/agent:__subpackages__",
    ],
)

platform_filegroup(
    name = "platforms/android-37.1",
    visibility = ["//visibility:public"],
)

platform_filegroup(
    name = "platforms/android-37",
    visibility = ["//visibility:public"],
)

platform_filegroup(
    name = "platforms/android-36.1",
    visibility = ["//visibility:public"],
)

platform_filegroup(
    name = "platforms/android-36",
    visibility = ["//visibility:public"],
)

platform_filegroup(
    name = "platforms/android-Baklava",
    visibility = ["//visibility:public"],
)

platform_filegroup(
    name = "platforms/android-35",
    visibility = ["//visibility:public"],
)

platform_filegroup(
    name = "platforms/android-34",
    visibility = ["//visibility:public"],
)

platform_filegroup(
    name = "platforms/android-33",
    visibility = ["//visibility:public"],
)

# Version-specific rule public while tests transition to platform 32
platform_filegroup(
    name = "platforms/android-32",
    visibility = ["//visibility:public"],
)

# Version-specific rule public while tests transition to platform 32
platform_filegroup(
    name = "platforms/android-31",
    visibility = ["//visibility:public"],
)

platform_filegroup(
    name = "platforms/android-30",
    #visibility = ["//visibility:private"],
    visibility = [
        "//tools/adt/idea/debuggers:__pkg__",
        "//tools/base/build-system/integration-test:__subpackages__",
    ],
)

platform_filegroup(
    name = "platforms/android-29",
    visibility = [
        "//prebuilts/studio/buildbenchmarks:__pkg__",
        "//tools/base/build-system/integration-test:__subpackages__",
    ],
)

platform_filegroup(
    name = "platforms/android-28",
    visibility = [
        "//prebuilts/studio/buildbenchmarks:__pkg__",
        "//tools/adt/idea/apkanalyzer/gradle/integration-tests:__pkg__",
        "//tools/adt/idea/old-agp-tests:__pkg__",
        "//tools/vendor/google/lldb-integration-tests:__pkg__",
    ],
)

platform_filegroup(
    name = "platforms/android-27",
    # TODO: Restrict the visibility of this group. Although the comment above says "private", the default
    # visibility is public.
)

platform_filegroup(
    name = "platforms/android-25",
    visibility = [
        "//tools/adt/idea/android-uitests:__pkg__",
        "//tools/vendor/google/android-apk:__subpackages__",
    ],
)

platform_filegroup(
    name = "platforms/android-24",
    visibility = [
        "//tools/adt/idea/android-uitests:__pkg__",
        "//tools/base/build-system/gradle-core:__pkg__",
        "//tools/base/build-system/integration-test:__subpackages__",
        "//tools/data-binding:__pkg__",
    ],
)

platform_filegroup(
    name = "platforms/android-23",
    visibility = [
        "//tools/adt/idea/android-uitests:__pkg__",
        "//tools/base/build-system/integration-test:__subpackages__",
    ],
)

platform_filegroup(
    name = "platforms/android-21",
    visibility = ["//tools/base/build-system/integration-test:__subpackages__"],
)

platform_filegroup(
    name = "platforms/android-19",
    visibility = ["//tools/base/build-system/integration-test:__subpackages__"],
)

filegroup(
    name = "emulator",
    srcs = select({
        "//tools/base/bazel/platforms:macos-arm64": [":emulator-arm64"],
        "//conditions:default": [":emulator-x86_64"],
    }),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "emulator-x86_64",
    srcs = sdk_glob(include = ["emulator/**"]),
)

filegroup(
    name = "emulator-arm64",
    srcs = sdk_glob(include = ["emulator-arm64/**"]),
)

filegroup(
    name = "emulator_next",
    srcs = select({
        "//tools/base/bazel/platforms:macos-arm64": [":emulator_next-arm64"],
        "//conditions:default": [":emulator_next-x86_64"],
    }),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "emulator_next-x86_64",
    srcs = sdk_glob(include = ["emulators/latest/**"]),
)

filegroup(
    name = "emulator_next-arm64",
    srcs = sdk_glob(include = ["emulators-arm64/latest/**"]),
)

alias(
    name = "system_image_android-30_default",
    actual = select({
        "//tools/base/bazel/platforms:macos-arm64": "@system_image_android-30_default_arm64//:arm64-android-30-images",
        "//conditions:default": "@system_image_android-30_default_x86_64//:x86_64-android-30-images",
    }),
    visibility = ["//visibility:public"],
)

alias(
    name = "system_image_android-31_default",
    actual = select({
        "//tools/base/bazel/platforms:macos-arm64": "@system_image_android-31_default_arm64//:arm64-android-31-images",
        "//conditions:default": "@system_image_android-31_default_x86_64//:x86_64-android-31-images",
    }),
    visibility = ["//visibility:public"],
)

alias(
    name = "system_image_android-32_aosp_atd",
    actual = select({
        "//tools/base/bazel/platforms:macos-arm64": "@system_image_android-32_aosp_atd_arm64//:arm64-android-32AospAtd-images",
        "//conditions:default": "@system_image_android-32_aosp_atd_x86_64//:x86_64-android-32AospAtd-images",
    }),
    visibility = ["//visibility:public"],
)

alias(
    name = "system_image_android-32_default",
    actual = select({
        "//tools/base/bazel/platforms:macos-arm64": "@system_image_android-32_default_arm64//:arm64-android-32-images",
        "//conditions:default": "@system_image_android-32_default_x86_64//:x86_64-android-32-images",
    }),
    visibility = ["//visibility:public"],
)

alias(
    name = "system_image_android-33_default",
    actual = select({
        "//tools/base/bazel/platforms:macos-arm64": "@system_image_android-33_default_arm64//:arm64-android-33-images",
        "//conditions:default": "@system_image_android-33_default_x86_64//:x86_64-android-33-images",
    }),
    visibility = ["//visibility:public"],
)

alias(
    name = "system_image_android-CANARY_r11_default",
    actual = select({
        "//tools/base/bazel/platforms:macos-arm64": "@system_image_android-CANARY_r11_default_arm64//:arm64-android-CANARY_r11-images",
        "//conditions:default": "@system_image_android-CANARY_r11_default_x86_64//:x86_64-android-CANARY_r11-images",
    }),
    visibility = ["//visibility:public"],
)

alias(
    name = "system_image_android-33_aosp_atd",
    actual = select({
        "//tools/base/bazel/platforms:macos-arm64": "@system_image_android-33_aosp_atd_arm64//:arm64-android-33AospAtd-images",
        "//conditions:default": "@system_image_android-33_aosp_atd_x86_64//:x86_64-android-33AospAtd-images",
    }),
    visibility = ["//visibility:public"],
)

alias(
    name = "system_image_android-33PlayStore_default",
    actual = select({
        "//tools/base/bazel/platforms:macos-arm64": "@system_image_android-33PlayStore_default_arm64//:arm64-android-33PlayStore-images",
        "//conditions:default": "@system_image_android-33PlayStore_default_x86_64//:x86_64-android-33PlayStore-images",
    }),
    visibility = ["//visibility:public"],
)

alias(
    name = "system_image_android-34_aosp_atd",
    actual = select({
        "//tools/base/bazel/platforms:macos-arm64": "@system_image_android-34_aosp_atd_arm64//:arm64-android-34AospAtd-images",
        "//conditions:default": "@system_image_android-34_aosp_atd_x86_64//:x86_64-android-34AospAtd-images",
    }),
    visibility = ["//visibility:public"],
)

alias(
    name = "system_image_android-34_default",
    actual = select({
        "//tools/base/bazel/platforms:macos-arm64": "@system_image_android-34_default_arm64//:arm64-android-34-images",
        "//conditions:default": "@system_image_android-34_default_x86_64//:x86_64-android-34-images",
    }),
    visibility = ["//visibility:public"],
)

alias(
    name = "system_image_android-35_default",
    actual = select({
        "//tools/base/bazel/platforms:macos-arm64": "@system_image_android-35_default_arm64//:arm64-android-35-images",
        "//conditions:default": "@system_image_android-35_default_x86_64//:x86_64-android-35-images",
    }),
    visibility = ["//visibility:public"],
)

alias(
    name = "system_image_android-35PlayStore_default",
    actual = select({
        "//tools/base/bazel/platforms:macos-arm64": "@system_image_android-35PlayStore_default_arm64//:arm64-android-35PlayStore-images",
        "//conditions:default": "@system_image_android-35PlayStore_default_x86_64//:x86_64-android-35PlayStore-images",
    }),
    visibility = ["//visibility:public"],
)

alias(
    name = "system_image_android-37_default",
    actual = select({
        "//tools/base/bazel/platforms:macos-arm64": "@system_image_android-37_default_arm64//:arm64-android-37-images",
        "//conditions:default": "@system_image_android-37_default_x86_64//:x86_64-android-37-images",
    }),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "add-ons/addon-google_apis-google-latest",
    srcs = ["add-ons/addon-google_apis-google-24"],
    visibility = ["//visibility:public"],
)

filegroup(
    name = "add-ons/addon-google_apis-google-24",
    srcs = sdk_glob(["add-ons/addon-google_apis-google-24/**"]),
)

filegroup(
    name = "docs",
    srcs = sdk_glob(["docs/**"]),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "ndk-bundle",
    srcs = sdk_glob(
        include = ["ndk-bundle/**"],
        exclude = [
            "ndk-bundle/platforms/android-19/**",
            "ndk-bundle/platforms/android-21/**",
        ],
    ),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "ndk",
    srcs = sdk_glob(
        include = ["ndk/28.2.13676358/**"],
        exclude = [
            "ndk/28.2.13676358/**/*.pyc",
            # Bazel can't handle paths with spaces in them.
            "ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/python3/lib/python3.11/site-packages/setuptools/command/launcher manifest.xml",
            "ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/python3/lib/python3.11/site-packages/setuptools/script (dev).tmpl",
            "ndk/28.2.13676358/toolchains/llvm/prebuilt/darwin-x86_64/python3/lib/python3.11/site-packages/setuptools/command/launcher manifest.xml",
            "ndk/28.2.13676358/toolchains/llvm/prebuilt/darwin-x86_64/python3/lib/python3.11/site-packages/setuptools/script (dev).tmpl",
        ],
    ),
    visibility = ["//visibility:public"],
)

# NDK r20b is used for AGP tests that require RenderScript support.
filegroup(
    name = "ndk-20",
    srcs = sdk_glob(
        include = ["ndk/20.1.5948944/**"],
        exclude = ["ndk/20.1.5948944/**/*.pyc"],
    ),
    visibility = ["//visibility:public"],
)

# NDK r31 is the first NDK with native linux-arm64 host toolchains. It is only
# checked in for linux-arm64 hosts (see dev-sdk-packages-linux-arm64), so this
# is empty unless the target platform is linux on aarch64, e.g.
# --platforms=//tools/base/bazel/platforms:linux-arm64, or
# //tools/base/bazel/platforms:linux on an arm64 host once that platform takes
# its CPU from @platforms//host.
filegroup(
    name = "ndk-31-linux-arm64",
    srcs = select({
        "//tools/base/bazel/platforms:linux-aarch64": glob(
            include = ["linux-arm64/ndk/31.0.16996043/**"],
            exclude = ["linux-arm64/ndk/31.0.16996043/**/*.pyc"],
        ),
        "//conditions:default": [],
    }),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "cmake",
    srcs = sdk_glob(
        include = ["cmake/**"],
        exclude = ["cmake/**/Help/**"],
    ),
    visibility = ["//visibility:public"],
)

filegroup(
    name = "sources",
    srcs = sdk_glob(["sources/**"]),
    visibility = ["//visibility:public"],
)
