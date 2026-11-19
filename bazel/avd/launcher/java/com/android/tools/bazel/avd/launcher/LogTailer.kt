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

import java.io.Closeable
import java.io.IOException
import java.io.PrintStream
import java.io.RandomAccessFile
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tails a log file in a background daemon thread and forwards new bytes to [output].
 *
 * Replaces `tail -f` so the launcher can stream emulator output during boot and then detach cleanly when this JVM exits without leaving any
 * subprocess holding stdout open.
 */
class LogTailer(
  private val logFile: Path,
  private val output: PrintStream,
  private val pollIntervalMillis: Long = 100L,
) : Closeable {

  private val stopped = AtomicBoolean(false)
  private var offset: Long = 0L
  private var thread: Thread? = null

  fun start() {
    val tailThread = Thread(::runLoop, "emulator-log-tailer")
    tailThread.isDaemon = true
    thread = tailThread
    tailThread.start()
  }

  /** Flushes any bytes written to the log file so far. */
  @Synchronized
  fun drain() {
    val file = logFile.toFile()
    if (!file.isFile) {
      return
    }
    try {
      RandomAccessFile(file, "r").use { raf ->
        val length = raf.length()
        if (length <= offset) {
          return
        }
        raf.seek(offset)
        val buffer = ByteArray(8192)
        var remaining = length - offset
        while (remaining > 0) {
          val toRead = minOf(remaining, buffer.size.toLong()).toInt()
          val read = raf.read(buffer, 0, toRead)
          if (read <= 0) {
            break
          }
          output.write(buffer, 0, read)
          offset += read
          remaining -= read
        }
        output.flush()
      }
    } catch (_: IOException) {
      // Ignore transient read errors while the file is being written or cleaned up.
    }
  }

  private fun runLoop() {
    while (!stopped.get()) {
      drain()
      try {
        Thread.sleep(pollIntervalMillis)
      } catch (_: InterruptedException) {
        break
      }
    }
    drain()
  }

  override fun close() {
    stopped.set(true)
    val t = thread
    if (t != null) {
      t.interrupt()
      try {
        t.join(2000)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
      }
    }
    drain()
  }
}
