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

import java.awt.image.BufferedImage
import java.util.Locale

/**
 * A rectangular region of changed pixels in image coordinates using inclusive-exclusive bounds `[minX, minY..maxX, maxY]`, matching
 * [com.android.tools.render.common.ComponentBounds].
 */
internal data class DiffRegion(
  val minX: Int,
  val minY: Int,
  val maxX: Int,
  val maxY: Int,
  val pixelCount: Int,
) {
  val width: Int
    get() = maxX - minX

  val height: Int
    get() = maxY - minY

  val area: Long
    get() = width.toLong() * height.toLong()
}

/** Ranked diff bounding boxes extracted from a failing image comparison. */
internal data class DiffRegionsResult(
  val regions: List<DiffRegion>,
  val omittedRegionCount: Int,
  val imageWidth: Int,
  val imageHeight: Int,
  val changedPixelCount: Int,
) {
  /** Formats regions for multi-consumer failure messages using [Locale.US]. */
  fun formatSummary(): String {
    if (regions.isEmpty()) return ""
    return buildString {
      regions.forEachIndexed { index, region ->
        if (index > 0) append("; ")
        append("[${index + 1}] ${region.pixelCount} px at ")
        appendBounds(this, region)
      }
      if (omittedRegionCount > 0) {
        append(" (+$omittedRegionCount more)")
      }
    }
  }

  /** Formats regions as a compact, strictly single-line value for JUnit `ReportEntry` properties. */
  fun formatSingleLine(): String {
    if (regions.isEmpty()) return ""
    return buildString {
      regions.forEachIndexed { index, region ->
        if (index > 0) append("; ")
        append("[${index + 1}] ${region.pixelCount}px ")
        appendBounds(this, region)
      }
      if (omittedRegionCount > 0) {
        append("; +$omittedRegionCount more")
      }
    }
  }

  private fun appendBounds(builder: StringBuilder, region: DiffRegion) {
    builder.append("px=[${region.minX},${region.minY}..${region.maxX},${region.maxY}]")
    if (imageWidth > 0 && imageHeight > 0) {
      val normMinX = region.minX.toDouble() / imageWidth
      val normMinY = region.minY.toDouble() / imageHeight
      val normMaxX = region.maxX.toDouble() / imageWidth
      val normMaxY = region.maxY.toDouble() / imageHeight
      builder.append(String.format(Locale.US, " norm=[%.3f,%.3f..%.3f,%.3f]", normMinX, normMinY, normMaxX, normMaxY))
    }
  }
}

/** Result of extracting diff regions and a changed-pixel mask from an `ImageDiffer.DiffResult.Different.highlights` image. */
internal data class ExtractedHighlightDiff(
  val diffRegions: DiffRegionsResult,
  val changedMask: BooleanArray?,
)

/**
 * Groups changed pixels into ranked, pairwise-disjoint bounding boxes merged within [DEFAULT_MERGE_GAP_PX].
 *
 * Uses strip-collapsed 1D pre-aggregation in O(width) extra working memory: inside any horizontal strip of height `min(gap + 2, height)`,
 * every pair of changed pixels satisfies `|y1 - y2| <= gap + 1`, so the vertical box-merge condition (`b.minY <= a.maxY + gap`) holds
 * automatically. Collapsing each column and merging adjacent columns within `gap` produces exact pre-merged boxes with zero BFS/queue
 * allocation, which are then merged across strips to the exact box-gap closure fixed point.
 */
internal object DiffRegionExtractor {
  const val DEFAULT_MERGE_GAP_PX = 8
  const val DEFAULT_MAX_REGIONS = 5

  private class MutableBox(
    var minX: Int,
    var minY: Int,
    var maxX: Int,
    var maxY: Int,
    var pixelCount: Int,
    var alive: Boolean = true,
  ) {
    fun absorb(other: MutableBox) {
      if (other.minX < minX) minX = other.minX
      if (other.minY < minY) minY = other.minY
      if (other.maxX > maxX) maxX = other.maxX
      if (other.maxY > maxY) maxY = other.maxY
      pixelCount += other.pixelCount
    }

    fun toDiffRegion(): DiffRegion = DiffRegion(minX, minY, maxX, maxY, pixelCount)
  }

  /**
   * Extracts up to [maxRegions] merged bounding boxes from a row-major [changedMask] of size `>= width * height`.
   *
   * Does not mutate [changedMask].
   */
  fun extract(
    changedMask: BooleanArray,
    width: Int,
    height: Int,
    changedPixelCount: Int = -1,
    mergeGapPx: Int = DEFAULT_MERGE_GAP_PX,
    maxRegions: Int = DEFAULT_MAX_REGIONS,
  ): DiffRegionsResult {
    if (width <= 0 || height <= 0 || maxRegions <= 0) {
      return DiffRegionsResult(emptyList(), 0, width.coerceAtLeast(0), height.coerceAtLeast(0), 0)
    }
    val totalPixelsLong = width.toLong() * height.toLong()
    require(totalPixelsLong <= Int.MAX_VALUE && changedMask.size >= totalPixelsLong.toInt()) {
      "changedMask size (${changedMask.size}) is smaller than width * height ($totalPixelsLong)"
    }
    if (changedPixelCount == 0) {
      return DiffRegionsResult(emptyList(), 0, width, height, 0)
    }

    val gap = mergeGapPx.coerceIn(0, maxOf(width, height))
    val stripHeight = minOf(gap.toLong() + 2L, height.toLong()).toInt()
    val colMinY = IntArray(width)
    val colMaxY = IntArray(width)
    val colCount = IntArray(width)
    val boxes = ArrayList<MutableBox>()
    var totalChanged = 0

    var stripY = 0
    while (stripY < height) {
      val yEnd = minOf(stripY + stripHeight, height)
      var stripMinX = width
      var stripMaxX = -1

      for (y in stripY until yEnd) {
        val rowOffset = y * width
        for (x in 0 until width) {
          if (!changedMask[rowOffset + x]) continue
          totalChanged++
          val count = colCount[x]
          if (count == 0) {
            colMinY[x] = y
            colMaxY[x] = y + 1
            colCount[x] = 1
            if (x < stripMinX) stripMinX = x
            if (x > stripMaxX) stripMaxX = x
          } else {
            colMaxY[x] = y + 1
            colCount[x] = count + 1
          }
        }
      }

      if (stripMaxX >= stripMinX) {
        flushStrip(colMinY, colMaxY, colCount, stripMinX, stripMaxX, gap, boxes)
      }
      stripY = yEnd
    }

    if (totalChanged == 0) {
      return DiffRegionsResult(emptyList(), 0, width, height, 0)
    }
    return finalizeRegions(boxes, width, height, totalChanged, gap, maxRegions)
  }

  /**
   * Extracts diff regions and a changed-pixel mask in a single fused pass over an
   * [com.android.tools.screenshot.differ.ImageDiffer.DiffResult.Different.highlights] [BufferedImage].
   *
   * Marks pixels with `alpha > 0 && (r != g || g != b)` (matching both transparent-background magenta and dimmed-grayscale highlights). If
   * an alpha-capable highlights image is monochrome (`r == g == b` on all opaque pixels), falls back to `alpha > 0` reusing the already
   * allocated mask.
   */
  fun extractFromHighlights(
    highlights: BufferedImage,
    mergeGapPx: Int = DEFAULT_MERGE_GAP_PX,
    maxRegions: Int = DEFAULT_MAX_REGIONS,
  ): ExtractedHighlightDiff {
    val width = highlights.width
    val height = highlights.height
    if (width <= 0 || height <= 0 || maxRegions <= 0) {
      return ExtractedHighlightDiff(
        DiffRegionsResult(emptyList(), 0, width.coerceAtLeast(0), height.coerceAtLeast(0), 0),
        null,
      )
    }

    val gap = mergeGapPx.coerceIn(0, maxOf(width, height))
    val stripHeight = minOf(gap.toLong() + 2L, height.toLong()).toInt()
    val rowBuf = IntArray(width)
    val colMinY = IntArray(width)
    val colMaxY = IntArray(width)
    val colCount = IntArray(width)
    val boxes = ArrayList<MutableBox>()
    val mask = BooleanArray(width * height)
    var chromaticCount = 0
    var nonTransparentCount = 0

    var stripY = 0
    while (stripY < height) {
      val yEnd = minOf(stripY + stripHeight, height)
      var stripMinX = width
      var stripMaxX = -1

      for (y in stripY until yEnd) {
        highlights.getRGB(0, y, width, 1, rowBuf, 0, width)
        val rowOffset = y * width
        for (x in 0 until width) {
          val pixel = rowBuf[x]
          if ((pixel ushr 24) != 0) {
            nonTransparentCount++
            val r = (pixel ushr 16) and 0xFF
            val g = (pixel ushr 8) and 0xFF
            val b = pixel and 0xFF
            if (r != g || g != b) {
              mask[rowOffset + x] = true
              chromaticCount++
              val count = colCount[x]
              if (count == 0) {
                colMinY[x] = y
                colMaxY[x] = y + 1
                colCount[x] = 1
                if (x < stripMinX) stripMinX = x
                if (x > stripMaxX) stripMaxX = x
              } else {
                colMaxY[x] = y + 1
                colCount[x] = count + 1
              }
            }
          }
        }
      }

      if (stripMaxX >= stripMinX) {
        flushStrip(colMinY, colMaxY, colCount, stripMinX, stripMaxX, gap, boxes)
      }
      stripY = yEnd
    }

    if (chromaticCount > 0) {
      return ExtractedHighlightDiff(
        finalizeRegions(boxes, width, height, chromaticCount, gap, maxRegions),
        mask,
      )
    }

    if (nonTransparentCount > 0 && highlights.colorModel.hasAlpha()) {
      stripY = 0
      while (stripY < height) {
        val yEnd = minOf(stripY + stripHeight, height)
        var stripMinX = width
        var stripMaxX = -1

        for (y in stripY until yEnd) {
          highlights.getRGB(0, y, width, 1, rowBuf, 0, width)
          val rowOffset = y * width
          for (x in 0 until width) {
            if ((rowBuf[x] ushr 24) != 0) {
              mask[rowOffset + x] = true
              val count = colCount[x]
              if (count == 0) {
                colMinY[x] = y
                colMaxY[x] = y + 1
                colCount[x] = 1
                if (x < stripMinX) stripMinX = x
                if (x > stripMaxX) stripMaxX = x
              } else {
                colMaxY[x] = y + 1
                colCount[x] = count + 1
              }
            }
          }
        }

        if (stripMaxX >= stripMinX) {
          flushStrip(colMinY, colMaxY, colCount, stripMinX, stripMaxX, gap, boxes)
        }
        stripY = yEnd
      }
      return ExtractedHighlightDiff(
        finalizeRegions(boxes, width, height, nonTransparentCount, gap, maxRegions),
        mask,
      )
    }

    return ExtractedHighlightDiff(DiffRegionsResult(emptyList(), 0, width, height, 0), null)
  }

  private fun flushStrip(
    colMinY: IntArray,
    colMaxY: IntArray,
    colCount: IntArray,
    stripMinX: Int,
    stripMaxX: Int,
    gap: Int,
    boxes: MutableList<MutableBox>,
  ) {
    var current: MutableBox? = null
    for (x in stripMinX..stripMaxX) {
      val count = colCount[x]
      if (count == 0) continue
      val cMinY = colMinY[x]
      val cMaxY = colMaxY[x]
      colCount[x] = 0

      if (current != null && x.toLong() <= current.maxX.toLong() + gap.toLong()) {
        current.maxX = x + 1
        if (cMinY < current.minY) current.minY = cMinY
        if (cMaxY > current.maxY) current.maxY = cMaxY
        current.pixelCount += count
      } else {
        val next = MutableBox(x, cMinY, x + 1, cMaxY, count)
        boxes.add(next)
        current = next
      }
    }
  }

  private fun finalizeRegions(
    boxes: MutableList<MutableBox>,
    width: Int,
    height: Int,
    changedPixelCount: Int,
    gap: Int,
    maxRegions: Int,
  ): DiffRegionsResult {
    val merged = mergeNearbyBoxes(boxes, gap)
    merged.sortWith(compareByDescending<MutableBox> { it.pixelCount }.thenBy { it.minY }.thenBy { it.minX })

    val topRegions = merged.take(maxRegions).map { it.toDiffRegion() }
    val omitted = (merged.size - topRegions.size).coerceAtLeast(0)
    return DiffRegionsResult(
      regions = topRegions,
      omittedRegionCount = omitted,
      imageWidth = width,
      imageHeight = height,
      changedPixelCount = changedPixelCount,
    )
  }

  private fun mergeNearbyBoxes(boxes: MutableList<MutableBox>, mergeGapPx: Int): MutableList<MutableBox> {
    if (boxes.size <= 1) return boxes

    // Sort once by minX: since every merge absorbs b (j > i, b.minX >= a.minX) into a, a.minX never decreases
    // and compaction preserves ascending minX order across passes.
    boxes.sortBy { it.minX }
    var active = boxes
    val gap = mergeGapPx.toLong()

    var mergedAny: Boolean
    do {
      mergedAny = false
      val n = active.size
      for (i in 0 until n) {
        val a = active[i]
        if (!a.alive) continue
        var j = i + 1
        while (j < n) {
          val b = active[j]
          if (!b.alive) {
            j++
            continue
          }
          if (b.minX.toLong() > a.maxX.toLong() + gap) {
            break
          }
          if (b.minY.toLong() <= a.maxY.toLong() + gap && a.minY.toLong() <= b.maxY.toLong() + gap) {
            a.absorb(b)
            b.alive = false
            mergedAny = true
          }
          j++
        }
      }
      if (mergedAny) {
        val compacted = ArrayList<MutableBox>(active.size)
        for (box in active) {
          if (box.alive) compacted.add(box)
        }
        active = compacted
      }
    } while (mergedAny && active.size > 1)

    return active
  }
}
