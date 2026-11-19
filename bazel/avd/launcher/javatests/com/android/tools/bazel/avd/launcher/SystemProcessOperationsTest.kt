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

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SystemProcessOperationsTest {

  @Rule @JvmField val tempFolder = TemporaryFolder()

  private val ops = SystemProcessOperations()

  @Test
  fun `runCommand separates stdout and stderr when mergeStderr is false`() {
    val result =
      ops.runCommand(
        listOf("/bin/bash", "-c", "echo out-line; echo err-line >&2"),
        emptyMap(),
        mergeStderr = false,
      )

    assertEquals(0, result.exitCode)
    assertFalse(result.timedOut)
    assertEquals("out-line\n", result.stdout)
    assertEquals("err-line\n", result.stderr)
  }

  @Test
  fun `runCommand merges stderr into stdout when mergeStderr is true`() {
    val result =
      ops.runCommand(
        listOf("/bin/bash", "-c", "echo out-line; echo err-line >&2"),
        emptyMap(),
        mergeStderr = true,
      )

    assertEquals(0, result.exitCode)
    assertTrue(result.stdout.contains("out-line"))
    assertTrue(result.stdout.contains("err-line"))
    assertEquals("", result.stderr)
  }

  @Test
  fun `runCommand passes environment variables to child process`() {
    val result =
      ops.runCommand(
        listOf("/bin/bash", "-c", "printf '%s' \"\$CUSTOM_TEST_VAR\""),
        mapOf("CUSTOM_TEST_VAR" to "hello-env"),
      )

    assertEquals(0, result.exitCode)
    assertEquals("hello-env", result.stdout)
  }

  @Test
  fun `runCommand returns 127 for non-existent executable`() {
    val result = ops.runCommand(listOf("/non/existent/binary/xyz"), emptyMap())
    assertEquals(127, result.exitCode)
    assertFalse(result.timedOut)
    assertEquals("", result.stdout)
    assertTrue("Expected IOException message in stderr", result.stderr.isNotEmpty())
  }

  @Test
  fun `runCommand routes start failure message to stdout when mergeStderr is true`() {
    val result = ops.runCommand(listOf("/non/existent/binary/xyz"), emptyMap(), mergeStderr = true)
    assertEquals(127, result.exitCode)
    assertFalse(result.timedOut)
    assertTrue("Expected IOException message in stdout", result.stdout.isNotEmpty())
    assertEquals("", result.stderr)
  }

  @Test
  fun `runCommand enforces timeout and kills timed-out subprocess`() {
    val result = ops.runCommand(listOf("/bin/bash", "-c", "sleep 30"), emptyMap(), timeoutSeconds = 1)
    assertTrue(result.timedOut)
    assertEquals(124, result.exitCode)
  }

  @Test
  fun `runCommand redirects child stdin to dev null so stdin reads get immediate EOF`() {
    val result = ops.runCommand(listOf("/bin/bash", "-c", "cat"), emptyMap(), timeoutSeconds = 5)
    assertFalse(result.timedOut)
    assertEquals(0, result.exitCode)
    assertEquals("", result.stdout)
  }

  @Test
  fun `startDetachedEmulatorWatcher records PID and logs normal exit code`() {
    val pidFile = tempFolder.root.toPath().resolve("normal.pid")
    val logFile = tempFolder.root.toPath().resolve("normal.log")
    Files.createFile(logFile)

    val watcher =
      ops.startDetachedEmulatorWatcher(
        pidFile = pidFile,
        logFile = logFile,
        emulatorCommand = listOf("/bin/bash", "-c", "echo hello-from-emu; exit 42"),
        env = emptyMap(),
      )

    assertEquals(0, watcher.waitFor())
    assertTrue(Files.isRegularFile(pidFile))
    val logContent = Files.readString(logFile)
    assertTrue(logContent.contains("hello-from-emu"))
    assertTrue("Expected exit code 42 in log: $logContent", logContent.contains("exited with code 42 at"))
    assertFalse("Did not expect signal suffix for exit 42: $logContent", logContent.contains("(signal"))
  }

  @Test
  fun `startDetachedEmulatorWatcher logs SIGKILL exit code and signal name`() {
    val pidFile = tempFolder.root.toPath().resolve("sigkill.pid")
    val logFile = tempFolder.root.toPath().resolve("sigkill.log")
    Files.createFile(logFile)

    val watcher =
      ops.startDetachedEmulatorWatcher(
        pidFile = pidFile,
        logFile = logFile,
        emulatorCommand = listOf("/bin/bash", "-c", "echo emulator-started; sleep 30"),
        env = emptyMap(),
      )

    val childPid = awaitPid(pidFile)
    assertTrue(ops.isProcessAlive(childPid))

    ops.sendSignal(childPid, force = true)
    assertEquals(0, watcher.waitFor())

    val logContent = Files.readString(logFile)
    assertTrue("Expected exit code 137 in log: $logContent", logContent.contains("exited with code 137"))
    assertTrue("Expected KILL signal name in log: $logContent", logContent.contains("KILL"))
  }

  @Test
  fun `commandLineOf, descendantPids, and SIGTERM sendSignal work on real process tree`() {
    val pidFile = tempFolder.root.toPath().resolve("tree.pid")
    val logFile = tempFolder.root.toPath().resolve("tree.log")
    Files.createFile(logFile)

    // Spawn a bash process with a recognizable marker argument and a child sleep process.
    val watcher =
      ops.startDetachedEmulatorWatcher(
        pidFile = pidFile,
        logFile = logFile,
        emulatorCommand = listOf("/bin/bash", "-c", "sleep 30 & wait", "fake-emu", "-port", "5598"),
        env = emptyMap(),
      )

    val parentPid = awaitPid(pidFile)
    try {
      // Wait briefly for the child sleep process to start.
      var descendants = emptyList<Long>()
      for (i in 0 until 50) {
        descendants = ops.descendantPids(parentPid)
        if (descendants.isNotEmpty()) break
        Thread.sleep(50)
      }
      assertTrue("Expected at least one descendant PID", descendants.isNotEmpty())

      val cmdLine = ops.commandLineOf(parentPid)
      assertNotNull(cmdLine)
      assertTrue("Expected '-port 5598' in command line: $cmdLine", cmdLine!!.contains("-port 5598"))

      // Clean up child and parent with SIGTERM.
      descendants.forEach { ops.sendSignal(it, force = false) }
      ops.sendSignal(parentPid, force = false)
      watcher.waitFor()
      assertFalse(ops.isProcessAlive(parentPid))
    } finally {
      ops.descendantPids(parentPid).forEach { ops.sendSignal(it, force = true) }
      ops.sendSignal(parentPid, force = true)
      watcher.killDescendantsAndSelf()
    }
  }

  private fun awaitPid(pidFile: Path): Long {
    for (i in 0 until 100) {
      if (Files.isRegularFile(pidFile)) {
        val pid = Files.readString(pidFile).trim().toLongOrNull()
        if (pid != null) return pid
      }
      Thread.sleep(50)
    }
    throw AssertionError("Timed out waiting for PID file $pidFile")
  }
}
