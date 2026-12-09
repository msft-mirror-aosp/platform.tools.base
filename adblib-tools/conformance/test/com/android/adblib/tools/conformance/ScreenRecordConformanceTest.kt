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

import com.android.adblib.conformance.support.FakeAdbHandle
import com.android.adblib.tools.conformance.proto.ToolsErrorKind
import com.android.adblib.tools.conformance.support.ToolsSelectors
import com.android.adblib.tools.conformance.support.toolsConformanceTest
import com.android.fakeadbserver.daemon.proto.ShellProtocol
import kotlin.text.Charsets.UTF_8
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Conformance tests for `adblib-tools` screen recording (`AdbDeviceServices.screenRecord`). */
class ScreenRecordConformanceTest {

  private fun awaitDeviceFileBytes(
    device: FakeAdbHandle.FakeDeviceHandle,
    remotePath: String,
    expected: ByteArray,
    timeoutMs: Long = 10_000L,
  ) {
    val deadline = System.nanoTime() + timeoutMs * 1_000_000L
    while (System.nanoTime() < deadline) {
      val f = device.getFile(remotePath)
      if (f.exists && expected.contentEquals(f.bytes.toByteArray())) {
        return
      }
      Thread.sleep(20)
    }
    val f = device.getFile(remotePath)
    throw AssertionError(
      "Timed out waiting for '$remotePath' to contain '${String(expected, UTF_8)}' " +
        "(exists=${f.exists}, actual='${f.bytes.toStringUtf8()}')"
    )
  }

  @Test
  fun screenRecordWorksWithStopSignal() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
    val selector = ToolsSelectors.serial(device.serial)
    val remotePath = "/sdcard/foo/bar.mp4"

    val pending = ctx.startScreenRecord(selector, remotePath = remotePath)
    awaitDeviceFileBytes(device, remotePath, UNFINISHED_CONTENTS)

    pending.stop()
    pending.await().expectOk()

    val file = device.getFile(remotePath)
    assertTrue("Expected remote recording file to exist", file.exists)
    assertArrayEquals(FINISHED_CONTENTS, file.bytes.toByteArray())
    ctx.recordCheckpoint("final_file", file.bytes.toStringUtf8())
  }

  @Test
  fun screenRecordCancelLeavesUnfinishedFile() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
    val selector = ToolsSelectors.serial(device.serial)
    val remotePath = "/sdcard/foo/cancelled.mp4"

    val pending = ctx.startScreenRecord(selector, remotePath = remotePath)
    awaitDeviceFileBytes(device, remotePath, UNFINISHED_CONTENTS)

    pending.cancel()
    val err = pending.await().expectError()
    assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_CANCELLED, err.kind)

    val file = device.getFile(remotePath)
    assertTrue("Expected unfinished file to remain on device", file.exists)
    assertArrayEquals(UNFINISHED_CONTENTS, file.bytes.toByteArray())
    ctx.recordCheckpoint("final_file", file.bytes.toStringUtf8())
  }

  @Test
  fun screenRecordWithOptionsAndStop() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
    val selector = ToolsSelectors.serial(device.serial)
    val remotePath = "/sdcard/dir&1/out.mp4"
    // ScreenRecordCommandHandler splits command args on spaces and uses the escaped last token as path.
    val escapedRemotePath = "/sdcard/dir\\&1/out.mp4"

    val pending =
      ctx.startScreenRecord(
        device = selector,
        remotePath = remotePath,
        videoWidth = 1000,
        videoHeight = 700,
        bitRateMbps = 3,
        physicalDisplayId = 200L,
        verbose = true,
        bugreport = true,
        timeLimitSec = 120,
      )
    awaitDeviceFileBytes(device, escapedRemotePath, UNFINISHED_CONTENTS)

    pending.stop()
    pending.await().expectOk()

    val file = device.getFile(escapedRemotePath)
    assertTrue(file.exists)
    assertArrayEquals(FINISHED_CONTENTS, file.bytes.toByteArray())
    ctx.recordCheckpoint("final_file", file.bytes.toStringUtf8())
  }

  @Test
  fun screenRecordFailsOnMissingOutputFile() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
    val selector = ToolsSelectors.serial(device.serial)

    val err = ctx.startScreenRecord(selector, remotePath = "").await().expectError()
    assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_SCREEN_RECORD, err.kind)
    assertEquals("screenrecord", err.command)
    assertEquals("Must specify output file (see --help)", err.errorOutput)
    assertEquals(2, err.exitCode)
  }

  @Test
  fun screenRecordExtractsErrorPrefixAndFormatsCommand() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
    val selector = ToolsSelectors.serial(device.serial)

    ctx.fakeAdb.registerStaticShellHandler(
      protocol = ShellProtocol.SHELL_PROTOCOL_SHELL_V2,
      command = "screenrecord",
      stderr = "info line\nERROR: Unsupported video size.\ntrailing note\n".toByteArray(UTF_8),
      exitCode = 1,
    )

    val err =
      ctx
        .startScreenRecord(
          device = selector,
          remotePath = "/sdcard/blah&/foo bar.mp4",
          videoWidth = 1000,
          videoHeight = 700,
          bitRateMbps = 3,
          physicalDisplayId = 200L,
          verbose = true,
          bugreport = true,
          timeLimitSec = 120,
        )
        .await()
        .expectError()

    assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_SCREEN_RECORD, err.kind)
    assertEquals(
      "screenrecord --display-id 200 --size 1000x700 --bit-rate 3000000 --time-limit 120 --verbose --bugreport /sdcard/blah\\&/foo\\ bar.mp4",
      err.command,
    )
    assertEquals("Unsupported video size", err.errorOutput)
    assertEquals(1, err.exitCode)
  }

  @Test
  fun screenRecordFallsBackToStdoutErrorWhenStderrEmpty() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
    val selector = ToolsSelectors.serial(device.serial)

    ctx.fakeAdb.registerStaticShellHandler(
      protocol = ShellProtocol.SHELL_PROTOCOL_SHELL_V2,
      command = "screenrecord",
      stdout = "ERROR: Failed to configure encoder.\n".toByteArray(UTF_8),
      exitCode = 3,
    )

    val err = ctx.startScreenRecord(selector, remotePath = "/sdcard/out.mp4").await().expectError()
    assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_SCREEN_RECORD, err.kind)
    assertEquals("screenrecord /sdcard/out.mp4", err.command)
    assertEquals("Failed to configure encoder", err.errorOutput)
    assertEquals(3, err.exitCode)
  }

  @Test
  fun screenRecordFailsOnInvalidDevice() = toolsConformanceTest { ctx ->
    val err = ctx.startScreenRecord(ToolsSelectors.serial("invalid-id"), remotePath = "/sdcard/foo/bar.mp4").await().expectError()
    assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_DEVICE_FAIL, err.kind)
    assertEquals("host-serial:invalid-id:features", err.service)
  }

  companion object {
    private val UNFINISHED_CONTENTS = "unfinishedFiled".toByteArray(UTF_8)
    private val FINISHED_CONTENTS = "finished_video_file".toByteArray(UTF_8)
  }
}
