load("@rules_android//providers:providers.bzl", "AndroidIdeInfo", "AndroidLibraryResourceClassJarProvider", "AndroidNativeLibsInfo")
load("@rules_android//rules:rules.bzl", "aar_import")
load("@rules_java//java:defs.bzl", "JavaInfo", "java_common")
load("@rules_license//rules:license.bzl", "license")
load(":functions.bzl", "create_option_file")
load(":jvm_import.bzl", "jvm_import")
load(":kotlin.bzl", "DEFAULT_JVM_TARGET", "kotlin_library")
load(":merge_archives.bzl", "run_singlejar")
load(":utils.bzl", "is_release")

def generate_pom(
        ctx,
        group,
        artifact,
        version,
        output_pom,
        deps = [],
        deps_compile_only = [],
        exports = [],
        description = None,
        pom_name = None,
        source = None,
        export = False,
        properties = None,
        properties_files = None,
        version_property = None,
        exclusions = None):
    inputs = []
    args = []

    # Input file to take as base
    if source:
        args += ["-i", source.path]
        inputs.append(source)

    # Output file
    args += ["-o", output_pom.path]

    args += ["-x"] if export else []

    # Overrides
    if group:
        args += ["--group", group]
    if artifact:
        args += ["--artifact", artifact]
    if version:
        args += ["--version", version]
    if description:
        args += ["--description", description]
    if pom_name:
        args += ["--pom_name", pom_name]
    if properties:
        args += ["--properties", properties.path]
        inputs.append(properties)
    if properties_files:
        args += ["--properties", ":".join([file.path for file in properties_files])]
        inputs += properties_files
    if version_property:
        args += ["--version_property", version_property]

    # Exclusions
    if exclusions:
        for (dependency, exclusions) in exclusions.items():
            args += ["--exclusion", dependency, ",".join([e for e in exclusions])]

    if deps_compile_only:
        args += ["--deps_compile_only", ":".join([p.path for p in deps_compile_only])]
    args += ["--deps", ":".join([dep.path for dep in deps])]
    args += ["--exports", ":".join([dep.path for dep in exports])]
    inputs += deps + exports + deps_compile_only

    ctx.actions.run(
        mnemonic = "GenPom",
        inputs = inputs,
        outputs = [output_pom],
        arguments = args,
        executable = ctx.executable._pom,
    )

def _zipper(actions, zipper, desc, map_file, files, out):
    zipper_args = ["c", out.path]
    zipper_args.append("@" + map_file.path)
    actions.run(
        inputs = files + [map_file],
        outputs = [out],
        executable = zipper,
        arguments = zipper_args,
        progress_message = desc,
        mnemonic = "zipper",
    )

# Rule set that supports both Java and Maven providers, still under development

MavenInfo = provider(fields = {
    "pom": "A File referencing the pom",
    "repo_path": "A String with the repo relative path",
    "files": "The files of this artifact",
    "transitive": "The transitive files of this artifact",
})

def _maven_artifact_impl(ctx):
    files = [(ctx.attr.repo_path + "/" + file.basename, file) for file in ctx.files.files]
    return [
        DefaultInfo(files = depset(ctx.files.files)),
        MavenInfo(
            pom = ctx.file.pom,
            files = files,
            transitive = depset(direct = files, transitive = [d[MavenInfo].transitive for d in ctx.attr.deps]),
        ),
    ]

_maven_artifact = rule(
    implementation = _maven_artifact_impl,
    attrs = {
        "files": attr.label_list(allow_files = True),
        "deps": attr.label_list(),
        "pom": attr.label(allow_single_file = True),
        "repo_path": attr.string(),
        "repo_root_path": attr.string(),
    },
)

# Files that should be excluded from glob() expressions
# when collecting files from repository.
_REPO_GLOB_EXCLUDES = [
    "resolver-status.properties",
    "_remote.repositories",
    "maven-metadata-*.xml",
    "maven-metadata-*.xml.sha1",
]

def _get_artifact_dir(repo_root_path, repo_path):
    if repo_root_path and repo_path:
        return repo_root_path + "/" + repo_path + "/"
    elif repo_path:
        return repo_path + "/"
    else:
        return ""

def maven_artifact(
        name,
        pom,
        repo_path = "",
        repo_root_path = "",
        parent = None,
        deps = [],
        **kwargs):
    artifact_dir = _get_artifact_dir(repo_root_path, repo_path)
    _maven_artifact(
        name = name,
        pom = pom,
        repo_path = repo_path,
        repo_root_path = repo_root_path,
        files = native.glob(
            include = [artifact_dir + "**"],
            exclude = [artifact_dir + "**/" + exclude for exclude in _REPO_GLOB_EXCLUDES],
        ),
        deps = ([parent] if parent else []) + deps,
        **kwargs
    )

def _maven_import_impl(ctx):
    jars = []
    java_infos = []
    aar_dep = ctx.attr.aar_dep
    for dep in ctx.attr.java_deps + ([aar_dep] if aar_dep else []):
        info = dep[JavaInfo]
        java_infos.append(info)
        jars.extend([java_out.class_jar for java_out in info.outputs.jars])

    java_infos += [dep[JavaInfo] for dep in ctx.attr.exports]

    data_deps = []
    data_deps += ctx.attr.deps if ctx.attr.deps else []
    data_deps += ctx.attr.exports if ctx.attr.exports else []
    data_deps += ctx.attr.original_deps if ctx.attr.original_deps else []
    data_deps += [ctx.attr.parent] if ctx.attr.parent else []

    mavens = [dep[MavenInfo] for dep in data_deps]
    files = [(ctx.attr.repo_path + "/" + file.basename, file) for file in ctx.files.files]

    names = []
    for jar in jars:
        name = jar.basename
        if jar.extension:
            name = jar.basename[:-len(jar.extension) - 1]
        names.append(name)

    aar_providers = []
    if ctx.attr.aar_dep:
        aar_providers = [
            aar_dep[AndroidIdeInfo],
            aar_dep[AndroidLibraryResourceClassJarProvider],
            aar_dep[AndroidNativeLibsInfo],
        ]
    return [
        DefaultInfo(files = depset(jars)),
        MavenInfo(
            pom = ctx.file.pom,
            files = files,
            transitive = depset(direct = files, transitive = [info.transitive for info in mavens]),
        ),
        java_common.merge(java_infos),
    ] + aar_providers

_maven_import = rule(
    doc = """
Imports java dependencies to be used by Maven rules.

Args:
  java_deps: The list of java deps provided by this target (if any).
  aar_dep: The aar dependency provided by this target (if any).
  files: A list of maven files to make available.
  deps: The list of Maven deps required by this target.
  repo_path: A path prefix used for all files.
  repo_root_path: unused.
  exports: Maven deps to make available to users of this rule.
  parent: A Maven dep to make available to users of this rule.
  pom: The Maven pom file.
  notice: A notice file to make available to users of this rule.
  original_deps: Additional targets to provide to users of this rule.
  srcjar: unused.
    """,
    implementation = _maven_import_impl,
    attrs = {
        "java_deps": attr.label_list(providers = [JavaInfo]),
        "aar_dep": attr.label(providers = [
            AndroidIdeInfo,
            AndroidLibraryResourceClassJarProvider,
            AndroidNativeLibsInfo,
            JavaInfo,
        ]),
        "files": attr.label_list(allow_files = True),
        "deps": attr.label_list(providers = [MavenInfo]),
        "exports": attr.label_list(providers = [MavenInfo]),
        "repo_path": attr.string(),
        "repo_root_path": attr.string(),
        "parent": attr.label(),
        "pom": attr.label(allow_single_file = True),
        "original_deps": attr.label_list(),
        "srcjar": attr.label(allow_files = True),
    },
)

def _for_target(x, y):
    idx = x.rfind(":")
    if idx != -1:
        prefix = x[:idx + 1]
        target_name = x[idx + 1:]
    else:
        prefix = ""
        target_name = x

    # We use the hash of the string rather than the whole string, since otherwise the path
    # gets to be too long on windows.
    return prefix + "for_" + str(abs(hash(target_name + "_for_" + y)))

def maven_import(
        name,
        jars = [],
        aar = None,
        deps = [],
        original_deps = [],
        repo_root_path = "",
        repo_path = "",
        classifiers = [],
        deps_with_exclusions = [],
        exclusions_for_parents = {},
        exports = [],
        **kwargs):
    """Imports jars with a pom and parent attributes for use with Maven rules.

    A jvm_import target, ${name}_jars, is generated to import all jars and classes
    from aars. If an aar is specified, an aar_import target, ${name}_aar, is also
    generated.

    Files at repo_root_path and repo_path are included in the _maven_import target.
    This includes the NOTICE file.

    A note on exclusions:
    If we have A -> B -> C, and A excludes C in the context of B, we'd expect the
    maven_import for A to include deps_with_exclusions = [B], and the maven_import
    for B should have exclusions_for_parents = { A: [C] }. B will then generate
    additional targets like :B_for_A which exclude the dependency on C, and :A will
    depend on those instead of the normal dependency on :B.

    Args:
        name: The name for the maven_import target.
        jars: The list of jars to import.
        aar: The aar (if any) to import.
        deps: The list of deps the imported jars depend on.
        original_deps: Additional targets to provide to users of this rule.
        repo_root_path: The root repository path, for globbing additional files.
        repo_path: A subpath under repo_root_path, for globbing additional files.
        classifiers: unused.
        deps_with_exclusions: The dependencies of this rule for which this artifact
            has declared exclusions.
        exclusions_for_parents: A map of dependant artifact to dependencies of this
            rule that should be excluded in the context of the dependant.
        exports: The exported dependencies of this library.
        **kwargs: See arguments for _maven_import.
    """
    java_import_name = name + "_jars"
    aar_import_name = name + "_aar"
    renamed_deps = {d: _for_target(d, name) if d in deps_with_exclusions else d for d in deps}
    renamed_exports = {e: _for_target(e, name) if e in deps_with_exclusions else e for e in exports}

    jvm_import(
        name = java_import_name,
        jars = jars,
        deps = renamed_deps.values(),
    )
    if aar:
        aar_import(
            name = aar_import_name,
            aar = aar,
            deps = renamed_deps.values(),
        )

    for parent, exclusions in exclusions_for_parents.items():
        jvm_import(
            name = _for_target(name, parent) + "_jars",
            jars = jars,
            deps = [renamed for (d, renamed) in renamed_deps.items() if d not in exclusions],
        )
        if aar:
            aar_import(
                name = _for_target(name, parent) + "_aar",
                aar = aar,
                deps = [renamed for (d, renamed) in renamed_deps.items() if d not in exclusions],
            )

    artifact_dir = _get_artifact_dir(repo_root_path, repo_path)
    license_texts = native.glob([artifact_dir + "NOTICE"])
    if license_texts:
        license(
            name = name + "_license",
            license_text = license_texts[0],
        )
    _maven_import(
        name = name,
        java_deps = [":" + java_import_name],
        aar_dep = (":" + aar_import_name) if aar else None,
        deps = renamed_deps.values(),
        original_deps = original_deps,
        repo_path = repo_path,
        repo_root_path = repo_root_path,
        files = native.glob(
            include = [artifact_dir + "**"],
            exclude = [artifact_dir + "**/" + exclude for exclude in _REPO_GLOB_EXCLUDES],
        ),
        package_metadata = [":" + name + "_license"] if license_texts else [],
        tags = ["require_license"],
        exports = renamed_exports.values(),
        **kwargs
    )

    for parent, exclusions in exclusions_for_parents.items():
        _maven_import(
            name = _for_target(name, parent),
            java_deps = [":" + _for_target(name, parent) + "_jars"],
            aar_dep = (":" + _for_target(name, parent) + "_aar") if aar else None,
            deps = [renamed for (d, renamed) in renamed_deps.items() if d not in exclusions],
            original_deps = original_deps,
            repo_path = repo_path,
            repo_root_path = repo_root_path,
            files = native.glob(
                include = [artifact_dir + "**"],
                exclude = [artifact_dir + "**/" + exclude for exclude in _REPO_GLOB_EXCLUDES],
            ),
            package_metadata = [":" + name + "_license"] if license_texts else [],
            tags = ["require_license"],
            exports = [renamed for (e, renamed) in renamed_exports.items() if e not in exclusions],
            **kwargs
        )

MavenRepoInfo = provider(fields = {
    "artifacts": "The list of files in the repo",
    "manifest": "The repo's manifest file with short paths for test rules",
    "build_manifest": "The repo's manifest file with full paths for build rules",
})

def _maven_repository_impl(ctx):
    rel_paths = []
    files = []
    artifacts = depset(
        direct = [f for artifact in ctx.attr.artifacts for f in artifact[MavenInfo].files],
        transitive = [artifact[MavenInfo].transitive for artifact in ctx.attr.artifacts] if ctx.attr.include_transitive_deps else [],
    )

    # Redundancy check:
    if not ctx.attr.allow_duplicates:
        has_duplicates = False
        rem = {a: True for a in ctx.attr.artifacts}
        for b in ctx.attr.artifacts:
            b_items = {e: None for e in b[MavenInfo].transitive.to_list()}
            for a in ctx.attr.artifacts:
                if a != b:
                    included = True
                    for e in a[MavenInfo].files:
                        if e not in b_items:
                            included = False
                            break
                    if included:
                        rem[a] = False
                        print("%s is redundant as it's a dependency of %s" % (a.label, b.label))
                        has_duplicates = True
        if has_duplicates:
            print("The minimum set of dependencies is:\n" + ",\n".join(["\"%s\"" % str(a.label) for a, v in rem.items() if v]))
            fail("Duplicated/Redundant dependencies found.")

    for r, f in artifacts.to_list():
        files.append(f)
        rel_paths.append((r, f))

    build_manifest_content = "".join([k + "=" + v.path + "\n" for k, v in rel_paths])
    manifest_content = "".join([k + "=" + v.short_path + "\n" for k, v in rel_paths])

    ctx.actions.write(ctx.outputs.manifest, manifest_content)
    build_manifest = create_option_file(ctx, ctx.label.name + ".build.manifest", build_manifest_content)

    zip_manifest_content = "".join([ctx.attr.zip_prefix + k + "=" + v.path + "\n" for k, v in rel_paths])
    zip_manifest = create_option_file(ctx, ctx.label.name + ".zip.manifest", zip_manifest_content)
    _zipper(ctx.actions, ctx.executable._zipper, "Creating repo zip", zip_manifest, files, ctx.outputs.zip)

    runfiles = ctx.runfiles(files = [ctx.outputs.manifest] + files)
    return [
        DefaultInfo(
            # Do not include the zip as a default output (like _deploy.jar)
            files = depset([ctx.outputs.manifest]),
            runfiles = runfiles,
        ),
        MavenRepoInfo(
            artifacts = files,
            manifest = ctx.outputs.manifest,
            build_manifest = build_manifest,
        ),
    ]

# Creates a maven repo with the given artifacts and all their transitive dependencies.
#
# The rule exposes a MavenRepoInfo provider and outputs a manifest file. The manifest file contains
# relative runfile paths, which are available only during bazel run/test (see
# https://docs.bazel.build/versions/master/skylark/rules.html#runfiles-location).
# If the repo is used as part of a Bazel rule, the provider should be used instead to obtain the
# full paths to each of the artifacts.
#
# Usage:
# maven_repository(
#     name = The name of the rule. The output of the rule will be ${name}.manifest.
#     artifacts = A list of all maven_library artifacts to add to the repo.
#     include_transitive_deps = Also include the transitive dependencies of artifacts in the repo.
# )
maven_repository = rule(
    attrs = {
        "artifacts": attr.label_list(providers = [MavenInfo]),
        "include_transitive_deps": attr.bool(default = True),
        "allow_duplicates": attr.bool(default = True),
        "zip_prefix": attr.string(default = ""),
        "_zipper": attr.label(
            default = Label("@bazel_tools//tools/zip:zipper"),
            cfg = "exec",
            executable = True,
        ),
    },
    outputs = {
        "manifest": "%{name}.manifest",
        "zip": "%{name}.zip",
    },
    implementation = _maven_repository_impl,
)

def split_coordinates(coordinates, version):
    parts = coordinates.split(":")
    if len(parts) != (2 if version else 3) or "" in parts:
        fail(
            "Could not determine maven_library version.\n" +
            "Invalid maven_library coordinates:\n" +
            "    coordinates = \"" + coordinates + "\",\n" +
            (("    version = \"" + version + "\",\n") if version else "") +
            "\n" +
            "Expected definitions of one of these forms:\n" +
            "    coordinates = \"com.android.example:library:1.2.3\",\n" +
            "or\n" +
            "    coordinates = \"com.android.example:library\",\n" +
            "    version = \"1.2.3\",\n",
        )
    group_id = parts[0]
    artifact_id = parts[1]
    version = version if version else parts[2]
    repo_path_segments = group_id.split(".") + [artifact_id, version]
    return struct(
        group_id = group_id,
        artifact_id = artifact_id,
        version = version,
        repo_path = "/".join(repo_path_segments),
    )

def _maven_library_impl(ctx):
    infos_deps = [dep[MavenInfo] for dep in ctx.attr.deps + getattr(ctx.attr, "data_deps", [])]
    infos_deps_compile_only = [dep[MavenInfo] for dep in getattr(ctx.attr, "deps_compile_only", [])]
    infos_exports = [dep[MavenInfo] for dep in ctx.attr.exports]
    pom_deps = [info.pom for info in infos_deps]
    pom_deps_compile_only = [info.pom for info in infos_deps_compile_only]
    pom_exports = [info.pom for info in infos_exports]

    coordinates = split_coordinates(ctx.attr.coordinates, ctx.attr.version)
    basename = coordinates.artifact_id + "-" + coordinates.version
    pom_name = ctx.attr.pom_name if ctx.attr.pom_name else coordinates.group_id + "." + coordinates.artifact_id
    generate_pom(
        ctx,
        source = ctx.file.template_pom,
        output_pom = ctx.outputs.pom,
        group = coordinates.group_id,
        artifact = coordinates.artifact_id,
        version = coordinates.version,
        description = ctx.attr.description,
        pom_name = pom_name,
        deps = pom_deps,
        deps_compile_only = pom_deps_compile_only,
        exports = pom_exports,
    )
    outputs = [ctx.outputs.pom]

    repo_files = [(coordinates.repo_path + "/" + n, f.files.to_list()[0]) for f, n in ctx.attr.files.items()]
    repo_files.append((coordinates.repo_path + "/" + basename + ".pom", ctx.outputs.pom))

    maven_jar = None
    maven_ijar = None
    if ctx.attr.library:
        maven_jar_name = ctx.attr.jar_name if ctx.attr.jar_name else "%s.jar" % ctx.attr.name
        maven_jar = ctx.actions.declare_file(maven_jar_name)
        maven_ijar = ctx.actions.declare_file("%s.compile.jar" % ctx.attr.name)

        library_java_info = ctx.attr.library[JavaInfo]
        bundled_jars = []
        bundled_jars.extend(library_java_info.outputs.jars)
        bundled_ijars = []
        bundled_ijars.extend(library_java_info.compile_jars.to_list())
        source_jars = []
        source_jars.extend(library_java_info.source_jars)
        for dep in ctx.attr.bundled_deps:
            bundled_jars.extend(dep[JavaInfo].outputs.jars)
            bundled_ijars.extend(dep[JavaInfo].compile_jars.to_list())
            source_jars.extend(dep[JavaInfo].source_jars)

        run_singlejar(
            ctx = ctx,
            jars = [java_out.class_jar for java_out in bundled_jars],
            manifest_lines = ctx.attr.manifest_lines,
            out = maven_jar,
        )
        run_singlejar(
            ctx = ctx,
            jars = bundled_ijars,
            out = maven_ijar,
            # There may be duplicates in ijars; protoc adds META-INF/* which can conflict
            # when there are multiple proto dependencies
            allow_duplicates = True,
        )
        outputs.append(maven_jar)
        repo_files.append((coordinates.repo_path + "/" + basename + ".jar", maven_jar))

        if ctx.attr.notice:
            notice_jar = ctx.actions.declare_file(ctx.label.name + ".notice.jar")
            ctx.actions.run(
                inputs = [ctx.file.notice],
                outputs = [notice_jar],
                executable = ctx.executable._zipper,
                arguments = ["c", notice_jar.path, ctx.file.notice.basename + "=" + ctx.file.notice.path],
                progress_message = "Creating notice jar",
                mnemonic = "zipper",
            )
            source_jars.append(notice_jar)

        if source_jars:
            source_jar = ctx.actions.declare_file(ctx.label.name + ".src.jar")
            run_singlejar(
                ctx = ctx,
                jars = source_jars,
                out = source_jar,
            )
            outputs.append(source_jar)
            repo_files.append((coordinates.repo_path + "/" + basename + "-sources.jar", source_jar))

    transitive = depset(direct = repo_files, transitive = [info.transitive for info in infos_deps + infos_exports])
    providers = [
        DefaultInfo(files = depset(outputs)),
        MavenInfo(pom = ctx.outputs.pom, files = repo_files, transitive = transitive),
    ]
    if maven_jar:
        providers.append(
            JavaInfo(
                output_jar = maven_jar,
                compile_jar = maven_ijar,
                exports = [export[JavaInfo] for export in ctx.attr.exports],
                deps = [dep[JavaInfo] for dep in ctx.attr.deps + ctx.attr.neverlink_deps],
            ),
        )
    return providers

_maven_library = rule(
    attrs = {
        "notice": attr.label(allow_single_file = True),
        "jar_name": attr.string(),
        "library": attr.label(providers = [JavaInfo]),
        "neverlink_deps": attr.label_list(providers = [JavaInfo]),
        "files": attr.label_keyed_string_dict(allow_files = True),
        "coordinates": attr.string(),
        "version": attr.string(),
        "description": attr.string(),
        "manifest_lines": attr.string_list(),
        "pom_name": attr.string(),
        "bundled_deps": attr.label_list(
            providers = [JavaInfo],
        ),
        "template_pom": attr.label(
            default = Label("//tools/base/bazel:maven/android.pom"),
            allow_single_file = True,
        ),
        "deps": attr.label_list(providers = [MavenInfo]),
        "deps_compile_only": attr.label_list(providers = [MavenInfo]),
        "data_deps": attr.label_list(providers = [MavenInfo]),
        "exports": attr.label_list(providers = [MavenInfo]),
        "_zipper": attr.label(
            default = Label("@bazel_tools//tools/zip:zipper"),
            cfg = "exec",
            executable = True,
        ),
        "_singlejar": attr.label(
            default = Label("@bazel_tools//tools/jdk:singlejar"),
            cfg = "exec",
            executable = True,
        ),
        "_pom": attr.label(
            executable = True,
            cfg = "exec",
            default = Label("//tools/base/bazel:pom_generator"),
            allow_files = True,
        ),
    },
    outputs = {
        "pom": "%{name}.pom",
    },
    fragments = ["java"],
    implementation = _maven_library_impl,
)

def maven_library(
        name,
        srcs,
        javacopts = [],
        kotlinc_opts = [],
        jvm_target = DEFAULT_JVM_TARGET,
        resources = [],
        resource_strip_prefix = None,
        data = [],
        deps = [],
        deps_compile_only = [],
        exports = [],
        runtime_deps = [],
        data_deps = [],
        bundled_deps = [],
        prepend_compile_deps = [],
        friends = [],
        notice = None,
        coordinates = None,
        version = None,
        jar_name = None,
        description = None,
        pom_name = None,
        exclusions = None,
        lint_baseline = None,
        lint_classpath = [],
        lint_is_test_sources = False,
        lint_timeout = None,
        module_name = None,
        plugins = [],
        manifest_lines = None,
        warn = "off",
        kotlin_use_serialization = False,
        **kwargs):
    """Compiles a library jar from Java and Kotlin sources

    Args:
        srcs: The sources of the library.
        javacopts: Additional javac options.
        kotlinc_opts: Additional Kotlinc options.
        jvm_target: The target JVM version.
        resources: Resources to add to the jar.
        resources_strip_prefix: The prefix to strip from the resources path.
        data: Additional runtime data files/runfiles for Bazel execution (omitted from the generated POM file).
        data_deps: Maven dependency targets needed at runtime. Unlike normal `deps`, these are NOT added to kotlinc's compile-time classpath or JVM system classpath, but ARE emitted as `<scope>runtime</scope>` in the published POM file, and included as runfiles for execution.
        deps: The dependencies of this library.
        deps_compile_only: The compile-only (provided) dependencies of this library.
        exports: The exported dependencies of this library.
        runtime_deps: The runtime dependencies.
        bundled_deps: The dependencies that are bundled inside the output jar and not treated as a maven dependency
        prepend_compile_deps: Optional compile-only (neverlink) dependencies placed before `deps` on this target's compile classpath (e.g., for proto compilation against the protoc runtime version).
        friends: The list of kotlin-friends.
        notice: An optional notice file to be included in the jar.
        coordinates: The maven coordinates of this artifact, can include the version.
        version: The version of the artifact, if not specified in coordinates.
        jar_name: Optional name for the output jar, otherwise {name}.jar is used.
        exclusions: Files to exclude from the generated pom file.
        lint_*: Lint configuration arguments
        module_name: The kotlin module name.
    """

    kotlins = [src for src in srcs if src.endswith(".kt")]
    neverlink_deps = [dep for dep in bundled_deps if dep.endswith("_neverlink")]
    bundled_deps = [dep for dep in bundled_deps if dep not in neverlink_deps]

    kotlin_library(
        name = name + ".lib",
        srcs = srcs,
        javacopts = javacopts,
        kotlinc_opts = kotlinc_opts,
        jvm_target = jvm_target,
        compress_resources = is_release(),
        data = data + data_deps,
        deps = prepend_compile_deps + deps + deps_compile_only + bundled_deps + neverlink_deps,
        exports = exports,
        friends = friends,
        notice = notice,
        module_name = module_name,
        lint_enabled = False,
        resources = resources,
        resource_strip_prefix = resource_strip_prefix,
        runtime_deps = runtime_deps,
        coverage_baseline_enabled = False,
        stdlib = None,  # Maven libraries use the stdlib in different scopes and versions.
        kotlin_use_serialization = kotlin_use_serialization,
        plugins = plugins,
        warn = warn,
        **kwargs
    )

    _maven_library(
        name = name,
        jar_name = jar_name,
        notice = notice,
        deps = deps,
        deps_compile_only = deps_compile_only,
        data_deps = data_deps,
        bundled_deps = bundled_deps,
        exports = exports,
        coordinates = coordinates,
        version = version,
        description = description,
        pom_name = pom_name,
        manifest_lines = manifest_lines,
        library = ":" + name + ".lib",
        neverlink_deps = neverlink_deps,
        **kwargs
    )

def custom_maven_library(
        name,
        files,
        **kwargs):
    """A rule to create a custom maven library with provided files.

    Args:
        name: the name of the rule
        files: a map of <file> -> <string> for all files to have the given name in maven.
    """
    _maven_library(
        name = name,
        files = files,
        **kwargs
    )
