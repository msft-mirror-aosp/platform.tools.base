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

import java.nio.file.Path

enum class LauncherMode {
  LAUNCH,
  CREATE_SNAPSHOT,
  KILL,
}

enum class HostOs(val sdkDirName: String) {
  LINUX("linux"),
  DARWIN("darwin");

  companion object {
    fun detect(osName: String = System.getProperty("os.name", "")): HostOs? {
      val normalized = osName.lowercase()
      return when {
        normalized.contains("mac") || normalized.contains("darwin") -> DARWIN
        normalized.contains("linux") -> LINUX
        else -> null
      }
    }
  }
}

data class LauncherConfig(
  val avdName: String,
  val emulatorPath: Path,
  val emulatorShortPath: Path?,
  val sourcePropertiesPath: Path,
  val sourcePropertiesShortPath: Path,
  val snapshotDirPath: Path,
  val snapshotDirShortPath: Path,
  val mode: LauncherMode,
  val port: Int,
  val userExtraArgs: List<String>,
) {
  val deviceSerial: String
    get() = "emulator-$port"
}

class ArgumentException(message: String, val showUsage: Boolean = false) : IllegalArgumentException(message)

object LauncherArgParser {

  const val USAGE: String =
    "Usage: <launcher> <port> [extra_args...] (to launch)\n" +
      "   or: <launcher> create-snapshot <port> (to create a snapshot)\n" +
      "   or: <launcher> kill <port>            (to kill an emulator)"

  fun parse(args: Array<String>): LauncherConfig {
    val separatorIndex = args.indexOf("--")
    if (separatorIndex == -1) {
      throw ArgumentException("Missing '--' separator between launcher flags and user arguments.")
    }

    val flags = mutableMapOf<String, String>()
    for (i in 0 until separatorIndex) {
      val arg = args[i]
      if (!arg.startsWith("--") || !arg.contains("=")) {
        throw ArgumentException("Invalid launcher flag: '$arg'")
      }
      val eq = arg.indexOf('=')
      val key = arg.substring(2, eq)
      val value = arg.substring(eq + 1)
      flags[key] = value
    }

    fun requireFlag(name: String): String =
      flags[name]?.takeIf { it.isNotEmpty() } ?: throw ArgumentException("Missing required flag '--$name'.")

    val userArgs = args.slice((separatorIndex + 1) until args.size)
    if (userArgs.isEmpty()) {
      throw ArgumentException("", showUsage = true)
    }

    val mode: LauncherMode
    val portToken: String
    val extraArgs: List<String>

    when (userArgs[0]) {
      "create-snapshot",
      "kill" -> {
        if (userArgs.size < 2) {
          throw ArgumentException("Error: Missing port for mode '${userArgs[0]}'.")
        }
        mode = if (userArgs[0] == "create-snapshot") LauncherMode.CREATE_SNAPSHOT else LauncherMode.KILL
        portToken = userArgs[1]
        extraArgs = userArgs.drop(2)
      }
      else -> {
        mode = LauncherMode.LAUNCH
        portToken = userArgs[0]
        extraArgs = userArgs.drop(1)
      }
    }

    if (!PORT_REGEX.matches(portToken)) {
      throw ArgumentException("Error: Invalid or missing port number '$portToken'.")
    }
    val port = portToken.toIntOrNull() ?: throw ArgumentException("Error: Invalid or missing port number '$portToken'.")

    return LauncherConfig(
      avdName = requireFlag("avd-name"),
      emulatorPath = Path.of(requireFlag("emulator-path")),
      emulatorShortPath = flags["emulator-short-path"]?.takeIf { it.isNotEmpty() }?.let(Path::of),
      sourcePropertiesPath = Path.of(requireFlag("source-properties-path")),
      sourcePropertiesShortPath = Path.of(requireFlag("source-properties-short-path")),
      snapshotDirPath = Path.of(requireFlag("snapshot-dir-path")),
      snapshotDirShortPath = Path.of(requireFlag("snapshot-dir-short-path")),
      mode = mode,
      port = port,
      userExtraArgs = extraArgs,
    )
  }

  private val PORT_REGEX = Regex("^[0-9]+$")
}
