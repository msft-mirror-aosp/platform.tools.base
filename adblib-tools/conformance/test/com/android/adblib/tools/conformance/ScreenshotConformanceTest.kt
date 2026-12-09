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
import com.android.adblib.tools.conformance.support.ToolsSelectors
import com.android.adblib.tools.conformance.support.toolsConformanceTest
import com.android.fakeadbserver.daemon.proto.ShellProtocol
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.text.Charsets.UTF_8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** Conformance tests for `adblib-tools` screenshot capture (`screencap -p`). */
class ScreenshotConformanceTest {

  private fun createSamplePngBytes(): ByteArray {
    val img = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)
    img.setRGB(0, 0, 0xFFFF0000.toInt())
    img.setRGB(1, 0, 0xFF00FF00.toInt())
    img.setRGB(0, 1, 0xFF0000FF.toInt())
    img.setRGB(1, 1, 0x80AABBCC.toInt())
    val baos = ByteArrayOutputStream()
    ImageIO.write(img, "png", baos)
    return baos.toByteArray()
  }

  private fun assertSamplePixels(pngBytes: ByteArray) {
    val decoded = ImageIO.read(ByteArrayInputStream(pngBytes))
    assertNotNull("Decoded PNG must not be null", decoded)
    assertEquals(2, decoded.width)
    assertEquals(2, decoded.height)
    assertEquals(0xFFFF0000.toInt(), decoded.getRGB(0, 0))
    assertEquals(0xFF00FF00.toInt(), decoded.getRGB(1, 0))
    assertEquals(0xFF0000FF.toInt(), decoded.getRGB(0, 1))
    assertEquals(0x80AABBCC.toInt(), decoded.getRGB(1, 1))
  }

  @Test
  fun screenCapPngSuccess() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
    val selector = ToolsSelectors.serial(device.serial)
    val expectedPng = createSamplePngBytes()

    ctx.fakeAdb.registerStaticShellHandler(
      protocol = ShellProtocol.SHELL_PROTOCOL_SHELL_V2,
      command = "screencap",
      argsEquals = "-p",
      stdout = expectedPng,
      exitCode = 0,
    )

    val pngBytes = ctx.screenCap(selector).expectOk()
    assertSamplePixels(pngBytes)
  }

  @Test
  fun screenCapWithPhysicalDisplayIdAndCustomBufferSize() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
    val selector = ToolsSelectors.serial(device.serial)
    val expectedPng = createSamplePngBytes()

    ctx.fakeAdb.registerStaticShellHandler(
      protocol = ShellProtocol.SHELL_PROTOCOL_SHELL_V2,
      command = "screencap",
      argsEquals = "-p -d 123",
      stdout = expectedPng,
      exitCode = 0,
    )

    val pngBytes = ctx.screenCap(selector, physicalDisplayId = 123L, bufferSize = 512).expectOk()
    assertSamplePixels(pngBytes)
  }

  @Test
  fun screenCapNonZeroExitCodeFails() = toolsConformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
    val selector = ToolsSelectors.serial(device.serial)

    // Provide valid PNG stdout alongside non-zero exit code so image decoding completes cleanly
    // and the non-zero exit code deterministically produces AdbDeviceFailResponseException.
    ctx.fakeAdb.registerStaticShellHandler(
      protocol = ShellProtocol.SHELL_PROTOCOL_SHELL_V2,
      command = "screencap",
      argsEquals = "-p",
      stdout = createSamplePngBytes(),
      stderr = "capture failed".toByteArray(UTF_8),
      exitCode = 1,
    )

    val err = ctx.screenCap(selector).expectError()
    assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_DEVICE_FAIL, err.kind)
    assertEquals("screencap -p", err.service)
    assertEquals("screencap exited with code: 1, capture failed", err.failMessage)
  }

  @Test
  fun screenCapUnknownDeviceFails() = toolsConformanceTest { ctx ->
    val err = ctx.screenCap(ToolsSelectors.serial("no-such-device")).expectError()
    assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_DEVICE_FAIL, err.kind)
  }
}
