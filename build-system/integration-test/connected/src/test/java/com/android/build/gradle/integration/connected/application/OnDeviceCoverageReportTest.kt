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
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.GradleBuildDefinition
import com.android.build.gradle.integration.common.fixture.project.plugins.ApplicationComponentCallback
import com.android.build.gradle.integration.connected.utils.getEmulator
import com.android.build.gradle.options.BooleanOption
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.CONNECTED_TEST_TEST_SUITE_NAME
import com.android.testutils.truth.PathSubject.assertThat
import com.android.utils.FileUtils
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
 * Integration test for the unified coverage reports of `testAllSuites` and `testAllSuitesWithDependencies` when device tests collect
 * coverage with the on-device agent (`android.experimental.androidTest.coverage.useOnDeviceAgent`) instead of offline JaCoCo.
 *
 * The agent counts dex instructions where JaCoCo counts bytecode instructions, so unlike [CodeCoverageReportTest] this test checks which
 * suites cover what, not exact counts.
 */
@RunWith(Parameterized::class)
class OnDeviceCoverageReportTest(val runWithBuiltInPlatform: Boolean) {

  companion object {
    @ClassRule @JvmField val emulator: ExternalResource = getEmulator()

    @JvmStatic
    @Parameterized.Parameters(name = "runWithBuiltInPlatform={0}")
    fun parameters(): Collection<Array<Any>> = listOf(arrayOf(false), arrayOf(true))

    private const val DEVICE_SUITE = "deviceSuite"

    /** Below 24, so that d8 moves the default methods of interfaces to companion classes, such as `Greeter$-CC`. */
    private const val MIN_SDK = 21
  }

  @get:Rule
  val rule =
    GradleRule.fromProject("reportAggregation", "reportAggregation") {
      androidApplication(":app") {
        android {
          namespace = "com.example.app"
          compileSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }
          defaultConfig {
            minSdk { version = release(MIN_SDK) }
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
          // A device test suite that only covers the "subtract" branch of AppKotlinClass.calculate(), and creates an Item with its
          // default id.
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
          "src/$DEVICE_SUITE/kotlin/com/example/app/SubtractTest.kt",
          """
          package com.example.app

          import androidx.test.ext.junit.runners.AndroidJUnit4
          import org.junit.Assert.assertEquals
          import org.junit.Test
          import org.junit.runner.RunWith

          @RunWith(AndroidJUnit4::class)
          class SubtractTest {
              @Test
              fun subtract() {
                  assertEquals(1, AppKotlinClass().calculate(3, 2, "subtract"))
              }
          }
          """
            .trimIndent(),
        )
        // Kotlin compiles the default id into a synthetic constructor for default arguments.
        files.add(
          "src/main/java/com/example/app/Item.kt",
          """
          package com.example.app

          import java.util.UUID

          class Item(val id: String = UUID.randomUUID().toString(), val amount: Int)
          """
            .trimIndent(),
        )
        files.add(
          "src/$DEVICE_SUITE/kotlin/com/example/app/ItemTest.kt",
          """
          package com.example.app

          import androidx.test.ext.junit.runners.AndroidJUnit4
          import org.junit.Assert.assertEquals
          import org.junit.Test
          import org.junit.runner.RunWith

          @RunWith(AndroidJUnit4::class)
          class ItemTest {
              @Test
              fun defaultId() {
                  val item = Item(amount = 5)
                  assertEquals(5, item.amount)
                  assertEquals(36, item.id.length)
              }
          }
          """
            .trimIndent(),
        )
        // The tests never load NeverUsed.
        files.add(
          "src/main/java/com/example/app/NeverUsed.kt",
          """
          package com.example.app

          class NeverUsed {
              fun value() = 42
          }
          """
            .trimIndent(),
        )
        // Classes that the app compiles outside its namespace. The tests never load OutsideNeverUsed.
        files.add(
          "src/main/java/com/example/other/Outside.kt",
          """
          package com.example.other

          class Outside {
              fun value() = 7
          }
          """
            .trimIndent(),
        )
        files.add(
          "src/main/java/com/example/other/OutsideNeverUsed.kt",
          """
          package com.example.other

          class OutsideNeverUsed {
              fun value() = 42
          }
          """
            .trimIndent(),
        )
        // d8 moves the code of greet() to Greeter$-CC, and gives EnglishGreeter a method that calls it.
        files.add(
          "src/main/java/com/example/app/Greeter.java",
          """
          package com.example.app;

          public interface Greeter {
              default String greet(String name) {
                  return "Hello, " + name;
              }
          }
          """
            .trimIndent(),
        )
        files.add(
          "src/main/java/com/example/app/EnglishGreeter.java",
          """
          package com.example.app;

          public class EnglishGreeter implements Greeter {}
          """
            .trimIndent(),
        )
        for ((sourceSet, testClass) in
          listOf("$DEVICE_SUITE/kotlin" to "ClassListTest", "androidTest/java" to "ClassListInstrumentedTest")) {
          files.add(
            "src/$sourceSet/com/example/app/$testClass.kt",
            """
            package com.example.app

            import androidx.test.ext.junit.runners.AndroidJUnit4
            import com.example.other.Outside
            import org.junit.Assert.assertEquals
            import org.junit.Test
            import org.junit.runner.RunWith

            @RunWith(AndroidJUnit4::class)
            class $testClass {
                @Test
                fun outside() {
                    assertEquals(7, Outside().value())
                }

                @Test
                fun greet() {
                    assertEquals("Hello, Ada", EnglishGreeter().greet("Ada"))
                }
            }
            """
              .trimIndent(),
          )
        }
      }
      androidLibrary(":lib") {
        android {
          namespace = "com.example.lib"
          compileSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }
          defaultConfig {
            minSdk { version = release(MIN_SDK) }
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
        add(BooleanOption.ENABLE_ON_THE_FLY_CODE_COVERAGE, true)
        add(BooleanOption.ANDROID_BUILTIN_TEST_PLATFORM, runWithBuiltInPlatform)
      }
    }

  private val gson = Gson()

  @Test
  fun testAllSuitesReportsOnDeviceCoverage() {
    rule.build.executor.run(":app:testAllSuites")

    val report = coverageReport(":app", "testAllSuites")
    val app = report.modules.single { it.name == ":app" }

    // Every suite has its own row, and "Aggregated" includes the coverage of the device tests.
    val unitTest = app.coveredInstructions("UnitTest")
    val androidTest = app.coveredInstructions(CONNECTED_TEST_TEST_SUITE_NAME)
    val deviceSuite = app.coveredInstructions(DEVICE_SUITE)
    assertThat(unitTest).isGreaterThan(0)
    assertThat(androidTest).isGreaterThan(0)
    assertThat(deviceSuite).isGreaterThan(0)
    assertThat(app.coveredInstructions("Aggregated")).isGreaterThan(unitTest)

    // Only the device suite runs the "subtract" branch: it is covered in the suite's row and in "Aggregated".
    val subtractLine =
      sourceFileReport(":app", "testAllSuites", app, "AppKotlinClass").linesCoverages.single { "return n1-n2" in it.lineText }
    assertThat(subtractLine.coveredInstructions("UnitTest")).isEqualTo(0)
    assertThat(subtractLine.coveredInstructions(DEVICE_SUITE)).isGreaterThan(0)
    assertThat(subtractLine.coveredInstructions("Aggregated")).isGreaterThan(0)

    // The device suite runs the synthetic constructor of Item for its default id, which the agent instruments too, so "Aggregated" doesn't
    // count it as missed.
    val item = app.packages.flatMap { it.classes }.single { it.name == "Item" }
    assertThat(item.missedInstructions("Aggregated")).isEqualTo(0)

    // The tests never load NeverUsed, but the device suite still reports it, with no coverage.
    val neverUsed = app.packages.flatMap { it.classes }.single { it.name == "NeverUsed" }.instructions(DEVICE_SUITE)
    assertThat(neverUsed.covered).isEqualTo(0)
    assertThat(neverUsed.total).isGreaterThan(0)

    // The suite's own report, and androidTest's on the built-in test platform, are built from the on-device data too.
    val appBuildDir = rule.build.subProject(":app").buildDir.toFile()
    assertThat(appBuildDir.resolve("reports/coverage/testSuites/$DEVICE_SUITE/debug/t1/index.html")).exists()
    if (runWithBuiltInPlatform) {
      assertThat(appBuildDir.resolve("reports/coverage/testSuites/$CONNECTED_TEST_TEST_SUITE_NAME/debug/connected/index.html")).exists()
    }
  }

  @Test
  fun testAllSuitesReportsTheClassesOfTheClassList() {
    rule.build.executor.run(":app:testAllSuites")

    val app = coverageReport(":app", "testAllSuites").modules.single { it.name == ":app" }
    val classes = app.packages.flatMap { it.classes }
    for (testSuite in listOf(DEVICE_SUITE, CONNECTED_TEST_TEST_SUITE_NAME)) {
      // AGP passes the classes that the app compiles to the agent, which instruments them even outside the namespace of the app.
      assertThat(classes.single { it.name == "Outside" }.instructions(testSuite).covered).isGreaterThan(0)
      // The agent reports the classes of the list that never load, with no coverage.
      val outsideNeverUsed = classes.single { it.name == "OutsideNeverUsed" }.instructions(testSuite)
      assertThat(outsideNeverUsed.covered).isEqualTo(0)
      assertThat(outsideNeverUsed.total).isGreaterThan(0)
      // It instruments the companion class of a listed interface, which has the code of its default method, as it does with the prefix.
      assertThat(classes.single { it.name == "Greeter\$-CC" }.instructions(testSuite).covered).isGreaterThan(0)
    }
  }

  @Test
  fun testAllSuitesWithDependenciesReportsOnDeviceCoverage() {
    rule.build.executor.run(":app:testAllSuitesWithDependencies")

    val report = coverageReport(":app", "testAllSuitesWithDependencies")
    assertThat(report.modules.map { it.name }).containsExactly(":app", ":lib")
    for (module in report.modules) {
      val unitTest = module.coveredInstructions("UnitTest")
      assertThat(module.coveredInstructions(CONNECTED_TEST_TEST_SUITE_NAME)).isGreaterThan(0)
      assertThat(module.coveredInstructions("Aggregated")).isGreaterThan(unitTest)
    }
  }

  @Test
  fun testAllSuitesReportsWhatTheTargetsOfADeviceSuiteCoverTogether() {
    // The device suite gets a second target. Each target only runs the test of one branch of AppKotlinClass.calculate(), in its own test
    // run, whose agent numbers the blocks on its own.
    val build = rule.build {
      androidApplication(":app") {
        pluginCallbacks += RunOneBranchOnEachTargetCallback::class.java
        android { testOptions.customSuites.named(DEVICE_SUITE) { suite -> suite.targets.create("t2") {} } }
        files.add(
          "src/$DEVICE_SUITE/kotlin/com/example/app/AddTest.kt",
          """
          package com.example.app

          import androidx.test.ext.junit.runners.AndroidJUnit4
          import org.junit.Assert.assertEquals
          import org.junit.Test
          import org.junit.runner.RunWith

          @RunWith(AndroidJUnit4::class)
          class AddTest {
              @Test
              fun add() {
                  assertEquals(5, AppKotlinClass().calculate(3, 2, "add"))
              }
          }
          """
            .trimIndent(),
        )
      }
    }

    val result = build.executor.run(":app:testAllSuites")
    result.assertOutputDoesNotContain("Unable to generate")

    val app = build.subProject(":app")
    val sourceLines = app.resolve("src/main/java/com/example/app/AppKotlinClass.kt").toFile().readLines()
    val addLine = sourceLines.indexOfFirst { "return n1+n2" in it } + 1
    val subtractLine = sourceLines.indexOfFirst { "return n1-n2" in it } + 1
    val appBuildDir = app.buildDir.toFile()

    // The report of each target only has the branch that the target ran.
    val t1 = AppKotlinClassCoverage(appBuildDir.resolve("reports/coverage/testSuites/$DEVICE_SUITE/debug/t1/report.xml"))
    val t2 = AppKotlinClassCoverage(appBuildDir.resolve("reports/coverage/testSuites/$DEVICE_SUITE/debug/t2/report.xml"))
    assertThat(t1.coveredLines).contains(subtractLine)
    assertThat(t1.coveredLines).doesNotContain(addLine)
    assertThat(t2.coveredLines).contains(addLine)
    assertThat(t2.coveredLines).doesNotContain(subtractLine)
    for (target in listOf(t1, t2)) {
      assertThat(target.classInstructions).isEqualTo(target.lineInstructions)
    }

    // The test suite has a single XML report, of what the two targets cover together.
    val collectedReports = appBuildDir.resolve("intermediates/code_coverage_data/global/testResultsCollectionDebug")
    assertThat(collectedReports.list()?.filter { "DeviceSuite" in it }).containsExactly("debugAppDeviceSuiteXmlReport.xml")
    val suite = AppKotlinClassCoverage(collectedReports.resolve("debugAppDeviceSuiteXmlReport.xml"))
    assertThat(suite.coveredLines).containsAtLeast(addLine, subtractLine)
    assertThat(suite.classInstructions.covered).isGreaterThan(maxOf(t1.classInstructions.covered, t2.classInstructions.covered))
    assertThat(suite.classInstructions.total).isEqualTo(t1.classInstructions.total)
    // The counters of the class are those of its lines, as in the report of a single run that takes both branches.
    assertThat(suite.classInstructions).isEqualTo(suite.lineInstructions)

    // The coverage report of testAllSuites shows the same for the test suite.
    val appReport = coverageReport(":app", "testAllSuites").modules.single { it.name == ":app" }
    val appKotlinClass = appReport.packages.flatMap { it.classes }.single { it.name == "AppKotlinClass" }
    assertThat(appKotlinClass.instructions(DEVICE_SUITE)).isEqualTo(suite.classInstructions)
    val reportLines = sourceFileReport(":app", "testAllSuites", appReport, "AppKotlinClass").linesCoverages
    assertThat(reportLines.single { "return n1+n2" in it.lineText }.coveredInstructions(DEVICE_SUITE)).isGreaterThan(0)
    assertThat(reportLines.single { "return n1-n2" in it.lineText }.coveredInstructions(DEVICE_SUITE)).isGreaterThan(0)
  }

  /** Runs the test of a different branch of `AppKotlinClass.calculate()` on each of the targets `t1` and `t2` of the device suite. */
  class RunOneBranchOnEachTargetCallback : ApplicationComponentCallback {
    override fun handleExtension(project: Project, androidComponents: ApplicationAndroidComponentsExtension) {
      androidComponents.finalizeDsl { extension ->
        val targets = extension.testOptions.customSuites.getByName(DEVICE_SUITE).targets
        targets.getByName("t1").configureTestTasks { filter.includeTestsMatching("com.example.app.SubtractTest") }
        targets.getByName("t2").configureTestTasks { filter.includeTestsMatching("com.example.app.AddTest") }
      }
    }
  }

  /** The coverage of `AppKotlinClass` in an XML report, from the counters of the class and from the lines of its source file. */
  private class AppKotlinClassCoverage(xmlReport: File) {
    val classInstructions: CoverageInfo
    val lineInstructions: CoverageInfo
    val coveredLines: Set<Int>

    init {
      assertThat(xmlReport).exists()
      val docFactory = DocumentBuilderFactory.newInstance()
      docFactory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
      val report = docFactory.newDocumentBuilder().parse(xmlReport).documentElement
      val classCounter =
        report
          .elements("class")
          .single { it.getAttribute("name") == "com/example/app/AppKotlinClass" }
          .childElements("counter")
          .single { it.getAttribute("type") == "INSTRUCTION" }
      val covered = classCounter.getAttribute("covered").toInt()
      classInstructions = CoverageInfo(covered, covered + classCounter.getAttribute("missed").toInt())
      val lines = report.elements("sourcefile").single { it.getAttribute("name") == "AppKotlinClass.kt" }.childElements("line")
      val coveredInstructions = lines.sumOf { it.getAttribute("ci").toInt() }
      lineInstructions = CoverageInfo(coveredInstructions, coveredInstructions + lines.sumOf { it.getAttribute("mi").toInt() })
      coveredLines = lines.filter { it.getAttribute("ci").toInt() > 0 }.map { it.getAttribute("nr").toInt() }.toSet()
    }

    private fun Element.elements(tagName: String): List<Element> =
      getElementsByTagName(tagName).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

    private fun Element.childElements(tagName: String): List<Element> =
      (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }.filter { it.tagName == tagName }
  }

  private fun reportDir(modulePath: String, taskName: String): File {
    val buildDir = rule.build.subProject(modulePath).buildDir.toFile()
    return FileUtils.join(buildDir, "reports", taskName, "coverage-report")
  }

  private fun coverageReport(modulePath: String, taskName: String): CoverageReport {
    val reportData = File(reportDir(modulePath, taskName), "data/report-data.js")
    assertThat(reportData).exists()
    return gson.fromJson(reportData.readText().removePrefix("const fullReport = ").removeSuffix(";"), CoverageReport::class.java)
  }

  private fun sourceFileReport(modulePath: String, taskName: String, module: ModuleReport, className: String): SourceFileReport {
    // Every XML report of the variant adds the source file path of the class again, so take the first one.
    val path =
      module.packages.flatMap { it.classes }.first { it.name == className }.variantSourceFilePaths.first { it.variantName == "debug" }.path
    val sourceFile = File(reportDir(modulePath, taskName), "sourcefiles/$path.json.js")
    assertThat(sourceFile).exists()
    return gson.fromJson(sourceFile.readText().substringAfterLast("= ").removeSuffix(";"), SourceFileReport::class.java)
  }

  private fun ModuleReport.coveredInstructions(testSuite: String): Int =
    testSuiteCoverages.single { it.name == testSuite }.variantCoverages.single { it.name == "debug" }.instruction.covered

  private fun ClassReport.missedInstructions(testSuite: String): Int = instructions(testSuite).let { it.total - it.covered }

  private fun ClassReport.instructions(testSuite: String): CoverageInfo =
    testSuiteCoverages.single { it.name == testSuite }.variantCoverages.single { it.name == "debug" }.instruction

  private fun LineCoverage.coveredInstructions(testSuite: String): Int =
    variantCoverageDetails
      .filter { it.variantName == "debug" }
      .flatMap { it.testSuiteCoverages }
      .filter { it.testSuiteName == testSuite }
      .maxOfOrNull { it.variantCoverage.instruction.covered } ?: 0

  // --- Data classes for parsing the JSON of the report ---

  data class CoverageReport(val name: String, val modules: List<ModuleReport>)

  data class ModuleReport(val name: String, val testSuiteCoverages: List<TestSuiteReportCoverage>, val packages: List<PackageReport>)

  data class TestSuiteReportCoverage(val name: String, val variantCoverages: List<VariantCoverage>)

  data class PackageReport(val name: String, val classes: List<ClassReport>)

  data class ClassReport(
    val name: String,
    val variantSourceFilePaths: List<VariantSourceFilePath>,
    val testSuiteCoverages: List<TestSuiteReportCoverage>,
  )

  data class VariantSourceFilePath(val variantName: String, val path: String)

  data class VariantCoverage(val name: String, val instruction: CoverageInfo)

  data class CoverageInfo(val covered: Int, val total: Int)

  data class SourceFileReport(val linesCoverages: List<LineCoverage>)

  data class LineCoverage(val lineNumber: Int, val lineText: String, val variantCoverageDetails: List<VariantCoverageDetails>)

  data class VariantCoverageDetails(val variantName: String, val testSuiteCoverages: List<LineTestSuiteCoverage>)

  data class LineTestSuiteCoverage(val testSuiteName: String, val variantCoverage: VariantCoverage)
}
