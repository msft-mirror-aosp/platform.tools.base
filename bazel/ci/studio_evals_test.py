"""Tests for studio_evals module."""

import pathlib
import subprocess
from unittest import mock

from absl.testing import absltest
from tools.base.bazel.ci import bazel
from tools.base.bazel.ci import fake_build_env
from tools.base.bazel.ci import studio
from tools.base.bazel.ci import studio_evals


class StudioEvalsTest(absltest.TestCase):
  """Tests for studio_evals CI runner."""

  def test_studio_evals_passes_keep_going(self):
    with fake_build_env.make_fake_build_env() as env:
      env.bazel_query.return_value = subprocess.CompletedProcess(
          args=[],
          returncode=0,
          stdout=b'//tools/vendor/google/ml/aiplugin/android/upgrade-evals:target\n',
          stderr=b'',
      )
      with mock.patch.object(
          studio,
          'run_tests',
          return_value=studio.BazelTestResult(
              exit_code=bazel.EXITCODE_SUCCESS,
              bes_path=pathlib.Path('/tmp/test.bes'),
          ),
      ) as mock_run_tests:
        studio_evals.studio_evals(env)

      mock_run_tests.assert_called_once()
      _, flags, targets = mock_run_tests.call_args.args
      self.assertIn('--keep_going', flags)
      self.assertEqual(
          targets,
          ['//tools/vendor/google/ml/aiplugin/android/upgrade-evals:target'],
      )


if __name__ == '__main__':
  absltest.main()
