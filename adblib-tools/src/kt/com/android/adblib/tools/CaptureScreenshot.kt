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
package com.android.adblib.tools

import com.android.adblib.AdbDeviceFailResponseException
import com.android.adblib.AdbDeviceServices
import com.android.adblib.AdbInputChannel
import com.android.adblib.AdbLogger
import com.android.adblib.DeviceSelector
import com.android.adblib.InputChannelShellCollector
import com.android.adblib.InputChannelShellOutput
import com.android.adblib.adbLogger
import com.android.adblib.impl.channels.DEFAULT_CHANNEL_BUFFER_SIZE
import com.android.adblib.readText
import com.android.adblib.shellCommand
import java.awt.color.CMMException
import java.awt.color.ICC_ColorSpace
import java.awt.color.ICC_Profile
import java.awt.color.ProfileDataException
import java.awt.image.BufferedImage
import java.awt.image.ColorConvertOp
import java.awt.image.ComponentColorModel
import java.awt.image.ImagingOpException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.InflaterInputStream
import javax.imageio.ImageIO
import javax.imageio.ImageReader
import javax.imageio.metadata.IIOMetadataNode
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runInterruptible

/**
 * Uses the `screencap` command to capture a screenshot of the device display, then decodes the PNG image data as a [BufferedImage] using
 * `ImageIO`. If the PNG contains an embedded ICC color profile (`iCCP` chunk), the image is converted to sRGB
 * ([BufferedImage.TYPE_INT_ARGB]); otherwise, the decoded image is returned as-is.
 *
 * This method is tested on API level >= 15. When tested on lower API levels, e.g. API level 10, it outputs `adb: unknown command
 * screencap`.
 *
 * @param [device] the [DeviceSelector] corresponding to the target device
 * @param [physicalDisplayId] The physical display ID to capture. Default is the primary display (i.e. display with logical ID 0).
 * @param [bufferSize] The buffer size to use for reading the screenshot data. Defaults to [DEFAULT_CHANNEL_BUFFER_SIZE].
 * @return the captured image as [BufferedImage]
 * @throws AdbDeviceFailResponseException If there was an error reported while capturing the screenshot.
 * @throws IOException if unable to decode the image, probably due to unrecognized image format.
 */
suspend fun AdbDeviceServices.screenCapAsBufferedImage(
  device: DeviceSelector,
  physicalDisplayId: Long? = null,
  bufferSize: Int = DEFAULT_CHANNEL_BUFFER_SIZE,
): BufferedImage {
  val logger = adbLogger(session)
  return screenCap(device, pngEncoding = true, physicalDisplayId, bufferSize) { inputChannel ->
    AdbInputChannelInputStream(inputChannel, bufferSize).let { inputStream ->
      // Note: This assumes that `ImageIO` can decode the output format used by `screencap`,
      // for example, `png` format.
      // ImageIO decoding operates on an [InputStream], hence it's a blocking IO operation.
      runInterruptible(session.blockingIoDispatcher) { readImageWithColorProfile(inputStream, logger) }
    }
  }
}

private suspend fun <R> AdbDeviceServices.screenCap(
  device: DeviceSelector,
  pngEncoding: Boolean,
  physicalDisplayId: Long? = null,
  bufferSize: Int = DEFAULT_CHANNEL_BUFFER_SIZE,
  imageReader: suspend (AdbInputChannel) -> R,
): R {
  val command = buildString {
    append("screencap")
    if (pngEncoding) {
      append(" -p")
    }
    physicalDisplayId?.let { append(" -d $it") }
  }

  suspend fun processOutput(output: InputChannelShellOutput): R = coroutineScope {
    val stderrDeferred = async { output.stderr.readText() }
    val exitCodeDeferred = async { output.exitCode.filterNotNull().first() }
    val imageReaderResultDeferred = async { imageReader(output.stdout) }

    val exitCode = exitCodeDeferred.await()
    if (exitCode != 0) {
      val stderr = stderrDeferred.await()
      val message = "screencap exited with code: $exitCode" + if (stderr.isNotEmpty()) ", $stderr" else ""
      throw AdbDeviceFailResponseException(device, command, message)
    }
    return@coroutineScope imageReaderResultDeferred.await()
  }

  return session.deviceServices
    .shellCommand(device, command)
    .withCollector(InputChannelShellCollector(session, bufferSize))
    .executeAsSingleOutput { output -> processOutput(output) }
}

private fun readImageWithColorProfile(inputStream: InputStream, logger: AdbLogger): BufferedImage {
  val imageInputStream = ImageIO.createImageInputStream(inputStream) ?: throw imageDecodeException()
  imageInputStream.use { stream ->
    val readers = ImageIO.getImageReaders(stream)
    if (!readers.hasNext()) {
      throw imageDecodeException()
    }
    val reader = readers.next()
    try {
      reader.input = stream
      val image = reader.read(0) ?: throw imageDecodeException()
      val iccColorSpace = extractIccColorSpace(reader, logger) ?: return image
      return convertToSrgbArgb(image, iccColorSpace, logger)
    } finally {
      reader.dispose()
    }
  }
}

private fun imageDecodeException(): IOException = IOException("Unable to decode the image, probably due to unrecognized image format")

private fun extractIccColorSpace(reader: ImageReader, logger: AdbLogger): ICC_ColorSpace? {
  return try {
    val metadata = reader.getImageMetadata(0) ?: return null
    val formatName = metadata.nativeMetadataFormatName ?: return null
    val root = metadata.getAsTree(formatName) as? IIOMetadataNode ?: return null
    val iccpNodes = root.getElementsByTagName("iCCP")
    if (iccpNodes.length == 0) {
      return null
    }
    val iccpNode = iccpNodes.item(0) as? IIOMetadataNode ?: return null
    val compressionMethod = iccpNode.getAttribute("compressionMethod")
    if (!"deflate".equals(compressionMethod, ignoreCase = true)) {
      logger.warn("Unsupported PNG iCCP compression method '$compressionMethod'; keeping unmanaged colors")
      return null
    }
    val compressedData = iccpNode.userObject as? ByteArray
    if (compressedData == null) {
      logger.warn("Unexpected PNG iCCP userObject type; keeping unmanaged colors")
      return null
    }
    val profileData = inflateBounded(compressedData, MAX_ICC_PROFILE_SIZE_BYTES)
    if (profileData == null) {
      logger.warn("PNG iCCP color profile exceeds $MAX_ICC_PROFILE_SIZE_BYTES bytes; keeping unmanaged colors")
      return null
    }
    ICC_ColorSpace(ICC_Profile.getInstance(profileData))
  } catch (e: IOException) {
    logger.warn(e, "Failed to read PNG iCCP color profile; keeping unmanaged colors")
    null
  } catch (e: IllegalArgumentException) {
    logger.warn(e, "Invalid PNG iCCP color profile; keeping unmanaged colors")
    null
  } catch (e: ProfileDataException) {
    logger.warn(e, "Malformed PNG iCCP color profile; keeping unmanaged colors")
    null
  } catch (e: CMMException) {
    logger.warn(e, "Failed to load PNG iCCP color profile; keeping unmanaged colors")
    null
  } catch (e: IndexOutOfBoundsException) {
    logger.warn(e, "Failed to read PNG metadata; keeping unmanaged colors")
    null
  }
}

/** Inflates zlib-compressed [compressedData], returning `null` if the uncompressed size exceeds [maxBytes]. */
private fun inflateBounded(compressedData: ByteArray, maxBytes: Int): ByteArray? {
  InflaterInputStream(ByteArrayInputStream(compressedData)).use { inflaterStream ->
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    var totalRead = 0
    while (true) {
      val count = inflaterStream.read(buffer)
      if (count < 0) {
        return output.toByteArray()
      }
      totalRead += count
      if (totalRead > maxBytes) {
        return null
      }
      output.write(buffer, 0, count)
    }
  }
}

@Suppress("UndesirableClassUsage")
private fun convertToSrgbArgb(image: BufferedImage, iccColorSpace: ICC_ColorSpace, logger: AdbLogger): BufferedImage {
  val srcColorModel = image.colorModel
  if (srcColorModel !is ComponentColorModel) {
    logger.warn("Unsupported color model ${srcColorModel.javaClass.name} for iCCP conversion; keeping unmanaged colors")
    return image
  }
  if (srcColorModel.numColorComponents != iccColorSpace.numComponents) {
    logger.warn(
      "PNG iCCP component count (${iccColorSpace.numComponents}) does not match image (${srcColorModel.numColorComponents}); " +
        "keeping unmanaged colors"
    )
    return image
  }
  return try {
    val profiledColorModel =
      ComponentColorModel(
        iccColorSpace,
        srcColorModel.componentSize,
        srcColorModel.hasAlpha(),
        srcColorModel.isAlphaPremultiplied,
        srcColorModel.transparency,
        srcColorModel.transferType,
      )
    val profiledImage = BufferedImage(profiledColorModel, image.raster, profiledColorModel.isAlphaPremultiplied, null)
    val argbImage = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_ARGB)
    ColorConvertOp(null).filter(profiledImage, argbImage)
  } catch (e: CMMException) {
    logger.warnColorConversionFailed(e)
    image
  } catch (e: ImagingOpException) {
    logger.warnColorConversionFailed(e)
    image
  } catch (e: IllegalArgumentException) {
    logger.warnColorConversionFailed(e)
    image
  }
}

private fun AdbLogger.warnColorConversionFailed(e: Exception) {
  warn(e, "Failed to convert screenshot color profile to sRGB; keeping unmanaged colors")
}

private const val MAX_ICC_PROFILE_SIZE_BYTES = 1024 * 1024 // 1 MiB
