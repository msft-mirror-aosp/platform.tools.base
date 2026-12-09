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
package com.android.adblib.tools.conformance

import com.android.adblib.tools.conformance.proto.ToolsErrorKind
import com.android.adblib.tools.conformance.support.ToolsConformanceContext
import com.android.adblib.tools.conformance.support.ToolsSelectors
import com.android.adblib.tools.conformance.support.toolsConformanceTest
import com.android.fakeadbserver.daemon.proto.DeviceLogKind
import com.android.fakeadbserver.daemon.proto.ShellProtocol
import java.nio.file.Files
import java.nio.file.Path
import kotlin.text.Charsets.UTF_8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Conformance tests for `adblib-tools` APK installation (`AdbDeviceServices.install`) across ABB (API 30+), CMD (API 24-29), PM (API
 * 21-23), and legacy sync+pm (API < 21) strategies.
 */
class InstallerConformanceTest {

  private inline fun withTempDir(
    ctx: ToolsConformanceContext,
    tag: String = "APK_DIR",
    block: (Path) -> Unit,
  ) {
    val dir = Files.createTempDirectory("adblib-tools-install-")
    ctx.registerTempValue(dir.toAbsolutePath().toString(), tag)
    try {
      block(dir)
    } finally {
      Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
    }
  }

  private fun createDeterministicApk(dir: Path, filename: String, sizeBytes: Int): Path {
    val path = dir.resolve(filename)
    val bytes = ByteArray(sizeBytes) { i -> ((i * 31 + 7) and 0xFF).toByte() }
    Files.write(path, bytes)
    return path
  }

  @Test
  fun installAbbEmptyApkList() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = ToolsSelectors.serial(device.serial)

    ctx.install(selector, emptyList()).expectOk()

    val abbLogs = device.logs(DeviceLogKind.DEVICE_LOG_KIND_ABB)
    assertEquals(
      listOf("package\u0000install-create\u0000-S\u00000", "package\u0000install-commit\u00001234"),
      abbLogs,
    )
    ctx.recordCheckpoint("abb_logs", abbLogs.joinToString("\n"))
  }

  @Test
  fun installAbbMultipleSplitsWithOptions() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = ToolsSelectors.serial(device.serial)

    withTempDir(ctx) { dir ->
      val base = createDeterministicApk(dir, "base.apk", 128)
      val split1 = createDeterministicApk(dir, "split1.apk", 256)
      val split2 = createDeterministicApk(dir, "split2.apk", 64)

      ctx
        .install(
          selector,
          listOf(base.toString(), split1.toString(), split2.toString()),
          options = listOf("-t", "-r"),
        )
        .expectOk()

      val abbLogs = device.logs(DeviceLogKind.DEVICE_LOG_KIND_ABB)
      assertEquals(
        listOf(
          "package\u0000install-create\u0000-t\u0000-r\u0000-S\u0000448",
          "package\u0000install-write\u0000-S\u0000128\u00001234\u0000base.apk\u0000-",
          "package\u0000install-write\u0000-S\u0000256\u00001234\u0000split1.apk\u0000-",
          "package\u0000install-write\u0000-S\u000064\u00001234\u0000split2.apk\u0000-",
          "package\u0000install-commit\u00001234",
        ),
        abbLogs,
      )
      ctx.recordCheckpoint("abb_logs", abbLogs.joinToString("\n"))
    }
  }

  @Test
  fun installAbbDoesNotSanitizeFilename() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = ToolsSelectors.serial(device.serial)
    val rawName = "adblib tools(test)1.apk"

    withTempDir(ctx) { dir ->
      val apk = createDeterministicApk(dir, rawName, 32)
      ctx.install(selector, listOf(apk.toString())).expectOk()

      val abbLogs = device.logs(DeviceLogKind.DEVICE_LOG_KIND_ABB)
      assertEquals(
        listOf(
          "package\u0000install-create\u0000-S\u000032",
          "package\u0000install-write\u0000-S\u000032\u00001234\u0000$rawName\u0000-",
          "package\u0000install-commit\u00001234",
        ),
        abbLogs,
      )
      ctx.recordCheckpoint("abb_logs", abbLogs.joinToString("\n"))
    }
  }

  @Test
  fun installAbbLargeApkFullDuplexStream() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = ToolsSelectors.serial(device.serial)
    val sizeBytes = 1_250_000

    withTempDir(ctx) { dir ->
      val apk = createDeterministicApk(dir, "large.apk", sizeBytes)
      ctx.install(selector, listOf(apk.toString())).expectOk()

      val abbLogs = device.logs(DeviceLogKind.DEVICE_LOG_KIND_ABB)
      assertEquals(
        listOf(
          "package\u0000install-create\u0000-S\u0000$sizeBytes",
          "package\u0000install-write\u0000-S\u0000$sizeBytes\u00001234\u0000large.apk\u0000-",
          "package\u0000install-commit\u00001234",
        ),
        abbLogs,
      )
      ctx.recordCheckpoint("abb_logs", abbLogs.joinToString("\n"))
    }
  }

  @Test
  fun installAbbDuplicateSplitsFailsOnCommit() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = ToolsSelectors.serial(device.serial)

    withTempDir(ctx) { dir ->
      val base = createDeterministicApk(dir, "base.apk", 16)
      val split = createDeterministicApk(dir, "split1.apk", 16)

      val err = ctx.install(selector, listOf(base.toString(), split.toString(), split.toString())).expectError()
      assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_INSTALL, err.kind)
      assertEquals("UNKNOWN", err.errorCode)
      assertTrue(
        "Unexpected errorOutput: ${err.errorOutput}",
        err.errorOutput.contains("INSTALL_PARSE_FAILED_NO_CERTIFICATES"),
      )

      val abbLogs = device.logs(DeviceLogKind.DEVICE_LOG_KIND_ABB)
      assertEquals(5, abbLogs.size)
      assertEquals("package\u0000install-commit\u00001234", abbLogs.last())
      ctx.recordCheckpoint("abb_logs", abbLogs.joinToString("\n"))
    }
  }

  @Test
  fun installAbbBadFlagFailsOnCreate() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = ToolsSelectors.serial(device.serial)

    withTempDir(ctx) { dir ->
      val apk = createDeterministicApk(dir, "app.apk", 16)
      val err = ctx.install(selector, listOf(apk.toString()), options = listOf("-BAD_FLAG")).expectError()
      assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_INSTALL, err.kind)
      assertEquals("UNKNOWN", err.errorCode)
      assertTrue(
        "Unexpected errorOutput: ${err.errorOutput}",
        err.errorOutput.contains("requested to fail via flag"),
      )

      val abbLogs = device.logs(DeviceLogKind.DEVICE_LOG_KIND_ABB)
      assertEquals(listOf("package\u0000install-create\u0000-BAD_FLAG\u0000-S\u000016"), abbLogs)
      ctx.recordCheckpoint("abb_logs", abbLogs.joinToString("\n"))
    }
  }

  @Test
  fun installNonExistentFileFailsBeforeCreate() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = ToolsSelectors.serial(device.serial)

    withTempDir(ctx) { dir ->
      val missing = dir.resolve("missing.apk").toAbsolutePath()
      val err = ctx.install(selector, listOf(missing.toString())).expectError()
      assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_INSTALL, err.kind)
      assertEquals("UNKNOWN", err.errorCode)
      assertTrue("Unexpected errorOutput: ${err.errorOutput}", err.errorOutput.contains("does not exist"))
      assertEquals(emptyList<String>(), device.logs(DeviceLogKind.DEVICE_LOG_KIND_ABB))
    }
  }

  @Test
  fun installDirectoryPathFailsBeforeCreate() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = ToolsSelectors.serial(device.serial)

    withTempDir(ctx) { dir ->
      val err = ctx.install(selector, listOf(dir.toAbsolutePath().toString())).expectError()
      assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_INSTALL, err.kind)
      assertEquals("UNKNOWN", err.errorCode)
      assertTrue("Unexpected errorOutput: ${err.errorOutput}", err.errorOutput.contains("(directory)"))
      assertEquals(emptyList<String>(), device.logs(DeviceLogKind.DEVICE_LOG_KIND_ABB))
    }
  }

  @Test
  fun installLegacyStrategyApi20SingleApk() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 20)
    val selector = ToolsSelectors.serial(device.serial)

    withTempDir(ctx) { dir ->
      val apk = createDeterministicApk(dir, "legacy.apk", 64)
      ctx.install(selector, listOf(apk.toString()), options = listOf("-r", "-t")).expectOk()

      val pmLogs = device.logs(DeviceLogKind.DEVICE_LOG_KIND_PM)
      assertEquals(listOf("install -r -t /data/local/tmp/adblib_tmp.apk"), pmLogs)

      val syncSends = device.syncSendRequests()
      assertEquals(1, syncSends.size)
      assertEquals("/data/local/tmp/adblib_tmp.apk", syncSends[0].path)
      assertEquals(64, syncSends[0].payload.size())

      ctx.recordCheckpoint("pm_logs", pmLogs.joinToString("\n"))
      ctx.recordCheckpoint("sync_send", "${syncSends[0].path}:${syncSends[0].payload.size()}")
    }
  }

  @Test
  fun installLegacyStrategyApi20MultipleApksFails() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 20)
    val selector = ToolsSelectors.serial(device.serial)

    withTempDir(ctx) { dir ->
      val apk1 = createDeterministicApk(dir, "apk1.apk", 16)
      val apk2 = createDeterministicApk(dir, "apk2.apk", 16)

      val err = ctx.install(selector, listOf(apk1.toString(), apk2.toString())).expectError()
      assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_ILLEGAL_STATE, err.kind)
    }
  }

  @Test
  fun installPmStrategyApi23AndNameSanitizing() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 23)
    val selector = ToolsSelectors.serial(device.serial)

    ctx.install(selector, emptyList()).expectOk()

    withTempDir(ctx) { dir ->
      val apk = createDeterministicApk(dir, "adblib tools(test)1.apk", 32)
      ctx.install(selector, listOf(apk.toString())).expectOk()
    }

    val pmLogs = device.logs(DeviceLogKind.DEVICE_LOG_KIND_PM)
    assertEquals(
      listOf(
        "install-create -S 0",
        "install-commit 1234",
        "install-create -S 32",
        "install-write -S 32 1235 adblib_tools_test_1.apk -",
        "install-commit 1235",
      ),
      pmLogs,
    )
    ctx.recordCheckpoint("pm_logs", pmLogs.joinToString("\n"))
  }

  @Test
  fun installCmdStrategyApi24AndApi29NameSanitizing() = toolsConformanceTest { ctx ->
    val dev24 = ctx.fakeAdb.connectDevice(serial = "dev24", sdkMajor = 24)
    val dev29 = ctx.fakeAdb.connectDevice(serial = "dev29", sdkMajor = 29)

    ctx.install(ToolsSelectors.serial(dev24.serial), emptyList()).expectOk()
    assertEquals(
      listOf("package install-create -S 0", "package install-commit 1234"),
      dev24.logs(DeviceLogKind.DEVICE_LOG_KIND_CMD),
    )

    withTempDir(ctx) { dir ->
      val apk = createDeterministicApk(dir, "adblib tools(test)1.apk", 48)
      ctx.install(ToolsSelectors.serial(dev29.serial), listOf(apk.toString())).expectOk()
    }

    val cmdLogs29 = dev29.logs(DeviceLogKind.DEVICE_LOG_KIND_CMD)
    assertEquals(
      listOf(
        "package install-create -S 48",
        "package install-write -S 48 1234 adblib_tools_test_1.apk -",
        "package install-commit 1234",
      ),
      cmdLogs29,
    )
    ctx.recordCheckpoint("cmd_logs_29", cmdLogs29.joinToString("\n"))
  }

  @Test
  fun installStructuredFailureCodeParsedOnCommit() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 24)
    val selector = ToolsSelectors.serial(device.serial)

    ctx.fakeAdb.registerStaticShellHandler(
      protocol = ShellProtocol.SHELL_PROTOCOL_SHELL,
      command = "cmd",
      argsEquals = "package install-commit 1234",
      stdout = "Failure [INSTALL_FAILED_TEST_ONLY: installPackageLI]\n".toByteArray(UTF_8),
    )

    val err = ctx.install(selector, emptyList()).expectError()
    assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_INSTALL, err.kind)
    assertEquals("INSTALL_FAILED_TEST_ONLY", err.errorCode)
    assertEquals("INSTALL_FAILED_TEST_ONLY: installPackageLI", err.errorOutput)
  }

  @Test
  fun installWriteFailureAbandonsSession() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 23)
    val selector = ToolsSelectors.serial(device.serial)

    ctx.fakeAdb.registerStaticShellHandler(
      protocol = ShellProtocol.SHELL_PROTOCOL_EXEC,
      command = "pm",
      argsEquals = "install-write -S 0 1234 app.apk -",
      stdout = "Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]\n".toByteArray(UTF_8),
    )

    withTempDir(ctx) { dir ->
      val apk = createDeterministicApk(dir, "app.apk", 0)
      val err = ctx.install(selector, listOf(apk.toString())).expectError()
      assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_INSTALL, err.kind)
      assertEquals("INSTALL_FAILED_INSUFFICIENT_STORAGE", err.errorCode)
      assertEquals("INSTALL_FAILED_INSUFFICIENT_STORAGE", err.errorOutput)

      val pmLogs = device.logs(DeviceLogKind.DEVICE_LOG_KIND_PM)
      assertEquals(listOf("install-create -S 0", "install-abandon 1234"), pmLogs)
      ctx.recordCheckpoint("pm_logs", pmLogs.joinToString("\n"))
    }
  }

  @Test
  fun installUnknownDeviceFails() = toolsConformanceTest { ctx ->
    val err = ctx.install(ToolsSelectors.serial("no-such-device"), emptyList()).expectError()
    assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_DEVICE_FAIL, err.kind)
  }
}
