/*
 * Copyright (C) 2017 The Android Open Source Project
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

import com.android.build.gradle.integration.common.fixture.BaseGradleExecutor
import com.android.build.gradle.integration.common.fixture.GradleTaskExecutor
import com.android.build.gradle.integration.common.fixture.GradleTestProject
import com.android.build.gradle.integration.common.truth.ScannerSubject
import com.android.build.gradle.options.BooleanOption
import com.android.testutils.truth.PathSubject.assertThat
import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Test for the standalone lint plugin.
 *
 * <p>Tip: To execute just this test run:
 * <pre>
 *     $ cd tools
 *     $ ./gradlew :base:build-system:integration-test:lint:test --tests=LintStandaloneCustomRuleTest
 * </pre>
 */
@RunWith(Parameterized::class)
class LintStandaloneCustomRuleTest(private val aggregateReports: Boolean) {

  companion object {
    @Parameterized.Parameters(name = "aggregateReports={0}") @JvmStatic fun params() = listOf(true, false)
  }

  @get:Rule val project = GradleTestProject.builder().fromTestProject("lintStandaloneCustomRules").create()

  @Test
  @Throws(Exception::class)
  fun checkStandaloneLint() {
    // Run twice to catch issues with configuration caching
    executor().run(":library:clean", ":library:lint")
    executor().run(":library:clean", ":library:lint")
    project.buildResult.assertConfigurationCacheHit()

    val file = project.getSubproject("library").file("lint-results.txt")
    assertThat(file).exists()
    assertThat(file)
      .contains("MyClass.java:3: Error: Do not implement java.util.List directly [UnitTestLintCheck2 from com.example.google.lint]")
    assertThat(file).contains("1 error")
    if (aggregateReports) {
      val aggregatedFile = project.getSubproject("library").file(LINT_STANDALONE_AGGREGATED_TEXT_REPORT_PATH)
      assertThat(aggregatedFile).exists()
      assertThat(aggregatedFile)
        .contains("MyClass.java:3: Error: Do not implement java.util.List directly [UnitTestLintCheck2 from com.example.google.lint]")
    }
  }

  @Test
  fun checkPublishing() {
    // Publishing doesn't run lint, so lint report aggregation doesn't affect this test.
    assumeFalse(aggregateReports)
    executor().run(":library:publishAllPublicationsToMavenRepository")

    val publishDir = project.file("repo/org/example/sample/library/0.1")
    val publishedFiles = publishDir.list()?.filter { !isCheckSum(it) }
    assertThat(publishedFiles).containsExactly("library-0.1.jar", "library-0.1.module", "library-0.1.pom")
  }

  @Test
  @Throws(Exception::class)
  fun checkFiltering() {
    // Make sure we properly filter issues based on the reporting type.
    // In the report for the non-Android project (:library:lint) we include
    // issues like lint detector warnings; these are *not* included in the
    // Android report. Conversely, there are Android issues in the lint module
    // (/sdcard references) which are not included in that report, but *are*
    // included in the Android app report.
    val tasks = listOf(":app:clean", ":lint:lint") + lintTasks("Debug", aggregateReports, ":app")
    executor().run(tasks)
    val result = executor().run(tasks)

    val lintReport = project.getSubproject("lint").file("lint-results.txt")
    val app = project.getSubproject("app")
    val appReport = app.file(lintTextReportWithDependenciesPath("Debug", aggregateReports, "lint-report.txt"))
    assertThat(lintReport).exists()
    assertThat(appReport).exists()

    // Incident in lint/ project which is Android specific and isn't reported there

    val androidSpecific = "MyDetector.java:65: Warning: Do not hardcode \"/sdcard/\";"
    assertThat(appReport).contains(androidSpecific)
    assertThat(lintReport).doesNotContain(androidSpecific)

    val jdkSpecific =
      "MyDetector.java:38: Warning: New lint checks should be implemented in Kotlin to take advantage of a lot of Kotlin-specific mechanisms in the Lint API"
    assertThat(lintReport).contains(jdkSpecific)
    assertThat(appReport).doesNotContain(jdkSpecific)

    if (aggregateReports) {
      // The local app report doesn't include issues from the lint/ dependency.
      val localAppReport = app.file("lint-report.txt")
      assertThat(localAppReport).exists()
      assertThat(localAppReport).doesNotContain(androidSpecific)
      assertThat(localAppReport).doesNotContain(jdkSpecific)
    }

    // This is also regression test for b/204552946: without the fix but with the additional
    // attribute as applied in app/build.gradle the above issues would be missing and the below
    // warning would be present.
    ScannerSubject.assertThat(result.stdout).doesNotContain("Apply the 'com.android.lint' plugin")
  }

  private fun isCheckSum(fileName: String): Boolean {
    return fileName.endsWith("md5") || fileName.endsWith("sha1") || fileName.endsWith("sha256") || fileName.endsWith("sha512")
  }

  private fun executor(): GradleTaskExecutor {
    return project
      .executor()
      .withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.ON)
      .with(BooleanOption.LINT_REPORT_AGGREGATION, aggregateReports)
  }
}
