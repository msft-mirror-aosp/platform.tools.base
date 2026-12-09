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

package com.android.build.gradle.integration.connected.application

import com.android.build.gradle.integration.common.fixture.GradleBuildResult
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.GradleBuildDefinition
import com.android.build.gradle.integration.common.truth.TruthHelper.assertThat
import com.android.build.gradle.integration.connected.utils.getEmulator
import com.android.build.gradle.options.BooleanOption
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.CONNECTED_TEST_TEST_SUITE_NAME
import com.android.testutils.truth.PathSubject.assertThat
import com.android.utils.FileUtils
import com.google.gson.Gson
import java.io.File
import org.gradle.internal.logging.ConsoleRenderer
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Integration test for [com.android.build.gradle.internal.test.tasks.TestReportTask] evaluating cross-module test and coverage reporting.
 */
@RunWith(Parameterized::class)
class TestReportAggregationTest(val runWithBuiltInPlatform: Boolean) {

  companion object {
    @ClassRule @JvmField val emulator: ExternalResource = getEmulator()

    @JvmStatic
    @Parameterized.Parameters(name = "runWithBuiltInPlatform={0}")
    fun parameters(): Collection<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
  }

  @get:Rule
  val rule =
    GradleRule.fromProject("reportAggregation") {
      androidApplication(":app") {
        android {
          namespace = "com.example.app"
          compileSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }
          installation { timeOutInMs = 30000 }
          defaultConfig { testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
          buildTypes {
            named("debug") {
              it.enableUnitTestCoverage = true
              it.enableAndroidTestCoverage = true
            }
          }
        }
        dependencies {
          implementation(project(":lib"))

          testImplementation("junit:junit:4.13.2")
          testImplementation("org.mockito:mockito-core:5.20.0")
          testImplementation("org.jdeferred:jdeferred-android-aar:1.2.3")
          testImplementation("commons-logging:commons-logging:1.1.1")

          androidTestImplementation("androidx.test:core:1.4.0-alpha06")
          androidTestImplementation("androidx.test.ext:junit:1.1.3-alpha02")
          androidTestImplementation("androidx.test:monitor:1.4.0-alpha06")
          androidTestImplementation("androidx.test:rules:1.4.0-alpha06")
          androidTestImplementation("androidx.test:runner:1.4.0-alpha06")
        }
        files.add(
          "src/testRelease/java/com/example/app/ReleaseTest.kt",
          """
          package com.example.app
          import org.junit.Test
          class ReleaseTest {
              @Test
              fun testRelease() {}
          }
          """
            .trimIndent(),
        )
      }
      androidLibrary(":lib") {
        android {
          namespace = "com.example.lib"
          compileSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }
          installation { timeOutInMs = 30000 }
          defaultConfig { testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
          buildTypes {
            named("debug") {
              it.enableUnitTestCoverage = true
              it.enableAndroidTestCoverage = true
            }
          }
        }
        dependencies {
          implementation(project(":lib2"))

          testImplementation("junit:junit:4.13.2")
          testImplementation("org.mockito:mockito-core:5.20.0")
          testImplementation("org.jdeferred:jdeferred-android-aar:1.2.3")
          testImplementation("commons-logging:commons-logging:1.1.1")

          androidTestImplementation("androidx.test:core:1.4.0-alpha06")
          androidTestImplementation("androidx.test.ext:junit:1.1.3-alpha02")
          androidTestImplementation("androidx.test:monitor:1.4.0-alpha06")
          androidTestImplementation("androidx.test:rules:1.4.0-alpha06")
          androidTestImplementation("androidx.test:runner:1.4.0-alpha06")
        }
      }
      androidLibrary(":lib2") {
        android {
          namespace = "com.example.lib2"
          compileSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }
          installation { timeOutInMs = 30000 }
          defaultConfig { testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
          publishing { singleVariant("debug") }
          buildTypes {
            named("debug") {
              it.enableUnitTestCoverage = true
              it.enableAndroidTestCoverage = true
            }
          }
        }
        dependencies {
          testImplementation("junit:junit:4.13.2")
          testImplementation("org.mockito:mockito-core:5.20.0")
          testImplementation("org.jdeferred:jdeferred-android-aar:1.2.3")
          testImplementation("commons-logging:commons-logging:1.1.1")

          androidTestImplementation("androidx.test:core:1.4.0-alpha06")
          androidTestImplementation("androidx.test.ext:junit:1.1.3-alpha02")
          androidTestImplementation("androidx.test:monitor:1.4.0-alpha06")
          androidTestImplementation("androidx.test:rules:1.4.0-alpha06")
          androidTestImplementation("androidx.test:runner:1.4.0-alpha06")
        }
      }
      gradleProperties {
        add(BooleanOption.ANDROID_BUILTIN_TEST_PLATFORM, runWithBuiltInPlatform)
        // this is to test the multi-variant support for coverage reporting
        add(BooleanOption.ONLY_ENABLE_UNIT_TEST_BY_DEFAULT_FOR_THE_TESTED_BUILD_TYPE, false)
        add(BooleanOption.REPORT_AGGREGATION_SUPPORT, true)
        add(BooleanOption.ANDROID_BUILTIN_TEST_PLATFORM, runWithBuiltInPlatform)
      }
    }

  /**
   * Adds a failing unit test and a failing instrumentation test to `:lib2`.
   *
   * These are only added by the tests that verify the behavior on test failures: since failures are never ignored, they fail the build and,
   * unless the build runs with `--continue`, prevent the test report tasks (which consume the test task outputs) from running.
   */
  private fun addFailingTestsToLib2() {
    val lib2 = rule.build.androidLibrary(":lib2")
    lib2.files.add(
      "src/androidTest/java/com/example/lib2/FailingAndroidTest.kt",
      """
      package com.example.lib2
      import org.junit.Test
      import org.junit.Assert.fail
      class FailingAndroidTest {
          @Test
          fun testFailure() {
              fail("This test is supposed to fail")
          }
      }
      """
        .trimIndent(),
    )
    lib2.files.add(
      "src/test/java/com/example/lib2/FailingUnitTest.kt",
      """
      package com.example.lib2
      import org.junit.Test
      import org.junit.Assert.fail
      class FailingUnitTest {
          @Test
          fun testFailure() {
              fail("This test is supposed to fail")
          }
      }
      """
        .trimIndent(),
    )
  }

  @Test
  fun testTestAllSuitesWithFailingTest() {
    addFailingTestsToLib2()

    // unit test is expected to fail if run separately
    rule.build.executor.expectFailure().run(":lib2:testDebugUnitTest")
    // connected test is expected to fail if run separately
    rule.build.executor.expectFailure().run(":lib2:connectedDebugAndroidTest")
    // failing test cases also fail the build when the test report task is in the task graph, so no report is generated
    val result = rule.build.executor.expectFailure().run(":lib2:testAllSuites")
    assertThat(result.failedTasks).contains(":lib2:testDebugUnitTest")

    val libBuildDir = rule.build.androidLibrary(":lib2").buildDir.toFile()
    val outputDir = FileUtils.join(libBuildDir, "reports", "testAllSuites", "test-report")
    assertThat(outputDir).doesNotExist()
  }

  @Test
  fun testTestAllSuitesWithFailingTestAndContinue() {
    addFailingTestsToLib2()

    // With --continue, the failing unit and connected tests don't prevent the report from being generated, and testAllSuites then fails
    // because the report contains failing tests.
    val result = rule.build.executor.withArgument("--continue").expectFailure().run(":lib2:testAllSuites")
    assertThat(result.failedTasks)
      .containsExactly(":lib2:testDebugUnitTest", ":lib2:testReleaseUnitTest", ":lib2:connectedDebugAndroidTest", ":lib2:testAllSuites")

    val libBuildDir = rule.build.androidLibrary(":lib2").buildDir.toFile()
    val outputDir = FileUtils.join(libBuildDir, "reports", "testAllSuites", "test-report")
    val reportLocation = ConsoleRenderer().asClickableFileUrl(File(outputDir, "index.html"))
    result.assertErrorContains("There were failing tests. See the report at: $reportLocation")

    verifyHtmlReport(
      outputDir = outputDir,
      taskResult = result,
      expectedModuleCount = 1,
      expectedTotalTests = 18,
      expectedFailedTests = 3,
      expectedUnitTestSummary = TestSummary(total = 16, passed = 14, failed = 2, skipped = 0),
      expectedAndroidTestSummary = TestSummary(total = 2, passed = 1, failed = 1, skipped = 0),
    )
  }

  @Test
  fun testTestAllSuitesIncludingAllVariants() {
    val result = rule.build.executor.run(":app:testAllSuites")
    val appBuildDir = rule.build.androidApplication(":app").buildDir.toFile()
    val outputDir = FileUtils.join(appBuildDir, "reports", "testAllSuites", "test-report")

    assertThat(result.tasks.contains(":app:testDebugUnitTest")).isTrue()
    assertThat(result.tasks.contains(":app:testReleaseUnitTest")).isTrue()

    verifyHtmlReport(
      outputDir = outputDir,
      taskResult = result,
      expectedModuleCount = 1,
      expectedTotalTests = 16,
      expectedFailedTests = 0,
      expectedUnitTestSummary = TestSummary(total = 15, passed = 15, failed = 0, skipped = 0),
      expectedAndroidTestSummary = TestSummary(total = 1, passed = 1, failed = 0, skipped = 0),
    )
  }

  @Test
  fun testTestAllSuitesWithDependencies() {
    val result = rule.build.executor.run(":app:testAllSuitesWithDependencies")
    val appBuildDir = rule.build.androidApplication(":app").buildDir.toFile()
    val outputDir = FileUtils.join(appBuildDir, "reports", "testAllSuitesWithDependencies", "test-report")

    assertThat(result.tasks.contains(":app:testDebugUnitTest")).isTrue()
    assertThat(result.tasks.contains(":app:connectedDebugAndroidTest")).isTrue()
    assertThat(result.tasks.contains(":lib:testDebugUnitTest")).isTrue()
    assertThat(result.tasks.contains(":lib:connectedDebugAndroidTest")).isTrue()
    assertThat(result.tasks.contains(":lib2:testDebugUnitTest")).isTrue()
    assertThat(result.tasks.contains(":lib2:connectedDebugAndroidTest")).isTrue()

    verifyHtmlReport(
      outputDir = outputDir,
      taskResult = result,
      expectedModuleCount = 3,
      expectedTotalTests = 46,
      expectedFailedTests = 0,
      expectedUnitTestSummary = TestSummary(total = 43, passed = 43, failed = 0, skipped = 0),
      expectedAndroidTestSummary = TestSummary(total = 3, passed = 3, failed = 0, skipped = 0),
    )
  }

  @Test
  fun testTestAllSuitesLib() {
    val result = rule.build.executor.run(":lib:testAllSuites")
    val libBuildDir = rule.build.androidLibrary(":lib").buildDir.toFile()
    assertThat(result.tasks.contains(":lib:testDebugUnitTest")).isTrue()
    assertThat(result.tasks.contains(":lib:connectedDebugAndroidTest")).isTrue()
    val outputDir = FileUtils.join(libBuildDir, "reports", "testAllSuites", "test-report")

    verifyHtmlReport(
      outputDir = outputDir,
      taskResult = result,
      expectedModuleCount = 1,
      expectedTotalTests = 15,
      expectedFailedTests = 0,
      expectedUnitTestSummary = TestSummary(total = 14, passed = 14, failed = 0, skipped = 0),
      expectedAndroidTestSummary = TestSummary(total = 1, passed = 1, failed = 0, skipped = 0),
    )
  }

  @Test
  fun testTestAllSuitesWithDependenciesLib() {
    val result = rule.build.executor.run(":lib2:testAllSuitesWithDependencies")
    val libBuildDir = rule.build.androidLibrary(":lib2").buildDir.toFile()
    val outputDir = FileUtils.join(libBuildDir, "reports", "testAllSuitesWithDependencies", "test-report")

    verifyHtmlReport(
      outputDir = outputDir,
      taskResult = result,
      expectedModuleCount = 1,
      expectedTotalTests = 8,
      expectedFailedTests = 0,
      expectedUnitTestSummary = TestSummary(total = 7, passed = 7, failed = 0, skipped = 0),
      expectedAndroidTestSummary = TestSummary(total = 1, passed = 1, failed = 0, skipped = 0),
    )
  }

  @Test
  fun testTestAllSuitesWithDependenciesForNonPublishedLibModule() {
    val build = rule.build
    val aggregatedReportLibResult = build.executor.expectFailure().run(":lib:testAllSuitesWithDependencies")
    aggregatedReportLibResult.assertFailureMessage().contains("task 'testAllSuitesWithDependencies' not found in project ':lib'")
  }

  private val gson = Gson()

  private fun verifyHtmlReport(
    outputDir: File,
    taskResult: GradleBuildResult,
    expectedProjectName: String = "project",
    expectedModuleCount: Int = 1,
    expectedTotalTests: Int? = null,
    expectedFailedTests: Int? = null,
    expectedUnitTestSummary: TestSummary? = null,
    expectedAndroidTestSummary: TestSummary? = null,
  ) {
    assertThat(outputDir).exists()
    assertThat(outputDir).isDirectory()

    val indexFile = File(outputDir, "index.html")
    assertThat(indexFile).exists()
    assertThat(indexFile).isFile()

    val reportLocation = ConsoleRenderer().asClickableFileUrl(indexFile)
    taskResult.assertOutputContains("Test report generated at: $reportLocation")

    assertThat(File(outputDir, "script.js")).exists()
    assertThat(File(outputDir, "styles.css")).exists()
    assertThat(File(outputDir, "data.js")).exists()

    val coverageOutputDir = outputDir.parentFile.resolve("coverage-report")

    if (coverageOutputDir.exists()) {
      assertThat(coverageOutputDir).isDirectory()
      assertThat(File(coverageOutputDir, "index.html")).exists()
    }

    val report = parseReportJs<TestReport>(File(outputDir, "data.js"))

    assertThat(report.projectName).isEqualTo(expectedProjectName)
    assertThat(report.numberOfModules).isEqualTo(expectedModuleCount)

    // Aggregate from the internal "Aggregated" suite
    val totalSummary = aggregateFromAggregatedSuite(report)
    expectedTotalTests?.let { assertThat(totalSummary.total).isEqualTo(it) }
    expectedFailedTests?.let { assertThat(totalSummary.failed).isEqualTo(it) }

    expectedUnitTestSummary?.let { expected ->
      val actual = aggregateSuiteSummaries(report, "UnitTest")
      verifySummary(actual, expected, "UnitTest")
    }

    expectedAndroidTestSummary?.let { expected ->
      val actual = aggregateSuiteSummaries(report, CONNECTED_TEST_TEST_SUITE_NAME)
      verifySummary(actual, expected, CONNECTED_TEST_TEST_SUITE_NAME)
    }
  }

  private fun aggregateFromAggregatedSuite(report: TestReport): TestSummary {
    val summaries = report.modules.flatMap { m -> m.testSuiteSummaries.find { it.name == "Aggregated" }?.variantSummaries ?: emptyList() }
    return TestSummary(
      total = summaries.sumOf { it.total },
      passed = summaries.sumOf { it.passed },
      failed = summaries.sumOf { it.failed },
      skipped = summaries.sumOf { it.skipped },
    )
  }

  private fun aggregateSuiteSummaries(report: TestReport, suiteName: String): TestSummary {
    val summaries =
      report.modules
        .flatMap { it.testSuiteSummaries }
        .filter { it.name.contains(suiteName, ignoreCase = true) }
        .flatMap { it.variantSummaries }
    return TestSummary(
      total = summaries.sumOf { it.total },
      passed = summaries.sumOf { it.passed },
      failed = summaries.sumOf { it.failed },
      skipped = summaries.sumOf { it.skipped },
    )
  }

  private fun verifySummary(actual: TestSummary, expected: TestSummary, suiteName: String) {
    assertThat(actual.total).named("$suiteName total").isEqualTo(expected.total)
    assertThat(actual.passed).named("$suiteName passed").isEqualTo(expected.passed)
    assertThat(actual.failed).named("$suiteName failed").isEqualTo(expected.failed)
  }

  @Test
  fun testCollectDebugCoverage() {
    val build = rule.build
    build.executor.run(":app:testAllSuites")

    val appBuildDir = build.androidApplication(":app").buildDir.toFile()
    val coverageReportDir = FileUtils.join(appBuildDir, "reports", "testAllSuites", "coverage-report")
    val reportDataJs = File(coverageReportDir, "data/report-data.js")
    assertThat(reportDataJs).exists()

    val report = parseCoverageReportJs(reportDataJs)
    assertThat(report.modules.map { it.name }).containsExactly(":app")
    assertThat(report.modules.single().testSuiteCoverages.map { it.name })
      .containsExactly("Aggregated", "UnitTest", CONNECTED_TEST_TEST_SUITE_NAME)
    verifySuiteCoverage(
      report = report,
      modulePath = ":app",
      testSuiteName = "Aggregated",
      variantName = "debug",
      instructionCovered = 28, // 23 (unit test) + 5 (android test)
      instructionTotal = 42,
      branchCovered = 1, // 1 (unit test) + 0 (android test)
      branchTotal = 4,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":app",
      testSuiteName = "UnitTest",
      variantName = "debug",
      instructionCovered = 23,
      instructionTotal = 42,
      branchCovered = 1,
      branchTotal = 4,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":app",
      testSuiteName = CONNECTED_TEST_TEST_SUITE_NAME,
      variantName = "debug",
      instructionCovered = 5,
      instructionTotal = 42,
      branchCovered = 0,
      branchTotal = 4,
    )
    verifySourceFile(
      coverageReportDir = coverageReportDir,
      report = report,
      modulePath = ":app",
      packageName = "com.example.app",
      className = "AppKotlinClass",
      variantName = "debug",
      expectedSourcePath = "app/src/main/java/com.example.app/AppKotlinClass.kt",
    )
    verifySourceFile(
      coverageReportDir = coverageReportDir,
      report = report,
      modulePath = ":app",
      packageName = "com.example.app",
      className = "AppJavaClass",
      variantName = "debug",
      expectedSourcePath = "app/src/main/java/com.example.app/AppJavaClass.java",
    )
  }

  @Test
  fun testCollectDebugAggregatedCoverage() {
    val build = rule.build
    build.executor.run(":app:testAllSuitesWithDependencies")

    val appBuildDir = build.androidApplication(":app").buildDir.toFile()
    val coverageReportDir = FileUtils.join(appBuildDir, "reports", "testAllSuitesWithDependencies", "coverage-report")
    val reportDataJs = File(coverageReportDir, "data/report-data.js")
    assertThat(reportDataJs).exists()

    val report = parseCoverageReportJs(reportDataJs)
    assertThat(report.modules.map { it.name }).containsExactly(":app", ":lib", ":lib2")
    for (module in report.modules) {
      assertThat(module.testSuiteCoverages.map { it.name }).containsExactly("Aggregated", "UnitTest", CONNECTED_TEST_TEST_SUITE_NAME)
    }

    verifySuiteCoverage(
      report = report,
      modulePath = ":app",
      testSuiteName = "Aggregated",
      variantName = "debug",
      instructionCovered = 28, // 23 (unit test) + 5 (android test)
      instructionTotal = 42,
      branchCovered = 1, // 1 (unit test) + 0 (android test)
      branchTotal = 4,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":lib",
      testSuiteName = "Aggregated",
      variantName = "debug",
      instructionCovered = 37, // 32 (unit test) + 5 (android test)
      instructionTotal = 42,
      branchCovered = 3, // 3 (unit test) + 0 (android test)
      branchTotal = 4,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":lib2",
      testSuiteName = "Aggregated",
      variantName = "debug",
      instructionCovered = 37, // 32 (unit test) + 5 (android test)
      instructionTotal = 42,
      branchCovered = 3, // 3 (unit test) + 0 (android test)
      branchTotal = 4,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":app",
      testSuiteName = "UnitTest",
      variantName = "debug",
      instructionCovered = 23,
      instructionTotal = 42,
      branchCovered = 1,
      branchTotal = 4,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":app",
      testSuiteName = CONNECTED_TEST_TEST_SUITE_NAME,
      variantName = "debug",
      instructionCovered = 5,
      instructionTotal = 42,
      branchCovered = 0,
      branchTotal = 4,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":lib",
      testSuiteName = "UnitTest",
      variantName = "debug",
      instructionCovered = 32,
      instructionTotal = 42,
      branchCovered = 3,
      branchTotal = 4,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":lib",
      testSuiteName = CONNECTED_TEST_TEST_SUITE_NAME,
      variantName = "debug",
      instructionCovered = 5,
      instructionTotal = 42,
      branchCovered = 0,
      branchTotal = 4,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":lib2",
      testSuiteName = "UnitTest",
      variantName = "debug",
      instructionCovered = 32,
      instructionTotal = 42,
      branchCovered = 3,
      branchTotal = 4,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":lib2",
      testSuiteName = CONNECTED_TEST_TEST_SUITE_NAME,
      variantName = "debug",
      instructionCovered = 5,
      instructionTotal = 42,
      branchCovered = 0,
      branchTotal = 4,
    )
    verifySourceFile(
      coverageReportDir = coverageReportDir,
      report = report,
      modulePath = ":app",
      packageName = "com.example.app",
      className = "AppKotlinClass",
      variantName = "debug",
      expectedSourcePath = "app/src/main/java/com.example.app/AppKotlinClass.kt",
    )
    verifySourceFile(
      coverageReportDir = coverageReportDir,
      report = report,
      modulePath = ":lib",
      packageName = "com.example.lib",
      className = "LibKotlinClass",
      variantName = "debug",
      expectedSourcePath = "lib/src/main/java/com.example.lib/LibKotlinClass.kt",
    )
    verifySourceFile(
      coverageReportDir = coverageReportDir,
      report = report,
      modulePath = ":lib2",
      packageName = "com.example.lib2",
      className = "Lib2KotlinClass",
      variantName = "debug",
      expectedSourcePath = "lib2/src/main/java/com.example.lib2/Lib2KotlinClass.kt",
    )
  }

  private fun parseCoverageReportJs(file: File): CoverageReport {
    val content = file.readText().removePrefix("const fullReport = ").removeSuffix(";")
    return gson.fromJson(content, CoverageReport::class.java)
  }

  private fun verifySuiteCoverage(
    report: CoverageReport,
    modulePath: String,
    testSuiteName: String,
    variantName: String,
    instructionCovered: Int,
    instructionTotal: Int,
    branchCovered: Int,
    branchTotal: Int,
  ) {
    val module = report.modules.single { it.name == modulePath }
    val suite = module.testSuiteCoverages.single { it.name == testSuiteName }
    val variant = suite.variantCoverages.single { it.name == variantName }
    assertThat(variant.instruction.covered).isEqualTo(instructionCovered)
    assertThat(variant.instruction.total).isEqualTo(instructionTotal)
    assertThat(variant.branch.covered).isEqualTo(branchCovered)
    assertThat(variant.branch.total).isEqualTo(branchTotal)
  }

  private fun verifySourceFile(
    coverageReportDir: File,
    report: CoverageReport,
    modulePath: String,
    packageName: String,
    className: String,
    variantName: String,
    expectedSourcePath: String,
  ) {
    val module = report.modules.single { it.name == modulePath }
    val clazz = module.packages.single { it.name == packageName }.classes.single { it.name == className }
    val resolvedPaths = clazz.variantSourceFilePaths.filter { it.variantName == variantName }.map { it.path }.distinct()
    assertThat(resolvedPaths).containsExactly(expectedSourcePath)
    assertThat(File(coverageReportDir, "sourcefiles/$expectedSourcePath.json.js")).exists()
  }

  private inline fun <reified T> parseReportJs(file: File): T {
    val content = file.readText().removePrefix("const TEST_DATA_SOURCE = ")
    return gson.fromJson(content, T::class.java)
  }

  data class CoverageReport(val name: String, val modules: List<CoverageModuleReport>)

  data class CoverageModuleReport(
    val name: String,
    val testSuiteCoverages: List<CoverageSuiteReport>,
    val packages: List<CoveragePackageReport>,
  )

  data class CoveragePackageReport(val name: String, val classes: List<CoverageClassReport>)

  data class CoverageClassReport(val name: String, val variantSourceFilePaths: List<CoverageVariantSourceFilePath>)

  data class CoverageVariantSourceFilePath(val variantName: String, val path: String)

  data class CoverageSuiteReport(val name: String, val variantCoverages: List<CoverageVariantReport>)

  data class CoverageVariantReport(val name: String, val instruction: CoverageCounter, val branch: CoverageCounter)

  data class CoverageCounter(val covered: Int, val total: Int)

  data class TestReport(val projectName: String, val numberOfModules: Int, val modules: List<ModuleReport>)

  data class ModuleReport(val name: String, val testSuiteSummaries: List<TestSuiteSummary>)

  data class TestSuiteSummary(val name: String, val variantSummaries: List<VariantSummary>)

  data class VariantSummary(val total: Int, val passed: Int, val failed: Int, val skipped: Int)

  data class TestSummary(val total: Int, val passed: Int, val failed: Int, val skipped: Int)
}
