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

package com.android.build.gradle.internal.profile

import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.GradleBuildProfileSpan
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters

/**
 * Test fake for the Android Gradle plugin's internal AnalyticsService, which isn't on this module's test classpath.
 *
 * [com.android.compose.screenshot.services.AnalyticsService] looks up the Android Gradle plugin's service by this class name and calls
 * [recordEvent] and [registerSpan] through reflection. This fake keeps what it receives.
 */
class AnalyticsService : BuildService<BuildServiceParameters.None> {
  val events = mutableListOf<AndroidStudioEvent>()
  val spans = mutableListOf<Pair<String, GradleBuildProfileSpan>>()

  override fun getParameters(): BuildServiceParameters.None = throw UnsupportedOperationException()

  fun recordEvent(event: AndroidStudioEvent.Builder) {
    events += event.build()
  }

  fun registerSpan(taskPath: String, builder: GradleBuildProfileSpan.Builder) {
    spans += taskPath to builder.build()
  }
}
