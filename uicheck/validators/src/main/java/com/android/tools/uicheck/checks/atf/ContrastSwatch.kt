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

import com.android.tools.uicheck.ComponentBounds
import java.awt.image.BufferedImage
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The estimated foreground and background colors of a rendered component and their WCAG 2.1 contrast ratio, like ATF's `ContrastSwatch`
 * computes from the rendered pixels.
 */
internal data class ContrastSwatch(
  private val foregroundRgb: Int,
  private val backgroundRgb: Int,
  val contrastRatio: Double,
) {
  /** The estimated foreground color formatted as `#RRGGBB`. */
  val foregroundHex: String
    get() = String.format(Locale.US, "#%06X", foregroundRgb and 0xFFFFFF)

  /** The estimated background color formatted as `#RRGGBB`. */
  val backgroundHex: String
    get() = String.format(Locale.US, "#%06X", backgroundRgb and 0xFFFFFF)

  /** The contrast ratio with two decimals, for example `"4.50"`. */
  val formattedRatio: String
    get() = formatRatio(contrastRatio)

  companion object {
    /** Alpha values below this threshold are treated as transparent background pixels and skipped when building the histogram. */
    private const val TRANSPARENT_ALPHA_THRESHOLD = 16

    /** Formats [ratio] to two decimal places using US locale formatting. */
    fun formatRatio(ratio: Double): String = String.format(Locale.US, "%.2f", ratio)

    /**
     * Extracts the dominant background color and foreground color in [bounds] of [image] using ATF's `ColorHistogram` unweighted average
     * luminance split (`separateColorsUsingSingleForegroundMethod`), scaling layout-pixel [bounds] into [image] coordinates when
     * `RenderTask.MAX_IMAGE_SIZE` uniformly downscaled the render below [screenWidthPx]x[screenHeightPx].
     *
     * Pixels with `alpha < 16` are excluded. When transparent background pixels are present (`alpha < 16`), semi-transparent anti-aliased
     * edge pixels (`16..254`) are also excluded so blending them onto white cannot synthesize a false border color; otherwise translucent
     * pixels (`16..254`) are composited onto white.
     *
     * Returns `null` when:
     * - [bounds] is not fully inside `[0, screenWidthPx] x [0, screenHeightPx]`,
     * - [bounds] or the downscaled pixel region has width or height under `2px`,
     * - more than half of the sampled pixels are transparent (e.g. a `@Preview` rendered without a background),
     * - the sampled region is a single solid color, or
     * - all sampled colors fall on the same side of (or all equal) the average luminance.
     */
    fun extract(
      image: BufferedImage,
      bounds: ComponentBounds,
      screenWidthPx: Int = image.width,
      screenHeightPx: Int = image.height,
    ): ContrastSwatch? {
      if (bounds.left < 0 || bounds.top < 0 || bounds.right > screenWidthPx || bounds.bottom > screenHeightPx) {
        return null
      }
      val sampledBounds = scaleToImageBounds(bounds, image.width, image.height, screenWidthPx, screenHeightPx)
      val w = sampledBounds.width
      val h = sampledBounds.height
      if (w < 2 || h < 2) return null

      val rawPixels = image.getRGB(sampledBounds.left, sampledBounds.top, w, h, null, 0, w)
      val keptCount = compactOpaqueRgbPixels(rawPixels)
      if (keptCount < 2) return null

      // Sort in place like ATF's ColorHistogram so runs of equal colors can be scanned without
      // boxing or map allocations, and ties naturally go to the lowest RGB value.
      rawPixels.sort(0, keptCount)
      if (rawPixels[0] == rawPixels[keptCount - 1]) return null

      val avgLuminance = averageUniqueLuminance(rawPixels, keptCount)
      return selectContrastSwatch(rawPixels, keptCount, avgLuminance)
    }

    /**
     * Filters [rawPixels] in place to opaque `0xRRGGBB` values and returns how many pixels were kept.
     *
     * Returns `0` when more than half of the sampled pixels are transparent (`alpha < 16`). When any transparent background pixel is
     * present, semi-transparent edge pixels (`16..254`) are also skipped so blending them onto white cannot synthesize a false low-contrast
     * border.
     */
    private fun compactOpaqueRgbPixels(rawPixels: IntArray): Int {
      val transparentCount = rawPixels.count { (it ushr 24) < TRANSPARENT_ALPHA_THRESHOLD }
      if (transparentCount * 2 > rawPixels.size) return 0
      val hasTransparentBackground = transparentCount > 0
      var keptCount = 0
      for (i in rawPixels.indices) {
        val argb = rawPixels[i]
        val alpha = argb ushr 24
        if (alpha < TRANSPARENT_ALPHA_THRESHOLD) continue
        if (hasTransparentBackground && alpha < 255) continue
        rawPixels[keptCount++] = compositeOntoWhite(argb)
      }
      return keptCount
    }

    /**
     * Computes the unweighted average WCAG relative luminance across unique colors in `sortedRgb[0 until count]`, matching ATF's
     * `ColorHistogram.calculateAverageLuminance`.
     *
     * Callers must pass a non-empty sorted prefix (`count > 0`).
     */
    private fun averageUniqueLuminance(sortedRgb: IntArray, count: Int): Double {
      var luminanceSum = 0.0
      var uniqueCount = 0
      var index = 0
      while (index < count) {
        luminanceSum += relativeLuminance(sortedRgb[index])
        uniqueCount++
        index = nextRunEnd(sortedRgb, index, count)
      }
      return luminanceSum / uniqueCount
    }

    /**
     * Splits unique colors in `sortedRgb[0 until count]` around [avgLuminance] using ATF's `separateColorsUsingSingleForegroundMethod`: the
     * most frequent color on each side wins, the more frequent of the two becomes the background, and ties go to the lowest RGB value
     * because runs are scanned in ascending order with a strict `>`.
     */
    private fun selectContrastSwatch(
      sortedRgb: IntArray,
      count: Int,
      avgLuminance: Double,
    ): ContrastSwatch? {
      var lowColor = -1
      var lowFrequency = 0
      var lowLum = 0.0
      var highColor = -1
      var highFrequency = 0
      var highLum = 0.0
      var index = 0
      while (index < count) {
        val rgb = sortedRgb[index]
        val end = nextRunEnd(sortedRgb, index, count)
        val runCount = end - index
        val lum = relativeLuminance(rgb)
        if (lum < avgLuminance) {
          if (runCount > lowFrequency) {
            lowFrequency = runCount
            lowColor = rgb
            lowLum = lum
          }
        } else {
          if (runCount > highFrequency) {
            highFrequency = runCount
            highColor = rgb
            highLum = lum
          }
        }
        index = end
      }
      // Only reachable when every distinct color has the same luminance. ATF keeps its -1 sentinel
      // here, while this returns null.
      if (lowColor == -1 || highColor == -1) return null

      val bgRgb: Int
      val fgRgb: Int
      if (highFrequency > lowFrequency) {
        bgRgb = highColor
        fgRgb = lowColor
      } else {
        bgRgb = lowColor
        fgRgb = highColor
      }
      val rawRatio = (max(lowLum, highLum) + 0.05) / (min(lowLum, highLum) + 0.05)
      return ContrastSwatch(
        foregroundRgb = fgRgb,
        backgroundRgb = bgRgb,
        contrastRatio = (rawRatio * 100.0).roundToInt() / 100.0,
      )
    }

    /** Returns the exclusive end index of the contiguous run in `sortedRgb[0 until count]` equal to `sortedRgb[start]`. */
    private fun nextRunEnd(sortedRgb: IntArray, start: Int, count: Int): Int {
      val rgb = sortedRgb[start]
      var end = start + 1
      while (end < count && sortedRgb[end] == rgb) {
        end++
      }
      return end
    }

    /**
     * Maps layout-pixel [bounds] into [imageWidth]x[imageHeight] screenshot coordinates when `RenderTask.MAX_IMAGE_SIZE` uniformly
     * downscaled the rendered image below [screenWidthPx]x[screenHeightPx], like Layoutlib's `AtfBufferedImage` (which keeps separate x and
     * y scales and truncates, so edges can differ by 1px).
     */
    private fun scaleToImageBounds(
      bounds: ComponentBounds,
      imageWidth: Int,
      imageHeight: Int,
      screenWidthPx: Int,
      screenHeightPx: Int,
    ): ComponentBounds {
      if (imageWidth >= screenWidthPx && imageHeight >= screenHeightPx) return bounds
      val scale = min(imageWidth.toDouble() / screenWidthPx, imageHeight.toDouble() / screenHeightPx)
      return ComponentBounds(
        left = (bounds.left * scale).roundToInt(),
        top = (bounds.top * scale).roundToInt(),
        right = (bounds.right * scale).roundToInt(),
        bottom = (bounds.bottom * scale).roundToInt(),
      )
    }

    /**
     * Returns [argb] as an opaque RGB color, blending translucent (`16..254` alpha) pixels onto white. Needed beyond ATF because preview
     * renders keep alpha where nothing was drawn behind the content, whereas ATF's screenshots are already opaque.
     */
    private fun compositeOntoWhite(argb: Int): Int {
      val a = argb ushr 24
      if (a == 255) return argb and 0xFFFFFF
      val r = (((argb ushr 16) and 0xFF) * a + 255 * (255 - a)) / 255
      val g = (((argb ushr 8) and 0xFF) * a + 255 * (255 - a)) / 255
      val b = ((argb and 0xFF) * a + 255 * (255 - a)) / 255
      return (r shl 16) or (g shl 8) or b
    }

    /** WCAG 2.1 relative luminance for a packed `0xRRGGBB` color. */
    private fun relativeLuminance(rgb: Int): Double =
      0.2126 * channelLuminance((rgb ushr 16) and 0xFF) +
        0.7152 * channelLuminance((rgb ushr 8) and 0xFF) +
        0.0722 * channelLuminance(rgb and 0xFF)

    /** Converts an 8-bit color channel [c] to linear sRGB space. */
    private fun channelLuminance(c: Int): Double {
      val s = c / 255.0
      return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
  }
}
