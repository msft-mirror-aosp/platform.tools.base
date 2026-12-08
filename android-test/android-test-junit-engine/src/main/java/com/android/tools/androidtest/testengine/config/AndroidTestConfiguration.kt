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

package com.android.tools.androidtest.testengine.config

import com.android.tools.androidtest.testengine.collector.CoverageClassListInstaller
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.AAPT2_PATH
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.ADB_PATH
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.ANDROID_TEST_EXECUTION_MODE
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.ANIMATIONS_DISABLED
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.APK_INSTALL_OPTIONS
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.DEVICE_SERIALS
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.INSTALL_TIMEOUT_MS
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.INSTRUMENTATION_ARGS
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.INSTRUMENTATION_RUNNER_CLASS
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.INSTRUMENTATION_TARGET_PACKAGE_ID
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.INSTRUMENT_IN_PCC
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.PARALLEL_TEST_RESULT_REPORTING
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.RESULTS_DIR
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.TESTED_APKS
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.TESTED_APPLICATION_ID
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.TEST_APKS
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.TEST_PACKAGE_ID
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.TEST_UTIL_APKS
import com.android.tools.androidtest.testengine.config.AndroidTestConfigurationKeys.UNINSTALL_AFTER_TESTS
import java.io.File
import org.junit.platform.engine.ExecutionRequest

/** Configuration for Android test engine extracted from [ExecutionRequest]. */
class AndroidTestConfiguration(request: ExecutionRequest) {
  private val config = request.configurationParameters

  /**
   * Resolves configuration property value.
   *
   * @param fallback If false, does not fall back to base key if device-specific key is not found.
   */
  private fun get(key: String, agpTestInput: AgpTestSuiteInput? = null, deviceSerial: String? = null, fallback: Boolean = true): String? {
    if (key.isNotEmpty()) {
      if (deviceSerial != null) {
        val deviceSpecificKey = "$key[$deviceSerial]"
        val value =
          config.get(deviceSpecificKey).orElse(null) ?: System.getProperty(deviceSpecificKey) ?: AgpTestSuiteInput.get(deviceSpecificKey)
        if (value != null) {
          return value
        }

        if (agpTestInput != null) {
          val agpDeviceSpecificKey = "${agpTestInput.key}[$deviceSerial]"
          val agpValue = AgpTestSuiteInput.get(agpDeviceSpecificKey)
          if (agpValue != null) {
            return agpValue
          }
        }

        // If we only want device-specific overrides, do not fall back to the base key.
        if (!fallback) {
          return null
        }
      }
      val valueFromKey = config.get(key).orElse(null) ?: System.getProperty(key) ?: AgpTestSuiteInput.get(key)
      if (valueFromKey != null) {
        return valueFromKey
      }
    }
    return agpTestInput?.get()
  }

  val adb: File =
    get(ADB_PATH, AgpTestSuiteInput.ADB_EXECUTABLE)?.let { File(it) } ?: throw RuntimeException("$ADB_PATH configuration is required")
  val aapt2: File =
    get(AAPT2_PATH, AgpTestSuiteInput.AAPT2_EXECUTABLE)?.let { File(it) } ?: throw RuntimeException("$AAPT2_PATH configuration is required")
  val deviceSerials: List<String> =
    get(DEVICE_SERIALS, AgpTestSuiteInput.SERIAL_IDS)?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
      ?: throw RuntimeException("$DEVICE_SERIALS configuration is required")
  val installTimeoutMs: Long = get(INSTALL_TIMEOUT_MS)?.toLong() ?: 0L

  val testedApks: List<File> by lazy { getTestedApks() }
  val testApks: List<File> by lazy { getTestApks() }
  val testUtilApks: List<File> by lazy { getTestUtilApks() }
  val apkInstallOptions: List<String> = get(APK_INSTALL_OPTIONS)?.split(",")?.map { opt -> opt.trim() } ?: listOf()
  val uninstallApksAfterTests: Boolean = get(UNINSTALL_AFTER_TESTS)?.toBoolean() ?: true
  val executionMode: String? = get(ANDROID_TEST_EXECUTION_MODE, AgpTestSuiteInput.ANDROID_TEST_EXECUTION_MODE)
  val animationsDisabled: Boolean = get(ANIMATIONS_DISABLED, AgpTestSuiteInput.ANIMATIONS_DISABLED)?.toBoolean() ?: false
  val instrumentInPcc: Boolean = get(INSTRUMENT_IN_PCC)?.toBoolean() ?: false
  val parallelTestResultReporting: Boolean = get(PARALLEL_TEST_RESULT_REPORTING)?.toBoolean() ?: false

  val instrumentationRunnerClass: String =
    get(INSTRUMENTATION_RUNNER_CLASS) ?: throw RuntimeException("$INSTRUMENTATION_RUNNER_CLASS configuration is required")
  val testPackageId: String = get(TEST_PACKAGE_ID) ?: throw RuntimeException("$TEST_PACKAGE_ID configuration is required")
  val instrumentationTargetPackageId: String =
    get(INSTRUMENTATION_TARGET_PACKAGE_ID) ?: throw RuntimeException("$INSTRUMENTATION_TARGET_PACKAGE_ID configuration is required")
  val testedApplicationId: String = get(TESTED_APPLICATION_ID, AgpTestSuiteInput.TESTED_APPLICATION_ID) ?: instrumentationTargetPackageId

  val instrumentationArgs: Map<String, String> = parseInstrumentationArgs(get(INSTRUMENTATION_ARGS))

  /**
   * Parses comma-separated `key=value` instrumentation arguments, unescaping `\\`, `\,`, and `\=`. Unescaped comma-separated segments
   * without `=` (for unescaped input supplied directly, not by AGP) are appended to the preceding argument's value.
   *
   * Keep in sync with `formatInstrumentationArgs` in `com.android.build.gradle.internal.testing.InstrumentationArgs.kt`.
   */
  private fun parseInstrumentationArgs(rawArgs: String?): Map<String, String> {
    if (rawArgs.isNullOrBlank()) return emptyMap()
    val result = LinkedHashMap<String, String>()
    var lastKey: String? = null
    for (segment in splitUnescaped(rawArgs, ',')) {
      val eqIndex = findFirstUnescaped(segment, '=')
      if (eqIndex != -1) {
        val key = unescapeInstrumentationArg(segment.substring(0, eqIndex).trim())
        val value = unescapeInstrumentationArg(segment.substring(eqIndex + 1).trim())
        if (key.isNotEmpty()) {
          result[key] = value
          lastKey = key
        }
      } else if (lastKey != null) {
        val continuation = unescapeInstrumentationArg(segment.trim())
        if (continuation.isNotEmpty()) {
          result[lastKey] = "${result.getValue(lastKey)},$continuation"
        }
      }
    }
    return result
  }

  private fun splitUnescaped(input: String, delimiter: Char): List<String> {
    val parts = mutableListOf<String>()
    val current = StringBuilder()
    var i = 0
    while (i < input.length) {
      val c = input[i]
      if (c == '\\' && i + 1 < input.length) {
        current.append(c).append(input[i + 1])
        i += 2
      } else if (c == delimiter) {
        parts.add(current.toString())
        current.setLength(0)
        i++
      } else {
        current.append(c)
        i++
      }
    }
    parts.add(current.toString())
    return parts
  }

  private fun findFirstUnescaped(input: String, target: Char): Int {
    var i = 0
    while (i < input.length) {
      val c = input[i]
      if (c == '\\' && i + 1 < input.length) {
        i += 2
      } else if (c == target) {
        return i
      } else {
        i++
      }
    }
    return -1
  }

  private fun unescapeInstrumentationArg(input: String): String {
    val result = StringBuilder(input.length)
    var i = 0
    while (i < input.length) {
      val c = input[i]
      if (c == '\\' && i + 1 < input.length) {
        val next = input[i + 1]
        if (next == ',' || next == '=' || next == '\\') {
          result.append(next)
          i += 2
          continue
        }
      }
      result.append(c)
      i++
    }
    return result.toString()
  }

  // We use fallback = false to distinguish between an explicit device-specific directory
  // and falling back to the base directory. This allows the engine to append the device ID
  // when no specific override is provided.
  fun getResultsDir(deviceSerial: String? = null): File? =
    get(RESULTS_DIR, AgpTestSuiteInput.RESULTS_DIR, deviceSerial, fallback = false)?.let { File(it) }

  fun getAdditionalTestOutputDirOnHost(deviceSerial: String? = null): File? =
    get(AndroidTestConfigurationKeys.ADDITIONAL_TEST_OUTPUT_DIR_ON_HOST, deviceSerial = deviceSerial, fallback = false)?.let { File(it) }

  fun getDeviceId(deviceSerial: String? = null): String? = get(AndroidTestConfigurationKeys.DEVICE_ID, deviceSerial = deviceSerial)

  fun getNumShards(deviceSerial: String? = null): Int? =
    get(AndroidTestConfigurationKeys.NUM_SHARDS, deviceSerial = deviceSerial)?.toIntOrNull()

  fun getShardIndex(deviceSerial: String? = null): Int? =
    get(AndroidTestConfigurationKeys.SHARD_INDEX, deviceSerial = deviceSerial)?.toIntOrNull()

  val additionalTestOutputDirOnDevice: String? = get(AndroidTestConfigurationKeys.ADDITIONAL_TEST_OUTPUT_DIR_ON_DEVICE)
  val useTestStorageService: Boolean = get(AndroidTestConfigurationKeys.USE_TEST_STORAGE_SERVICE)?.toBoolean() ?: false

  fun isEmulatorControlEnabled(deviceSerial: String? = null): Boolean {
    val value = get(AndroidTestConfigurationKeys.EMULATOR_CONTROL_ENABLED, deviceSerial = deviceSerial)
    return value?.toBoolean() ?: false
  }

  val isTestCoverageEnabled: Boolean = get(AndroidTestConfigurationKeys.IS_TEST_COVERAGE_ENABLED)?.toBoolean() ?: false
  val coverageType: CoverageType =
    get(AndroidTestConfigurationKeys.COVERAGE_TYPE, AgpTestSuiteInput.COVERAGE_TYPE)?.let {
      try {
        CoverageType.valueOf(it.uppercase())
      } catch (e: Exception) {
        CoverageType.NONE
      }
    } ?: CoverageType.NONE
  val forceAotCompilation: Boolean = get(AndroidTestConfigurationKeys.FORCE_AOT_COMPILATION)?.toBoolean() ?: false

  /** Supported types of code coverage. */
  enum class CoverageType {
    NONE,
    ON_THE_FLY,
  }

  /**
   * Returns the coverage directory that is configured for the device [deviceSerial], or else for all devices. A device pulls its coverage
   * data into a subdirectory of it, see [AndroidTestConfigurationKeys.COVERAGE_DIR_ON_HOST].
   */
  fun getCoverageDirOnHost(deviceSerial: String? = null): File? =
    get(AndroidTestConfigurationKeys.COVERAGE_DIR_ON_HOST, AgpTestSuiteInput.COVERAGE_DIR, deviceSerial)?.let { File(it) }

  val coverageFileOnDevice: String? = get(AndroidTestConfigurationKeys.COVERAGE_FILE_ON_DEVICE)
  val coverageDirOnDevice: String? = get(AndroidTestConfigurationKeys.COVERAGE_DIR_ON_DEVICE)

  /**
   * The file that lists the classes for the on-device coverage agent to instrument, if AGP passed one in the
   * [CoverageClassListInstaller.INSTRUMENTATION_ARG] instrumentation argument, as it passes the agent's package prefix.
   */
  val coverageClassList: File? =
    instrumentationArgs[CoverageClassListInstaller.INSTRUMENTATION_ARG]?.takeIf { it.isNotBlank() }?.let { File(it) }

  fun getTestedApks(deviceSerial: String? = null): List<File> = resolveApks(get(TESTED_APKS, AgpTestSuiteInput.TESTED_APKS, deviceSerial))

  fun getTestApks(deviceSerial: String? = null): List<File> = resolveApks(get(TEST_APKS, AgpTestSuiteInput.TEST_APKS, deviceSerial))

  fun getTestUtilApks(deviceSerial: String? = null): List<File> =
    resolveApks(get(TEST_UTIL_APKS, AgpTestSuiteInput.TEST_UTIL_APKS, deviceSerial))

  private fun resolveApks(value: String?): List<File> {
    return value
      ?.split(',')
      ?.map { it.trim() }
      ?.filter { it.isNotEmpty() }
      ?.flatMap { path ->
        val file = File(path)
        if (file.isDirectory) {
          file.listFiles { f -> f.extension == "apk" }?.toList() ?: listOf()
        } else {
          listOf(file)
        }
      } ?: listOf()
  }
}
