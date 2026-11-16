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

import com.android.adblib.DeviceSelector
import com.android.backup.AdbServices.Companion.USER_SYSTEM
import com.android.backup.BackupProgressListener.Step
import com.android.backup.BackupService.Companion.APPLICATION_ID_REGEX
import com.android.backup.ErrorCode.APP_STOPPED
import com.android.backup.ErrorCode.BACKUP_FAILED
import com.android.backup.ErrorCode.BACKUP_MANAGER_IS_NOT_RUNNING
import com.android.backup.ErrorCode.BACKUP_NOT_ACTIVATED
import com.android.backup.ErrorCode.BACKUP_NOT_SUPPORTED
import com.android.backup.ErrorCode.BMGR_ERROR_BACKUP
import com.android.backup.ErrorCode.BMGR_ERROR_RESTORE
import com.android.backup.ErrorCode.CANNOT_ENABLE_BMGR
import com.android.backup.ErrorCode.DEVICE_DISCONNECTED
import com.android.backup.ErrorCode.GMSCORE_IS_TOO_OLD
import com.android.backup.ErrorCode.GMSCORE_IS_TOO_OLD_NO_PLAY_STORE
import com.android.backup.ErrorCode.GMSCORE_NOT_FOUND
import com.android.backup.ErrorCode.PLAY_STORE_NOT_INSTALLED
import com.android.backup.ErrorCode.RESTORE_FAILED
import com.android.backup.ErrorCode.TRANSPORT_INIT_FAILED
import com.android.backup.ErrorCode.TRANSPORT_NOT_SELECTED
import com.android.backup.ErrorCode.UNEXPECTED_ERROR
import com.android.commands.bmgr.outputparser.BmgrError
import com.android.commands.bmgr.outputparser.BmgrOutputParser
import com.android.tools.environment.Logger
import com.android.utils.text.dropPrefix
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val SELECT_TRANSPORT_COMPONENT_SUCCESS = "Success. Selected transport: "
private val PACKAGE_VERSION_CODE_REGEX = "^ {4}versionCode=(?<version>\\d+).*$".toRegex()
private const val SECURE_SETTING_ENABLE_TESTING = "backup_enable_testing_flows"
private const val SECURE_SETTING_BACKUP_TYPE = "backup_testing_flows_type"
internal val CLEANUP_PROGRESS_TIMEOUT = 2.seconds
private val CLEANUP_TIMEOUT = 10.seconds
private const val RUNNING_USERS_PREFIX = "Backup Manager is running for users:"

/** How long to wait for monitor events after the last line of a bmgr command, which prints them from another thread */
private val MONITOR_SETTLE_TIME = 100.milliseconds

abstract class AbstractAdbServices(
  protected val serialNumber: String,
  protected val logger: Logger,
  protected val progressListener: BackupProgressListener?,
  private var totalSteps: Int,
  private var minGmsVersion: Int,
) : AdbServices {

  private var step = 0

  protected val deviceSelector = DeviceSelector.fromSerialNumber(serialNumber)

  override suspend fun reportProgress(text: String) {
    logger.info(text)
    if (step > totalSteps) {
      totalSteps = step
    }
    progressListener?.onStep(Step(++step, totalSteps, text))
  }

  override suspend fun withSetup(transport: BackupTransport, user: String, block: suspend () -> Unit) {
    checkUserId(user)
    verifyGmsCore()
    withBmgr(user) { state -> withTestMode(user) { withTransport(transport, state, user) { block() } } }
  }

  override suspend fun initializeTransport(transport: String, user: String): Boolean {
    val out = executeCommand(bmgrCommand(user, "init $transport"), TRANSPORT_INIT_FAILED, "Initialization result: -?\\d+".toRegex()).stdout
    val last = out.lines().last()
    return when (last) {
      "Initialization result: 0" -> true
      "Initialization result: -1000" -> {
        logger.warn("Failed to initialize '$transport': $out")
        false
      }
      else -> throw BackupException(TRANSPORT_INIT_FAILED, "Failed to initialize '$transport': $out")
    }
  }

  override suspend fun backupNow(applicationId: String, type: BackupType, initOk: Boolean, user: String) {
    setBackupType(type, user)
    val command = bmgrCommand(user, "backupnow @pm@ ${applicationId.quoted()} --non-incremental --monitor-verbose")
    val out = executeCommand(command, BACKUP_FAILED, "Backup finished with result: .*".toRegex(), MONITOR_SETTLE_TIME).stdout
    val errors = BmgrOutputParser.parseBmgrErrors(out)
    if (errors.isEmpty()) {
      return
    }
    if (errors.isAppStopped()) {
      throw BackupException(APP_STOPPED, "Application '$applicationId' is in a stopped state. Please launch the app and try again.")
    }
    val errorCode = if (initOk) BMGR_ERROR_BACKUP else TRANSPORT_INIT_FAILED
    val message = "Failed to backup '$applicationId':\n${errors.joinToString("\n") { it.message }}"
    throw BackupException(errorCode, message, BmgrException(command, out, errors))
  }

  override suspend fun clearAppData(applicationId: String, user: String) {
    val out = executeCommand(pmCommand("clear", user, applicationId.quoted())).stdout.trim()
    if (out != "Success") {
      // Don't throw if clear app data fails but log a warning.
      logger.warn("Failed to clear app data for package $applicationId")
    }
  }

  override suspend fun restore(token: String, applicationId: String, type: BackupType, initOk: Boolean, user: String) {
    setBackupType(type, user)
    val command = bmgrCommand(user, "restore $token ${applicationId.quoted()} --monitor-verbose")
    // Let bmgr restore exit naturally: bare "done" can appear in unescaped monitor payloads, and
    // async monitor callbacks can arrive after it.
    val out = executeCommand(command, RESTORE_FAILED).stdout
    val errors = BmgrOutputParser.parseBmgrErrors(out)
    if (errors.isEmpty()) {
      return
    }
    val errorCode = if (initOk) BMGR_ERROR_RESTORE else TRANSPORT_INIT_FAILED
    val message = "Failed to restore '$applicationId':\n${errors.joinToString("\n") { it.message }}"
    throw BackupException(errorCode, message, BmgrException(command, out, errors))
  }

  override suspend fun sendUpdateGmsIntent() {
    val out = executeCommand("am start market://details?id=com.google.android.gms")

    // The 'am' command reports errors in stderr
    val stdout = out.stdout
    val stderr = out.stderr
    if (!stderr.contains("Error") && stdout == "Starting: Intent { act=android.intent.action.VIEW dat=market://details/... }") {
      return
    }
    if (stderr.contains("Error: Activity not started, unable to resolve Intent")) {
      throw BackupException(PLAY_STORE_NOT_INSTALLED, "Failed to update GmsCore. Play Store not installed")
    } else {
      throw BackupException(UNEXPECTED_ERROR, "Failed to update GmsCore. Unexpected output: '$stdout\n$stderr'")
    }
  }

  override suspend fun getForegroundApplicationId(): String {
    val stdout = executeCommand("dumpsys activity activities").stdout
    val lines = stdout.lineSequence()
    val line = lines.find { it.contains("mFocusedApp=ActivityRecord") } ?: lines.find { it.contains("ResumedActivity: ActivityRecord") }
    if (line == null) {
      logger.warn("Could not detect foreground app. Unexpected output:\n$stdout")
      throw BackupException(UNEXPECTED_ERROR, "Could not detect foreground app. See log for detail")
    }
    val applicationId = line.substringBefore('/').substringAfterLast(' ')
    if (!APPLICATION_ID_REGEX.matches(applicationId)) {
      throw BackupException(UNEXPECTED_ERROR, "Unexpected application id found in: '$line'.")
    }
    return applicationId
  }

  /** Runs [block] with backup enabled for [user]. [block] receives the backup state from before that, or null if it could not be read. */
  private suspend fun withBmgr(user: String, block: suspend (BackupState?) -> Unit) {
    reportProgress("Checking if BMGR is enabled")
    val state = getBackupState(user)
    val bmgrEnabled = state?.enabled ?: isBmgrEnabled(user)
    if (bmgrEnabled) {
      block(state)
      return
    }
    totalSteps += 2
    reportProgress("Enabling BMGR")
    runWithCleanup(
      description = "disable BMGR",
      progressText = "Disabling BMGR",
      timeoutErrorCode = CANNOT_ENABLE_BMGR,
      cleanup = { enableBmgr(false, user) },
    ) {
      enableBmgr(true, user)
      block(state)
    }
  }

  private suspend fun verifyGmsCore() {
    reportProgress("Verifying Google services")
    val lines = executeCommand("dumpsys package com.google.android.gms").stdout.lineSequence().dropWhile { it != "Packages:" }
    val versionMatch = lines.firstNotNullOfOrNull { PACKAGE_VERSION_CODE_REGEX.matchEntire(it) }
    if (versionMatch == null) {
      throw BackupException(GMSCORE_NOT_FOUND, "Google Services not found on device")
    }
    val versionString = versionMatch.getGroup("version")
    val version = versionString.toIntOrNull() ?: 0
    if (version < minGmsVersion) {
      when (isPlayStoreInstalled()) {
        true ->
          throw BackupException(
            GMSCORE_IS_TOO_OLD,
            "The version of Google Play services installed on the device hasn't" +
              " been auto updated yet. To manually update, open the Google Play store on the" +
              " device and update manually. You may need to sign into an account.",
          )
        false ->
          throw BackupException(
            GMSCORE_IS_TOO_OLD_NO_PLAY_STORE,
            "The version of Google Play services installed on the device is not supported." +
              " Please use a device with an image that includes the Google Play store.",
          )
      }
    }
  }

  override suspend fun getAppInfo(applicationId: String, withPermissions: Boolean, user: String?): AppInfo? {
    val lines = executeCommand("dumpsys package ${applicationId.quoted()}").stdout.lines()
    val flags =
      lines.find { it.trim().startsWith("pkgFlags=") }?.substringAfter('[')?.substringBefore(']')?.trim()?.split(' ') ?: return null
    val allowBackup = flags.contains("ALLOW_BACKUP")
    val debuggable = flags.contains("DEBUGGABLE")

    val packageHeader = lines.dropWhile { !it.startsWith("  Package [$applicationId] ") }
    val userLines =
      if (user != null && packageHeader.isNotEmpty()) {
        val packageLines = packageHeader.drop(1).takeWhile { it.isEmpty() || it.startsWith("    ") }
        val userSection = packageLines.dropWhile { !it.startsWith("    User $user: ") }
        val userHeader = userSection.firstOrNull() ?: return null
        if ("installed=true" !in userHeader.split(' ')) {
          return null
        }
        userSection.drop(1).takeWhile { it.isEmpty() || it.startsWith("      ") }
      } else {
        emptyList()
      }

    val grantedPermissions = buildList {
      if (withPermissions) {
        assert(user != null) { "User must be specified if withPermissions is true" }
        userLines
          .dropWhile { it != "      runtime permissions:" }
          .drop(1)
          .takeWhile { it.startsWith("        ") }
          .filter { it.contains("granted=true") && !it.contains("ONE_TIME") }
          .forEach { add(it.trim().substringBefore(':')) }
      }
    }
    return AppInfo(debuggable, allowBackup, grantedPermissions)
  }

  override suspend fun isPlayStoreInstalled(): Boolean {
    try {
      val output = executeCommand("pm resolve-activity market://details?id=com.android.vending").stdout.trim()
      return output != "No activity found"
    } catch (e: BackupException) {
      // `pm list packages` can fail if the emulator is not ready yet but might also indicate a
      // problem.
      if (e.errorCode != DEVICE_DISCONNECTED) {
        logger.warn(e.message, e)
      }
      return false
    }
  }

  override suspend fun grantPermission(applicationId: String, permission: String, user: String) {
    try {
      executeCommand(pmCommand("grant", user, "${applicationId.quoted()} ${permission.quoted()}"))
    } catch (e: BackupException) {
      logger.warn("Failed to restore permission $permission on $applicationId", e)
    }
  }

  override suspend fun getDebuggableApps(): List<String> {
    return buildList {
      var packageName: String? = null
      executeCommand("dumpsys package").stdout.lineSequence().forEach { line ->
        if (line.startsWith("  Package [")) {
          packageName = line.substringAfter('[').substringBefore(']')
        }
        if (packageName != null && line.startsWith("    pkgFlags=[")) {
          val flags = line.substringAfter('[').substringBefore(']').trim().split(" ")
          if (flags.contains("DEBUGGABLE")) {
            add(packageName)
          }
          packageName = null
        }
      }
    }
  }

  override suspend fun getCurrentUser(): String {
    val user = executeCommand("am get-current-user").stdout.trim()
    if (user.isEmpty() || !user.all(Char::isDigit)) {
      throw BackupException(UNEXPECTED_ERROR, "Unexpected output from 'am get-current-user': '$user'")
    }
    return user
  }

  override suspend fun waitForBackupManager(user: String) {
    checkUserId(user)
    val running =
      withTimeoutOrNull(5.seconds) {
        while (true) {
          val runningUsers =
            executeCommand("dumpsys backup users")
              .stdout
              .lineSequence()
              .firstOrNull { it.startsWith(RUNNING_USERS_PREFIX) }
              ?.dropPrefix(RUNNING_USERS_PREFIX)
              ?.trim()
              ?.split(' ')
              .orEmpty()
          if (user in runningUsers) {
            return@withTimeoutOrNull true
          }
          delay(1.seconds)
        }
      }
    if (running == null) {
      throw BackupException(BACKUP_MANAGER_IS_NOT_RUNNING, "Backup manager is not running for user $user")
    }
  }

  private suspend fun withTestMode(user: String, block: suspend () -> Unit) {
    reportProgress("Enabling test mode")
    runWithCleanup(
      description = "disable test mode",
      progressText = "Disabling test mode",
      timeoutErrorCode = UNEXPECTED_ERROR,
      cleanup = { enableTestMode(false, user) },
    ) {
      enableTestMode(true, user)
      block()
    }
  }

  private suspend fun withTransport(transport: BackupTransport, state: BackupState?, user: String, block: suspend () -> Unit) {
    reportProgress("Setting backup transport")
    val oldTransport = if (state != null) state.transport else getCurrentTransport(user)
    if (oldTransport == transport.className) {
      block()
      return
    }
    totalSteps++
    runWithCleanup(
      description = "restore backup transport",
      progressText = "Restoring backup transport",
      timeoutErrorCode = TRANSPORT_NOT_SELECTED,
      bestEffort = true,
      cleanup = { restoreTransport(oldTransport, user) },
    ) {
      setTransportWithTimeout(transport, user)
      block()
    }
  }

  private suspend fun runWithCleanup(
    description: String,
    progressText: String,
    timeoutErrorCode: ErrorCode,
    bestEffort: Boolean = false,
    cleanup: suspend () -> Unit,
    block: suspend () -> Unit,
  ) {
    var primaryFailure: Throwable? = null
    try {
      block()
    } catch (t: Throwable) {
      primaryFailure = t
      throw t
    } finally {
      val cleanupFailure = runCleanup(description, progressText, timeoutErrorCode, cleanup)
      if (cleanupFailure != null) {
        if (primaryFailure != null) {
          if (cleanupFailure !== primaryFailure) {
            primaryFailure.addSuppressed(cleanupFailure)
          }
        } else if (!bestEffort) {
          throw cleanupFailure
        }
      }
    }
  }

  private suspend fun runCleanup(
    description: String,
    progressText: String,
    timeoutErrorCode: ErrorCode,
    block: suspend () -> Unit,
  ): Exception? =
    withContext(NonCancellable) {
      reportCleanupProgress(
        progressText,
        onError = { logger.warn("Failed to report progress '$progressText' on $serialNumber", it) },
        onTimeout = { logger.warn("Timed out reporting progress '$progressText' on $serialNumber") },
      )
      try {
        val completed = withTimeoutOrNull(CLEANUP_TIMEOUT) { block() }
        if (completed == null) {
          val timeoutException = BackupException(timeoutErrorCode, "Timed out trying to $description on $serialNumber")
          logger.warn("Failed to $description on $serialNumber", timeoutException)
          timeoutException
        } else {
          null
        }
      } catch (e: Exception) {
        logger.warn("Failed to $description on $serialNumber", e)
        e
      }
    }

  private suspend fun setTransportWithTimeout(transport: BackupTransport, user: String) {
    var lastException: BackupException? = null

    val completed =
      withTimeoutOrNull(5.seconds) {
        while (true) {
          try {
            setTransport(transport, user)
            break
          } catch (e: BackupException) {
            lastException = e
            logger.warn("Failed to set transport, retrying...", e)
            delay(1.seconds)
          }
        }
      }
    if (completed == null) {
      throw lastException ?: BackupException(TRANSPORT_NOT_SELECTED, "Timed out when setting transport")
    }
  }

  private suspend fun isBmgrEnabled(user: String): Boolean {
    val output = executeCommand(bmgrCommand(user, "enabled"), CANNOT_ENABLE_BMGR, "Backup Manager currently (enabled|disabled)".toRegex())
    val stdout = output.stdout.trim()
    val stderr = output.stderr.trim()
    return when {
      stdout == "Backup Manager currently enabled" -> true
      stdout == "Backup Manager currently disabled" -> false
      stderr.contains("Could not access the Backup Manager") ->
        throw BackupException(BACKUP_NOT_SUPPORTED, "Backup is not supported on this device")
      stderr.contains("Backup Manager is not activated") ->
        throw BackupException(BACKUP_NOT_ACTIVATED, "Backup is not activated on this device")
      else -> throw BackupException(CANNOT_ENABLE_BMGR, "Unexpected output from 'bmgr enabled':\n${output.out}")
    }
  }

  override suspend fun setTransport(transport: BackupTransport, user: String) {
    val lastLine = "Success\\. Selected transport: .*".toRegex()
    val output = executeCommand(bmgrCommand(user, "transport -c ${transport.componentName}"), TRANSPORT_NOT_SELECTED, lastLine)
    val selectTransportOut = output.stdout.trim()
    if (selectTransportOut != "$SELECT_TRANSPORT_COMPONENT_SUCCESS${transport.className}") {
      val detail = selectTransportOut.ifEmpty { output.stderr.trim() }
      throw BackupException(TRANSPORT_NOT_SELECTED, "Unexpected result from 'bmgr transport -c' command: $detail")
    }
  }

  private suspend fun restoreTransport(transport: String?, user: String) {
    if (transport == null) {
      return
    }
    executeCommand(
      bmgrCommand(user, "transport $transport"),
      TRANSPORT_NOT_SELECTED,
      "Selected transport .* \\(formerly .*\\)".toRegex(),
    )
  }

  private suspend fun getCurrentTransport(user: String): String? {
    val listTransportsOut = executeCommand(bmgrCommand(user, "list transports")).stdout
    val transports = listTransportsOut.lines()
    return transports.find { it.startsWith("  *") }?.dropPrefix("  * ")
  }

  /**
   * Reads the backup state of [user] from `dumpsys backup`
   *
   * @return The state, or null if the command fails (except with [DEVICE_DISCONNECTED]) or its output is not in the expected format
   */
  private suspend fun getBackupState(user: String): BackupState? {
    val stdout =
      try {
        executeCommand("dumpsys backup").stdout
      } catch (e: BackupException) {
        if (e.errorCode == DEVICE_DISCONNECTED) {
          logger.warn("Failed to read backup state from 'dumpsys backup' on $serialNumber: device disconnected", e)
          throw e
        }
        logger.warn("Failed to read backup state from 'dumpsys backup' on $serialNumber; falling back to bmgr", e)
        return null
      }
    // Section headers carry a "User <id>:" prefix for every user other than the system user (0).
    val prefix = if (user == USER_SYSTEM) "" else "User $user:"
    val userLines = stdout.lines().dropWhile { !it.startsWith("${prefix}Backup Manager is ") }
    val enabled =
      when (userLines.firstOrNull()?.substringBefore(" /")) {
        "${prefix}Backup Manager is enabled" -> true
        "${prefix}Backup Manager is disabled" -> false
        else -> return null
      }
    val transports = userLines.dropWhile { it != "${prefix}Available transports:" }
    if (transports.isEmpty()) {
      return null
    }
    // Each transport is on a line of its own, followed by more indented lines with its details.
    val transport = transports.drop(1).takeWhile { it.startsWith(" ") }.find { it.startsWith("  * ") }?.dropPrefix("  * ")
    return BackupState(enabled, transport)
  }

  private suspend fun enableBmgr(enabled: Boolean, user: String) {
    executeCommand(bmgrCommand(user, "enable $enabled"), CANNOT_ENABLE_BMGR, "Backup Manager now (enabled|disabled)".toRegex())
  }

  private suspend fun enableTestMode(enabled: Boolean, user: String) {
    executeCommand(settingsPutSecureCommand(user, SECURE_SETTING_ENABLE_TESTING, if (enabled) 1 else 0))
  }

  private suspend fun setBackupType(type: BackupType, user: String) {
    executeCommand(settingsPutSecureCommand(user, SECURE_SETTING_BACKUP_TYPE, type.type))
  }
}

internal suspend fun AdbServices.reportCleanupProgress(text: String, onError: (Exception) -> Unit = {}, onTimeout: () -> Unit = {}) {
  withContext(NonCancellable) {
    val reported =
      withTimeoutOrNull(CLEANUP_PROGRESS_TIMEOUT) {
        try {
          reportProgress(text)
        } catch (e: Exception) {
          currentCoroutineContext().ensureActive()
          onError(e)
        }
      }
    if (reported == null) {
      onTimeout()
    }
  }
}

internal fun checkUserId(user: String) {
  require(user.isNotEmpty() && user.all(Char::isDigit)) { "Invalid user id: '$user'" }
}

private fun bmgrCommand(user: String, args: String): String {
  checkUserId(user)
  return "bmgr --user $user $args"
}

private fun pmCommand(op: String, user: String, args: String): String {
  checkUserId(user)
  return "pm $op --user $user $args"
}

private fun settingsPutSecureCommand(user: String, key: String, value: Int): String {
  checkUserId(user)
  return "settings put --user $user secure $key $value"
}

/** Whether backup is enabled, and the name of the selected transport if there is one. */
private class BackupState(val enabled: Boolean, val transport: String?)

/** Get a named group value. Should only throw if the regex is bad. */
private fun MatchResult.getGroup(name: String) = groups[name]?.value ?: throw BackupException(UNEXPECTED_ERROR, "Group $name not found")

private fun List<BmgrError>.isAppStopped() = any { it.errorCode == "PACKAGE_STOPPED" }

/** Wrap a value in single quotes for /system/bin/sh -c, escaping embedded single quotes. */
private fun String.quoted() = "'" + replace("'", "'\\''") + "'"
