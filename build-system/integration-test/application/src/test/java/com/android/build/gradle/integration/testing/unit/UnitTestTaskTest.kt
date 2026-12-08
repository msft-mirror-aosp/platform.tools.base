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

package com.android.build.gradle.integration.testing.unit

import com.android.build.gradle.integration.common.fixture.project.GradleBuild
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.options.BooleanOption
import com.android.testutils.truth.PathSubject.assertThat
import com.google.common.truth.Truth.assertThat
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import org.junit.Rule
import org.junit.Test

class UnitTestTaskTest {

  @get:Rule
  val rule =
    GradleRule.configure().from {
      androidApplication(":app") {
        android { namespace = "com.example.app" }
        dependencies { testImplementation("junit:junit:4.13.2") }
        files.add(
          "src/test/java/com/example/FailingTest.java",
          """
          package com.example;
          import org.junit.Test;
          import static org.junit.Assert.fail;
          public class FailingTest {
              @Test
              public void failingTest() {
                  fail("This test is supposed to fail");
              }
          }
          """
            .trimIndent(),
        )
        files.add(
          "src/test/java/com/example/PassingTest.java",
          """
          package com.example;
          import org.junit.Test;
          import static org.junit.Assert.assertEquals;
          public class PassingTest {
              @Test
              public void passingTest() {
                  assertEquals(4, 2 + 2);
              }
          }
          """
            .trimIndent(),
        )
      }
      gradleProperties { add(BooleanOption.REPORT_AGGREGATION_SUPPORT, true) }
    }

  @Test
  fun testLegacyReportFormat() {
    val build = rule.build
    build.reconfigureGradleProperties { add(BooleanOption.REPORT_AGGREGATION_SUPPORT, false) }

    build.executor.expectFailure().run(":app:testDebugUnitTest")

    val reportDir = build.androidApplication().buildDir.resolve("reports/tests/testDebugUnitTest")
    assertThat(reportDir.resolve("index.html")).exists()
    assertThat(reportDir.resolve("js/report.js")).exists()
    assertThat(reportDir.resolve("css/base-style.css")).exists()
    assertThat(reportDir.resolve("data.js")).doesNotExist()
  }

  @Test
  fun testNewReportFormat() {
    val build = rule.build

    build.executor.expectFailure().run(":app:testDebugUnitTest")

    val reportDir = build.androidApplication().buildDir.resolve("reports/tests/testDebugUnitTest")
    assertThat(reportDir.resolve("index.html")).exists()
    assertThat(reportDir.resolve("script.js")).exists()
    assertThat(reportDir.resolve("styles.css")).exists()
    assertThat(reportDir.resolve("data.js")).exists()

    val dataJsContent = reportDir.resolve("data.js").readText()
    assertThat(dataJsContent).contains("const TEST_DATA_SOURCE = ")
    assertThat(dataJsContent).contains("\"projectName\":\":app\"")

    assertThat(reportDir.resolve("js/report.js")).doesNotExist()
  }

  @Test
  fun testMarkdownReport() {
    val build = rule.build
    build.reconfigureGradleProperties { add(BooleanOption.ENABLE_MARKDOWN_TEST_REPORT, true) }

    val result = build.executor.expectFailure().run(":app:testDebugUnitTest")

    val reportDir = build.androidApplication().buildDir.resolve("reports/tests/testDebugUnitTest")
    assertThat(reportDir.resolve("report.md")).exists()
    val markdown = reportDir.resolve("report.md").readText()
    assertThat(markdown).contains("### :app > com.example.FailingTest > failingTest")
    assertThat(markdown).contains("This test is supposed to fail")
    // The failure message, the last thing the build prints, points to report.md too.
    result.assertErrorContains("Markdown version: ")
    result.assertErrorContains("reports/tests/testDebugUnitTest/report.md")
  }

  @Test
  fun testMarkdownReport_requiresReportAggregation() {
    val build = rule.build
    build.reconfigureGradleProperties {
      add(BooleanOption.REPORT_AGGREGATION_SUPPORT, false)
      add(BooleanOption.ENABLE_MARKDOWN_TEST_REPORT, true)
    }

    build.executor.expectFailure().run(":app:testDebugUnitTest")

    val reportDir = build.androidApplication().buildDir.resolve("reports/tests/testDebugUnitTest")
    assertThat(reportDir.resolve("index.html")).exists()
    assertThat(reportDir.resolve("report.md")).doesNotExist()
  }

  @Test
  fun testUnitTestCachingWithReportAggregation() {
    val build = rule.build

    // A failing unit test fails the build, even when the test report tasks are in the task graph.
    var result = build.executor.expectFailure().run(":app:testAllSuites")

    assertThat(result.failedTasks).contains(":app:testDebugUnitTest")

    // The failure is not cached: running the test task again re-executes and fails again.
    result = build.executor.expectFailure().run(":app:testDebugUnitTest")

    assertThat(result.failedTasks).contains(":app:testDebugUnitTest")
  }

  @Test
  fun testAllSuitesWithFailingAndDeletedTests() {
    val build = rule.build
    val app = build.androidApplication()

    // With --continue, the failing unit test doesn't prevent the report from being generated, and testAllSuites then fails because the
    // report contains a failing test.
    var result = build.executor.withArgument("--continue").expectFailure().run(":app:testAllSuites")

    assertThat(result.failedTasks).containsExactly(":app:testDebugUnitTest", ":app:testAllSuites")
    assertThat(app.buildDir.resolve("reports/testAllSuites/test-report/index.html")).exists()
    result.assertErrorContains("reports/testAllSuites/test-report/index.html")
    assertThat(build.collectedTestClasses()).containsExactly("com.example.FailingTest", "com.example.PassingTest")
    val initialDataJs = app.buildDir.resolve("reports/testAllSuites/test-report/data.js").readText()
    assertThat(initialDataJs).contains("\"name\":\"FailingTest\"")
    assertThat(initialDataJs).contains("\"name\":\"PassingTest\"")

    // Gradle keeps the outputs of the test task across runs, but the results of the deleted test class must not be reported anymore.
    app.files.remove("src/test/java/com/example/FailingTest.java")
    result = build.executor.withArgument("--continue").run(":app:testAllSuites")

    assertThat(result.didWorkTasks).containsAtLeast(":app:testDebugUnitTest", ":app:testAllSuites")
    assertThat(build.collectedTestClasses()).containsExactly("com.example.PassingTest")
    val updatedDataJs = app.buildDir.resolve("reports/testAllSuites/test-report/data.js").readText()
    assertThat(updatedDataJs).doesNotContain("\"name\":\"FailingTest\"")
    assertThat(updatedDataJs).contains("\"name\":\"PassingTest\"")
  }

  /** Returns the test classes whose results are produced for the testAllSuites report. */
  private fun GradleBuild.collectedTestClasses(): List<String> =
    androidApplication().intermediatesDir.resolve("unit_test_results/debug/testDebugUnitTest").listDirectoryEntries("TEST-*.xml").map {
      it.name.removePrefix("TEST-").substringBefore('_')
    }
}
