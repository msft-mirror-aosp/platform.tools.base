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

import com.android.backup.ErrorCode.BACKUP_FAILED
import com.android.backup.ErrorCode.BACKUP_MANAGER_IS_NOT_RUNNING
import com.android.backup.ErrorCode.CANNOT_ENABLE_BMGR
import com.android.backup.ErrorCode.DEVICE_DISCONNECTED
import com.android.backup.ErrorCode.GMSCORE_IS_TOO_OLD
import com.android.backup.ErrorCode.GMSCORE_NOT_FOUND
import com.android.backup.ErrorCode.PLAY_STORE_NOT_INSTALLED
import com.android.backup.ErrorCode.TRANSPORT_NOT_SELECTED
import com.android.backup.ErrorCode.UNEXPECTED_ERROR
import com.android.backup.testing.FakeAdbServices
import com.android.backup.testing.FakeAdbServices.CommandOverride.Output
import com.android.backup.testing.FakeAdbServices.CommandOverride.Throw
import com.android.backup.testing.FakeProgressListener
import com.android.tools.environment.Logger
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

private const val DUMPSYS_GMSCORE_CMD = "dumpsys package com.google.android.gms"

private const val LAUNCH_COMMAND = "am start market://details?id=com.google.android.gms"
private const val DUMPSYS_ACTIVITY = "dumpsys activity activities"
const val DUMPSYS_PACKAGE = "dumpsys package com.app"
private const val GET_CURRENT_USER = "am get-current-user"
private const val DUMPSYS_BACKUP = "dumpsys backup"
private const val LAUNCH_COMMAND_STDOUT_VALID = "Starting: Intent { act=android.intent.action.VIEW dat=market://details/... }"
private const val LAUNCH_COMMAND_STDERR_MISSING_STORE = "Error: Activity not started, unable to resolve Intent"

private val DUMPSYS_ACTIVITY_VALID_1 =
  """
  ACTIVITY MANAGER SETTINGS (dumpsys activity settings) activity_manager_constants:
  ...
    mFocusedApp=ActivityRecord{b47d1f u0 com.app/.MainActivity t224}
  ...
  """
    .trimIndent()

private val DUMPSYS_ACTIVITY_VALID_2 =
  """
  ACTIVITY MANAGER SETTINGS (dumpsys activity settings) activity_manager_constants:
  ...
    ResumedActivity: ActivityRecord{cb4266b u0 com.app/.MainActivity} t8}
  ...
  """
    .trimIndent()

val DUMPSYS_PACKAGE_OUT =
  """
  ...
  Packages:
    Package [com.app] (f513cb9):
      ...
      pkgFlags=[ DEBUGGABLE HAS_CODE ALLOW_CLEAR_USER_DATA TEST_ONLY ALLOW_BACKUP ]
      User 0: ceDataInode=0 installed=true ...
        ...
        runtime permissions:
          permission1: granted=false, flags=[ USER_SENSITIVE_WHEN_GRANTED|USER_SENSITIVE_WHEN_DENIED]
          permission2: granted=true, flags=[ USER_SENSITIVE_WHEN_GRANTED|USER_SENSITIVE_WHEN_DENIED]
          permission3: granted=true, flags=[ USER_SENSITIVE_WHEN_GRANTED|USER_SENSITIVE_WHEN_DENIED|ONE_TIME]
      User 10: ceDataInode=0 installed=true ...
        runtime permissions:
          permission1: granted=true, flags=[ USER_SENSITIVE_WHEN_GRANTED|USER_SENSITIVE_WHEN_DENIED]
          permission2: granted=false, flags=[ USER_SENSITIVE_WHEN_GRANTED|USER_SENSITIVE_WHEN_DENIED]
          permission3: granted=true, flags=[ USER_SENSITIVE_WHEN_GRANTED|USER_SENSITIVE_WHEN_DENIED]

  Queries:
  """
    .trimIndent()

/** Tests for [AbstractAdbServices] */
class AbstractAdbServicesTest {

  @Test
  fun missingGmsCore() {
    val backupServices = FakeAdbServices("serial", 10)
    backupServices.addCommandOverride(
      Output(
        DUMPSYS_GMSCORE_CMD,
        """
        If GmsCore is not installed, there will be no line matching "^packages:$"
        """
          .trimIndent(),
      )
    )
    val exception = assertThrows(BackupException::class.java) { runBlocking { backupServices.withSetup(BackupTransport.D2D) {} } }
    assertThat(exception.errorCode).isEqualTo(GMSCORE_NOT_FOUND)
  }

  @Test
  fun oldGmsCore() {
    val backupServices = FakeAdbServices("serial", 10)
    backupServices.addCommandOverride(
      Output(
        DUMPSYS_GMSCORE_CMD,
        """
        Packages:
            versionCode=50 minSdk=31 targetSdk=34
        """
          .trimIndent(),
      )
    )
    val exception = assertThrows(BackupException::class.java) { runBlocking { backupServices.withSetup(BackupTransport.D2D) {} } }
    assertThat(exception.errorCode).isEqualTo(GMSCORE_IS_TOO_OLD)
  }

  @Test
  fun withSetup_backupStateOfSystemUser(): Unit = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(
      Output(
        DUMPSYS_BACKUP,
        """
        Backup Manager is disabled / setup complete / not pending init
        Auto-restore is enabled
        No backups running
        Transport whitelist:
            com.google.android.gms/.backup.BackupTransportService
        Available transports:
          * com.android.localtransport/.LocalTransport
               destination: Backing up to debug-only private cache
               intent: null
            com.google.android.gms/.backup.BackupTransportService
               destination: ...
               intent: null
        Pending init: 0
        User 10:Backup Manager is enabled / setup complete / not pending init
        Auto-restore is enabled
        No backups running
        User 10:Transport whitelist:
            com.google.android.gms/.backup.BackupTransportService
        User 10:Available transports:
            com.android.localtransport/.LocalTransport
               destination: Backing up to debug-only private cache
               intent: null
          * com.google.android.gms/.backup.migrate.service.D2dTransport
               destination: ...
               intent: null
        User 10:Pending init: 0
        """
          .trimIndent(),
      )
    )

    adbServices.withSetup(BackupTransport.D2D) {}

    assertThat(adbServices.getCommands())
      .containsExactly(
        "dumpsys package com.google.android.gms",
        "dumpsys backup",
        "bmgr --user 0 enable true",
        "settings put --user 0 secure backup_enable_testing_flows 1",
        "bmgr --user 0 transport -c com.google.android.gms/.backup.component.D2dTransportService",
        "bmgr --user 0 transport com.android.localtransport/.LocalTransport",
        "settings put --user 0 secure backup_enable_testing_flows 0",
        "bmgr --user 0 enable false",
      )
      .inOrder()
  }

  @Test
  fun withSetup_backupStateOfOtherUser(): Unit = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(
      Output(
        DUMPSYS_BACKUP,
        """
        User 10:Backup Manager is enabled / setup complete / not pending init
        Auto-restore is enabled
        No backups running
        User 10:Transport whitelist:
            com.google.android.gms/.backup.BackupTransportService
        User 10:Available transports:
          * com.google.android.gms/.backup.migrate.service.D2dTransport
               destination: ...
               intent: null
        User 10:Pending init: 0
        """
          .trimIndent(),
      )
    )

    adbServices.withSetup(BackupTransport.D2D) {}

    assertThat(adbServices.getCommands())
      .containsExactly(
        "dumpsys package com.google.android.gms",
        "dumpsys backup",
        "bmgr --user 0 enabled",
        "bmgr --user 0 enable true",
        "settings put --user 0 secure backup_enable_testing_flows 1",
        "bmgr --user 0 list transports",
        "bmgr --user 0 transport -c com.google.android.gms/.backup.component.D2dTransportService",
        "bmgr --user 0 transport com.google.android.gms/.backup.BackupTransportService",
        "settings put --user 0 secure backup_enable_testing_flows 0",
        "bmgr --user 0 enable false",
      )
      .inOrder()
  }

  @Test
  fun withSetup_nonSystemUser_multiUser(): Unit = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(
      Output(
        DUMPSYS_BACKUP,
        """
        Backup Manager is enabled / setup complete / not pending init
        Auto-restore is enabled
        No backups running
        Available transports:
          * com.google.android.gms/.backup.migrate.service.D2dTransport
               destination: ...
               intent: null
        Pending init: 0
        User 10:Backup Manager is disabled / setup complete / not pending init
        Auto-restore is enabled
        No backups running
        User 10:Transport whitelist:
            com.google.android.gms/.backup.BackupTransportService
        User 10:Available transports:
          * com.android.localtransport/.LocalTransport
               destination: Backing up to debug-only private cache
               intent: null
            com.google.android.gms/.backup.BackupTransportService
               destination: ...
               intent: null
        User 10:Pending init: 0
        """
          .trimIndent(),
      )
    )

    adbServices.withSetup(BackupTransport.D2D, user = "10") {}

    assertThat(adbServices.getCommands())
      .containsExactly(
        "dumpsys package com.google.android.gms",
        "dumpsys backup",
        "bmgr --user 10 enable true",
        "settings put --user 10 secure backup_enable_testing_flows 1",
        "bmgr --user 10 transport -c com.google.android.gms/.backup.component.D2dTransportService",
        "bmgr --user 10 transport com.android.localtransport/.LocalTransport",
        "settings put --user 10 secure backup_enable_testing_flows 0",
        "bmgr --user 10 enable false",
      )
      .inOrder()
  }

  @Test
  fun withSetup_nonSystemUser_hsum(): Unit = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(
      Output(
        DUMPSYS_BACKUP,
        """
        User 10:Backup Manager is enabled / setup complete / not pending init
        Auto-restore is enabled
        No backups running
        User 10:Transport whitelist:
            com.google.android.gms/.backup.BackupTransportService
        User 10:Available transports:
          * com.google.android.gms/.backup.BackupTransportService
               destination: ...
               intent: null
        User 10:Pending init: 0
        """
          .trimIndent(),
      )
    )

    adbServices.withSetup(BackupTransport.D2D, user = "10") {}

    assertThat(adbServices.getCommands())
      .containsExactly(
        "dumpsys package com.google.android.gms",
        "dumpsys backup",
        "settings put --user 10 secure backup_enable_testing_flows 1",
        "bmgr --user 10 transport -c com.google.android.gms/.backup.component.D2dTransportService",
        "bmgr --user 10 transport com.google.android.gms/.backup.BackupTransportService",
        "settings put --user 10 secure backup_enable_testing_flows 0",
      )
      .inOrder()
  }

  @Test
  fun withSetup_nonSystemUser_fallbackToBmgr(): Unit = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(Output(DUMPSYS_BACKUP, "Inactive\n"))

    adbServices.withSetup(BackupTransport.D2D, user = "10") {}

    assertThat(adbServices.getCommands())
      .containsExactly(
        "dumpsys package com.google.android.gms",
        "dumpsys backup",
        "bmgr --user 10 enabled",
        "bmgr --user 10 enable true",
        "settings put --user 10 secure backup_enable_testing_flows 1",
        "bmgr --user 10 list transports",
        "bmgr --user 10 transport -c com.google.android.gms/.backup.component.D2dTransportService",
        "bmgr --user 10 transport com.google.android.gms/.backup.BackupTransportService",
        "settings put --user 10 secure backup_enable_testing_flows 0",
        "bmgr --user 10 enable false",
      )
      .inOrder()
  }

  @Test
  fun withSetup_backupStateWithoutTransports(): Unit = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(
      Output(
        DUMPSYS_BACKUP,
        """
        Backup Manager is enabled / setup complete / not pending init
        Auto-restore is enabled
        No backups running
        """
          .trimIndent(),
      )
    )

    adbServices.withSetup(BackupTransport.D2D) {}

    assertThat(adbServices.getCommands())
      .containsExactly(
        "dumpsys package com.google.android.gms",
        "dumpsys backup",
        "bmgr --user 0 enabled",
        "bmgr --user 0 enable true",
        "settings put --user 0 secure backup_enable_testing_flows 1",
        "bmgr --user 0 list transports",
        "bmgr --user 0 transport -c com.google.android.gms/.backup.component.D2dTransportService",
        "bmgr --user 0 transport com.google.android.gms/.backup.BackupTransportService",
        "settings put --user 0 secure backup_enable_testing_flows 0",
        "bmgr --user 0 enable false",
      )
      .inOrder()
  }

  @Test
  fun withSetup_noTransportSelected(): Unit = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.activeTransport = ""

    adbServices.withSetup(BackupTransport.D2D) {}

    assertThat(adbServices.getCommands())
      .containsExactly(
        "dumpsys package com.google.android.gms",
        "dumpsys backup",
        "bmgr --user 0 enable true",
        "settings put --user 0 secure backup_enable_testing_flows 1",
        "bmgr --user 0 transport -c com.google.android.gms/.backup.component.D2dTransportService",
        "settings put --user 0 secure backup_enable_testing_flows 0",
        "bmgr --user 0 enable false",
      )
      .inOrder()
  }

  @Test
  fun withSetup_dumpsysBackupDeviceDisconnectedRethrows() {
    val disconnectError = BackupException(DEVICE_DISCONNECTED, "Device disconnected")
    val delegate =
      FakeAdbServices("serial", 10).apply {
        setCommandInterceptor { command ->
          if (command == DUMPSYS_BACKUP) {
            throw disconnectError
          }
        }
      }
    val logger = RecordingLogger()
    val adbServices = DelegatingAdbServices(delegate, logger)

    val exception = assertThrows(BackupException::class.java) { runBlocking { adbServices.withSetup(BackupTransport.D2D) {} } }
    assertThat(exception).isSameAs(disconnectError)
    assertThat(delegate.getCommands()).containsExactly("dumpsys package com.google.android.gms", DUMPSYS_BACKUP).inOrder()
    assertThat(logger.warnings)
      .containsExactly("Failed to read backup state from 'dumpsys backup' on serial: device disconnected" to disconnectError)
  }

  @Test
  fun withSetup_dumpsysBackupFailureLogsAndFallsBack(): Unit = runBlocking {
    val delegate = FakeAdbServices("serial", 10).apply { addCommandOverride(Throw(DUMPSYS_BACKUP)) }
    val logger = RecordingLogger()
    val adbServices = DelegatingAdbServices(delegate, logger)

    adbServices.withSetup(BackupTransport.D2D) {}

    assertThat(delegate.getCommands())
      .containsExactly(
        "dumpsys package com.google.android.gms",
        DUMPSYS_BACKUP,
        "bmgr --user 0 enabled",
        "bmgr --user 0 enable true",
        "settings put --user 0 secure backup_enable_testing_flows 1",
        "bmgr --user 0 list transports",
        "bmgr --user 0 transport -c com.google.android.gms/.backup.component.D2dTransportService",
        "bmgr --user 0 transport com.google.android.gms/.backup.BackupTransportService",
        "settings put --user 0 secure backup_enable_testing_flows 0",
        "bmgr --user 0 enable false",
      )
      .inOrder()
    assertThat(logger.warnings.map { it.first })
      .containsExactly("Failed to read backup state from 'dumpsys backup' on serial; falling back to bmgr")
    assertThat((logger.warnings.single().second as BackupException).errorCode).isEqualTo(UNEXPECTED_ERROR)
  }

  @Test
  fun setTransport_wrongSelectedTransport() {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(
      Output(
        "bmgr --user 0 transport -c com.google.android.gms/.backup.component.D2dTransportService",
        "Success. Selected transport: com.android.localtransport/.LocalTransport",
      )
    )

    val exception = assertThrows(BackupException::class.java) { runBlocking { adbServices.setTransport(BackupTransport.D2D) } }
    assertThat(exception.errorCode).isEqualTo(TRANSPORT_NOT_SELECTED)
    assertThat(exception.message)
      .isEqualTo(
        "Unexpected result from 'bmgr transport -c' command: Success. Selected transport: com.android.localtransport/.LocalTransport"
      )
    assertThat(adbServices.getCommands())
      .containsExactly("bmgr --user 0 transport -c com.google.android.gms/.backup.component.D2dTransportService")
  }

  @Test
  fun setTransport_stderrFailure() {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(
      Output("bmgr --user 0 transport -c com.google.android.gms/.backup.component.D2dTransportService", "", "Failure. error=-2\n")
    )

    val exception = assertThrows(BackupException::class.java) { runBlocking { adbServices.setTransport(BackupTransport.D2D) } }
    assertThat(exception.errorCode).isEqualTo(TRANSPORT_NOT_SELECTED)
    assertThat(exception.message).isEqualTo("Unexpected result from 'bmgr transport -c' command: Failure. error=-2")
    assertThat(adbServices.getCommands())
      .containsExactly("bmgr --user 0 transport -c com.google.android.gms/.backup.component.D2dTransportService")
  }

  @Test
  fun bmgrCommands_lastLine(): Unit = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)
    // Without the backup state, bmgr checks if backup is enabled
    adbServices.addCommandOverride(Output(DUMPSYS_BACKUP, "unexpected output"))

    adbServices.withSetup(BackupTransport.D2D) {
      adbServices.initializeTransport(BackupTransport.D2D.className)
      adbServices.backupNow("com.app", BackupType.CLOUD, initOk = true)
      adbServices.restore("1", "com.app", BackupType.CLOUD, initOk = true)
    }

    // What the commands print when they have done their work
    val outputs =
      mapOf(
        "bmgr --user 0 enabled" to listOf("Backup Manager currently enabled", "Backup Manager currently disabled"),
        "bmgr --user 0 enable true" to listOf("Backup Manager now enabled"),
        "bmgr --user 0 transport -c com.google.android.gms/.backup.component.D2dTransportService" to
          listOf("Success. Selected transport: com.google.android.gms/.backup.migrate.service.D2dTransport"),
        "bmgr --user 0 init com.google.android.gms/.backup.migrate.service.D2dTransport" to
          listOf(
            """
            Initializing transports: {com.google.android.gms/.backup.migrate.service.D2dTransport}
            Initialization result: 0
            """,
            """
            Initializing transports: {com.google.android.gms/.backup.migrate.service.D2dTransport}
            Initialization result: -1000
            """,
          ),
        "bmgr --user 0 backupnow @pm@ com.app --non-incremental --monitor-verbose" to
          listOf(
            """
            Running non-incremental backup for 2 requested packages.
            Package @pm@ with result: Success
            Package com.app with progress: 512/1024
            => Event{AGENT / AGENT_LOGGING_RESULTS : package = com.app(v1), results = []}
            Package com.app with result: Success
            Backup finished with result: Success
            """,
            """
            Running non-incremental backup for 2 requested packages.
            Package @pm@ with result: Success
            => Event{BACKUP_MANAGER_POLICY / PACKAGE_STOPPED : package = com.app(v1)}
            Package com.app with result: Backup is not allowed
            Backup finished with result: Success
            """,
          ),
        "bmgr --user 0 transport com.google.android.gms/.backup.BackupTransportService" to
          listOf(
            "Selected transport com.google.android.gms/.backup.BackupTransportService" +
              " (formerly com.google.android.gms/.backup.migrate.service.D2dTransport)"
          ),
        "bmgr --user 0 enable false" to listOf("Backup Manager now disabled"),
      )
    val lastLines = adbServices.getLastLines()
    assertThat(lastLines.keys).containsExactlyElementsIn(outputs.keys)
    outputs.forEach { (command, commandOutputs) ->
      commandOutputs.forEach { output ->
        val lines = output.trimIndent().lines()
        assertWithMessage(output).that(lines.indexOfFirst { lastLines.getValue(command).regex.matches(it) }).isEqualTo(lines.lastIndex)
      }
    }
    // Only the commands that print monitor events wait for more output
    assertThat(lastLines.filterValues { it.settleTime.isPositive() }.keys)
      .containsExactly("bmgr --user 0 backupnow @pm@ com.app --non-incremental --monitor-verbose")
  }

  @Test
  fun bmgrCommands_lastLine_failures(): Unit = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)

    adbServices.withSetup(BackupTransport.D2D) { adbServices.backupNow("com.app", BackupType.CLOUD, initOk = true) }

    val lastLines = adbServices.getLastLines()
    // A cancelled backup prints one more line
    val backupNow = lastLines.getValue("bmgr --user 0 backupnow @pm@ com.app --non-incremental --monitor-verbose").regex
    assertThat(backupNow.matches("Backup finished with result: Backup cancelled")).isTrue()
    assertThat(backupNow.matches("Backups can be cancelled if a backup is already running, check backup dumpsys")).isFalse()
    // A transport that is not selected has no last line
    val transport = lastLines.getValue("bmgr --user 0 transport com.google.android.gms/.backup.BackupTransportService").regex
    assertThat(transport.matches("Unknown transport 'com.google.android.gms/.backup.BackupTransportService' specified; no changes made."))
      .isFalse()
  }

  @Test
  fun sendUpdateGmsIntent_success(): Unit = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.sendUpdateGmsIntent()
  }

  @Test
  fun sendUpdateGmsIntent_unexpectedStdout() {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(Output(LAUNCH_COMMAND, "unexpected"))

    val exception = assertThrows(BackupException::class.java) { runBlocking { adbServices.sendUpdateGmsIntent() } }
    assertThat(exception.errorCode).isEqualTo(UNEXPECTED_ERROR)
  }

  @Test
  fun sendUpdateGmsIntent_errorInStderr(): Unit = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(Output(LAUNCH_COMMAND, LAUNCH_COMMAND_STDOUT_VALID, "Warning"))

    adbServices.sendUpdateGmsIntent()
  }

  @Test
  fun sendUpdateGmsIntent_warningInStderr() {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(Output(LAUNCH_COMMAND, LAUNCH_COMMAND_STDOUT_VALID, "Error"))

    val exception = assertThrows(BackupException::class.java) { runBlocking { adbServices.sendUpdateGmsIntent() } }
    assertThat(exception.errorCode).isEqualTo(UNEXPECTED_ERROR)
  }

  @Test
  fun sendUpdateGmsIntent_missingPlayStore() {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(Output(LAUNCH_COMMAND, LAUNCH_COMMAND_STDOUT_VALID, LAUNCH_COMMAND_STDERR_MISSING_STORE))

    val exception = assertThrows(BackupException::class.java) { runBlocking { adbServices.sendUpdateGmsIntent() } }
    assertThat(exception.errorCode).isEqualTo(PLAY_STORE_NOT_INSTALLED)
  }

  @Test
  fun getForegroundApplicationId_valid1() = runBlocking {
    val adbServices = FakeAdbServices("serial", 10).addCommandOverride(Output(DUMPSYS_ACTIVITY, DUMPSYS_ACTIVITY_VALID_1))

    val applicationId = adbServices.getForegroundApplicationId()

    assertThat(applicationId).isEqualTo("com.app")
  }

  @Test
  fun getForegroundApplicationId_valid2() = runBlocking {
    val adbServices = FakeAdbServices("serial", 10).addCommandOverride(Output(DUMPSYS_ACTIVITY, DUMPSYS_ACTIVITY_VALID_2))

    val applicationId = adbServices.getForegroundApplicationId()

    assertThat(applicationId).isEqualTo("com.app")
  }

  @Test
  fun getAppInfo_installed() = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)

    assertThat(adbServices.getAppInfo("com.app", withPermissions = false))
      .isEqualTo(AppInfo(debuggable = true, backupEnabled = true, grantedPermissions = emptyList()))
  }

  @Test
  fun getAppInfo_notDebuggable() = runBlocking {
    val adbServices =
      FakeAdbServices("serial", 10)
        .addCommandOverride(Output(DUMPSYS_PACKAGE, "pkgFlags=[ HAS_CODE ALLOW_CLEAR_USER_DATA TEST_ONLY ALLOW_BACKUP ]"))

    assertThat(adbServices.getAppInfo("com.app", withPermissions = false))
      .isEqualTo(AppInfo(debuggable = false, backupEnabled = true, grantedPermissions = emptyList()))
  }

  @Test
  fun getAppInfo_backupDisabled() = runBlocking {
    val adbServices =
      FakeAdbServices("serial", 10)
        .addCommandOverride(Output(DUMPSYS_PACKAGE, "pkgFlags=[ DEBUGGABLE HAS_CODE ALLOW_CLEAR_USER_DATA TEST_ONLY ]"))

    assertThat(adbServices.getAppInfo("com.app", withPermissions = false))
      .isEqualTo(AppInfo(debuggable = true, backupEnabled = false, grantedPermissions = emptyList()))
  }

  @Test
  fun getAppInfo_not_installed() = runBlocking {
    val adbServices = FakeAdbServices("serial", 10).addCommandOverride(Output(DUMPSYS_PACKAGE, "not installed"))

    assertThat(adbServices.getAppInfo("com.app", withPermissions = true)).isNull()
  }

  @Test
  fun getAppInfo_grantedPermissions_user0(): Unit = runBlocking {
    val adbServices =
      FakeAdbServices("serial", 10)
        .addCommandOverride(Output(GET_CURRENT_USER, "0"))
        .addCommandOverride(Output(DUMPSYS_PACKAGE, DUMPSYS_PACKAGE_OUT))

    val permissions = adbServices.getAppInfo("com.app", withPermissions = true, user = "0")?.grantedPermissions

    assertThat(permissions).containsExactly("permission2")
  }

  @Test
  fun getAppInfo_grantedPermissions_user10(): Unit = runBlocking {
    val adbServices =
      FakeAdbServices("serial", 10)
        .addCommandOverride(Output(GET_CURRENT_USER, "10"))
        .addCommandOverride(Output(DUMPSYS_PACKAGE, DUMPSYS_PACKAGE_OUT))

    val permissions = adbServices.getAppInfo("com.app", withPermissions = true, user = "10")?.grantedPermissions

    assertThat(permissions).containsExactly("permission1", "permission3")
  }

  @Test
  fun getAppInfo_grantedPermissions_doesNotLeakFromNextUser(): Unit = runBlocking {
    val dumpsys =
      """
      Packages:
        Package [com.app] (f513cb9):
          pkgFlags=[ DEBUGGABLE HAS_CODE ALLOW_CLEAR_USER_DATA TEST_ONLY ALLOW_BACKUP ]
          User 0: ceDataInode=0 installed=true
            installReason=4
          User 10: ceDataInode=0 installed=true
            runtime permissions:
              permission1: granted=true, flags=[ USER_SET ]
      """
        .trimIndent()
    val adbServices = FakeAdbServices("serial", 10).addCommandOverride(Output(DUMPSYS_PACKAGE, dumpsys))

    val permissions = adbServices.getAppInfo("com.app", withPermissions = true, user = "0")?.grantedPermissions

    assertThat(permissions).isEmpty()
  }

  @Test
  fun getAppInfo_notInstalledForTargetUser(): Unit = runBlocking {
    val dumpsys =
      """
      Packages:
        Package [com.app] (f513cb9):
          pkgFlags=[ DEBUGGABLE HAS_CODE ALLOW_CLEAR_USER_DATA TEST_ONLY ALLOW_BACKUP ]

          developerVerificationStatus=DeveloperVerificationStatusInternal {}
          User 0: ceDataInode=0 installed=true
          User 10: ceDataInode=0 installed=false

      Hidden system packages:
        Package [com.app] (4f1d0c2):
          User 10: ceDataInode=0 installed=true
      """
        .trimIndent()
    val adbServices = FakeAdbServices("serial", 10).addCommandOverride(Output(DUMPSYS_PACKAGE, dumpsys))

    assertThat(adbServices.getAppInfo("com.app", withPermissions = false, user = "0")).isNotNull()
    assertThat(adbServices.getAppInfo("com.app", withPermissions = false, user = "10")).isNull()
    assertThat(adbServices.getAppInfo("com.app", withPermissions = false, user = "11")).isNull()
  }

  @Test
  fun isPlayStoreInstalled_installed() = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)

    assertThat(adbServices.isPlayStoreInstalled()).isTrue()
  }

  @Test
  fun isPlayStoreInstalled_not_installed() = runBlocking {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(Output("pm resolve-activity market://details?id=com.android.vending", "No activity found\n"))

    assertThat(adbServices.isPlayStoreInstalled()).isFalse()
  }

  @Test
  fun withSetup_cancellationRunsAllCleanups() = runTest {
    val adbServices =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        activeTransport = "com.android.localtransport/.LocalTransport"
        setCommandInterceptor { command ->
          if (
            command.startsWith("bmgr --user 0 transport ") ||
              command == "settings put --user 0 secure backup_enable_testing_flows 0" ||
              command == "bmgr --user 0 enable false"
          ) {
            yield()
          }
        }
      }
    val enteredBlock = CompletableDeferred<Unit>()
    var caught: Throwable? = null

    val job = launch {
      try {
        adbServices.withSetup(BackupTransport.D2D) {
          enteredBlock.complete(Unit)
          awaitCancellation()
        }
      } catch (e: CancellationException) {
        caught = e
        throw e
      }
    }
    enteredBlock.await()
    job.cancel()
    job.join()

    assertThat(caught).isInstanceOf(CancellationException::class.java)
    assertThat(adbServices.activeTransport).isEqualTo("com.android.localtransport/.LocalTransport")
    assertThat(adbServices.testMode).isEqualTo(0)
    assertThat(adbServices.bmgrEnabled).isFalse()
    assertThat(adbServices.getCommands().takeLast(3))
      .containsExactly(
        "bmgr --user 0 transport com.android.localtransport/.LocalTransport",
        "settings put --user 0 secure backup_enable_testing_flows 0",
        "bmgr --user 0 enable false",
      )
      .inOrder()
  }

  @Test
  fun withSetup_timeoutCancellationRunsAllCleanups() = runTest {
    val adbServices =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        activeTransport = "com.google.android.gms/.backup.BackupTransportService"
        setCommandInterceptor { command ->
          if (
            command.startsWith("bmgr --user 0 transport ") ||
              command == "settings put --user 0 secure backup_enable_testing_flows 0" ||
              command == "bmgr --user 0 enable false"
          ) {
            yield()
          }
        }
      }

    var caught: Throwable? = null
    try {
      withTimeout(1.seconds) { adbServices.withSetup(BackupTransport.D2D) { delay(5.minutes) } }
    } catch (e: TimeoutCancellationException) {
      caught = e
    }

    assertThat(caught).isInstanceOf(TimeoutCancellationException::class.java)
    assertThat(adbServices.activeTransport).isEqualTo("com.google.android.gms/.backup.BackupTransportService")
    assertThat(adbServices.testMode).isEqualTo(0)
    assertThat(adbServices.bmgrEnabled).isFalse()
    assertThat(adbServices.getCommands().takeLast(3))
      .containsExactly(
        "bmgr --user 0 transport com.google.android.gms/.backup.BackupTransportService",
        "settings put --user 0 secure backup_enable_testing_flows 0",
        "bmgr --user 0 enable false",
      )
      .inOrder()
  }

  @Test
  fun withSetup_cancellationDuringEnableBmgrDisablesBmgr() = runTest {
    val enteredEnableBmgr = CompletableDeferred<Unit>()
    val adbServices =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        setCommandInterceptor { command ->
          when (command) {
            "bmgr --user 0 enable true" -> {
              bmgrEnabled = true
              enteredEnableBmgr.complete(Unit)
              awaitCancellation()
            }
            "bmgr --user 0 enable false" -> yield()
          }
        }
      }

    val job = launch { adbServices.withSetup(BackupTransport.D2D) {} }
    enteredEnableBmgr.await()
    job.cancel()
    job.join()

    assertThat(adbServices.bmgrEnabled).isFalse()
    assertThat(adbServices.getCommands().takeLast(2)).containsExactly("bmgr --user 0 enable true", "bmgr --user 0 enable false").inOrder()
  }

  @Test
  fun withSetup_cancellationDuringEnableTestModeDisablesTestModeAndBmgr() = runTest {
    val enteredEnableTestMode = CompletableDeferred<Unit>()
    val adbServices =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        setCommandInterceptor { command ->
          when (command) {
            "settings put --user 0 secure backup_enable_testing_flows 1" -> {
              testMode = 1
              enteredEnableTestMode.complete(Unit)
              awaitCancellation()
            }
            "settings put --user 0 secure backup_enable_testing_flows 0",
            "bmgr --user 0 enable false" -> yield()
          }
        }
      }

    val job = launch { adbServices.withSetup(BackupTransport.D2D) {} }
    enteredEnableTestMode.await()
    job.cancel()
    job.join()

    assertThat(adbServices.testMode).isEqualTo(0)
    assertThat(adbServices.bmgrEnabled).isFalse()
    assertThat(adbServices.getCommands().takeLast(3))
      .containsExactly(
        "settings put --user 0 secure backup_enable_testing_flows 1",
        "settings put --user 0 secure backup_enable_testing_flows 0",
        "bmgr --user 0 enable false",
      )
      .inOrder()
  }

  @Test
  fun withSetup_cancellationDuringSetTransportRestoresOriginalTransport() = runTest {
    val enteredSetTransport = CompletableDeferred<Unit>()
    val adbServices =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        activeTransport = "com.google.android.gms/.backup.BackupTransportService"
        setCommandInterceptor { command ->
          when {
            command == "bmgr --user 0 transport -c com.google.android.gms/.backup.component.D2dTransportService" -> {
              activeTransport = BackupTransport.D2D.className
              enteredSetTransport.complete(Unit)
              awaitCancellation()
            }
            command.startsWith("bmgr --user 0 transport ") ||
              command == "settings put --user 0 secure backup_enable_testing_flows 0" ||
              command == "bmgr --user 0 enable false" -> {
              yield()
            }
          }
        }
      }

    val job = launch { adbServices.withSetup(BackupTransport.D2D) {} }
    enteredSetTransport.await()
    job.cancel()
    job.join()

    assertThat(adbServices.activeTransport).isEqualTo("com.google.android.gms/.backup.BackupTransportService")
    assertThat(adbServices.testMode).isEqualTo(0)
    assertThat(adbServices.bmgrEnabled).isFalse()
  }

  @Test
  fun withSetup_callerTimeoutDuringSetTransportPropagatesCancellation() = runTest {
    val adbServices =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        activeTransport = "com.google.android.gms/.backup.BackupTransportService"
        addCommandOverride(Throw("bmgr --user 0 transport -c com.google.android.gms/.backup.component.D2dTransportService"))
        setCommandInterceptor { command ->
          if (
            command.startsWith("bmgr --user 0 transport ") ||
              command == "settings put --user 0 secure backup_enable_testing_flows 0" ||
              command == "bmgr --user 0 enable false"
          ) {
            yield()
          }
        }
      }

    var caught: Throwable? = null
    try {
      withTimeout(1500.milliseconds) { adbServices.withSetup(BackupTransport.D2D) {} }
    } catch (e: Throwable) {
      caught = e
    }

    assertThat(caught).isInstanceOf(TimeoutCancellationException::class.java)
    assertThat(adbServices.activeTransport).isEqualTo("com.google.android.gms/.backup.BackupTransportService")
    assertThat(adbServices.testMode).isEqualTo(0)
    assertThat(adbServices.bmgrEnabled).isFalse()
    assertThat(adbServices.getCommands().takeLast(3))
      .containsExactly(
        "bmgr --user 0 transport com.google.android.gms/.backup.BackupTransportService",
        "settings put --user 0 secure backup_enable_testing_flows 0",
        "bmgr --user 0 enable false",
      )
      .inOrder()
  }

  @Test
  fun withSetup_cleanupTimeoutIsBoundedAndPreservesPrimaryError() = runTest {
    val delegate =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        activeTransport = "com.google.android.gms/.backup.BackupTransportService"
        setCommandInterceptor { command ->
          if (command == "bmgr --user 0 transport com.google.android.gms/.backup.BackupTransportService") {
            awaitCancellation()
          }
        }
      }
    val logger = RecordingLogger()
    val adbServices = DelegatingAdbServices(delegate, logger)
    val primary = BackupException(BACKUP_FAILED, "primary failure")

    var caught: Throwable? = null
    try {
      adbServices.withSetup(BackupTransport.D2D) { throw primary }
    } catch (e: Throwable) {
      caught = e
    }

    assertSame(primary, caught)
    assertThat(currentTime).isEqualTo(10_000L)
    assertThat(delegate.testMode).isEqualTo(0)
    assertThat(delegate.bmgrEnabled).isFalse()
    assertThat(delegate.getCommands().takeLast(3))
      .containsExactly(
        "bmgr --user 0 transport com.google.android.gms/.backup.BackupTransportService",
        "settings put --user 0 secure backup_enable_testing_flows 0",
        "bmgr --user 0 enable false",
      )
      .inOrder()
    assertThat(primary.suppressed).hasLength(1)
    val suppressed = primary.suppressed.single() as BackupException
    assertThat(suppressed.errorCode).isEqualTo(TRANSPORT_NOT_SELECTED)
    assertThat(logger.warnings.map { it.first }).containsExactly("Failed to restore backup transport on serial")
    assertSame(suppressed, logger.warnings.single().second)
  }

  @Test
  fun withSetup_cleanupFailurePreservesPrimaryErrorAndAttachesSuppressed() = runTest {
    val delegate =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        addCommandOverride(Throw("settings put --user 0 secure backup_enable_testing_flows 0"))
      }
    val logger = RecordingLogger()
    val adbServices = DelegatingAdbServices(delegate, logger)
    val primary = BackupException(BACKUP_FAILED, "primary failure")

    var caught: Throwable? = null
    try {
      adbServices.withSetup(BackupTransport.D2D) { throw primary }
    } catch (e: Throwable) {
      caught = e
    }

    assertSame(primary, caught)
    assertThat(delegate.activeTransport).isEqualTo("com.google.android.gms/.backup.BackupTransportService")
    assertThat(delegate.bmgrEnabled).isFalse()
    assertThat(delegate.getCommands().takeLast(3))
      .containsExactly(
        "bmgr --user 0 transport com.google.android.gms/.backup.BackupTransportService",
        "settings put --user 0 secure backup_enable_testing_flows 0",
        "bmgr --user 0 enable false",
      )
      .inOrder()
    assertThat(primary.suppressed).hasLength(1)
    assertThat(primary.suppressed.single()).isInstanceOf(BackupException::class.java)
    assertThat(logger.warnings.map { it.first }).containsExactly("Failed to disable test mode on serial")
    assertSame(primary.suppressed.single(), logger.warnings.single().second)
  }

  @Test
  fun withSetup_cleanupTimeoutAfterCancellationPreservesCancellationAndAttachesSuppressed() = runTest {
    val delegate =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        setCommandInterceptor { command ->
          if (command == "settings put --user 0 secure backup_enable_testing_flows 0") {
            awaitCancellation()
          }
        }
      }
    val logger = RecordingLogger()
    val adbServices = DelegatingAdbServices(delegate, logger)
    val enteredBlock = CompletableDeferred<Unit>()
    var caught: Throwable? = null

    val job = launch {
      try {
        adbServices.withSetup(BackupTransport.D2D) {
          enteredBlock.complete(Unit)
          awaitCancellation()
        }
      } catch (e: CancellationException) {
        caught = e
        throw e
      }
    }
    enteredBlock.await()
    job.cancel()
    job.join()

    assertThat(caught).isInstanceOf(CancellationException::class.java)
    assertThat(caught!!.suppressed).hasLength(1)
    val suppressed = caught!!.suppressed.single() as BackupException
    assertThat(suppressed.errorCode).isEqualTo(UNEXPECTED_ERROR)
    assertThat(delegate.bmgrEnabled).isFalse()
    assertThat(logger.warnings.map { it.first }).containsExactly("Failed to disable test mode on serial")
  }

  @Test
  fun withSetup_testModeCleanupFailureAfterSuccessFailsOperation() = runTest {
    val delegate =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        addCommandOverride(Throw("settings put --user 0 secure backup_enable_testing_flows 0"))
      }
    val logger = RecordingLogger()
    val adbServices = DelegatingAdbServices(delegate, logger)

    var caught: Throwable? = null
    try {
      adbServices.withSetup(BackupTransport.D2D) {}
    } catch (e: Throwable) {
      caught = e
    }

    assertThat(caught).isInstanceOf(BackupException::class.java)
    assertThat((caught as BackupException).errorCode).isEqualTo(UNEXPECTED_ERROR)
    assertThat(delegate.bmgrEnabled).isFalse()
    assertThat(logger.warnings.map { it.first }).containsExactly("Failed to disable test mode on serial")
  }

  @Test
  fun withSetup_bmgrCleanupFailureAfterSuccessFailsOperation() = runTest {
    val delegate =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        addCommandOverride(Throw("bmgr --user 0 enable false"))
      }
    val logger = RecordingLogger()
    val adbServices = DelegatingAdbServices(delegate, logger)

    var caught: Throwable? = null
    try {
      adbServices.withSetup(BackupTransport.D2D) {}
    } catch (e: Throwable) {
      caught = e
    }

    assertThat(caught).isInstanceOf(BackupException::class.java)
    assertThat((caught as BackupException).errorCode).isEqualTo(CANNOT_ENABLE_BMGR)
    assertThat(delegate.testMode).isEqualTo(0)
    assertThat(logger.warnings.map { it.first }).containsExactly("Failed to disable BMGR on serial")
  }

  @Test
  fun withSetup_cleanupTimeoutAfterSuccessThrowsBackupException() = runTest {
    val delegate =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        setCommandInterceptor { command ->
          if (command == "settings put --user 0 secure backup_enable_testing_flows 0") {
            awaitCancellation()
          }
        }
      }
    val logger = RecordingLogger()
    val adbServices = DelegatingAdbServices(delegate, logger)

    var caught: Throwable? = null
    try {
      adbServices.withSetup(BackupTransport.D2D) {}
    } catch (e: Throwable) {
      caught = e
    }

    assertThat(caught).isInstanceOf(BackupException::class.java)
    assertThat((caught as BackupException).errorCode).isEqualTo(UNEXPECTED_ERROR)
    assertThat(currentTime).isEqualTo(10_000L)
    assertThat(delegate.bmgrEnabled).isFalse()
    assertThat(logger.warnings.map { it.first }).containsExactly("Failed to disable test mode on serial")
  }

  @Test
  fun withSetup_restoreTransportFailureAfterSuccessIsBestEffort() = runTest {
    val delegate =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        activeTransport = "com.android.localtransport/.LocalTransport"
        addCommandOverride(Throw("bmgr --user 0 transport com.android.localtransport/.LocalTransport"))
      }
    val logger = RecordingLogger()
    val adbServices = DelegatingAdbServices(delegate, logger)

    adbServices.withSetup(BackupTransport.D2D) {}

    assertThat(delegate.testMode).isEqualTo(0)
    assertThat(delegate.bmgrEnabled).isFalse()
    assertThat(logger.warnings.map { it.first }).containsExactly("Failed to restore backup transport on serial")
    assertThat(logger.warnings.single().second).isInstanceOf(BackupException::class.java)
  }

  @Test
  fun withSetup_restoreTransportTimeoutAfterSuccessIsBestEffort() = runTest {
    val delegate =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        activeTransport = "com.android.localtransport/.LocalTransport"
        setCommandInterceptor { command ->
          if (command == "bmgr --user 0 transport com.android.localtransport/.LocalTransport") {
            awaitCancellation()
          }
        }
      }
    val logger = RecordingLogger()
    val adbServices = DelegatingAdbServices(delegate, logger)

    adbServices.withSetup(BackupTransport.D2D) {}

    assertThat(currentTime).isEqualTo(10_000L)
    assertThat(delegate.testMode).isEqualTo(0)
    assertThat(delegate.bmgrEnabled).isFalse()
    assertThat(logger.warnings.map { it.first }).containsExactly("Failed to restore backup transport on serial")
    val logged = logger.warnings.single().second as BackupException
    assertThat(logged.errorCode).isEqualTo(TRANSPORT_NOT_SELECTED)
  }

  @Test
  fun withSetup_cleanupProgressFailureDoesNotSkipDeviceCleanup() = runTest {
    val delegate =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        activeTransport = "com.android.localtransport/.LocalTransport"
      }
    val logger = RecordingLogger()
    val failingListener = BackupProgressListener { step ->
      if (step.text in setOf("Restoring backup transport", "Disabling test mode", "Disabling BMGR")) {
        throw CancellationException("progress reporter cancelled")
      }
    }
    val adbServices = DelegatingAdbServices(delegate, logger, failingListener)

    adbServices.withSetup(BackupTransport.D2D) {}

    assertThat(delegate.activeTransport).isEqualTo("com.android.localtransport/.LocalTransport")
    assertThat(delegate.testMode).isEqualTo(0)
    assertThat(delegate.bmgrEnabled).isFalse()
    assertThat(logger.warnings).hasSize(3)
  }

  @Test
  fun withSetup_cleanupProgressOwnTimeoutDoesNotSkipDeviceCleanup() = runTest {
    val delegate =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        activeTransport = "com.android.localtransport/.LocalTransport"
      }
    val logger = RecordingLogger()
    val slowListener = BackupProgressListener { step ->
      if (step.text in setOf("Restoring backup transport", "Disabling test mode", "Disabling BMGR")) {
        withTimeout(100.milliseconds) { delay(1.seconds) }
      }
    }
    val adbServices = DelegatingAdbServices(delegate, logger, slowListener)

    adbServices.withSetup(BackupTransport.D2D) {}

    assertThat(delegate.activeTransport).isEqualTo("com.android.localtransport/.LocalTransport")
    assertThat(delegate.testMode).isEqualTo(0)
    assertThat(delegate.bmgrEnabled).isFalse()
    assertThat(logger.warnings).hasSize(3)
    assertThat(logger.warnings.all { it.second is TimeoutCancellationException }).isTrue()
  }

  @Test
  fun withSetup_hangingCleanupProgressTimesOutAndPreservesFullCleanupTimeout() = runTest {
    val delegate =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        activeTransport = "com.android.localtransport/.LocalTransport"
        setCommandInterceptor { command ->
          if (command == "settings put --user 0 secure backup_enable_testing_flows 0") {
            delay(9.seconds)
          }
        }
      }
    val logger = RecordingLogger()
    val hangingListener = BackupProgressListener { step ->
      if (step.text in setOf("Restoring backup transport", "Disabling test mode", "Disabling BMGR")) {
        awaitCancellation()
      }
    }
    val adbServices = DelegatingAdbServices(delegate, logger, hangingListener)

    adbServices.withSetup(BackupTransport.D2D) {}

    assertThat(currentTime).isEqualTo(3 * CLEANUP_PROGRESS_TIMEOUT.inWholeMilliseconds + 9_000L)
    assertThat(delegate.activeTransport).isEqualTo("com.android.localtransport/.LocalTransport")
    assertThat(delegate.testMode).isEqualTo(0)
    assertThat(delegate.bmgrEnabled).isFalse()
    assertThat(delegate.getCommands().takeLast(3))
      .containsExactly(
        "bmgr --user 0 transport com.android.localtransport/.LocalTransport",
        "settings put --user 0 secure backup_enable_testing_flows 0",
        "bmgr --user 0 enable false",
      )
      .inOrder()
    assertThat(logger.warnings.map { it.first })
      .containsExactly(
        "Timed out reporting progress 'Restoring backup transport' on serial",
        "Timed out reporting progress 'Disabling test mode' on serial",
        "Timed out reporting progress 'Disabling BMGR' on serial",
      )
      .inOrder()
    assertThat(logger.warnings.all { it.second == null }).isTrue()
  }

  @Test
  fun withSetup_cleanupErrorIsNotSwallowed() = runTest {
    val delegate =
      FakeAdbServices("serial", 10).apply {
        bmgrEnabled = false
        setCommandInterceptor { command ->
          if (command == "bmgr --user 0 transport com.google.android.gms/.backup.BackupTransportService") {
            throw NotImplementedError("unexpected error")
          }
        }
      }
    val adbServices = DelegatingAdbServices(delegate, RecordingLogger())

    var caught: Throwable? = null
    try {
      adbServices.withSetup(BackupTransport.D2D) {}
    } catch (e: Throwable) {
      caught = e
    }

    assertThat(caught).isInstanceOf(NotImplementedError::class.java)
  }

  @Test
  fun waitForBackupManager_propagatesOuterTimeout() = runTest {
    val adbServices = FakeAdbServices("serial", 10)
    adbServices.addCommandOverride(Output("dumpsys backup users", "Backup Manager is running for users: 10"))

    var timedOut = false
    try {
      withTimeout(100.milliseconds) { adbServices.waitForBackupManager("0") }
    } catch (_: TimeoutCancellationException) {
      timedOut = true
    }

    assertThat(timedOut).isTrue()
  }

  @Test
  fun waitForBackupManager_multipleRunningUsers(): Unit = runTest {
    val adbServices = FakeAdbServices("serial", 10).apply { runningUsers = listOf("0", "10") }

    adbServices.waitForBackupManager("0")
    adbServices.waitForBackupManager("10")

    val result = runCatching { adbServices.waitForBackupManager("1") }
    val exception = result.exceptionOrNull() as BackupException
    assertThat(exception.errorCode).isEqualTo(BACKUP_MANAGER_IS_NOT_RUNNING)
    assertThat(exception.message).isEqualTo("Backup manager is not running for user 1")
  }

  @Test
  fun getCurrentUser_invalidOutput() {
    val adbServices = FakeAdbServices("serial", 10).addCommandOverride(Output(GET_CURRENT_USER, "invalid"))

    val exception = assertThrows(BackupException::class.java) { runBlocking { adbServices.getCurrentUser() } }
    assertThat(exception.errorCode).isEqualTo(UNEXPECTED_ERROR)
  }
}

private class RecordingLogger : Logger {
  val warnings = mutableListOf<Pair<String, Throwable?>>()

  override fun warn(message: String, throwable: Throwable?) {
    warnings.add(message to throwable)
  }

  override fun error(message: String, throwable: Throwable?) {}

  override fun info(message: String, throwable: Throwable?) {}

  override fun debug(message: String, throwable: Throwable?) {}

  override val isDebugEnabled: Boolean = false
}

private class DelegatingAdbServices(
  private val delegate: FakeAdbServices,
  logger: Logger,
  progressListener: BackupProgressListener? = FakeProgressListener(),
) : AbstractAdbServices("serial", logger, progressListener, 10, 100) {
  override val ioContext = EmptyCoroutineContext

  override suspend fun executeCommand(command: String, errorCode: ErrorCode): AdbServices.AdbOutput =
    delegate.executeCommand(command, errorCode)

  override suspend fun readContent(outputStream: OutputStream, uri: String, user: String) = delegate.readContent(outputStream, uri, user)

  override suspend fun writeContent(inputStream: InputStream, uri: String, user: String) = delegate.writeContent(inputStream, uri, user)
}
