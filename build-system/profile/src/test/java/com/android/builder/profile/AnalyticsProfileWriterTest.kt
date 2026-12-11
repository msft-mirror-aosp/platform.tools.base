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
package com.android.builder.profile

import com.android.tools.analytics.UsageTracker
import com.google.common.truth.Truth.assertThat
import com.google.protobuf.ByteString
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.GradleBuildProfile
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AnalyticsProfileWriterTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private val profile = GradleBuildProfile.newBuilder().setGradleVersion("8.0").setBuildTime(1234).build()
  private val profileDir by lazy { File(temporaryFolder.root, "build/android-profile") }

  @After
  fun tearDown() {
    // writeAndFinish de-initializes UsageTracker, but a test that fails earlier would leave it initialized.
    synchronized(AnalyticsProfileWriter.gate) { UsageTracker.deinitialize() }
  }

  @Test
  fun writeAndFinishWritesProfileToProfileDir() {
    AnalyticsProfileWriter().writeAndFinish(profile, emptyList(), profileDir, enableProfileJson = false)

    val profileFile = profileDir.singleFile(".rawproto")
    assertThat(profileFile.name).startsWith("profile-")
    assertThat(GradleBuildProfile.parseFrom(profileFile.readBytes())).isEqualTo(profile)
  }

  @Test
  fun writeAndFinishWritesStudioEventsToProfileDir() {
    val events =
      listOf(
        AndroidStudioEvent.newBuilder().setKind(AndroidStudioEvent.EventKind.LINT_SESSION),
        AndroidStudioEvent.newBuilder().setKind(AndroidStudioEvent.EventKind.GRADLE_BUILD_DETAILS),
      )
    // The events are written one after another, without delimiters.
    val expectedBytes = ByteString.copyFrom(events.map { it.build().toByteString() }).toByteArray()

    AnalyticsProfileWriter().writeAndFinish(profile, events, profileDir, enableProfileJson = false)

    val eventsFile = profileDir.singleFile(".trk")
    assertThat(eventsFile.name).startsWith("studioEvent-")
    assertThat(eventsFile.readBytes()).isEqualTo(expectedBytes)
  }

  @Test
  fun writeAndFinishWritesChromeTraceWhenEnabled() {
    AnalyticsProfileWriter().writeAndFinish(profile, emptyList(), profileDir, enableProfileJson = true)

    assertThat(profileDir.chromeTraceFile().isFile).isTrue()
  }

  @Test
  fun writeAndFinishDoesNotWriteChromeTraceWhenDisabled() {
    AnalyticsProfileWriter().writeAndFinish(profile, emptyList(), profileDir, enableProfileJson = false)

    assertThat(profileDir.chromeTraceFile().exists()).isFalse()
  }

  @Test
  fun writeAndFinishDeletesExtraChromeTraceDirectory() {
    val extraTraceFile = File(profileDir, "${ChromeTracingProfileConverter.EXTRA_CHROME_TRACE_DIRECTORY}/trace.json.gz")
    extraTraceFile.parentFile.mkdirs()
    extraTraceFile.writeText("stale")

    // The Chrome trace converter also deletes this directory, so keep it disabled here.
    AnalyticsProfileWriter().writeAndFinish(profile, emptyList(), profileDir, enableProfileJson = false)

    assertThat(extraTraceFile.parentFile.exists()).isFalse()
  }

  @Test
  fun writeAndFinishDeinitializesUsageTracker() {
    val writer = AnalyticsProfileWriter()
    writer.initializeUsageTracker()
    assertThat(UsageTracker.initialized).isTrue()

    writer.writeAndFinish(profile, emptyList(), profileDir, enableProfileJson = false)

    assertThat(UsageTracker.initialized).isFalse()
  }

  @Test
  fun writeAndFinishWithoutProfileDirWritesInBackground() {
    val writer = AnalyticsProfileWriter()
    writer.initializeUsageTracker()

    synchronized(AnalyticsProfileWriter.gate) {
      writer.writeAndFinish(profile, emptyList(), profileDir = null, enableProfileJson = false)
      // A write on this thread would already have de-initialized UsageTracker. A background write
      // waits for the gate that this thread holds.
      assertThat(UsageTracker.initialized).isTrue()
    }

    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
    while (isUsageTrackerInitialized() && System.nanoTime() < deadline) {
      Thread.sleep(10)
    }
    assertThat(isUsageTrackerInitialized()).isFalse()
  }

  /** Reads the state under the gate, which the background write holds while it de-initializes [UsageTracker]. */
  private fun isUsageTrackerInitialized(): Boolean = synchronized(AnalyticsProfileWriter.gate) { UsageTracker.initialized }

  private fun File.singleFile(extension: String): File = listFiles()!!.single { it.name.endsWith(extension) }

  private fun File.chromeTraceFile(): File = ChromeTracingProfileConverter.getJsonOutFile(singleFile(".rawproto").toPath()).toFile()
}
