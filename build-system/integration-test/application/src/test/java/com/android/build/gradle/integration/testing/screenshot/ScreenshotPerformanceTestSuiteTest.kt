/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.android.build.gradle.integration.testing.screenshot

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.gradle.integration.common.fixture.GradleBuildResult
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.plugins.ApplicationComponentCallback
import com.android.build.gradle.integration.common.fixture.project.plugins.GenericCallback
import com.android.build.gradle.integration.common.truth.ScannerSubject.Companion.assertThat
import com.android.build.gradle.options.BooleanOption
import com.android.testutils.truth.PathSubject.assertThat
import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import org.gradle.api.Project
import org.junit.Rule
import org.junit.Test
import org.w3c.dom.Element

/** Performance tests for screenshot test suites declared through `testOptions.screenshotTests`. */
class ScreenshotPerformanceTestSuiteTest {

  /** The counterpart of [ConfigureMaxParallelForksCallback], which configures the validation task of the screenshot test plugin. */
  class ConfigureMaxParallelForksWithTestSuiteCallback : GenericCallback {
    override fun handleProject(project: Project) {
      project.afterEvaluate {
        project.tasks.withType(org.gradle.api.tasks.testing.Test::class.java) {
          if (it.name == getTestSuiteValidateTaskName(projectName = "")) {
            println("Forcibly setting maxParallelForks to 4 for task ${it.path}")
            it.maxParallelForks = 4
          }
        }
      }
    }
  }

  /**
   * Sets `maxParallelForks` on the test tasks of the `screenshotTest` suite through the variant API, which is the supported way to
   * configure the test tasks of a screenshot test suite.
   */
  class ConfigureMaxParallelForksWithVariantApiCallback : ApplicationComponentCallback {
    override fun handleExtension(project: Project, androidComponents: ApplicationAndroidComponentsExtension) {
      androidComponents.onVariants { variant ->
        val suite = variant.suites["screenshotTest"] ?: throw RuntimeException("Cannot retrieve the test suite 'screenshotTest'")
        suite.configureTestTasks { maxParallelForks = MAX_PARALLEL_FORKS }
      }
    }
  }

  @get:Rule
  val rule =
    GradleRule.configure()
      .withProfileOutput()
      .withMavenRepository {
        jar("com.mytest.memory-printer:memory-printer:1.0")
          .addClasses(MemoryPrinter::class.java)
          .addClasses(CheckMemoryUsage::class.java)
          .addTextFile("META-INF/services/org.junit.platform.launcher.TestExecutionListener", CheckMemoryUsage::class.java.name)
      }
      .from {
        androidApplication { setupScreenshotTestSuiteProject() }
        androidLibrary { setupScreenshotTestSuiteProject() }
        repeat(2) { androidLibrary(":lib2_$it") { setupScreenshotTestSuiteProject(addEmptyJarToClassPath = false) } }
        gradleProperties {
          add(BooleanOption.ENABLE_SCREENSHOT_TEST, true)
          add(BooleanOption.TEST_SUITE_SUPPORT, true)
        }
      }

  @Test
  fun runPreviewScreenshotTestInParallel() {
    val build = rule.build
    build.updateReferenceImageWithTestSuite()
    build.sstExecutor().withArguments(listOf("--parallel", "--max-workers=4")).run(getTestSuiteValidateTaskName())
    val appProject = build.androidApplication()
    val indexHtmlReport = getTestSuiteHtmlReportIndexFile(appProject)
    assertThat(indexHtmlReport).exists()
    val classHtmlReport = getTestSuiteHtmlReportClassFile(appProject, "pkg.name.ExampleTest")
    assertThat(classHtmlReport).exists()
    val class2HtmlReport = getTestSuiteHtmlReportClassFile(appProject, "pkg.name.TopLevelPreviewTestKt")
    assertThat(class2HtmlReport).exists()
    assertAllTestsPassed(getTestSuiteHtmlReportTestStatuses(appProject, "pkg.name.ExampleTest"), "simpleComposableTest_simpleComposable")
    assertThat(getTestSuiteHtmlReportTestStatuses(appProject, "pkg.name.TopLevelPreviewTestKt"))
      .containsExactly("simpleComposableTest_3", TEST_SUITE_REPORT_PASSED)
  }

  @Test
  fun runValidation_whenMaxParallelForksIsConfiguredGlobally() {
    val build = rule.build { androidApplication { pluginCallbacks += ConfigureMaxParallelForksWithTestSuiteCallback::class.java } }
    val appProject = build.androidApplication()

    build.updateReferenceImageWithTestSuite()

    val result = build.validateScreenshotTestWithTestSuite()

    assertThat(result.stdout).contains("Forcibly setting maxParallelForks to 4 for task ${getTestSuiteValidateTaskName()}")

    val indexHtmlReport = getTestSuiteHtmlReportIndexFile(appProject)
    assertThat(indexHtmlReport).exists()

    val classHtmlReport = getTestSuiteHtmlReportClassFile(appProject, "pkg.name.ExampleTest")
    assertThat(classHtmlReport).exists()
    assertAllTestsPassed(getTestSuiteHtmlReportTestStatuses(appProject, "pkg.name.ExampleTest"), "simpleComposableTest_simpleComposable")
  }

  @Test
  fun runTestSuiteInParallel_whenMaxParallelForksIsConfiguredWithVariantApi() {
    val build = rule.build {
      androidApplication {
        pluginCallbacks += ConfigureMaxParallelForksWithVariantApiCallback::class.java
        files {
          PARALLEL_PREVIEW_CLASSES.forEach { testClassFqcn ->
            add(parallelPreviewSourcePath(testClassFqcn), parallelPreviewSource(testClassFqcn))
          }
        }
      }
    }
    val appProject = build.androidApplication()
    val allTestClasses = FIXTURE_TEST_CLASSES + PARALLEL_PREVIEW_CLASSES
    // Gradle caps maxParallelForks at max-workers, which defaults to the number of CPUs. Set it above MAX_PARALLEL_FORKS to not depend on
    // it.
    val arguments = listOf("--max-workers=$MAX_WORKERS")

    // Record the reference images, in parallel too.
    val updateResult = build.sstExecutor().withArguments(arguments).run(getTestSuiteUpdateTaskName())
    assertTestsRanInParallelForks(updateResult)
    assertThat(getTestSuiteReferenceDir(appProject, "pkg.name.ExampleTest").imageNames())
      .containsExactlyElementsIn(EXPECTED_EXAMPLE_TEST_REFERENCE_IMAGES)
    assertThat(getTestSuiteReferenceDir(appProject, "pkg.name.TopLevelPreviewTestKt").imageNames())
      .containsExactlyElementsIn(EXPECTED_TOP_LEVEL_REFERENCE_IMAGES)
    PARALLEL_PREVIEW_CLASSES.forEach { testClassFqcn ->
      assertThat(getTestSuiteReferenceDir(appProject, testClassFqcn).imageNames().map { it.substringBefore('_') })
        .containsExactlyElementsIn(parallelPreviewMethods(testClassFqcn))
    }

    // Change a single preview, so that exactly one test fails the validation. Moving a space changes the pixels but keeps the glyphs, and
    // the previews have a fixed size, so the image keeps its size and the engine writes a diff image (it writes none on a size mismatch).
    val failingPreviewText = parallelPreviewText(FAILING_PREVIEW_CLASS, FAILING_PREVIEW_METHOD)
    appProject.files
      .update(parallelPreviewSourcePath(FAILING_PREVIEW_CLASS))
      .searchAndReplace(failingPreviewText, failingPreviewText.replace(" ", "") + " ")

    val validateResult = build.sstExecutor().withArguments(arguments).expectFailure().run(getTestSuiteValidateTaskName())
    validateResult.assertErrorContains("There were failing tests")
    assertTestsRanInParallelForks(validateResult)

    // Each fork writes the XML reports of the classes it ran, and the HTML report aggregates them. Check that both have every test once.
    val xmlReports =
      getTestSuiteXmlReportFile(appProject, testClassFqcn = FAILING_PREVIEW_CLASS).parent.listDirectoryEntries("TEST-*.xml").map {
        readXmlReport(it)
      }
    assertThat(xmlReports.map { it.testClass }).containsExactlyElementsIn(allTestClasses)
    val xmlStatuses = xmlReports.associate { it.testClass to it.testStatuses }
    PARALLEL_PREVIEW_CLASSES.forEach { testClassFqcn ->
      val expectedStatuses =
        parallelPreviewMethods(testClassFqcn).map { method ->
          val failed = testClassFqcn == FAILING_PREVIEW_CLASS && method == FAILING_PREVIEW_METHOD
          method to if (failed) TEST_SUITE_REPORT_FAILED else TEST_SUITE_REPORT_PASSED
        }
      assertThat(xmlStatuses.getValue(testClassFqcn)).containsExactlyElementsIn(expectedStatuses)
      assertThat(getTestSuiteHtmlReportTestStatuses(appProject, testClassFqcn)).containsExactlyEntriesIn(expectedStatuses.toMap())
    }
    FIXTURE_TEST_CLASSES.forEach { testClassFqcn ->
      assertThat(xmlStatuses.getValue(testClassFqcn).map { it.second }.toSet()).containsExactly(TEST_SUITE_REPORT_PASSED)
      assertThat(getTestSuiteHtmlReportTestStatuses(appProject, testClassFqcn))
        .containsExactlyEntriesIn(xmlStatuses.getValue(testClassFqcn).toMap())
    }

    // The forks share the image directories, so check that every preview was rendered, and that only the changed one has a diff.
    allTestClasses.forEach { testClassFqcn ->
      assertThat(getTestSuiteRenderedDir(appProject, testClassFqcn).imageNames())
        .containsExactlyElementsIn(getTestSuiteReferenceDir(appProject, testClassFqcn).imageNames())
      val diffImages = getTestSuiteDiffDir(appProject, testClassFqcn).let { if (it.exists()) it.imageNames() else emptyList() }
      if (testClassFqcn == FAILING_PREVIEW_CLASS) {
        assertThat(diffImages.map { it.substringBefore('_') }).containsExactly(FAILING_PREVIEW_METHOD)
      } else {
        assertThat(diffImages).isEmpty()
      }
    }
  }

  @Test
  fun previewScreenshotTestDoesNotLeakMemory() {
    rule.build {
      androidApplication {
        files {
          add(
            "src/screenshotTest/java/com/ExampleLargeNumberOfComposables.kt",
            """
            package pkg.name

            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.size
            import androidx.compose.material.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Alignment
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.tooling.preview.Preview
            import androidx.compose.ui.unit.dp
            import com.android.tools.screenshot.PreviewTest

            ${
                List(30) {
                    """
            @Preview
            @PreviewTest
            @Composable
            fun SimpleComposable_$it(text: String = "Hello World $it") {
                Box(
                    modifier = Modifier
                        .size(width = 1280.dp, height = 720.dp)
                        .background(Color.White),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text)
                }
            }
                    """
                }.joinToString("\n\n")
            }
            """
              .trimIndent(),
          )
          add("src/screenshotTest/resources/junit-platform.properties", "junit.platform.execution.listeners.automatic.enabled=true")
        }

        // CheckMemoryUsageCallback adds the memory printer to the test engine of the screenshot test plugin. The runtime classpath of a
        // test
        // suite is on the classpath of its test task, so the memory printer is a dependency of the test suite instead.
        android {
          testOptions.screenshotTests.named("screenshotTest") {
            it.dependencies { implementation.add("com.mytest.memory-printer:memory-printer:1.0") }
          }
        }
        pluginCallbacks += CheckMemoryUsageCallback::class.java
      }
    }

    val result = rule.build.updateReferenceImageWithTestSuite()
    result.assertOutputContains("HEAP: Used:")
    result.assertErrorDoesNotContain(CheckMemoryUsageCallback.UNUSUAL_HEAP_MEMORY_GROWTH_ERROR_MESSAGE)
  }

  /** Asserts that the test named [testName] is one of the tests with [statuses] in the report, and that all of them passed. */
  private fun assertAllTestsPassed(statuses: Map<String, String>, testName: String) {
    assertThat(statuses).containsEntry(testName, TEST_SUITE_REPORT_PASSED)
    assertThat(statuses.values.toSet()).containsExactly(TEST_SUITE_REPORT_PASSED)
  }

  /**
   * Asserts that the test task of [result] ran its tests in [MAX_PARALLEL_FORKS] test JVMs, and that some of them ran at the same time.
   *
   * Gradle starts a new fork for each test class it dispatches until it has `maxParallelForks` of them, and there are more test classes
   * than that, so the number of forks is exact. [ScreenshotCallback] logs when each test JVM (a `Gradle Test Executor`) starts and
   * finishes. A JVM that starts before another one finished ran at the same time as it.
   */
  private fun assertTestsRanInParallelForks(result: GradleBuildResult) {
    val startedExecutors = mutableListOf<String>()
    val runningExecutors = mutableSetOf<String>()
    var maxRunningExecutors = 0
    result.processOutput { line ->
      val match = TEST_EXECUTOR_EVENT.find(line.trim()) ?: return@processOutput
      val (event, executor) = match.destructured
      if (event == "Starting") {
        startedExecutors += executor
        runningExecutors += executor
      } else {
        assertThat(runningExecutors).contains(executor)
        runningExecutors -= executor
      }
      maxRunningExecutors = maxOf(maxRunningExecutors, runningExecutors.size)
    }
    assertThat(startedExecutors).containsNoDuplicates()
    assertThat(startedExecutors).hasSize(MAX_PARALLEL_FORKS)
    assertThat(runningExecutors).isEmpty()
    assertThat(maxRunningExecutors).isAtLeast(2)
  }

  /** The tests of the JUnit XML report of [testClass], with their status, in the order of the report. */
  private data class XmlReport(val testClass: String, val testStatuses: List<Pair<String, String>>)

  private fun readXmlReport(xmlReport: Path): XmlReport {
    val testSuite = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlReport.toFile()).documentElement
    val testCases = testSuite.getElementsByTagName("testcase")
    val testStatuses =
      List(testCases.length) { testCases.item(it) as Element }
        .map { testCase ->
          val failed = testCase.getElementsByTagName("failure").length > 0 || testCase.getElementsByTagName("error").length > 0
          testCase.getAttribute("name") to if (failed) TEST_SUITE_REPORT_FAILED else TEST_SUITE_REPORT_PASSED
        }
    return XmlReport(testSuite.getAttribute("name"), testStatuses)
  }

  private fun Path.imageNames(): List<String> = listDirectoryEntries("*.png").map { it.name }

  private fun parallelPreviewSourcePath(testClassFqcn: String) = "src/screenshotTest/java/com/${testClassFqcn.substringAfterLast('.')}.kt"

  private fun parallelPreviewText(testClassFqcn: String, method: String) = "${testClassFqcn.substringAfterLast('.')} $method"

  /** The failing class has 2 previews, so that one of its tests passes. The other classes have 1. */
  private fun parallelPreviewMethods(testClassFqcn: String) =
    if (testClassFqcn == FAILING_PREVIEW_CLASS) listOf("preview0", FAILING_PREVIEW_METHOD) else listOf("preview0")

  private fun parallelPreviewSource(testClassFqcn: String): String {
    val previews =
      parallelPreviewMethods(testClassFqcn).joinToString(separator = "\n\n") { method ->
        """
        @PreviewTest
        @Preview(showBackground = true, widthDp = 300, heightDp = 50)
        @Composable
        fun $method() {
            SimpleComposable("${parallelPreviewText(testClassFqcn, method)}")
        }
        """
          .trimIndent()
      }
    return """
      |package pkg.name
      |
      |import androidx.compose.runtime.Composable
      |import androidx.compose.ui.tooling.preview.Preview
      |import com.android.tools.screenshot.PreviewTest
      |
      |class ${testClassFqcn.substringAfterLast('.')} {
      |$previews
      |}
      """
      .trimMargin()
  }

  companion object {
    private const val MAX_PARALLEL_FORKS = 4
    private const val MAX_WORKERS = 2 * MAX_PARALLEL_FORKS

    /** The test classes of [setupScreenshotTestSuiteProject]. */
    private val FIXTURE_TEST_CLASSES = listOf("pkg.name.ExampleTest", "pkg.name.TopLevelPreviewTestKt")

    /** With the fixture classes, more test classes than forks, so that every fork runs some of them. */
    private val PARALLEL_PREVIEW_CLASSES = List(MAX_PARALLEL_FORKS) { "pkg.name.ParallelPreviewTest$it" }
    private val FAILING_PREVIEW_CLASS = PARALLEL_PREVIEW_CLASSES.last()
    private const val FAILING_PREVIEW_METHOD = "preview1"

    private val TEST_EXECUTOR_EVENT = Regex("""^(Starting|Finished) test suite: (Gradle Test Executor \d+)\b""")
  }
}
