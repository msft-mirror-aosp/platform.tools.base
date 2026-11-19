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

package com.android.tools.bazel.avd.launcher

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogTailerTest {

  @Rule @JvmField val tempFolder = TemporaryFolder()

  @Test
  fun `streams incremental appends without duplicating earlier bytes`() {
    val logFile = tempFolder.newFile("incremental.log").toPath()
    val out = ByteArrayOutputStream()
    val tailer = LogTailer(logFile, PrintStream(out, true, StandardCharsets.UTF_8), pollIntervalMillis = 10)

    tailer.start()
    Files.writeString(logFile, "first line\n", StandardOpenOption.APPEND)
    tailer.drain()
    assertEquals("first line\n", out.toString(StandardCharsets.UTF_8))

    Files.writeString(logFile, "second line\n", StandardOpenOption.APPEND)
    tailer.drain()
    assertEquals("first line\nsecond line\n", out.toString(StandardCharsets.UTF_8))

    Files.writeString(logFile, "third line\n", StandardOpenOption.APPEND)
    tailer.close()
    assertEquals("first line\nsecond line\nthird line\n", out.toString(StandardCharsets.UTF_8))
  }

  @Test
  fun `handles missing file initially and starts streaming once created`() {
    val logFile = tempFolder.root.toPath().resolve("created_later.log")
    val out = ByteArrayOutputStream()
    val tailer = LogTailer(logFile, PrintStream(out, true, StandardCharsets.UTF_8), pollIntervalMillis = 10)

    tailer.start()
    tailer.drain()
    assertEquals("", out.toString(StandardCharsets.UTF_8))

    Files.writeString(logFile, "appeared\n")
    tailer.close()
    assertEquals("appeared\n", out.toString(StandardCharsets.UTF_8))
  }

  @Test
  fun `streams payload larger than internal read buffer`() {
    val logFile = tempFolder.newFile("large.log").toPath()
    val out = ByteArrayOutputStream()
    val payload = "0123456789abcdef\n".repeat(1500) // ~25 KB (> 8 KB buffer)

    val tailer = LogTailer(logFile, PrintStream(out, true, StandardCharsets.UTF_8), pollIntervalMillis = 10)
    tailer.start()
    Files.writeString(logFile, payload)
    tailer.close()

    assertEquals(payload, out.toString(StandardCharsets.UTF_8))
  }
}
