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

import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

/** Provides backup services for a specific device */
interface AdbServices {
  val ioContext: CoroutineContext

  /** Report progress of backup/restore */
  suspend fun reportProgress(text: String)

  /**
   * Execute a block of code after setting up the device for a backup/restore
   *
   * @param transport The backup transport to use for the operation
   * @param user The target Android user ID
   */
  suspend fun withSetup(transport: BackupTransport, user: String = USER_SYSTEM, block: suspend () -> Unit)

  /**
   * Initialize a backup transport
   *
   * @param transport The backup transport to initialize
   * @param user The target Android user ID
   */
  suspend fun initializeTransport(transport: String, user: String = USER_SYSTEM): Boolean

  /**
   * Execute a command on a device
   *
   * @param command A command to execute
   * @return The stdout of the command.
   * @throws BackupException on error
   */
  suspend fun executeCommand(command: String, errorCode: ErrorCode = ErrorCode.UNEXPECTED_ERROR): AdbOutput

  /**
   * Execute a command on a device, closing the shell stream once [lastLine] (and any output within [settleTime]) is printed so `adbd`
   * terminates the finished process without waiting for JVM shutdown. A command that does not print [lastLine] runs until it exits.
   *
   * @param command A command to execute
   * @param lastLine Matches the line that the command prints to stdout when all its work is done
   * @param settleTime How long to wait for more output after the last line, for a command that also prints from other threads
   * @return The output of the command.
   * @throws BackupException on error
   */
  suspend fun executeCommand(command: String, errorCode: ErrorCode, lastLine: Regex, settleTime: Duration = Duration.ZERO): AdbOutput =
    executeCommand(command, errorCode)

  /**
   * Reads a file from a Content Provider
   *
   * @param outputStream An [outputStream] to write the file to
   * @param uri The content URI
   * @param user The target Android user ID
   */
  suspend fun readContent(outputStream: OutputStream, uri: String, user: String = USER_SYSTEM)

  /**
   * Pushes a file to a device
   *
   * @param inputStream An [InputStream] to read the file contents from
   * @param uri The content URI
   * @param user The target Android user ID
   */
  suspend fun writeContent(inputStream: InputStream, uri: String, user: String = USER_SYSTEM)

  suspend fun backupNow(applicationId: String, type: BackupType, initOk: Boolean, user: String = USER_SYSTEM)

  suspend fun clearAppData(applicationId: String, user: String = USER_SYSTEM)

  suspend fun restore(token: String, applicationId: String, type: BackupType, initOk: Boolean, user: String = USER_SYSTEM)

  suspend fun sendUpdateGmsIntent()

  suspend fun getForegroundApplicationId(): String

  suspend fun getAppInfo(applicationId: String, withPermissions: Boolean = false, user: String? = null): AppInfo?

  suspend fun isPlayStoreInstalled(): Boolean

  suspend fun grantPermission(applicationId: String, permission: String, user: String = USER_SYSTEM)

  suspend fun getCurrentUser(): String

  suspend fun waitForBackupManager(user: String)

  class AdbOutput(val stdout: String, val stderr: String) {
    val out =
      """
      stdout:
      ---------------------------
      $stdout
      ---------------------------
      stderr:
      ---------------------------
      $stderr
      ---------------------------
    """
        .trimIndent()
  }

  suspend fun setTransport(transport: BackupTransport, user: String = USER_SYSTEM)

  suspend fun getDebuggableApps(): List<String>

  companion object {
    const val USER_SYSTEM = "0"
  }
}
