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

import com.android.tools.bazel.avd.snapshot.patchProtoFile
import java.io.IOException
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.system.exitProcess

/**
 * Self-contained utility to create emulator snapshots, launch emulators from those snapshots, and stop running emulator instances for Bazel
 * test targets.
 */
fun main(args: Array<String>) {
  val config =
    try {
      LauncherArgParser.parse(args)
    } catch (e: ArgumentException) {
      if (e.showUsage) {
        System.err.println(LauncherArgParser.USAGE)
      } else {
        System.err.println(e.message)
      }
      exitProcess(1)
    }

  val hostOs = HostOs.detect()
  if (hostOs == null) {
    System.err.println("Error: Windows is not supported.")
    exitProcess(1)
  }

  val launcher =
    EmulatorLauncher(
      config = config,
      hostOs = hostOs,
      execRoot = Path.of("").toAbsolutePath(),
      env = System.getenv(),
      processOps = SystemProcessOperations(),
      stdout = System.out,
      stderr = System.err,
    )
  val exitCode =
    try {
      launcher.run()
    } catch (e: Exception) {
      System.err.println("Error: ${e.message ?: e.javaClass.simpleName}")
      e.printStackTrace(System.err)
      1
    }
  exitProcess(exitCode)
}

class EmulatorLauncher(
  private val config: LauncherConfig,
  private val hostOs: HostOs,
  private val execRoot: Path,
  private val env: Map<String, String>,
  private val processOps: ProcessOperations,
  private val stdout: PrintStream = System.out,
  private val stderr: PrintStream = System.err,
  private val killWaitTimeoutSeconds: Long = DEFAULT_KILL_WAIT_TIMEOUT_SECONDS,
  private val snapshotSaveTimeoutSeconds: Long = DEFAULT_SNAPSHOT_SAVE_TIMEOUT_SECONDS,
  private val forceKillGracePeriodSeconds: Long = DEFAULT_FORCE_KILL_GRACE_PERIOD_SECONDS,
  private val forceKillWaitTimeoutSeconds: Long = DEFAULT_FORCE_KILL_WAIT_TIMEOUT_SECONDS,
  private val pidPollAttempts: Int = DEFAULT_PID_POLL_ATTEMPTS,
  private val pidPollIntervalMillis: Long = DEFAULT_PID_POLL_INTERVAL_MILLIS,
  private val bootPollIntervalMillis: Long = DEFAULT_POLL_INTERVAL_MILLIS,
  private val logTailPollIntervalMillis: Long = DEFAULT_LOG_TAIL_POLL_INTERVAL_MILLIS,
) {

  private val home: String = env["TEST_TMPDIR"]?.takeIf { it.isNotEmpty() } ?: execRoot.toString()
  private val homePath: Path = Path.of(home)
  private val androidUserHome: Path = homePath.resolve(".android")
  private val androidEmulatorHome: Path = androidUserHome
  private val androidAvdHome: Path = androidEmulatorHome.resolve("avd")
  private val androidHome: String = "$home/prebuilts/studio/sdk/${hostOs.sdkDirName}"

  private val adbPath: String = "prebuilts/studio/sdk/${hostOs.sdkDirName}/platform-tools/adb"
  private val emuLogFile: Path = homePath.resolve("emulator-log-${config.port}.txt")
  private val emuPidFile: Path = homePath.resolve("emulator-${config.port}.pid")

  private val childEnv: Map<String, String> =
    mapOf(
      "HOME" to home,
      "ANDROID_PREFS_ROOT" to home,
      "ANDROID_HOME" to androidHome,
      "ANDROID_USER_HOME" to androidUserHome.toString(),
      "ANDROID_EMULATOR_HOME" to androidEmulatorHome.toString(),
      "ANDROID_AVD_HOME" to androidAvdHome.toString(),
    )

  private val emulatorBootTimeoutSeconds: Long = env["EMULATOR_BOOT_TIMEOUT"]?.toLongOrNull() ?: DEFAULT_EMULATOR_BOOT_TIMEOUT_SECONDS

  private var emulatorLogsSaved: Boolean = false

  fun run(): Int {
    val sourcePropertiesPath = resolveSourceProperties()
    if (sourcePropertiesPath == null) {
      stderr.println("Error: System image's source.properties file not found.")
      return 1
    }

    stdout.println("Initial emulator boot timeout is $emulatorBootTimeoutSeconds seconds.")

    if (config.mode == LauncherMode.KILL) {
      return killEmulator()
    }

    ensureAdbSetup()

    val additionalEmulatorArgs = mutableListOf("-verbose", "-show-kernel")
    val avdNameToLaunch =
      when (config.mode) {
        LauncherMode.CREATE_SNAPSHOT -> prepareCreateSnapshot(sourcePropertiesPath, additionalEmulatorArgs) ?: return 1
        LauncherMode.LAUNCH -> prepareLaunchFromSnapshot(additionalEmulatorArgs) ?: return 1
        LauncherMode.KILL -> error("Unreachable")
      }

    if (!stopStaleDeviceIfPresent()) {
      return 1
    }

    return launchEmulator(avdNameToLaunch, additionalEmulatorArgs)
  }

  private fun resolveSourceProperties(): Path? {
    val shortPath = resolveFromExecRoot(config.sourcePropertiesShortPath)
    if (Files.isRegularFile(shortPath)) {
      return config.sourcePropertiesShortPath
    }
    val execPath = resolveFromExecRoot(config.sourcePropertiesPath)
    if (Files.isRegularFile(execPath)) {
      return config.sourcePropertiesPath
    }
    return null
  }

  private fun resolveEmulatorBinary(): String {
    val shortPath = config.emulatorShortPath
    if (shortPath != null && Files.exists(resolveFromExecRoot(shortPath))) {
      return shortPath.toString()
    }
    return config.emulatorPath.toString()
  }

  private fun resolveFromExecRoot(path: Path): Path = if (path.isAbsolute) path else execRoot.resolve(path)

  /**
   * Stops a running emulator on [LauncherConfig.port] via `adb emu kill` and waits for it to disconnect from ADB. If the emulator already
   * exited prematurely (e.g. crash or OOM killer), its logs and crash reports are preserved; if graceful shutdown times out, diagnostics
   * are printed and the emulator process tree is killed forcibly so subsequent launches on this port do not reuse a stuck instance.
   */
  private fun killEmulator(): Int {
    stdout.println("Killing emulator on port ${config.port} (${config.deviceSerial})...")
    val emuPid = recordedEmulatorPid()

    // The emulator should still be running when it is killed. If it isn't, it stopped while
    // tests were running (e.g. crash or OOM killer). Save the emulator's log and crash reports.
    if (Files.isRegularFile(emuPidFile) && emuPid == null) {
      val recordedPidText = AvdFiles.readFileTextQuietly(emuPidFile).trim()
      stderr.println("Warning: The emulator on port ${config.port} (PID $recordedPidText) stopped before it was killed.")
      saveEmulatorLogs()
    }

    val killResult =
      runAdb(
        listOf("-s", config.deviceSerial, "emu", "kill"),
        timeoutSeconds = ADB_KILL_TIMEOUT_SECONDS,
        mergeStderr = true,
      )
    stdout.println("'adb emu kill' exited with code ${killResult.exitCode}: ${killResult.stdout.trimEnd()}")

    stdout.println("Waiting for ${config.deviceSerial} to go offline...")
    if (waitForDeviceOffline(killWaitTimeoutSeconds)) {
      Files.deleteIfExists(emuPidFile)
      return 0
    }

    stderr.println("Error: Timed out after $killWaitTimeoutSeconds seconds waiting for ${config.deviceSerial} to go offline.")
    printKillDiagnostics(emuPid)

    if (emuPid == null) {
      stderr.println("Error: The emulator PID is unknown, so the emulator cannot be killed forcibly.")
      return 1
    }

    stderr.println("Warning: Killing the emulator forcibly.")
    forceKillEmulator(emuPid)
    if (waitForDeviceOffline(forceKillWaitTimeoutSeconds)) {
      Files.deleteIfExists(emuPidFile)
      stderr.println("Warning: ${config.deviceSerial} was killed forcibly because 'adb emu kill' didn't stop it.")
      return 0
    }

    stderr.println("Error: ${config.deviceSerial} is still online after the emulator was killed forcibly.")
    return 1
  }

  private fun ensureAdbSetup() {
    if (!Files.isDirectory(androidUserHome)) {
      stdout.println("Creating isolated Android user directory at $androidUserHome.")
      Files.createDirectories(androidUserHome)
    }

    val adbKey = androidEmulatorHome.resolve("adbkey")
    if (!Files.isRegularFile(adbKey)) {
      stdout.println("ADB key not found. Generating new key at $adbKey.")
      val result = runAdb(listOf("keygen", adbKey.toString()), timeoutSeconds = ADB_KILL_TIMEOUT_SECONDS, mergeStderr = true)
      if (result.stdout.isNotEmpty()) {
        stdout.print(result.stdout)
      }
    }
  }

  /**
   * Creates a fresh `<avdName>_template` AVD from `source.properties` and requests a clean cold boot (`-no-snapshot-load`) so the saved
   * snapshot starts from a consistent state.
   *
   * Uses a single `_template` name rather than a port-suffixed name because snapshot creation runs once at build time to produce the shared
   * template snapshot.
   */
  private fun prepareCreateSnapshot(
    sourcePropertiesPath: Path,
    additionalEmulatorArgs: MutableList<String>,
  ): String? {
    val resolvedSnapshotDir = resolveFromExecRoot(config.snapshotDirPath)
    stdout.println("Starting snapshot creation process for target dir: $resolvedSnapshotDir")

    val avdNameToLaunch = "${config.avdName}_template"
    additionalEmulatorArgs.add("-no-snapshot-load")

    stdout.println("Reading properties from $sourcePropertiesPath...")
    val props = AvdFiles.parseSourceProperties(resolveFromExecRoot(sourcePropertiesPath))
    val apiLevel = props["AndroidVersion.ApiLevel"]
    if (apiLevel.isNullOrEmpty()) {
      stderr.println("Error: Could not parse API level from source.properties.")
      return null
    }
    val abiType = props["SystemImage.Abi"]
    if (abiType.isNullOrEmpty()) {
      stderr.println("Error: Could not parse ABI type from source.properties.")
      return null
    }
    stdout.println("Found API level: $apiLevel, ABI type: $abiType")

    val hwCpuArch = if (abiType == "arm64-v8a") "arm64" else abiType

    stdout.println("Creating AVD '${config.avdName}' with API $apiLevel ($abiType)...")
    val sourcePropertiesDir = sourcePropertiesPath.parent ?: Path.of("")
    val systemImageDir = execRoot.resolve(sourcePropertiesDir)
    val avdDir = androidAvdHome.resolve("$avdNameToLaunch.avd")
    Files.createDirectories(avdDir)

    val avdIniContent =
      """
      avd.ini.encoding=UTF-8
      path=$avdDir
      path.rel=avd/$avdNameToLaunch.avd
      target=android-$apiLevel
      """
        .trimIndent() + "\n"
    Files.writeString(androidAvdHome.resolve("$avdNameToLaunch.ini"), avdIniContent)

    val configIniContent =
      """
      PlayStore.enabled=false
      abi.type=$abiType
      avd.ini.encoding=UTF-8
      hw.accelerometer=yes
      hw.audioInput=yes
      hw.battery=yes
      hw.cpu.arch=$hwCpuArch
      hw.dPad=no
      hw.device.hash2=MD5:524882cfa9f421413193056700a29392
      hw.device.manufacturer=Google
      hw.device.name=pixel
      hw.gps=yes
      hw.lcd.density=480
      hw.lcd.height=1920
      hw.lcd.width=1080
      hw.mainKeys=no
      hw.sdCard=yes
      hw.sensors.orientation=yes
      hw.sensors.proximity=yes
      hw.trackBall=no
      image.sysdir.1=$systemImageDir
      """
        .trimIndent() + "\n"
    Files.writeString(avdDir.resolve("config.ini"), configIniContent)

    return avdNameToLaunch
  }

  /**
   * Materializes a pristine, port-suffixed AVD instance (`<avdName>-<port>`) from the `<avdName>_template` snapshot so multiple emulators
   * can run concurrently from the same base snapshot without conflicting.
   *
   * Any existing instance for this port is deleted first because the emulator can still mutate the AVD directory even with
   * `-no-snapshot-save`, which can corrupt subsequent boots. Placeholder paths in `.ini` files and `snapshot.pb` are rewritten to match the
   * current execution root and isolated `HOME`.
   */
  private fun prepareLaunchFromSnapshot(additionalEmulatorArgs: MutableList<String>): String? {
    val instanceAvdName = "${config.avdName}-${config.port}"
    val instanceAvdDir = androidAvdHome.resolve("$instanceAvdName.avd")
    val instanceIniFile = androidAvdHome.resolve("$instanceAvdName.ini")

    additionalEmulatorArgs.add("-no-snapshot-save")
    if (hostOs == HostOs.LINUX) {
      // Enabled only on Linux because the emulator version on macOS build bots is too old to
      // support -force-snapshot-load.
      additionalEmulatorArgs.add("-force-snapshot-load")
    }

    val snapshotDir =
      resolveFromExecRoot(config.snapshotDirShortPath).takeIf { Files.isDirectory(it) }
        ?: resolveFromExecRoot(config.snapshotDirPath).takeIf { Files.isDirectory(it) }
    if (snapshotDir == null) {
      stderr.println("Error: Snapshot directory not found at '${config.snapshotDirShortPath}'.")
      stderr.println("Please run this script with the 'create-snapshot' command first.")
      return null
    }

    // Ensure each launch is pristine by deleting any previous instance.
    if (Files.isDirectory(instanceAvdDir) || Files.isRegularFile(instanceIniFile)) {
      stdout.println("Deleting existing AVD instance '$instanceAvdName'.")
      Files.deleteIfExists(instanceIniFile)
      AvdFiles.deleteRecursively(instanceAvdDir)
    }

    stdout.println("Creating new AVD instance '$instanceAvdName' from snapshot...")
    Files.createDirectories(androidAvdHome)

    val templateAvdName = "${config.avdName}_template"
    val sourceSnapshotAvdDir = snapshotDir.resolve("$templateAvdName.avd")
    stdout.println("Copying snapshot for '$templateAvdName' to $instanceAvdDir...")
    AvdFiles.copyDirectoryDereferencingSymlinks(sourceSnapshotAvdDir, instanceAvdDir)

    val replacements =
      linkedMapOf(
        PLACEHOLDER_EXTERNAL to "$execRoot/..",
        PLACEHOLDER_HOME to home,
        PLACEHOLDER_AVD_NAME to instanceAvdName,
      )

    stdout.println("Relocating paths in snapshot's .ini files...")
    AvdFiles.relocateIniFiles(instanceAvdDir, replacements)

    stdout.println("Relocating paths in snapshot.pb...")
    val snapshotPb = instanceAvdDir.resolve("snapshots/default_boot/snapshot.pb").toFile()
    patchProtoFile(snapshotPb, replacements)

    // Move the portable .ini file out of the .avd directory to its final destination.
    Files.move(
      instanceAvdDir.resolve("$templateAvdName.ini"),
      instanceIniFile,
      StandardCopyOption.REPLACE_EXISTING,
    )

    stdout.println("Snapshot is ready.")
    return instanceAvdName
  }

  /**
   * Stops any emulator still connected on [LauncherConfig.deviceSerial] (e.g. one that a prior `kill` failed to stop) before launching a
   * new instance.
   *
   * Otherwise, the boot-polling loop in [launchEmulator] would match the stale device's `sys.boot_completed` property instead of the new
   * emulator, causing tests to run against the leftover instance.
   */
  private fun stopStaleDeviceIfPresent(): Boolean {
    val staleState = getDeviceState()
    if (staleState.isEmpty()) {
      return true
    }

    stderr.println("Warning: ${config.deviceSerial} is already connected (state: '$staleState') before the launch.")
    val staleEmuPid = recordedEmulatorPid()
    if (staleEmuPid != null) {
      forceKillEmulator(staleEmuPid)
    }
    if (!waitForDeviceOffline(forceKillWaitTimeoutSeconds)) {
      stderr.println("Error: ${config.deviceSerial} is still connected. Not launching a new emulator on port ${config.port}.")
      return false
    }
    return true
  }

  /**
   * Starts the emulator under a detached watcher, tails its log to stdout during boot, and polls `sys.boot_completed` until the device is
   * ready or times out.
   *
   * Retries up to 3 times in [LauncherMode.CREATE_SNAPSHOT] to absorb transient cold-boot flakes, but does not retry in
   * [LauncherMode.LAUNCH] where a boot failure typically indicates a corrupted snapshot. Routing output through [emuLogFile] lets this
   * process close stdout and detach cleanly after boot without blocking callers such as Bazel.
   */
  private fun launchEmulator(avdNameToLaunch: String, additionalEmulatorArgs: List<String>): Int {
    Files.deleteIfExists(emuLogFile)
    Files.createFile(emuLogFile)

    val logTailer = LogTailer(emuLogFile, stdout, logTailPollIntervalMillis)
    logTailer.start()

    try {
      stdout.println("Attempting to launch emulator '$avdNameToLaunch' on port ${config.port} (${config.deviceSerial})...")

      val maxAttempts = if (config.mode == LauncherMode.CREATE_SNAPSHOT) 3 else 1
      var bootComplete = false
      var emuPid: Long = -1
      var emuWatcher: StartedProcess? = null

      val emulatorCommand = buildList {
        add(resolveEmulatorBinary())
        add("-avd")
        add(avdNameToLaunch)
        add("-port")
        add(config.port.toString())
        add("-delay-adb")
        add("-no-window")
        add("-gpu")
        add("swiftshader_indirect")
        add("-feature")
        add("-ModemSimulator")
        add("-feature")
        add("-MultiDisplay")
        addAll(additionalEmulatorArgs)
        addAll(config.userExtraArgs)
      }

      for (attempt in 1..maxAttempts) {
        val startNanos = processOps.nowNanos()
        Files.deleteIfExists(emuPidFile)

        val watcher = processOps.startDetachedEmulatorWatcher(emuPidFile, emuLogFile, emulatorCommand, childEnv)
        emuWatcher = watcher

        val recordedPid = waitForRecordedPid()
        if (recordedPid == null) {
          stderr.println("Error: The emulator's PID was not recorded in $emuPidFile.")
          watcher.killDescendantsAndSelf()
          return 1
        }
        emuPid = recordedPid
        stdout.println("Emulator process started with PID $emuPid (Attempt $attempt).")
        stdout.println("Waiting for ${config.deviceSerial} to boot...")

        while (processOps.isProcessAlive(emuPid)) {
          val propResult =
            runAdb(
              listOf("-s", config.deviceSerial, "shell", "getprop", "sys.boot_completed"),
              timeoutSeconds = ADB_POLL_TIMEOUT_SECONDS,
              mergeStderr = true,
            )
          val output = propResult.stdout
          val elapsed = processOps.elapsedSecondsSince(startNanos)

          if (output.contains("unauthorized")) {
            stderr.println("Error: Emulator requires ADB authorization.")
            processOps.sendSignal(emuPid, force = true)
            watcher.waitFor()
            logTailer.drain()
            return 1
          }

          if (output.startsWith("1")) {
            stdout.println("Emulator booted successfully in $elapsed seconds.")
            bootComplete = true
            break
          }

          if (elapsed > emulatorBootTimeoutSeconds) {
            stdout.println("Emulator did not boot within the $emulatorBootTimeoutSeconds second timeout.")
            break
          }
          processOps.sleepMillis(bootPollIntervalMillis)
        }

        if (bootComplete) {
          break
        }

        stdout.println("${config.deviceSerial} failed to come online. Killing PID $emuPid and retrying...")
        processOps.sendSignal(emuPid, force = true)
        watcher.waitFor()
        logTailer.drain()
      }

      if (!bootComplete) {
        stderr.println("Error: Emulator failed to boot after all retries.")
        return 1
      }

      stdout.println("${config.deviceSerial} is online and ready.")

      if (config.mode == LauncherMode.CREATE_SNAPSHOT) {
        finalizeSnapshot(avdNameToLaunch, emuPid, checkNotNull(emuWatcher), logTailer)
      } else {
        logTailer.drain()
        stdout.println("Detaching script from emulator output. The process (PID $emuPid) will continue running in the background.")
      }
      return 0
    } finally {
      logTailer.close()
    }
  }

  /**
   * Gracefully shuts down the booted emulator via `adb emu kill` so it flushes the `default_boot` snapshot to disk (falling back to a
   * forced kill on timeout), bundles the `.ini` file inside the `.avd` directory for portability, moves the AVD to the target snapshot
   * directory, and replaces host/AVD-specific paths in `.ini` files and `snapshot.pb` with relocatable placeholders.
   */
  private fun finalizeSnapshot(
    avdNameToLaunch: String,
    emuPid: Long,
    emuWatcher: StartedProcess,
    logTailer: LogTailer,
  ) {
    stdout.println("Saving snapshot...")
    runAdb(
      listOf("-s", config.deviceSerial, "emu", "kill"),
      timeoutSeconds = ADB_KILL_TIMEOUT_SECONDS,
      mergeStderr = true,
    )

    stdout.println("Waiting for emulator process to terminate gracefully...")
    val shutdownStartNanos = processOps.nowNanos()
    while (processOps.isProcessAlive(emuPid)) {
      if (processOps.elapsedSecondsSince(shutdownStartNanos) > snapshotSaveTimeoutSeconds) {
        stderr.println("Warning: Emulator did not shut down gracefully within $snapshotSaveTimeoutSeconds seconds. Forcing kill.")
        processOps.sendSignal(emuPid, force = true)
        break
      }
      processOps.sleepMillis(bootPollIntervalMillis)
    }

    emuWatcher.waitFor()
    logTailer.drain()
    stdout.println("Emulator process finished. Finalizing snapshot...")

    val avdDir = androidAvdHome.resolve("$avdNameToLaunch.avd")
    val avdIni = androidAvdHome.resolve("$avdNameToLaunch.ini")
    // Copy the .ini file into the .avd directory for portability; launch mode moves it back out.
    AvdFiles.copyFile(avdIni, avdDir.resolve("$avdNameToLaunch.ini"))

    val snapshotDir = resolveFromExecRoot(config.snapshotDirPath)
    val finalAvdDir = snapshotDir.resolve("$avdNameToLaunch.avd")
    stdout.println("Moving AVD data from $avdDir to $snapshotDir/...")
    Files.createDirectories(snapshotDir)
    AvdFiles.moveDirectory(avdDir, finalAvdDir)

    // Order matters: replace $home/external before $home.
    val replacements =
      linkedMapOf(
        "$home/external" to PLACEHOLDER_EXTERNAL,
        home to PLACEHOLDER_HOME,
        avdNameToLaunch to PLACEHOLDER_AVD_NAME,
      )

    stdout.println("Replacing absolute paths in snapshot's .ini files with placeholders...")
    AvdFiles.relocateIniFiles(finalAvdDir, replacements)

    stdout.println("Replacing absolute paths in snapshot.pb with placeholders...")
    patchProtoFile(finalAvdDir.resolve("snapshots/default_boot/snapshot.pb").toFile(), replacements)

    stdout.println("Snapshot created successfully at $finalAvdDir.")
  }

  private fun waitForRecordedPid(): Long? {
    for (i in 0 until pidPollAttempts) {
      val content = AvdFiles.readFileTextQuietly(emuPidFile).trim()
      if (content.isNotEmpty()) {
        return content.toLongOrNull()
      }
      processOps.sleepMillis(pidPollIntervalMillis)
    }
    return AvdFiles.readFileTextQuietly(emuPidFile).trim().toLongOrNull()
  }

  /**
   * Returns the PID recorded in [emuPidFile] if that process is still alive and its command line contains `-port <port>`. Checking `-port`
   * prevents a stale, recycled, or tampered PID file from causing the launcher to signal an unrelated process.
   */
  internal fun recordedEmulatorPid(): Long? {
    val pid = AvdFiles.readFileTextQuietly(emuPidFile).trim().toLongOrNull() ?: return null
    if (!processOps.isProcessAlive(pid)) {
      return null
    }
    val cmdLine = processOps.commandLineOf(pid) ?: return null
    return if (" $cmdLine ".contains(" -port ${config.port} ")) {
      pid
    } else {
      stderr.println("Warning: Ignoring PID $pid in $emuPidFile because it is not the emulator on port ${config.port}: $cmdLine")
      null
    }
  }

  private fun getDeviceState(): String {
    val result =
      runAdb(
        listOf("-s", config.deviceSerial, "get-state"),
        timeoutSeconds = ADB_POLL_TIMEOUT_SECONDS,
        mergeStderr = false,
      )
    if (result.timedOut) {
      return "unknown (timed out)"
    }
    return result.stdout.trim()
  }

  internal fun waitForDeviceOffline(timeoutSeconds: Long): Boolean {
    val startNanos = processOps.nowNanos()
    while (true) {
      val state = getDeviceState()
      if (state.isEmpty()) {
        stdout.println("Emulator ${config.deviceSerial} is offline.")
        return true
      }
      if (processOps.elapsedSecondsSince(startNanos) > timeoutSeconds) {
        return false
      }
      stdout.println("Emulator state is still '$state'. Waiting...")
      processOps.sleepMillis(bootPollIntervalMillis)
    }
  }

  internal fun printKillDiagnostics(pid: Long?) {
    stdout.println("--- Diagnostics for ${config.deviceSerial} (emulator PID: ${pid ?: "unknown"}) ---")
    if (pid != null) {
      stdout.println("Emulator process and its child processes:")
      val pids = (listOf(pid) + processOps.descendantPids(pid)).distinct().joinToString(",")
      val psResult =
        processOps.runCommand(
          listOf("ps", "-o", "pid,ppid,stat,etime,args", "-p", pids),
          childEnv,
          timeoutSeconds = 10,
          mergeStderr = true,
        )
      if (psResult.stdout.isNotEmpty()) {
        stdout.print(psResult.stdout)
      }
    }
    val currentUser =
      runAdb(
          listOf("-s", config.deviceSerial, "shell", "am", "get-current-user"),
          timeoutSeconds = 10,
          mergeStderr = true,
        )
        .stdout
        .trimEnd()
    val users =
      runAdb(
          listOf("-s", config.deviceSerial, "shell", "pm", "list", "users"),
          timeoutSeconds = 10,
          mergeStderr = true,
        )
        .stdout
        .trimEnd()
    val bootCompleted =
      runAdb(
          listOf("-s", config.deviceSerial, "shell", "getprop", "sys.boot_completed"),
          timeoutSeconds = 10,
          mergeStderr = true,
        )
        .stdout
        .trimEnd()
    stdout.println("Current user: $currentUser")
    stdout.println("Users: $users")
    stdout.println("sys.boot_completed: $bootCompleted")
    saveEmulatorLogs()
    stdout.println("--- End of diagnostics ---")
  }

  /**
   * Copies the emulator log and any crash report database out of the ephemeral `HOME` directory into `TEST_UNDECLARED_OUTPUTS_DIR` and
   * prints the tail of the log. Idempotent so repeated diagnostic paths during a `kill` do not duplicate outputs.
   */
  internal fun saveEmulatorLogs() {
    if (emulatorLogsSaved) {
      return
    }
    emulatorLogsSaved = true

    saveToTestOutputs(emuLogFile, "emulator-log-${config.port}")?.let { saved ->
      stdout.println("The full emulator log is saved as $saved in the test outputs.")
    }

    val logSummary = AvdFiles.scanEmulatorLog(emuLogFile, CRASH_DB_REGEX, tailLineCount = 100)
    val crashDb = logSummary.crashDbPath
    if (crashDb != null) {
      saveToTestOutputs(crashDb, "emulator-crash-db-${config.port}")?.let { saved ->
        stdout.println("The emulator crash reports in $crashDb are saved as $saved in the test outputs.")
      }
    }

    if (logSummary.exists) {
      stdout.println("--- Last 100 lines of the emulator log ---")
      logSummary.tailLines.forEach(stdout::println)
      stdout.println("--- End of the emulator log ---")
    }
  }

  internal fun saveToTestOutputs(source: Path, prefix: String): String? {
    val outputsDirStr = env["TEST_UNDECLARED_OUTPUTS_DIR"] ?: return null
    if (outputsDirStr.isEmpty()) {
      return null
    }
    val outputsDir = Path.of(outputsDirStr)
    if (!Files.isDirectory(outputsDir)) {
      return null
    }

    return try {
      when {
        Files.isDirectory(source) -> {
          val dest = Files.createTempDirectory(outputsDir, "$prefix-")
          AvdFiles.copyDirectoryDereferencingSymlinks(source, dest)
          dest.fileName.toString()
        }
        Files.isRegularFile(source) -> {
          val dest = Files.createTempFile(outputsDir, "$prefix-", "")
          AvdFiles.copyFile(source, dest)
          dest.fileName.toString()
        }
        else -> null
      }
    } catch (_: IOException) {
      null
    }
  }

  internal fun forceKillEmulator(pid: Long) {
    // Collect descendants before sending signals so reparented children are still tracked.
    val pids = (listOf(pid) + processOps.descendantPids(pid)).distinct()
    stdout.println("Sending SIGTERM to emulator processes: ${pids.joinToString(" ")}")
    pids.forEach { processOps.sendSignal(it, force = false) }

    val startNanos = processOps.nowNanos()
    while (pids.any(processOps::isProcessAlive)) {
      if (processOps.elapsedSecondsSince(startNanos) >= forceKillGracePeriodSeconds) {
        stdout.println("Emulator processes are still running. Sending SIGKILL to: ${pids.joinToString(" ")}")
        pids.forEach { processOps.sendSignal(it, force = true) }
        break
      }
      processOps.sleepMillis(bootPollIntervalMillis)
    }
  }

  private fun runAdb(
    args: List<String>,
    timeoutSeconds: Long? = null,
    mergeStderr: Boolean = false,
  ): CommandResult = processOps.runCommand(listOf(adbPath) + args, childEnv, timeoutSeconds, mergeStderr)

  companion object {
    const val PLACEHOLDER_EXTERNAL = "__PLACEHOLDER_EXTERNAL__"
    const val PLACEHOLDER_HOME = "__PLACEHOLDER_HOME__"
    const val PLACEHOLDER_AVD_NAME = "__PLACEHOLDER_AVD_NAME__"

    private const val DEFAULT_EMULATOR_BOOT_TIMEOUT_SECONDS = 200L
    private const val DEFAULT_KILL_WAIT_TIMEOUT_SECONDS = 60L
    private const val DEFAULT_SNAPSHOT_SAVE_TIMEOUT_SECONDS = 120L
    private const val DEFAULT_FORCE_KILL_GRACE_PERIOD_SECONDS = 10L
    private const val DEFAULT_FORCE_KILL_WAIT_TIMEOUT_SECONDS = 30L
    private const val ADB_POLL_TIMEOUT_SECONDS = 10L
    private const val ADB_KILL_TIMEOUT_SECONDS = 30L
    private const val DEFAULT_PID_POLL_ATTEMPTS = 100
    private const val DEFAULT_PID_POLL_INTERVAL_MILLIS = 100L
    private const val DEFAULT_POLL_INTERVAL_MILLIS = 1000L
    private const val DEFAULT_LOG_TAIL_POLL_INTERVAL_MILLIS = 100L

    private val CRASH_DB_REGEX = Regex("Storing crashdata in: (.*), detection is enabled")
  }
}
