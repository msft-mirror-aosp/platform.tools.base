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

package com.android.build.gradle.internal.plugins

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.gradle.internal.fixture.TestConstants
import com.android.build.gradle.internal.fixture.TestProjects
import com.android.build.gradle.internal.res.LinkApplicationAndroidResourcesTask
import com.android.build.gradle.internal.utils.importOfflineMavenRepo
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.InputFile
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Guards the contract that [com.android.build.gradle.internal.scope.InternalArtifactType.COMPILE_AND_RUNTIME_R_CLASS_JAR] may be absent on
 * disk for base and dynamic-feature variants when `android:hasCode="false"`.
 *
 * In Gradle, `@InputFile` (even when paired with `@Optional`) fails task input validation when a wired producer omits its output file on
 * disk. Consumers must instead use `ScopedArtifact.CLASSES` or `@InputFiles`/`@Classpath` and tolerate absence (`isFile`).
 *
 * Note: `GenerateComposePreviewRunfilesTask.rJar` is only registered when `buildFeatures.compose = true` and intentionally keeps its
 * `@InputFile` check strict because Compose Preview requires compiled `@Composable` code.
 */
class OptionalRClassJarConsumerTest {
  @get:Rule val projectDirectory = TemporaryFolder()

  init {
    importOfflineMavenRepo()
  }

  @Test
  fun noApplicationTaskBindsRClassJarAsInputFile() {
    val projectDir = projectDirectory.newFolder("app").toPath()
    val project =
      TestProjects.builder(projectDir).withPlugin(TestProjects.Plugin.APP).withProperty("_agp_internal_test_mode_", "true").build()
    val android = project.extensions.getByType(ApplicationExtension::class.java)
    android.compileSdk { version = release(TestConstants.COMPILE_SDK_VERSION) }
    android.buildToolsVersion = TestConstants.BUILD_TOOL_VERSION
    android.namespace = "com.example.namespace"
    val plugin = project.plugins.getPlugin(AppPlugin::class.java)
    plugin.createAndroidTasks(project)

    val rClassJars =
      project.tasks
        .withType(LinkApplicationAndroidResourcesTask::class.java)
        .filter { it.name == "processDebugResources" || it.name == "processReleaseResources" }
        .mapNotNull { it.rClassOutputJar.orNull?.asFile?.toPath()?.normalize() }
        .toSet()
    assertThat(rClassJars).hasSize(2)

    val violations = mutableListOf<String>()
    for (task in project.tasks.toList()) {
      for (method in task.javaClass.methods) {
        if (method.parameterCount != 0 || !hasInputFileAnnotation(task.javaClass, method.name)) {
          continue
        }
        val value = runCatching { method.invoke(task) }.getOrNull() ?: continue
        val file = extractFile(value)?.toPath()?.normalize() ?: continue
        if (file in rClassJars) {
          violations.add("${task.name}::${method.name} -> ${projectDir.relativize(file)}")
        }
      }
    }

    assertWithMessage(
        "COMPILE_AND_RUNTIME_R_CLASS_JAR may be absent when android:hasCode=\"false\"; " +
          "consume it via ScopedArtifact.CLASSES or @InputFiles/@Classpath with an isFile check instead of @InputFile."
      )
      .that(violations)
      .isEmpty()
  }

  private fun hasInputFileAnnotation(clazz: Class<*>, methodName: String): Boolean {
    val queue = ArrayDeque<Class<*>>()
    val visited = HashSet<Class<*>>()
    queue.add(clazz)
    while (queue.isNotEmpty()) {
      val current = queue.removeFirst()
      if (!visited.add(current)) continue
      runCatching { current.getDeclaredMethod(methodName) }
        .getOrNull()
        ?.takeIf { it.isAnnotationPresent(InputFile::class.java) }
        ?.let {
          return true
        }
      current.superclass?.let { queue.add(it) }
      current.interfaces.forEach { queue.add(it) }
    }
    return false
  }

  private fun extractFile(value: Any): File? =
    when (value) {
      is RegularFile -> value.asFile
      is File -> value
      is Provider<*> ->
        when (val resolved = runCatching { value.orNull }.getOrNull()) {
          is RegularFile -> resolved.asFile
          is File -> resolved
          else -> null
        }
      else -> null
    }
}
