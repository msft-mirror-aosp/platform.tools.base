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

package com.android.build.gradle.integration.api

import com.android.build.api.variant.HostTestBuilder
import com.android.build.api.variant.KotlinMultiplatformAndroidComponentsExtension
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.plugins.AndroidKotlinMultiplatformLibraryComponentCallback
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.junit.Rule
import org.junit.Test

/**
 * Verifies that the KMP device test and host test components finalize their artifacts like the other components, so that incomplete Variant
 * API artifact operations on them are reported.
 */
class KmpTestComponentArtifactsFinalizationTest {

  @get:Rule
  val rule = GradleRule.from {
    androidKotlinMultiplatformLibrary(":kmpLib") {
      android {
        withDeviceTest {}
        withHostTest {}
      }
    }
  }

  @Test
  fun `incomplete artifact operation on KMP device test fails at configuration`() {
    val build = rule.build {
      androidKotlinMultiplatformLibrary(":kmpLib") { pluginCallbacks += IncompleteDeviceTestOperationCallback::class.java }
    }

    build.executor.expectFailure().run(":kmpLib:help").apply { assertErrorContains("The following Variant API operations are incomplete") }
  }

  @Test
  fun `incomplete artifact operation on KMP host test fails at configuration`() {
    val build = rule.build {
      androidKotlinMultiplatformLibrary(":kmpLib") { pluginCallbacks += IncompleteHostTestOperationCallback::class.java }
    }

    build.executor.expectFailure().run(":kmpLib:help").apply { assertErrorContains("The following Variant API operations are incomplete") }
  }

  class IncompleteDeviceTestOperationCallback : AndroidKotlinMultiplatformLibraryComponentCallback {
    override fun handleExtension(project: Project, extension: KotlinMultiplatformAndroidComponentsExtension) {
      extension.onVariants { variant ->
        val deviceTest = variant.androidTest ?: error("Expected the KMP device test to be enabled")
        // use() without a terminal operation (toCreate, toTransform, ...) leaves the request incomplete.
        deviceTest.artifacts.use(project.tasks.register("incompleteDeviceTestOperation", DefaultTask::class.java))
      }
    }
  }

  class IncompleteHostTestOperationCallback : AndroidKotlinMultiplatformLibraryComponentCallback {
    override fun handleExtension(project: Project, extension: KotlinMultiplatformAndroidComponentsExtension) {
      extension.onVariants { variant ->
        val hostTest = variant.hostTests[HostTestBuilder.UNIT_TEST_TYPE] ?: error("Expected the KMP host test to be enabled")
        // use() without a terminal operation (toCreate, toTransform, ...) leaves the request incomplete.
        hostTest.artifacts.use(project.tasks.register("incompleteHostTestOperation", DefaultTask::class.java))
      }
    }
  }
}
