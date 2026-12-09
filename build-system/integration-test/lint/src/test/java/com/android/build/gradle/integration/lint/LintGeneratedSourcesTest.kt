/*
 * Copyright (C) 2021 The Android Open Source Project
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

import com.android.build.gradle.integration.common.fixture.GradleTestProject
import com.android.build.gradle.integration.common.fixture.app.MinimalSubProject
import com.android.build.gradle.integration.common.utils.TestFileUtils
import com.android.build.gradle.options.BooleanOption
import com.android.testutils.truth.PathSubject.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Integration test running lint on generated sources */
@RunWith(Parameterized::class)
class LintGeneratedSourcesTest(private val aggregateReports: Boolean) {

  companion object {
    @Parameterized.Parameters(name = "aggregateReports={0}") @JvmStatic fun params() = listOf(true, false)
  }

  @get:Rule
  val project: GradleTestProject =
    GradleTestProject.builder()
      .fromTestApp(
        MinimalSubProject.app("com.example.app")
          .appendToBuild(
            """
            android {
                buildFeatures {
                    buildConfig = true
                }
                lint {
                    abortOnError = false
                    textOutput = file("lint-results.txt")
                    ignoreTestSources = true
                    checkGeneratedSources = true
                    enable('StopShip')
                }
            }

            // Add a STOPSHIP comment to a generated source file
            androidComponents {
                onVariants(selector().all(), { variant ->
                    variant.buildConfigFields.put(
                        "FOO",
                        new com.android.build.api.variant.BuildConfigField(
                            "String",
                            "\"foo\"",
                            "STOPSHIP"
                        )
                    )
                })
            }
            """
              .trimIndent()
          )
      )
      .create()

  /** Test that changes to generated sources cause the lint tasks to re-run as expected. */
  @Test
  fun testNotUpToDate() {
    val executor = executor()
    val tasks = lintTasks("Release", aggregateReports)
    val reportTasks = lintReportTasks("Release", aggregateReports)
    executor.run(listOf("clean") + tasks).apply {
      reportTasks.forEach { assertTask(it).didWork() }
      assertTask(":lintAnalyzeRelease").didWork()
    }
    val lintReports = lintTextReportPaths("Release", aggregateReports, "lint-results.txt").map { project.file(it) }
    lintReports.forEach {
      assertThat(it).exists()
      assertThat(it).contains("StopShip")
    }

    TestFileUtils.searchAndReplace(project.buildFile, "STOPSHIP", "comment")
    executor.run(tasks).apply {
      reportTasks.forEach { assertTask(it).didWork() }
      assertTask(":lintAnalyzeRelease").didWork()
    }
    lintReports.forEach {
      assertThat(it).exists()
      assertThat(it).doesNotContain("StopShip")
    }
  }

  private fun executor() = project.executor().with(BooleanOption.LINT_REPORT_AGGREGATION, aggregateReports)
}
