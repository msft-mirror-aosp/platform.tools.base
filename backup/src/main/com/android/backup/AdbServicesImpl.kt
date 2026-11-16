/*
 * Copyright (C) 2024 The Android Open Source Project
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
package com.android.backup

import com.android.adblib.AdbSession
import com.android.adblib.OutputStreamCollector
import com.android.adblib.ShellCommand
import com.android.adblib.ShellCommandOutput
import com.android.adblib.ShellCommandOutputElement
import com.android.adblib.ShellCommandOutputElement.ExitCode
import com.android.adblib.ShellCommandOutputElement.StderrLine
import com.android.adblib.ShellCommandOutputElement.StdoutLine
import com.android.adblib.TextShellV2Collector
import com.android.adblib.connectedDevicesTracker
import com.android.adblib.device
import com.android.adblib.shellCommand
import com.android.adblib.withLineCollector
import com.android.adblib.withTextCollector
import com.android.backup.AdbServices.AdbOutput
import com.android.backup.ErrorCode.DEVICE_DISCONNECTED
import com.android.backup.ErrorCode.UNEXPECTED_ERROR
import com.android.tools.environment.Logger
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.time.Duration
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withTimeoutOrNull

/** Provides backup services for a specific device */
internal class AdbServicesImpl(
  private val adbSession: AdbSession,
  serialNumber: String,
  logger: Logger,
  progressListener: BackupProgressListener?,
  totalSteps: Int,
  minGmsVersion: Int,
) : AbstractAdbServices(serialNumber, logger, progressListener, totalSteps, minGmsVersion) {

  override val ioContext = adbSession.ioDispatcher

  override suspend fun executeCommand(command: String, errorCode: ErrorCode): AdbOutput =
    execute(command, errorCode) { withCollector(TextShellV2Collector()).execute().first() }

  // TODO(b/594697192): Once bmgr exits promptly on newer Android releases, check the device API
  // level and only close the shell stream early on older devices.
  override suspend fun executeCommand(command: String, errorCode: ErrorCode, lastLine: Regex, settleTime: Duration): AdbOutput =
    execute(command, errorCode) { withLineCollector().execute().collectUntil(lastLine, settleTime) }

  private suspend fun execute(command: String, errorCode: ErrorCode, collect: suspend ShellCommand<*>.() -> ShellCommandOutput): AdbOutput {
    val output =
      try {
        adbSession.deviceServices.shellCommand(deviceSelector, command).collect()
      } catch (e: IOException) {
        val connectedDevice = adbSession.connectedDevicesTracker.device(serialNumber)
        val code = if (connectedDevice != null) DEVICE_DISCONNECTED else UNEXPECTED_ERROR
        throw BackupException(code, "Failed to run '$command' on $serialNumber", e)
      }

    if (logger.isDebugEnabled) {
      logger.debug("Executed on '$serialNumber': '$command' ${output.describe()}")
      // Log each line separately, so it shows up in the log file with the complete prefix
      output.describe().lines().filter { it.isNotEmpty() }.forEach { logger.debug("  $it") }
    }
    if (output.exitCode != 0) {
      throw BackupException(errorCode, "Failed to run '$command' on $serialNumber\n${output.describe()}")
    }
    return AdbOutput(output.stdout.trimEnd('\n'), output.stderr.trimEnd('\n'))
  }

  override suspend fun readContent(outputStream: OutputStream, uri: String, user: String) {
    val stderrStream = ByteArrayOutputStream()
    stderrStream.use {
      adbSession.deviceServices
        .shellCommand(deviceSelector, contentCommand("read", uri, user))
        .withCollector(OutputStreamCollector(adbSession, outputStream, stderrStream))
        .execute()
        .first()
    }
    val stderr = stderrStream.toString()
    if (stderr.isNotEmpty()) {
      throw BackupException(ErrorCode.READ_CONTENT_FAILED, "Error reading content $uri: $stderr")
    }
  }

  override suspend fun writeContent(inputStream: InputStream, uri: String, user: String) {
    val output =
      adbSession.deviceServices
        .shellCommand(deviceSelector, contentCommand("write", uri, user))
        .withStdin(adbSession.channelFactory.wrapInputStream(inputStream))
        .withTextCollector()
        .execute()
        .first()
    val stderr = output.stderr
    if (stderr.isNotEmpty()) {
      throw BackupException(ErrorCode.WRITE_CONTENT_FAILED, "Error writing content $uri: $stderr")
    }
  }
}

internal fun contentCommand(operation: String, uri: String, user: String): String {
  checkUserId(user)
  return "content $operation --user $user --uri $uri"
}

/**
 * Collects the output of a shell command until one of its stdout lines matches [lastLine], and after that for as long as more output
 * arrives within [settleTime] of the previous one. Cancelling the stream closes the `shell,v2` channel so `adbd` sends `SIGHUP` and reaps
 * the finished process instead of waiting for `app_process` JVM shutdown. Without a matching line, collects output until the command exits.
 *
 * @return The collected output, with exit code 0 when closed after [lastLine].
 */
internal suspend fun Flow<ShellCommandOutputElement>.collectUntil(lastLine: Regex, settleTime: Duration): ShellCommandOutput =
  coroutineScope {
    val stdout = mutableListOf<String>()
    val stderr = mutableListOf<String>()
    var exitCode = 0
    var lastLineSeen = false
    val elements = produceIn(this)
    while (true) {
      val result = if (lastLineSeen) withTimeoutOrNull(settleTime) { elements.receiveCatching() } else elements.receiveCatching()
      // The output of a command that failed ends with the cause of the failure.
      result?.exceptionOrNull()?.let { throw it }
      when (val element = result?.getOrNull() ?: break) {
        is StdoutLine -> {
          stdout.add(element.contents)
          lastLineSeen = lastLineSeen || lastLine.matches(element.contents)
        }
        is StderrLine -> stderr.add(element.contents)
        is ExitCode -> exitCode = element.exitCode
      }
    }
    elements.cancel()
    ShellCommandOutput(stdout.joinToString("\n"), stderr.joinToString("\n"), exitCode)
  }

private fun ShellCommandOutput.describe() = buildString {
  append("Exit code: $exitCode\n")
  if (stdout.isNotEmpty()) {
    append("Stdout:\n${stdout}\n")
  }
  if (stderr.isNotEmpty()) {
    append("Stdout:\n${stderr}\n")
  }
}
