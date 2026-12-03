# Gates baremetal twins (via required_settings) and baremetal-only test targets:
# - False (default): twins unavailable; baremetal-only tests skipped (RBE, plain local, CI)
# - True: twins enabled; use alone for local runs on host or with --config=baremetal for remote

load("@bazel_skylib//rules:common_settings.bzl", "bool_flag")

package(default_visibility = ["//visibility:public"])

bool_flag(
    name = "baremetal",
    build_setting_default = False,
)

config_setting(
    name = "enabled",
    flag_values = {
        ":baremetal": "True",
    },
)
