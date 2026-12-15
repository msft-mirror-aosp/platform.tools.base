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

package com.android.compose.screenshot.services

import com.android.build.gradle.internal.profile.AnalyticsService as AgpAnalyticsService
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.GradleBuildProfileSpan
import com.google.wireless.android.sdk.stats.ProductDetails
import com.google.wireless.android.sdk.stats.TestRun
import org.gradle.api.provider.Property
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

private const val AGP_VERSION = "8.7.0-dev"
private const val TASK_PATH = ":app:validateDebugScreenshotTest"
private const val BLOCK_DURATION_MS = 50L

@RunWith(JUnit4::class)
class AnalyticsServiceTest {

  private val agpAnalyticsService = AgpAnalyticsService()

  @Test
  fun recordPreviewScreenshotTestRun_recordsTestRunEventInAgpAnalyticsService() {
    createAnalyticsService(agpAnalyticsService).recordPreviewScreenshotTestRun(totalTestCount = 3)

    val event = agpAnalyticsService.events.single()
    assertThat(event.category).isEqualTo(AndroidStudioEvent.EventCategory.TESTS)
    assertThat(event.kind).isEqualTo(AndroidStudioEvent.EventKind.TEST_RUN)
    assertThat(event.productDetails.product).isEqualTo(ProductDetails.ProductKind.GRADLE)
    assertThat(event.productDetails.version).isEqualTo(AGP_VERSION)
    assertThat(event.testRun)
      .isEqualTo(
        TestRun.newBuilder()
          .setTestInvocationType(TestRun.TestInvocationType.GRADLE_TEST)
          .setTestKind(TestRun.TestKind.PREVIEW_SCREENSHOT_TEST)
          .setGradleVersion(AGP_VERSION)
          .setNumberOfTestsExecuted(3)
          .build()
      )
    assertThat(agpAnalyticsService.spans).isEmpty()
  }

  @Test
  fun recordTaskAction_runsBlockAndRegistersTaskSpanInAgpAnalyticsService() {
    var blockRuns = 0
    val beforeMs = System.currentTimeMillis()

    createAnalyticsService(agpAnalyticsService).recordTaskAction(TASK_PATH) {
      blockRuns++
      Thread.sleep(BLOCK_DURATION_MS)
    }

    val afterMs = System.currentTimeMillis()
    assertThat(blockRuns).isEqualTo(1)
    val (taskPath, span) = agpAnalyticsService.spans.single()
    assertThat(taskPath).isEqualTo(TASK_PATH)
    assertThat(span.type).isEqualTo(GradleBuildProfileSpan.ExecutionType.TASK_EXECUTION_ALL_PHASES)
    assertThat(span.threadId).isEqualTo(Thread.currentThread().id)
    assertThat(span.startTimeInMs).isIn(Range.closed(beforeMs, afterMs))
    // The span covers the block. The lower bound leaves slack for differences between the wall clock and the sleep timer.
    assertThat(span.durationInMs).isIn(Range.closed(BLOCK_DURATION_MS - 10, afterMs - beforeMs))
    assertThat(agpAnalyticsService.events).isEmpty()
  }

  @Test
  fun withoutAgpAnalyticsService_skipsRecordingButRunsTaskAction() {
    assertSkipsRecordingButRunsTaskAction(createAnalyticsService(agpService = null))
  }

  @Test
  fun withOtherBuildService_skipsRecordingButRunsTaskAction() {
    assertSkipsRecordingButRunsTaskAction(createAnalyticsService(OtherBuildService()))
  }

  /** Recording must not fail when there's no Android Gradle plugin analytics service to record to. */
  private fun assertSkipsRecordingButRunsTaskAction(service: AnalyticsService) {
    var blockRuns = 0

    service.recordPreviewScreenshotTestRun(totalTestCount = 3)
    service.recordTaskAction(TASK_PATH) { blockRuns++ }

    assertThat(blockRuns).isEqualTo(1)
  }

  private fun createAnalyticsService(agpService: BuildService<*>?): AnalyticsService {
    val agpVersionProperty = mock<Property<String>> { on { get() } doReturn AGP_VERSION }
    val agpServiceProperty = mock<Property<BuildService<*>>> { on { orNull } doReturn agpService }
    val params =
      mock<AnalyticsService.Params> {
        on { androidGradlePluginVersion } doReturn agpVersionProperty
        on { analyticsService } doReturn agpServiceProperty
      }
    return object : AnalyticsService() {
      override fun getParameters() = params
    }
  }

  /** A build service that isn't the Android Gradle plugin's analytics service. */
  private class OtherBuildService : BuildService<BuildServiceParameters.None> {
    override fun getParameters(): BuildServiceParameters.None = throw UnsupportedOperationException()
  }
}
