"""Tests for bazel module."""

import os
from unittest import mock

from absl.testing import absltest
from tools.base.bazel.ci import bazel


class MakeBuildEnvTest(absltest.TestCase):
  """Tests for make_build_env."""

  def test_uses_build_branch_name_env_var(self):
    dist_dir = self.create_tempdir().full_path
    with mock.patch.dict(
        os.environ,
        {
            'BUILD_BRANCH_NAME': 'git_studio-main-periodic',
            'BUILD_WORKSPACE_DIRECTORY': '/tmp/src/studio-main',
            'DIST_DIR': dist_dir,
        },
        clear=True,
    ):
      env = bazel.make_build_env(bazel_path='', is_studio_only_release=False)

    self.assertEqual(env.branch, 'git_studio-main-periodic')

  def test_falls_back_to_workspace_dir_when_branch_env_unset(self):
    dist_dir = self.create_tempdir().full_path
    with mock.patch.dict(
        os.environ,
        {
            'BUILD_WORKSPACE_DIRECTORY': '/tmp/src/studio-main',
            'DIST_DIR': dist_dir,
        },
        clear=True,
    ):
      env = bazel.make_build_env(bazel_path='', is_studio_only_release=False)

    self.assertEqual(env.branch, 'studio-main')

  def test_falls_back_to_workspace_dir_when_branch_env_empty(self):
    dist_dir = self.create_tempdir().full_path
    with mock.patch.dict(
        os.environ,
        {
            'BUILD_BRANCH_NAME': '',
            'BUILD_WORKSPACE_DIRECTORY': '/tmp/src/studio-main',
            'DIST_DIR': dist_dir,
        },
        clear=True,
    ):
      env = bazel.make_build_env(bazel_path='', is_studio_only_release=False)

    self.assertEqual(env.branch, 'studio-main')


if __name__ == '__main__':
  absltest.main()
