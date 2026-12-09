/*
 * Copyright (C) 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.build.gradle.integration.lint

import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.options.BooleanOption
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Integration test for disabling lint on a variant. */
@RunWith(Parameterized::class)
class LintDisableVariantTest(private val aggregateReports: Boolean) {

  companion object {
    @Parameterized.Parameters(name = "aggregateReports={0}") @JvmStatic fun params() = listOf(true, false)
  }

  @get:Rule val rule = GradleRule.configure().from { androidApplication(":app") { android { namespace = "com.example.app" } } }

  @Test
  fun testDisableLintOnVariant() {
    rule.build.androidApplication(":app").files.update("build.gradle") {
      append(
        """
        androidComponents {
            beforeVariants(selector().withName("debug"), { variantBuilder ->
                variantBuilder.enableLint = false
            })
        }
        """
          .trimIndent()
      )
    }

    val result = executor().run(":app:lintRelease")
    assertThat(result.tasks).contains(lintLocalReportTask("Release", aggregateReports, ":app"))

    val resultDebug = executor().expectFailure().run(":app:lintDebug")
    resultDebug.assertErrorContains("task 'lintDebug' not found in project ':app'")

    if (aggregateReports) {
      executor().run(":app:lintAggregatedRelease").apply {
        assertThat(tasks).contains(lintAggregatedReportTask("Release", ":app"))
      }
      executor()
        .expectFailure()
        .run(":app:lintAggregatedDebug")
        .assertErrorContains("task 'lintAggregatedDebug' not found in project ':app'")
    }
  }

  @Test
  fun testDefaultVariantSkippedIfDisabled() {
    rule.build.androidApplication(":app").files.update("build.gradle") {
      append(
        """
        android {
            buildTypes {
                debug {
                    isDefault = true
                }
                release {}
            }
        }
        androidComponents {
            beforeVariants(selector().withName("debug"), { variantBuilder ->
                variantBuilder.enableLint = false
            })
        }
        """
          .trimIndent()
      )
    }

    // "lint" should now depend on "lintRelease" instead of "lintDebug" because "debug" is disabled for lint
    val result = executor().run(":app:lint")
    assertThat(result.tasks).containsAtLeastElementsIn(lintReportTasks("Release", aggregateReports, ":app"))
    assertThat(result.tasks).containsNoneIn(allLintTasks("Debug"))
  }

  @Test
  fun testAllVariantsDisabled() {
    rule.build.androidApplication(":app").files.update("build.gradle") {
      append(
        """
        androidComponents {
            beforeVariants(selector().all(), { variantBuilder ->
                variantBuilder.enableLint = false
            })
        }
        """
          .trimIndent()
      )
    }

    // "lint" should have no variant-specific lint dependencies
    val result = executor().run(":app:lint")
    assertThat(result.tasks).containsNoneIn(allLintTasks("Debug") + allLintTasks("Release"))
  }

  private fun executor() = rule.build.executor.with(BooleanOption.LINT_REPORT_AGGREGATION, aggregateReports)

  /**
   * Returns every user-facing lint task and lint report task that could be registered for [variant], whether or not lint report aggregation
   * is enabled, so that `containsNoneIn` checks can't pass just because the wrong task name was checked.
   */
  private fun allLintTasks(variant: String): List<String> =
    (lintTasks(variant, aggregateReports = true, ":app") +
        lintReportTasks(variant, aggregateReports = true, ":app") +
        lintReportTasks(variant, aggregateReports = false, ":app"))
      .distinct()
}
