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

package com.android.tools.screenshot.differ

import com.android.tools.screenshot.blame.DiffRegion
import com.google.common.truth.Truth.assertThat
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImageVerifierBlameTest {

  @get:Rule val tempDir = TemporaryFolder()

  @Test
  fun verify_pixelPerfect_populatesRegionsOnlyOnDifferent() {
    val newDir = tempDir.newFolder("new")
    val refDir = tempDir.newFolder("ref")
    val diffDir = tempDir.newFolder("diff")

    val refImg = solidImage(20, 20, 0xFFFFFFFF.toInt())
    val sameImg = solidImage(20, 20, 0xFFFFFFFF.toInt())
    val changedImg =
      solidImage(20, 20, 0xFFFFFFFF.toInt()).apply {
        setRGB(4, 5, 0xFFFF0000.toInt())
        setRGB(5, 5, 0xFFFF0000.toInt())
      }

    val refFile = File(refDir, "img.png").also { ImageIO.write(refImg, "png", it) }
    val sameFile = File(newDir, "same.png").also { ImageIO.write(sameImg, "png", it) }
    val changedFile = File(newDir, "changed.png").also { ImageIO.write(changedImg, "png", it) }

    // Identical (Similar) -> zero blame fields populated.
    val passResult = ImageVerifier(PixelPerfect()).verify(sameFile, refFile, File(diffDir, "pass_diff.png"), tempDir.root)
    assertThat(passResult.diffResult).isInstanceOf(ImageDiffer.DiffResult.Similar::class.java)
    assertThat(passResult.changedPixelCount).isNull()
    assertThat(passResult.diffRegions).isNull()
    assertThat(passResult.changedMask).isNull()

    // Different -> changedPixelCount, totalPixelCount, diffRegions, and changedMask populated.
    val failResult = ImageVerifier(PixelPerfect()).verify(changedFile, refFile, File(diffDir, "fail_diff.png"), tempDir.root)
    assertThat(failResult.diffResult).isInstanceOf(ImageDiffer.DiffResult.Different::class.java)
    assertThat(failResult.changedPixelCount).isEqualTo(2)
    assertThat(failResult.totalPixelCount).isEqualTo(400)
    assertThat(failResult.diffRegions?.regions).containsExactly(DiffRegion(4, 5, 6, 6, pixelCount = 2))
    assertThat(failResult.changedMask).isNotNull()

    // Below threshold (Similar) -> zero blame fields populated.
    val thresholdPass =
      ImageVerifier(PixelPerfect(imageDiffThreshold = 0.05f)).verify(changedFile, refFile, File(diffDir, "thresh_diff.png"), tempDir.root)
    assertThat(thresholdPass.diffResult).isInstanceOf(ImageDiffer.DiffResult.Similar::class.java)
    assertThat(thresholdPass.changedPixelCount).isNull()
    assertThat(thresholdPass.diffRegions).isNull()
  }

  @Test
  fun verify_customImageDiffer_extractsFallbackRegionsAndGuardsEmptyOrMismatchedHighlights() {
    val newDir = tempDir.newFolder("new")
    val refDir = tempDir.newFolder("ref")
    val diffDir = tempDir.newFolder("diff")

    val refFile = File(refDir, "img.png").also { ImageIO.write(solidImage(20, 20, 0xFFFFFFFF.toInt()), "png", it) }
    val newFile =
      File(newDir, "img.png").also {
        val img = solidImage(20, 20, 0xFFFFFFFF.toInt())
        img.setRGB(10, 12, 0xFF000000.toInt())
        ImageIO.write(img, "png", it)
      }

    // 1. MSSIMMatcher -> extracts regions from highlights fallback.
    val mssimResult = ImageVerifier(MSSIMMatcher()).verify(newFile, refFile, File(diffDir, "mssim.png"), tempDir.root)
    assertThat(mssimResult.diffResult).isInstanceOf(ImageDiffer.DiffResult.Different::class.java)
    assertThat(mssimResult.changedPixelCount).isEqualTo(1)
    assertThat(mssimResult.totalPixelCount).isEqualTo(400)
    assertThat(mssimResult.diffRegions?.regions).containsExactly(DiffRegion(10, 12, 11, 13, pixelCount = 1))

    // 2. Custom differ returning all-transparent highlights -> omits contradictory 0/400 changedPixelCount.
    val emptyHighlightsDiffer = ImageDiffer { _, _ ->
      ImageDiffer.DiffResult.Different("Custom diff", BufferedImage(20, 20, BufferedImage.TYPE_INT_ARGB), percentDiff = null)
    }
    val emptyResult = ImageVerifier(emptyHighlightsDiffer).verify(newFile, refFile, File(diffDir, "empty.png"), tempDir.root)
    assertThat(emptyResult.changedPixelCount).isNull()
    assertThat(emptyResult.totalPixelCount).isNull()
    assertThat(emptyResult.diffRegions).isNull()

    // 3. Custom differ returning mismatched highlight dimensions -> omits regions/counts cleanly.
    val mismatchedSizeDiffer = ImageDiffer { _, _ ->
      val wrongSized = solidImage(10, 10, 0xFFFF00FF.toInt())
      ImageDiffer.DiffResult.Different("Custom diff", wrongSized, percentDiff = null)
    }
    val mismatchResult = ImageVerifier(mismatchedSizeDiffer).verify(newFile, refFile, File(diffDir, "mismatch.png"), tempDir.root)
    assertThat(mismatchResult.changedPixelCount).isNull()
    assertThat(mismatchResult.diffRegions).isNull()
  }

  private fun solidImage(width: Int, height: Int, argb: Int): BufferedImage {
    val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until height) {
      for (x in 0 until width) {
        img.setRGB(x, y, argb)
      }
    }
    return img
  }
}
