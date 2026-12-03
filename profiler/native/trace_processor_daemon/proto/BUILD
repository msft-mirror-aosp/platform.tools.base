load("//tools/base/bazel:proto.bzl", "PROTOC_VERSION", "cc_grpc_proto_library", "java_proto_library")

package(default_visibility = ["//visibility:public"])

cc_grpc_proto_library(
    name = "cc_trace_processor_service_proto",
    srcs = glob(["**/*.proto"]),
    grpc_support = 1,
    include_prefix = "proto",
)

# The following expose the TPD protos to Studio.
java_proto_library(
    name = "java_proto",
    srcs = glob(["**/*.proto"]),
    grpc_support = True,
    proto_java_runtime_library = [
        "@//prebuilts/tools/common/m2:com.google.protobuf.protobuf-java." + PROTOC_VERSION,
    ],
)
