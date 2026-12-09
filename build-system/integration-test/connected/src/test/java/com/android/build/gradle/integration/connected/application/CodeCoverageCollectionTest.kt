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

import com.android.Version
import com.android.build.api.dsl.AgpTestSuiteInputParameters
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.GradleBuildDefinition
import com.android.build.gradle.integration.common.fixture.project.plugins.GenericCallback
import com.android.build.gradle.integration.connected.utils.getEmulator
import com.android.build.gradle.options.BooleanOption
import com.android.build.gradle.options.StringOption
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.CONNECTED_TEST_TEST_SUITE_NAME
import com.android.testutils.truth.PathSubject
import com.android.utils.FileUtils
import com.google.common.truth.Truth
import com.google.gson.Gson
import java.io.File
import kotlin.jvm.java
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.platform.engine.EngineDiscoveryRequest
import org.junit.platform.engine.EngineExecutionListener
import org.junit.platform.engine.ExecutionRequest
import org.junit.platform.engine.TestDescriptor
import org.junit.platform.engine.TestEngine
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.UniqueId
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor
import org.junit.rules.ExternalResource

/** Integration test for code coverage collection in [com.android.build.gradle.internal.test.tasks.TestReportTask]. */
class CodeCoverageCollectionTest {

  companion object {
    @ClassRule @JvmField val emulator: ExternalResource = getEmulator()

    const val APP_TOTAL_INSTRUCTION = 42
    const val APP_TOTAL_BRANCH = 4

    const val APP_EXPECTED_COVERED_INSTRUCTION_UNIT_TEST = 23
    const val APP_EXPECTED_MISSED_INSTRUCTION_UNIT_TEST = 19
    const val APP_EXPECTED_COVERED_BRANCH_UNIT_TEST = 1
    const val APP_EXPECTED_MISSED_BRANCH_UNIT_TEST = 3

    const val APP_EXPECTED_COVERED_INSTRUCTION_ANDROID_TEST = 5
    const val APP_EXPECTED_MISSED_INSTRUCTION_ANDROID_TEST = 37
    const val APP_EXPECTED_COVERED_BRANCH_ANDROID_TEST = 0
    const val APP_EXPECTED_MISSED_BRANCH_ANDROID_TEST = 4

    const val APP_EXPECTED_COVERED_INSTRUCTION_AGGREGATED =
      APP_EXPECTED_COVERED_INSTRUCTION_UNIT_TEST + APP_EXPECTED_COVERED_INSTRUCTION_ANDROID_TEST
    const val APP_EXPECTED_MISSED_INSTRUCTION_AGGREGATED = APP_TOTAL_INSTRUCTION - APP_EXPECTED_COVERED_INSTRUCTION_AGGREGATED
    const val APP_EXPECTED_COVERED_BRANCH_AGGREGATED = APP_EXPECTED_COVERED_BRANCH_UNIT_TEST + APP_EXPECTED_COVERED_BRANCH_ANDROID_TEST
    const val APP_EXPECTED_MISSED_BRANCH_AGGREGATED = APP_TOTAL_BRANCH - APP_EXPECTED_COVERED_BRANCH_AGGREGATED

    const val LIB_TOTAL_INSTRUCTION = 42
    const val LIB_TOTAL_BRANCH = 4

    const val LIB_EXPECTED_COVERED_INSTRUCTION_UNIT_TEST = 32
    const val LIB_EXPECTED_MISSED_INSTRUCTION_UNIT_TEST = 10
    const val LIB_EXPECTED_COVERED_BRANCH_UNIT_TEST = 3
    const val LIB_EXPECTED_MISSED_BRANCH_UNIT_TEST = 1

    const val LIB_EXPECTED_COVERED_INSTRUCTION_ANDROID_TEST = 5
    const val LIB_EXPECTED_MISSED_INSTRUCTION_ANDROID_TEST = 37
    const val LIB_EXPECTED_COVERED_BRANCH_ANDROID_TEST = 0
    const val LIB_EXPECTED_MISSED_BRANCH_ANDROID_TEST = 4

    const val LIB_EXPECTED_COVERED_INSTRUCTION_AGGREGATED =
      LIB_EXPECTED_COVERED_INSTRUCTION_UNIT_TEST + LIB_EXPECTED_COVERED_INSTRUCTION_ANDROID_TEST
    const val LIB_EXPECTED_MISSED_INSTRUCTION_AGGREGATED = LIB_TOTAL_INSTRUCTION - LIB_EXPECTED_COVERED_INSTRUCTION_AGGREGATED
    const val LIB_EXPECTED_COVERED_BRANCH_AGGREGATED = LIB_EXPECTED_COVERED_BRANCH_UNIT_TEST + LIB_EXPECTED_COVERED_BRANCH_ANDROID_TEST
    const val LIB_EXPECTED_MISSED_BRANCH_AGGREGATED = LIB_TOTAL_BRANCH - LIB_EXPECTED_COVERED_BRANCH_AGGREGATED
  }

  @get:Rule
  val rule =
    GradleRule.configure()
      .withMavenRepository {
        jar("com.google.truth:truth:0.44")
        jar("org.junit.platform:junit-platform-engine:1.13.3")
        jar("org.junit.platform:junit-platform-launcher:1.13.3")
        jar("org.jetbrains.kotlin:kotlin-stdlib:2.1.20")
        jar("com.test:custom-junit-engine:1.0")
          .addClasses(CustomJunitEngineForTesting::class.java, CustomTestDescriptor::class.java, CustomEngineDescriptor::class.java)
          .addTextFile("META-INF/services/org.junit.platform.engine.TestEngine", CustomJunitEngineForTesting::class.java.name)
      }
      .fromProject("reportAggregation") {
        androidApplication(":app") {
          android {
            namespace = "com.example.app"
            compileSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }

            installation { timeOutInMs = 30000 }

            defaultConfig {
              minSdk { version = release(24) }
              targetSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }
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

            testOptions.customSuites.create("first") {
              it.useJunitEngine.apply {
                inputs.add(AgpTestSuiteInputParameters.MERGED_MANIFEST)
                includeEngines.add("[engine:custom-junit-engine-for-tests]")
                enginesDependencies.add("com.android.tools.build:gradle-api:${Version.ANDROID_GRADLE_PLUGIN_VERSION}")
                enginesDependencies.add("org.junit.platform:junit-platform-launcher")
                enginesDependencies.add("com.test:custom-junit-engine:1.0")
                enginesDependencies.add("org.junit.platform:junit-platform-engine:1.13.3")
              }
              it.assets {}
              it.targetVariants.add("debug")
              it.targets.create("t1") {}
              it.targets.create("t2") {}
            }
          }

          files { add("src/first/testcase1.txt", "some content") }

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
        }

        androidLibrary(":lib") {
          android {
            namespace = "com.example.lib"

            compileSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }

            installation { timeOutInMs = 30000 }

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

            compileOptions {
              sourceCompatibility = JavaVersion.VERSION_17
              targetCompatibility = JavaVersion.VERSION_17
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
            kotlin { jvmToolchain(17) }
          }
        }

        androidLibrary(":lib2") {
          android {
            namespace = "com.example.lib2"

            compileSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }

            installation { timeOutInMs = 30000 }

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

            publishing { singleVariant("debug") }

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
            kotlin { jvmToolchain(17) }
          }
        }
        gradleProperties {
          add(BooleanOption.TEST_SUITE_SUPPORT, true)
          add(BooleanOption.REPORT_AGGREGATION_SUPPORT, true)
        }
      }

  private val gson = Gson()

  @Test
  fun testCollectDebugCoverage() {
    val build = rule.build
    build.executor.run(":app:testAllSuites")

    val appBuildDir = build.androidApplication(":app").buildDir.toFile()
    val coverageReportDir = FileUtils.join(appBuildDir, "reports", "testAllSuites", "coverage-report")
    val reportDataJs = File(coverageReportDir, "data/report-data.js")
    PathSubject.assertThat(reportDataJs).exists()

    val report = parseCoverageReportJs(reportDataJs)
    Truth.assertThat(report.modules.map { it.name }).containsExactly(":app")
    Truth.assertThat(report.modules.single().testSuiteCoverages.map { it.name })
      .containsExactly("Aggregated", "UnitTest", CONNECTED_TEST_TEST_SUITE_NAME)
    verifySuiteCoverage(
      report = report,
      modulePath = ":app",
      testSuiteName = "Aggregated",
      variantName = "debug",
      instructionCovered = APP_EXPECTED_COVERED_INSTRUCTION_AGGREGATED,
      instructionTotal = APP_TOTAL_INSTRUCTION,
      branchCovered = APP_EXPECTED_COVERED_BRANCH_AGGREGATED,
      branchTotal = APP_TOTAL_BRANCH,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":app",
      testSuiteName = "UnitTest",
      variantName = "debug",
      instructionCovered = APP_EXPECTED_COVERED_INSTRUCTION_UNIT_TEST,
      instructionTotal = APP_TOTAL_INSTRUCTION,
      branchCovered = APP_EXPECTED_COVERED_BRANCH_UNIT_TEST,
      branchTotal = APP_TOTAL_BRANCH,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":app",
      testSuiteName = CONNECTED_TEST_TEST_SUITE_NAME,
      variantName = "debug",
      instructionCovered = APP_EXPECTED_COVERED_INSTRUCTION_ANDROID_TEST,
      instructionTotal = APP_TOTAL_INSTRUCTION,
      branchCovered = APP_EXPECTED_COVERED_BRANCH_ANDROID_TEST,
      branchTotal = APP_TOTAL_BRANCH,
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
  fun testCollectDebugCoverageForLibraryModule() {
    val build = rule.build
    build.executor.run(":lib:testAllSuites")

    val libBuildDir = build.androidLibrary(":lib").buildDir.toFile()
    val reportDataJs = FileUtils.join(libBuildDir, "reports", "testAllSuites", "coverage-report", "data", "report-data.js")
    PathSubject.assertThat(reportDataJs).exists()

    val report = parseCoverageReportJs(reportDataJs)
    Truth.assertThat(report.modules.map { it.name }).containsExactly(":lib")
    Truth.assertThat(report.modules.single().testSuiteCoverages.map { it.name })
      .containsExactly("Aggregated", "UnitTest", CONNECTED_TEST_TEST_SUITE_NAME)
  }

  @Test
  fun testCollectDebugAggregatedCoverage() {
    val build = rule.build
    build.executor.run(":app:testAllSuitesWithDependencies")

    val appBuildDir = build.androidApplication(":app").buildDir.toFile()
    val coverageReportDir = FileUtils.join(appBuildDir, "reports", "testAllSuitesWithDependencies", "coverage-report")
    val reportDataJs = File(coverageReportDir, "data/report-data.js")
    PathSubject.assertThat(reportDataJs).exists()

    val report = parseCoverageReportJs(reportDataJs)
    Truth.assertThat(report.modules.map { it.name }).containsExactly(":app", ":lib", ":lib2")
    for (module in report.modules) {
      Truth.assertThat(module.testSuiteCoverages.map { it.name }).containsExactly("Aggregated", "UnitTest", CONNECTED_TEST_TEST_SUITE_NAME)
    }

    verifySuiteCoverage(
      report = report,
      modulePath = ":app",
      testSuiteName = "Aggregated",
      variantName = "debug",
      instructionCovered = APP_EXPECTED_COVERED_INSTRUCTION_AGGREGATED,
      instructionTotal = APP_TOTAL_INSTRUCTION,
      branchCovered = APP_EXPECTED_COVERED_BRANCH_AGGREGATED,
      branchTotal = APP_TOTAL_BRANCH,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":lib",
      testSuiteName = "Aggregated",
      variantName = "debug",
      instructionCovered = LIB_EXPECTED_COVERED_INSTRUCTION_AGGREGATED,
      instructionTotal = LIB_TOTAL_INSTRUCTION,
      branchCovered = LIB_EXPECTED_COVERED_BRANCH_AGGREGATED,
      branchTotal = LIB_TOTAL_BRANCH,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":lib2",
      testSuiteName = "Aggregated",
      variantName = "debug",
      instructionCovered = LIB_EXPECTED_COVERED_INSTRUCTION_AGGREGATED,
      instructionTotal = LIB_TOTAL_INSTRUCTION,
      branchCovered = LIB_EXPECTED_COVERED_BRANCH_AGGREGATED,
      branchTotal = LIB_TOTAL_BRANCH,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":app",
      testSuiteName = "UnitTest",
      variantName = "debug",
      instructionCovered = APP_EXPECTED_COVERED_INSTRUCTION_UNIT_TEST,
      instructionTotal = APP_TOTAL_INSTRUCTION,
      branchCovered = APP_EXPECTED_COVERED_BRANCH_UNIT_TEST,
      branchTotal = APP_TOTAL_BRANCH,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":app",
      testSuiteName = CONNECTED_TEST_TEST_SUITE_NAME,
      variantName = "debug",
      instructionCovered = APP_EXPECTED_COVERED_INSTRUCTION_ANDROID_TEST,
      instructionTotal = APP_TOTAL_INSTRUCTION,
      branchCovered = APP_EXPECTED_COVERED_BRANCH_ANDROID_TEST,
      branchTotal = APP_TOTAL_BRANCH,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":lib",
      testSuiteName = "UnitTest",
      variantName = "debug",
      instructionCovered = LIB_EXPECTED_COVERED_INSTRUCTION_UNIT_TEST,
      instructionTotal = LIB_TOTAL_INSTRUCTION,
      branchCovered = LIB_EXPECTED_COVERED_BRANCH_UNIT_TEST,
      branchTotal = LIB_TOTAL_BRANCH,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":lib",
      testSuiteName = CONNECTED_TEST_TEST_SUITE_NAME,
      variantName = "debug",
      instructionCovered = LIB_EXPECTED_COVERED_INSTRUCTION_ANDROID_TEST,
      instructionTotal = LIB_TOTAL_INSTRUCTION,
      branchCovered = LIB_EXPECTED_COVERED_BRANCH_ANDROID_TEST,
      branchTotal = LIB_TOTAL_BRANCH,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":lib2",
      testSuiteName = "UnitTest",
      variantName = "debug",
      instructionCovered = LIB_EXPECTED_COVERED_INSTRUCTION_UNIT_TEST,
      instructionTotal = LIB_TOTAL_INSTRUCTION,
      branchCovered = LIB_EXPECTED_COVERED_BRANCH_UNIT_TEST,
      branchTotal = LIB_TOTAL_BRANCH,
    )
    verifySuiteCoverage(
      report = report,
      modulePath = ":lib2",
      testSuiteName = CONNECTED_TEST_TEST_SUITE_NAME,
      variantName = "debug",
      instructionCovered = LIB_EXPECTED_COVERED_INSTRUCTION_ANDROID_TEST,
      instructionTotal = LIB_TOTAL_INSTRUCTION,
      branchCovered = LIB_EXPECTED_COVERED_BRANCH_ANDROID_TEST,
      branchTotal = LIB_TOTAL_BRANCH,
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

  @Test
  fun testCollectDebugAggregatedCoverageForLibraryModule() {
    val build = rule.build

    // Expect the build to fail
    val result = build.executor.expectFailure().run(":lib:testAllSuitesWithDependencies")

    // Assert that the failure reason is because the task was not found
    result.assertFailureMessage().contains("task 'testAllSuitesWithDependencies' not found in project ':lib'")
  }

  @Test
  fun testCollectDebugAggregatedCoverageForLibraryModuleWithPublicationEnabled() {
    val build = rule.build
    build.executor.run(":lib2:testAllSuitesWithDependencies")

    val lib2BuildDir = build.androidLibrary(":lib2").buildDir.toFile()
    val reportDataJs = FileUtils.join(lib2BuildDir, "reports", "testAllSuitesWithDependencies", "coverage-report", "data", "report-data.js")
    PathSubject.assertThat(reportDataJs).exists()

    val report = parseCoverageReportJs(reportDataJs)
    Truth.assertThat(report.modules.map { it.name }).containsExactly(":lib2")
    Truth.assertThat(report.modules.single().testSuiteCoverages.map { it.name })
      .containsExactly("Aggregated", "UnitTest", CONNECTED_TEST_TEST_SUITE_NAME)
  }

  @Test
  fun testCollectDebugCoverageWithCorruptedFile() {
    val build = rule.build { androidApplication(":app") { pluginCallbacks += CodeCoverageCollectionTaskCallback::class.java } }

    val result = build.executor.run(":app:testAllSuites")

    result.assertOutputContains("Unable to generate Jacoco XML report")
    result.assertTask(":app:testAllSuites").didWork()
  }

  @Test
  fun testCollectDebugCoverageWarnsWhenJacocoVersionMismatch() {
    val build = rule.build { gradleProperties { add(StringOption.JACOCO_TOOL_VERSION, "0.8.12") } }

    val result = build.executor.run(":app:testAllSuites")

    result.assertOutputContains(
      "Cannot generate coverage report for :app (variant 'debug'). Please ensure a single Jacoco version is configured."
    )
    result.assertTask(":app:testAllSuites").didWork()
    val appBuildDir = build.androidApplication(":app").buildDir.toFile()
    PathSubject.assertThat(FileUtils.join(appBuildDir, "reports", "testAllSuites", "coverage-report", "index.html")).doesNotExist()
  }

  @Test
  fun testCollectDebugCoverageWithTestSuites() {
    val build = rule.build

    val result = build.executor.run(":app:testAllSuites")

    Truth.assertThat(result.didWorkTasks).contains(":app:testDebugFirstT1TestSuite")
    Truth.assertThat(result.didWorkTasks).contains(":app:testDebugFirstT2TestSuite")
  }

  class CodeCoverageCollectionTaskCallback : GenericCallback {
    override fun handleProject(project: Project) {
      project.tasks.withType(com.android.build.gradle.tasks.factory.AndroidUnitTest::class.java).configureEach { task ->
        task.doLast {
          val coverageFile = task.jacocoCoverageOutputFile.orNull?.asFile
          if (coverageFile?.exists() == true) {
            coverageFile.writeText("CORRUPTED")
          }
        }
      }
    }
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
    Truth.assertThat(variant.instruction.covered).isEqualTo(instructionCovered)
    Truth.assertThat(variant.instruction.total).isEqualTo(instructionTotal)
    Truth.assertThat(variant.branch.covered).isEqualTo(branchCovered)
    Truth.assertThat(variant.branch.total).isEqualTo(branchTotal)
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
    Truth.assertThat(resolvedPaths).containsExactly(expectedSourcePath)
    PathSubject.assertThat(File(coverageReportDir, "sourcefiles/$expectedSourcePath.json.js")).exists()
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
}

class CustomEngineDescriptor(uniqueId: UniqueId) : AbstractTestDescriptor(uniqueId, "Custom Engine Root") {
  override fun getType(): TestDescriptor.Type = TestDescriptor.Type.CONTAINER
}

class CustomTestDescriptor(uniqueId: UniqueId, testDescriptor: String) : AbstractTestDescriptor(uniqueId, testDescriptor) {
  override fun getType(): TestDescriptor.Type = TestDescriptor.Type.TEST
}

class CustomJunitEngineForTesting : TestEngine {

  override fun getId(): String {
    return "[engine:custom-junit-engine-for-tests]"
  }

  override fun discover(discoveryRequest: EngineDiscoveryRequest, uniqueId: UniqueId): TestDescriptor {
    val engineDescriptor = CustomEngineDescriptor(uniqueId)

    val testId = uniqueId.append("test", "some-test")
    val testDescriptor = CustomTestDescriptor(testId, "testFunctionName")
    engineDescriptor.addChild(testDescriptor)

    return engineDescriptor
  }

  override fun execute(request: ExecutionRequest) {
    val listener: EngineExecutionListener = request.engineExecutionListener
    val rootDescriptor = request.rootTestDescriptor

    listener.executionStarted(rootDescriptor)

    for (testDescriptor in rootDescriptor.children) {
      listener.executionStarted(testDescriptor)
      val testResult =
        try {
          val testSucceeded = System.getenv("CUSTOM_ENGINE_SUCCEED")?.toBoolean() ?: true
          if (testSucceeded) {
            TestExecutionResult.successful()
          } else {
            TestExecutionResult.failed(Exception("Test failed"))
          }
        } catch (t: Throwable) {
          TestExecutionResult.failed(t)
        }
      listener.executionFinished(testDescriptor, testResult)
    }

    listener.executionFinished(rootDescriptor, TestExecutionResult.successful())
  }
}
