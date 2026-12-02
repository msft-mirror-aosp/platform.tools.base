/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.adblib.tools.tests

import com.android.adblib.AdbDeviceFailResponseException
import com.android.adblib.DeviceSelector
import com.android.adblib.testing.FakeAdbSession
import com.android.adblib.tools.screenCapAsBufferedImage
import java.awt.color.ColorSpace
import java.awt.color.ICC_Profile
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.Deflater
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadataNode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CaptureScreenshotTest {

  private val adbSession = FakeAdbSession()
  private val deviceServices = adbSession.deviceServices
  private val serialNumber = "123"
  private val device = DeviceSelector.fromSerialNumber(serialNumber)
  private val screenshot = BufferedImage(1, 1, BufferedImage.TYPE_BYTE_GRAY)
  private val screenshotBytes = screenshot.toBytes()
  private val emptyByteBuffer = ByteBuffer.allocate(0)
  private val displayId = 123L

  @Test
  fun testScreenCapAsBufferedImageSuccess() {
    deviceServices.configureShellV2Command(device, "screencap -p", ByteBuffer.wrap(screenshotBytes), emptyByteBuffer, 0)

    runBlocking {
      val resultScreenshot = deviceServices.screenCapAsBufferedImage(device)
      assertArrayEquals(screenshotBytes, resultScreenshot.toBytes())
    }
  }

  @Test
  fun testScreenCapAsBufferedImage_correctPhysicalDisplayIdInCommand() {
    deviceServices.configureShellV2Command(device, "screencap -p -d $displayId", ByteBuffer.wrap(screenshotBytes), emptyByteBuffer, 0)

    runBlocking {
      val resultScreenshot = deviceServices.screenCapAsBufferedImage(device, physicalDisplayId = displayId)
      assertArrayEquals(screenshotBytes, resultScreenshot.toBytes())
    }
  }

  @Test
  fun testScreenCapAsBufferedImageFailure() {
    deviceServices.configureShellV2Command(device, "screencap -p", ByteBuffer.wrap(screenshotBytes), emptyByteBuffer, 1)

    try {
      runBlocking {
        deviceServices.screenCapAsBufferedImage(device)
        fail("Capturing screenshot should've failed")
      }
    } catch (_: AdbDeviceFailResponseException) {}
  }

  @Test
  fun testScreenCapAsBufferedImage_convertsIccProfileToSrgbArgb() {
    val srcImage = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)
    // Linear RGB (128, 64, 0) maps to approximately sRGB (188, 137, 0) = (0xBC, 0x89, 0x00).
    // Linear RGB (0, 128, 64) maps to approximately sRGB (0, 188, 137) = (0x00, 0xBC, 0x89).
    srcImage.setRGB(0, 0, 0xFF804000.toInt())
    srcImage.setRGB(1, 0, 0x80804000.toInt())
    srcImage.setRGB(0, 1, 0xFF008040.toInt())
    srcImage.setRGB(1, 1, 0xC0008040.toInt())
    val pngBytes = srcImage.toPngBytesWithIccProfile(ICC_Profile.getInstance(ColorSpace.CS_LINEAR_RGB))

    deviceServices.configureShellV2Command(device, "screencap -p", ByteBuffer.wrap(pngBytes), emptyByteBuffer, 0)

    runBlocking {
      val resultScreenshot = deviceServices.screenCapAsBufferedImage(device)
      assertEquals(BufferedImage.TYPE_INT_ARGB, resultScreenshot.type)
      assertTrue(resultScreenshot.colorModel.colorSpace.isCS_sRGB)

      assertPixelArgb(resultScreenshot.getRGB(0, 0), expectedA = 0xFF, expectedR = 0xBC, expectedG = 0x89, expectedB = 0x00)
      assertPixelArgb(resultScreenshot.getRGB(1, 0), expectedA = 0x80, expectedR = 0xBC, expectedG = 0x89, expectedB = 0x00)
      assertPixelArgb(resultScreenshot.getRGB(0, 1), expectedA = 0xFF, expectedR = 0x00, expectedG = 0xBC, expectedB = 0x89)
      assertPixelArgb(resultScreenshot.getRGB(1, 1), expectedA = 0xC0, expectedR = 0x00, expectedG = 0xBC, expectedB = 0x89)
    }
  }

  private fun assertPixelArgb(pixel: Int, expectedA: Int, expectedR: Int, expectedG: Int, expectedB: Int) {
    assertEquals(expectedA, (pixel ushr 24) and 0xFF)
    assertEquals(expectedR.toDouble(), ((pixel ushr 16) and 0xFF).toDouble(), 1.0)
    assertEquals(expectedG.toDouble(), ((pixel ushr 8) and 0xFF).toDouble(), 1.0)
    assertEquals(expectedB.toDouble(), (pixel and 0xFF).toDouble(), 1.0)
  }

  private fun BufferedImage.toBytes(): ByteArray {
    val byteArrayOutputStream = ByteArrayOutputStream()
    ImageIO.write(this, "png", byteArrayOutputStream)
    return byteArrayOutputStream.toByteArray()
  }

  private fun BufferedImage.toPngBytesWithIccProfile(profile: ICC_Profile): ByteArray {
    val output = ByteArrayOutputStream()
    val writer = ImageIO.getImageWritersByFormatName("png").next()
    try {
      ImageIO.createImageOutputStream(output).use { stream ->
        writer.output = stream
        val type = ImageTypeSpecifier.createFromRenderedImage(this)
        val metadata = writer.getDefaultImageMetadata(type, writer.defaultWriteParam)
        val root = metadata.getAsTree("javax_imageio_png_1.0")
        val iccpNode = IIOMetadataNode("iCCP")
        iccpNode.setAttribute("profileName", "TestProfile")
        iccpNode.setAttribute("compressionMethod", "deflate")
        iccpNode.userObject = deflate(profile.data)
        root.appendChild(iccpNode)
        metadata.setFromTree("javax_imageio_png_1.0", root)
        writer.write(IIOImage(this, null, metadata))
      }
    } finally {
      writer.dispose()
    }
    return output.toByteArray()
  }

  private fun deflate(data: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(data.size)
    val buffer = ByteArray(4096)
    val deflater = Deflater()
    try {
      deflater.setInput(data)
      deflater.finish()
      while (!deflater.finished()) {
        val count = deflater.deflate(buffer)
        out.write(buffer, 0, count)
      }
    } finally {
      deflater.end()
    }
    return out.toByteArray()
  }
}
