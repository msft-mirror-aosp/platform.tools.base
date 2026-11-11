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

package com.android.backup.testing

import com.android.backup.AbstractAdbServices
import com.android.backup.AdbServices.AdbOutput
import com.android.backup.BackupException
import com.android.backup.BackupTransport.D2D
import com.android.backup.ErrorCode
import com.android.tools.environment.log.NoopLogger
import com.android.utils.text.dropPrefix
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration

private const val BMGR_ENABLE = "bmgr enable "
private const val SET_TEST_MODE = "settings put secure backup_enable_testing_flows "
private const val SET_BACKUP_TYPE = "settings put secure backup_testing_flows_type "
private const val SET_TRANSPORT = "bmgr transport "
private const val LIST_TRANSPORT = "bmgr list transports"
private const val INIT_TRANSPORT = "bmgr init "
private const val BACKUP_NOW = "bmgr backupnow "
private const val RESTORE = "bmgr restore "
private const val DUMPSYS_GMSCORE = "dumpsys package com.google.android.gms"
private const val LAUNCH_PLAY_STORE = "am start market://details?id=com.google.android.gms"
private const val DUMPSYS_ACTIVITY = "dumpsys activity activities"
private const val LIST_PACKAGES = "pm list packages"
private const val CHECK_PLAY_STORE = "pm resolve-activity market://details?id=com.android.vending"
private const val CLEAR_APP_DATA = "pm clear "
private const val DUMPSYS_PACKAGE = "dumpsys package "
private const val DUMPSYS_PACKAGES = "dumpsys package"
private const val GRANT_PERMISSION = "pm grant "
private const val GET_CURRENT_USER = "am get-current-user"
private const val DUMPSYS_BACKUP_USERS = "dumpsys backup users"
private const val DUMPSYS_BACKUP = "dumpsys backup"

/** A fake [com.android.backup.AdbServices] */
class FakeAdbServices(
  serialNumber: String = "serial",
  totalSteps: Int = 10,
  minGmsVersion: Int = 100,
  private val debuggableApps: List<String> = listOf("com.app"),
) : AbstractAdbServices(serialNumber, NoopLogger(), FakeProgressListener(), totalSteps, minGmsVersion) {

  override val ioContext = EmptyCoroutineContext

  sealed class CommandOverride(val command: String) {
    class Output(command: String, private val stdout: String, private val stderr: String = "") : CommandOverride(command) {

      override fun handle(errorCode: ErrorCode) = AdbOutput(stdout, stderr)
    }

    class Throw(command: String) : CommandOverride(command) {

      override fun handle(errorCode: ErrorCode): AdbOutput {
        throw BackupException(errorCode, "Fake failure")
      }
    }

    abstract fun handle(errorCode: ErrorCode): AdbOutput
  }

  /** The last line that a command ran with, and how long it waits for more output after that line */
  class LastLine(val regex: Regex, val settleTime: Duration)

  private val commandOverrides = mutableMapOf<String, CommandOverride>()
  private val contentOverrides = mutableMapOf<String, String>()
  private var commandInterceptor: (suspend (command: String) -> Unit)? = null

  var bmgrEnabled = false
  var failReadWriteContent = false

  /** Runs at the start of each content transfer, with the URI of the content */
  var onContentTransfer: suspend (String) -> Unit = {}

  var testMode = 0
  var transports =
    listOf(
      "com.android.localtransport/.LocalTransport",
      "com.google.android.gms/.backup.migrate.service.D2dTransport",
      "com.google.android.gms/.backup.BackupTransportService",
    )
  var activeTransport = "com.google.android.gms/.backup.BackupTransportService"
  private val commands = mutableListOf<String>()
  private val lastLines = mutableMapOf<String, LastLine>()
  private val pushedFiles = mutableListOf<String>()

  fun getCommands(): List<String> = commands

  /** Returns the commands that ran with a last line, and those last lines */
  fun getLastLines(): Map<String, LastLine> = lastLines

  fun getProgress() = (progressListener as FakeProgressListener).getSteps()

  override suspend fun executeCommand(command: String, errorCode: ErrorCode): AdbOutput {
    val command = command.replace("'", "")
    commands.add(command)
    commandInterceptor?.invoke(command)
    val result = commandOverrides[command]?.handle(errorCode)
    if (result != null) {
      return result
    }
    val out =
      when {
        command == "bmgr enabled" -> handleBmgrEnabled()
        command.startsWith(BMGR_ENABLE) -> handleEnableBmgr(command)
        command.startsWith(SET_TEST_MODE) -> handleSetTestMode(command)
        command.startsWith(SET_TRANSPORT) -> handleSetTransport(command)
        command == LIST_TRANSPORT -> handleListTransports()
        command.startsWith(INIT_TRANSPORT) -> handleInitTransport(command)
        command.startsWith(SET_BACKUP_TYPE) -> handleBackupType()
        command.startsWith(BACKUP_NOW) -> handleBackupNow(command)
        command.startsWith(RESTORE) -> handleRestore()
        command.startsWith(LIST_PACKAGES) -> handleListPackages()
        command == CHECK_PLAY_STORE -> handleCheckPlayStore()
        command == DUMPSYS_GMSCORE -> handleDumpsysGmsCore()
        command == LAUNCH_PLAY_STORE -> handleLaunchPlayStore()
        command == DUMPSYS_ACTIVITY -> handleDumpsysActivity()
        command.startsWith(CLEAR_APP_DATA) -> handleClearAppData()
        command.startsWith(DUMPSYS_PACKAGE) -> handleDumpsysApp(command)
        command == DUMPSYS_PACKAGES -> handleDumpsysPackages()
        command.startsWith(GRANT_PERMISSION) -> handleGrantPermission()
        command == GET_CURRENT_USER -> handleGetCurrentUser()
        command == DUMPSYS_BACKUP_USERS -> handleDumpsysBackupUsers()
        command == DUMPSYS_BACKUP -> handleDumpsysBackup()
        else -> throw NotImplementedError("Command '$command' is not implemented")
      }
    return out
  }

  override suspend fun executeCommand(command: String, errorCode: ErrorCode, lastLine: Regex, settleTime: Duration): AdbOutput {
    lastLines[command.replace("'", "")] = LastLine(lastLine, settleTime)
    return executeCommand(command, errorCode)
  }

  @Suppress("BlockingMethodInNonBlockingContext")
  override suspend fun readContent(outputStream: OutputStream, uri: String) {
    if (failReadWriteContent) {
      throw IOException()
    }
    onContentTransfer(uri)
    val content = contentOverrides[uri] ?: uri
    outputStream.write(content.toByteArray())
  }

  override suspend fun writeContent(inputStream: InputStream, uri: String) {
    if (failReadWriteContent) {
      throw IOException()
    }
    onContentTransfer(uri)
    pushedFiles.add(uri)
  }

  fun addCommandOverride(override: CommandOverride): FakeAdbServices {
    commandOverrides[override.command] = override
    return this
  }

  fun addContentOverride(uri: String, content: String): FakeAdbServices {
    contentOverrides[uri] = content
    return this
  }

  fun setCommandInterceptor(interceptor: suspend (command: String) -> Unit): FakeAdbServices {
    commandInterceptor = interceptor
    return this
  }

  private fun handleBmgrEnabled(): AdbOutput {
    return when (bmgrEnabled) {
      true -> "Backup Manager currently enabled"
      false -> "Backup Manager currently disabled"
    }.asStdout()
  }

  private fun handleEnableBmgr(command: String): AdbOutput {
    bmgrEnabled = command.dropPrefix(BMGR_ENABLE).toBoolean()
    return "".asStdout()
  }

  private fun handleSetTestMode(command: String): AdbOutput {
    testMode = command.dropPrefix(SET_TEST_MODE).toInt()
    return "".asStdout()
  }

  private fun handleBackupType(): AdbOutput {
    return "".asStdout()
  }

  private fun handleSetTransport(command: String): AdbOutput {
    val asComponent = command.contains(" -c ")
    if (asComponent) {
      val transport = command.dropPrefix("$SET_TRANSPORT-c ")
      activeTransport = transport.takeIf { transport != D2D.componentName } ?: D2D.className
      return "Success. Selected transport: $activeTransport".asStdout()
    } else {
      val oldTransport = activeTransport
      activeTransport = command.dropPrefix(SET_TRANSPORT)
      return "Selected transport $activeTransport (formerly $oldTransport)".asStdout()
    }
  }

  private fun handleListTransports(): AdbOutput {
    return transports
      .joinToString("\n") {
        val active = if (it == activeTransport) "*" else " "
        "  $active $it"
      }
      .asStdout()
  }

  private fun handleInitTransport(command: String): AdbOutput {
    val transport = command.dropPrefix(INIT_TRANSPORT)
    // In production, even if the transport doesn't exist, the commends succeeds. We just use this
    // condition as an easy way to trigger an error.
    return when (transport in transports) {
      true -> "Initialization result: 0"
      false -> "Error: $transport not supported"
    }.asStdout()
  }

  private fun handleDumpsysGmsCore(): AdbOutput {
    // Small extract of actual command
    return """
    Packages:
      Package [com.google.android.gms] (19e117e):
        userId=10105
        versionCode=242335038 minSdk=31 targetSdk=34
        minExtensionVersions=[]
        versionName=24.23.35 (190400-646585959)
    """
      .trimIndent()
      .asStdout()
  }

  private fun handleBackupNow(command: String): AdbOutput {
    val applicationId = command.split(' ')[3]
    return """
    Package $applicationId with result: Success
    => Event{AGENT / AGENT_LOGGING_RESULTS : package = $applicationId(v20230101), results = []}
    Backup finished with result: Success
  """
      .trimIndent()
      .asStdout()
  }

  private fun handleLaunchPlayStore(): AdbOutput {
    return "Starting: Intent { act=android.intent.action.VIEW dat=market://details/... }".asStdout()
  }

  private fun handleDumpsysActivity(): AdbOutput {
    return """
    ACTIVITY MANAGER SETTINGS (dumpsys activity settings) activity_manager_constants:
    ...
      mFocusedApp=ActivityRecord{b47d1f u0 com.app/.MainActivity t224}
    ...
    """
      .trimIndent()
      .asStdout()
  }

  private fun handleListPackages(): AdbOutput {
    return "".asStdout()
  }

  private fun handleClearAppData(): AdbOutput {
    return "Success".asStdout()
  }

  private fun handleGrantPermission(): AdbOutput {
    return "".asStdout()
  }

  private fun handleGetCurrentUser(): AdbOutput {
    return "0".asStdout()
  }

  private fun handleDumpsysBackupUsers() = "Backup Manager is running for users: 0".asStdout()

  private fun handleDumpsysBackup(): AdbOutput {
    // Small extract of actual command
    return buildString {
      val enabled = if (bmgrEnabled) "enabled" else "disabled"
      appendLine("Backup Manager is $enabled / setup complete / not pending init")
      appendLine("Auto-restore is enabled")
      appendLine("No backups running")
      appendLine("Transport whitelist:")
      appendLine("    com.google.android.gms/.backup.BackupTransportService")
      appendLine("Available transports:")
      transports.forEach {
        val active = if (it == activeTransport) "*" else " "
        appendLine("  $active $it")
        appendLine("       destination: ...")
        appendLine("       intent: null")
      }
      appendLine("Pending init: 0")
    }
      .asStdout()
  }

  private fun handleDumpsysApp(command: String): AdbOutput {
    val applicationId = command.split(' ').last()
    return """
      Packages:
        Package [$applicationId] (a4101a8):
          pkgFlags=[ DEBUGGABLE HAS_CODE ALLOW_CLEAR_USER_DATA TEST_ONLY ALLOW_BACKUP ]
          User 0: ...
            ...
            runtime permissions:
              permission1: granted=true, true=[ USER_SENSITIVE_WHEN_GRANTED|USER_SENSITIVE_WHEN_DENIED]
    """
      .trimIndent()
      .asStdout()
  }

  private fun handleDumpsysPackages(): AdbOutput {
    return buildString {
      debuggableApps.forEach {
        append(
          """
      Packages:
        Package [$it] (a4101a8):
          pkgFlags=[ DEBUGGABLE HAS_CODE ALLOW_CLEAR_USER_DATA TEST_ONLY ALLOW_BACKUP ]
          User 0: ...
            ...
            runtime permissions:
              permission1: granted=true, true=[ USER_SENSITIVE_WHEN_GRANTED|USER_SENSITIVE_WHEN_DENIED]
    """
            .trimIndent()
        )
      }
    }
      .asStdout()
  }

  private fun handleCheckPlayStore(): AdbOutput {
    return """
    priority=0 preferredOrder=0 match=0x308000 specificIndex=-1 isDefault=true
    ActivityInfo:
      name=com.google.android.finsky.activities.MarketDeepLinkHandlerActivity
      packageName=com.android.vending
      enabled=true exported=true directBootAware=false
      taskAffinity=com.android.vending.inlinedetails targetActivity=null persistableMode=PERSIST_ROOT_ONLY
      ...

    """
      .trimIndent()
      .asStdout()
  }

  private fun handleRestore(): AdbOutput {
    return "restoreFinished: 0\n".asStdout()
  }
}

private fun String.asStdout() = AdbOutput(this, "")
