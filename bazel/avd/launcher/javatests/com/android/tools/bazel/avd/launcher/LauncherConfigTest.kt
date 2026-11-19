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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LauncherConfigTest {

  private val baseFlags =
    arrayOf(
      "--avd-name=test_avd",
      "--emulator-path=prebuilts/studio/sdk/linux/emulator/emulator",
      "--source-properties-path=external/sysimg/source.properties",
      "--source-properties-short-path=../sysimg/source.properties",
      "--snapshot-dir-path=bazel-out/test_avd_snapshot",
      "--snapshot-dir-short-path=tools/base/bazel/avd/test_avd_snapshot",
    )

  @Test
  fun `HostOs detect identifies Linux, macOS, and unsupported OSes`() {
    assertEquals(HostOs.LINUX, HostOs.detect("Linux"))
    assertEquals("linux", HostOs.LINUX.sdkDirName)

    assertEquals(HostOs.DARWIN, HostOs.detect("Mac OS X"))
    assertEquals(HostOs.DARWIN, HostOs.detect("Darwin"))
    assertEquals("darwin", HostOs.DARWIN.sdkDirName)

    assertNull(HostOs.detect("Windows 11"))
    assertNull(HostOs.detect(""))
  }

  @Test
  fun `parse launch args with extra emulator flags and optional emulator short path`() {
    val config =
      LauncherArgParser.parse(
        baseFlags +
          arrayOf(
            "--emulator-short-path=prebuilts/studio/sdk/linux/emulator/emulator",
            "--",
            "5554",
            "-no-audio",
            "--custom=1",
          )
      )

    assertEquals(LauncherMode.LAUNCH, config.mode)
    assertEquals(5554, config.port)
    assertEquals("emulator-5554", config.deviceSerial)
    assertEquals(listOf("-no-audio", "--custom=1"), config.userExtraArgs)
    assertEquals("test_avd", config.avdName)
    assertEquals(
      Path.of("prebuilts/studio/sdk/linux/emulator/emulator"),
      config.emulatorShortPath,
    )
  }

  @Test
  fun `parse leaves emulatorShortPath null when omitted or empty`() {
    val omitted = LauncherArgParser.parse(baseFlags + arrayOf("--", "5554"))
    assertNull(omitted.emulatorShortPath)

    val empty = LauncherArgParser.parse(baseFlags + arrayOf("--emulator-short-path=", "--", "5554"))
    assertNull(empty.emulatorShortPath)
  }

  @Test
  fun `parse create-snapshot and kill modes with extra args`() {
    val createCfg = LauncherArgParser.parse(baseFlags + arrayOf("--", "create-snapshot", "5556", "-wipe-data"))
    assertEquals(LauncherMode.CREATE_SNAPSHOT, createCfg.mode)
    assertEquals(5556, createCfg.port)
    assertEquals(listOf("-wipe-data"), createCfg.userExtraArgs)

    val killCfg = LauncherArgParser.parse(baseFlags + arrayOf("--", "kill", "5558"))
    assertEquals(LauncherMode.KILL, killCfg.mode)
    assertEquals(5558, killCfg.port)
    assertEquals(emptyList<String>(), killCfg.userExtraArgs)
  }

  @Test
  fun `parse rejects missing separator`() {
    try {
      LauncherArgParser.parse(baseFlags + arrayOf("5554"))
      fail("Expected ArgumentException")
    } catch (e: ArgumentException) {
      assertFalse(e.showUsage)
      assertTrue(e.message!!.contains("'--'"))
    }
  }

  @Test
  fun `parse rejects malformed launcher flags`() {
    try {
      LauncherArgParser.parse(arrayOf("bad-flag", "--", "5554"))
      fail("Expected ArgumentException")
    } catch (e: ArgumentException) {
      assertTrue(e.message!!.contains("Invalid launcher flag"))
    }

    try {
      LauncherArgParser.parse(arrayOf("--no-equals", "--", "5554"))
      fail("Expected ArgumentException")
    } catch (e: ArgumentException) {
      assertTrue(e.message!!.contains("Invalid launcher flag"))
    }
  }

  @Test
  fun `parse rejects missing required launcher flag`() {
    val missingAvdName = baseFlags.filterNot { it.startsWith("--avd-name=") }.toTypedArray()
    try {
      LauncherArgParser.parse(missingAvdName + arrayOf("--", "5554"))
      fail("Expected ArgumentException")
    } catch (e: ArgumentException) {
      assertTrue(e.message!!.contains("--avd-name"))
    }
  }

  @Test
  fun `parse requests usage when user args are empty`() {
    try {
      LauncherArgParser.parse(baseFlags + arrayOf("--"))
      fail("Expected ArgumentException")
    } catch (e: ArgumentException) {
      assertTrue(e.showUsage)
    }
  }

  @Test
  fun `parse rejects missing port for create-snapshot and kill`() {
    for (mode in listOf("create-snapshot", "kill")) {
      try {
        LauncherArgParser.parse(baseFlags + arrayOf("--", mode))
        fail("Expected ArgumentException for $mode")
      } catch (e: ArgumentException) {
        assertTrue(e.message!!.contains("Missing port for mode '$mode'"))
      }
    }
  }

  @Test
  fun `parse rejects non-numeric and overflowing ports`() {
    for (badPort in listOf("notaport", "-5554", "55.54", "99999999999999999999")) {
      try {
        LauncherArgParser.parse(baseFlags + arrayOf("--", badPort))
        fail("Expected ArgumentException for '$badPort'")
      } catch (e: ArgumentException) {
        assertTrue(e.message!!.contains("Invalid or missing port"))
      }
    }
  }
}
