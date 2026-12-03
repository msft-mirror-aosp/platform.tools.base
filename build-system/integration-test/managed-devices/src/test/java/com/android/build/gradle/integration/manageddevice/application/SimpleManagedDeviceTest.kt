package com.android.build.gradle.integration.manageddevice.application

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.gradle.integration.common.fixture.GradleTaskExecutor
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.plugins.GenericCallback
import com.android.build.gradle.integration.manageddevice.utils.CustomAndroidSdkRule
import com.android.build.gradle.integration.manageddevice.utils.CustomAndroidSdkRule.Companion.withCustomAndroidSdk
import com.android.build.gradle.integration.manageddevice.utils.CustomAndroidSdkRule.Companion.withCustomSdkDir
import com.android.build.gradle.integration.manageddevice.utils.simpleGMDProject
import com.android.build.gradle.options.BooleanOption
import com.android.build.gradle.options.IntegerOption
import com.android.testutils.truth.PathSubject.assertThat
import com.android.utils.FileUtils
import com.google.common.truth.Truth
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.pathString
import org.gradle.api.Project
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.w3c.dom.Element

@RunWith(Parameterized::class)
class SimpleManagedDeviceTest(val runWithBuiltInPlatform: Boolean) {

  @get:Rule val customAndroidSdkRule = CustomAndroidSdkRule()

  val ruleBuilder = GradleRule.configure().withCustomSdkDir(customAndroidSdkRule)

  @get:Rule
  val rule = ruleBuilder.from {
    simpleGMDProject()
    gradleProperties { add(BooleanOption.ANDROID_BUILTIN_TEST_PLATFORM, runWithBuiltInPlatform) }
    androidApplication { pluginCallbacks += ConfigureTestTaskCallback::class.java }
  }

  private val executor: GradleTaskExecutor
    get() = rule.build.executor.withCustomAndroidSdk(customAndroidSdkRule).withEnableInfoLogging(false)

  class ConfigureTestTaskCallback : GenericCallback {
    override fun handleProject(project: Project) {
      val androidComponents = project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
      androidComponents.onVariants(androidComponents.selector().withName("debug")) { variant ->
        project.tasks.withType(org.gradle.api.tasks.testing.Test::class.java).configureEach { task ->
          if (task.name.contains(variant.name, ignoreCase = true)) {
            task.testLogging.apply {
              events("passed", "skipped", "failed")
              showStandardStreams = true
              showExceptions = true
              exceptionFormat = TestExceptionFormat.FULL
              showCauses = true
              showStackTraces = true
            }
          }
        }
      }
    }
  }

  private fun assertTestReportExists() {
    val reportDir =
      File(
        FileUtils.join(rule.build.androidApplication().buildDir.pathString, "reports", "androidTests", "managedDevice", "debug", "device1")
      )
    assertThat(File(reportDir, "index.html")).exists()
    if (!runWithBuiltInPlatform) {
      assertThat(File(reportDir, "com.example.android.kotlin.html")).exists()
      assertThat(File(reportDir, "com.example.android.kotlin.ExampleInstrumentedTest.html")).exists()
    }

    val mergedTestReportDir =
      File(
        FileUtils.join(
          rule.build.androidApplication().buildDir.pathString,
          "reports",
          "androidTests",
          "managedDevice",
          "debug",
          "allDevices",
        )
      )
    assertThat(File(mergedTestReportDir, "index.html")).exists()
    if (!runWithBuiltInPlatform) {
      assertThat(File(mergedTestReportDir, "com.example.android.kotlin.html")).exists()
      assertThat(File(mergedTestReportDir, "com.example.android.kotlin.ExampleInstrumentedTest.html")).exists()
    }
  }

  private fun verifyMetadataInjected(enabled: Boolean) {
    val reportDir =
      File(
        FileUtils.join(rule.build.androidApplication().buildDir.pathString, "reports", "androidTests", "managedDevice", "debug", "device1")
      )
    assertThat(File(reportDir, "index.html")).exists()

    val aggregationActive = enabled || runWithBuiltInPlatform

    if (aggregationActive) {
      assertThat(File(reportDir, "data.js")).exists()
      assertThat(File(reportDir, "script.js")).exists()
      assertThat(File(reportDir, "styles.css")).exists()
      assertThat(File(reportDir, "com.example.android.kotlin.html")).doesNotExist()

      val dataJsContent = File(reportDir, "data.js").readText()
      Truth.assertThat(dataJsContent).contains("const TEST_DATA_SOURCE = ")
      Truth.assertThat(dataJsContent).contains("\"testSuites\"")
      Truth.assertThat(dataJsContent).contains("\"androidTest\"")
      Truth.assertThat(dataJsContent).contains("\"variants\"")
      Truth.assertThat(dataJsContent).contains("\"debug\"")
      Truth.assertThat(dataJsContent).contains("\"name\":\":app\"")
      Truth.assertThat(dataJsContent).contains("\"name\":\"useAppContext\"")
    } else {
      assertThat(File(reportDir, "com.example.android.kotlin.html")).exists()
      assertThat(File(reportDir, "com.example.android.kotlin.ExampleInstrumentedTest.html")).exists()
    }

    val mergedTestReportDir =
      File(
        FileUtils.join(
          rule.build.androidApplication().buildDir.pathString,
          "reports",
          "androidTests",
          "managedDevice",
          "debug",
          "allDevices",
        )
      )
    assertThat(File(mergedTestReportDir, "index.html")).exists()
    if (enabled) {
      assertThat(File(mergedTestReportDir, "data.js")).exists()
      assertThat(File(mergedTestReportDir, "script.js")).exists()
      assertThat(File(mergedTestReportDir, "styles.css")).exists()
      assertThat(File(mergedTestReportDir, "com.example.android.kotlin.html")).doesNotExist()
    } else {
      assertThat(File(mergedTestReportDir, "com.example.android.kotlin.html")).exists()
      assertThat(File(mergedTestReportDir, "com.example.android.kotlin.ExampleInstrumentedTest.html")).exists()
    }
  }

  private fun assertTestPassedInReport() {
    val xmlDir = File(rule.build.androidApplication().buildDir.pathString, "outputs/androidTest-results/managedDevice/debug/device1")
    val xmlFiles =
      xmlDir.walkTopDown().filter { file -> file.isFile && file.name.startsWith("TEST-device1") && file.name.endsWith(".xml") }.toList()
    Truth.assertThat(xmlFiles).isNotEmpty()

    val testPassed = xmlFiles.any { file ->
      val content = file.readText()
      content.contains("""<testcase name="useAppContext" classname="com.example.android.kotlin.ExampleInstrumentedTest"""") &&
        content.contains("""failures="0"""") &&
        content.contains("""errors="0"""")
    }
    Truth.assertWithMessage("useAppContext test case not found or failed in XML reports").that(testPassed).isTrue()
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "runWithBuiltInPlatform={0}")
    fun parameters(): Collection<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
  }

  @Test
  fun runBasicManagedDevice() {
    // The report checks below are for the legacy report format, which is only generated when report aggregation is disabled.
    val result =
      executor.withEnableInfoLogging(true).with(BooleanOption.REPORT_AGGREGATION_SUPPORT, false).run(":app:device1DebugAndroidTest")

    assertTestReportExists()
    assertTestPassedInReport()
    verifyMetadataInjected(enabled = false)
  }

  @Test
  fun runBasicManagedDeviceWithReportAggregation() {
    val result = executor.with(BooleanOption.REPORT_AGGREGATION_SUPPORT, true).run(":app:device1DebugAndroidTest")

    verifyMetadataInjected(enabled = true)
  }

  @Test
  fun runBasicManagedDeviceWithSharding() {
    rule.build
      .androidApplication()
      .files
      .update("src/androidTest/java/com/example/android/kotlin/InstrumentedTest.kt")
      .replaceWith(
        // language=kotlin
        """
        package com.example.android.kotlin

        import androidx.test.ext.junit.runners.AndroidJUnit4
        import org.junit.Test
        import org.junit.runner.RunWith

        @RunWith(AndroidJUnit4::class)
        class ExampleInstrumentedTest {
            @Test
            fun useAppContext() {}

            @Test
            fun useAppContext1() {}

            @Test
            fun useAppContext2() {}
        }
        """
          .trimIndent()
      )

    // The report checks below are for the legacy report format, which is only generated when report aggregation is disabled.
    val result =
      executor
        .with(IntegerOption.MANAGED_DEVICE_SHARD_POOL_SIZE, 2)
        .with(BooleanOption.REPORT_AGGREGATION_SUPPORT, false)
        .run(":app:device1DebugAndroidTest")

    assertTestReportExists()
    assertTestPassedInReport()

    result.assertOutputContains("device1_0")
    result.assertOutputContains("device1_1")

    val xmlDir = File(rule.build.androidApplication().buildDir.pathString, "outputs/androidTest-results/managedDevice/debug/device1")
    val shard0Xml = File(xmlDir, "TEST-device1_0.xml")
    val shard1Xml = File(xmlDir, "TEST-device1_1.xml")
    assertThat(shard0Xml).exists()
    assertThat(shard1Xml).exists()

    val testcaseRegex = Regex("""<testcase\s+name="([^"]+)"""")
    val shard0Tests = testcaseRegex.findAll(shard0Xml.readText()).map { it.groupValues[1] }.toList()
    val shard1Tests = testcaseRegex.findAll(shard1Xml.readText()).map { it.groupValues[1] }.toList()

    Truth.assertThat(shard0Tests).isNotEmpty()
    Truth.assertThat(shard1Tests).isNotEmpty()
    Truth.assertThat(shard0Tests + shard1Tests).containsExactly("useAppContext", "useAppContext1", "useAppContext2")
  }

  @Test
  fun runFailingManagedDeviceTestWithContinue() {
    rule.build
      .androidApplication()
      .files
      .add(
        "src/androidTest/java/com/example/android/kotlin/FailingInstrumentedTest.kt",
        // language=kotlin
        """
        package com.example.android.kotlin

        import androidx.test.ext.junit.runners.AndroidJUnit4
        import org.junit.Assert.fail
        import org.junit.Test
        import org.junit.runner.RunWith

        @RunWith(AndroidJUnit4::class)
        class FailingInstrumentedTest {
            @Test
            fun testFailure() {
                fail("This test is supposed to fail")
            }
        }
        """
          .trimIndent(),
      )

    // With --continue, the failing managed device test doesn't prevent the report from being generated, and testAllSuites then fails
    // because the report contains a failing test. There is no connected device, so the connected test task, which also contributes to the
    // report, is excluded.
    val result =
      executor
        .with(BooleanOption.REPORT_AGGREGATION_SUPPORT, true)
        .withArguments(listOf("--continue", "-x", ":app:connectedDebugAndroidTest"))
        .expectFailure()
        .run(":app:testAllSuites")

    Truth.assertThat(result.failedTasks).containsExactly(":app:device1DebugAndroidTest", ":app:testAllSuites")
    Truth.assertThat(result.didWorkTasks).contains(":app:testResultsCollectionDebug")
    result.assertErrorContains("reports/testAllSuites/test-report/index.html")

    val reportDir = FileUtils.join(rule.build.androidApplication().buildDir.toFile(), "reports", "testAllSuites", "test-report")
    assertThat(File(reportDir, "index.html")).exists()
    val dataJsContent = File(reportDir, "data.js").readText()
    Truth.assertThat(dataJsContent).contains("\"name\":\"useAppContext\"")
    Truth.assertThat(dataJsContent).contains("\"name\":\"testFailure\"")
  }

  @Test
  fun runManagedDeviceCoverageInTestAllSuites() {
    rule.build.androidApplication().reconfigure {
      android.buildTypes.apply { named("debug") { it.enableAndroidTestCoverage = true } }
      files {
        add(
          "src/main/java/com/example/android/kotlin/ManagedDeviceCoverageSample.kt",
          // language=kotlin
          """
          package com.example.android.kotlin

          class ManagedDeviceCoverageSample {
            fun coveredMethod(): Int = 42
          }
          """
            .trimIndent(),
        )
        update("src/androidTest/java/com/example/android/kotlin/InstrumentedTest.kt")
          .replaceWith(
            // language=kotlin
            """
            package com.example.android.kotlin

            import androidx.test.ext.junit.runners.AndroidJUnit4
            import org.junit.Assert.assertEquals
            import org.junit.Test
            import org.junit.runner.RunWith

            @RunWith(AndroidJUnit4::class)
            class ExampleInstrumentedTest {
                @Test
                fun useAppContext() {
                    assertEquals(42, ManagedDeviceCoverageSample().coveredMethod())
                }
            }
            """
              .trimIndent()
          )
      }
    }

    val result =
      executor
        .with(BooleanOption.REPORT_AGGREGATION_SUPPORT, true)
        .withArguments(listOf("-x", ":app:connectedDebugAndroidTest"))
        .run(":app:testAllSuites")

    Truth.assertThat(result.didWorkTasks).containsAtLeast(":app:device1DebugAndroidTest", ":app:testResultsCollectionDebug")

    val appBuildDir = rule.build.androidApplication().buildDir.toFile()
    val metadataFile =
      FileUtils.join(
        appBuildDir,
        "intermediates",
        "test_suite_code_coverage",
        "debug",
        "device1DebugAndroidTest",
        "testSuiteName",
        "androidTest",
        "testTarget",
        "device1",
        "metadata.txt",
      )
    assertThat(metadataFile).exists()
    val metadataContent = metadataFile.readText()
    Truth.assertThat(metadataContent).contains("modulePath=:app")
    Truth.assertThat(metadataContent).contains("testedVariantName=debug")
    Truth.assertThat(metadataContent).contains("testSuiteName=androidTest")
    Truth.assertThat(metadataContent).contains("testTarget=device1")
    Truth.assertThat(metadataContent).contains("jacocoVersion=")

    val coverageXmlDir = FileUtils.join(appBuildDir, "intermediates", "code_coverage_data", "global", "testResultsCollectionDebug")
    val androidTestXml = File(coverageXmlDir, "debugAppAndroidTestXmlReport.xml")
    val aggregatedXml = File(coverageXmlDir, "debugAppAggregatedXmlReport.xml")
    assertThat(androidTestXml).exists()
    assertThat(aggregatedXml).exists()
    val docFactory =
      DocumentBuilderFactory.newInstance().apply {
        setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
      }
    val docBuilder = docFactory.newDocumentBuilder()
    for ((xmlFile, expectedSuiteName) in listOf(androidTestXml to "androidTest", aggregatedXml to "Aggregated")) {
      val report = docBuilder.parse(xmlFile).documentElement
      val properties =
        report.getElementsByTagName("property").let { nodes ->
          (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.getAttribute("value") }
        }
      Truth.assertThat(properties)
        .containsExactlyEntriesIn(mapOf("modulePath" to ":app", "testedVariantName" to "debug", "testSuiteName" to expectedSuiteName))

      val sampleClass =
        report
          .getElementsByTagName("class")
          .let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
          .single { it.getAttribute("name") == "com/example/android/kotlin/ManagedDeviceCoverageSample" }
      val coveredMethod =
        (0 until sampleClass.childNodes.length)
          .mapNotNull { sampleClass.childNodes.item(it) as? Element }
          .single { it.tagName == "method" && it.getAttribute("name") == "coveredMethod" && it.getAttribute("desc") == "()I" }
      val counters =
        (0 until coveredMethod.childNodes.length)
          .mapNotNull { coveredMethod.childNodes.item(it) as? Element }
          .filter { it.tagName == "counter" }
          .associateBy { it.getAttribute("type") }
      val methodCounter = counters.getValue("METHOD")
      Truth.assertThat(methodCounter.getAttribute("covered")).isEqualTo("1")
      Truth.assertThat(methodCounter.getAttribute("missed")).isEqualTo("0")
      val instructionCounter = counters.getValue("INSTRUCTION")
      Truth.assertThat(instructionCounter.getAttribute("covered").toInt()).isGreaterThan(0)
      Truth.assertThat(instructionCounter.getAttribute("missed")).isEqualTo("0")
    }

    val coverageReportDir = FileUtils.join(appBuildDir, "reports", "testAllSuites", "coverage-report")
    assertThat(File(coverageReportDir, "index.html")).exists()
    val reportDataJs = File(coverageReportDir, "data/report-data.js")
    assertThat(reportDataJs).exists()
    val reportDataContent = reportDataJs.readText()
    Truth.assertThat(reportDataContent).contains("const fullReport = ")
    Truth.assertThat(reportDataContent).contains("\"name\":\"androidTest\"")
    Truth.assertThat(reportDataContent).contains("\"name\":\"Aggregated\"")
    Truth.assertThat(reportDataContent).contains("\"name\":\"ManagedDeviceCoverageSample\"")
  }
}
