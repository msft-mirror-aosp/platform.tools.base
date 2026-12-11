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

package com.android.tools.screenshot.blame

import com.google.common.truth.Truth.assertThat
import java.awt.image.BufferedImage
import java.util.Locale
import kotlin.random.Random
import org.junit.Test

class DiffRegionExtractorTest {

  @Test
  fun extract_singlePixel_reportsExactBoundsAndDoesNotMutateMask() {
    val width = 100
    val height = 50
    val mask = BooleanArray(width * height)
    mask[20 * width + 10] = true

    val result = DiffRegionExtractor.extract(mask, width, height)

    assertThat(result.changedPixelCount).isEqualTo(1)
    assertThat(result.omittedRegionCount).isEqualTo(0)
    assertThat(result.regions).containsExactly(DiffRegion(10, 20, 11, 21, pixelCount = 1))
    assertThat(result.formatSummary()).isEqualTo("[1] 1 px at px=[10,20..11,21] norm=[0.100,0.400..0.110,0.420]")
    assertThat(result.formatSingleLine()).isEqualTo("[1] 1px px=[10,20..11,21] norm=[0.100,0.400..0.110,0.420]")
    // Caller's mask must remain intact.
    assertThat(mask[20 * width + 10]).isTrue()
  }

  @Test
  fun extract_twoDisjointRegions_sortedDescendingByPixelCount() {
    val width = 100
    val height = 100
    val mask = BooleanArray(width * height)
    fillRect(mask, width, 5, 5, 7, 7) // 4 px
    fillRect(mask, width, 50, 50, 60, 55) // 50 px

    val result = DiffRegionExtractor.extract(mask, width, height)

    assertThat(result.changedPixelCount).isEqualTo(54)
    assertThat(result.omittedRegionCount).isEqualTo(0)
    assertThat(result.regions)
      .containsExactly(
        DiffRegion(50, 50, 60, 55, pixelCount = 50),
        DiffRegion(5, 5, 7, 7, pixelCount = 4),
      )
      .inOrder()
  }

  @Test
  fun extract_nearbyGlyphsWithin8PxGap_mergedIntoSingleRegion() {
    val width = 100
    val height = 40
    val mask = BooleanArray(width * height)
    // Two 3x5 glyph islands separated by an 8px gap: [10..13) and [21..24) -> gap = 21 - 13 = 8px.
    fillRect(mask, width, 10, 10, 13, 15) // 15 px
    fillRect(mask, width, 21, 10, 24, 15) // 15 px
    // A third glyph 9px away from [21..24): [33..36) -> gap = 33 - 24 = 9px (stays separate).
    fillRect(mask, width, 33, 10, 36, 15) // 15 px

    val result = DiffRegionExtractor.extract(mask, width, height)

    assertThat(result.regions)
      .containsExactly(
        DiffRegion(10, 10, 24, 15, pixelCount = 30),
        DiffRegion(33, 10, 36, 15, pixelCount = 15),
      )
      .inOrder()
  }

  @Test
  fun extract_verticallySeparatedXAlignedBoxes_mergesOnlyWithinMergeGap() {
    val width = 40
    val height = 100
    val mask = BooleanArray(width * height)
    // Two X-aligned 5x3 boxes separated vertically by an 8px gap: [10..13) and [21..24) -> gap = 21 - 13 = 8px.
    fillRect(mask, width, 10, 10, 15, 13) // 15 px
    fillRect(mask, width, 10, 21, 15, 24) // 15 px
    // Third box 9px below [21..24): [33..36) -> gap = 33 - 24 = 9px (stays separate).
    fillRect(mask, width, 10, 33, 15, 36) // 15 px

    val result = DiffRegionExtractor.extract(mask, width, height)

    assertThat(result.regions)
      .containsExactly(
        DiffRegion(10, 10, 15, 24, pixelCount = 30),
        DiffRegion(10, 33, 15, 36, pixelCount = 15),
      )
      .inOrder()
  }

  @Test
  fun extract_moreThanFiveRegions_capsAtFiveAndReportsOmittedCount() {
    val width = 300
    val height = 100
    val mask = BooleanArray(width * height)
    // 7 disjoint regions spaced 30px apart with distinct pixel counts 1..7.
    for (i in 0 until 7) {
      val x0 = i * 30
      fillRect(mask, width, x0, 10, x0 + (i + 1), 11)
    }

    val result = DiffRegionExtractor.extract(mask, width, height)

    assertThat(result.regions).hasSize(5)
    assertThat(result.omittedRegionCount).isEqualTo(2)
    assertThat(result.regions.map { it.pixelCount }).containsExactly(7, 6, 5, 4, 3).inOrder()
    assertThat(result.formatSummary()).endsWith(" (+2 more)")
    assertThat(result.formatSingleLine()).endsWith("; +2 more")
    assertThat(result.formatSingleLine()).doesNotContain("\n")
  }

  @Test
  fun extract_fullScreenLargeDiff_doesNotOverflowStack() {
    val width = 600
    val height = 600
    val mask = BooleanArray(width * height) { true }

    val result = DiffRegionExtractor.extract(mask, width, height, changedPixelCount = width * height)

    assertThat(result.regions).containsExactly(DiffRegion(0, 0, width, height, pixelCount = width * height))
    assertThat(result.omittedRegionCount).isEqualTo(0)
  }

  @Test
  fun extract_highFragmentationCheckerboard_collapsesIntoSingleRegion() {
    val width = 120
    val height = 120
    val mask = BooleanArray(width * height)
    var count = 0
    // Every 2nd pixel in x and y -> 3600 isolated 1px pixels,
    // all within mergeGapPx=8 of neighbors -> collapses into 1 bounding box.
    for (y in 0 until height step 2) {
      for (x in 0 until width step 2) {
        mask[y * width + x] = true
        count++
      }
    }

    val result = DiffRegionExtractor.extract(mask, width, height, changedPixelCount = count)

    assertThat(result.regions).containsExactly(DiffRegion(0, 0, 119, 119, pixelCount = count))
  }

  @Test
  fun extractFromHighlights_chromaticAndMonochromeFallbacks() {
    // 1. Chromatic highlights over dimmed grayscale background (non-gray pixels only).
    val chromatic = BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until 40) {
      for (x in 0 until 40) {
        chromatic.setRGB(x, y, 0xFF808080.toInt()) // Opaque gray background
      }
    }
    chromatic.setRGB(12, 14, 0xFFFF00FF.toInt()) // Magenta highlight
    chromatic.setRGB(13, 14, 0xFFFF64FF.toInt())

    val chromaticResult = DiffRegionExtractor.extractFromHighlights(chromatic)
    assertThat(chromaticResult.diffRegions.changedPixelCount).isEqualTo(2)
    assertThat(chromaticResult.diffRegions.regions).containsExactly(DiffRegion(12, 14, 14, 15, pixelCount = 2))
    val chromaticMask = requireNotNull(chromaticResult.changedMask)
    assertThat(chromaticMask.count { it }).isEqualTo(2)
    assertThat(chromaticMask[14 * 40 + 12]).isTrue()
    assertThat(chromaticMask[14 * 40 + 13]).isTrue()
    assertThat(chromaticMask[0]).isFalse()

    // 2. Monochrome custom differ highlights (opaque white on transparent background).
    val monochrome = BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB)
    monochrome.setRGB(5, 6, 0xFFFFFFFF.toInt())

    val monoResult = DiffRegionExtractor.extractFromHighlights(monochrome)
    assertThat(monoResult.diffRegions.changedPixelCount).isEqualTo(1)
    assertThat(monoResult.diffRegions.regions).containsExactly(DiffRegion(5, 6, 6, 7, pixelCount = 1))
    val monoMask = requireNotNull(monoResult.changedMask)
    assertThat(monoMask.count { it }).isEqualTo(1)
    assertThat(monoMask[6 * 40 + 5]).isTrue()
    assertThat(monoMask[0]).isFalse()

    // 3. All-transparent highlights -> empty regions and null mask.
    val transparent = BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB)
    val transparentResult = DiffRegionExtractor.extractFromHighlights(transparent)
    assertThat(transparentResult.diffRegions.changedPixelCount).isEqualTo(0)
    assertThat(transparentResult.diffRegions.regions).isEmpty()
    assertThat(transparentResult.changedMask).isNull()

    // 4. Alpha-less monochrome highlight (TYPE_INT_RGB black image) -> empty regions and null mask
    //    (must not treat 100% of opaque gray/black pixels as changed).
    val alphaLessBlack = BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB)
    val alphaLessResult = DiffRegionExtractor.extractFromHighlights(alphaLessBlack)
    assertThat(alphaLessResult.diffRegions.changedPixelCount).isEqualTo(0)
    assertThat(alphaLessResult.diffRegions.regions).isEmpty()
    assertThat(alphaLessResult.changedMask).isNull()
  }

  @Test
  fun formatSummary_isLocaleIndependent() {
    val defaultLocale = Locale.getDefault()
    try {
      Locale.setDefault(Locale.GERMANY)
      val mask = BooleanArray(100)
      mask[15] = true
      val result = DiffRegionExtractor.extract(mask, 10, 10)
      assertThat(result.formatSummary()).contains("norm=[0.500,0.100..0.600,0.200]")
      assertThat(result.formatSingleLine()).contains("norm=[0.500,0.100..0.600,0.200]")
    } finally {
      Locale.setDefault(defaultLocale)
    }
  }

  @Test
  fun extract_hugeAndNegativeMergeGaps_handledWithoutOverflow() {
    val width = 50
    val height = 40
    val mask = BooleanArray(width * height)
    fillRect(mask, width, 1, 2, 4, 5) // 9 px
    fillRect(mask, width, 45, 35, 49, 39) // 16 px

    val mergedAll = DiffRegionExtractor.extract(mask, width, height, mergeGapPx = Int.MAX_VALUE)
    assertThat(mergedAll.regions).containsExactly(DiffRegion(1, 2, 49, 39, pixelCount = 25))

    val negativeGap = DiffRegionExtractor.extract(mask, width, height, mergeGapPx = -5)
    val zeroGap = DiffRegionExtractor.extract(mask, width, height, mergeGapPx = 0)
    assertThat(negativeGap).isEqualTo(zeroGap)
  }

  @Test
  fun extract_matchesReferenceBfsAcrossRandomShapesAndGaps() {
    val rng = Random(42)
    val gaps = intArrayOf(0, 1, 8, 16)
    for (caseIndex in 0 until 80) {
      val width = if (caseIndex < 8) 1 + rng.nextInt(5) else 8 + rng.nextInt(56)
      val height = if (caseIndex < 8) 1 + rng.nextInt(5) else 8 + rng.nextInt(56)
      val mask = BooleanArray(width * height)
      when (caseIndex % 5) {
        0 -> {
          repeat(1 + rng.nextInt(maxOf(2, width * height / 10))) {
            mask[rng.nextInt(mask.size)] = true
          }
        }
        1 -> {
          repeat(1 + rng.nextInt(5)) {
            val x0 = rng.nextInt(width)
            val y0 = rng.nextInt(height)
            val x1 = minOf(width, x0 + 1 + rng.nextInt(maxOf(1, width / 2)))
            val y1 = minOf(height, y0 + 1 + rng.nextInt(maxOf(1, height / 2)))
            val hollow = rng.nextBoolean()
            for (y in y0 until y1) {
              for (x in x0 until x1) {
                if (!hollow || x == x0 || x == x1 - 1 || y == y0 || y == y1 - 1) {
                  mask[y * width + x] = true
                }
              }
            }
          }
        }
        2 -> {
          for (y in 0 until height) {
            for (x in 0 until width) {
              if ((x + y) % 2 == 0) mask[y * width + x] = true
            }
          }
        }
        3 -> {
          val stepX = 1 + rng.nextInt(4)
          val stepY = 1 + rng.nextInt(4)
          for (y in 0 until height step stepY) {
            for (x in 0 until width step stepX) {
              mask[y * width + x] = true
            }
          }
        }
        else -> {
          val p = 0.25 + rng.nextDouble() * 0.5
          for (i in mask.indices) {
            if (rng.nextDouble() < p) mask[i] = true
          }
        }
      }

      val maxRegions = if (caseIndex % 2 == 0) 5 else 2
      for (gap in gaps) {
        val actual = DiffRegionExtractor.extract(mask, width, height, mergeGapPx = gap, maxRegions = maxRegions)
        val expected = referenceBfsExtract(mask, width, height, gap, maxRegions)
        assertThat(actual).isEqualTo(expected)
      }
    }
  }

  private fun referenceBfsExtract(
    mask: BooleanArray,
    width: Int,
    height: Int,
    mergeGapPx: Int,
    maxRegions: Int,
  ): DiffRegionsResult {
    val visited = BooleanArray(width * height)
    val boxes = mutableListOf<IntArray>()
    val queue = ArrayDeque<Int>()
    var totalChanged = 0
    for (sy in 0 until height) {
      for (sx in 0 until width) {
        val sIdx = sy * width + sx
        if (!mask[sIdx] || visited[sIdx]) continue
        visited[sIdx] = true
        queue.addLast(sIdx)
        var minX = sx
        var minY = sy
        var maxX = sx + 1
        var maxY = sy + 1
        var count = 0
        while (queue.isNotEmpty()) {
          val idx = queue.removeFirst()
          count++
          totalChanged++
          val cx = idx % width
          val cy = idx / width
          if (cx < minX) minX = cx
          if (cy < minY) minY = cy
          if (cx + 1 > maxX) maxX = cx + 1
          if (cy + 1 > maxY) maxY = cy + 1
          for (ny in maxOf(0, cy - 1)..minOf(height - 1, cy + 1)) {
            for (nx in maxOf(0, cx - 1)..minOf(width - 1, cx + 1)) {
              val nIdx = ny * width + nx
              if (mask[nIdx] && !visited[nIdx]) {
                visited[nIdx] = true
                queue.addLast(nIdx)
              }
            }
          }
        }
        boxes.add(intArrayOf(minX, minY, maxX, maxY, count))
      }
    }
    var changed = true
    while (changed) {
      changed = false
      var i = 0
      while (i < boxes.size) {
        var j = i + 1
        while (j < boxes.size) {
          val a = boxes[i]
          val b = boxes[j]
          if (b[0] <= a[2] + mergeGapPx && a[0] <= b[2] + mergeGapPx && b[1] <= a[3] + mergeGapPx && a[1] <= b[3] + mergeGapPx) {
            a[0] = minOf(a[0], b[0])
            a[1] = minOf(a[1], b[1])
            a[2] = maxOf(a[2], b[2])
            a[3] = maxOf(a[3], b[3])
            a[4] += b[4]
            boxes.removeAt(j)
            changed = true
          } else {
            j++
          }
        }
        i++
      }
    }
    boxes.sortWith(compareByDescending<IntArray> { it[4] }.thenBy { it[1] }.thenBy { it[0] })
    val top = boxes.take(maxRegions).map { DiffRegion(it[0], it[1], it[2], it[3], it[4]) }
    return DiffRegionsResult(top, (boxes.size - top.size).coerceAtLeast(0), width, height, totalChanged)
  }

  private fun fillRect(mask: BooleanArray, width: Int, x0: Int, y0: Int, x1: Int, y1: Int) {
    for (y in y0 until y1) {
      for (x in x0 until x1) {
        mask[y * width + x] = true
      }
    }
  }
}
