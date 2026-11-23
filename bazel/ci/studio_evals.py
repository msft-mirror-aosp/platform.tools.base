"""Implements uitools evals CI scripts."""

from typing import List
from tools.base.bazel.ci import bazel
from tools.base.bazel.ci import studio

_FLAGS = [
    '--keep_going',
    '--nozip_undeclared_test_outputs',
    '--test_timeout=3600',
    '--nocache_test_results',
    '--config=remote-exec',
    '--test_env=SECRET_MANAGER_KEY=DEFAULT_GEMINI_KEY',
    '--bes_keywords=cinder',
    '--bes_upload_mode=wait_for_upload_complete',
    '--build_metadata=cinder_pipelines=studio-evals',
    '--jobs=5',  # avoid having too many jobs in parallel to prevent quota issues
]

def _get_nightly_ci_evals_tests(build_env: bazel.BuildEnv) -> List[str]:
  """Queries bazel for nightly ci evals tests."""
  query = [f'attr(tags, "nightly_ci_eval", "//...")']
  target_tests = build_env.bazel_query(*query).stdout.decode('utf-8').splitlines()
  return target_tests

def studio_evals(build_env: bazel.BuildEnv):
  """Runs studio evals tests."""
  flags = _FLAGS + [
      f'--test_env=AB_BUILD_ID={build_env.build_number}',
      f'--test_env=AB_BUILD_BRANCH={build_env.branch}',
  ]
  target_tests = _get_nightly_ci_evals_tests(build_env)
  test_result = studio.run_tests(build_env, flags, target_tests)

  if not studio.is_build_successful(test_result):
    studio.copy_bazel_logs(build_env)
    raise studio.BazelTestError(exit_code=test_result.exit_code)
