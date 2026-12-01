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

package com.android.build.gradle.tasks

import com.android.build.gradle.internal.fixtures.FakeNoOpAnalyticsService
import com.android.build.gradle.internal.fixtures.FakeObjectFactory
import com.android.utils.FileUtils
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TransformClassesWithAsmTaskTest {

  @get:Rule val temp = TemporaryFolder()

  @Test
  fun testExtractProfilerDependencyJars_rejectsTraversalAndBackslashEntries() {
    val jarsOutputDir = temp.newFolder("jarsOut").canonicalFile
    val profilerJar =
      createZip(
        temp.newFile("my-profiler.jar"),
        "dependencies/../../evil.jar" to "evil1",
        "dependencies/..\\..\\evil2.jar" to "evil2",
        "dependencies/sub\\evil3.jar" to "evil3",
        "dependencies/\\Users\\victim\\evil4.jar" to "evil4",
        "dependencies\\evil5.jar" to "evil5",
        "dependencies/valid.jar" to "valid-bytes",
        "dependencies/nested/valid2.jar" to "valid2-bytes",
      )

    executeExtractProfilerDependencyJars(listOf(profilerJar), jarsOutputDir)

    val producedFiles =
      jarsOutputDir.walk().filter { it.isFile }.map { FileUtils.toSystemIndependentPath(it.relativeTo(jarsOutputDir).path) }.toList()
    assertThat(producedFiles).containsExactly("profiler-deps/my-profiler/valid.jar", "profiler-deps/my-profiler/nested/valid2.jar")
    assertThat(jarsOutputDir.resolve("profiler-deps/my-profiler/valid.jar").readText()).isEqualTo("valid-bytes")
    assertThat(jarsOutputDir.resolve("profiler-deps/my-profiler/nested/valid2.jar").readText()).isEqualTo("valid2-bytes")
    assertThat(jarsOutputDir.parentFile.resolve("evil.jar").exists()).isFalse()
    assertThat(jarsOutputDir.parentFile.resolve("evil2.jar").exists()).isFalse()
  }

  @Test
  fun testExtractProfilerDependencyJars_rejectsDotAndEmptyTransformJarStems() {
    val jarsOutputDir = temp.newFolder("jarsOut").canonicalFile
    val dotDotJar = createZip(temp.newFile("...jar"), "dependencies/escaped.jar" to "evil-dotdot")
    val dotJar = createZip(temp.newFile("..jar"), "dependencies/escaped2.jar" to "evil-dot")
    val emptyStemJar = createZip(temp.newFile(".jar"), "dependencies/escaped3.jar" to "evil-empty")
    val validJar = createZip(temp.newFile("valid-profiler.jar"), "dependencies/ok.jar" to "ok-bytes")

    executeExtractProfilerDependencyJars(listOf(dotDotJar, dotJar, emptyStemJar, validJar), jarsOutputDir)

    val producedFiles =
      jarsOutputDir.walk().filter { it.isFile }.map { FileUtils.toSystemIndependentPath(it.relativeTo(jarsOutputDir).path) }.toList()
    assertThat(producedFiles).containsExactly("profiler-deps/valid-profiler/ok.jar")
    assertThat(jarsOutputDir.resolve("escaped.jar").exists()).isFalse()
    assertThat(jarsOutputDir.resolve("profiler-deps/escaped2.jar").exists()).isFalse()
    assertThat(jarsOutputDir.resolve("profiler-deps/escaped3.jar").exists()).isFalse()
  }

  private fun executeExtractProfilerDependencyJars(profilerJars: List<File>, jarsOutputDir: File) {
    val params =
      FakeObjectFactory.factory.newInstance(TransformClassesWithAsmTask.BaseWorkerParams::class.java).also {
        it.projectPath.set(":app")
        it.taskOwner.set("transformDebugClassesWithAsm")
        it.workerKey.set("workerKey")
        it.analyticsService.set(FakeNoOpAnalyticsService())
        it.shouldPackageProfilerDependencies.set(true)
        it.profilingTransforms.set(profilerJars.map(File::getAbsolutePath))
        it.jarsOutputDir.set(jarsOutputDir)
      }

    object : TransformClassesWithAsmTask.TransformClassesWorkerAction<TransformClassesWithAsmTask.BaseWorkerParams>() {
        override fun getParameters() = params

        override fun run() {
          extractProfilerDependencyJars()
        }
      }
      .execute()
  }

  private fun createZip(zipFile: File, vararg entries: Pair<String, String>): File {
    ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
      for ((name, content) in entries) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray())
        zos.closeEntry()
      }
    }
    return zipFile
  }
}
