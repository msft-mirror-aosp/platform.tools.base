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

package com.android.tools.androidtest.testengine.collector

import com.android.tools.androidtest.testengine.adb.AdbController
import com.android.tools.androidtest.testengine.adb.DeviceApiLevelProvider
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger

/** A collector that retrieves test coverage data files (.ec) from a device to a host machine. */
class AndroidTestCoverageCollector(
  private val adbController: AdbController,
  private val deviceSerial: String,
  private val coverageDirOnHost: File?,
  private val coverageFileOnDevice: String?,
  private val coverageDirOnDevice: String?,
  private val useTestStorageService: Boolean,
  private val additionalTestOutputCollector: AndroidAdditionalTestOutputCollector,
  private val runAsPackageName: String? = null,
  private val agentFilesystemInfo: CoverageAgentFilesystemInfo = CoverageAgentFilesystemInfo(),
  private val logger: Logger = Logger.getLogger(AndroidTestCoverageCollector::class.java.name),
  private val deviceApiLevelProvider: DeviceApiLevelProvider? = null,
) {

  private var effectiveUseTestStorageService: Boolean = false
  @Volatile private var runAsPackageNotDebuggable: Boolean = false

  /** Prepares directories on host and device before test execution. */
  fun prepare() {
    logger.info("Preparing code coverage collector. hostDir=$coverageDirOnHost, singleFile=$coverageFileOnDevice, dir=$coverageDirOnDevice")
    runAsPackageNotDebuggable = false

    val isTestServiceInstalled = isTestServiceInstalled()
    if (useTestStorageService && !isTestServiceInstalled) {
      logger.warning("useTestStorageService is requested but TestStorageService is not installed on device.")
    }

    effectiveUseTestStorageService = useTestStorageService && isTestServiceInstalled
    if (effectiveUseTestStorageService) {
      val apiLevel = getApiLevel()
      if (apiLevel >= 30) {
        // Grant MANAGE_EXTERNAL_STORAGE permission to androidx.test.services so that it
        // can write test artifacts in external storage.
        adbController.runAdbShellCommand(
          deviceSerial,
          listOf("appops", "set", "androidx.test.services", "MANAGE_EXTERNAL_STORAGE", "allow"),
        )
      }
    }

    coverageDirOnHost?.let { createEmptyDirectoryOnHost(it) }
    cleanPreviousCodeCoverageOnDevice()
  }

  /** Creates an empty directory. If a directory exists at the given path, it removes all contents in the directory. */
  private fun createEmptyDirectoryOnHost(directory: File) {
    val p = directory.toPath().toAbsolutePath()
    // Defense-in-depth: Ensure the path is lexically normalized to prevent
    // directory traversal via deleteRecursively() (b/509645146).
    require(p == p.normalize()) { "Refusing deleteRecursively() on un-normalised path: $p" }
    if (directory.exists()) {
      directory.deleteRecursively()
    }
    directory.mkdirs()
  }

  /** Removes code coverages data on device from previous runs if exists. */
  private fun cleanPreviousCodeCoverageOnDevice() {
    val storageDir = AndroidAdditionalTestOutputCollector.TEST_STORAGE_SERVICE_INTERNAL_OUTPUT_DIR.removeSuffix("/")

    val dataDir = agentFilesystemInfo.dataDirectoryOnDevice
    if (dataDir != null) {
      runShellCommandWithRunAs(listOf("rm", "-rf", dataDir))
      runShellCommandWithRunAs(listOf("mkdir", "-p", dataDir))
      return
    }

    if (!coverageFileOnDevice.isNullOrBlank()) {
      val devicePath =
        if (effectiveUseTestStorageService) {
          "$storageDir/${coverageFileOnDevice.removePrefix("/")}"
        } else {
          coverageFileOnDevice
        }
      runShellCommandWithRunAs(listOf("rm", "-f", devicePath))
    } else if (!coverageDirOnDevice.isNullOrBlank()) {
      val devicePath =
        if (effectiveUseTestStorageService) {
          "$storageDir/${coverageDirOnDevice.removePrefix("/")}"
        } else {
          coverageDirOnDevice
        }
      runShellCommandWithRunAs(listOf("rm", "-rf", devicePath))
      runShellCommandWithRunAs(listOf("mkdir", "-p", devicePath))
    }
  }

  private fun runShellCommandWithRunAs(commands: List<String>): AdbController.CommandResult {
    val lastArg = commands.lastOrNull()
    if (!runAsPackageName.isNullOrBlank() && lastArg != null && lastArg.startsWith("/data/")) {
      if (runAsPackageNotDebuggable) return AdbController.CommandResult(1, "", "")
      val result = adbController.runAdbShellCommand(deviceSerial, listOf("run-as", runAsPackageName) + commands)
      if (isNotDebuggableOutput(result)) markPackageNotDebuggable(runAsPackageName)
      return result
    }
    return adbController.runAdbShellCommand(deviceSerial, commands)
  }

  private fun markPackageNotDebuggable(packageName: String) {
    if (!runAsPackageNotDebuggable) {
      runAsPackageNotDebuggable = true
      logger.warning(nonDebuggableCoverageWarning(packageName))
    }
  }

  /** Collects code coverage data from the device after test execution. */
  fun collect() {
    logger.info("Collecting code coverage data.")
    try {
      if (coverageDirOnHost == null) return
      val storageDir = AndroidAdditionalTestOutputCollector.TEST_STORAGE_SERVICE_INTERNAL_OUTPUT_DIR.removeSuffix("/")

      // On-the-fly coverage artifacts from the agent.
      val agentDataDir = agentFilesystemInfo.dataDirectoryOnDevice
      if (agentDataDir != null) {
        if (runAsPackageNotDebuggable && agentDataDir.startsWith("/data/")) return
        logger.info("Pulling coverage artifacts from: $agentDataDir")
        additionalTestOutputCollector.pullDirectory(agentDataDir, coverageDirOnHost, ".pb")
        return
      }

      if (!coverageFileOnDevice.isNullOrBlank()) {
        val devicePath =
          if (effectiveUseTestStorageService) {
            "$storageDir/${coverageFileOnDevice.removePrefix("/")}"
          } else {
            coverageFileOnDevice
          }
        if (runAsPackageNotDebuggable && devicePath.startsWith("/data/")) return
        val hostFile = File(coverageDirOnHost, File(devicePath).name)
        logger.info("Pulling coverage file: $devicePath to ${hostFile.absolutePath}")
        additionalTestOutputCollector.pullFile(devicePath, hostFile)
        validateOrDeleteJacocoExecFile(hostFile)
      } else if (!coverageDirOnDevice.isNullOrBlank()) {
        val devicePath =
          if (effectiveUseTestStorageService) {
            "$storageDir/${coverageDirOnDevice.removePrefix("/")}"
          } else {
            coverageDirOnDevice
          }
        if (runAsPackageNotDebuggable && devicePath.startsWith("/data/")) return
        logger.info("Pulling coverage directory: $devicePath to ${coverageDirOnHost.absolutePath}")
        additionalTestOutputCollector.pullDirectory(devicePath, coverageDirOnHost, ".ec")
        coverageDirOnHost.listFiles { file -> file.isFile && file.extension == "ec" }?.forEach(::validateOrDeleteJacocoExecFile)
      }
    } catch (e: Exception) {
      logger.log(Level.WARNING, "Failed to retrieve code coverage data from device.", e)
    } finally {
      removeClassList()
    }
  }

  /** Removes the class list, which is only for this run, from the agent's data directory. */
  private fun removeClassList() {
    val agentDataDir = agentFilesystemInfo.dataDirectoryOnDevice ?: return
    try {
      runShellCommandWithRunAs(listOf("rm", "-f", "$agentDataDir/${CoverageClassListInstaller.FILE_NAME}"))
    } catch (e: Exception) {
      logger.log(Level.WARNING, "Failed to remove the coverage class list from device.", e)
    }
  }

  private fun validateOrDeleteJacocoExecFile(file: File) {
    if (!file.exists() || isValidJacocoExecFile(file)) return
    val snippet = runCatching { file.inputStream().use { String(it.readNBytes(256), Charsets.UTF_8) } }.getOrDefault("")
    if (snippet.contains("not debuggable", ignoreCase = true) && !runAsPackageName.isNullOrBlank()) {
      markPackageNotDebuggable(runAsPackageName)
    } else {
      logger.warning("Deleting invalid JaCoCo coverage file: ${file.absolutePath}")
    }
    file.delete()
  }

  private fun isTestServiceInstalled(): Boolean {
    return adbController
      .runAdbShellCommand(deviceSerial, listOf("pm", "list", "packages", "androidx.test.services"))
      .output
      .contains("package:androidx.test.services")
  }

  private fun getApiLevel(): Int {
    return deviceApiLevelProvider?.deviceApiLevel
      ?: adbController.runAdbShellCommand(deviceSerial, listOf("getprop", "ro.build.version.sdk")).output.trim().toIntOrNull()
      ?: 0
  }

  companion object {
    // JaCoCo ExecutionDataWriter header: 1-byte BLOCK_HEADER (0x01), 2-byte MAGIC_NUMBER (0xC0C0), 2-byte FORMAT_VERSION.
    private const val JACOCO_HEADER_SIZE = 5L
    private const val JACOCO_BLOCK_HEADER: Byte = 0x01
    private const val JACOCO_MAGIC_BYTE: Byte = 0xC0.toByte()

    internal fun isValidJacocoExecFile(file: File): Boolean {
      if (!file.isFile || file.length() < JACOCO_HEADER_SIZE) return false
      return runCatching {
          file.inputStream().use { input ->
            val header = ByteArray(3)
            input.readNBytes(header, 0, header.size) == header.size &&
              header[0] == JACOCO_BLOCK_HEADER &&
              header[1] == JACOCO_MAGIC_BYTE &&
              header[2] == JACOCO_MAGIC_BYTE
          }
        }
        .getOrDefault(false)
    }
  }
}

internal fun isNotDebuggableOutput(result: AdbController.CommandResult): Boolean =
  result.output.contains("not debuggable", ignoreCase = true) || result.errorOutput.contains("not debuggable", ignoreCase = true)

// Keep prefix in sync with NON_DEBUGGABLE_COVERAGE_WARNING_PREFIX in
// com.android.build.gradle.internal.coverage.TestSuiteCoverageWorkAction.kt.
internal fun nonDebuggableCoverageWarning(packageName: String): String =
  "Cannot collect code coverage because tested package '$packageName' is not debuggable."
