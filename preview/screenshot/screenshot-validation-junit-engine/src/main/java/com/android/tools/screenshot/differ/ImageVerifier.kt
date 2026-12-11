/*
 * Copyright (C) 2023 The Android Open Source Project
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

package com.android.tools.screenshot.differ

import com.android.tools.screenshot.ImageComparisonAssertionError
import com.android.tools.screenshot.ScreenshotImageNotFoundException
import com.android.tools.screenshot.blame.DiffRegionExtractor
import com.android.tools.screenshot.blame.DiffRegionsResult
import java.io.File
import javax.imageio.ImageIO

data class VerificationResult
@JvmOverloads
constructor(
  val diffResult: ImageDiffer.DiffResult,
  val diffPercent: Double?,
  val changedPixelCount: Int? = null,
  val totalPixelCount: Int? = null,
) {
  internal var diffRegions: DiffRegionsResult? = null
    private set

  internal var changedMask: BooleanArray? = null
    private set

  internal constructor(
    diffResult: ImageDiffer.DiffResult,
    diffPercent: Double?,
    changedPixelCount: Int?,
    totalPixelCount: Int?,
    diffRegions: DiffRegionsResult?,
    changedMask: BooleanArray?,
  ) : this(diffResult, diffPercent, changedPixelCount, totalPixelCount) {
    this.diffRegions = diffRegions
    this.changedMask = changedMask
  }
}

class ImageVerifier(private val imageDiffer: ImageDiffer) {

  fun verify(
    newImageFile: File,
    referenceImageFile: File,
    diffOutputFile: File,
    projectRoot: File,
  ): VerificationResult {
    if (diffOutputFile.exists()) {
      diffOutputFile.delete()
    }
    diffOutputFile.parentFile.mkdirs()

    if (!newImageFile.exists()) {
      throw ScreenshotImageNotFoundException("Preview image file does not exist (${newImageFile.relativeTo(projectRoot).path}).")
    }

    if (!referenceImageFile.exists()) {
      val legacyNameHint =
        legacyReferenceImageFile(referenceImageFile)
          ?.takeIf { it.exists() }
          ?.let { legacyFile ->
            " A reference image with the file name used by earlier versions exists (${legacyFile.relativeTo(projectRoot).path}):" +
              " preview names that contain '.' are now included in full in the file name. Rename it to ${referenceImageFile.name} or," +
              " if several previews used that file, run the update task to record the reference images again and then delete the old file."
          } ?: ""
      throw ScreenshotImageNotFoundException(
        "Reference image file does not exist (${referenceImageFile.relativeTo(projectRoot).path}).$legacyNameHint"
      )
    }

    val actual = ImageFileReader.read(newImageFile, ImageFileReader.PREVIEW_IMAGE, projectRoot)
    val reference = ImageFileReader.read(referenceImageFile, ImageFileReader.REFERENCE_IMAGE, projectRoot)

    if (actual.width != reference.width || actual.height != reference.height) {
      throw ImageComparisonAssertionError(
        referenceImageFile.relativeTo(projectRoot).path,
        newImageFile.relativeTo(projectRoot).path,
        diffImagePath = diffOutputFile.relativeTo(projectRoot).path,
        message =
          "Size Mismatch. Reference image size: ${reference.width}x${reference.height}." +
            " Rendered image size: ${actual.width}x${actual.height}",
      )
    }

    val diff = imageDiffer.diff(actual, reference)
    if (diff.highlights != null) {
      ImageIO.write(diff.highlights, "png", diffOutputFile)
    }

    if (diff is ImageDiffer.DiffResult.Different) {
      val highlights = diff.highlights
      if (highlights.width == actual.width && highlights.height == actual.height) {
        val extracted = DiffRegionExtractor.extractFromHighlights(highlights)
        if (extracted.diffRegions.changedPixelCount > 0) {
          return VerificationResult(
            diffResult = diff,
            diffPercent = diff.percentDiff,
            changedPixelCount = extracted.diffRegions.changedPixelCount,
            totalPixelCount = actual.width * actual.height,
            diffRegions = extracted.diffRegions,
            changedMask = extracted.changedMask,
          )
        }
      }
      return VerificationResult(diff, diff.percentDiff)
    }

    // Extract percentDiff from the diff result
    val diffPercentValue: Double? = diff.percentDiff
    return VerificationResult(diff, diffPercentValue)
  }
}

/**
 * Returns the file that earlier versions wrote for the reference image [referenceImageFile], or null when they used the same name.
 *
 * Earlier versions kept only the part of the image name after its last `.`, which drops the method name, and part of the preview name, when
 * the preview name contains `.`: `myPreview_Devices.TV_1080p_68b37a47_0.png` was written as `TV_1080p_68b37a47_0.png`.
 */
private fun legacyReferenceImageFile(referenceImageFile: File): File? {
  val baseName = referenceImageFile.name.removeSuffix(".png")
  if ('.' !in baseName) return null
  return File(referenceImageFile.parentFile, baseName.substringAfterLast('.') + ".png")
}
