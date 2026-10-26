"""Implements studio-linux CI scripts."""

import pathlib
import shutil
from typing import List

from tools.base.bazel.ci import bazel
from tools.base.bazel.ci import studio
from tools.base.bazel.ci.presubmit import failure_retry
from tools.base.bazel.ci.presubmit import impacted_targets
from tools.base.bazel.ci.presubmit import presubmit


_BASE_TARGETS = [
    '//prebuilts/studio/...',
    '//prebuilts/tools/...',
    '//tools/...',
]


_EXTRA_TARGETS = [
    '//tools/adt/idea/studio:android-studio.stable.linux.zip',
    '//tools/adt/idea/studio:android-studio.stable.mac.zip',
    '//tools/adt/idea/studio:android-studio.stable.mac_arm.zip',
    '//tools/adt/idea/studio:android-studio.stable.win.zip',
    '//tools/adt/idea/studio:android-studio.stable_build_manifest.textproto',
    '//tools/adt/idea/studio:android-studio.stable_update_message.html',
    '//tools/adt/idea/studio:android-studio.canary.linux.zip',
    '//tools/adt/idea/studio:android-studio.canary.mac.zip',
    '//tools/adt/idea/studio:android-studio.canary.mac_arm.zip',
    '//tools/adt/idea/studio:android-studio.canary.win.zip',
    '//tools/adt/idea/studio:android-studio.canary_build_manifest.textproto',
    '//tools/adt/idea/studio:android-studio.canary_update_message.html',
    '//tools/profiler/sherlock-plugin:sherlock.stable.linux.zip',
    '//tools/profiler/sherlock-plugin:sherlock.stable.windows.zip',
    '//tools/profiler/sherlock-plugin:sherlock.stable.darwin.zip',
    '//tools/profiler/sherlock-plugin:sherlock.canary.linux.zip',
    '//tools/profiler/sherlock-plugin:sherlock.canary.windows.zip',
    '//tools/profiler/sherlock-plugin:sherlock.canary.darwin.zip',
    '//tools/profiler/sherlock-plugin:sherlock.stable_build_manifest.textproto',
    '//tools/profiler/sherlock-plugin:sherlock.stable_update_message.html',
    '//tools/profiler/sherlock-plugin:sherlock.canary_build_manifest.textproto',
    '//tools/profiler/sherlock-plugin:sherlock.canary_update_message.html',
    '//tools/profiler/apa-updater:apa_updater_deploy.jar',
    '//tools/adt/idea/studio:updater_deploy.jar',
    '//tools/adt/idea/native/installer:android-studio-bundle-data',
    '//tools/base/profiler/native/traceconv',
    '//tools/base/profiler/native/trace_processor_daemon',
    '//tools/base/profiler/native/sherlock/perfetto-cropper:sherlock-perfetto-cropper',
    '//tools/base/profiler/native/sherlock/perfetto-gpu-counters:sherlock-perfetto-gpu-counters',
    '//tools/base/profiler/native/sherlock:sherlock_trace_processor',
    '//tools/base/profiler/native/trace_processor_shell',
    '//tools/base/deploy/deployer:deployer.runner_deploy.jar',
    '//tools/base/journeys:journeys_maven_repo.zip',
    '//tools/base/preview/screenshot:preview_screenshot_maven_repo.zip',
    '//tools/base/studio-leakcanary:studio_leakcanary_gmaven_repo.zip',
    '//tools/base/firebase/testlab/testlab-gradle-plugin:testlab-gradle-plugin.zip',
    '//tools/adt/idea/studio:test_studio_artifacts',
    '//tools/adt/idea/studio:android-studio.canary.test_studio_files',
    '//tools/adt/idea/studio:android-studio.stable.test_studio_files',
    '//tools/adt/idea/studio:android-studio.nightly.test_studio_files',
    '//tools/vendor/google/game-tools/packaging:packaging-linux',
    '//tools/vendor/google/game-tools/packaging:packaging-win',
    '//tools/base/deploy/service:deploy.service_deploy.jar',
    '//tools/base/ddmlib:tools.ddmlib',
    '//tools/base/ddmlib:incfs',
    '//tools/base/lint/libs/lint-tests:lint-tests',
    '//tools/base/bazel:local_maven_repository_generator_deploy.jar',
    '//tools/base/build-system:documentation.zip',
    '//tools/vendor/google/adrt:android-studio-cros-skeleton.zip',
    '//tools/vendor/google/adrt:android-studio-nsis-prebuilt.zip',
    '//tools/vendor/google/asfp/studio:asfp_build_manifest.textproto',
    '//tools/vendor/google/asfp/studio:asfp.deb',
    '//tools/vendor/google/asfp/studio:asfp-external.deb',
# TODO: b/497702794 - old custom packaging deleted.
#    '//tools/adt/idea/aswb/aswb:aswb_bazel_zip',
    '//tools/base/bazel:owners.zip',
    '//tools/vendor/google/apksim:apksim_dist',
    '//tools/vendor/google/lume-release/dist:lightbuild',
    '//tools/vendor/google/lume/dist:lightbuild',
    '//tools/vendor/google/lume/lightbuild-cli/dist:release_pkg',
    '//tools/vendor/google/lightbuild-plugin:lightbuild-plugin.zip',
    '//tools/vendor/google/lightbuild-plugin/aiplugin:lightbuild-aiplugin.zip',
]


_ARTIFACTS = [
    ('tools/adt/idea/studio/android-studio.stable.linux.zip', 'artifacts'),
    ('tools/adt/idea/studio/android-studio.stable.win.zip', 'artifacts'),
    ('tools/adt/idea/studio/android-studio.stable.mac.zip', 'artifacts'),
    ('tools/adt/idea/studio/android-studio.stable.mac_arm.zip', 'artifacts'),
    ('tools/adt/idea/studio/android-studio.stable_build_manifest.textproto', 'artifacts'),
    ('tools/adt/idea/studio/android-studio.stable_update_message.html', 'artifacts'),
    ('tools/adt/idea/studio/android-studio.canary.linux.zip', 'artifacts'),
    ('tools/adt/idea/studio/android-studio.canary.win.zip', 'artifacts'),
    ('tools/adt/idea/studio/android-studio.canary.mac.zip', 'artifacts'),
    ('tools/adt/idea/studio/android-studio.canary.mac_arm.zip', 'artifacts'),
    ('tools/adt/idea/studio/android-studio.canary_build_manifest.textproto', 'artifacts'),
    ('tools/adt/idea/studio/android-studio.canary_update_message.html', 'artifacts'),
    ('tools/adt/idea/studio/android-studio-metadata.json', 'artifacts'),
    ('tools/adt/idea/studio/updater_deploy.jar', 'artifacts/android-studio-updater.jar'),
    ('tools/adt/idea/native/installer/android-studio-bundle-data.zip', 'artifacts'),
    ('tools/profiler/sherlock-plugin/sherlock.stable.linux.zip', 'artifacts'),
    ('tools/profiler/sherlock-plugin/sherlock.stable.windows.zip', 'artifacts'),
    ('tools/profiler/sherlock-plugin/sherlock.stable.darwin.zip', 'artifacts'),
    ('tools/profiler/sherlock-plugin/sherlock.canary.linux.zip', 'artifacts'),
    ('tools/profiler/sherlock-plugin/sherlock.canary.windows.zip', 'artifacts'),
    ('tools/profiler/sherlock-plugin/sherlock.canary.darwin.zip', 'artifacts'),
    ('tools/profiler/sherlock-plugin/sherlock.stable_build_manifest.textproto', 'artifacts'),
    ('tools/profiler/sherlock-plugin/sherlock.stable_update_message.html', 'artifacts'),
    ('tools/profiler/sherlock-plugin/sherlock.canary_build_manifest.textproto', 'artifacts'),
    ('tools/profiler/sherlock-plugin/sherlock.canary_update_message.html', 'artifacts'),
    ('tools/profiler/apa-updater/apa_updater_deploy.jar', 'artifacts/apa-updater.jar'),
    ('tools/vendor/google/adrt/android-studio-cros-skeleton.zip', 'artifacts'),
    ('tools/vendor/google/adrt/android-studio-nsis-prebuilt.zip', 'artifacts'),
    ('tools/vendor/google/asfp/studio/asfp_build_manifest.textproto', 'artifacts'),
    ('tools/vendor/google/asfp/studio/asfp.deb', 'artifacts'),
    ('tools/vendor/google/asfp/studio/asfp-external.deb', 'artifacts'),
    ('tools/vendor/google/aswb/android-studio-with-blaze-canary.deb', 'artifacts'),
    ('tools/vendor/google/aswb/android-studio-with-blaze-canary.mac.zip', 'artifacts'),
    ('tools/vendor/google/aswb/android-studio-with-blaze-canary.mac_arm.zip', 'artifacts'),
    ('tools/vendor/google/aswb/android-studio-with-blaze-stable.deb', 'artifacts'),
    ('tools/vendor/google/aswb/android-studio-with-blaze-stable.mac.zip', 'artifacts'),
    ('tools/vendor/google/aswb/android-studio-with-blaze-stable.mac_arm.zip', 'artifacts'),

    ('tools/base/sdklib/commandlinetools_*.zip', 'artifacts'),
    ('tools/base/ddmlib/tools.ddmlib.jar', 'artifacts/ddmlib.jar'),
    ('tools/base/annotations/annotations.jar', 'artifacts'),
    ('tools/base/common/tools.common.jar', 'artifacts'),
    ('tools/base/common/tools.common.src.jar', 'artifacts'),
    ('tools/base/ddmlib/libincfs.jar', 'artifacts'),
    ('tools/base/lint/libs/lint-tests/lint-tests.jar', 'artifacts'),
    ('tools/base/deploy/deployer/deployer.runner_deploy.jar', 'artifacts/deployer.jar'),
    ('external/perfetto*/traceconv', 'artifacts'),
    ('tools/base/profiler/native/trace_processor_daemon/trace_processor_daemon', 'artifacts'),
    ('tools/base/profiler/native/sherlock/perfetto-cropper/sherlock-perfetto-cropper', 'artifacts'),
    ('tools/base/profiler/native/sherlock/perfetto-gpu-counters/sherlock-perfetto-gpu-counters', 'artifacts'),
    ('tools/base/profiler/native/sherlock/sherlock_trace_processor', 'artifacts'),
    ('external/perfetto*/trace_processor_shell', 'artifacts'),
    ('tools/vendor/google/game-tools/packaging/game-tools-linux.tar.gz', 'artifacts'),
    ('tools/vendor/google/game-tools/packaging/game-tools-win.zip', 'artifacts'),
    ('tools/base/deploy/service/deploy.service_deploy.jar', 'artifacts'),
    ('tools/vendor/google/aswb/aswb_bazel.stable.zip', 'artifacts'),
    ('tools/vendor/google/aswb/aswb_bazel.canary.zip', 'artifacts'),
    ('tools/base/sdk-common/tools.sdk-common.jar', 'artifacts'),
    ('tools/base/sdk-common/tools.sdk-common.src.jar', 'artifacts'),
    ('tools/base/ninepatch/tools.ninepatch.jar', 'artifacts'),
    ('tools/base/ninepatch/tools.ninepatch.src.jar', 'artifacts'),
    ('tools/base/layoutlib-api/tools.layoutlib-api.jar', 'artifacts'),
    ('tools/base/layoutlib-api/tools.layoutlib-api.src.jar', 'artifacts'),
    ('tools/base/resource-repository/libtools.resource-repository.jar', 'artifacts'),
    ('tools/base/environment-services/libtools.environment-services.jar', 'artifacts'),
    ('tools/base/apkparser/tools.binary-resources.jar', 'artifacts'),
    ('tools/base/apkparser/analyzer/libtools.analyzer.jar', 'artifacts'),
    ('prebuilts/studio/layoutlib/layoutlib-repository.zip', 'artifacts'),
    ('tools/vendor/google/android-cli/android-cli.zip', 'artifacts'),
    ('tools/vendor/google/android-cli/android-cli-linux-arm64.zip', 'artifacts'),
    ('tools/vendor/google/android-cli/android-cli-docs.zip', 'artifacts'),
    ('tools/vendor/google/android-templates/dist/templates-sdk-package.zip', 'artifacts'),
    ('tools/vendor/google/android-cli/dist/deb/android-cli.deb.zip', 'artifacts'),
    ('tools/vendor/google/android-cli/dist/deb/android-cli-linux-arm64.deb.zip', 'artifacts'),
    ('tools/vendor/google/android-cli/dist/deb/android-cli.deb', 'artifacts'),
    ('tools/vendor/google/android-cli/dist/deb/android-cli-linux-arm64.deb', 'artifacts'),
    ('tools/vendor/google/apksim/apksim_dist.tar.zst', 'artifacts'),
    ('tools/vendor/google/lume-release/dist/lightbuild.zip', 'artifacts'),
    ('tools/vendor/google/lume/dist/lightbuild.zip', 'artifacts/lightbuild-dev.zip'),
    ('tools/vendor/google/lume/lightbuild-cli/dist/lightbuild-cli.zip', 'artifacts'),
    ('tools/vendor/google/lightbuild-plugin/lightbuild-plugin.zip', 'artifacts'),
    ('tools/vendor/google/lightbuild-plugin/aiplugin/lightbuild-aiplugin.zip', 'artifacts'),

    ('tools/base/bazel/owners.zip', 'owners.zip'),
]

_AGP_ARTIFACTS = [
    ('tools/base/gmaven/gmaven.zip', 'artifacts/gmaven_repo.zip'),
    ('tools/base/build-system/documentation.zip', 'artifacts/android_gradle_plugin_reference_docs.zip'),
    ('tools/base/firebase/testlab/testlab-gradle-plugin/testlab-gradle-plugin.zip', 'artifacts'),
    ('tools/base/journeys/journeys_maven_repo.zip', 'artifacts'),
    ('tools/base/preview/screenshot/preview_screenshot_maven_repo.zip', 'artifacts'),
    ('tools/base/studio-leakcanary/studio_leakcanary_gmaven_repo.zip', 'artifacts'),
    ('tools/base/build-system/android_gradle_plugin_9.zip', 'artifacts'),
]

def studio_linux(build_env: bazel.BuildEnv) -> None:
  """Runs studio-linux target."""
  test_tag_filters = '-noci:studio-linux,-qa_smoke,-qa_fast,-qa_unreliable,-perfgate-release,-no_k2'

  flags = build_flags(
      build_env,
      test_tag_filters=test_tag_filters,
  )
  flags.append('--bes_keywords=cinder')

  targets = _BASE_TARGETS

  build_type = studio.BuildType.from_build_number(build_env.build_number)
  if build_type != studio.BuildType.LOCAL:
    # Reset artifacts, to avoid copying stale outputs from past builds.
    reset_artifacts(build_env)

  if build_type == studio.BuildType.POSTSUBMIT:
    impacted_targets.generate_and_upload_hash_file(build_env)
    targets += _EXTRA_TARGETS
    flags.append('--build_metadata=cinder_pipelines=component-owners,test-stats')

  if build_type == studio.BuildType.PRESUBMIT:
    result = presubmit.find_test_targets(
        build_env,
        _BASE_TARGETS,
        test_tag_filters,
    )
    # iml_to_build_consistency_test is included so that there is always a test
    # target to run.
    targets = result.targets + ['//tools/base/bazel:iml_to_build_consistency_test']
    flags.extend(result.flags)

  studio.check_lockfile(build_env)
  result = studio.run_tests(build_env, flags, targets)
  if build_type == studio.BuildType.PRESUBMIT:
    failure_retry.validate_and_upload(build_env)
  copy_agp_supported_versions(build_env)
  if studio.is_build_successful(result):
    copy_artifacts(
        build_env,
        missing_ok=(build_type == studio.BuildType.PRESUBMIT),
    )
    if result.exit_code != bazel.EXITCODE_NO_TESTS_FOUND:
      return

  raise studio.BazelTestError(exit_code=result.exit_code)


def studio_linux_arm(build_env: bazel.BuildEnv) -> None:
  """Runs studio-linux-arm target."""
  pass  # TODO(b/577031891)


def studio_linux_large(build_env: bazel.BuildEnv) -> None:
  """Runs studio-linux-large target."""
  flags = build_flags(
      build_env,
      test_tag_filters='ci:studio-linux-large',
  )
  result = studio.run_tests(build_env, flags, _BASE_TARGETS)
  if studio.is_build_successful(result):
    return

  raise studio.BazelTestError(exit_code=result.exit_code)


def studio_linux_very_flaky(build_env: bazel.BuildEnv) -> None:
  """Runs studio-linux_very_flaky target."""
  flags = build_flags(
      build_env,
      test_tag_filters='ci:studio-linux_very_flaky',
  )
  flags.append('--build_tests_only')

  result = studio.run_tests(build_env, flags, _BASE_TARGETS + _EXTRA_TARGETS)
  if studio.is_build_successful(result):
    return

  raise studio.BazelTestError(exit_code=result.exit_code)


def build_flags(
    build_env: bazel.BuildEnv,
    *,
    test_tag_filters: str = '',
  ) -> List[str]:
  """Returns the flags to use for testing."""
  dist_path = pathlib.Path(build_env.dist_dir)
  profile_path = dist_path / f'profile-{build_env.build_number}.json.gz'

  return [
      # TODO(b/173153395) Switch back to dynamic after Bazel issue is resolved.
      # See https://github.com/bazelbuild/bazel/issues/22482
      '--config=remote-exec',

      '--build_manual_tests',

      f'--profile={profile_path}',

      f'--test_tag_filters={test_tag_filters}',

      '--tool_tag=studio_linux.sh',
      f'--embed_label={studio.get_embed_label(build_env.build_number)}',

      '--jobs=500',
  ]


def copy_agp_supported_versions(build_env: bazel.BuildEnv) -> None:
  """Copies the agp-supported-versions file to the dist directory."""
  workspace_path = pathlib.Path(build_env.workspace_dir)
  dist_path = pathlib.Path(build_env.dist_dir)
  shutil.copy2(
      workspace_path / 'tools/base/build-system/supported-versions.properties',
      dist_path / 'agp-supported-versions.properties',
  )


def reset_artifacts(build_env: bazel.BuildEnv) -> None:
  """Resets the artifacts directory.

  This deletes artifacts in bazel-bin, to avoid accidentally copying stale
  outputs from previous builds. Presubmit might not have built the output,
  leading to the artifact being from a past build.

  Args:
    build_env: The build environment to use.
  """
  artifacts = _ARTIFACTS if build_env.is_studio_only_release else _ARTIFACTS + _AGP_ARTIFACTS
  bazel_bin_outputs = [artifact[0] for artifact in artifacts]
  studio.rm_bazel_bin(build_env, bazel_bin_outputs)


def copy_artifacts(
    build_env: bazel.BuildEnv,
    missing_ok: bool = False,
) -> None:
  """Copies artifacts to the dist directory."""
  dist_path = pathlib.Path(build_env.dist_dir)
  (dist_path / 'artifacts').mkdir(parents=True, exist_ok=True)
  artifacts = _ARTIFACTS if build_env.is_studio_only_release else _ARTIFACTS + _AGP_ARTIFACTS
  studio.copy_artifacts(build_env, artifacts, missing_ok)
