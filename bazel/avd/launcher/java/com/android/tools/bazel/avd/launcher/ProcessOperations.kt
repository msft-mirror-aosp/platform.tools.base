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
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.TimeUnit

data class CommandResult(
  val exitCode: Int,
  val stdout: String,
  val stderr: String = "",
  val timedOut: Boolean = false,
)

interface StartedProcess {
  val pid: Long

  fun waitFor(): Int

  fun killDescendantsAndSelf()
}

interface ProcessOperations {
  fun runCommand(
    command: List<String>,
    env: Map<String, String>,
    timeoutSeconds: Long? = null,
    mergeStderr: Boolean = false,
  ): CommandResult

  fun startDetachedEmulatorWatcher(
    pidFile: Path,
    logFile: Path,
    emulatorCommand: List<String>,
    env: Map<String, String>,
  ): StartedProcess

  fun isProcessAlive(pid: Long): Boolean

  fun commandLineOf(pid: Long): String?

  fun descendantPids(pid: Long): List<Long>

  fun sendSignal(pid: Long, force: Boolean)

  fun sleepMillis(millis: Long)

  fun elapsedSecondsSince(startNanos: Long): Long

  fun nowNanos(): Long
}

class SystemProcessOperations : ProcessOperations {

  override fun runCommand(
    command: List<String>,
    env: Map<String, String>,
    timeoutSeconds: Long?,
    mergeStderr: Boolean,
  ): CommandResult {
    val pb = ProcessBuilder(command)
    pb.environment().putAll(env)
    pb.redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
    pb.redirectErrorStream(mergeStderr)

    val process =
      try {
        pb.start()
      } catch (e: IOException) {
        val message = e.message.orEmpty()
        return CommandResult(
          exitCode = 127,
          stdout = if (mergeStderr) message else "",
          stderr = if (mergeStderr) "" else message,
        )
      }

    val stdoutBuffer = ByteArrayOutputStream()
    val stderrBuffer = ByteArrayOutputStream()

    val stdoutThread = Thread {
      try {
        process.inputStream.copyTo(stdoutBuffer)
      } catch (_: IOException) {
        // Stream closed when process is terminated.
      }
    }
    stdoutThread.isDaemon = true
    stdoutThread.start()

    val stderrThread =
      if (!mergeStderr) {
        Thread {
          try {
            process.errorStream.copyTo(stderrBuffer)
          } catch (_: IOException) {
            // Stream closed when process is terminated.
          }
        }
          .apply {
            isDaemon = true
            start()
          }
      } else {
        null
      }

    val finished =
      if (timeoutSeconds != null) {
        process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
      } else {
        process.waitFor()
        true
      }

    if (!finished) {
      terminateProcessTree(process)
      stdoutThread.join(1000)
      stderrThread?.join(1000)
      return CommandResult(
        exitCode = 124,
        stdout = stdoutBuffer.toString(StandardCharsets.UTF_8),
        stderr = stderrBuffer.toString(StandardCharsets.UTF_8),
        timedOut = true,
      )
    }

    stdoutThread.join()
    stderrThread?.join()
    return CommandResult(
      exitCode = process.exitValue(),
      stdout = stdoutBuffer.toString(StandardCharsets.UTF_8),
      stderr = stderrBuffer.toString(StandardCharsets.UTF_8),
      timedOut = false,
    )
  }

  override fun startDetachedEmulatorWatcher(
    pidFile: Path,
    logFile: Path,
    emulatorCommand: List<String>,
    env: Map<String, String>,
  ): StartedProcess {
    // Run the emulator via a tiny bash watcher so this JVM can exit after boot without staying
    // resident in memory while still recording the emulator's exit code/signal to the log file
    // if it crashes or is OOM-killed during tests.
    val command = listOf("/bin/bash", "-c", WATCHER_SCRIPT, "emulator-watcher", pidFile.toString()) + emulatorCommand

    val pb = ProcessBuilder(command)
    pb.environment().putAll(env)
    // Detach stdin/stdout/stderr completely so the parent caller (e.g. Bazel or Emulator.java)
    // does not wait for the detached emulator or watcher to close pipes after this launcher exits.
    pb.redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
    pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()))
    pb.redirectError(ProcessBuilder.Redirect.appendTo(logFile.toFile()))

    val process = pb.start()
    return object : StartedProcess {
      override val pid: Long
        get() = process.pid()

      override fun waitFor(): Int = process.waitFor()

      override fun killDescendantsAndSelf() {
        // Stop child processes before the watcher exits and children are reparented.
        val descendants = process.toHandle().descendants().toList()
        descendants.forEach { it.destroyForcibly() }
        process.destroy()
      }
    }
  }

  override fun isProcessAlive(pid: Long): Boolean = ProcessHandle.of(pid).map { it.isAlive }.orElse(false)

  override fun commandLineOf(pid: Long): String? {
    val handle = ProcessHandle.of(pid).orElse(null) ?: return null
    val fromHandle = handle.info().commandLine().orElse(null)
    if (!fromHandle.isNullOrBlank()) {
      return fromHandle
    }
    val result = runCommand(listOf("ps", "-o", "args=", "-p", pid.toString()), emptyMap(), 5)
    return result.stdout.trim().takeIf { result.exitCode == 0 && it.isNotEmpty() }
  }

  override fun descendantPids(pid: Long): List<Long> {
    val handle = ProcessHandle.of(pid).orElse(null) ?: return emptyList()
    return handle.descendants().map { it.pid() }.toList()
  }

  override fun sendSignal(pid: Long, force: Boolean) {
    ProcessHandle.of(pid).ifPresent { handle ->
      if (force) {
        handle.destroyForcibly()
      } else {
        handle.destroy()
      }
    }
  }

  override fun sleepMillis(millis: Long) {
    Thread.sleep(millis)
  }

  override fun elapsedSecondsSince(startNanos: Long): Long = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - startNanos)

  override fun nowNanos(): Long = System.nanoTime()

  private fun terminateProcessTree(process: Process) {
    val descendants = process.toHandle().descendants().toList()
    descendants.forEach { it.destroy() }
    process.destroy()
    if (!process.waitFor(1, TimeUnit.SECONDS)) {
      descendants.forEach { it.destroyForcibly() }
      process.destroyForcibly()
    }
  }

  companion object {
    private val WATCHER_SCRIPT =
      """
      pid_file="${'$'}1"
      shift
      "${'$'}@" &
      child_pid=${'$'}!
      if ! (printf '%s\n' "${'$'}child_pid" > "${'$'}pid_file.tmp" && mv "${'$'}pid_file.tmp" "${'$'}pid_file"); then
        rm -f "${'$'}pid_file.tmp" 2>/dev/null
        kill -9 "${'$'}child_pid" 2>/dev/null
      fi
      wait "${'$'}child_pid"
      exit_code=${'$'}?
      exit_reason=""
      if [ "${'$'}exit_code" -gt 128 ]; then
        signal_name="${'$'}(kill -l ${'$'}((exit_code - 128)) 2>/dev/null)"
        if [ -n "${'$'}signal_name" ]; then
          exit_reason=" (signal ${'$'}((exit_code - 128)): ${'$'}signal_name)"
        fi
      fi
      echo "Emulator process ${'$'}child_pid exited with code ${'$'}{exit_code}${'$'}{exit_reason} at ${'$'}(date)."
      """
        .trimIndent()
  }
}
