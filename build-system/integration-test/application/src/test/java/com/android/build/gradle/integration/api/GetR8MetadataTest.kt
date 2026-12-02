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

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.plugins.ApplicationComponentCallback
import com.android.build.gradle.integration.common.fixture.project.prebuilts.BasicSpec
import com.google.common.truth.Truth.assertThat
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.junit.Rule
import org.junit.Test

/** Tests that [SingleArtifact.R8_METADATA] can be read via the Variant API and is packaged in the bundle. */
class GetR8MetadataTest {

  @get:Rule
  val rule =
    GradleRule.configure().fromProject(BasicSpec()) {
      androidApplication(":app") { android { buildTypes { named("debug") { it.isMinifyEnabled = true } } } }
    }

  @Test
  fun r8MetadataCanBeReadAndIsPackagedInBundle() {
    val build = rule.build { androidApplication(":app") { pluginCallbacks += ReadR8MetadataCallback::class.java } }

    val result = build.executor.run(":app:readDebugR8Metadata", ":app:bundleDebug")

    assertThat(result.didWorkTasks).containsAtLeast(":app:minifyDebugWithR8", ":app:readDebugR8Metadata", ":app:packageDebugBundle")

    val copiedMetadata = build.androidApplication(":app").resolve("build/readDebugR8Metadata/r8.json").toFile().readText()
    assertThat(copiedMetadata).isNotEmpty()

    val bundle =
      build.androidApplication(":app").resolve("build/outputs/bundle/debug").toFile().listFiles()!!.single { it.extension == "aab" }
    ZipFile(bundle).use { aab ->
      val entry = aab.getEntry("BUNDLE-METADATA/com.android.tools/r8.json")
      assertThat(entry).isNotNull()
      assertThat(aab.getInputStream(entry).readBytes().toString(Charsets.UTF_8)).isEqualTo(copiedMetadata)
    }
  }

  @Test
  fun r8MetadataIsAbsentForNonMinifiedVariant() {
    val build = rule.build { androidApplication(":app") { pluginCallbacks += ReadR8MetadataCallback::class.java } }

    val result = build.executor.run(":app:readReleaseR8Metadata", ":app:bundleRelease")

    assertThat(result.didWorkTasks).containsAtLeast(":app:readReleaseR8Metadata", ":app:packageReleaseBundle")
    assertThat(result.findTask(":app:minifyReleaseWithR8")).isNull()

    val copiedMetadata = build.androidApplication(":app").resolve("build/readReleaseR8Metadata/r8.json").toFile().readText()
    assertThat(copiedMetadata).isEqualTo(ABSENT_MARKER)

    val bundle =
      build.androidApplication(":app").resolve("build/outputs/bundle/release").toFile().listFiles()!!.single { it.extension == "aab" }
    ZipFile(bundle).use { aab -> assertThat(aab.getEntry("BUNDLE-METADATA/com.android.tools/r8.json")).isNull() }
  }

  class ReadR8MetadataCallback : ApplicationComponentCallback {
    override fun handleExtension(project: Project, androidComponents: ApplicationAndroidComponentsExtension) {
      androidComponents.onVariants(androidComponents.selector().all()) { variant ->
        val taskName = "read${variant.name.replaceFirstChar { it.uppercase() }}R8Metadata"
        project.tasks.register(taskName, ReadR8MetadataTask::class.java) { task ->
          task.r8Metadata.set(variant.artifacts.get(SingleArtifact.R8_METADATA))
          task.outputFile.set(project.layout.buildDirectory.file("$taskName/r8.json"))
        }
      }
    }
  }

  companion object {
    const val ABSENT_MARKER = "ABSENT"
  }
}

abstract class ReadR8MetadataTask : DefaultTask() {
  @get:Optional @get:InputFile abstract val r8Metadata: RegularFileProperty

  @get:OutputFile abstract val outputFile: RegularFileProperty

  @TaskAction
  fun run() {
    val outFile = outputFile.get().asFile
    outFile.parentFile.mkdirs()
    val inFile = r8Metadata.orNull?.asFile
    outFile.writeText(inFile?.readText() ?: GetR8MetadataTest.ABSENT_MARKER)
  }
}
