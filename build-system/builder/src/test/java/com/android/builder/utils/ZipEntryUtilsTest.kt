/*
 * Copyright (C) 2018 The Android Open Source Project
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

package com.android.builder.utils

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.zip.ZipEntry
import org.junit.Test

/** Unit tests for [AndroidXDependency]. */
class ZipEntryUtilsTest {

  @Test
  fun testZipEntryNameValidation() {
    assertThat(isValidZipEntryName("good/file/path/file.txt")).isTrue()
    assertThat(isValidZipEntryName("good/./path/file.txt")).isTrue()
    assertThat(isValidZipEntryName("./goodfile.txt")).isTrue()
    assertThat(isValidZipEntryName("../../../mybadfile.txt")).isFalse()
    assertThat(isValidZipEntryName("..\\..\\..\\mybadfile.txt")).isFalse()
    assertThat(isValidZipEntryName("bad\\backslash\\file.txt")).isFalse()
    assertThat(isValidZipEntryName("lib/x86\\nested/foo.so")).isFalse()
    assertThat(isValidZipEntryName("\\Users\\victim\\file.txt")).isFalse()
    assertThat(isValidZipEntryName("C:\\mybadfile.txt")).isFalse()
    assertThat(isValidZipEntryName("mybadfile\n.txt")).isFalse()

    val invalidEntry = ZipEntry("../../../mybadfile.txt")
    val invalidBackslashEntry = ZipEntry("lib/x86\\nested/foo.so")
    val validEntry = ZipEntry("good/file/path/file.txt")
    assertThat(isValidZipEntryName(validEntry)).isTrue()
    assertThat(isValidZipEntryName(invalidEntry)).isFalse()
    assertThat(isValidZipEntryName(invalidBackslashEntry)).isFalse()
  }

  @Test
  fun testZipEntryPathValidation() {
    val outputDir = File("/tmp/output/")
    val validFile = File("/tmp/output/someFile.txt")
    val invalidFile = File("/tmp/output/../../../../someFile.txt")
    assertThat(isValidZipEntryPath(validFile, outputDir)).isTrue()
    assertThat(isValidZipEntryPath(invalidFile, outputDir)).isFalse()

    if (File.separatorChar == '\\') {
      val winOutputDir = File("C:\\tmp\\output")
      val winEscapedFile = File("C:\\tmp\\output\\..\\..\\evil.txt")
      assertThat(isValidZipEntryPath(winEscapedFile, winOutputDir)).isFalse()
    }
  }
}
