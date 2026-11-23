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

package com.android.builder.internal.aapt.v2

import com.android.builder.core.ComponentTypeImpl
import com.android.builder.internal.aapt.AaptConvertConfig
import com.android.builder.internal.aapt.AaptOptions
import com.android.builder.internal.aapt.AaptPackageConfig
import com.android.ide.common.resources.CompileResourceRequest
import com.android.ide.common.resources.ResourcePathEncoding
import com.google.common.collect.ImmutableList
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.StringWriter
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Aapt2DaemonUtilTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  @Test
  fun validRequestsWriteExpectedDaemonFrames() {
    val inputFile = temporaryFolder.newFile("values.xml")
    val outputDir = temporaryFolder.newFolder("out")
    val compileWriter = StringWriter()
    Aapt2DaemonUtil.requestCompile(
      compileWriter,
      CompileResourceRequest(
        inputFile = inputFile,
        outputDirectory = outputDir,
        inputDirectoryName = "values",
        resourcePathEncoding = ResourcePathEncoding.AbsoluteNotRelocatable("unit test"),
      ),
    )
    assertThat(compileWriter.toString()).startsWith("c\n")
    assertThat(compileWriter.toString()).endsWith("\n\n\n")

    val convertWriter = StringWriter()
    Aapt2DaemonUtil.requestConvert(
      convertWriter,
      AaptConvertConfig(inputFile = inputFile, outputFile = File(outputDir, "out.apk")),
    )
    assertThat(convertWriter.toString()).startsWith("convert\n")
    assertThat(convertWriter.toString()).endsWith("\n\n\n")

    val shutdownWriter = StringWriter()
    Aapt2DaemonUtil.requestShutdown(shutdownWriter)
    assertThat(shutdownWriter.toString()).isEqualTo("quit\n\n\n")
  }

  @Test
  fun requestCompileRejectsControlCharsAtomically() {
    val outputDir = temporaryFolder.newFolder("out")
    for (badName in listOf("bad\n--trace-folder\n/tmp/evil", "bad\rvalue", "bad\r\nvalue", "bad\u0000value")) {
      val writer = StringWriter()
      val request =
        CompileResourceRequest(
          inputFile = File(temporaryFolder.root, badName),
          outputDirectory = outputDir,
          inputDirectoryName = "raw",
          resourcePathEncoding = ResourcePathEncoding.AbsoluteNotRelocatable("unit test"),
        )
      val ex = assertThrows(Aapt2Exception::class.java) { Aapt2DaemonUtil.requestCompile(writer, request) }
      assertThat(ex.message).contains("illegal control character")
      assertThat(writer.toString()).isEmpty()
    }
  }

  @Test
  fun requestLinkRejectsControlCharsAtomically() {
    val manifestFile = temporaryFolder.newFile("AndroidManifest.xml")
    val intermediateDir = temporaryFolder.newFolder("intermediates")
    val outputApk = File(temporaryFolder.root, "out.apk")

    for (badParam in listOf("--custom-arg\n--trace-folder\n/tmp/evil", "foo\rbar", "foo\u0000bar")) {
      val writer = StringWriter()
      val request =
        AaptPackageConfig(
          androidJarPath = null,
          manifestFile = manifestFile,
          options = AaptOptions(additionalParameters = listOf(badParam)),
          resourceDirs = ImmutableList.of(),
          staticLibrary = true,
          resourceOutputApk = outputApk,
          componentType = ComponentTypeImpl.LIBRARY,
          mergeOnly = true,
          intermediateDir = intermediateDir,
        )
      val ex = assertThrows(Aapt2Exception::class.java) { Aapt2DaemonUtil.requestLink(writer, request) }
      assertThat(ex.message).contains("illegal control character")
      assertThat(writer.toString()).isEmpty()
    }
  }

  @Test
  fun requestLinkRejectsEmptyTokensAtomically() {
    val manifestFile = temporaryFolder.newFile("AndroidManifest.xml")
    val intermediateDir = temporaryFolder.newFolder("intermediates")
    val outputApk = File(temporaryFolder.root, "out.apk")

    val requests =
      listOf(
        AaptPackageConfig(
          androidJarPath = null,
          manifestFile = manifestFile,
          options = AaptOptions(additionalParameters = listOf("")),
          resourceDirs = ImmutableList.of(),
          staticLibrary = true,
          resourceOutputApk = outputApk,
          componentType = ComponentTypeImpl.LIBRARY,
          mergeOnly = true,
          intermediateDir = intermediateDir,
        ),
        AaptPackageConfig(
          androidJarPath = null,
          manifestFile = manifestFile,
          options = AaptOptions(),
          customPackageForR = "",
          resourceDirs = ImmutableList.of(),
          staticLibrary = true,
          resourceOutputApk = outputApk,
          componentType = ComponentTypeImpl.LIBRARY,
          mergeOnly = true,
          intermediateDir = intermediateDir,
        ),
      )

    for (request in requests) {
      val writer = StringWriter()
      val ex = assertThrows(Aapt2Exception::class.java) { Aapt2DaemonUtil.requestLink(writer, request) }
      assertThat(ex.message).contains("must not be empty")
      assertThat(writer.toString()).isEmpty()
    }
  }

  @Test
  fun requestConvertRejectsControlCharsAtomically() {
    val outputDir = temporaryFolder.newFolder("out")
    for (badName in listOf("in\n-o\n/tmp/evil", "in\r.apk", "in\u0000.apk")) {
      val writer = StringWriter()
      val config =
        AaptConvertConfig(
          inputFile = File(temporaryFolder.root, badName),
          outputFile = File(outputDir, "out.apk"),
        )
      val ex = assertThrows(Aapt2Exception::class.java) { Aapt2DaemonUtil.requestConvert(writer, config) }
      assertThat(ex.message).contains("illegal control character")
      assertThat(writer.toString()).isEmpty()
    }
  }
}
