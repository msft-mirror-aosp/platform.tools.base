load("@rules_cc//cc:defs.bzl", "cc_library")
load("@rules_java//java:defs.bzl", "JavaInfo", "java_library")
load(":functions.bzl", "label_workspace_path")
load(":kotlin.bzl", "kotlin_library")
load(":maven.bzl", "maven_library")
load(":merge_archives.bzl", "merge_jars")
load(":utils.bzl", "java_jarjar")

# Enum-like values to determine the language the gen_proto rule will compile
# the .proto files to.
proto_languages = struct(
    CPP = 0,
    JAVA = 1,
    KOTLIN = 2,
)

# This version of protoc is the one currently used in the studio-sdk.jar
# It will be used to pin the version of protoc used to generate protofiles for analytics.
# Please do not remove or change it unless the version in the platform has changed
INTELLIJ_PLATFORM_PROTO_VERSION = "3.25.5"
INTELLIJ_PLATFORM_GRPC_VERSION = "1.66.0"
INTELLIJ_PLATFORM_KOTLIN_GRPC_PLUGIN_VERSION = "1.4.1"

PROTOC_VERSION = "3.25.5"
PROTOC_GRPC_VERSION = "1.57.0"

PROTO_DISABLE_CHECKS_JAVACOPTS = [
    "-XepDisableAllChecks",
    "-Xlint:none",
    "-nowarn",
    "-g:none",
]

# Minimal gRPC dependencies needed to compile protoc-gen-grpc-java generated stubs (no transport).
_GRPC_JAVA_STUB_DEPS = [
    "@maven//:io.grpc.grpc-api",
    "@maven//:io.grpc.grpc-core",
    "@maven//:io.grpc.grpc-protobuf",
    "@maven//:io.grpc.grpc-stub",
]

# Full gRPC Java runtime/transport dependencies used by kotlin_proto_library when use_grpc_okhttp = False.
_GRPC_JAVA_FULL_DEPS = _GRPC_JAVA_STUB_DEPS + [
    "@maven//:io.grpc.grpc-auth",
    "@maven//:io.grpc.grpc-context",
    "@maven//:io.grpc.grpc-inprocess",
    "@maven//:io.grpc.grpc-netty",
    "@maven//:io.grpc.grpc-netty-shaded",
    "@maven//:io.grpc.grpc-okhttp",
    "@maven//:io.grpc.grpc-protobuf-lite",
    "@maven//:io.grpc.grpc-util",
]

ProtoPackageInfo = provider(fields = ["proto_src", "proto_paths"])

def _neverlink_java_library_impl(ctx):
    output = ctx.attr.dep[JavaInfo].java_outputs[0]
    return [
        JavaInfo(
            output_jar = output.class_jar,
            compile_jar = output.compile_jar or output.class_jar,
            neverlink = True,
        ),
    ]

neverlink_java_library = rule(
    implementation = _neverlink_java_library_impl,
    attrs = {
        "dep": attr.label(providers = [JavaInfo], mandatory = True),
    },
    provides = [JavaInfo],
)

def _gen_proto_impl(ctx):
    inputs = ctx.files.srcs + ctx.files.include

    name = ctx.attr.name
    args = ctx.actions.args()
    args.use_param_file("@%s")
    args.set_param_file_format("multiline")

    proto_paths = []
    workspace_roots = []
    for src_target in ctx.attr.srcs:
        if ctx.attr.strip_prefix:
            if src_target.label.workspace_root:
                proto_paths.append(src_target.label.workspace_root + "/" + ctx.attr.strip_prefix)
            else:
                proto_paths.append(ctx.attr.strip_prefix)
        elif src_target.label.workspace_root:
            workspace_roots.append(src_target.label.workspace_root)
        if ProtoPackageInfo in src_target:
            for path in src_target[ProtoPackageInfo].proto_paths:
                proto_paths.append(path)
        else:
            # if src_target doesn't have ProtoPackageInfo provider that should be used to look up proto files
            # then we're going to path where the proto file is placed.
            proto_paths.append(label_workspace_path(src_target.label))
    proto_paths.extend(workspace_roots)

    label_dir = label_workspace_path(ctx.label)
    for dep in ctx.attr.deps:
        if dep[ProtoPackageInfo].proto_paths:
            for path in dep[ProtoPackageInfo].proto_paths:
                proto_paths.append(path)
        else:
            proto_paths.append(label_workspace_path(dep.label))

        inputs += dep[ProtoPackageInfo].proto_src

    # De-duplicate proto_paths while preserving order.
    unique_proto_paths = []
    proto_paths_seen = {}
    for p in proto_paths:
        if p not in proto_paths_seen:
            unique_proto_paths.append(p)
            proto_paths_seen[p] = True
    proto_paths = unique_proto_paths

    args.add_all(proto_paths, format_each = "--proto_path=%s")
    args.add_all(ctx.files.srcs)

    # Try to generate cc protos first.
    if ctx.attr.target_language == proto_languages.CPP:
        out_path = ctx.var["GENDIR"] + "/" + label_dir
        args.add("--cpp_out=" + out_path)
        if ctx.executable.grpc_plugin != None and ctx.executable.grpc_plugin.path != None:
            args.add("--grpc_out=" + out_path)
            args.add("--plugin=protoc-gen-grpc=" + ctx.executable.grpc_plugin.path)
        outs = ctx.outputs.outs

        # Try to generate java protos only if we won't generate cc protos
    elif ctx.attr.target_language == proto_languages.JAVA:
        srcjar = ctx.outputs.outs[0]  # outputs.out size should be 1
        outs = [ctx.actions.declare_file(srcjar.basename + ".jar")]

        out_path = outs[0].path
        args.add("--java_out=" + out_path)
        if ctx.executable.grpc_plugin != None:
            args.add("--java_rpc_out=" + out_path)
            args.add("--plugin=protoc-gen-java_rpc=" + ctx.executable.grpc_plugin.path)
    elif ctx.attr.target_language == proto_languages.KOTLIN:
        kotlin_src_dir = ctx.actions.declare_directory(name + "/kotlin")
        outs = [kotlin_src_dir]
        out_path = kotlin_src_dir.path
        args.add("--kotlin_out=" + out_path)
        if ctx.executable.grpc_plugin != None:
            args.add("--grpckt_out=" + out_path)
            args.add("--plugin=protoc-gen-grpckt=" + ctx.executable.grpc_plugin.path)

    tools = []
    if ctx.executable.grpc_plugin != None:
        tools.append(ctx.executable.grpc_plugin)

    ctx.actions.run(
        mnemonic = "GenProto",
        inputs = inputs,
        outputs = outs,
        tools = tools,
        arguments = [args],
        executable = ctx.executable.protoc,
    )

    if ctx.attr.target_language == proto_languages.JAVA:
        # This is required because protoc only understands .jar extensions, but Bazel
        # requires source JAR files end in .srcjar.
        ctx.actions.run_shell(
            mnemonic = "FixProtoSrcJar",
            inputs = outs,
            outputs = [srcjar],
            command = "cp " + srcjar.path + ".jar" + " " + srcjar.path,
        )

    return [ProtoPackageInfo(
        proto_src = inputs,
        proto_paths = proto_paths,
    )] + ([DefaultInfo(files = depset([kotlin_src_dir]))] if ctx.attr.target_language == proto_languages.KOTLIN else [])

_gen_proto_rule = rule(
    provides = [DefaultInfo, ProtoPackageInfo],
    attrs = {
        "srcs": attr.label_list(
            allow_files = [".proto"],
            providers = [[ProtoPackageInfo], [DefaultInfo]],
        ),
        "deps": attr.label_list(
            allow_files = False,
            providers = [ProtoPackageInfo],
        ),
        "include": attr.label(
            allow_files = [".proto"],
        ),
        "protoc": attr.label(
            cfg = "exec",
            executable = True,
            mandatory = True,
            allow_single_file = True,
        ),
        "grpc_plugin": attr.label(
            cfg = "exec",
            executable = True,
        ),
        "target_language": attr.int(),
        "strip_prefix": attr.string(default = ""),
        "outs": attr.output_list(),
    },
    output_to_genfiles = True,
    implementation = _gen_proto_impl,
)

def java_proto_library(
        name,
        srcs = None,
        proto_deps = [],
        java_deps = [],
        visibility = None,
        grpc_support = False,
        protoc_version = PROTOC_VERSION,
        protoc_grpc_version = PROTOC_GRPC_VERSION,
        proto_java_runtime_library = ["@maven//:com.google.protobuf.protobuf-java"],
        strip_prefix = "",
        skip_default_includes = False,
        grpc_java_deps = _GRPC_JAVA_STUB_DEPS,
        **kwargs):
    """Compiles protobuf into a .jar file and optionally creates a maven artifact.

    NOTE: Be cautious to use this rule. You may need to use android_java_proto_library or
    studio_java_proto_library instead.  See the comments in android_java_proto_library rule
    before using it.

    Args:
      name: Name of the rule.
      srcs:  A list of file names of the protobuf definition to compile.
      proto_deps: A list of dependent proto_library to compile the library.
      java_deps: An additional java libraries to be packaged into the library.
      visibility: Visibility of the rule.
      grpc_support: True if the proto library requires grpc protoc plugin.
      protoc_version: The protoc version to use.
      protoc_grpc_version: A version of the grpc protoc plugin to use.
      proto_java_runtime_library: A label of java_library to be loaded at runtime.
      strip_prefix: A directory prefix to remove from source files when compiling protos,
                    so they can be properly found when included from other protos.
                    If source files are in an external repository, the repository root is already
                    stripped, so it should not be included.
                    E.g. if the proto you want to include is build at my/target/path/foo.proto,
                    but it's included as just "path/foo.proto", you can specify
                    strip_prefix="my/target". (In terms of the protoc command run, this means that
                    it will get "--proto_path=my/target" as an extra argument).
      skip_default_includes: don't add //tools/base/bazel:common-java_proto as a dependency.
                             This should probably only be used by
                             //tools/base/bazel:common-java_proto itself.
      grpc_java_deps: A list of gRPC java_library labels added when grpc_support is True.
      **kwargs: other arguments accepted by bazel rule `java_library` are passed untouched.
    """

    # Targets that require grpc support should specify the version of protoc-gen-grpc-java plugin.
    if grpc_support and not protoc_grpc_version:
        fail("grpc support was requested, but the version of grpc java protoc plugin was not specified")

    srcs_name = name + "_srcs"
    outs = [srcs_name + ".srcjar"]
    _gen_proto_rule(
        name = srcs_name,
        srcs = srcs,
        deps = proto_deps + ([] if skip_default_includes else ["@//tools/base/bazel:common-java_proto_srcs"]),
        outs = outs,
        protoc = "@//prebuilts/tools/common/m2:com.google.protobuf.protoc." + protoc_version + "_exe",
        grpc_plugin =
            "@//prebuilts/tools/common/m2:io.grpc.protoc-gen-grpc-java." + protoc_grpc_version + "_exe" if grpc_support else None,
        target_language = proto_languages.JAVA,
        visibility = visibility,
        strip_prefix = strip_prefix,
    )

    grpc_extra_deps = [
        "@//prebuilts/tools/common/m2:javax.annotation.javax.annotation-api.1.3.2",
    ] + grpc_java_deps
    use_protoc_compile_runtime = (
        protoc_version == PROTOC_VERSION and
        "@maven//:com.google.protobuf.protobuf-java" in proto_java_runtime_library
    )
    proto_compile_runtime = (
        ["@//tools/base/bazel:protobuf-java-protoc-compile_neverlink"] if use_protoc_compile_runtime else list(proto_java_runtime_library)
    )
    runtime_deps = list(kwargs.pop("runtime_deps", []))
    if use_protoc_compile_runtime:
        for d in proto_java_runtime_library:
            if d not in runtime_deps:
                runtime_deps.append(d)
    java_deps = list(proto_compile_runtime) + [
        d
        for d in java_deps
        if d not in proto_compile_runtime and (
            not use_protoc_compile_runtime or
            d != "@maven//:com.google.protobuf.protobuf-java"
        )
    ]
    if grpc_support:
        java_deps += [d for d in grpc_extra_deps if d not in java_deps]
    java_library(
        name = name,
        srcs = outs,
        deps = java_deps,
        runtime_deps = runtime_deps,
        javacopts = kwargs.pop("javacopts", []) + ["--release", "8"] + PROTO_DISABLE_CHECKS_JAVACOPTS,
        visibility = visibility,
        **kwargs
    )

def studio_java_proto_library(**kwargs):
    """A convenience wrapper around java_proto_library for usage in Studio.

    It uses the runtime included in the IJ platform and the appropriate protoc version.
    """

    java_proto_library(
        proto_java_runtime_library = [
            "@intellij//:intellij-sdk",
        ],
        protoc_version = INTELLIJ_PLATFORM_PROTO_VERSION,
        **kwargs
    )

def android_java_proto_library(
        name,
        srcs = None,
        grpc_support = False,
        protoc_grpc_version = PROTOC_GRPC_VERSION,
        java_deps = [],
        proto_deps = [],
        visibility = None,
        **kwargs):
    """Compiles protobuf into a .jar file in Android Studio compatible runtime version.

    Unlike java_proto_library rule defined above, android_java_proto_library
    repackage com.google.protobuf.* dependencies to com.android.tools.idea.protobuf
    by applying JarJar tool after the protobuf compilation. This repackaging is necessary
    in order to avoid version incompatibility to IntelliJ platform runtime dependencies.

    tl;dr; Use this rule if your proto library is linked to Android Studio, otherwise
    use java_proto_library.

    NOTE: The repackaged runtime is at //tools/base/bazel:studio-proto.

    Args:
      name: Name of the rule.
      srcs:  A list of file names of the protobuf definition to compile.
      grpc_support: True if the proto library requires grpc protoc plugin.
      protoc_grpc_version: A version of the grpc protoc plugin to use.
      java_deps: Any additional java libraries to be packaged into the library.
      proto_deps: Any protos depended upon by the protos in this library (via `import`)
      visibility: Visibility of the rule.
      **kwargs: other arguments accepted by bazel rule `java_proto_library` are passed untouched.
    """
    internal_name = "_" + name + "_internal"
    java_proto_library(
        name = internal_name,
        srcs = srcs,
        grpc_support = grpc_support,
        protoc_grpc_version = protoc_grpc_version,
        proto_java_runtime_library = [
            "@//prebuilts/tools/common/m2:com.google.protobuf.protobuf-java." + PROTOC_VERSION,
        ],
        java_deps = java_deps,
        proto_deps = proto_deps,
        **kwargs
    )
    java_jarjar(
        name = name,
        srcs = [":" + internal_name],
        rules = "//tools/base/bazel:jarjar_rules.txt",
        visibility = visibility,
    )

def cc_grpc_proto_library(
        name,
        srcs = [],
        deps = [],
        includes = [],
        visibility = None,
        grpc_support = False,
        protoc_version = PROTOC_VERSION,
        tags = None,
        target_compatible_with = [],
        include_prefix = None):
    outs = []
    hdrs = []
    proto_deps = []  # Assumes c++ deps point to *_grpc_proto_library packages
    for src in srcs:
        # .proto suffix should not be present in the output files. They are named after the path of
        # the proto within its package, which also supports protos from other repositories.
        p_name = native.package_relative_label(src).name[:-len(".proto")]
        outs.append(p_name + ".pb.cc")
        hdrs.append(p_name + ".pb.h")
        if grpc_support:
            outs.append(p_name + ".grpc.pb.cc")
            hdrs.append(p_name + ".grpc.pb.h")
    for dep in deps:
        proto_deps.append(dep + "_srcs")
    proto_deps.append("@//tools/base/bazel:common-java_proto_srcs")

    _gen_proto_rule(
        name = name + "_srcs",
        srcs = srcs,
        deps = proto_deps,
        outs = outs + hdrs,
        protoc = "@com_google_protobuf//:protoc",
        grpc_plugin = "@grpc//src/compiler:grpc_cpp_plugin" if grpc_support else None,
        target_language = proto_languages.CPP,
        tags = tags,
        target_compatible_with = target_compatible_with,
    )
    cc_library(
        name = name,
        srcs = outs + hdrs,
        deps = deps + (["@grpc//:grpc++"] if grpc_support else []) + ["@com_google_protobuf//:protobuf"],
        includes = includes,
        visibility = visibility,
        tags = tags,
        hdrs = hdrs,
        copts = [],
        strip_include_prefix = ".",
        include_prefix = include_prefix,
        target_compatible_with = target_compatible_with,
    )

def maven_proto_library(
        name,
        srcs = None,
        proto_deps = [],
        java_deps = [],
        java_exports = [],
        coordinates = "",
        visibility = None,
        grpc_support = False,
        protoc_version = PROTOC_VERSION,
        protoc_grpc_version = PROTOC_GRPC_VERSION,
        proto_java_runtime_library = ["@maven//:com.google.protobuf.protobuf-java"],
        **kwargs):
    # Targets that require grpc support should specify the version of protoc-gen-grpc-java plugin.
    if grpc_support and not protoc_grpc_version:
        fail("grpc support was requested, but the version of grpc java protoc plugin was not specified")

    srcs_name = name + "_srcs"
    outs = [srcs_name + ".srcjar"]
    _gen_proto_rule(
        name = srcs_name,
        srcs = srcs,
        deps = proto_deps + ["//tools/base/bazel:common-java_proto_srcs"],
        outs = outs,
        protoc = "@//prebuilts/tools/common/m2:com.google.protobuf.protoc." + protoc_version + "_exe",
        grpc_plugin =
            "@//prebuilts/tools/common/m2:io.grpc.protoc-gen-grpc-java." + protoc_grpc_version + "_exe" if grpc_support else None,
        target_language = proto_languages.JAVA,
        visibility = visibility,
    )

    grpc_extra_deps = ["@maven//:javax.annotation.javax.annotation-api"]  # CompileOnly should not make it into the pom
    java_deps = list(java_deps) + (grpc_extra_deps if grpc_support else [])
    java_deps += proto_java_runtime_library

    use_protoc_compile_runtime = (
        protoc_version == PROTOC_VERSION and (
            "@maven//:com.google.protobuf.protobuf-java" in proto_java_runtime_library or
            "@maven//:com.google.protobuf.protobuf-java" in java_exports
        )
    )
    if coordinates:
        bundled_deps = list(kwargs.pop("bundled_deps", []))
        prepend_compile_deps = (
            ["@//tools/base/bazel:protobuf-java-protoc-compile_neverlink"] if use_protoc_compile_runtime else []
        )
        maven_library(
            name = name,
            srcs = outs,
            bundled_deps = bundled_deps,
            prepend_compile_deps = prepend_compile_deps,
            deps = java_deps,
            exports = java_exports,
            coordinates = coordinates,
            javacopts = kwargs.pop("javacopts", []) + PROTO_DISABLE_CHECKS_JAVACOPTS,
            visibility = visibility,
            **kwargs
        )
    else:
        runtime_deps = list(kwargs.pop("runtime_deps", []))
        compile_deps = list(java_deps)
        if use_protoc_compile_runtime:
            if "@maven//:com.google.protobuf.protobuf-java" in compile_deps and "@maven//:com.google.protobuf.protobuf-java" not in runtime_deps:
                runtime_deps.append("@maven//:com.google.protobuf.protobuf-java")
            compile_deps = ["@//tools/base/bazel:protobuf-java-protoc-compile_neverlink"] + [
                d
                for d in compile_deps
                if d != "@maven//:com.google.protobuf.protobuf-java"
            ]
        java_library(
            name = name,
            srcs = outs,
            deps = compile_deps,
            runtime_deps = runtime_deps,
            exports = java_exports,
            javacopts = kwargs.pop("javacopts", []) + ["--release", "8"] + PROTO_DISABLE_CHECKS_JAVACOPTS,
            visibility = visibility,
            **kwargs
        )

def kotlin_proto_library(
        name,
        srcs = None,
        proto_deps = [],
        deps = [],
        visibility = None,
        grpc_support = False,
        protoc_version = INTELLIJ_PLATFORM_PROTO_VERSION,
        protoc_java_grpc_version = INTELLIJ_PLATFORM_GRPC_VERSION,
        protoc_kotlin_grpc_version = INTELLIJ_PLATFORM_KOTLIN_GRPC_PLUGIN_VERSION,
        proto_java_runtime_library = ["@intellij//:intellij-sdk"],
        proto_kotlin_runtime_library = ["@//prebuilts/tools/common/m2:com.google.protobuf.protobuf-kotlin." + INTELLIJ_PLATFORM_PROTO_VERSION],
        strip_prefix = "",
        skip_default_includes = False,
        use_grpc_okhttp = False,
        **kwargs):
    """Compiles protobuf into a kotlin library.

    This has two output targets that can be consumed by other rules:
    - :name is a kotlin_library that includes generated kotlin sources and depends on generated java sources
    - :name.jar is a merged jar containing both the kotlin and java classes.
    Probably you want the former if you're writing a kotlin_library or the like, and the latter if you're
    importing into an iml_module.

    NOTE: Be cautious to use this rule. You may need to use android_java_proto_library instead.
    See the comments in android_java_proto_library rule before using it.
    Be cautious to override the versions as they may not be compatible with each other.

    Args:
      name: Name of the rule.
      srcs:  A list of file names of the protobuf definition to compile.
      proto_deps: A list of dependent proto_library to compile the library.
      deps: Additional jvm libraries to be packaged into the library.
      visibility: Visibility of the rule.
      grpc_support: True if the proto library requires grpc protoc plugin.
      protoc_version: The protoc version to use.
      protoc_java_grpc_version: A version of the java grpc protoc plugin to use.
      protoc_kotlin_grpc_version: A version of the kotlin grpc protoc plugin to use.
      proto_java_runtime_library: A label of java_library to be loaded at runtime.
      proto_kotlin_runtime_library: A label of kotlin_library to be loaded at runtime.
      strip_prefix: A directory prefix to remove from source files when compiling protos,
                    so they can be properly found when included from other protos.
                    If source files are in an external repository, the repository root is already
                    stripped, so it should not be included.
                    E.g. if the proto you want to include is build at my/target/path/foo.proto,
                    but it's included as just "path/foo.proto", you can specify
                    strip_prefix="my/target". (In terms of the protoc command run, this means that
                    it will get "--proto_path=my/target" as an extra argument).
      skip_default_includes: don't add //tools/base/bazel:common-java_proto as a dependency.
                             This should probably only be used by
                             //tools/base/bazel:common-java_proto itself.
      use_grpc_okhttp: Use okhttp instead of netty for gRPC. okhttp is a much lighter dependency
                       than netty, and so is especially useful for small tools.
      **kwargs: other arguments accepted by bazel rule `kotlin_library` are passed untouched.
    """

    # Targets that require grpc support should specify the version of protoc-gen-grpc-java plugin.
    if grpc_support and not protoc_kotlin_grpc_version:
        fail("grpc support was requested, but the version of grpc kotlin protoc plugin was not specified")

    java_proto_name = "%s_partial_java_internal" % name
    java_proto_label = ":" + java_proto_name

    if use_grpc_okhttp:
        grpc_java_deps = _GRPC_JAVA_STUB_DEPS + [
            "@maven//:io.grpc.grpc-okhttp",
            "@maven//:com.squareup.okhttp.okhttp",
        ]
    else:
        grpc_java_deps = _GRPC_JAVA_FULL_DEPS

    # Generate a java_proto_library target implicitly as a dependency of the kotlin target.
    java_proto_library(
        name = java_proto_name,
        srcs = srcs,
        proto_deps = proto_deps,
        java_deps = list(deps),
        visibility = visibility,
        grpc_support = grpc_support,
        protoc_version = protoc_version,
        protoc_grpc_version = protoc_java_grpc_version,
        proto_java_runtime_library = proto_java_runtime_library,
        strip_prefix = strip_prefix,
        grpc_java_deps = grpc_java_deps,
    )

    kt_srcs_name = name + "_srcs"
    kt_srcs_label = ":" + kt_srcs_name

    # Generate kotlin wrapper source code on top of the java_proto_library.
    _gen_proto_rule(
        name = kt_srcs_name,
        srcs = srcs,
        deps = proto_deps + ([] if skip_default_includes else ["@//tools/base/bazel:common-java_proto_srcs"]),
        outs = [],
        protoc = "@//prebuilts/tools/common/m2:com.google.protobuf.protoc." + protoc_version + "_exe",
        grpc_plugin =
            "@//prebuilts/tools/common/m2:io.grpc.protoc-gen-grpc-kotlin-" + protoc_kotlin_grpc_version + "-jdk8" if grpc_support else None,
        target_language = proto_languages.KOTLIN,
        visibility = visibility,
        strip_prefix = strip_prefix,
    )

    # Ideally "@maven//:io.grpc.grpc-kotlin-stub" is the only element needed in grpc_extra_deps.
    # However adding "io.grpc.grpc-kotlin-stub" to maven artifacts breaks versions of other grpc libraries.
    # As an alternative, we add the jar of "io.grpc.grpc-kotlin-stub" and its dependencies.
    grpc_extra_deps = [
        "@//prebuilts/tools/common/m2:io.grpc.grpc-kotlin-stub." + protoc_kotlin_grpc_version,
        "@maven//:org.jetbrains.kotlinx.kotlinx-coroutines-core",
    ] + ([
        "@maven//:io.grpc.grpc-api",
        "@maven//:io.grpc.grpc-stub",
    ] if use_grpc_okhttp else grpc_java_deps)
    extra_deps = list(deps) + (grpc_extra_deps if grpc_support else []) + proto_kotlin_runtime_library
    kotlin_deps = list(proto_java_runtime_library) + [java_proto_label] + [
        d
        for d in extra_deps
        if d not in proto_java_runtime_library and d != java_proto_label
    ]

    kotlin_library(
        name = name,
        srcs = [kt_srcs_label],
        deps = kotlin_deps,
        visibility = visibility,
        exports = [java_proto_label],
        **kwargs
    )

    merge_jars(
        name = name + "_merged",
        out = name + ".jar",
        jars = [":lib%s.jar" % java_proto_name, ":lib%s.jar" % name],
        visibility = visibility,
    )
