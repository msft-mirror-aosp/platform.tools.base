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

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.AndroidProjectDefinition.Companion.DEFAULT_APP_PATH
import com.android.build.gradle.integration.common.fixture.project.builder.AndroidProjectDefinition.Companion.DEFAULT_FEATURE_PATH
import com.android.build.gradle.integration.common.fixture.project.plugins.ApplicationComponentCallback
import com.google.common.truth.Truth
import java.io.File
import java.util.zip.ZipFile
import kotlin.io.path.readLines
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.junit.Rule
import org.junit.Test

private const val APP_WITHOUT_FEATURES_PATH = ":appWithoutFeatures"
private const val WRITE_TASK_NAME = "writeDynamicFeatureClasses"
private const val OUTPUT_RELATIVE_PATH = "classpaths/dynamicFeatureClasses.txt"

/** Tests [com.android.build.api.variant.ApplicationVariant.dynamicFeatureClasses]. */
class DynamicFeatureClassesApiTest {

  @get:Rule
  val rule = GradleRule.from {
    androidApplication {
      android { dynamicFeatures.add(DEFAULT_FEATURE_PATH) }
      pluginCallbacks += WriteDynamicFeatureClassesCallback::class.java
    }
    androidFeature {
      android { namespace = "com.example.feature" }
      dependencies { implementation(project(DEFAULT_APP_PATH)) }
      files.add("src/main/java/com/example/feature/FeatureClass.java", "package com.example.feature;\n\npublic class FeatureClass {}\n")
    }
    androidApplication(APP_WITHOUT_FEATURES_PATH) {
      android { namespace = "com.example.nofeatures" }
      pluginCallbacks += WriteDynamicFeatureClassesCallback::class.java
    }
  }

  class WriteDynamicFeatureClassesCallback : ApplicationComponentCallback {

    override fun handleExtension(project: Project, androidComponents: ApplicationAndroidComponentsExtension) {
      androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
        project.tasks.register(WRITE_TASK_NAME, WriteDynamicFeatureClassesTask::class.java) {
          it.classpath.from(variant.dynamicFeatureClasses)
          it.output.set(project.layout.buildDirectory.file(OUTPUT_RELATIVE_PATH))
        }
      }
    }
  }

  @Test
  fun dynamicFeatureClassesReflectsConfiguredFeatures() {
    rule.build.executor.run("$DEFAULT_APP_PATH:$WRITE_TASK_NAME", "$APP_WITHOUT_FEATURES_PATH:$WRITE_TASK_NAME")

    val featureClasses = readClasspath(DEFAULT_APP_PATH)
    featureClasses.forEach { Truth.assertWithMessage(it.path).that(it.exists()).isTrue() }

    val featureBuildDir = rule.build.androidFeature().buildDir.toFile()
    val featureJars = featureClasses.filter { it.startsWith(featureBuildDir) }
    Truth.assertThat(featureJars).isNotEmpty()
    val classEntries = featureJars.flatMap { jar ->
      ZipFile(jar).use { zip -> zip.entries().asSequence().map { it.name }.toList() }
    }
    Truth.assertThat(classEntries).contains("com/example/feature/FeatureClass.class")

    Truth.assertThat(readClasspath(APP_WITHOUT_FEATURES_PATH)).isEmpty()
  }

  private fun readClasspath(appPath: String): List<File> =
    rule.build.androidApplication(appPath).buildDir.resolve(OUTPUT_RELATIVE_PATH).readLines().filter { it.isNotBlank() }.map { File(it) }
}

abstract class WriteDynamicFeatureClassesTask : DefaultTask() {

  @get:InputFiles @get:PathSensitive(PathSensitivity.ABSOLUTE) abstract val classpath: ConfigurableFileCollection

  @get:OutputFile abstract val output: RegularFileProperty

  @TaskAction
  fun write() {
    output.get().asFile.writeText(classpath.files.joinToString(separator = "\n") { it.absolutePath })
  }
}
