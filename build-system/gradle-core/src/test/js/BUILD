load("@aspect_rules_js//js:defs.bzl", "js_test")
load("@npm_android_vsix//:defs.bzl", "npm_link_all_packages")

# Tests of the JavaScript of the HTML test and coverage reports, which gradle-core ships as resources.
# This package is a member of the pnpm workspace of //tools/base/bazel:pnpm-workspace.yaml.

npm_link_all_packages(name = "node_modules")

# The report files live in gradle-core, and rules_js can only copy source files of this package to the
# output tree. The tests read them with fs and evaluate them with vm rather than require() them, so their
# runfiles symlinks are enough.
RENDERERS = [
    "//tools/base/build-system/gradle-core:coverage_report_renderer",
    "//tools/base/build-system/gradle-core:test_report_renderer",
]

js_test(
    name = "coverage_report_renderer_test",
    size = "small",
    data = [
        "report_harness.js",
        ":node_modules/happy-dom",
    ] + RENDERERS,
    entry_point = "coverage_report_renderer_test.js",
    no_copy_to_bin = RENDERERS,
    target_compatible_with = select({
        "@platforms//os:windows": ["@platforms//:incompatible"],
        "//conditions:default": [],
    }),
)

js_test(
    name = "test_report_renderer_test",
    size = "small",
    data = [
        "report_harness.js",
        ":node_modules/happy-dom",
    ] + RENDERERS,
    entry_point = "test_report_renderer_test.js",
    no_copy_to_bin = RENDERERS,
    target_compatible_with = select({
        "@platforms//os:windows": ["@platforms//:incompatible"],
        "//conditions:default": [],
    }),
)

# Loads the coverage report data that CoverageReportContractTest generates and pins into the real report.
CONTRACT_DATA = RENDERERS + ["//tools/base/build-system/gradle-core:coverage_report_contract_golden"]

js_test(
    name = "coverage_report_contract_test",
    size = "small",
    data = [
        "report_harness.js",
        ":node_modules/happy-dom",
    ] + CONTRACT_DATA,
    entry_point = "coverage_report_contract_test.js",
    no_copy_to_bin = CONTRACT_DATA,
    target_compatible_with = select({
        "@platforms//os:windows": ["@platforms//:incompatible"],
        "//conditions:default": [],
    }),
)
