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

import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Optional
import org.junit.Test
import org.junit.platform.engine.ConfigurationParameters
import org.junit.platform.engine.TestDescriptor
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.UniqueId
import org.junit.platform.engine.reporting.OutputDirectoryProvider
import org.junit.platform.engine.reporting.ReportEntry
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor
import org.junit.platform.engine.support.descriptor.EngineDescriptor
import org.junit.platform.launcher.TestPlan

class XmlReportDataTest {

  private val clock = FakeClock(Instant.parse("2026-01-01T00:00:00Z"))
  private val testPlan = createTestPlan()
  private val reportData = XmlReportData(testPlan, clock)

  private val engine = testPlan.getTestIdentifier(ENGINE_ID)
  private val testClass = testPlan.getTestIdentifier(CLASS_ID)
  private val testMethod = testPlan.getTestIdentifier(METHOD_ID)

  @Test
  fun getDurationInSeconds_returnsTimeBetweenStartAndFinish() {
    reportData.markStarted(testMethod)
    clock.advanceBy(Duration.ofMillis(1_500))
    reportData.markFinished(testMethod, TestExecutionResult.successful())

    assertThat(reportData.getDurationInSeconds(testMethod)).isEqualTo(1.5)
  }

  @Test
  fun getDurationInSeconds_isZeroUntilFinished() {
    assertThat(reportData.getDurationInSeconds(testMethod)).isEqualTo(0.0)

    reportData.markStarted(testMethod)
    clock.advanceBy(Duration.ofSeconds(3))

    assertThat(reportData.getDurationInSeconds(testMethod)).isEqualTo(0.0)
  }

  @Test
  fun getResults_includesResultsOfTestAndItsFinishedAncestors() {
    val testFailure = TestExecutionResult.failed(AssertionError("test failed"))
    val containerFailure = TestExecutionResult.failed(IllegalStateException("container failed"))
    reportData.markFinished(testMethod, testFailure)
    reportData.markFinished(testClass, containerFailure)

    // The engine hasn't finished yet, so it adds no result.
    assertThat(reportData.getResults(testMethod)).containsExactly(testFailure, containerFailure).inOrder()
    assertThat(reportData.getResults(engine)).isEmpty()
  }

  @Test
  fun markSkipped_recordsReason() {
    reportData.markSkipped(testMethod, "not ready")

    assertThat(reportData.wasSkipped(testMethod)).isTrue()
    assertThat(reportData.getSkipReason(testMethod)).isEqualTo("not ready")
  }

  @Test
  fun markSkipped_withoutReason_recordsEmptyReason() {
    reportData.markSkipped(testMethod, null)

    assertThat(reportData.wasSkipped(testMethod)).isTrue()
    assertThat(reportData.getSkipReason(testMethod)).isEmpty()
  }

  @Test
  fun markSkipped_onContainer_skipsDescendantsOnly() {
    reportData.markSkipped(testClass, "disabled")

    assertThat(reportData.wasSkipped(testMethod)).isTrue()
    assertThat(reportData.getSkipReason(testMethod)).isEqualTo("parent was skipped: disabled")
    assertThat(reportData.wasSkipped(engine)).isFalse()
  }

  @Test
  fun wasSkipped_forFinishedTest_isFalse() {
    reportData.markFinished(testMethod, TestExecutionResult.successful())

    assertThat(reportData.wasSkipped(testMethod)).isFalse()
    assertThat(reportData.getSkipReason(testMethod)).isNull()
  }

  @Test
  fun markFinished_aborted_recordsSkipWithStackTrace() {
    reportData.markFinished(testMethod, TestExecutionResult.aborted(RuntimeException("assumption failed")))

    assertThat(reportData.wasSkipped(testMethod)).isTrue()
    val reason = reportData.getSkipReason(testMethod)
    assertThat(reason).startsWith("java.lang.RuntimeException: assumption failed")
    assertThat(reason).contains("at ${XmlReportDataTest::class.java.name}.")
    assertThat(reportData.getResults(testMethod)).isEmpty()
  }

  @Test
  fun markFinished_abortedWithoutThrowable_recordsEmptySkipReason() {
    reportData.markFinished(testMethod, TestExecutionResult.aborted(null))

    assertThat(reportData.wasSkipped(testMethod)).isTrue()
    assertThat(reportData.getSkipReason(testMethod)).isEmpty()
  }

  @Test
  fun getReportEntries_returnsEntriesOfEachTestInOrder() {
    val first = ReportEntry.from("first", "1")
    val second = ReportEntry.from("second", "2")
    val containerEntry = ReportEntry.from("container", "3")
    reportData.addReportEntry(testMethod, first)
    reportData.addReportEntry(testClass, containerEntry)
    reportData.addReportEntry(testMethod, second)

    assertThat(reportData.getReportEntries(testMethod)).containsExactly(first, second).inOrder()
    assertThat(reportData.getReportEntries(testClass)).containsExactly(containerEntry)
    assertThat(reportData.getReportEntries(engine)).isEmpty()
  }

  private class FakeClock(private var now: Instant) : Clock() {
    fun advanceBy(duration: Duration) {
      now = now.plus(duration)
    }

    override fun instant(): Instant = now

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = throw UnsupportedOperationException()
  }

  private class FakeTestDescriptor(uniqueId: UniqueId, private val descriptorType: TestDescriptor.Type) :
    AbstractTestDescriptor(uniqueId, uniqueId.lastSegment.value) {
    override fun getType(): TestDescriptor.Type = descriptorType
  }

  /** [XmlReportData] doesn't read configuration parameters. */
  private object NoConfigurationParameters : ConfigurationParameters {
    override fun get(key: String): Optional<String> = Optional.empty()

    override fun getBoolean(key: String): Optional<Boolean> = Optional.empty()

    @Deprecated("Deprecated in Java")
    override fun size(): Int = 0

    override fun keySet(): Set<String> = emptySet()
  }

  /** [XmlReportData] doesn't write to output directories. */
  private object NoOutputDirectoryProvider : OutputDirectoryProvider {
    override fun getRootDirectory(): Path = throw UnsupportedOperationException()

    override fun createOutputDirectory(testDescriptor: TestDescriptor): Path = throw UnsupportedOperationException()
  }

  private companion object {
    val ENGINE_ID: UniqueId = UniqueId.forEngine("engine")
    val CLASS_ID: UniqueId = ENGINE_ID.append("class", "ExampleTest")
    val METHOD_ID: UniqueId = CLASS_ID.append("method", "preview")

    /** Creates the test plan engine > ExampleTest > preview, as the launcher would. */
    fun createTestPlan(): TestPlan {
      val classDescriptor = FakeTestDescriptor(CLASS_ID, TestDescriptor.Type.CONTAINER)
      classDescriptor.addChild(FakeTestDescriptor(METHOD_ID, TestDescriptor.Type.TEST))
      val engineDescriptor = EngineDescriptor(ENGINE_ID, "engine")
      engineDescriptor.addChild(classDescriptor)
      return TestPlan.from(true, listOf(engineDescriptor), NoConfigurationParameters, NoOutputDirectoryProvider)
    }
  }
}
