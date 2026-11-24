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

package com.android.tools.uicheck.checks.atf

import com.android.tools.uicheck.checks.CheckContext
import com.android.tools.uicheck.checks.ComponentTreeCheck
import com.android.tools.uicheck.snapshot.UiCheckIssue
import com.android.tools.visuallint.VisualLintErrorType
import com.android.tools.visuallint.colorblindmode.ColorBlindMode
import com.android.tools.visuallint.colorblindmode.ColorConverter
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt

/**
 * Runs [TextContrastCheck] and [ImageContrastCheck] on the preview as seen with [mode] color blindness and reports their findings as
 * `ATF_COLORBLIND`, like Studio's `VisualLintRenderIssue` does for ATF contrast issues on a color-blind model. [ColorBlindMode.NONE]
 * returns no findings.
 *
 * @property mode the simulated color-vision deficiency to evaluate.
 */
internal class ColorBlindContrastCheck(private val mode: ColorBlindMode) : ComponentTreeCheck {

  /** Runs contrast checks under [mode] on [context]'s rendered image. */
  override fun check(context: CheckContext): List<UiCheckIssue> {
    val simulatedImage = simulateColorBlindness(context.renderedImage, mode) ?: return emptyList()
    return checkSimulated(context, simulatedImage)
  }

  /**
   * Runs [TextContrastCheck] and [ImageContrastCheck] on [simulatedImage] and converts their findings to `ATF_COLORBLIND`.
   *
   * Caller contract: [simulatedImage] must be [simulateColorBlindness] of [context]'s rendered image for [mode]; `context.renderedImage`
   * itself is not read.
   */
  internal fun checkSimulated(context: CheckContext, simulatedImage: BufferedImage): List<UiCheckIssue> {
    val simulatedContext = context.copy(renderedImage = simulatedImage)
    return (TextContrastCheck.check(simulatedContext) + ImageContrastCheck.check(simulatedContext)).map(::createIssueData)
  }

  /** Converts [issue] into an `ATF_COLORBLIND` finding prefixed with [mode]'s display name. */
  private fun createIssueData(issue: UiCheckIssue): UiCheckIssue =
    issue.copy(
      errorType = VisualLintErrorType.ATF_COLORBLIND,
      message = ISSUE_SUMMARY,
      description = "Color contrast check fails for ${mode.displayName} colorblind configuration.<br>${issue.description.orEmpty()}",
    )

  companion object {
    private const val ISSUE_SUMMARY = "Insufficient color contrast for color blind users"
    private const val ALPHA_MASK = 0xFF000000.toInt()

    /**
     * Cached 3D-LUT converters per active mode. Each is warmed up inside this synchronized `lazy` because [ColorConverter] builds its LUTs
     * on first use without synchronization.
     */
    private val CONVERTERS: Map<ColorBlindMode, ColorConverter> by lazy {
      val warmup = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB_PRE)
      ColorBlindMode.entries
        .filter { it != ColorBlindMode.NONE }
        .associateWith { mode -> ColorConverter(mode).also { it.convert(warmup, warmup) } }
    }

    /**
     * Returns a new `TYPE_INT_ARGB` copy of [image] as seen with [mode] color blindness, or `null` for [ColorBlindMode.NONE] or a `null`
     * image. Each pixel keeps its original alpha, so [ContrastSwatch] skips transparent and anti-aliased pixels exactly as it does on
     * [image]; [image] itself is never modified. Unlike Studio, which blends onto white before simulating and returns opaque pixels,
     * translucent colored pixels are simulated before blending, so their contrast can differ slightly.
     */
    internal fun simulateColorBlindness(image: BufferedImage?, mode: ColorBlindMode): BufferedImage? {
      if (mode == ColorBlindMode.NONE || image == null) return null
      val width = image.width
      val height = image.height
      val sourcePixels = IntArray(width * height).also { image.getRGB(0, 0, width, height, it, 0, width) }
      val opaqueScratch = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE)
      return simulateColorBlindness(sourcePixels, width, height, mode, opaqueScratch)
    }

    /**
     * Simulates [mode] color blindness from pre-extracted ARGB [sourcePixels] using a caller-owned [width] x [height] `TYPE_INT_ARGB_PRE`
     * [opaqueScratch] buffer, so multi-mode callers avoid repeating `getRGB` and reallocating scratch buffers per mode. Returns `null` for
     * [ColorBlindMode.NONE]; [sourcePixels] is never modified.
     */
    internal fun simulateColorBlindness(
      sourcePixels: IntArray,
      width: Int,
      height: Int,
      mode: ColorBlindMode,
      opaqueScratch: BufferedImage,
    ): BufferedImage? {
      if (mode == ColorBlindMode.NONE) return null
      // ColorConverter blends translucent pixels onto white and returns opaque pixels, so convert opaque colors and restore alpha after.
      val result = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
      val resultPixels = (result.raster.dataBuffer as DataBufferInt).data
      val opaquePixels = (opaqueScratch.raster.dataBuffer as DataBufferInt).data
      for (i in resultPixels.indices) {
        opaquePixels[i] = sourcePixels[i] or ALPHA_MASK
      }
      CONVERTERS.getValue(mode).convert(opaqueScratch, opaqueScratch)
      for (i in resultPixels.indices) {
        resultPixels[i] = (opaquePixels[i] and ALPHA_MASK.inv()) or (sourcePixels[i] and ALPHA_MASK)
      }
      return result
    }
  }
}
