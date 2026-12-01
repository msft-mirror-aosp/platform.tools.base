/*
 * Copyright (C) 2019 The Android Open Source Project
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

package com.android.build.gradle.internal.tasks

import com.android.build.gradle.internal.fixtures.FakeGradleWorkExecutor
import com.android.build.gradle.internal.fixtures.FakeNoOpAnalyticsService
import com.android.testutils.TestInputsGenerator
import com.android.testutils.truth.PathSubject.assertThat
import com.android.utils.FileUtils
import com.google.common.truth.Truth
import java.io.File
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.workers.WorkerExecutor
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Tests for [LibraryJniLibsTask]. */
class LibraryJniLibsTaskTest {

  @get:Rule var tmpDir = TemporaryFolder()

  private lateinit var outputDirectory: File
  private lateinit var workers: WorkerExecutor
  private lateinit var task: AndroidVariantTask

  @Before
  fun setUp() {
    outputDirectory = tmpDir.newFile("out").canonicalFile
    with(ProjectBuilder.builder().withProjectDir(tmpDir.newFolder()).build()) {
      workers = FakeGradleWorkExecutor(objects, tmpDir.newFolder())
      task = tasks.create("task", AndroidVariantTask::class.java)
      task.analyticsService.set(FakeNoOpAnalyticsService())
    }
  }

  @Test
  fun testBasic() {
    // Create a "projectNativeLibs" directory.
    val dir1 = File(tmpDir.root, "dir1")
    FileUtils.createFile(File(dir1, "lib/x86/foo.so"), "foo")
    FileUtils.createFile(File(dir1, "lib/x86/notAnSoFile"), "ignore me")

    // Create 2 "localJarsNativsLibs" jars.
    val jarFile1 = File(tmpDir.root, "jarFile1.jar")
    TestInputsGenerator.writeJarWithEmptyEntries(jarFile1.toPath(), listOf("lib/x86/bar.so", "lib/x86/notAnSoFile"))
    val jarFile2 = File(tmpDir.root, "jarFile2.jar")
    TestInputsGenerator.writeJarWithEmptyEntries(jarFile2.toPath(), listOf("lib/x86/baz.so"))

    LibraryJniLibsTask.LibraryJniLibsDelegate(dir1, listOf(jarFile1, jarFile2), outputDirectory, workers, task).copyFiles()

    // Make sure the output is a jar file with expected contents
    assertThat(outputDirectory).isDirectory()
    assertThat(File(outputDirectory, "x86/foo.so")).isFile()
    assertThat(File(outputDirectory, "x86/bar.so")).isFile()
    assertThat(File(outputDirectory, "x86/baz.so")).isFile()
    assertThat(File(outputDirectory, "x86/notAnSoFile")).doesNotExist()
  }

  @Test
  fun testZipSlip() {
    val dir1 = File(tmpDir.root, "dir1")
    FileUtils.mkdirs(dir1)

    // Create a jar with zip-slip entry names
    val jarFile = File(tmpDir.root, "malicious.jar")
    TestInputsGenerator.writeJarWithEmptyEntries(
      jarFile.toPath(),
      listOf(
        "lib/x86/foo.so",
        "lib/x86/../../evil.so",
        "lib/x86/..\\..\\evil2.so",
        "lib/..\\..\\Users\\victim\\x86/evil3.so",
        "lib/x86\\nested/evil4.so",
        "lib/x86/nested\\evil5.so",
        "lib/\\Users\\victim/evil6.so",
        "lib\\x86\\evil7.so",
      ),
    )

    LibraryJniLibsTask.LibraryJniLibsDelegate(dir1, listOf(jarFile), outputDirectory, workers, task).copyFiles()

    assertThat(outputDirectory).isDirectory()
    assertThat(File(outputDirectory, "x86/foo.so")).isFile()
    val producedFiles =
      outputDirectory.walk().filter { it.isFile }.map { FileUtils.toSystemIndependentPath(it.relativeTo(outputDirectory).path) }.toList()
    Truth.assertThat(producedFiles).containsExactly("x86/foo.so")
    // Malicious files should not be written (either rejected by isValidZipEntryName or isValidZipEntryPath)
    assertThat(File(outputDirectory, "x86/../../evil.so")).doesNotExist()
    assertThat(File(outputDirectory, "x86/..\\..\\evil2.so")).doesNotExist()
    assertThat(File(tmpDir.root, "evil.so")).doesNotExist()
    assertThat(File(tmpDir.root, "evil2.so")).doesNotExist()
  }
}
