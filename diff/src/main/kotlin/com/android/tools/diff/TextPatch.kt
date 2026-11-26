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
package com.android.tools.diff

import kotlin.math.abs

/** Maximum edit distance (in lines) the Myers engine searches for within a single bisected region before giving up on a minimal script. */
internal const val MAX_MYERS_EDIT_DISTANCE = 10_000

/** The algorithmic engine used to compute diffs. */
enum class DiffAlgorithm {
  /** Standard dynamic programming LCS (Longest Common Subsequence) exact matching. O(NM). */
  LCS,

  /**
   * High-performance Myers' edit-graph shortest edit path algorithm (linear-space variant). O((N+M) * min(D, [MAX_MYERS_EDIT_DISTANCE]))
   * time, O(N+M) space. Regions whose edit distance exceeds [MAX_MYERS_EDIT_DISTANCE] lines receive a correct but non-minimal script.
   */
  MYERS,
}

/**
 * A mathematical representation of a patch consisting of multiple [DiffChunk]s.
 *
 * This class is a self-contained, zero-dependency diffing and patching engine. It provides robust cross-platform operations (standardizing
 * line terminators to LF in memory while preserving binary-exact line endings for output) and advanced features like renumbering,
 * state-merging squashes, and fuzzy re-anchoring.
 *
 * @property chunks The sorted, non-overlapping contiguous blocks of changes in this patch.
 */
data class TextPatch internal constructor(val chunks: List<DiffChunk>) {
  init {
    for (i in 0 until chunks.size - 1) {
      val current = chunks[i]
      val next = chunks[i + 1]
      require(current.oldStart + current.oldLength <= next.oldStart) {
        "Chunks must be non-overlapping. Overlap detected between: $current and $next"
      }
    }
  }

  /** Formats all chunks in this patch into standard Unified Diff hunk representations. */
  fun toUnifiedString(): String = chunks.joinToString("\n") { it.toUnifiedString() }

  /** The total number of lines added by this patch. */
  val linesAdded: Int
    get() = chunks.sumOf { chunk -> chunk.lines.count { it.type == LineType.ADDED } }

  /** The total number of lines removed by this patch. */
  val linesRemoved: Int
    get() = chunks.sumOf { chunk -> chunk.lines.count { it.type == LineType.REMOVED } }

  /** Returns true if this patch contains no changes. */
  fun isEmpty(): Boolean = chunks.isEmpty()

  /**
   * Applies this patch to the given [source] text, returning the patched string.
   *
   * **Algorithmic Details (High-Performance $O(N)$ Linear reconstruction):**
   * - Reconstructs the patched document in a **single, forward-pass scan** over the original lines.
   * - This completely avoids memory-intensive array element shifting copy loops (which would result in O(N*K) complexity), reducing the
   *   complexity to strict linear $O(N)$.
   * - Pre-allocates the exact capacity of the output list buffer to prevent internal resizing.
   * - Verification is done strictly on line content (ignoring line terminators), enabling cross-platform context matching, but the output
   *   text preserves the binary-exact terminators specified in the patch.
   *
   * @throws IllegalArgumentException if the original text is shorter than expected or if there is a context mismatch.
   */
  fun apply(source: String): String {
    if (isEmpty()) return source
    val originalLines = source.splitWithLineSeparators()

    // Constructor guarantees chunks are already sorted in forward order

    // Pre-allocate output buffer with the exact expected capacity to prevent internal list resizing
    val resultList = ArrayList<String>(originalLines.size + linesAdded - linesRemoved)
    var sourceIdx = 0

    for (chunk in chunks) {
      val startIdx = chunk.oldStart - 1
      require(startIdx in sourceIdx..originalLines.size) {
        "Invalid chunk start: ${chunk.oldStart} (overlaps with previous chunks or out of bounds)."
      }

      // Copy unmodified preceding context lines directly from the original document
      while (sourceIdx < startIdx) {
        resultList.add(originalLines[sourceIdx])
        sourceIdx++
      }

      // Extract context lines (excluding additions)
      val expectedContext = chunk.lines.filter { it.type != LineType.ADDED }.map { it.text }
      val actualContext = originalLines.drop(sourceIdx).take(chunk.oldLength).map { it.removeSuffix("\n").removeSuffix("\r") }

      require(actualContext.size == chunk.oldLength) { "Original text shorter than expected by patch at line ${chunk.oldStart}." }

      require(expectedContext == actualContext) {
        "Patch context mismatch at line ${chunk.oldStart}. Expected: $expectedContext, but was: $actualContext"
      }

      // Inject new replacement lines and advance the source index past the replaced old block
      val newLines = chunk.lines.filter { it.type != LineType.REMOVED }.map { it.text + it.separator.value }
      resultList.addAll(newLines)
      sourceIdx += chunk.oldLength
    }

    // Copy any remaining unmodified trailing context lines up to the end of the original document
    while (sourceIdx < originalLines.size) {
      resultList.add(originalLines[sourceIdx])
      sourceIdx++
    }

    return resultList.joinToString("")
  }

  /** Returns a new [TextPatch] that reverses all changes in this patch. */
  fun invert(): TextPatch = create(chunks.map { it.invert() })

  /** Returns a new [TextPatch] where all line numbers are shifted by the given [delta]. */
  fun renumbered(delta: Int): TextPatch = TextPatch(chunks.map { it.renumbered(delta) })

  /**
   * Represents an atomic, single-line operation inside a chunk, carrying absolute coordinates in both the original and new document spaces.
   *
   * Unified with the internal diff line representation to prevent redundant allocations.
   *
   * @property type The change operation type (CONTEXT, ADDED, REMOVED).
   * @property text The line content without the prefix and terminator.
   * @property separator The preserved line ending terminator sequence.
   */
  private fun TextPatch.toSingleLineDiffChunks(): List<SingleLineDiffChunk> {
    val singleChunks = mutableListOf<SingleLineDiffChunk>()
    for (chunk in chunks) {
      var currentOld = chunk.oldStart
      var currentNew = chunk.newStart
      for (line in chunk.lines) {
        when (line.type) {
          LineType.CONTEXT -> {
            singleChunks.add(SingleLineDiffChunk(line.type, line.text, line.separator, currentOld, 1, currentNew, 1))
            currentOld++
            currentNew++
          }
          LineType.REMOVED -> {
            singleChunks.add(SingleLineDiffChunk(line.type, line.text, line.separator, currentOld, 1, currentNew, 0))
            currentOld++
          }
          LineType.ADDED -> {
            singleChunks.add(SingleLineDiffChunk(line.type, line.text, line.separator, currentOld, 0, currentNew, 1))
            currentNew++
          }
        }
      }
    }
    return singleChunks
  }

  private fun reconstruct(flattened: List<SingleLineDiffChunk>): List<DiffChunk> {
    if (flattened.isEmpty()) return emptyList()

    val ret = mutableListOf<DiffChunk>()
    val first = flattened[0]
    var oldStart = first.oldStart
    var oldLength = first.oldLength
    var newStart = first.newStart
    var newLength = first.newLength

    var lines = mutableListOf(DiffLine(first.type, first.text, first.separator))

    for (ix in 1..flattened.lastIndex) {
      val line = flattened[ix]
      // GRACEFUL OVERLAPPING EDITS MERGING:
      // During squash composition, patch 2 may insert or edit lines directly inside the coordinate
      // bounds modified by patch 1. This yields overlapping intermediate coordinates (where the
      // flat line change falls strictly inside the current chunk bounds: line.oldStart <= oldStart + oldLength).
      //
      // Instead of starting a new chunk (which would result in mathematically overlapping DiffChunks
      // and crash the platform constructor), we gracefully merge the overlapping change into the
      // current chunk, dynamically expanding its coordinate oldLength and newLength bounds to keep
      // the patch structure unified and non-overlapping.
      if (line.oldStart >= oldStart && line.oldStart <= oldStart + oldLength) {
        oldLength = maxOf(oldLength, line.oldStart + line.oldLength - oldStart)
        newLength += line.newLength
        lines.add(DiffLine(line.type, line.text, line.separator))
      } else {
        ret.add(DiffChunk(oldStart, oldLength, newStart, newLength, lines))
        oldStart = line.oldStart
        oldLength = line.oldLength
        newStart = line.newStart
        newLength = line.newLength
        lines = mutableListOf(DiffLine(line.type, line.text, line.separator))
      }
    }
    ret.add(DiffChunk(oldStart, oldLength, newStart, newLength, lines))
    return ret
  }

  /**
   * Combines this patch with [other], assuming [other] is a patch that applies to the result of applying this patch.
   *
   * **Algorithmic Details (High Performance $O(N)$ Squash):** Instead of applying both patches functionally and diffing again (which is an
   * $O(N^2)$ LCS operation), this squash uses a single-pass state merging algorithm:
   * 1. Both patches are flattened into atomic one-line operations (`SingleDiffChunk`) carrying absolute coordinate positions.
   * 2. Two pointers (`ix1`, `ix2`) traverse the flattened lists in parallel, merging operations on overlapping lines while maintaining
   *    correct source/destination document offsets.
   * 3. Context-only chunks (redundant chunks where edits cancel out completely) are filtered out before reconstruction, yielding
   *    standard-compliant minimal patches.
   *
   * @throws IllegalStateException if the patches have conflicting changes on overlapping lines.
   */
  fun squash(other: TextPatch): TextPatch {
    if (this.isEmpty()) return other
    if (other.isEmpty()) return this

    val flat1 = this.toSingleLineDiffChunks()
    val flat2 = other.toSingleLineDiffChunks()

    val squashed = mutableListOf<SingleLineDiffChunk>()

    var ix1 = 0
    var ix2 = 0
    var source = 1
    var dest = 1

    while (true) {
      if (ix1 < flat1.size && (ix2 >= flat2.size || flat1[ix1].isStrictlyBefore(flat2[ix2]))) {
        // Case 1: Operation in flat1 is strictly before flat2 starts or flat2 doesn't consume it yet.
        // Push flat1 operation to the destination coordinate space.
        // tracks 'source' (original space cursor) and 'dest' (intermediate space cursor).
        val line1 = flat1[ix1]
        val skipped = line1.oldStart - source
        source += skipped
        dest += skipped
        squashed.add(SingleLineDiffChunk(line1.type, line1.text, line1.separator, line1.oldStart, line1.oldLength, dest, line1.newLength))
        source += line1.oldLength
        dest += line1.newLength
        ix1++
      } else if (
        ix2 < flat2.size &&
          (ix1 >= flat1.size ||
            flat1[ix1].newStart > flat2[ix2].oldStart ||
            (flat1[ix1].newStart == flat2[ix2].oldStart && flat1[ix1].newLength > flat2[ix2].oldLength))
      ) {
        // Case 2: Operation in flat2 is strictly after flat1 finished or flat1 doesn't output to it.
        // Pull flat2 operation directly from the intermediate document to the final coordinates.
        val line2 = flat2[ix2]
        // Note: line2.newStart and dest track final document space (Case 2).
        // Hence we compute skipped gap in the final space. (Contrast with Case 1 which tracks original space).
        val skipped = line2.newStart - dest
        source += skipped
        dest += skipped
        squashed.add(SingleLineDiffChunk(line2.type, line2.text, line2.separator, source, line2.oldLength, line2.newStart, line2.newLength))
        source += line2.oldLength
        dest += line2.newLength
        ix2++
      } else if (ix1 < flat1.size && ix2 < flat2.size) {
        // Case 3: Overlapping operations on the same intermediate line. Merge them.
        val line1 = flat1[ix1]
        val line2 = flat2[ix2]
        val skipped = line1.oldStart - source
        source += skipped + line1.oldLength
        dest += skipped + line2.newLength

        // Safety Check: Patches must have consistent views of the intermediate text!
        check(line1.text == line2.text && line1.separator == line2.separator) {
          "Patches are not compatible for squash. Expected: [${line1.text}${line1.separator.value}], but was: [${line2.text}${line2.separator.value}]"
        }

        line1.merge(line2)?.let(squashed::add)
        ix1++
        ix2++
      } else {
        break
      }
    }

    val result = create(reconstruct(squashed))
    // Critical: Filter out any chunks that only contain unmodified context (edits canceled out)
    val activeChunks = result.chunks.filter { chunk -> chunk.lines.any { it.type != LineType.CONTEXT } }
    return create(activeChunks)
  }

  /**
   * Attempts to repair this patch by fuzzily matching its chunks against the given [sourceLines].
   *
   * This is useful for re-anchoring patches generated by LLMs that may have used outdated context or made minor formatting changes.
   *
   * **Strict All-or-None Failure Semantics:**
   * - If *every* chunk in this patch is successfully re-anchored fuzily, returns the repaired [TextPatch].
   * - If *any single* chunk fails to anchor cleanly, the entire repair operation fails immediately and returns `null`.
   *
   * **Algorithmic Details & Constraints:**
   * - Chunks are repaired and re-anchored independently using two-tier sliding window searches ([perfectRepair] and then [fuzzyRepair] if
   *   exact match fails).
   * - The resulting repaired chunks are deduplicated and **renumbered sequentially** top-to-bottom. We use an adjusting `offset`
   *   accumulator to update coordinate positions to prevent overlap.
   * - **Fuzzy Collision Constraint:** Because chunks are repaired independently, if the source document has mutated so severely that two
   *   repaired chunks end up shifting onto the same lines or overlapping, the `TextPatch` constructor validation will fail, throwing an
   *   [IllegalArgumentException]. Callers should handle this exception as an indication that the document has drifted beyond repairable
   *   bounds.
   *
   * @param sourceLines The line sequence of the document to anchor edits against.
   * @return A repaired [TextPatch] if all hunks successfully re-anchored fuzily, or `null` if any single hunk failed to repair.
   */
  fun repair(sourceLines: List<String>): TextPatch? {
    val repairedChunks = mutableListOf<DiffChunk>()

    for (chunk in chunks) {
      val repaired =
        chunk.perfectRepair(sourceLines)
          ?: chunk.fuzzyRepair(sourceLines)
          ?: return null // Fail fast and return null immediately if any chunk fails to re-anchor!
      repairedChunks.add(repaired)
    }

    val unique = repairedChunks.distinct()
    val renumbered = mutableListOf<DiffChunk>()
    var offset = 0
    unique
      .sortedBy { it.oldStart }
      .forEach { chunk ->
        val oldStart = chunk.oldStart
        val oldLength = chunk.oldLength
        val newLength = chunk.newLength
        renumbered.add(DiffChunk(oldStart, oldLength, oldStart + offset, newLength, chunk.lines))
        offset += newLength - oldLength
      }

    return TextPatch(renumbered)
  }

  companion object {
    /**
     * Constructs a [TextPatch] by automatically sorting the given [chunks] and validating that they do not overlap.
     *
     * @throws IllegalArgumentException if overlapping chunks are detected.
     */
    fun create(chunks: List<DiffChunk>): TextPatch {
      val sorted = chunks.sortedBy { it.oldStart }
      return TextPatch(sorted)
    }

    /** Exposes standard, pre-configured [lineMatcher] strategies for fuzzy or customized diffing. */
    object LineMatchers {
      /** Strict exact comparison (including binary-exact line endings). */
      val EXACT: (String, String) -> Boolean = { a, b -> a == b }

      /** Trims leading/trailing whitespace and ignores line endings during comparison. */
      val IGNORE_WHITESPACE: (String, String) -> Boolean = { a, b -> a.trim() == b.trim() }

      /** Matches if the Levenshtein edit distance (ignoring line endings) is within [maxDistance]. */
      fun levenshtein(maxDistance: Int): (String, String) -> Boolean {
        require(maxDistance >= 0) { "maxDistance must be non-negative: $maxDistance" }
        return { a, b ->
          val cleanA = a.removeSuffix("\n").removeSuffix("\r")
          val cleanB = b.removeSuffix("\n").removeSuffix("\r")
          levenshteinDistance(cleanA, cleanB) <= maxDistance
        }
      }
    }

    /**
     * Calculates the Levenshtein edit distance between two strings using standard O(NM) DP matrix.
     *
     * Measures the minimum number of single-character edits (insertions, deletions, or substitutions) required to transform string [a] into
     * string [b].
     */
    fun levenshteinDistance(a: String, b: String): Int {
      val n = a.length
      val m = b.length
      if (n == 0) return m
      if (m == 0) return n

      // Optimize allocation by ensuring the shorter string is used for array sizing
      val (shorter, longer) = if (n < m) Pair(a, b) else Pair(b, a)
      val sLen = shorter.length
      val lLen = longer.length

      var prevRow = IntArray(sLen + 1) { it }
      var currRow = IntArray(sLen + 1)

      for (i in 1..lLen) {
        currRow[0] = i
        for (j in 1..sLen) {
          val cost = if (longer[i - 1] == shorter[j - 1]) 0 else 1
          currRow[j] =
            minOf(
              prevRow[j] + 1, // Deletion
              currRow[j - 1] + 1, // Insertion
              prevRow[j - 1] + cost, // Substitution
            )
        }
        // Swap row references directly to avoid allocating new arrays in the loop
        val temp = prevRow
        prevRow = currRow
        currRow = temp
      }
      return prevRow[sLen]
    }

    /**
     * Computes a [TextPatch] representing the difference between [before] and [after] texts.
     *
     * **Memory Note:** The default [DiffAlgorithm.LCS] engine utilizes **Hirschberg's divide-and-conquer algorithm** under the hood,
     * optimizing memory footprint to linear $O(\min(N, M))$ space. This makes it highly memory-safe and completely prevents
     * OutOfMemoryErrors even on extremely large files (e.g., 10k+ lines) where standard LCS would allocate massive matrices.
     *
     * @param contextLines The number of unchanged context lines to keep around edits in each chunk.
     * @param algorithm The diffing algorithm engine to use ([DiffAlgorithm.LCS] or [DiffAlgorithm.MYERS]).
     * @param lineMatcher The comparison strategy to determine if two lines match (defaults to [LineMatchers.EXACT]).
     */
    fun compute(
      before: String,
      after: String,
      contextLines: Int = 3,
      algorithm: DiffAlgorithm = DiffAlgorithm.LCS,
      lineMatcher: (String, String) -> Boolean = LineMatchers.EXACT,
    ): TextPatch =
      computeWith(before, after, contextLines) { beforeLines, afterLines ->
        when (algorithm) {
          DiffAlgorithm.LCS -> diffLinesLcs(beforeLines, afterLines, lineMatcher)
          DiffAlgorithm.MYERS -> myersDiff(beforeLines, afterLines, lineMatcher)
        }
      }

    /** Splits [before] and [after] into lines, diffs them with [engine], and groups the result into chunks with [contextLines]. */
    private inline fun computeWith(
      before: String,
      after: String,
      contextLines: Int,
      engine: (List<String>, List<String>) -> List<DiffLine>,
    ): TextPatch {
      val beforeLines = if (before.isEmpty()) emptyList() else before.splitWithLineSeparators()
      val afterLines = if (after.isEmpty()) emptyList() else after.splitWithLineSeparators()
      return TextPatch(DiffChunk.createChunks(engine(beforeLines, afterLines), contextLines))
    }

    /** Creates a [TextPatch] that represents the binary-exact creation of a file with the given [content]. */
    fun forFileCreation(content: String): TextPatch {
      val lines = content.splitWithLineSeparators()
      val diffLines = lines.map { DiffLine.fromRawLine(it, LineType.ADDED) }
      return TextPatch(listOf(DiffChunk(1, 0, 1, lines.size, diffLines)))
    }

    /**
     * Parses a Unified Diff string representation into a structured [TextPatch].
     *
     * @param strict If `true`, throws [IllegalArgumentException] when encountering malformed lines lacking standard prefix characters
     *   inside any chunk. Defaults to `false`.
     */
    fun parse(diffText: String, strict: Boolean = false): TextPatch {
      return TextPatch(DiffChunk.parse(diffText, strict))
    }

    /**
     * Number of matched boundary lines kept inside the Hirschberg DP window when trimming shared outer prefix and suffix lines in
     * [diffLinesLcs]. Retaining this margin keeps nearby duplicate blank lines or closing braces visible to the DP so hunk placement
     * usually matches the untrimmed run instead of greedily pinning them to the trimmed prefix/suffix.
     */
    private const val LCS_TRIM_MARGIN = 16

    /**
     * Space-optimized Longest Common Subsequence (LCS) using Hirschberg's algorithm.
     *
     * **Algorithmic Details:**
     * - Trims shared outer prefix and suffix lines in linear time (retaining [LCS_TRIM_MARGIN] boundary lines around the differing region)
     *   before running DP, reducing runtime to O(N + M + W_a * W_b) where W_a and W_b are the untrimmed middle slice sizes (the differing
     *   region plus up to 2 * [LCS_TRIM_MARGIN]).
     * - Implements Hirschberg's quadratic-time O(NM) but linear-space O(min(N, M)) divide-and-conquer DP algorithm.
     * - Recursively bisects string A, calculates the LCS boundary crossing index k on string B using only two rows of DP state
     *   (zero-allocation row reuse), and then reconstructs the optimal edit path recursively.
     * - Normalizes contiguous non-context edit blocks so that all [LineType.REMOVED] lines precede all [LineType.ADDED] lines within each
     *   edit block, matching standard unified diff convention even when inputs are transposed for space optimization.
     */
    private fun diffLinesLcs(
      originalLines: List<String>,
      newLines: List<String>,
      lineMatcher: (String, String) -> Boolean,
    ): List<DiffLine> {
      // Find how many leading lines match under lineMatcher before entering quadratic DP.
      var prefixLen = 0
      val maxPrefix = minOf(originalLines.size, newLines.size)
      while (prefixLen < maxPrefix && lineMatcher(originalLines[prefixLen], newLines[prefixLen])) {
        prefixLen++
      }
      if (prefixLen == originalLines.size && prefixLen == newLines.size) {
        return originalLines.map { DiffLine.fromRawLine(it, LineType.CONTEXT) }
      }

      // Find how many trailing lines match under lineMatcher (without overlapping the prefix).
      var suffixLen = 0
      val maxSuffix = minOf(originalLines.size - prefixLen, newLines.size - prefixLen)
      while (
        suffixLen < maxSuffix && lineMatcher(originalLines[originalLines.size - 1 - suffixLen], newLines[newLines.size - 1 - suffixLen])
      ) {
        suffixLen++
      }

      // Back off by LCS_TRIM_MARGIN so Hirschberg DP still sees nearby duplicate boundary lines (e.g. closing braces or blank lines) and
      // hunk placement usually matches the untrimmed run.
      val trimmedPrefix = (prefixLen - LCS_TRIM_MARGIN).coerceAtLeast(0)
      val trimmedSuffix = (suffixLen - LCS_TRIM_MARGIN).coerceAtLeast(0)
      if (trimmedPrefix == 0 && trimmedSuffix == 0) {
        return normalizeEditBlocks(diffLinesLcsInternal(originalLines, newLines, lineMatcher))
      }

      // Emit trimmed prefix/suffix with originalLines text so TextPatch.apply matches the source under fuzzy lineMatchers.
      val prefix = originalLines.subList(0, trimmedPrefix).map { DiffLine.fromRawLine(it, LineType.CONTEXT) }
      val middle =
        diffLinesLcsInternal(
          originalLines.subList(trimmedPrefix, originalLines.size - trimmedSuffix),
          newLines.subList(trimmedPrefix, newLines.size - trimmedSuffix),
          lineMatcher,
        )
      val suffix =
        originalLines.subList(originalLines.size - trimmedSuffix, originalLines.size).map { DiffLine.fromRawLine(it, LineType.CONTEXT) }
      return normalizeEditBlocks(prefix + middle + suffix)
    }

    private fun diffLinesLcsInternal(
      originalLines: List<String>,
      newLines: List<String>,
      lineMatcher: (String, String) -> Boolean,
    ): List<DiffLine> {
      // Strict O(min(N, M)) space optimization: transpose arguments if the second list
      // is larger, and invert the resulting diff line edits before returning.
      if (newLines.size > originalLines.size) {
        val swappedEdits = diffLinesLcsInternal(newLines, originalLines) { lineB, lineA -> lineMatcher(lineA, lineB) }
        // Each ADDED or CONTEXT entry in swappedEdits corresponds to the next line in originalLines.
        // Re-anchor CONTEXT lines to originalLines so TextPatch.apply matches the source under fuzzy matchers.
        var origIdx = 0
        return swappedEdits.map { line ->
          when (line.type) {
            LineType.ADDED -> {
              origIdx++
              DiffLine(LineType.REMOVED, line.text, line.separator)
            }
            LineType.REMOVED -> DiffLine(LineType.ADDED, line.text, line.separator)
            LineType.CONTEXT -> DiffLine.fromRawLine(originalLines[origIdx++], LineType.CONTEXT)
          }
        }
      }

      val n = originalLines.size
      val m = newLines.size

      // Base Cases:
      if (n == 0) {
        return newLines.map { DiffLine.fromRawLine(it, LineType.ADDED) }
      }
      if (m == 0) {
        return originalLines.map { DiffLine.fromRawLine(it, LineType.REMOVED) }
      }
      if (n == 1) {
        val lineA = originalLines[0]
        val matchIdx = newLines.indexOfFirst { lineMatcher(lineA, it) }
        if (matchIdx >= 0) {
          val before = newLines.subList(0, matchIdx).map { DiffLine.fromRawLine(it, LineType.ADDED) }
          val matchLine = DiffLine.fromRawLine(lineA, LineType.CONTEXT)
          val after = newLines.subList(matchIdx + 1, m).map { DiffLine.fromRawLine(it, LineType.ADDED) }
          return before + matchLine + after
        } else {
          val removed = DiffLine.fromRawLine(lineA, LineType.REMOVED)
          val added = newLines.map { DiffLine.fromRawLine(it, LineType.ADDED) }
          return listOf(removed) + added
        }
      }

      // Divide step: Bisect originalLines (A) and search for optimal split index k on newLines (B)
      val mid = n / 2
      val a1 = originalLines.subList(0, mid)
      val a2 = originalLines.subList(mid, n)

      val leftRow = lcsLength(a1, newLines, lineMatcher)
      val rightRow = lcsLength(a2.asReversed(), newLines.asReversed(), lineMatcher)

      var maxScore = -1
      var bestK = 0
      for (k in 0..m) {
        val score = leftRow[k] + rightRow[m - k]
        if (score > maxScore) {
          maxScore = score
          bestK = k
        }
      }

      // Conquer step: recursively solve left and right partitions and concatenate
      val leftEdits = diffLinesLcsInternal(a1, newLines.subList(0, bestK), lineMatcher)
      val rightEdits = diffLinesLcsInternal(a2, newLines.subList(bestK, m), lineMatcher)
      return leftEdits + rightEdits
    }

    /**
     * Normalizes contiguous non-context edit blocks so that all [LineType.REMOVED] lines precede all [LineType.ADDED] lines within each
     * edit block, preserving relative line order within each type.
     */
    private fun normalizeEditBlocks(edits: List<DiffLine>): List<DiffLine> {
      if (edits.isEmpty()) return edits
      return buildList(edits.size) {
        var i = 0
        while (i < edits.size) {
          val line = edits[i]
          if (line.type == LineType.CONTEXT) {
            add(line)
            i++
          } else {
            val blockStart = i
            while (i < edits.size && edits[i].type != LineType.CONTEXT) {
              i++
            }
            for (j in blockStart until i) {
              if (edits[j].type == LineType.REMOVED) add(edits[j])
            }
            for (j in blockStart until i) {
              if (edits[j].type == LineType.ADDED) add(edits[j])
            }
          }
        }
      }
    }

    /** Calculates LCS DP table last row in linear space O(M) reusing buffer arrays. */
    private fun lcsLength(a: List<String>, b: List<String>, lineMatcher: (String, String) -> Boolean): IntArray {
      val n = a.size
      val m = b.size
      var prev = IntArray(m + 1)
      var curr = IntArray(m + 1)

      for (i in 1..n) {
        val lineA = a[i - 1]
        for (j in 1..m) {
          val lineB = b[j - 1]
          if (lineMatcher(lineA, lineB)) {
            curr[j] = prev[j - 1] + 1
          } else {
            curr[j] = maxOf(prev[j], curr[j - 1])
          }
        }
        // Swap rows to reuse memory buffers directly
        val temp = prev
        prev = curr
        curr = temp
      }
      return prev
    }

    /**
     * High-performance Myers' edit-graph shortest edit path algorithm.
     *
     * **Lineage & Provenance Details:**
     * - Extracted and promoted from the private implementation in the prediction module: `com.google.tools.aiplugin.editor.prediction.Diff`
     *   to be shared as a public standalone base utility.
     * - Implements the linear-space refinement (Section 4b) of the greedy diff algorithm introduced by Eugene W. Myers in his 1986 paper:
     *   *"An O(ND) Difference Algorithm and Its Variations"* (Algorithmica 1, 251–266).
     * - Solves the Shortest Edit Script (SES) problem in $O((N+M)D)$ time by searching greedily along diagonals $k = x - y$ in the edit
     *   graph from both ends simultaneously, locating the "middle snake" of an optimal path, and recursing on the two halves.
     *
     * **Space Complexity Note:** Common prefix and suffix lines are stripped at every recursion level. The forward and reverse
     * farthest-reaching vectors are allocated once ($O(\min(N+M, maxEditDistance))$ ints) and reused by every bisection, which only clears
     * the diagonal window it explores. Within the budget, the recursion depth is $O(\log D)$ because each middle snake halves the remaining
     * edit distance; each over-budget split additionally advances by at least `maxEditDistance / 2` lines, adding at most $O((N+M) /
     * maxEditDistance)$ levels. Total auxiliary memory is therefore $O(N+M)$ regardless of edit distance, so arbitrarily large diffs never
     * risk `OutOfMemoryError`.
     *
     * **Time Complexity Note:** Unbounded, the search is $O((N+M)D)$, which is quadratic for dissimilar inputs (D close to N+M). Each
     * bisection therefore stops searching once the edit distance of its region provably exceeds [maxEditDistance]. It then splits the
     * region at the farthest point either the forward or the reverse search reached (GNU diff's "too expensive" heuristic) and recurses, so
     * the alignment found so far is kept. The resulting script is correct but may be non-minimal. Diffs whose edit distance is within the
     * budget remain minimal.
     *
     * **Output Ordering:** Contiguous non-context edit blocks are normalized so that all [LineType.REMOVED] lines precede all
     * [LineType.ADDED] lines, matching the [DiffAlgorithm.LCS] engine and standard unified diff convention.
     */
    private fun myersDiff(
      a: List<String>,
      b: List<String>,
      lineMatcher: (String, String) -> Boolean,
      maxEditDistance: Int = MAX_MYERS_EDIT_DISTANCE,
    ): List<DiffLine> {
      require(maxEditDistance >= 0) { "maxEditDistance must be non-negative: $maxEditDistance" }
      if (a.isEmpty() && b.isEmpty()) return emptyList()
      return normalizeEditBlocks(LinearSpaceMyers(a, b, lineMatcher, maxEditDistance).diff())
    }

    /**
     * Test-only entry point equivalent to [compute] with [DiffAlgorithm.MYERS], but with a custom [maxEditDistance] budget so the budget
     * boundary can be exercised with small inputs.
     */
    internal fun computeMyers(
      before: String,
      after: String,
      contextLines: Int,
      maxEditDistance: Int,
      lineMatcher: (String, String) -> Boolean = LineMatchers.EXACT,
    ): TextPatch =
      computeWith(before, after, contextLines) { beforeLines, afterLines ->
        myersDiff(beforeLines, afterLines, lineMatcher, maxEditDistance)
      }

    /**
     * Single-use state for one linear-space Myers diff of [a] against [b].
     *
     * Edits are appended to [out] in document order. CONTEXT and REMOVED lines carry the text of [a]; ADDED lines carry the text of [b].
     */
    private class LinearSpaceMyers(
      private val a: List<String>,
      private val b: List<String>,
      private val lineMatcher: (String, String) -> Boolean,
      requestedMaxEditDistance: Int,
    ) {
      // The edit distance can never exceed a.size + b.size, so clamping keeps the budget arithmetic below from overflowing without
      // changing behavior: any budget >= a.size + b.size already searches every region exhaustively.
      private val maxEditDistance = minOf(requestedMaxEditDistance, a.size + b.size)

      private val out = ArrayList<DiffLine>(a.size + b.size)

      // Forward / reverse farthest-reaching x per diagonal, reused by every bisection. A bisection only explores diagonals in
      // [-dLimit, dLimit], where dLimit <= min((n + m + 1) / 2, (maxEditDistance + 1) / 2 + 1), so 2 * dLimit + 2 entries suffice.
      private val vCapacity = minOf(a.size + b.size, maxEditDistance + 2) + 3
      private val forwardV = IntArray(vCapacity)
      private val reverseV = IntArray(vCapacity)

      fun diff(): List<DiffLine> {
        diffRange(0, a.size, 0, b.size)
        return out
      }

      /** Emits the edit script transforming `a[aStart, aEnd)` into `b[bStart, bEnd)`. */
      private fun diffRange(aStart: Int, aEnd: Int, bStart: Int, bEnd: Int) {
        var aLo = aStart
        var bLo = bStart
        while (aLo < aEnd && bLo < bEnd && lineMatcher(a[aLo], b[bLo])) {
          out.add(DiffLine.fromRawLine(a[aLo], LineType.CONTEXT))
          aLo++
          bLo++
        }

        var aHi = aEnd
        var bHi = bEnd
        while (aLo < aHi && bLo < bHi && lineMatcher(a[aHi - 1], b[bHi - 1])) {
          aHi--
          bHi--
        }

        when {
          aLo == aHi -> addAll(LineType.ADDED, b, bLo, bHi)
          bLo == bHi -> addAll(LineType.REMOVED, a, aLo, aHi)
          else -> bisect(aLo, aHi, bLo, bHi)
        }

        addAll(LineType.CONTEXT, a, aHi, aEnd)
      }

      /**
       * Finds the middle snake of an optimal path through the (non-empty, prefix/suffix-trimmed) region by running the forward and reverse
       * greedy searches in lock-step, then recurses on both halves.
       */
      private fun bisect(aStart: Int, aEnd: Int, bStart: Int, bEnd: Int) {
        val n = aEnd - aStart
        val m = bEnd - bStart
        val maxD = (n + m + 1) / 2
        // A middle snake for edit distance D is found at step d = ceil(D / 2), so this limit covers every D <= maxEditDistance.
        val dLimit = minOf(maxD, (maxEditDistance + 1) / 2 + 1)
        // Only diagonals in [-dLimit, dLimit] are ever explored, so only that window needs clearing.
        val vOffset = dLimit
        val vLength = 2 * dLimit + 2
        forwardV.fill(-1, 0, vLength)
        reverseV.fill(-1, 0, vLength)
        forwardV[vOffset + 1] = 0
        reverseV[vOffset + 1] = 0

        val delta = n - m
        // If the total number of lines is odd, the forward path collides with the reverse path; otherwise the reverse path collides.
        val front = delta % 2 != 0

        // Shrink the explored diagonal range once paths run off the edges of the edit graph.
        var k1Start = 0
        var k1End = 0
        var k2Start = 0
        var k2End = 0
        for (d in 0 until dLimit) {
          // Forward search from (0, 0).
          var k1 = -d + k1Start
          while (k1 <= d - k1End) {
            val k1Offset = vOffset + k1
            var x1 =
              if (k1 == -d || (k1 != d && forwardV[k1Offset - 1] < forwardV[k1Offset + 1])) {
                forwardV[k1Offset + 1] // Move down from diagonal k + 1 (insertion).
              } else {
                forwardV[k1Offset - 1] + 1 // Move right from diagonal k - 1 (deletion).
              }
            var y1 = x1 - k1
            while (x1 < n && y1 < m && lineMatcher(a[aStart + x1], b[bStart + y1])) {
              x1++
              y1++
            }
            forwardV[k1Offset] = x1
            if (x1 > n) {
              k1End += 2 // Ran off the right of the graph.
            } else if (y1 > m) {
              k1Start += 2 // Ran off the bottom of the graph.
            } else if (front) {
              val k2Offset = vOffset + delta - k1
              if (k2Offset in 0 until vLength && reverseV[k2Offset] != -1) {
                // Mirror the reverse x-coordinate back onto the forward coordinate system.
                val x2 = n - reverseV[k2Offset]
                if (x1 >= x2) {
                  split(aStart, aEnd, bStart, bEnd, x1, y1)
                  return
                }
              }
            }
            k1 += 2
          }

          // Reverse search from (n, m).
          var k2 = -d + k2Start
          while (k2 <= d - k2End) {
            val k2Offset = vOffset + k2
            var x2 =
              if (k2 == -d || (k2 != d && reverseV[k2Offset - 1] < reverseV[k2Offset + 1])) {
                reverseV[k2Offset + 1]
              } else {
                reverseV[k2Offset - 1] + 1
              }
            var y2 = x2 - k2
            while (x2 < n && y2 < m && lineMatcher(a[aEnd - 1 - x2], b[bEnd - 1 - y2])) {
              x2++
              y2++
            }
            reverseV[k2Offset] = x2
            if (x2 > n) {
              k2End += 2
            } else if (y2 > m) {
              k2Start += 2
            } else if (!front) {
              val k1Offset = vOffset + delta - k2
              if (k1Offset in 0 until vLength && forwardV[k1Offset] != -1) {
                val x1 = forwardV[k1Offset]
                val y1 = x1 - (k1Offset - vOffset)
                if (x1 >= n - x2) {
                  split(aStart, aEnd, bStart, bEnd, x1, y1)
                  return
                }
              }
            }
            k2 += 2
          }
        }

        if (dLimit < maxD) {
          // The edit distance exceeds maxEditDistance. Rather than discarding the alignment found so far, split at the point that made the
          // most progress in either search direction (GNU diff's "too expensive" heuristic): the farthest point the forward search reached
          // from (0, 0), or the farthest point the reverse search reached from (n, m). The side of the split adjacent to that point is
          // reachable within the budget, so it is diffed minimally, and the other side gets its own budget. Every reached point advances
          // by at least one line per step, so each split makes progress and the recursion terminates.
          var bestProgress = 0
          var bestX = -1
          var bestY = -1
          for (k in -dLimit..dLimit) {
            val x1 = forwardV[vOffset + k]
            val y1 = x1 - k
            if (x1 in 0..n && y1 in 0..m && x1 + y1 > bestProgress && !(x1 == n && y1 == m)) {
              bestProgress = x1 + y1
              bestX = x1
              bestY = y1
            }
            // Reverse coordinates measure distance from (n, m); mirror them back onto the forward coordinate system.
            val x2 = reverseV[vOffset + k]
            val y2 = x2 - k
            if (x2 in 0..n && y2 in 0..m && x2 + y2 > bestProgress && !(x2 == n && y2 == m)) {
              bestProgress = x2 + y2
              bestX = n - x2
              bestY = m - y2
            }
          }
          if (bestProgress > 0) {
            split(aStart, aEnd, bStart, bEnd, bestX, bestY)
            return
          }
        }

        // Either the full search found no overlap (the region has no common lines, so deleting / inserting everything is the shortest
        // script), or no usable heuristic split point exists.
        addAll(LineType.REMOVED, a, aStart, aEnd)
        addAll(LineType.ADDED, b, bStart, bEnd)
      }

      /** Recurses on the two sub-regions on either side of the split point `(aStart + x, bStart + y)`. */
      private fun split(aStart: Int, aEnd: Int, bStart: Int, bEnd: Int, x: Int, y: Int) {
        val n = aEnd - aStart
        val m = bEnd - bStart
        if (x !in 0..n || y !in 0..m || (x == 0 && y == 0) || (x == n && y == m)) {
          // Defensive: a degenerate split would recurse forever. Unreachable for a correct middle snake on a trimmed region.
          addAll(LineType.REMOVED, a, aStart, aEnd)
          addAll(LineType.ADDED, b, bStart, bEnd)
          return
        }
        diffRange(aStart, aStart + x, bStart, bStart + y)
        diffRange(aStart + x, aEnd, bStart + y, bEnd)
      }

      private fun addAll(type: LineType, lines: List<String>, from: Int, to: Int) {
        for (i in from until to) {
          out.add(DiffLine.fromRawLine(lines[i], type))
        }
      }
    }

    private val LINE_SEPARATOR_REGEX = Regex("\r\n|\n|\r")

    /** Splits a string into lines while keeping the line terminators (\n, \r\n, or \r). */
    fun String.splitWithLineSeparators(): List<String> {
      if (this.isEmpty()) return emptyList()
      return buildList {
        var lastEnd = 0
        for (matchResult in LINE_SEPARATOR_REGEX.findAll(this@splitWithLineSeparators)) {
          add(this@splitWithLineSeparators.substring(lastEnd, matchResult.range.first) + matchResult.value)
          lastEnd = matchResult.range.last + 1
        }
        if (lastEnd < this@splitWithLineSeparators.length) {
          add(this@splitWithLineSeparators.substring(lastEnd))
        }
      }
    }
  }
}

/**
 * Attempts to find a perfect exact match for the chunk's context lines in the [source].
 *
 * **Context Drift & Repair Intent:** If a patch was generated against an older version of the source file, the original line numbers (e.g.,
 * [oldStart]) in this [DiffChunk] may no longer align with the current [source] document due to upstream insertions or deletions. This
 * "repair" method performs a sliding-window search to locate the new correct starting line index in the [source] where the chunk's expected
 * context lines reside, effectively re-anchoring the coordinate offsets back to a matching position.
 *
 * **Algorithmic Details:**
 * - Performs a sliding window exact-match search over all possible line positions in the source document.
 * - Line comparison normalizes line endings to ensure cross-platform exact match.
 * - If a candidate position is found, it maps the chunk's lines to the exact string content and line endings present in the source document
 *   (perfectly preserving the document's styling).
 *
 * @return A re-anchored, binary-exact [DiffChunk] on success, or `null` if no exact match is found.
 */
private fun DiffChunk.perfectRepair(source: List<String>): DiffChunk? {
  val expectedContext = lines.mapNotNull { if (it.type != LineType.ADDED) it.text else null }
  if (expectedContext.isEmpty()) return null

  val start0 = oldStart - 1
  val candidates = mutableListOf<Int>()
  for (i in 0..(source.size - expectedContext.size)) {
    var fits = true
    for (k in expectedContext.indices) {
      if (expectedContext[k] != source[i + k].removeSuffix("\n").removeSuffix("\r")) {
        fits = false
        break
      }
    }
    if (fits) candidates.add(i)
  }

  if (candidates.isEmpty()) return null

  // Pick the candidate starting index closest to the chunk's original starting position
  val bestStart0 = candidates.minBy { abs(it - start0) }
  val newChunkLines = lines.mapIndexed { lineIndexInChunk, line ->
    if (line.type == LineType.ADDED) line
    else {
      val sourceLineIndex = bestStart0 + lines.subList(0, lineIndexInChunk).count { it.type != LineType.ADDED }
      DiffLine.fromRawLine(source[sourceLineIndex], line.type)
    }
  }

  return DiffChunk(bestStart0 + 1, oldLength, bestStart0 + 1, newLength, newChunkLines)
}

/**
 * Attempts to repair a broken chunk by performing a sliding-window fuzzy match over the [source] document.
 *
 * **Algorithmic Details & LLM Tolerances:**
 * - Performs a sliding-window fuzzy matching search over every line index in the source document.
 * - **Indentation & Endings Tolerance:** Leading whitespace (indentation) and trailing line endings are ignored during comparison
 *   (`trimStart()` and `removeSuffix("\n")`).
 * - **Hallucinated Empty Lines (addLine = false):** If the diff chunk expects a whitespace-only line but the source lacks it (a common LLM
 *   context hallucination), the empty line is ignored and skipped in the chunk.
 * - **Missed Empty Lines (addLine = true):** If the source document contains an empty line that the diff chunk missed, the chunk's context
 *   stream is dynamically padded with an empty line to preserve alignment.
 * - **Reconstruction:** The closest candidate match is selected. The chunk's context lines are then "remastered" using the exact text,
 *   indentation, and line separators found in the source document.
 *
 * @return A re-anchored, fully aligned [DiffChunk], or `null` if no matching candidate is found.
 */
private fun DiffChunk.fuzzyRepair(source: List<String>): DiffChunk? {
  if (lines.none { it.type != LineType.ADDED }) return null

  data class FuzzyNewline(val index: Int, val addLine: Boolean)
  val candidates = mutableMapOf<Int, MutableList<FuzzyNewline>>()
  val start0 = oldStart - 1

  // Tier 1: Sliding window fuzzy match search
  for (i in source.indices) {
    var fits = true
    var chunkLineIndex = 0
    var sourceLookaheadIndex = i
    val adjustments = mutableListOf<FuzzyNewline>()

    while (chunkLineIndex < lines.size) {
      val chunkLine = lines[chunkLineIndex]
      if (chunkLine.type == LineType.ADDED) {
        chunkLineIndex++
        continue
      }

      val sourceLine = source.getOrNull(sourceLookaheadIndex)
      val fuzzyChunk = chunkLine.text.trim()

      if (sourceLine == null) {
        if (fuzzyChunk.isEmpty()) {
          // Diff chunk expects a whitespace-only line, but source ended.
          // Treat as LLM context hallucination and ignore the chunk line.
          adjustments.add(FuzzyNewline(chunkLineIndex, false))
          chunkLineIndex++
        } else {
          fits = false
          break
        }
      } else {
        val fuzzySource = sourceLine.trim()
        when {
          fuzzyChunk.isEmpty() && fuzzySource.isNotEmpty() -> {
            // Case A: Diff chunk has an extra empty line the source lacks (LLM hallucination).
            // Skip the chunk line to keep alignment.
            adjustments.add(FuzzyNewline(chunkLineIndex, false))
            chunkLineIndex++
          }
          fuzzyChunk.isNotEmpty() && chunkLineIndex > 0 && fuzzySource.isEmpty() -> {
            // Case B: Source has an empty line the diff chunk missed (LLM omission).
            // Pad the chunk with an empty line and advance source pointer.
            adjustments.add(FuzzyNewline(chunkLineIndex, true))
            sourceLookaheadIndex++
          }
          else -> {
            // Standard comparison: compare line text ignoring leading whitespace and endings
            fits = fuzzyChunk == fuzzySource
            if (!fits) break
            chunkLineIndex++
            sourceLookaheadIndex++
          }
        }
      }
    }
    if (fits) candidates[i] = adjustments
  }

  if (candidates.isEmpty()) return null

  // Pick the candidate closest to the original line number
  val (bestStart0, bestAdjustments) = candidates.entries.minBy { abs(it.key - start0) }

  // Tier 2: Remastering & Reconstruction
  var adjIdx = 0
  var k = 0
  var sIdx = bestStart0
  val remastered = mutableListOf<DiffLine>()

  while (k < lines.size) {
    // Apply any padding/omission adjustments at this chunk index position
    while (adjIdx < bestAdjustments.size && k == bestAdjustments[adjIdx].index) {
      if (bestAdjustments[adjIdx].addLine) {
        // Omission: insert the missing empty line from the source into the context stream
        val sourceLine = source[sIdx]
        val separatorStr = sourceLine.takeLastWhile { c -> c == '\n' || c == '\r' }
        remastered.add(DiffLine(LineType.CONTEXT, sourceLine.removeSuffix(separatorStr), LineSeparator.from(separatorStr)))
        sIdx++
      } else {
        // Hallucination: skip the redundant empty line in the chunk
        k++
      }
      adjIdx++
    }
    if (k >= lines.size) break
    val line = lines[k]
    if (line.type == LineType.ADDED) {
      remastered.add(line)
    } else {
      // Context/Removed: remaster using the exact text and styling present in the source document
      val sourceLine = source[sIdx]
      val separatorStr = sourceLine.takeLastWhile { c -> c == '\n' || c == '\r' }
      remastered.add(DiffLine(line.type, sourceLine.removeSuffix(separatorStr), LineSeparator.from(separatorStr)))
      sIdx++
    }
    k++
  }

  return DiffChunk(
    bestStart0 + 1,
    remastered.count { it.type != LineType.ADDED },
    bestStart0 + 1,
    remastered.count { it.type != LineType.REMOVED },
    remastered,
  )
}
