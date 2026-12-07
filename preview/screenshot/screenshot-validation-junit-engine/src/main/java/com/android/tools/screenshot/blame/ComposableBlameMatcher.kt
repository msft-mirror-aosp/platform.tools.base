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

import com.android.tools.render.common.ComponentBounds
import com.android.tools.render.common.PreviewComponentTree
import kotlin.math.ceil
import kotlin.math.floor

/** A deduplicated Composable blamed for one or more changed diff regions. */
internal data class BlameCulprit(
  val label: String,
  val tier: AttributionTier,
  val changedPixels: Int,
  val matchedRegionCount: Int,
)

/**
 * Maps ranked [DiffRegion]s onto the developer's most specific responsible Composable(s) in a [PreviewComponentTree].
 *
 * Uses exact pixel-hit counts (via a local 2D prefix sum over each diff region when `changedMask` is available) to eliminate false
 * positives on hollow container/border diffs where an untouched inner child sits inside the diff bounding box.
 */
internal object ComposableBlameMatcher {
  const val DEFAULT_MAX_CULPRITS = 5
  private const val MAX_PREFIX_SUM_PIXELS = 8L * 1024 * 1024

  private class CandidateScore(
    val culprit: ResolvedCulprit,
    val hasResolvedSource: Boolean,
    val majorityCoverage: Boolean,
    val culpritArea: Long,
    val culpritDepth: Int,
    val isProjectTier: Boolean,
    val primaryHitScore: Long,
    val overlapArea: Long,
  ) {
    fun isBetterThan(other: CandidateScore): Boolean {
      if (hasResolvedSource != other.hasResolvedSource) return hasResolvedSource
      if (majorityCoverage != other.majorityCoverage) return majorityCoverage
      if (majorityCoverage) {
        if (culpritArea != other.culpritArea) return culpritArea < other.culpritArea
        if (culpritDepth != other.culpritDepth) return culpritDepth > other.culpritDepth
        if (isProjectTier != other.isProjectTier) return isProjectTier
        if (primaryHitScore != other.primaryHitScore) return primaryHitScore > other.primaryHitScore
        return overlapArea > other.overlapArea
      }
      // When neither candidate covers a majority of changed pixels (e.g. shadow/stroke bleed or straddling siblings),
      // prefer the candidate covering the most changed pixels before breaking ties by specificity.
      if (primaryHitScore != other.primaryHitScore) return primaryHitScore > other.primaryHitScore
      if (culpritArea != other.culpritArea) return culpritArea < other.culpritArea
      if (culpritDepth != other.culpritDepth) return culpritDepth > other.culpritDepth
      if (isProjectTier != other.isProjectTier) return isProjectTier
      return overlapArea > other.overlapArea
    }
  }

  private class CulpritAccumulator(
    val label: String,
    var bestTier: AttributionTier,
    var changedPixels: Int = 0,
    var matchedRegionCount: Int = 0,
  )

  private data class RectKey(val left: Int, val top: Int, val right: Int, val bottom: Int)

  private class RegionHitCounter(
    private val region: DiffRegion,
    private val changedMask: BooleanArray,
    private val imageWidth: Int,
  ) {
    private val regionWidth = region.width
    private val regionHeight = region.height
    private val prefix: IntArray? =
      if (regionWidth > 0 && regionHeight > 0 && regionWidth.toLong() * regionHeight.toLong() <= MAX_PREFIX_SUM_PIXELS) {
        val stride = regionWidth + 1
        val table = IntArray(stride * (regionHeight + 1))
        for (ry in 0 until regionHeight) {
          val maskRow = (region.minY + ry) * imageWidth + region.minX
          val prevRow = ry * stride
          val currRow = (ry + 1) * stride
          var rowSum = 0
          for (rx in 0 until regionWidth) {
            if (changedMask[maskRow + rx]) rowSum++
            table[currRow + rx + 1] = table[prevRow + rx + 1] + rowSum
          }
        }
        table
      } else {
        null
      }
    private val fallbackCache: HashMap<RectKey, Int>? = if (prefix == null) HashMap() else null

    fun countHits(interLeft: Int, interTop: Int, interRight: Int, interBottom: Int): Int {
      val p = prefix
      if (p != null) {
        val stride = regionWidth + 1
        val x0 = interLeft - region.minX
        val y0 = interTop - region.minY
        val x1 = interRight - region.minX
        val y1 = interBottom - region.minY
        return p[y1 * stride + x1] - p[y0 * stride + x1] - p[y1 * stride + x0] + p[y0 * stride + x0]
      }
      val key = RectKey(interLeft, interTop, interRight, interBottom)
      return fallbackCache!!.getOrPut(key) {
        var hits = 0
        for (y in interTop until interBottom) {
          val rowOffset = y * imageWidth
          for (x in interLeft until interRight) {
            if (changedMask[rowOffset + x]) hits++
          }
        }
        hits
      }
    }
  }

  /**
   * Matches each region in [diffRegions] against [tree] and returns up to [maxCulprits] deduplicated culprits sorted descending by total
   * changed pixels.
   */
  fun match(
    tree: PreviewComponentTree,
    diffRegions: DiffRegionsResult,
    resolver: UserSourceLocationResolver,
    changedMask: BooleanArray? = null,
    maxCulprits: Int = DEFAULT_MAX_CULPRITS,
  ): List<BlameCulprit> {
    if (diffRegions.regions.isEmpty() || tree.components.isEmpty() || maxCulprits <= 0) {
      return emptyList()
    }

    val annotatedNodes = resolver.annotateTree(tree)
    if (annotatedNodes.isEmpty()) return emptyList()

    val imageWidth = diffRegions.imageWidth
    val imageHeight = diffRegions.imageHeight
    val scale =
      if (tree.width > 0 && tree.height > 0 && imageWidth > 0 && imageHeight > 0) {
        minOf(1.0, imageWidth.toDouble() / tree.width, imageHeight.toDouble() / tree.height)
      } else {
        1.0
      }
    val totalPixels = imageWidth.toLong() * imageHeight.toLong()
    val hasValidMask =
      changedMask != null && imageWidth > 0 && imageHeight > 0 && totalPixels <= Int.MAX_VALUE && changedMask.size >= totalPixels.toInt()

    val accumulators = LinkedHashMap<String, CulpritAccumulator>()

    for (region in diffRegions.regions) {
      val isRegionInBounds =
        region.minX >= 0 &&
          region.minY >= 0 &&
          region.maxX > region.minX &&
          region.maxY > region.minY &&
          region.maxX <= imageWidth &&
          region.maxY <= imageHeight
      val hitCounter = if (hasValidMask && isRegionInBounds) RegionHitCounter(region, changedMask!!, imageWidth) else null
      var best: CandidateScore? = null

      for (annotated in annotatedNodes) {
        val rawBounds = annotated.node.bounds
        if (!isNonEmpty(rawBounds)) continue

        val nodeLeft: Int
        val nodeTop: Int
        val nodeRight: Int
        val nodeBottom: Int
        if (scale == 1.0) {
          nodeLeft = rawBounds.left
          nodeTop = rawBounds.top
          nodeRight = rawBounds.right
          nodeBottom = rawBounds.bottom
        } else {
          nodeLeft = floor(rawBounds.left * scale).toInt().coerceIn(0, imageWidth)
          nodeTop = floor(rawBounds.top * scale).toInt().coerceIn(0, imageHeight)
          nodeRight = ceil(rawBounds.right * scale).toInt().coerceIn(0, imageWidth)
          nodeBottom = ceil(rawBounds.bottom * scale).toInt().coerceIn(0, imageHeight)
          if (nodeRight <= nodeLeft || nodeBottom <= nodeTop) continue
        }

        val interLeft = maxOf(nodeLeft, region.minX)
        val interTop = maxOf(nodeTop, region.minY)
        val interRight = minOf(nodeRight, region.maxX)
        val interBottom = minOf(nodeBottom, region.maxY)
        if (interRight <= interLeft || interBottom <= interTop) continue

        val overlapArea = (interRight - interLeft).toLong() * (interBottom - interTop).toLong()
        val hits: Int
        val majorityCoverage: Boolean
        if (hitCounter != null) {
          hits = hitCounter.countHits(interLeft, interTop, interRight, interBottom)
          if (hits == 0) continue
          majorityCoverage = hits.toLong() * 2L >= region.pixelCount.toLong()
        } else {
          hits = -1
          majorityCoverage = overlapArea * 2L >= region.area
        }

        val culprit = annotated.culprit
        val effectiveCulpritBounds = if (isNonEmpty(culprit.bounds)) culprit.bounds else rawBounds
        val culpritArea =
          (effectiveCulpritBounds.right - effectiveCulpritBounds.left).toLong() *
            (effectiveCulpritBounds.bottom - effectiveCulpritBounds.top).toLong()

        val candidate =
          CandidateScore(
            culprit = culprit,
            hasResolvedSource = culprit.tier != AttributionTier.FRAMEWORK_OR_UNKNOWN,
            majorityCoverage = majorityCoverage,
            culpritArea = culpritArea,
            culpritDepth = culprit.depth,
            isProjectTier = culprit.tier == AttributionTier.USER_PROJECT,
            primaryHitScore = if (hits >= 0) hits.toLong() else overlapArea,
            overlapArea = overlapArea,
          )

        if (best == null || candidate.isBetterThan(best)) {
          best = candidate
        }
      }

      if (best != null) {
        val label = sanitizeSingleLine(best.culprit.formatLabel())
        val acc = accumulators.getOrPut(label) { CulpritAccumulator(label, best.culprit.tier) }
        acc.changedPixels += region.pixelCount
        acc.matchedRegionCount += 1
        if (best.culprit.tier.ordinal < acc.bestTier.ordinal) {
          acc.bestTier = best.culprit.tier
        }
      }
    }

    return accumulators.values
      .sortedWith(
        compareByDescending<CulpritAccumulator> { it.changedPixels }.thenByDescending { it.matchedRegionCount }.thenBy { it.label }
      )
      .take(maxCulprits)
      .map { BlameCulprit(it.label, it.bestTier, it.changedPixels, it.matchedRegionCount) }
  }

  /** Formats ranked culprits as a single-line semicolon-separated summary. */
  fun formatCulprits(culprits: List<BlameCulprit>): String = sanitizeSingleLine(culprits.joinToString("; ") { it.label })

  private fun isNonEmpty(bounds: ComponentBounds): Boolean = bounds.right > bounds.left && bounds.bottom > bounds.top
}

/** Sanitizes a value so it is strictly single-line for stdout-redirected `ReportEntry` output and XML attributes. */
internal fun sanitizeSingleLine(value: String): String = value.replace('\r', ' ').replace('\n', ' ').trim()
