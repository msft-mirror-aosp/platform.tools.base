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

import com.android.tools.uicheck.checks.bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ContrastSwatchTest {

  /** Verifies WCAG 2.1 foreground/background estimation and ratio formatting on light and dark backgrounds. */
  @Test
  fun measuresLightAndDarkBackgrounds() {
    val lightBgImage = solidImage(100, 50).fill(20, 10, 80, 40, BLACK)
    val lightSwatch = ContrastSwatch.extract(lightBgImage, bounds(0, 0, 100, 50))
    assertNotNull(lightSwatch)
    assertEquals("#000000", lightSwatch!!.foregroundHex)
    assertEquals("#FFFFFF", lightSwatch.backgroundHex)
    assertEquals(21.0, lightSwatch.contrastRatio, 0.001)
    assertEquals("21.00", lightSwatch.formattedRatio)

    // Majority dark pixels select lowColor as backgroundRgb and highColor as foregroundRgb.
    val darkBgImage = solidImage(100, 50, argb = BLACK).fill(35, 15, 65, 35, WHITE)
    val darkSwatch = ContrastSwatch.extract(darkBgImage, bounds(0, 0, 100, 50))
    assertNotNull(darkSwatch)
    assertEquals("#FFFFFF", darkSwatch!!.foregroundHex)
    assertEquals("#000000", darkSwatch.backgroundHex)
    assertEquals(21.0, darkSwatch.contrastRatio, 0.001)

    // Equal pixel counts break ties toward lowColor as backgroundRgb (highFrequency > lowFrequency is false).
    val tiedImage = solidImage(10, 10, argb = WHITE).fill(0, 0, 10, 5, BLACK)
    val tiedSwatch = ContrastSwatch.extract(tiedImage, bounds(0, 0, 10, 10))!!
    assertEquals("#FFFFFF", tiedSwatch.foregroundHex)
    assertEquals("#000000", tiedSwatch.backgroundHex)
  }

  /** Verifies that `contrastRatio` rounds to two decimals and uses the linear WCAG sRGB branch for low channel values (`<= 10`). */
  @Test
  fun roundsContrastRatioToTwoDecimals() {
    val image = solidImage(100, 50).fill(20, 10, 80, 40, 0xFF969595.toInt())
    val swatch = ContrastSwatch.extract(image, bounds(0, 0, 100, 50))!!

    assertEquals(2.99, swatch.contrastRatio, 0.0)
    assertEquals("2.99", swatch.formattedRatio)

    // Channel 4 (s = 4/255 <= 0.03928) uses s/12.92 -> 20.50 (gamma branch gives 20.38; treating low values as 0 gives 21.00).
    val darkLinear = solidImage(10, 10).fill(0, 0, 10, 4, 0xFF040404.toInt())
    assertEquals(20.50, ContrastSwatch.extract(darkLinear, bounds(0, 0, 10, 10))!!.contrastRatio, 0.0)
  }

  /** Verifies that `extract` scales layout bounds into downscaled renders and rejects out-of-bounds or sub-2px downscaled regions. */
  @Test
  fun scalesBoundsIntoDownscaledImage() {
    val downscaled = solidImage(100, 100).fill(30, 46, 70, 54, BLACK)

    val swatch = ContrastSwatch.extract(downscaled, bounds(40, 80, 160, 120), screenWidthPx = 200, screenHeightPx = 200)
    assertNotNull(swatch)
    assertEquals("#000000", swatch!!.foregroundHex)
    assertEquals("#FFFFFF", swatch.backgroundHex)
    assertEquals(21.0, swatch.contrastRatio, 0.001)

    // Out-of-bounds layout rect and 2px strips crossing the black/white edge that downscale to 1px all return null.
    assertNull(ContrastSwatch.extract(downscaled, bounds(40, 80, 202, 120), screenWidthPx = 200, screenHeightPx = 200))
    assertNull(ContrastSwatch.extract(downscaled, bounds(60, 80, 62, 120), screenWidthPx = 200, screenHeightPx = 200))
    assertNull(ContrastSwatch.extract(downscaled, bounds(40, 92, 160, 94), screenWidthPx = 200, screenHeightPx = 200))

    // Fractional downscale rounding: bounds(1, 1, 5, 5) * 0.5 rounds to [1, 1, 3, 3) rather than truncating to [0, 0, 2, 2).
    val roundedRightBottom = solidImage(100, 100).fill(2, 2, 3, 3, BLACK)
    assertNotNull(ContrastSwatch.extract(roundedRightBottom, bounds(1, 1, 5, 5), screenWidthPx = 200, screenHeightPx = 200))
    val roundedLeftTop = solidImage(100, 100).fill(0, 0, 1, 1, BLACK)
    assertNull(ContrastSwatch.extract(roundedLeftTop, bounds(1, 1, 5, 5), screenWidthPx = 200, screenHeightPx = 200))

    // Single-axis downscale (100x200 and 200x100 for 200x200 screen) both apply min(xScale, yScale) = 0.5x.
    for (singleAxisDownscaled in listOf(solidImage(100, 200), solidImage(200, 100))) {
      singleAxisDownscaled.fill(30, 46, 70, 54, BLACK)
      assertEquals(
        "#000000",
        ContrastSwatch.extract(singleAxisDownscaled, bounds(40, 80, 160, 120), screenWidthPx = 200, screenHeightPx = 200)!!.foregroundHex,
      )
    }

    // An image larger than the screen keeps bounds unscaled instead of sampling the all white [80, 120) region.
    val larger = solidImage(200, 200).fill(40, 40, 45, 60, BLACK)
    assertEquals(
      "#000000",
      ContrastSwatch.extract(larger, bounds(40, 40, 60, 60), screenWidthPx = 100, screenHeightPx = 100)!!.foregroundHex,
    )
  }

  /** Verifies that a uniform solid-color region returns null. */
  @Test
  fun returnsNullForSolidColor() {
    assertNull(ContrastSwatch.extract(solidImage(100, 50), bounds(0, 0, 100, 50)))
  }

  /** Verifies that bounds completely or partially outside the rendered image dimensions return null. */
  @Test
  fun returnsNullOutsideImage() {
    val image = solidImage(100, 50).fill(0, 0, 50, 50, BLACK)
    val invalidBounds =
      listOf(bounds(200, 200, 300, 300), bounds(-2, 0, 50, 50), bounds(0, -2, 50, 50), bounds(50, 0, 101, 50), bounds(0, 10, 50, 51))
    for (b in invalidBounds) {
      assertNull("$b", ContrastSwatch.extract(image, b))
    }
  }

  /** Verifies that bounds narrower or shorter than 2px return null while an exact 2x2 region extracts a swatch. */
  @Test
  fun returnsNullUnderTwoPixels() {
    val image = solidImage(100, 50).fill(0, 0, 50, 50, BLACK)
    assertNull(ContrastSwatch.extract(image, bounds(49, 0, 50, 50)))
    assertNull(ContrastSwatch.extract(image, bounds(0, 24, 100, 25)))
    assertNotNull(ContrastSwatch.extract(image, bounds(49, 0, 51, 2)))
  }

  /** Verifies that transparent-background previews (majority alpha == 0) return null instead of blending onto white. */
  @Test
  fun returnsNullWhenMostlyTransparent() {
    val transparentBg = solidImage(100, 50, argb = 0x00000000).fill(40, 20, 60, 30, BLACK)
    assertNull(ContrastSwatch.extract(transparentBg, bounds(0, 0, 100, 50)))
  }

  /** Verifies that a semi-transparent chromatic glyph composites onto white per RGB channel and uses WCAG R/G/B luminance weights. */
  @Test
  fun blendsSemiTransparentPixelsOntoWhite() {
    val image = solidImage(100, 50).fill(20, 10, 80, 40, 0x80CC6600.toInt())
    val swatch = ContrastSwatch.extract(image, bounds(0, 0, 100, 50))!!

    assertEquals("#E5B27F", swatch.foregroundHex)
    assertEquals("#FFFFFF", swatch.backgroundHex)
    assertEquals(1.91, swatch.contrastRatio, 0.0)
  }

  /**
   * Verifies that transparent pixels below alpha 16 (such as a dark Wear bezel crop) are skipped rather than composited onto `#FFFFFF`,
   * while `alpha = 16` is composited and `> 50%` transparent still returns `null`.
   */
  @Test
  fun skipsTransparentPixelsBelowThreshold() {
    // 30% transparent, 50% #222222, 20% #333333 -> dark-on-dark contrast without #FFFFFF contamination.
    val bezelImage = solidImage(10, 10, argb = 0x00000000).fill(0, 3, 10, 8, 0xFF222222.toInt()).fill(0, 8, 10, 10, 0xFF333333.toInt())
    val bezelSwatch = ContrastSwatch.extract(bezelImage, bounds(0, 0, 10, 10))!!
    assertEquals("#333333", bezelSwatch.foregroundHex)
    assertEquals("#222222", bezelSwatch.backgroundHex)
    assertEquals(1.26, bezelSwatch.contrastRatio, 0.0)

    // Alpha boundary: alpha 15 is skipped (single opaque color -> null), while alpha 16 is composited onto white.
    val belowThreshold = solidImage(10, 10, argb = 0xFF111111.toInt()).fill(0, 6, 10, 10, 0x0F000000)
    assertNull(ContrastSwatch.extract(belowThreshold, bounds(0, 0, 10, 10)))

    val atThreshold = solidImage(10, 10, argb = 0xFF111111.toInt()).fill(0, 6, 10, 10, 0x10000000)
    val edgeSwatch = ContrastSwatch.extract(atThreshold, bounds(0, 0, 10, 10))!!
    assertEquals("#EFEFEF", edgeSwatch.foregroundHex)
    assertEquals("#111111", edgeSwatch.backgroundHex)

    // 50% transparent passes with the remaining opaque colors, whereas 51% transparent still aborts.
    val halfTransparent = solidImage(10, 10, argb = 0x00000000).fill(0, 5, 10, 8, 0xFF222222.toInt()).fill(0, 8, 10, 10, 0xFF333333.toInt())
    assertNotNull(ContrastSwatch.extract(halfTransparent, bounds(0, 0, 10, 10)))
    halfTransparent.setRGB(0, 5, 0x00000000)
    assertNull(ContrastSwatch.extract(halfTransparent, bounds(0, 0, 10, 10)))

    // Solid dark shape on a transparent canvas with anti-aliased translucent edge pixels (alpha 16..254) returns null instead of
    // synthesizing a false low-contrast border against white.
    val antiAliasedIcon = solidImage(10, 10, argb = 0x00000000).fill(0, 3, 10, 9, 0xFF222222.toInt()).fill(0, 9, 10, 10, 0x80222222.toInt())
    assertNull(ContrastSwatch.extract(antiAliasedIcon, bounds(0, 0, 10, 10)))
  }

  /** Verifies that frequency selection picks the dominant shade on each side of `avgLuminance` rather than the highest-RGB tie order. */
  @Test
  fun selectsDominantColorPerLuminanceBucket() {
    // 42x #DDDDDD and 20x #FFFFFF above avgLuminance; 28x #111111 and 10x #333333 below avgLuminance.
    val image =
      solidImage(10, 10, argb = 0xFFDDDDDD.toInt())
        .fill(0, 0, 10, 2, WHITE)
        .fill(0, 2, 10, 4, 0xFF111111.toInt())
        .fill(0, 4, 8, 5, 0xFF111111.toInt())
        .fill(0, 5, 10, 6, 0xFF333333.toInt())
    val swatch = ContrastSwatch.extract(image, bounds(0, 0, 10, 10))!!

    assertEquals("#111111", swatch.foregroundHex)
    assertEquals("#DDDDDD", swatch.backgroundHex)
  }

  /**
   * Verifies that the luminance split uses ATF's unweighted average across unique colors. A pixel-weighted average (~0.74) would move
   * `#CCCCCC` below the split and return `#CCCCCC` on `#FFFFFF` at `1.61`.
   */
  @Test
  fun usesUnweightedAverageLuminance() {
    // 50x #FFFFFF, 40x #CCCCCC, 10x #000000: the unweighted average (~0.535) keeps #CCCCCC above the split.
    val image = solidImage(10, 10).fill(0, 0, 10, 1, BLACK).fill(0, 1, 10, 5, LIGHT_GRAY)
    val swatch = ContrastSwatch.extract(image, bounds(0, 0, 10, 10))!!

    assertEquals("#000000", swatch.foregroundHex)
    assertEquals("#FFFFFF", swatch.backgroundHex)
    assertEquals(21.0, swatch.contrastRatio, 0.0)
  }

  /**
   * Verifies that equal counts in one luminance bucket go to the lowest RGB value, like ATF's sorted histogram. The higher color comes
   * first in scan order, so a first-seen tie-break would pick it instead.
   */
  @Test
  fun breaksCountTiesTowardLowestRgb() {
    // 20x #222222 then 20x #111111 below avgLuminance, 60x #FFFFFF above.
    val darkTie = solidImage(10, 10).fill(0, 0, 10, 2, 0xFF222222.toInt()).fill(0, 2, 10, 4, 0xFF111111.toInt())
    assertEquals("#111111", ContrastSwatch.extract(darkTie, bounds(0, 0, 10, 10))!!.foregroundHex)

    // 20x #EEEEEE then 20x #DDDDDD above avgLuminance, 60x #000000 below.
    val lightTie = solidImage(10, 10, argb = BLACK).fill(0, 0, 10, 2, 0xFFEEEEEE.toInt()).fill(0, 2, 10, 4, 0xFFDDDDDD.toInt())
    assertEquals("#DDDDDD", ContrastSwatch.extract(lightTie, bounds(0, 0, 10, 10))!!.foregroundHex)
  }
}
