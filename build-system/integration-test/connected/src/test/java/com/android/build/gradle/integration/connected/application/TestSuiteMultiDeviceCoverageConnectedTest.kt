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

import com.android.build.api.dsl.AgpTestSuiteInputParameters
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.GradleBuildDefinition
import com.android.build.gradle.integration.common.fixture.project.plugins.GenericCallback
import com.android.build.gradle.options.BooleanOption
import com.android.build.gradle.tasks.TestSuiteTestTask
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.TEST_SUITE_METADATA_FILE
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.TEST_SUITE_METADATA_SUITE_KEY
import com.android.testutils.TestUtils
import com.android.testutils.truth.PathSubject.assertThat
import com.android.tools.bazel.avd.Emulator
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.w3c.dom.Element

/**
 * Integration test for the code coverage of a device test suite that runs on two devices, with JaCoCo and with the on-device agent
 * (`android.experimental.androidTest.coverage.useOnDeviceAgent`).
 *
 * Each device runs a test of a different branch of `AppKotlinClass.calculate()`. The coverage data of each device has to end up in its own
 * directory, and the coverage reports have to show what the two devices cover together.
 */
@RunWith(Parameterized::class)
class TestSuiteMultiDeviceCoverageConnectedTest(private val useOnDeviceAgent: Boolean) {

  companion object {
    @ClassRule @JvmField val emulator1: ExternalResource = emulator(5554)

    @ClassRule @JvmField val emulator2: ExternalResource = emulator(5556)

    @JvmStatic
    @Parameterized.Parameters(name = "useOnDeviceAgent={0}")
    fun parameters(): Collection<Array<Any>> = listOf(arrayOf(false), arrayOf(true))

    private const val DEVICE_SUITE = "deviceSuite"

    private val EMULATOR_SERIAL = Regex("""emulator-\d+""")

    /** A line that Gradle logs for a test of `CalculateTest` that passes: it has the emulator that ran the test, then the test. */
    private val PASSED_TEST = Regex("""(emulator-\d+)[^>]*> com\.example\.app\.CalculateTest\.(\w+) PASSED""")

    private fun emulator(port: Int): ExternalResource =
      if (TestUtils.runningFromBazel()) Emulator(System.getProperty("EMULATOR_SCRIPT_PATH"), port) else object : ExternalResource() {}
  }

  @get:Rule
  val rule =
    GradleRule.fromProject("reportAggregation", "reportAggregation") {
      androidApplication(":app") {
        android {
          namespace = "com.example.app"
          compileSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }
          defaultConfig {
            minSdk { version = release(24) }
            testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
          }
          buildTypes {
            named("debug") {
              it.enableUnitTestCoverage = true
              it.enableAndroidTestCoverage = true
            }
          }
          kotlin { jvmToolchain(17) }
          compileOptions {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
          }
          testOptions.customSuites.create(DEVICE_SUITE) {
            it.codeCoverage = true
            it.testApk {
              dependencies {
                implementation.add("junit:junit:4.13.2")
                implementation.add("androidx.test:core:1.4.0-alpha06")
                implementation.add("androidx.test.ext:junit:1.1.3-alpha02")
                implementation.add("androidx.test:monitor:1.4.0-alpha06")
                implementation.add("androidx.test:rules:1.4.0-alpha06")
                implementation.add("androidx.test:runner:1.4.0-alpha06")
              }
            }
            it.useJunitEngine.apply {
              inputs.add(AgpTestSuiteInputParameters.TESTED_APKS)
              inputs.add(AgpTestSuiteInputParameters.TEST_APKS)
              inputs.add(AgpTestSuiteInputParameters.ADB_EXECUTABLE)
              inputs.add(AgpTestSuiteInputParameters.AAPT2_EXECUTABLE)
              includeEngines.add("android-test-engine")
              addInputProperty("android-test.instrumentation-runner-class", "androidx.test.runner.AndroidJUnitRunner")
              addInputProperty("android-test.test-package-id", "com.example.app.test")
              addInputProperty("android-test.instrumentation-target-package-id", "com.example.app")
              addInputProperty("android-test.uninstall-after-tests", "true")
              // Each emulator runs one of two shards. AndroidJUnitRunner puts a test in the shard that the hash code of its name gives,
              // modulo the number of shards. The names of the two tests of CalculateTest only differ in `add` and `subtract`, which
              // makes one hash code even and the other one odd, so each shard has one of the tests.
              addInputProperty("android-test.num-shards[emulator-5554]", "2")
              addInputProperty("android-test.shard-index[emulator-5554]", "0")
              addInputProperty("android-test.num-shards[emulator-5556]", "2")
              addInputProperty("android-test.shard-index[emulator-5556]", "1")
              enginesDependencies.add("com.android.tools.androidtest:android-test-engine:+")
              enginesDependencies.add("com.android.tools.androidtest:android-test-engine-result-listener:+")
              enginesDependencies.add("org.junit.platform:junit-platform-engine:+")
              enginesDependencies.add("org.junit.platform:junit-platform-launcher:+")
            }
            it.targetVariants.add("debug")
            it.targets.create("t1") {}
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
          "src/$DEVICE_SUITE/kotlin/com/example/app/CalculateTest.kt",
          """
          package com.example.app

          import androidx.test.ext.junit.runners.AndroidJUnit4
          import org.junit.Assert.assertEquals
          import org.junit.Test
          import org.junit.runner.RunWith

          @RunWith(AndroidJUnit4::class)
          class CalculateTest {
              @Test
              fun add() {
                  assertEquals(5, AppKotlinClass().calculate(3, 2, "add"))
              }

              @Test
              fun subtract() {
                  assertEquals(1, AppKotlinClass().calculate(3, 2, "subtract"))
              }
          }
          """
            .trimIndent(),
        )
        pluginCallbacks += LogPassedTestsCallback::class.java
      }
      androidLibrary(":lib") {
        android {
          namespace = "com.example.lib"
          compileSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }
          defaultConfig {
            minSdk { version = release(24) }
            testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
          }
          buildTypes {
            named("debug") {
              it.enableUnitTestCoverage = true
              it.enableAndroidTestCoverage = true
            }
          }
          kotlin { jvmToolchain(17) }
          compileOptions {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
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
      }
      gradleProperties {
        add(BooleanOption.REPORT_AGGREGATION_SUPPORT, true)
        add(BooleanOption.TEST_SUITE_SUPPORT, true)
        add(BooleanOption.ENABLE_ON_THE_FLY_CODE_COVERAGE, useOnDeviceAgent)
      }
    }

  /** Makes the test tasks log the tests that pass, with the device that ran them, when Gradle logs at the lifecycle level. */
  class LogPassedTestsCallback : GenericCallback {
    override fun handleProject(project: Project) {
      project.tasks.withType(org.gradle.api.tasks.testing.Test::class.java).configureEach { it.testLogging.events("passed") }
    }
  }

  @Test
  fun coverageOfADeviceSuiteHasWhatEachDeviceCovers() {
    // Without --info, which has its own test logging configuration: LogPassedTestsCallback sets the one of the lifecycle level.
    val result = rule.build.executor.withEnableInfoLogging(false).run(":app:testAllSuites")

    // Each emulator ran one of the two tests.
    val passedTests = mutableSetOf<Pair<String, String>>()
    result.processOutput { line -> PASSED_TEST.find(line)?.let { passedTests += it.groupValues[1] to it.groupValues[2] } }
    assertThat(passedTests.map { it.first }).containsExactly("emulator-5554", "emulator-5556")
    assertThat(passedTests.map { it.second }).containsExactly("add", "subtract")

    // Each emulator has a directory of its own in the coverage directory of the test task, with all its coverage data.
    val app = rule.build.subProject(":app")
    val appBuildDir = app.buildDir.toFile()
    val coverageDir =
      appBuildDir
        .resolve("intermediates/test_suite_code_coverage")
        .walkTopDown()
        .single {
          it.name == TEST_SUITE_METADATA_FILE && TestSuiteTestTask.parseMetadata(it)[TEST_SUITE_METADATA_SUITE_KEY] == DEVICE_SUITE
        }
        .parentFile
    val deviceDirs = coverageDir.listFiles { file -> file.isDirectory }.orEmpty()
    assertThat(deviceDirs.map { EMULATOR_SERIAL.find(it.name)?.value }).containsExactly("emulator-5554", "emulator-5556")
    val coverageFiles = if (useOnDeviceAgent) listOf("coverage_metadata.pb", "coverage_hits.pb") else listOf("coverage.ec")
    for (deviceDir in deviceDirs) {
      assertThat(deviceDir.resolve("coverage_data").list()?.toList()).containsAtLeastElementsIn(coverageFiles)
    }

    // The report of the test task and the coverage report of testAllSuites both have the branch that each emulator ran.
    val sourceLines = app.resolve("src/main/java/com/example/app/AppKotlinClass.kt").toFile().readLines()
    val addLine = sourceLines.indexOfFirst { "return n1+n2" in it } + 1
    val subtractLine = sourceLines.indexOfFirst { "return n1-n2" in it } + 1
    val taskReport = appBuildDir.resolve("reports/coverage/testSuites/$DEVICE_SUITE/debug/t1/report.xml")
    assertThat(coveredLines(taskReport, "AppKotlinClass.kt")).containsAtLeast(addLine, subtractLine)
    val suiteSourceReport =
      appBuildDir.resolve("reports/testAllSuites/coverage-report/sourcefiles/app/src/main/java/com.example.app/AppKotlinClass.kt.json.js")
    assertThat(coveredLinesInTestAllSuites(suiteSourceReport, DEVICE_SUITE)).containsAtLeast(addLine, subtractLine)
  }

  /** Returns the numbers of the lines in [sourceFileReport] that have covered instructions for [testSuite] on `debug`. */
  private fun coveredLinesInTestAllSuites(sourceFileReport: File, testSuite: String): Set<Int> {
    assertThat(sourceFileReport).exists()
    val report = Gson().fromJson(sourceFileReport.readText().substringAfter("] = ").removeSuffix(";"), SourceFileReport::class.java)
    return report.linesCoverages
      .filter { line ->
        line.variantCoverageDetails
          .filter { it.variantName == "debug" }
          .flatMap { it.testSuiteCoverages }
          .filter { it.testSuiteName == testSuite }
          .any { it.variantCoverage.instruction.covered > 0 }
      }
      .map { it.lineNumber }
      .toSet()
  }

  /** Returns the numbers of the lines of the source file [sourceFileName] that have covered instructions in [xmlReport]. */
  private fun coveredLines(xmlReport: File, sourceFileName: String): Set<Int> {
    assertThat(xmlReport).exists()
    val docFactory = DocumentBuilderFactory.newInstance()
    // The reports of JaCoCo name a DTD, which isn't there to load.
    docFactory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
    return docFactory
      .newDocumentBuilder()
      .parse(xmlReport)
      .documentElement
      .elements("sourcefile")
      .single { it.getAttribute("name") == sourceFileName }
      .elements("line")
      .filter { it.getAttribute("ci").toInt() > 0 }
      .map { it.getAttribute("nr").toInt() }
      .toSet()
  }

  private fun Element.elements(tagName: String): List<Element> =
    getElementsByTagName(tagName).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

  private data class SourceFileReport(val linesCoverages: List<LineCoverage>)

  private data class LineCoverage(val lineNumber: Int, val variantCoverageDetails: List<VariantCoverageDetails>)

  private data class VariantCoverageDetails(val variantName: String, val testSuiteCoverages: List<LineTestSuiteCoverage>)

  private data class LineTestSuiteCoverage(val testSuiteName: String, val variantCoverage: VariantCoverage)

  private data class VariantCoverage(val instruction: CoverageInfo)

  private data class CoverageInfo(val covered: Int)
}
