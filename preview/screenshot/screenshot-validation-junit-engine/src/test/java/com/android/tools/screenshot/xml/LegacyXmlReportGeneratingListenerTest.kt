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

package com.android.tools.screenshot.xml

import com.android.tools.screenshot.PreviewScreenshotTestEngineInput.XmlReportInput
import com.google.common.truth.Truth.assertThat
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.ClassRule
import org.junit.Test
import org.junit.platform.engine.TestDescriptor
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.TestExecutionResult.successful
import org.junit.platform.engine.UniqueId
import org.junit.platform.engine.reporting.ReportEntry
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor
import org.junit.platform.engine.support.descriptor.EngineDescriptor
import org.junit.platform.launcher.TestPlan
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element

class LegacyXmlReportGeneratingListenerTest {

  private val testPlan = createTestPlan()
  private val engine = testPlan.getTestIdentifier(ENGINE_ID)
  private val testClass = testPlan.getTestIdentifier(CLASS_ID)
  private val testMethod = testPlan.getTestIdentifier(METHOD_ID)
  private val listener = LegacyXmlReportGeneratingListener()

  @Before
  fun deleteReportsDir() {
    // Every test starts without a reports directory, so the listener has to create it.
    reportsDir.deleteRecursively()
  }

  @Test
  fun executionFinished_onEngine_writesReportNamedAfterEngineId() {
    runTestPlan()

    assertThat(reportsDir.list()).asList().containsExactly(reportFile.name)
    val testSuite = readReport()
    assertThat(testSuite.getAttribute("name")).isEqualTo("Screenshot Engine")
    assertThat(testSuite.getAttribute("tests")).isEqualTo("1")
    val testCase = testSuite.children("testcase").single()
    assertThat(testCase.getAttribute("name")).isEqualTo("preview")
    assertThat(testCase.getAttribute("classname")).isEqualTo("ExampleTest")
  }

  @Test
  fun executionFinished_onTestAndContainer_writesNoReport() {
    listener.testPlanExecutionStarted(testPlan)
    listOf(engine, testClass, testMethod).forEach(listener::executionStarted)
    listOf(testMethod, testClass).forEach { listener.executionFinished(it, successful()) }

    assertThat(reportsDir.list()).isEmpty()
  }

  @Test
  fun executionFinished_failedTest_reportsFailure() {
    runTestPlan(testResult = TestExecutionResult.failed(AssertionError("images differ")))

    val testSuite = readReport()
    assertThat(testSuite.getAttribute("failures")).isEqualTo("1")
    val failure = testSuite.children("testcase").single().children("failure").single()
    assertThat(failure.getAttribute("message")).isEqualTo("images differ")
  }

  @Test
  fun executionFinished_existingReport_replacesIt() {
    reportsDir.mkdirs()
    reportFile.writeText("stale, unparsable report")

    runTestPlan()

    assertThat(readReport().getAttribute("name")).isEqualTo("Screenshot Engine")
  }

  @Test
  fun executionFinished_reportCannotBeMovedIntoPlace_deletesTemporaryFile() {
    // Moving the temporary file fails because a non-empty directory is in the way.
    reportFile.resolve("keep.txt").apply { parentFile.mkdirs() }.writeText("")

    runTestPlan()

    assertThat(reportsDir.list()).asList().containsExactly(reportFile.name)
    assertThat(reportFile.isDirectory).isTrue()
  }

  @Test
  fun executionSkipped_onTest_reportsSkipReason() {
    listener.testPlanExecutionStarted(testPlan)
    listOf(engine, testClass).forEach(listener::executionStarted)
    listener.executionSkipped(testMethod, "no reference image")
    listOf(testClass, engine).forEach { listener.executionFinished(it, successful()) }

    val testSuite = readReport()
    assertThat(testSuite.getAttribute("skipped")).isEqualTo("1")
    assertThat(testSuite.children("testcase").single().children("skipped").single().textContent).isEqualTo("no reference image")
  }

  @Test
  fun reportingEntryPublished_writesEntriesAsProperties() {
    runTestPlan {
      listener.reportingEntryPublished(testMethod, ReportEntry.from("referenceImage", "preview.png"))
      listener.reportingEntryPublished(engine, ReportEntry.from("engineEntry", "engine value"))
    }

    val testSuite = readReport()
    assertThat(testSuite.properties()).containsExactly("engineEntry", "engine value")
    assertThat(testSuite.children("testcase").single().properties()).containsExactly("referenceImage", "preview.png")
  }

  /** Calls [listener] as the launcher does when it runs [testPlan] and the test finishes with [testResult]. */
  private fun runTestPlan(testResult: TestExecutionResult = successful(), whileTestRuns: () -> Unit = {}) {
    listener.testPlanExecutionStarted(testPlan)
    listOf(engine, testClass, testMethod).forEach(listener::executionStarted)
    whileTestRuns()
    listener.executionFinished(testMethod, testResult)
    listOf(testClass, engine).forEach { listener.executionFinished(it, successful()) }
    listener.testPlanExecutionFinished(testPlan)
  }

  /** Parses the report and returns its `<testsuite>` element. */
  private fun readReport(): Element = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(reportFile).documentElement

  private fun Element.children(tagName: String): List<Element> =
    (0 until childNodes.length).map(childNodes::item).filterIsInstance<Element>().filter { it.tagName == tagName }

  private fun Element.properties(): Map<String, String> =
    children("properties").single().children("property").associate { it.getAttribute("name") to it.getAttribute("value") }

  private class FakeTestDescriptor(uniqueId: UniqueId, private val descriptorType: TestDescriptor.Type) :
    AbstractTestDescriptor(uniqueId, uniqueId.lastSegment.value) {
    override fun getType(): TestDescriptor.Type = descriptorType
  }

  companion object {
    @ClassRule @JvmField val temporaryFolder = TemporaryFolder()

    private const val OUTPUT_DIRECTORY_PROPERTY = "PreviewScreenshotTestEngineInput.XmlReportInput.outputDirectory"
    private val ENGINE_ID: UniqueId = UniqueId.forEngine("screenshot-engine")
    private val CLASS_ID: UniqueId = ENGINE_ID.append("class", "ExampleTest")
    private val METHOD_ID: UniqueId = CLASS_ID.append("method", "preview")

    /** Where every listener in this class writes: [XmlReportInput] reads the directory only once, so the tests share it. */
    private lateinit var reportsDir: File
    private val reportFile: File
      get() = reportsDir.resolve("TEST-screenshot-engine.xml")

    @BeforeClass
    @JvmStatic
    fun setReportsDir() {
      reportsDir = temporaryFolder.root.resolve("reports")
      System.setProperty(OUTPUT_DIRECTORY_PROPERTY, reportsDir.path)
      check(XmlReportInput.outputDirectory.path == reportsDir.path) { "XmlReportInput read its output directory before this test set it" }
    }

    @AfterClass
    @JvmStatic
    fun clearReportsDirProperty() {
      System.clearProperty(OUTPUT_DIRECTORY_PROPERTY)
    }

    /** Creates the test plan Screenshot Engine > ExampleTest > preview, as the launcher would. */
    private fun createTestPlan(): TestPlan {
      val classDescriptor = FakeTestDescriptor(CLASS_ID, TestDescriptor.Type.CONTAINER)
      classDescriptor.addChild(FakeTestDescriptor(METHOD_ID, TestDescriptor.Type.TEST))
      val engineDescriptor = EngineDescriptor(ENGINE_ID, "Screenshot Engine")
      engineDescriptor.addChild(classDescriptor)
      val request = LauncherDiscoveryRequestBuilder.request().build()
      return TestPlan.from(true, listOf(engineDescriptor), request.configurationParameters, request.outputDirectoryProvider)
    }
  }
}
