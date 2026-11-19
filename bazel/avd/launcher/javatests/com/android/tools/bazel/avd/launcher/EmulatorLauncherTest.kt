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

import com.android.tools.bazel.avd.snapshot.test.TestData
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EmulatorLauncherTest {

  @Rule @JvmField val tempFolder = TemporaryFolder()

  @Test
  fun `fails when source properties file is missing`() {
    val env = createTestEnvironment(mode = LauncherMode.LAUNCH, writeSourceProperties = false)
    assertEquals(1, env.launcher.run())
    assertTrue(env.stderrText().contains("source.properties file not found"))
  }

  @Test
  fun `createSnapshot fails when API level or ABI is missing from source properties`() {
    val missingApi = createTestEnvironment(mode = LauncherMode.CREATE_SNAPSHOT, apiLevel = "")
    assertEquals(1, missingApi.launcher.run())
    assertTrue(missingApi.stderrText().contains("Could not parse API level"))

    val missingAbi = createTestEnvironment(mode = LauncherMode.CREATE_SNAPSHOT, abi = "")
    assertEquals(1, missingAbi.launcher.run())
    assertTrue(missingAbi.stderrText().contains("Could not parse ABI type"))
  }

  @Test
  fun `createSnapshot writes AVD config, boots, saves snapshot, and relocates paths`() {
    val env = createTestEnvironment(mode = LauncherMode.CREATE_SNAPSHOT, abi = "arm64-v8a")
    val fakeOps = env.fakeOps

    var bootPolls = 0
    fakeOps.onAdbCommand = { args ->
      when {
        args.contains("get-state") -> CommandResult(0, "")
        args.contains("keygen") -> {
          Files.writeString(Path.of(args.last()), "fake-key")
          CommandResult(0, "")
        }
        args.contains("sys.boot_completed") -> {
          bootPolls++
          if (bootPolls >= 2) CommandResult(0, "1\n") else CommandResult(0, "\n")
        }
        args.contains("emu") && args.contains("kill") -> {
          val avdDir = env.home.resolve(".android/avd/test_avd_template.avd")
          val snapDir = avdDir.resolve("snapshots/default_boot")
          Files.createDirectories(snapDir)
          val pbMessage =
            TestData.TestMessage.newBuilder()
              .setTopLevelString("${env.home}/external/sysimg/system.img")
              .setAnotherTopLevelString("${env.home}/.android/avd/test_avd_template.avd/foo")
              .build()
          Files.write(snapDir.resolve("snapshot.pb"), pbMessage.toByteArray())
          fakeOps.alivePids.remove(fakeOps.lastStartedPid)
          CommandResult(0, "OK\n")
        }
        else -> CommandResult(0, "")
      }
    }

    assertEquals(0, env.launcher.run())

    val finalAvdDir = env.execRoot.resolve("bazel-out/test_avd_snapshot/test_avd_template.avd")
    assertTrue(Files.isDirectory(finalAvdDir))

    val configIni = Files.readString(finalAvdDir.resolve("config.ini"))
    assertTrue(configIni.contains("abi.type=arm64-v8a"))
    assertTrue(configIni.contains("hw.cpu.arch=arm64"))
    assertTrue(configIni.contains("image.sysdir.1=__PLACEHOLDER_EXTERNAL__/sysimg"))

    val portableIni = Files.readString(finalAvdDir.resolve("test_avd_template.ini"))
    assertTrue(portableIni.contains("path=__PLACEHOLDER_HOME__/.android/avd/__PLACEHOLDER_AVD_NAME__.avd"))
    assertTrue(portableIni.contains("path.rel=avd/__PLACEHOLDER_AVD_NAME__.avd"))

    val patchedPb = TestData.TestMessage.parseFrom(Files.readAllBytes(finalAvdDir.resolve("snapshots/default_boot/snapshot.pb")))
    assertEquals("__PLACEHOLDER_EXTERNAL__/sysimg/system.img", patchedPb.topLevelString)
    assertEquals(
      "__PLACEHOLDER_HOME__/.android/avd/__PLACEHOLDER_AVD_NAME__.avd/foo",
      patchedPb.anotherTopLevelString,
    )

    assertTrue(fakeOps.startedCommands.single().contains("-no-snapshot-load"))
  }

  @Test
  fun `createSnapshot retries on failed boot and succeeds on second attempt`() {
    val env = createTestEnvironment(mode = LauncherMode.CREATE_SNAPSHOT)
    val fakeOps = env.fakeOps

    var attempt = 0
    fakeOps.onStartWatcher = { pid ->
      attempt++
      if (attempt == 1) {
        fakeOps.alivePids.remove(pid)
      }
    }
    fakeOps.onAdbCommand = { args ->
      when {
        args.contains("get-state") -> CommandResult(0, "")
        args.contains("keygen") -> CommandResult(0, "")
        args.contains("sys.boot_completed") -> CommandResult(0, "1\n")
        args.contains("emu") && args.contains("kill") -> {
          val snapDir = env.home.resolve(".android/avd/test_avd_template.avd/snapshots/default_boot")
          Files.createDirectories(snapDir)
          Files.write(
            snapDir.resolve("snapshot.pb"),
            TestData.TestMessage.newBuilder().setTopLevelString("ok").build().toByteArray(),
          )
          fakeOps.alivePids.remove(fakeOps.lastStartedPid)
          CommandResult(0, "OK")
        }
        else -> CommandResult(0, "")
      }
    }

    assertEquals(0, env.launcher.run())
    assertEquals(2, fakeOps.startedCommands.size)
  }

  @Test
  fun `createSnapshot fails after exhausting all three retries on boot timeout`() {
    val env =
      createTestEnvironment(
        mode = LauncherMode.CREATE_SNAPSHOT,
        extraEnv = mapOf("EMULATOR_BOOT_TIMEOUT" to "2"),
      )
    env.fakeOps.onAdbCommand = { args ->
      when {
        args.contains("get-state") -> CommandResult(0, "")
        args.contains("keygen") -> CommandResult(0, "")
        args.contains("sys.boot_completed") -> CommandResult(0, "\n")
        else -> CommandResult(0, "")
      }
    }

    assertEquals(1, env.launcher.run())
    assertEquals(3, env.fakeOps.startedCommands.size)
    assertTrue(env.stdoutText().contains("Initial emulator boot timeout is 2 seconds."))
    assertTrue(env.stdoutText().contains("did not boot within the 2 second timeout"))
    assertTrue(env.stderrText().contains("failed to boot after all retries"))
  }

  @Test
  fun `createSnapshot force kills emulator if snapshot save shutdown times out`() {
    val env =
      createTestEnvironment(
        mode = LauncherMode.CREATE_SNAPSHOT,
        snapshotSaveTimeoutSeconds = 2,
      )
    env.fakeOps.onAdbCommand = { args ->
      when {
        args.contains("get-state") -> CommandResult(0, "")
        args.contains("keygen") -> CommandResult(0, "")
        args.contains("sys.boot_completed") -> CommandResult(0, "1\n")
        args.contains("emu") && args.contains("kill") -> {
          // Create snapshot.pb, but leave emulator alive so shutdown times out.
          val snapDir = env.home.resolve(".android/avd/test_avd_template.avd/snapshots/default_boot")
          Files.createDirectories(snapDir)
          Files.write(
            snapDir.resolve("snapshot.pb"),
            TestData.TestMessage.newBuilder().setTopLevelString("ok").build().toByteArray(),
          )
          CommandResult(0, "OK")
        }
        else -> CommandResult(0, "")
      }
    }

    assertEquals(0, env.launcher.run())
    assertTrue(env.stderrText().contains("did not shut down gracefully within 2 seconds"))
    assertEquals(listOf(env.fakeOps.lastStartedPid to true), env.fakeOps.signalsSent)
  }

  @Test
  fun `launch fails immediately on ADB unauthorized`() {
    val env = createTestEnvironment(mode = LauncherMode.CREATE_SNAPSHOT)
    env.fakeOps.onAdbCommand = { args ->
      when {
        args.contains("get-state") -> CommandResult(0, "")
        args.contains("keygen") -> CommandResult(0, "")
        args.contains("sys.boot_completed") -> CommandResult(1, "error: device unauthorized.")
        else -> CommandResult(0, "")
      }
    }

    assertEquals(1, env.launcher.run())
    assertEquals(1, env.fakeOps.startedCommands.size)
    assertTrue(env.stderrText().contains("Error: Emulator requires ADB authorization."))
  }

  @Test
  fun `launch fails when snapshot directory is missing`() {
    val env = createTestEnvironment(mode = LauncherMode.LAUNCH)
    assertEquals(1, env.launcher.run())
    assertTrue(env.stderrText().contains("Snapshot directory not found"))
  }

  @Test
  fun `launch fails and kills watcher when emulator PID file is never written`() {
    val env = createTestEnvironment(mode = LauncherMode.LAUNCH)
    createMinimalSnapshot(env.execRoot)
    env.fakeOps.writePidFileOnStart = false
    env.fakeOps.onAdbCommand = { CommandResult(0, "") }

    assertEquals(1, env.launcher.run())
    assertTrue(env.stderrText().contains("PID was not recorded"))
    assertTrue(env.fakeOps.watcherKilled)
  }

  @Test
  fun `launch from snapshot dereferences symlinks, replaces prior instance, relocates paths, and passes OS flags`() {
    val testTmpDir = tempFolder.newFolder("test_tmpdir").toPath()
    val env =
      createTestEnvironment(
        mode = LauncherMode.LAUNCH,
        hostOs = HostOs.LINUX,
        extraEnv = mapOf("TEST_TMPDIR" to testTmpDir.toString()),
        userExtraArgs = listOf("-no-audio"),
      )

    // Pre-populate a stale AVD instance directory to ensure it is deleted before copying.
    val staleInstanceDir = testTmpDir.resolve(".android/avd/test_avd-5554.avd")
    Files.createDirectories(staleInstanceDir)
    Files.writeString(staleInstanceDir.resolve("stale_leftover.txt"), "old")

    val snapshotAvdDir = env.execRoot.resolve("tools/base/bazel/avd/test_avd_snapshot/test_avd_template.avd")
    val snapBootDir = snapshotAvdDir.resolve("snapshots/default_boot")
    Files.createDirectories(snapBootDir)

    val symlinkTarget = tempFolder.newFile("readonly_target.ini").toPath()
    Files.writeString(
      symlinkTarget,
      "image.sysdir.1=__PLACEHOLDER_EXTERNAL__/sysimg\nhome=__PLACEHOLDER_HOME__\n",
    )
    Files.setPosixFilePermissions(symlinkTarget, setOf(PosixFilePermission.OWNER_READ))
    try {
      Files.createSymbolicLink(snapshotAvdDir.resolve("config.ini"), symlinkTarget)

      Files.writeString(
        snapshotAvdDir.resolve("test_avd_template.ini"),
        "path=__PLACEHOLDER_HOME__/.android/avd/__PLACEHOLDER_AVD_NAME__.avd\n",
      )
      val pbMessage =
        TestData.TestMessage.newBuilder()
          .setTopLevelString("__PLACEHOLDER_EXTERNAL__/sysimg")
          .setAnotherTopLevelString("__PLACEHOLDER_HOME__/__PLACEHOLDER_AVD_NAME__")
          .build()
      Files.write(snapBootDir.resolve("snapshot.pb"), pbMessage.toByteArray())

      env.fakeOps.onAdbCommand = { args ->
        when {
          args.contains("get-state") -> CommandResult(0, "")
          args.contains("keygen") -> CommandResult(0, "")
          args.contains("sys.boot_completed") -> CommandResult(0, "1\n")
          else -> CommandResult(0, "")
        }
      }

      assertEquals(0, env.launcher.run())

      val instanceAvdDir = testTmpDir.resolve(".android/avd/test_avd-5554.avd")
      val instanceIni = testTmpDir.resolve(".android/avd/test_avd-5554.ini")
      assertFalse(Files.exists(instanceAvdDir.resolve("stale_leftover.txt")))
      assertTrue(Files.isRegularFile(instanceIni))
      assertFalse(Files.isSymbolicLink(instanceAvdDir.resolve("config.ini")))
      assertTrue(Files.isWritable(instanceAvdDir.resolve("config.ini")))

      val relocatedConfig = Files.readString(instanceAvdDir.resolve("config.ini"))
      assertTrue(relocatedConfig.contains("image.sysdir.1=${env.execRoot}/../sysimg"))
      assertTrue(relocatedConfig.contains("home=$testTmpDir"))

      val relocatedIni = Files.readString(instanceIni)
      assertTrue(relocatedIni.contains("path=$testTmpDir/.android/avd/test_avd-5554.avd"))

      val relocatedPb = TestData.TestMessage.parseFrom(Files.readAllBytes(instanceAvdDir.resolve("snapshots/default_boot/snapshot.pb")))
      assertEquals("${env.execRoot}/../sysimg", relocatedPb.topLevelString)
      assertEquals("$testTmpDir/test_avd-5554", relocatedPb.anotherTopLevelString)

      val cmd = env.fakeOps.startedCommands.single()
      assertEquals("prebuilts/studio/sdk/linux/emulator/emulator", cmd.first())
      assertEquals("test_avd-5554", cmd[cmd.indexOf("-avd") + 1])
      assertEquals("5554", cmd[cmd.indexOf("-port") + 1])
      assertTrue(cmd.contains("-no-snapshot-save"))
      assertTrue(cmd.contains("-force-snapshot-load"))
      assertTrue(cmd.contains("-no-audio"))
      assertTrue(env.stdoutText().contains("Detaching script from emulator output."))

      val watcherEnv = env.fakeOps.startedEnvs.single()
      assertEquals(testTmpDir.toString(), watcherEnv["HOME"])
      assertEquals(testTmpDir.toString(), watcherEnv["ANDROID_PREFS_ROOT"])
      assertEquals("$testTmpDir/prebuilts/studio/sdk/linux", watcherEnv["ANDROID_HOME"])
      assertEquals("$testTmpDir/.android", watcherEnv["ANDROID_USER_HOME"])
      assertEquals("$testTmpDir/.android", watcherEnv["ANDROID_EMULATOR_HOME"])
      assertEquals("$testTmpDir/.android/avd", watcherEnv["ANDROID_AVD_HOME"])
    } finally {
      Files.setPosixFilePermissions(
        symlinkTarget,
        setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
      )
    }
  }

  @Test
  fun `launch on Darwin omits force-snapshot-load`() {
    val env = createTestEnvironment(mode = LauncherMode.LAUNCH, hostOs = HostOs.DARWIN)
    createMinimalSnapshot(env.execRoot)

    env.fakeOps.onAdbCommand = { args ->
      when {
        args.contains("get-state") -> CommandResult(0, "")
        args.contains("keygen") -> CommandResult(0, "")
        args.contains("sys.boot_completed") -> CommandResult(0, "1\n")
        else -> CommandResult(0, "")
      }
    }

    assertEquals(0, env.launcher.run())
    val cmd = env.fakeOps.startedCommands.single()
    assertTrue(cmd.contains("-no-snapshot-save"))
    assertFalse(cmd.contains("-force-snapshot-load"))
  }

  @Test
  fun `kill saves logs and crash db when emulator stopped prematurely`() {
    val outputsDir = tempFolder.newFolder("undeclared_outputs").toPath()
    val crashDbDir = tempFolder.newFolder("emu_crash_db").toPath()
    Files.writeString(crashDbDir.resolve("dump.dmp"), "crash-dump")

    val env =
      createTestEnvironment(
        mode = LauncherMode.KILL,
        extraEnv = mapOf("TEST_UNDECLARED_OUTPUTS_DIR" to outputsDir.toString()),
      )

    Files.writeString(env.home.resolve("emulator-5554.pid"), "4242\n")
    Files.writeString(
      env.home.resolve("emulator-log-5554.txt"),
      "INFO | Storing crashdata in: /tmp/old-crash.db, detection is enabled for process: 1\n" +
        "INFO | Storing crashdata in: $crashDbDir, detection is enabled for process: 4242\n" +
        "Emulator process 4242 exited with code 137 (signal 9: KILL).\n",
    )

    env.fakeOps.onAdbCommand = { args ->
      when {
        args.contains("emu") && args.contains("kill") -> CommandResult(1, "error: device not found")
        args.contains("get-state") -> CommandResult(1, "")
        else -> CommandResult(0, "")
      }
    }

    assertEquals(0, env.launcher.run())
    assertTrue(env.stderrText().contains("stopped before it was killed"))
    assertTrue(env.stdoutText().contains("The full emulator log is saved as"))
    assertTrue(env.stdoutText().contains("The emulator crash reports in $crashDbDir are saved as"))
    assertTrue(env.stdoutText().contains("exited with code 137"))
    assertFalse(Files.exists(env.home.resolve("emulator-5554.pid")))

    val savedNames = Files.list(outputsDir).use { it.map { p -> p.fileName.toString() }.toList() }
    assertTrue(savedNames.any { it.startsWith("emulator-log-5554-") })
    assertTrue(savedNames.any { it.startsWith("emulator-crash-db-5554-") })
  }

  @Test
  fun `saveEmulatorLogs tolerates invalid UTF-8 bytes, truncates to last 100 lines, and runs only once`() {
    val outputsDir = tempFolder.newFolder("undeclared_outputs_utf8").toPath()
    val env =
      createTestEnvironment(
        mode = LauncherMode.KILL,
        extraEnv = mapOf("TEST_UNDECLARED_OUTPUTS_DIR" to outputsDir.toString()),
      )

    val rawBytes = ByteArrayOutputStream()
    for (i in 1..120) {
      rawBytes.write("log-line-$i\n".toByteArray(StandardCharsets.UTF_8))
    }
    rawBytes.write(byteArrayOf(0xC3.toByte(), 0x28.toByte(), '\n'.code.toByte()))
    Files.write(env.home.resolve("emulator-log-5554.txt"), rawBytes.toByteArray())

    env.launcher.saveEmulatorLogs()
    // Calling a second time should be a no-op.
    env.launcher.saveEmulatorLogs()

    val out = env.stdoutText()
    assertFalse(out.contains("log-line-1\n"))
    assertTrue(out.contains("log-line-120"))
    assertEquals(1L, Files.list(outputsDir).use { it.count() })
  }

  @Test
  fun `kill healthy emulator does not save logs`() {
    val outputsDir = tempFolder.newFolder("undeclared_outputs_healthy").toPath()
    val env =
      createTestEnvironment(
        mode = LauncherMode.KILL,
        extraEnv = mapOf("TEST_UNDECLARED_OUTPUTS_DIR" to outputsDir.toString()),
      )

    Files.writeString(env.home.resolve("emulator-5554.pid"), "5001\n")
    Files.writeString(env.home.resolve("emulator-log-5554.txt"), "normal log\n")
    env.fakeOps.alivePids.add(5001L)
    env.fakeOps.commandLines[5001L] = "emulator -avd test_avd-5554 -port 5554 -no-window"

    env.fakeOps.onAdbCommand = { args ->
      when {
        args.contains("emu") && args.contains("kill") -> CommandResult(0, "OK\n")
        args.contains("get-state") -> CommandResult(1, "")
        else -> CommandResult(0, "")
      }
    }

    assertEquals(0, env.launcher.run())
    assertFalse(env.stdoutText().contains("The full emulator log is saved"))
    assertEquals(0L, Files.list(outputsDir).use { it.count() })
    assertFalse(Files.exists(env.home.resolve("emulator-5554.pid")))
  }

  @Test
  fun `kill unresponsive emulator prints diagnostics and escalates SIGTERM to SIGKILL`() {
    val outputsDir = tempFolder.newFolder("undeclared_outputs_force").toPath()
    val env =
      createTestEnvironment(
        mode = LauncherMode.KILL,
        extraEnv = mapOf("TEST_UNDECLARED_OUTPUTS_DIR" to outputsDir.toString()),
        killWaitTimeoutSeconds = 2,
        forceKillGracePeriodSeconds = 2,
        forceKillWaitTimeoutSeconds = 5,
      )

    Files.writeString(env.home.resolve("emulator-5554.pid"), "6001\n")
    Files.writeString(env.home.resolve("emulator-log-5554.txt"), "hung emulator log\n")
    env.fakeOps.alivePids.addAll(listOf(6001L, 6002L))
    env.fakeOps.descendants[6001L] = listOf(6002L)
    env.fakeOps.commandLines[6001L] = "emulator -avd test_avd-5554 -port 5554 -no-window"

    var deviceOnline = true
    env.fakeOps.onSignal = { pid, force ->
      if (force) {
        env.fakeOps.alivePids.remove(pid)
        if (env.fakeOps.alivePids.isEmpty()) {
          deviceOnline = false
        }
      }
    }
    env.fakeOps.onAdbCommand = { args ->
      when {
        args.contains("emu") && args.contains("kill") -> CommandResult(0, "OK")
        args.contains("get-state") -> if (deviceOnline) CommandResult(0, "device\n") else CommandResult(1, "")
        args.contains("get-current-user") -> CommandResult(0, "0\n")
        else -> CommandResult(0, "")
      }
    }

    assertEquals(0, env.launcher.run())
    assertTrue(env.stdoutText().contains("--- Diagnostics for emulator-5554 (emulator PID: 6001) ---"))
    assertTrue(env.stdoutText().contains("Sending SIGTERM to emulator processes: 6001 6002"))
    assertTrue(env.stdoutText().contains("Sending SIGKILL to: 6001 6002"))
    assertTrue(env.stderrText().contains("was killed forcibly"))
    assertEquals(
      listOf(6001L to false, 6002L to false, 6001L to true, 6002L to true),
      env.fakeOps.signalsSent,
    )
  }

  @Test
  fun `kill fails if device stays online after forced kill`() {
    val env =
      createTestEnvironment(
        mode = LauncherMode.KILL,
        killWaitTimeoutSeconds = 1,
        forceKillGracePeriodSeconds = 1,
        forceKillWaitTimeoutSeconds = 1,
      )
    Files.writeString(env.home.resolve("emulator-5554.pid"), "6100\n")
    env.fakeOps.alivePids.add(6100L)
    env.fakeOps.commandLines[6100L] = "emulator -avd test_avd-5554 -port 5554"
    env.fakeOps.onAdbCommand = { args ->
      if (args.contains("get-state")) CommandResult(0, "device\n") else CommandResult(0, "")
    }

    assertEquals(1, env.launcher.run())
    assertTrue(env.stderrText().contains("is still online after the emulator was killed forcibly"))
  }

  @Test
  fun `kill ignores PID file pointing to unrelated process`() {
    val env = createTestEnvironment(mode = LauncherMode.KILL, killWaitTimeoutSeconds = 1)
    Files.writeString(env.home.resolve("emulator-5554.pid"), "7001\n")
    env.fakeOps.alivePids.add(7001L)
    env.fakeOps.commandLines[7001L] = "/usr/bin/some-other-process --port 9999"

    env.fakeOps.onAdbCommand = { args ->
      when {
        args.contains("get-state") -> CommandResult(0, "device\n")
        else -> CommandResult(0, "")
      }
    }

    assertEquals(1, env.launcher.run())
    assertTrue(env.stderrText().contains("Ignoring PID 7001"))
    assertTrue(env.stderrText().contains("emulator PID is unknown"))
    assertTrue(env.fakeOps.signalsSent.isEmpty())
  }

  @Test
  fun `launch kills stale emulator already connected on port`() {
    val env = createTestEnvironment(mode = LauncherMode.LAUNCH)
    createMinimalSnapshot(env.execRoot)

    Files.writeString(env.home.resolve("emulator-5554.pid"), "8001\n")
    env.fakeOps.alivePids.add(8001L)
    env.fakeOps.commandLines[8001L] = "emulator -avd test_avd-5554 -port 5554"

    var staleConnected = true
    env.fakeOps.onSignal = { pid, _ ->
      if (pid == 8001L) {
        env.fakeOps.alivePids.remove(pid)
        staleConnected = false
      }
    }
    env.fakeOps.onAdbCommand = { args ->
      when {
        args.contains("get-state") -> if (staleConnected) CommandResult(0, "device\n") else CommandResult(1, "")
        args.contains("keygen") -> CommandResult(0, "")
        args.contains("sys.boot_completed") -> CommandResult(0, "1\n")
        else -> CommandResult(0, "")
      }
    }

    assertEquals(0, env.launcher.run())
    assertTrue(env.stderrText().contains("already connected (state: 'device')"))
    assertEquals(listOf(8001L to false), env.fakeOps.signalsSent)
    assertEquals(1, env.fakeOps.startedCommands.size)
  }

  @Test
  fun `launch aborts if stale device on port never disconnects`() {
    val env = createTestEnvironment(mode = LauncherMode.LAUNCH, forceKillWaitTimeoutSeconds = 1)
    createMinimalSnapshot(env.execRoot)
    env.fakeOps.onAdbCommand = { args ->
      if (args.contains("get-state")) CommandResult(0, "device\n") else CommandResult(0, "")
    }

    assertEquals(1, env.launcher.run())
    assertTrue(env.stderrText().contains("Not launching a new emulator on port 5554"))
    assertTrue(env.fakeOps.startedCommands.isEmpty())
  }

  @Test
  fun `launch prefers emulatorShortPath when present and falls back to emulatorPath`() {
    val shortRelPath = Path.of("short/emulator/emulator")
    val withShortPath =
      createTestEnvironment(
        mode = LauncherMode.LAUNCH,
        emulatorShortPath = shortRelPath,
      )
    createMinimalSnapshot(withShortPath.execRoot)
    val shortBinary = withShortPath.execRoot.resolve(shortRelPath)
    Files.createDirectories(shortBinary.parent)
    Files.createFile(shortBinary)
    withShortPath.fakeOps.onAdbCommand = { args ->
      if (args.contains("sys.boot_completed")) CommandResult(0, "1\n") else CommandResult(0, "")
    }

    assertEquals(0, withShortPath.launcher.run())
    assertEquals(shortRelPath.toString(), withShortPath.fakeOps.startedCommands.single().first())

    val missingShortPath =
      createTestEnvironment(
        mode = LauncherMode.LAUNCH,
        emulatorShortPath = shortRelPath,
      )
    createMinimalSnapshot(missingShortPath.execRoot)
    missingShortPath.fakeOps.onAdbCommand = { args ->
      if (args.contains("sys.boot_completed")) CommandResult(0, "1\n") else CommandResult(0, "")
    }

    assertEquals(0, missingShortPath.launcher.run())
    assertEquals(
      "prebuilts/studio/sdk/linux/emulator/emulator",
      missingShortPath.fakeOps.startedCommands.single().first(),
    )
  }

  @Test
  fun `launch falls back to snapshotDirPath when snapshotDirShortPath does not exist`() {
    val env = createTestEnvironment(mode = LauncherMode.LAUNCH)
    createMinimalSnapshot(env.execRoot, relativeSnapshotDir = "bazel-out/test_avd_snapshot")
    env.fakeOps.onAdbCommand = { args ->
      if (args.contains("sys.boot_completed")) CommandResult(0, "1\n") else CommandResult(0, "")
    }

    assertEquals(0, env.launcher.run())
    assertEquals(1, env.fakeOps.startedCommands.size)
  }

  @Test
  fun `adb polling calls pass bounded timeouts and timed-out get-state is not treated as offline`() {
    val env = createTestEnvironment(mode = LauncherMode.KILL, killWaitTimeoutSeconds = 1)
    env.fakeOps.onAdbCommand = { args ->
      if (args.contains("get-state")) {
        CommandResult(exitCode = 124, stdout = "", timedOut = true)
      } else {
        CommandResult(0, "OK")
      }
    }

    assertEquals(1, env.launcher.run())
    assertTrue(env.stdoutText().contains("unknown (timed out)"))
    assertTrue(env.stderrText().contains("Timed out after 1 seconds"))

    val getStateCall = env.fakeOps.adbCalls.first { it.first.contains("get-state") }
    assertTrue("Expected timeout on adb get-state", getStateCall.second != null && getStateCall.second!! > 0)

    val launchEnv = createTestEnvironment(mode = LauncherMode.CREATE_SNAPSHOT)
    launchEnv.fakeOps.onAdbCommand = { args ->
      when {
        args.contains("sys.boot_completed") -> CommandResult(0, "1\n")
        args.contains("emu") && args.contains("kill") -> {
          val snapDir = launchEnv.home.resolve(".android/avd/test_avd_template.avd/snapshots/default_boot")
          Files.createDirectories(snapDir)
          Files.write(
            snapDir.resolve("snapshot.pb"),
            TestData.TestMessage.newBuilder().setTopLevelString("ok").build().toByteArray(),
          )
          launchEnv.fakeOps.alivePids.remove(launchEnv.fakeOps.lastStartedPid)
          CommandResult(0, "OK")
        }
        else -> CommandResult(0, "")
      }
    }
    assertEquals(0, launchEnv.launcher.run())
    assertTrue(
      "Expected timeout on all adb polling calls",
      launchEnv.fakeOps.adbCalls.all { (_, timeout) -> timeout != null && timeout > 0 },
    )
  }

  @Test
  fun `relocateIniFiles preserves non-UTF-8 bytes while replacing ASCII placeholders`() {
    val dir = tempFolder.newFolder("non_utf8_ini").toPath()
    val iniFile = dir.resolve("config.ini")
    val originalBytes =
      "path=__PLACEHOLDER_HOME__/avd\nraw=".toByteArray(StandardCharsets.ISO_8859_1) +
        byteArrayOf(0xE9.toByte(), 0xFF.toByte(), '\n'.code.toByte())
    Files.write(iniFile, originalBytes)

    AvdFiles.relocateIniFiles(dir, mapOf("__PLACEHOLDER_HOME__" to "/custom/home"))

    val expectedBytes =
      "path=/custom/home/avd\nraw=".toByteArray(StandardCharsets.ISO_8859_1) + byteArrayOf(0xE9.toByte(), 0xFF.toByte(), '\n'.code.toByte())
    assertTrue(expectedBytes.contentEquals(Files.readAllBytes(iniFile)))
  }

  @Test
  fun `moveDirectory clears stale files when replacing a non-empty target directory`() {
    val source = tempFolder.newFolder("move_src").toPath()
    val target = tempFolder.newFolder("move_dst").toPath()
    Files.writeString(source.resolve("fresh.txt"), "new-data")
    Files.writeString(target.resolve("stale.txt"), "old-data")

    AvdFiles.moveDirectory(source, target)

    assertFalse(Files.exists(source))
    assertFalse(Files.exists(target.resolve("stale.txt")))
    assertEquals("new-data", Files.readString(target.resolve("fresh.txt")))
  }

  private fun createMinimalSnapshot(
    execRoot: Path,
    relativeSnapshotDir: String = "tools/base/bazel/avd/test_avd_snapshot",
  ) {
    val snapshotAvdDir = execRoot.resolve("$relativeSnapshotDir/test_avd_template.avd")
    val snapBootDir = snapshotAvdDir.resolve("snapshots/default_boot")
    Files.createDirectories(snapBootDir)
    Files.writeString(snapshotAvdDir.resolve("config.ini"), "hw.cpu.arch=x86_64\n")
    Files.writeString(snapshotAvdDir.resolve("test_avd_template.ini"), "path=__PLACEHOLDER_HOME__\n")
    Files.write(
      snapBootDir.resolve("snapshot.pb"),
      TestData.TestMessage.newBuilder().setTopLevelString("ok").build().toByteArray(),
    )
  }

  private data class TestEnvironment(
    val execRoot: Path,
    val home: Path,
    val fakeOps: FakeProcessOperations,
    val launcher: EmulatorLauncher,
    private val stdoutBuf: ByteArrayOutputStream,
    private val stderrBuf: ByteArrayOutputStream,
  ) {
    fun stdoutText(): String = stdoutBuf.toString(StandardCharsets.UTF_8)

    fun stderrText(): String = stderrBuf.toString(StandardCharsets.UTF_8)
  }

  private fun createTestEnvironment(
    mode: LauncherMode,
    port: Int = 5554,
    hostOs: HostOs = HostOs.LINUX,
    abi: String = "x86_64",
    apiLevel: String = "33",
    writeSourceProperties: Boolean = true,
    emulatorShortPath: Path? = null,
    extraEnv: Map<String, String> = emptyMap(),
    userExtraArgs: List<String> = emptyList(),
    killWaitTimeoutSeconds: Long = 5,
    snapshotSaveTimeoutSeconds: Long = 5,
    forceKillGracePeriodSeconds: Long = 2,
    forceKillWaitTimeoutSeconds: Long = 5,
  ): TestEnvironment {
    val execRoot = tempFolder.newFolder("execroot_${System.nanoTime()}").toPath()
    if (writeSourceProperties) {
      val sourceProps = execRoot.resolve("external/sysimg/source.properties")
      Files.createDirectories(sourceProps.parent)
      val lines = buildList {
        if (apiLevel.isNotEmpty()) add("AndroidVersion.ApiLevel=$apiLevel")
        if (abi.isNotEmpty()) add("SystemImage.Abi=$abi")
      }
      Files.writeString(sourceProps, lines.joinToString("\n") + "\n")
    }

    val home = extraEnv["TEST_TMPDIR"]?.let(Path::of) ?: execRoot
    val fakeOps = FakeProcessOperations()
    val stdoutBuf = ByteArrayOutputStream()
    val stderrBuf = ByteArrayOutputStream()

    val config =
      LauncherConfig(
        avdName = "test_avd",
        emulatorPath = Path.of("prebuilts/studio/sdk/${hostOs.sdkDirName}/emulator/emulator"),
        emulatorShortPath = emulatorShortPath,
        sourcePropertiesPath = Path.of("external/sysimg/source.properties"),
        sourcePropertiesShortPath = Path.of("../sysimg/source.properties"),
        snapshotDirPath = Path.of("bazel-out/test_avd_snapshot"),
        snapshotDirShortPath = Path.of("tools/base/bazel/avd/test_avd_snapshot"),
        mode = mode,
        port = port,
        userExtraArgs = userExtraArgs,
      )

    val launcher =
      EmulatorLauncher(
        config = config,
        hostOs = hostOs,
        execRoot = execRoot,
        env = extraEnv,
        processOps = fakeOps,
        stdout = PrintStream(stdoutBuf, true, StandardCharsets.UTF_8),
        stderr = PrintStream(stderrBuf, true, StandardCharsets.UTF_8),
        killWaitTimeoutSeconds = killWaitTimeoutSeconds,
        snapshotSaveTimeoutSeconds = snapshotSaveTimeoutSeconds,
        forceKillGracePeriodSeconds = forceKillGracePeriodSeconds,
        forceKillWaitTimeoutSeconds = forceKillWaitTimeoutSeconds,
        pidPollAttempts = 5,
        pidPollIntervalMillis = 1,
        bootPollIntervalMillis = 1,
        logTailPollIntervalMillis = 10,
      )

    return TestEnvironment(execRoot, home, fakeOps, launcher, stdoutBuf, stderrBuf)
  }

  private class FakeProcessOperations : ProcessOperations {
    var clockSeconds: Long = 0
    var nextPid: Long = 1000
    var lastStartedPid: Long = -1
    var writePidFileOnStart: Boolean = true
    var watcherKilled: Boolean = false
    val alivePids = mutableSetOf<Long>()
    val commandLines = mutableMapOf<Long, String>()
    val descendants = mutableMapOf<Long, List<Long>>()
    val startedCommands = mutableListOf<List<String>>()
    val startedEnvs = mutableListOf<Map<String, String>>()
    val adbCalls = mutableListOf<Pair<List<String>, Long?>>()
    val signalsSent = mutableListOf<Pair<Long, Boolean>>()

    var onAdbCommand: (List<String>) -> CommandResult = { CommandResult(0, "") }
    var onStartWatcher: (Long) -> Unit = {}
    var onSignal: (Long, Boolean) -> Unit = { pid, force -> if (force) alivePids.remove(pid) }

    override fun runCommand(
      command: List<String>,
      env: Map<String, String>,
      timeoutSeconds: Long?,
      mergeStderr: Boolean,
    ): CommandResult {
      if (command.firstOrNull()?.endsWith("/adb") == true) {
        val adbArgs = command.drop(1)
        adbCalls.add(adbArgs to timeoutSeconds)
        return onAdbCommand(adbArgs)
      }
      if (command.firstOrNull() == "ps") {
        return CommandResult(0, "  PID  PPID STAT ELAPSED ARGS\n")
      }
      return CommandResult(0, "")
    }

    override fun startDetachedEmulatorWatcher(
      pidFile: Path,
      logFile: Path,
      emulatorCommand: List<String>,
      env: Map<String, String>,
    ): StartedProcess {
      startedCommands.add(emulatorCommand)
      startedEnvs.add(env)
      val pid = ++nextPid
      lastStartedPid = pid
      alivePids.add(pid)
      commandLines[pid] = emulatorCommand.joinToString(" ")
      if (writePidFileOnStart) {
        Files.writeString(pidFile, "$pid\n")
      }
      onStartWatcher(pid)
      return object : StartedProcess {
        override val pid: Long = pid

        override fun waitFor(): Int = 0

        override fun killDescendantsAndSelf() {
          watcherKilled = true
          alivePids.remove(pid)
        }
      }
    }

    override fun isProcessAlive(pid: Long): Boolean = pid in alivePids

    override fun commandLineOf(pid: Long): String? = commandLines[pid]

    override fun descendantPids(pid: Long): List<Long> = descendants[pid].orEmpty()

    override fun sendSignal(pid: Long, force: Boolean) {
      signalsSent.add(pid to force)
      onSignal(pid, force)
    }

    override fun sleepMillis(millis: Long) {
      clockSeconds += 1
    }

    override fun elapsedSecondsSince(startNanos: Long): Long = clockSeconds - TimeUnit.NANOSECONDS.toSeconds(startNanos)

    override fun nowNanos(): Long = TimeUnit.SECONDS.toNanos(clockSeconds)
  }
}
