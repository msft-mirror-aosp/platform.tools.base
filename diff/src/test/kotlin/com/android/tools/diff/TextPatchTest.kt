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

import com.android.tools.diff.TextPatch.Companion.LineMatchers
import com.android.tools.diff.TextPatch.Companion.splitWithLineSeparators
import com.google.common.truth.Truth.assertThat
import kotlin.random.Random
import kotlin.test.assertFailsWith
import org.junit.Test

class TextPatchTest {

  @Test
  fun testApply() {
    val oldText = "line1\nline2\nline3"
    val patch = TextPatch(listOf(DiffChunk(2, 1, 2, 1, listOf(DiffLine(LineType.REMOVED, "line2"), DiffLine(LineType.ADDED, "changed")))))
    assertThat(patch.apply(oldText)).isEqualTo("line1\nchanged\nline3")
  }

  @Test
  fun testApply_trailingNewline() {
    val oldText = "line1\nline2\n"
    val patch = TextPatch(listOf(DiffChunk(2, 1, 2, 1, listOf(DiffLine(LineType.REMOVED, "line2"), DiffLine(LineType.ADDED, "changed")))))
    assertThat(patch.apply(oldText)).isEqualTo("line1\nchanged\n")
  }

  @Test
  fun testInvert() {
    val patch = TextPatch(listOf(DiffChunk(2, 1, 2, 1, listOf(DiffLine(LineType.REMOVED, "line2"), DiffLine(LineType.ADDED, "changed")))))
    val inverted = patch.invert()

    val newText = "line1\nchanged\nline3"
    val oldText = "line1\nline2\nline3"
    assertThat(inverted.apply(newText)).isEqualTo(oldText)
  }

  @Test
  fun testLineCounts() {
    val patch =
      TextPatch(
        listOf(
          DiffChunk(
            1,
            1,
            1,
            1,
            listOf(
              DiffLine(LineType.REMOVED, "old"),
              DiffLine(LineType.ADDED, "new1"),
              DiffLine(LineType.ADDED, "new2"),
              DiffLine(LineType.CONTEXT, "same"),
            ),
          )
        )
      )
    assertThat(patch.linesAdded).isEqualTo(2)
    assertThat(patch.linesRemoved).isEqualTo(1)
  }

  @Test
  fun testSquash() {
    val text1 = "A\nB\nC"
    val text2 = "A\nB2\nC"
    val text3 = "A\nB2\nC2"

    val patch1 = TextPatch.compute(text1, text2)
    val patch2 = TextPatch.compute(text2, text3)

    val squashed = patch1.squash(patch2)
    assertThat(squashed.apply(text1)).isEqualTo(text3)
  }

  @Test
  fun testSquash_cancelOut() {
    val text1 = "a\nb\nc"
    val text2 = "a\nnew line\nb\nc"
    val text3 = "a\nb\nc"

    val patch1 = TextPatch.compute(text1, text2)
    val patch2 = TextPatch.compute(text2, text3)
    val squashed = patch1.squash(patch2)

    assertThat(squashed.chunks).isEmpty()
  }

  @Test
  fun testSquash_modifiedAddition() {
    val text1 = "a\nc"
    val text2 = "a\nb\nc"
    val text3 = "a\nb modified\nc"

    val patch1 = TextPatch.compute(text1, text2)
    val patch2 = TextPatch.compute(text2, text3)
    val squashed = patch1.squash(patch2)

    assertThat(squashed.apply(text1)).isEqualTo(text3)
    assertThat(squashed.linesAdded).isEqualTo(1)
    assertThat(squashed.linesRemoved).isEqualTo(0)
  }

  @Test
  fun testSquash_doubleModification() {
    val text1 = "a\nb\nc"
    val text2 = "a\nb_v2\nc"
    val text3 = "a\nb_v3\nc"

    val patch1 = TextPatch.compute(text1, text2)
    val patch2 = TextPatch.compute(text2, text3)
    val squashed = patch1.squash(patch2)

    assertThat(squashed.apply(text1)).isEqualTo(text3)
    assertThat(squashed.linesAdded).isEqualTo(1)
    assertThat(squashed.linesRemoved).isEqualTo(1)
  }

  @Test
  fun testCompute_identical() {
    val text = "line1\nline2\nline3"
    val patch = TextPatch.compute(text, text)
    assertThat(patch.chunks).isEmpty()
  }

  @Test
  fun testCompute_simpleAdd() {
    val oldText = "line1\nline2"
    val newText = "line1\nline1.5\nline2"
    val patch = TextPatch.compute(oldText, newText)

    assertThat(patch.chunks).hasSize(1)
    val chunk = patch.chunks[0]
    assertThat(chunk.oldStart).isEqualTo(1)
    assertThat(chunk.oldLength).isEqualTo(2)
    assertThat(chunk.newStart).isEqualTo(1)
    assertThat(chunk.newLength).isEqualTo(3)

    assertThat(patch.apply(oldText)).isEqualTo(newText)
  }

  @Test
  fun testCompute_simpleRemove() {
    val oldText = "line1\nline2\nline3"
    val newText = "line1\nline3"
    val patch = TextPatch.compute(oldText, newText)

    assertThat(patch.chunks).hasSize(1)
    assertThat(patch.apply(oldText)).isEqualTo(newText)
  }

  @Test
  fun testForFileCreation() {
    val content = "line1\nline2"
    val patch = TextPatch.forFileCreation(content)
    assertThat(patch.chunks).hasSize(1)
    assertThat(patch.chunks[0].oldLength).isEqualTo(0)
    assertThat(patch.chunks[0].newLength).isEqualTo(2)
    assertThat(patch.apply("")).isEqualTo(content)
  }

  @Test
  fun testParse() {
    val diff =
      """
      @@ -1,2 +1,2 @@
       line1
      -old
      +new
      """
        .trimIndent()
    val patch = TextPatch.parse(diff)
    assertThat(patch.chunks).hasSize(1)
    val chunk = patch.chunks[0]
    assertThat(chunk.oldStart).isEqualTo(1)
    assertThat(chunk.lines).hasSize(3)
    assertThat(chunk.lines[1].type).isEqualTo(LineType.REMOVED)
  }

  @Test
  fun testApply_contextMismatch() {
    val oldText = "line1\nline2\nline3"
    val patch = TextPatch(listOf(DiffChunk(2, 1, 2, 1, listOf(DiffLine(LineType.REMOVED, "wrong"), DiffLine(LineType.ADDED, "changed")))))
    val exception = assertFailsWith<IllegalArgumentException> { patch.apply(oldText) }
    assertThat(exception).hasMessageThat().contains("Patch context mismatch at line 2")
  }

  @Test
  fun testApply_overlappingChunks() {
    val oldText = "line1\nline2\nline3"
    val exception =
      assertFailsWith<IllegalArgumentException> {
        TextPatch(
          listOf(
            DiffChunk(1, 2, 1, 2, listOf(DiffLine(LineType.CONTEXT, "line1"), DiffLine(LineType.CONTEXT, "line2"))),
            DiffChunk(2, 1, 2, 1, listOf(DiffLine(LineType.CONTEXT, "line2"))),
          )
        )
      }
    assertThat(exception).hasMessageThat().contains("Chunks must be non-overlapping")
  }

  @Test
  fun testApply_documentTooShort() {
    val oldText = "line1"
    val patch = TextPatch(listOf(DiffChunk(2, 1, 2, 1, listOf(DiffLine(LineType.CONTEXT, "line2", LineSeparator.NONE)))))
    val exception = assertFailsWith<IllegalArgumentException> { patch.apply(oldText) }
    assertThat(exception).hasMessageThat().contains("Original text shorter than expected by patch")
  }

  @Test
  fun testApply_documentTooShortForChunk() {
    val oldText = "line1\nline2"
    val patch =
      TextPatch(
        listOf(DiffChunk(2, 2, 2, 2, listOf(DiffLine(LineType.CONTEXT, "line2"), DiffLine(LineType.CONTEXT, "line3", LineSeparator.NONE))))
      )
    val exception = assertFailsWith<IllegalArgumentException> { patch.apply(oldText) }
    assertThat(exception).hasMessageThat().contains("Original text shorter than expected by patch")
  }

  @Test
  fun testSquash_incompatible() {
    val text1 = "A\nB"
    val text2 = "A\nB2"

    val patch1 = TextPatch.compute(text1, text2)
    val patch2 =
      TextPatch(
        listOf(
          DiffChunk(
            2,
            1,
            2,
            1,
            listOf(DiffLine(LineType.REMOVED, "B3", LineSeparator.NONE), DiffLine(LineType.ADDED, "B4", LineSeparator.NONE)),
          )
        )
      )

    val exception = assertFailsWith<IllegalStateException> { patch1.squash(patch2) }
    assertThat(exception).hasMessageThat().contains("Patches are not compatible for squash")
  }

  @Test
  fun testCompute_multipleChunks() {
    val oldText = "common1\ncommon2\noriginal1\noriginal2\ncommon3\ncommon4\nremoved1\nremoved2\ncommon5"
    val newText = "common1\nadded1\nadded2\ncommon2\nchanged1\nchanged2\ncommon3\ncommon4\ncommon5"

    val patch = TextPatch.compute(oldText, newText, contextLines = 0)
    assertThat(patch.chunks).hasSize(3)

    assertThat(patch.apply(oldText)).isEqualTo(newText)
  }

  @Test
  fun testCompute_endOfFileNoNewline() {
    val oldText = "line1\nline2"
    val newText = "line1\nline2\nline3"

    val patch = TextPatch.compute(oldText, newText, contextLines = 0)
    assertThat(patch.chunks).hasSize(1)

    // Check that we correctly identified that line2 gained a newline and line3 was added
    val lines = patch.chunks[0].lines
    assertThat(lines.any { it.type == LineType.REMOVED && it.text == "line2" && it.separator == LineSeparator.NONE }).isTrue()
    assertThat(lines.any { it.type == LineType.ADDED && it.text == "line2" && it.separator == LineSeparator.LF }).isTrue()
    assertThat(lines.any { it.type == LineType.ADDED && it.text == "line3" && it.separator == LineSeparator.NONE }).isTrue()

    assertThat(patch.apply(oldText)).isEqualTo(newText)
  }

  @Test
  fun testRenumbered() {
    val patch =
      TextPatch(
        listOf(
          DiffChunk(1, 1, 1, 1, listOf(DiffLine(LineType.CONTEXT, "line1"))),
          DiffChunk(5, 1, 5, 1, listOf(DiffLine(LineType.CONTEXT, "line5"))),
        )
      )
    val renumbered = patch.renumbered(10)
    assertThat(renumbered.chunks[0].oldStart).isEqualTo(11)
    assertThat(renumbered.chunks[1].oldStart).isEqualTo(15)
  }

  @Test
  fun testRepair_simpleShifted() {
    val document =
      """
      line 1
      line 2
      line 3
      this is context
      this line is removed
      another context line
      line 7
      line 8
      """
        .trimIndent()

    val malformedDiff =
      """
      @@ -1,3 +1,2 @@
       this is context
      -this line is removed
       another context line
      """
        .trimIndent()

    val patch = TextPatch.parse(malformedDiff)
    val repaired = patch.repair(document.splitWithLineSeparators())

    val expectedRepairedDiff =
      """
      @@ -4,3 +4,2 @@
       this is context
      -this line is removed
       another context line
      """
        .trimIndent()

    assertThat(repaired!!.toUnifiedString()).isEqualTo(expectedRepairedDiff)
    assertThat(repaired.apply(document))
      .isEqualTo(
        """
        line 1
        line 2
        line 3
        this is context
        another context line
        line 7
        line 8
        """
          .trimIndent()
      )
  }

  @Test
  fun testRepair_fuzzyWhitespace() {
    val document =
      """
      class Example {
          fun example() {
              println("Hello")
              println("World")
          }
      }
      """
        .trimIndent()

    val diffText =
      """
      @@ -3,2 +3,2 @@
       println("Hello")
      -println("World")
      +println("Replaced")
      """
        .trimIndent()

    val patch = TextPatch.parse(diffText)
    val repaired = patch.repair(document.splitWithLineSeparators())

    val expectedRepairedDiff =
      """
      @@ -3,2 +3,2 @@
               println("Hello")
      -        println("World")
      +println("Replaced")
      \ No newline at end of file
      """
        .trimIndent()

    assertThat(repaired!!.toUnifiedString()).isEqualTo(expectedRepairedDiff)
  }

  @Test
  fun testRepair_hallucinatedEmptyLine() {
    val document = "line1\nline2\n"
    val malformedWithExtraEmpty =
      """
      @@ -1,3 +1,2 @@
       line1
      -
       line2
      """
        .trimIndent()

    val patch = TextPatch.parse(malformedWithExtraEmpty)
    val repaired = patch.repair(document.splitWithLineSeparators())

    assertThat(repaired!!.toUnifiedString())
      .isEqualTo(
        """
        @@ -1,2 +1,2 @@
         line1
         line2
        """
          .trimIndent()
      )
  }

  @Test
  fun testRepair_missingEmptyLine() {
    val document = "line1\n\nline2\n"
    val patchText =
      """
      @@ -1,2 +1,2 @@
       line1
       line2
      """
        .trimIndent()

    val patch = TextPatch.parse(patchText)
    val repaired = patch.repair(document.splitWithLineSeparators())

    assertThat(repaired!!.toUnifiedString()).isEqualTo("@@ -1,3 +1,3 @@\n line1\n \n line2")
  }

  @Test
  fun testRepair_anchorMiddle() {
    val document =
      """
      header
      header
      first context
      line to remove
      THE IMPORTANT ANCHOR LINE
      another line to remove
      last context
      footer
      """
        .trimIndent()

    val malformedDiffText =
      """
      @@ -10,5 +10,3 @@
       first context
      -line to remove
       THE IMPORTANT ANCHOR LINE
      -another line to remove
       last context
      """
        .trimIndent()

    val patch = TextPatch.parse(malformedDiffText)
    val repaired = patch.repair(document.splitWithLineSeparators())

    assertThat(repaired!!.toUnifiedString())
      .isEqualTo(
        """
        @@ -3,5 +3,3 @@
         first context
        -line to remove
         THE IMPORTANT ANCHOR LINE
        -another line to remove
         last context
        """
          .trimIndent()
      )
  }

  @Test
  fun testRepair_multipleChunks() {
    val document =
      """
      alpha
      bravo
      charlie (context)
      delta (removed)
      echo (context)
      foxtrot
      golf
      hotel
      india (context)
      juliett (removed)
      kilo (context)
      lima
      """
        .trimIndent()

    val malformedDiffText =
      """
      @@ -1,3 +1,2 @@
       charlie (context)
      -delta (removed)
       echo (context)
      @@ -20,3 +19,2 @@
       india (context)
      -juliett (removed)
       kilo (context)
      """
        .trimIndent()

    val patch = TextPatch.parse(malformedDiffText)
    val repaired = patch.repair(document.splitWithLineSeparators())

    assertThat(repaired!!.toUnifiedString())
      .isEqualTo(
        """
        @@ -3,3 +3,2 @@
         charlie (context)
        -delta (removed)
         echo (context)
        @@ -9,3 +8,2 @@
         india (context)
        -juliett (removed)
         kilo (context)
        """
          .trimIndent()
      )
  }

  @Test
  fun testRepair_onlyDelete() {
    val document =
      """
      header
      first context
      THE LINE TO DELETE
      last context
      footer
      """
        .trimIndent()

    val malformedDiffText =
      """
      @@ -120,1 +10,0 @@
      -THE LINE TO DELETE
      """
        .trimIndent()

    val patch = TextPatch.parse(malformedDiffText)
    val repaired = patch.repair(document.splitWithLineSeparators())

    assertThat(repaired!!.toUnifiedString())
      .isEqualTo(
        """
        @@ -3 +2,0 @@
        -THE LINE TO DELETE
        """
          .trimIndent()
      )
  }

  @Test
  fun testCompute_myersAlgorithm() {
    // Verifies Myers greedy bisection edit-graph algorithm
    val oldText = "common1\ncommon2\noriginal1\noriginal2\ncommon3\ncommon4\nremoved1\nremoved2\ncommon5"
    val newText = "common1\nadded1\nadded2\ncommon2\nchanged1\nchanged2\ncommon3\ncommon4\ncommon5"

    val patchMyers = TextPatch.compute(oldText, newText, contextLines = 0, algorithm = DiffAlgorithm.MYERS)

    // Verify Myers produces a valid patch that applies cleanly to get the target document
    assertThat(patchMyers.apply(oldText)).isEqualTo(newText)

    // Validate the actual text content of the generated patch to verify correct diff edits
    val myersText = patchMyers.toUnifiedString()
    assertThat(myersText).contains("-original1")
    assertThat(myersText).contains("+added1")
    assertThat(myersText).contains("-removed1")
  }

  @Test
  fun testCompute_lcsAlgorithm() {
    // Verifies LCS space-optimized Hirschberg linear space algorithm
    val oldText = "common1\ncommon2\noriginal1\noriginal2\ncommon3\ncommon4\nremoved1\nremoved2\ncommon5"
    val newText = "common1\nadded1\nadded2\ncommon2\nchanged1\nchanged2\ncommon3\ncommon4\ncommon5"

    val patchLcs = TextPatch.compute(oldText, newText, contextLines = 0, algorithm = DiffAlgorithm.LCS)

    // Verify LCS produces a valid patch that applies cleanly to get the target document
    assertThat(patchLcs.apply(oldText)).isEqualTo(newText)

    // Validate the actual text content of the generated patch to verify correct diff edits
    val lcsText = patchLcs.toUnifiedString()
    assertThat(lcsText).contains("-original1")
    assertThat(lcsText).contains("+added1")
    assertThat(lcsText).contains("-removed1")
  }

  @Test
  fun testCompute_ignoreWhitespaceMatcher() {
    val oldText = "  line1\n  line2"
    val newText = "line1\nline2" // only indentation changed

    // Exact match will treat this as changes
    val patchExact = TextPatch.compute(oldText, newText, contextLines = 0, lineMatcher = TextPatch.Companion.LineMatchers.EXACT)
    assertThat(patchExact.chunks).isNotEmpty()

    // Ignore whitespace will treat them as identical context, resulting in empty patch!
    val patchIgnore =
      TextPatch.compute(oldText, newText, contextLines = 0, lineMatcher = TextPatch.Companion.LineMatchers.IGNORE_WHITESPACE)
    assertThat(patchIgnore.chunks).isEmpty()
  }

  @Test
  fun testCompute_levenshteinMatcher() {
    val oldText = "this is line 1\nthis is line 2"
    val newText = "this is line 1 modified\nthis is line 2" // line 1 slightly modified

    // Exact matcher sees the change
    val patchExact = TextPatch.compute(oldText, newText, contextLines = 0)
    assertThat(patchExact.chunks).isNotEmpty()

    // Levenshtein with threshold 10 will ignore this small change (length of " modified" is 9)
    val patchLevenshtein =
      TextPatch.compute(oldText, newText, contextLines = 0, lineMatcher = TextPatch.Companion.LineMatchers.levenshtein(10))
    assertThat(patchLevenshtein.chunks).isEmpty()

    // Levenshtein with threshold 10 SHOULD still detect larger changes exceeding the threshold
    val newTextLarge = "this is line 1 highly modified line content\nthis is line 2"
    val patchLarge =
      TextPatch.compute(oldText, newTextLarge, contextLines = 0, lineMatcher = TextPatch.Companion.LineMatchers.levenshtein(10))
    assertThat(patchLarge.chunks).isNotEmpty()
  }

  @Test
  fun testRepair_duplicateContextLines() {
    // Hunk containing multiple duplicate context lines (e.g. two empty lines or closing braces)
    // This tests that perfectRepair uses index-based mapping instead of indexOf search.
    val sourceLines = listOf("common", "", "target", "", "common")
    val patch =
      TextPatch(
        listOf(
          DiffChunk(
            oldStart = 1,
            oldLength = 5,
            newStart = 1,
            newLength = 5,
            lines =
              listOf(
                DiffLine(LineType.CONTEXT, "common"),
                DiffLine(LineType.CONTEXT, ""), // duplicate context 1
                DiffLine(LineType.REMOVED, "target"),
                DiffLine(LineType.CONTEXT, ""), // duplicate context 2
                DiffLine(LineType.CONTEXT, "common"),
              ),
          )
        )
      )

    // Sliding window should perfectly find the exact match in source lines
    val repaired = patch.repair(sourceLines)
    assertThat(repaired!!.chunks).hasSize(1)
    val chunk = repaired.chunks[0]

    // Verify that the duplicate empty context lines are mapped to distinct, correct source line indices
    assertThat(chunk.lines[1].text).isEmpty()
    assertThat(chunk.lines[3].text).isEmpty()
  }

  @Test
  fun testCompute_levenshteinMatcherNegativeMaxDistance() {
    assertFailsWith<IllegalArgumentException> { TextPatch.Companion.LineMatchers.levenshtein(-1) }
  }

  @Test
  fun testSquash_overlappingEditsGracefullyMerged() {
    // patch1: replaces lines 1-2 with new lines 1-2
    val patch1 =
      TextPatch(
        listOf(
          DiffChunk(
            1,
            2,
            1,
            2,
            listOf(
              DiffLine(LineType.REMOVED, "old1"),
              DiffLine(LineType.REMOVED, "old2"),
              DiffLine(LineType.ADDED, "new1"),
              DiffLine(LineType.ADDED, "new2"),
            ),
          )
        )
      )

    // patch2: inserts a blank line at line 2 of intermediate space (overlapping inside patch1's modified block!)
    val patch2 = TextPatch(listOf(DiffChunk(2, 0, 2, 1, listOf(DiffLine(LineType.ADDED, "")))))

    // This verifies that our reconstruct logic gracefully merges these intermediate overlapping edits
    // into a single combined contiguous chunk instead of throwing overlap exceptions.
    val squashed = patch1.squash(patch2)
    assertThat(squashed.chunks).hasSize(1)

    val chunk = squashed.chunks[0]
    assertThat(chunk.oldStart).isEqualTo(1)
    assertThat(chunk.oldLength).isEqualTo(2)
    assertThat(chunk.newStart).isEqualTo(1)
    assertThat(chunk.newLength).isEqualTo(3) // original 2 additions + 1 blank line insertion = 3!
    assertThat(chunk.lines).hasSize(5) // 2 REMOVED + 3 ADDED = 5 lines!
  }

  @Test
  fun testSquash_overlappingAdditionsAtSameLineMerged() {
    // patch1: inserts 'a' at line 2 (pure addition, oldLength = 0)
    val patch1 = TextPatch(listOf(DiffChunk(2, 0, 2, 1, listOf(DiffLine(LineType.ADDED, "a")))))

    // patch2: inserts 'b' at line 2 of intermediate space (overlapping at the exact same insertion coordinate!)
    val patch2 = TextPatch(listOf(DiffChunk(2, 0, 2, 1, listOf(DiffLine(LineType.ADDED, "b")))))

    // This verifies that our reconstruct logic gracefully merges these overlapping additions
    // at the exact same coordinate into a single combined hunk in the correct sequential order!
    val squashed = patch1.squash(patch2)
    assertThat(squashed.chunks).hasSize(1)

    val chunk = squashed.chunks[0]
    assertThat(chunk.oldStart).isEqualTo(2)
    assertThat(chunk.oldLength).isEqualTo(0)
    assertThat(chunk.newStart).isEqualTo(2)
    assertThat(chunk.newLength).isEqualTo(2) // both additions merged!
    assertThat(chunk.lines).hasSize(2)
    assertThat(chunk.lines[0].text).isEqualTo("b") // standard squasher sorts second addition first on identical coordinates
    assertThat(chunk.lines[1].text).isEqualTo("a")
  }

  @Test
  fun testRepair_failedChunkReturnsNull() {
    // A patch with context lines that do not exist in the document
    val patch =
      TextPatch(
        listOf(
          DiffChunk(
            3,
            1,
            3,
            1,
            listOf(DiffLine(LineType.CONTEXT, "missing context line"), DiffLine(LineType.REMOVED, "old"), DiffLine(LineType.ADDED, "new")),
          )
        )
      )

    val sourceLines = listOf("line1", "line2", "line3")

    // This verifies that the strictly all-or-none repair method immediately returns null
    // if any single chunk cannot be re-anchored safely!
    val repaired = patch.repair(sourceLines)
    assertThat(repaired).isNull()
  }

  @Test
  fun testCompute_lcsNormalizesEditBlockOrderWhenNewIsLonger() {
    val before = "ctx1\nold1\nctx2\n"
    val after = "ctx1\nnew1\nnew2\nctx2\n"

    val patch = TextPatch.compute(before, after, contextLines = 1, algorithm = DiffAlgorithm.LCS)
    assertThat(patch.chunks).hasSize(1)
    assertThat(patch.chunks[0].lines)
      .containsExactly(
        DiffLine(LineType.CONTEXT, "ctx1"),
        DiffLine(LineType.REMOVED, "old1"),
        DiffLine(LineType.ADDED, "new1"),
        DiffLine(LineType.ADDED, "new2"),
        DiffLine(LineType.CONTEXT, "ctx2"),
      )
      .inOrder()
    assertThat(patch.apply(before)).isEqualTo(after)

    // Also verify when originalLines.size == newLines.size across the Hirschberg midpoint
    val equalBefore = "old1\nold2\n"
    val equalAfter = "new1\nnew2\n"
    val equalPatch = TextPatch.compute(equalBefore, equalAfter, contextLines = 0, algorithm = DiffAlgorithm.LCS)
    assertThat(equalPatch.chunks).hasSize(1)
    assertThat(equalPatch.chunks[0].lines)
      .containsExactly(
        DiffLine(LineType.REMOVED, "old1"),
        DiffLine(LineType.REMOVED, "old2"),
        DiffLine(LineType.ADDED, "new1"),
        DiffLine(LineType.ADDED, "new2"),
      )
      .inOrder()
  }

  @Test
  fun testSquash_manyAddedLinesSubsequentlyModified() {
    val diff1 =
      TextPatch.parse(
        """
        @@ -1,2 +1,4 @@
         a
        +b
        +b2
         c
        """
          .trimIndent()
      )
    val diff2 =
      TextPatch.parse(
        """
        @@ -1,4 +1,4 @@
         a
        -b
        +b modified
         b2
         c
        """
          .trimIndent()
      )

    val result = diff1.squash(diff2)
    assertThat(result.toUnifiedString())
      .isEqualTo(
        """
        @@ -1,2 +1,4 @@
         a
        +b modified
        +b2
         c
        \ No newline at end of file
        """
          .trimIndent()
      )
  }

  @Test
  fun testSquash_mergeTwoSingleLines() {
    val diff1 =
      TextPatch.parse(
        """
        @@ -22,1 +22,1 @@
        -        //a
        +        //ab
        """
          .trimIndent() + "\n"
      )
    val diff2 =
      TextPatch.parse(
        """
        @@ -22,1 +22,1 @@
        -        //ab
        +        //abc
        """
          .trimIndent() + "\n"
      )

    val result = diff1.squash(diff2)
    assertThat(result.toUnifiedString())
      .isEqualTo(
        """
        @@ -22 +22 @@
        -        //a
        +        //abc
        """
          .trimIndent()
      )
  }

  @Test
  fun testSquash_removedLineWithNearbyAdditionMerged() {
    val diff1 =
      TextPatch.parse(
        """
        @@ -1,4 +1,3 @@
         a
        -b
         c
         d
        """
          .trimIndent()
      )
    val diff2 =
      TextPatch.parse(
        """
        @@ -2,2 +2,3 @@
         c
        +x
         d
        """
          .trimIndent()
      )

    val result = diff1.squash(diff2)
    assertThat(result.toUnifiedString())
      .isEqualTo(
        """
        @@ -1,4 +1,4 @@
         a
        -b
         c
        +x
         d
        \ No newline at end of file
        """
          .trimIndent()
      )
  }

  @Test
  fun testSquash_twoAddsInSequentialOrder() {
    val diff1 = TextPatch(listOf(DiffChunk(1, 0, 1, 1, listOf(DiffLine(LineType.ADDED, "add line")))))
    val diff2 = TextPatch(listOf(DiffChunk(2, 0, 2, 1, listOf(DiffLine(LineType.ADDED, "new line should be after")))))

    val result = diff1.squash(diff2)
    assertThat(result.toUnifiedString())
      .isEqualTo(
        """
        @@ -0,0 +1,2 @@
        +add line
        +new line should be after
        """
          .trimIndent()
      )
  }

  @Test
  fun testSquash_twoNonOverlappingChanges() {
    val diff1 = TextPatch(listOf(DiffChunk(10, 1, 10, 0, listOf(DiffLine(LineType.REMOVED, "remove line")))))
    val diff2 = TextPatch(listOf(DiffChunk(1, 0, 1, 1, listOf(DiffLine(LineType.ADDED, "new line")))))

    val result = diff1.squash(diff2)
    assertThat(result.toUnifiedString())
      .isEqualTo(
        """
        @@ -0,0 +1 @@
        +new line
        @@ -10 +10,0 @@
        -remove line
        """
          .trimIndent()
      )
  }

  @Test
  fun testSquash_removeAndAddPermutations() {
    val before = "1\n2\n3\n4"

    // 1. Remove line 1, then add 'b' at line 2 of intermediate doc
    val p1a = TextPatch(listOf(DiffChunk(1, 1, 1, 0, listOf(DiffLine(LineType.REMOVED, "1")))))
    val p1b = TextPatch(listOf(DiffChunk(2, 0, 2, 1, listOf(DiffLine(LineType.ADDED, "b")))))
    val s1 = p1a.squash(p1b)
    assertThat(p1b.apply(p1a.apply(before))).isEqualTo("2\nb\n3\n4")
    assertThat(s1.apply(before)).isEqualTo("2\nb\n3\n4")

    // 2. Remove line 2, then add 'b' at line 2 of intermediate doc
    val p2a = TextPatch(listOf(DiffChunk(2, 1, 2, 0, listOf(DiffLine(LineType.REMOVED, "2")))))
    val p2b = TextPatch(listOf(DiffChunk(2, 0, 2, 1, listOf(DiffLine(LineType.ADDED, "b")))))
    val s2 = p2a.squash(p2b)
    assertThat(p2b.apply(p2a.apply(before))).isEqualTo("1\nb\n3\n4")
    assertThat(s2.apply(before)).isEqualTo("1\nb\n3\n4")

    // 3. Remove line 2, then add 'b' at line 3 of intermediate doc
    val p3a = TextPatch(listOf(DiffChunk(2, 1, 2, 0, listOf(DiffLine(LineType.REMOVED, "2")))))
    val p3b = TextPatch(listOf(DiffChunk(3, 0, 3, 1, listOf(DiffLine(LineType.ADDED, "b")))))
    val s3 = p3a.squash(p3b)
    assertThat(p3b.apply(p3a.apply(before))).isEqualTo("1\n3\nb\n4")
    assertThat(s3.apply(before)).isEqualTo("1\n3\nb\n4")
  }

  @Test
  fun testSquash_addAndRemovePermutations() {
    val before = "1\n2\n3\n4"

    // 1. Add 'b' at line 1, then remove line 2 ('1') of intermediate doc
    val p1a = TextPatch(listOf(DiffChunk(1, 0, 1, 1, listOf(DiffLine(LineType.ADDED, "b")))))
    val p1b = TextPatch(listOf(DiffChunk(2, 1, 2, 0, listOf(DiffLine(LineType.REMOVED, "1")))))
    val s1 = p1a.squash(p1b)
    assertThat(p1b.apply(p1a.apply(before))).isEqualTo("b\n2\n3\n4")
    assertThat(s1.apply(before)).isEqualTo("b\n2\n3\n4")

    // 2. Add 'b' at line 2, then remove line 2 ('b') of intermediate doc -> cancels out
    val p2a = TextPatch(listOf(DiffChunk(2, 0, 2, 1, listOf(DiffLine(LineType.ADDED, "b")))))
    val p2b = TextPatch(listOf(DiffChunk(2, 1, 2, 0, listOf(DiffLine(LineType.REMOVED, "b")))))
    val s2 = p2a.squash(p2b)
    assertThat(s2.isEmpty()).isTrue()
    assertThat(s2.apply(before)).isEqualTo(before)

    // 3. Add 'b' at line 2, then remove line 3 ('2') of intermediate doc
    val p3a = TextPatch(listOf(DiffChunk(2, 0, 2, 1, listOf(DiffLine(LineType.ADDED, "b")))))
    val p3b = TextPatch(listOf(DiffChunk(3, 1, 3, 0, listOf(DiffLine(LineType.REMOVED, "2")))))
    val s3 = p3a.squash(p3b)
    assertThat(p3b.apply(p3a.apply(before))).isEqualTo("1\nb\n3\n4")
    assertThat(s3.apply(before)).isEqualTo("1\nb\n3\n4")
  }

  @Test
  fun testSquash_removeAndRemove() {
    val before = "1\n2\n3\n4"
    val p1 = TextPatch(listOf(DiffChunk(2, 1, 2, 0, listOf(DiffLine(LineType.REMOVED, "2")))))
    val p2 = TextPatch(listOf(DiffChunk(2, 1, 2, 0, listOf(DiffLine(LineType.REMOVED, "3")))))
    val squashed = p1.squash(p2)

    assertThat(squashed.chunks).hasSize(1)
    assertThat(squashed.chunks[0].oldStart).isEqualTo(2)
    assertThat(squashed.chunks[0].oldLength).isEqualTo(2)
    assertThat(squashed.chunks[0].newLength).isEqualTo(0)
    assertThat(p2.apply(p1.apply(before))).isEqualTo("1\n4")
    assertThat(squashed.apply(before)).isEqualTo("1\n4")
  }

  @Test
  fun testApply_addingOneLineWithoutContext() {
    val before = "line 1: unchanged\nline 3: unchanged"
    val patch = TextPatch(listOf(DiffChunk(2, 0, 2, 1, listOf(DiffLine(LineType.ADDED, "line 2: added")))))
    assertThat(patch.apply(before)).isEqualTo("line 1: unchanged\nline 2: added\nline 3: unchanged")
  }

  @Test
  fun testApply_respectsAddsAndRemovesLastNewline() {
    // 1. Respect existing trailing newline
    val withNewline = "a\nb\nc\n"
    val patchWithNewline =
      TextPatch(
        listOf(
          DiffChunk(
            1,
            3,
            1,
            4,
            listOf(
              DiffLine(LineType.CONTEXT, "a"),
              DiffLine(LineType.REMOVED, "b"),
              DiffLine(LineType.ADDED, "b mod"),
              DiffLine(LineType.ADDED, "g added"),
              DiffLine(LineType.CONTEXT, "c", LineSeparator.LF),
            ),
          )
        )
      )
    assertThat(patchWithNewline.apply(withNewline)).isEqualTo("a\nb mod\ng added\nc\n")

    // 2. Respect missing trailing newline
    val withoutNewline = "a\nb\nc"
    val patchWithoutNewline =
      TextPatch.parse(
        """
        @@ -1,3 +1,4 @@
         a
        -b
        +b mod
        +g added
         c
        \ No newline at end of file
        """
          .trimIndent()
      )
    assertThat(patchWithoutNewline.apply(withoutNewline)).isEqualTo("a\nb mod\ng added\nc")

    // 3. Add trailing newline to a file that lacked one
    val addTrailingNewlinePatch =
      TextPatch(
        listOf(
          DiffChunk(
            1,
            3,
            1,
            3,
            listOf(
              DiffLine(LineType.CONTEXT, "a"),
              DiffLine(LineType.CONTEXT, "b"),
              DiffLine(LineType.REMOVED, "c", LineSeparator.NONE),
              DiffLine(LineType.ADDED, "c", LineSeparator.LF),
            ),
          )
        )
      )
    assertThat(addTrailingNewlinePatch.apply("a\nb\nc")).isEqualTo("a\nb\nc\n")

    // 4. Remove trailing newline from a file that had one
    val removeTrailingNewlinePatch =
      TextPatch.parse(
        """
        @@ -1,3 +1,3 @@
         a
         b
        -c
        +c
        \ No newline at end of file
        """
          .trimIndent()
      )
    assertThat(removeTrailingNewlinePatch.apply("a\nb\nc\n")).isEqualTo("a\nb\nc")
  }

  @Test
  fun testApply_emptyDiffAndEmptyDocument() {
    val emptyPatch = TextPatch.parse("")
    assertThat(emptyPatch.apply("a\nb\nc\n")).isEqualTo("a\nb\nc\n")

    val addThreeLines =
      TextPatch(
        listOf(
          DiffChunk(
            1,
            0,
            1,
            3,
            listOf(DiffLine(LineType.ADDED, "a"), DiffLine(LineType.ADDED, "b"), DiffLine(LineType.ADDED, "c")),
          )
        )
      )
    assertThat(addThreeLines.apply("")).isEqualTo("a\nb\nc\n")
  }

  @Test
  fun testApply_preservesTrailingWhitespaceOnLines() {
    val before = "1  \n2"
    val patch = TextPatch(listOf(DiffChunk(1, 1, 1, 1, listOf(DiffLine(LineType.REMOVED, "1  "), DiffLine(LineType.ADDED, "a    ")))))
    assertThat(patch.apply(before)).isEqualTo("a    \n2")
  }

  @Test
  fun testRepair_multipleChunksWrongOrder() {
    val document =
      """
      alpha
      bravo
      charlie (context)
      delta (removed)
      echo (context)
      foxtrot
      golf
      hotel
      india (context)
      juliett (removed)
      kilo (context)
      lima
      """
        .trimIndent()

    // In the malformed diff, the 'india' chunk is erroneously placed at line 1 and the
    // 'charlie' chunk is erroneously placed at line 20 (reversed relative to the actual document).
    val malformedDiffText =
      """
      @@ -1,3 +1,2 @@
       india (context)
      -juliett (removed)
       kilo (context)
      @@ -20,3 +19,2 @@
       charlie (context)
      -delta (removed)
       echo (context)
      """
        .trimIndent()

    val patch = TextPatch.parse(malformedDiffText)
    val repaired = patch.repair(document.splitWithLineSeparators())

    assertThat(repaired!!.toUnifiedString())
      .isEqualTo(
        """
        @@ -3,3 +3,2 @@
         charlie (context)
        -delta (removed)
         echo (context)
        @@ -9,3 +8,2 @@
         india (context)
        -juliett (removed)
         kilo (context)
        """
          .trimIndent()
      )
  }

  @Test
  fun testRepair_longestLineDuplicated() {
    val document =
      """
      header
      header
      first context
      line to remove
      THE IMPORTANT ANCHOR LINE
      another line to remove
      last context
      footer
      do not pick the next one
      THE IMPORTANT ANCHOR LINE
      """
        .trimIndent()

    val malformedDiffText =
      """
      @@ -10,5 +10,3 @@
       first context
      -line to remove
       THE IMPORTANT ANCHOR LINE
      -another line to remove
       last context
      """
        .trimIndent()

    val patch = TextPatch.parse(malformedDiffText)
    val repaired = patch.repair(document.splitWithLineSeparators())

    assertThat(repaired!!.toUnifiedString())
      .isEqualTo(
        """
        @@ -3,5 +3,3 @@
         first context
        -line to remove
         THE IMPORTANT ANCHOR LINE
        -another line to remove
         last context
        """
          .trimIndent()
      )
  }

  @Test
  fun testRepair_missingNewlineAtEnd() {
    val docNoNewLine = "a\nb\nc"
    val docWithNewLine = "a\nb\nc\n"

    val diffWithNewLine =
      DiffChunk(
        2,
        2,
        2,
        2,
        listOf(
          DiffLine(LineType.REMOVED, "b"),
          DiffLine(LineType.REMOVED, "c", LineSeparator.LF),
          DiffLine(LineType.ADDED, "b2"),
          DiffLine(LineType.ADDED, "c2", LineSeparator.LF),
        ),
      )
    val diffNoNewLine =
      DiffChunk(
        2,
        2,
        2,
        2,
        listOf(
          DiffLine(LineType.REMOVED, "b"),
          DiffLine(LineType.REMOVED, "c", LineSeparator.NONE),
          DiffLine(LineType.ADDED, "b2"),
          DiffLine(LineType.ADDED, "c2", LineSeparator.LF),
        ),
      )

    val r1 = TextPatch(listOf(diffWithNewLine)).repair(docNoNewLine.splitWithLineSeparators())
    assertThat(r1!!.chunks[0]).isEqualTo(diffNoNewLine)

    val r2 = TextPatch(listOf(diffNoNewLine)).repair(docWithNewLine.splitWithLineSeparators())
    assertThat(r2!!.chunks[0]).isEqualTo(diffWithNewLine)
  }

  @Test
  fun testRepair_picksClosestToOriginal() {
    val document =
      """
      header
      header
      first context
      line to remove
      THE LINE TO DELETE
      another line to remove
      last context
      footer
      THE LINE TO DELETE
      do not pick this one
      """
        .trimIndent()

    val patchNearFirst =
      TextPatch.parse(
        """
        @@ -4,1 +4,0 @@
        -THE LINE TO DELETE
        """
          .trimIndent()
      )
    val repaired1 = patchNearFirst.repair(document.splitWithLineSeparators())
    assertThat(repaired1!!.chunks[0].oldStart).isEqualTo(5)

    val patchNearSecond =
      TextPatch.parse(
        """
        @@ -24,1 +24,0 @@
        -THE LINE TO DELETE
        """
          .trimIndent()
      )
    val repaired2 = patchNearSecond.repair(document.splitWithLineSeparators())
    assertThat(repaired2!!.chunks[0].oldStart).isEqualTo(9)
  }

  @Test
  fun testRepair_failsWhenNoContextLinesProvided() {
    val document = "some text\n"
    val pureAddPatch = TextPatch(listOf(DiffChunk(1, 0, 1, 1, listOf(DiffLine(LineType.ADDED, "an added line")))))
    assertThat(pureAddPatch.repair(document.splitWithLineSeparators())).isNull()
  }

  @Test
  fun testRepair_handlesAddedLinesAtBeginning() {
    val document = "context line\n"
    val originalDiff =
      """
      @@ -1,1 +1,1 @@
      +an added line
      +added another line
       context line
      """
        .trimIndent()

    val patch = TextPatch.parse(originalDiff)
    val repaired = patch.repair(document.splitWithLineSeparators())
    assertThat(repaired!!.chunks).hasSize(1)
    assertThat(repaired.chunks[0].oldStart).isEqualTo(1)
    assertThat(repaired.chunks[0].oldLength).isEqualTo(1)
    assertThat(repaired.chunks[0].newStart).isEqualTo(1)
    assertThat(repaired.chunks[0].newLength).isEqualTo(3)
  }

  @Test
  fun testRepair_removesDuplicatedChunks() {
    val document = "context line\n"
    val originalDiff =
      """
      @@ -1,1 +1,1 @@
      -context line
      +new line

      @@ -10,1 +10,1 @@
      -context line
      +new line
      """
        .trimIndent() + "\n"

    val patch = TextPatch.parse(originalDiff)
    assertThat(patch.chunks).hasSize(2)
    val repaired = patch.repair(document.splitWithLineSeparators())
    assertThat(repaired!!.chunks).hasSize(1)
    assertThat(repaired.toUnifiedString())
      .isEqualTo(
        """
        @@ -1 +1 @@
        -context line
        +new line
        """
          .trimIndent()
      )
  }

  @Test
  fun testRepair_prefersCloserPerfectMatchOverMismatchedNewlines() {
    val document =
      """
      fun test() {

          println("a")
      }

      fun test() {
          println("a")
      }


      """
        .trimIndent()

    val diffText =
      """
      @@ -1,4 +1,3 @@
       fun test() {
      -
      -    println("a")
      +    println("A")
       }
      """
        .trimIndent()

    val patch = TextPatch.parse(diffText)
    val repaired = patch.repair(document.splitWithLineSeparators())

    assertThat(repaired!!.toUnifiedString())
      .isEqualTo(
        """
        @@ -1,4 +1,3 @@
         fun test() {
        -
        -    println("a")
        +    println("A")
         }
        """
          .trimIndent()
      )
  }

  @Test
  fun testRepair_usesCloserCandidates() {
    val document =
      """
      fun test() {

            println("a")
      }


      fun test() {

          println("a")
      }

      """
        .trimIndent()

    val diffText =
      """
      @@ -7,5 +7,3 @@
       fun test() {
      -
      -
      -
      -    println("a")
      +    println("A")
       }
      """
        .trimIndent()

    val patch = TextPatch.parse(diffText)
    val repaired = patch.repair(document.splitWithLineSeparators())

    assertThat(repaired!!.toUnifiedString())
      .isEqualTo(
        """
        @@ -7,4 +7,3 @@
         fun test() {
        -
        -    println("a")
        +    println("A")
         }
        """
          .trimIndent()
      )
  }

  @Test
  fun testRepair_preservesNewlines() {
    val document =
      """
      fun test() {
          println("a")
      }


      fun test() {
          println("a")
      }

      """
        .trimIndent()

    val diffText =
      """
      @@ -3,6 +3,7 @@
       }
      ${" "}
      +val bar = 0
      ${" "}
      ${" "}
       fun test() {
      """
        .trimIndent()

    val patch = TextPatch.parse(diffText)
    val repaired = patch.repair(document.splitWithLineSeparators())

    assertThat(repaired!!.toUnifiedString())
      .isEqualTo(
        """
        @@ -3,4 +3,5 @@
         }
        ${" "}
        +val bar = 0
        ${" "}
         fun test() {
        """
          .trimIndent()
      )
  }

  @Test
  fun testRepair_handlesExtraEndingContextNewlines() {
    val document =
      """
      fun test() {
          println("a")
      }


      """
        .trimIndent()

    val diffText =
      """
      @@ -4,4 +4,1 @@
       }
      -
      -
      -
      """
        .trimIndent()

    val patch = TextPatch.parse(diffText)
    val repaired = patch.repair(document.splitWithLineSeparators())

    assertThat(repaired!!.toUnifiedString())
      .isEqualTo(
        """
        @@ -3,2 +3 @@
         }
        -
        """
          .trimIndent()
      )
  }

  @Test
  fun testCompute_myersLargeInsertionReplacingSingleLine() {
    // After prefix/suffix trimming the middle region has no common lines and an edit distance far above the budget.
    val prefix = (1..300).joinToString("") { "prefix line $it\n" }
    val suffix = (1..300).joinToString("") { "suffix line $it\n" }
    val inserted = (1..45_000).joinToString("") { "inserted json line $it\n" }

    val before = prefix + "old middle line\n" + suffix
    val after = prefix + inserted + suffix

    val patch = TextPatch.compute(before, after, contextLines = 0, algorithm = DiffAlgorithm.MYERS)

    assertThat(patch.linesRemoved).isEqualTo(1)
    assertThat(patch.linesAdded).isEqualTo(45_000)
    assertThat(patch.apply(before)).isEqualTo(after)
  }

  @Test
  fun testCompute_myersLargeInterleavedInsertionIsMinimal() {
    // 20,000 shared lines with a new unique line inserted after every 5th one: D = 4,000, within the budget, which forces deep recursion
    // through the middle-snake split path.
    val beforeLines = (0 until 20_000).map { "shared line $it\n" }
    val afterLines = buildList {
      beforeLines.forEachIndexed { i, line ->
        add(line)
        if (i % 5 == 4) add("inserted line $i\n")
      }
    }
    val before = beforeLines.joinToString("")
    val after = afterLines.joinToString("")

    val patch = TextPatch.compute(before, after, contextLines = 3, algorithm = DiffAlgorithm.MYERS)

    assertThat(patch.linesRemoved).isEqualTo(0)
    assertThat(patch.linesAdded).isEqualTo(4_000)
    assertThat(patch.apply(before)).isEqualTo(after)
  }

  @Test
  fun testCompute_myersFullyReplacedBodyWithLargeEditDistance() {
    val prefix = "header 1\nheader 2\n"
    val suffix = "footer 1\nfooter 2"
    val oldBody = (1..2_500).joinToString("") { "old_body_$it\n" }
    val newBody = (1..2_500).joinToString("") { "new_body_$it\n" }

    val before = prefix + oldBody + suffix
    val after = prefix + newBody + suffix

    val patch = TextPatch.compute(before, after, contextLines = 1, algorithm = DiffAlgorithm.MYERS)

    assertThat(patch.linesRemoved).isEqualTo(2_500)
    assertThat(patch.linesAdded).isEqualTo(2_500)
    assertThat(patch.apply(before)).isEqualTo(after)
  }

  @Test
  fun testCompute_myersInterleavedEditsAndLineSeparators() {
    val before = "keep1\r\ndel1\r\nkeep2\r\nreplace_old\r\nkeep3"
    val after = "keep1\r\nkeep2\r\nadd1\r\nreplace_new\r\nkeep3\r\ntrailing"

    val patch = TextPatch.compute(before, after, contextLines = 1, algorithm = DiffAlgorithm.MYERS)

    assertThat(patch.apply(before)).isEqualTo(after)
    assertThat(patch.invert().apply(after)).isEqualTo(before)
  }

  @Test
  fun testCompute_myersLargeScatteredEditDistanceIsMinimal() {
    // 20,000 unique lines per side; every 10th line is replaced, so LCS = 18,000 and the minimal edit distance D = 4,000.
    val lineCount = 20_000
    val beforeLines = (0 until lineCount).map { "line $it\n" }
    val afterLines = beforeLines.mapIndexed { i, line -> if (i % 10 == 5) "changed $i\n" else line }
    val before = beforeLines.joinToString("")
    val after = afterLines.joinToString("")

    val patch = TextPatch.compute(before, after, contextLines = 3, algorithm = DiffAlgorithm.MYERS)

    assertThat(patch.linesRemoved).isEqualTo(2_000)
    assertThat(patch.linesAdded).isEqualTo(2_000)
    assertThat(patch.linesAdded + patch.linesRemoved).isEqualTo(4_000)
    assertThat(patch.apply(before)).isEqualTo(after)
  }

  @Test
  fun testCompute_myersLargeDisjointInputsHitEditDistanceBudget() {
    // No common lines and D = 60,000 far exceeds the edit-distance budget, so each bisection must stop early and split heuristically
    // instead of running the full O((N+M)D) search (~2 * 10^9 line comparisons). With nothing to align, the result is still a full
    // removal / addition.
    val lineCount = 30_000
    val before = (1..lineCount).joinToString("") { "old line $it\n" }
    val after = (1..lineCount).joinToString("") { "new line $it\n" }

    val patch = TextPatch.compute(before, after, contextLines = 3, algorithm = DiffAlgorithm.MYERS)

    assertThat(patch.linesRemoved).isEqualTo(lineCount)
    assertThat(patch.linesAdded).isEqualTo(lineCount)
    assertThat(patch.apply(before)).isEqualTo(after)
    assertEditBlocksNormalized(patch)
  }

  @Test
  fun testCompute_myersMatchesLcsEditDistanceOnRandomInputs() {
    // Both engines compute a shortest edit script, so their total edit counts must agree, and every Myers patch must apply cleanly.
    val random = Random(42)
    repeat(500) {
      val before = (0 until random.nextInt(0, 40)).joinToString("") { "${'a' + random.nextInt(4)}\n" }
      val after = (0 until random.nextInt(0, 40)).joinToString("") { "${'a' + random.nextInt(4)}\n" }

      val myers = TextPatch.compute(before, after, contextLines = 0, algorithm = DiffAlgorithm.MYERS)
      val lcs = TextPatch.compute(before, after, contextLines = 0, algorithm = DiffAlgorithm.LCS)

      assertThat(myers.apply(before)).isEqualTo(after)
      assertThat(myers.linesAdded + myers.linesRemoved).isEqualTo(lcs.linesAdded + lcs.linesRemoved)
    }
  }

  @Test
  fun testCompute_myersScatteredEditsAboveBudgetKeepAlignment() {
    // 60,000 unique lines per side; every 10th line is replaced, so D = 12,000 exceeds the 10,000 budget. The over-budget split must keep
    // the alignment found so far instead of replacing the whole file.
    val lineCount = 60_000
    val trueEditDistance = 12_000
    val beforeLines = (0 until lineCount).map { "line $it\n" }
    val afterLines = beforeLines.mapIndexed { i, line -> if (i % 10 == 5) "changed $i\n" else line }
    val before = beforeLines.joinToString("")
    val after = afterLines.joinToString("")

    val patch = TextPatch.compute(before, after, contextLines = 3, algorithm = DiffAlgorithm.MYERS)

    assertThat(patch.apply(before)).isEqualTo(after)
    assertThat(patch.linesAdded + patch.linesRemoved).isAtMost(3 * trueEditDistance)
    assertThat(patch.linesAdded + patch.linesRemoved).isLessThan(2 * lineCount)
  }

  @Test
  fun testComputeMyers_editDistanceAtBudgetIsMinimal() {
    // Shared line "c" in the middle; the shortest script deletes a1..a4 and inserts b1..b4, so D = 8 == budget.
    val before = "a1\na2\na3\na4\nc\n"
    val after = "c\nb1\nb2\nb3\nb4\n"

    val myers = TextPatch.computeMyers(before, after, contextLines = 0, maxEditDistance = 8)
    val lcs = TextPatch.compute(before, after, contextLines = 0, algorithm = DiffAlgorithm.LCS)

    assertThat(myers.apply(before)).isEqualTo(after)
    assertThat(myers.linesRemoved).isEqualTo(4)
    assertThat(myers.linesAdded).isEqualTo(4)
    assertThat(myers.linesAdded + myers.linesRemoved).isEqualTo(lcs.linesAdded + lcs.linesRemoved)
  }

  @Test
  fun testComputeMyers_editDistanceAboveBudgetUsesHeuristicSplit() {
    // Shared line "c" in the middle; the shortest script has D = 10 > budget 8, so the search stops before reaching "c" and the heuristic
    // split produces a correct but non-minimal script.
    val before = "a1\na2\na3\na4\na5\nc\n"
    val after = "c\nb1\nb2\nb3\nb4\nb5\n"

    val myers = TextPatch.computeMyers(before, after, contextLines = 0, maxEditDistance = 8)
    val lcs = TextPatch.compute(before, after, contextLines = 0, algorithm = DiffAlgorithm.LCS)

    assertThat(lcs.linesAdded + lcs.linesRemoved).isEqualTo(10)
    assertThat(myers.apply(before)).isEqualTo(after)
    assertThat(myers.invert().apply(after)).isEqualTo(before)
    assertThat(myers.linesAdded + myers.linesRemoved).isGreaterThan(lcs.linesAdded + lcs.linesRemoved)
  }

  @Test
  fun testComputeMyers_tinyBudgetOnRandomInputsAppliesCleanly() {
    // Tiny budgets force the over-budget heuristic split at almost every recursion level.
    val random = Random(7)
    for (budget in 0..4) {
      repeat(500) {
        val before = (0 until random.nextInt(0, 40)).joinToString("") { "${'a' + random.nextInt(4)}\n" }
        val after = (0 until random.nextInt(0, 40)).joinToString("") { "${'a' + random.nextInt(4)}\n" }

        val myers = TextPatch.computeMyers(before, after, contextLines = 0, maxEditDistance = budget)

        assertThat(myers.apply(before)).isEqualTo(after)
      }
    }
  }

  @Test
  fun testComputeMyers_heuristicSplitNormalizesEditBlocks() {
    // D = 10 > budget 8 forces the heuristic split, which produces adjacent edit regions with no context line between them.
    val before = "a1\na2\na3\na4\na5\nc\n"
    val after = "c\nb1\nb2\nb3\nb4\nb5\n"

    val myers = TextPatch.computeMyers(before, after, contextLines = 0, maxEditDistance = 8)

    assertThat(myers.apply(before)).isEqualTo(after)
    assertEditBlocksNormalized(myers)
  }

  @Test
  fun testComputeMyers_editDistanceAtOddBudgetIsMinimal() {
    // Shared line "c"; the shortest script deletes a1, a2 and inserts b1, so D = 3 == budget.
    val before = "a1\na2\nc\n"
    val after = "c\nb1\n"

    val myers = TextPatch.computeMyers(before, after, contextLines = 0, maxEditDistance = 3)
    val lcs = TextPatch.compute(before, after, contextLines = 0, algorithm = DiffAlgorithm.LCS)

    assertThat(myers.apply(before)).isEqualTo(after)
    assertThat(myers.linesRemoved).isEqualTo(2)
    assertThat(myers.linesAdded).isEqualTo(1)
    assertThat(myers.linesAdded + myers.linesRemoved).isEqualTo(lcs.linesAdded + lcs.linesRemoved)
  }

  @Test
  fun testComputeMyers_budgetEqualToEditDistanceIsMinimalOnRandomInputs() {
    // A budget exactly equal to the true edit distance D (odd or even) must still yield a minimal script.
    val random = Random(11)
    repeat(500) {
      val before = (0 until random.nextInt(0, 40)).joinToString("") { "${'a' + random.nextInt(4)}\n" }
      val after = (0 until random.nextInt(0, 40)).joinToString("") { "${'a' + random.nextInt(4)}\n" }

      val lcs = TextPatch.compute(before, after, contextLines = 0, algorithm = DiffAlgorithm.LCS)
      val editDistance = lcs.linesAdded + lcs.linesRemoved
      val myers = TextPatch.computeMyers(before, after, contextLines = 0, maxEditDistance = editDistance)

      assertThat(myers.apply(before)).isEqualTo(after)
      assertThat(myers.linesAdded + myers.linesRemoved).isEqualTo(editDistance)
    }
  }

  @Test
  fun testComputeMyers_tinyBudgetWithMatchesNearEndAppliesCleanly() {
    // Each region starts with unrelated lines and ends with shared lines (followed by a differing last line so suffix trimming does not
    // remove them), so the reverse search makes more progress than the forward search and drives the heuristic split.
    val random = Random(13)
    for (budget in 0..4) {
      repeat(500) {
        val shared = (0 until random.nextInt(0, 15)).map { "${'a' + random.nextInt(4)}\n" }
        val before = (0 until random.nextInt(0, 20)).joinToString("") { "old $it\n" } + shared.joinToString("") + "old end\n"
        val after = (0 until random.nextInt(0, 20)).joinToString("") { "new $it\n" } + shared.joinToString("") + "new end\n"

        val myers = TextPatch.computeMyers(before, after, contextLines = 0, maxEditDistance = budget)

        assertThat(myers.apply(before)).isEqualTo(after)
        assertThat(myers.invert().apply(after)).isEqualTo(before)
        assertEditBlocksNormalized(myers)
      }
    }
  }

  @Test
  fun testComputeMyers_negativeBudgetIsRejected() {
    assertFailsWith<IllegalArgumentException> { TextPatch.computeMyers("a\n", "b\n", contextLines = 0, maxEditDistance = -1) }
    assertFailsWith<IllegalArgumentException> { TextPatch.computeMyers("", "", contextLines = 0, maxEditDistance = -1) }
  }

  @Test
  fun testComputeMyers_maxIntBudgetIsUnboundedOnRandomInputs() {
    // Int.MAX_VALUE must behave as an unbounded search without overflowing the budget arithmetic.
    val random = Random(23)
    repeat(500) {
      val before = (0 until random.nextInt(0, 40)).joinToString("") { "${'a' + random.nextInt(4)}\n" }
      val after = (0 until random.nextInt(0, 40)).joinToString("") { "${'a' + random.nextInt(4)}\n" }

      val myers = TextPatch.computeMyers(before, after, contextLines = 0, maxEditDistance = Int.MAX_VALUE)
      val lcs = TextPatch.compute(before, after, contextLines = 0, algorithm = DiffAlgorithm.LCS)

      assertThat(myers.apply(before)).isEqualTo(after)
      assertThat(myers.linesAdded + myers.linesRemoved).isEqualTo(lcs.linesAdded + lcs.linesRemoved)
    }
  }

  @Test
  fun testCompute_myersIgnoreWhitespaceMatchesLcsOnRandomInputs() {
    // Fuzzy matches are found by prefix/suffix trimming and by both the forward and reverse searches. Context lines must carry the original
    // text so the patch applies, and IGNORE_WHITESPACE is an equivalence relation, so both engines must agree on the minimal edit count.
    val random = Random(17)
    repeat(500) {
      val before = randomWhitespacePaddedText(random)
      val after = randomWhitespacePaddedText(random)

      val myers =
        TextPatch.compute(before, after, contextLines = 0, algorithm = DiffAlgorithm.MYERS, lineMatcher = LineMatchers.IGNORE_WHITESPACE)
      val lcs =
        TextPatch.compute(before, after, contextLines = 0, algorithm = DiffAlgorithm.LCS, lineMatcher = LineMatchers.IGNORE_WHITESPACE)

      val result = myers.apply(before)
      assertThat(result.splitWithLineSeparators().map { it.trim() }).isEqualTo(after.splitWithLineSeparators().map { it.trim() })
      assertThat(myers.linesAdded + myers.linesRemoved).isEqualTo(lcs.linesAdded + lcs.linesRemoved)
    }
  }

  @Test
  fun testComputeMyers_ignoreWhitespaceWithTinyBudgetAppliesCleanly() {
    // A tiny budget forces the heuristic split, which must also honor the fuzzy matcher and keep the original text on context lines.
    val random = Random(19)
    repeat(500) {
      val before = randomWhitespacePaddedText(random)
      val after = randomWhitespacePaddedText(random)

      val myers = TextPatch.computeMyers(before, after, contextLines = 0, maxEditDistance = 2, lineMatcher = LineMatchers.IGNORE_WHITESPACE)

      val result = myers.apply(before)
      assertThat(result.splitWithLineSeparators().map { it.trim() }).isEqualTo(after.splitWithLineSeparators().map { it.trim() })
      assertEditBlocksNormalized(myers)
    }
  }

  @Test
  fun testCompute_lcsTrimsSharedPrefixAndSuffixInLinearComparisons() {
    // 15,000-line file with a single changed line in the middle: without outer prefix/suffix trimming, Hirschberg DP performs ~4.5e8
    // comparisons; with trimming (plus LCS_TRIM_MARGIN = 16), it stays linear (~17k comparisons).
    val prefix = (1..7_500).joinToString("") { "shared prefix line $it\n" }
    val suffix = (1..7_499).joinToString("") { "shared suffix line $it\n" }
    val before = prefix + "old middle line\n" + suffix
    val after = prefix + "new middle line\n" + suffix

    var comparisons = 0L
    val lcs =
      TextPatch.compute(before, after, contextLines = 2, algorithm = DiffAlgorithm.LCS) { a, b ->
        comparisons++
        a == b
      }
    val myers = TextPatch.compute(before, after, contextLines = 2, algorithm = DiffAlgorithm.MYERS)

    assertThat(comparisons).isLessThan(50_000L)
    assertThat(lcs.toUnifiedString()).isEqualTo(myers.toUnifiedString())
    assertThat(lcs.apply(before)).isEqualTo(after)
  }

  @Test
  fun testCompute_lcsIdenticalLargeFilesCompleteInLinearComparisons() {
    val text = (1..15_000).joinToString("") { "unchanged line $it\n" }

    var comparisons = 0L
    val patch =
      TextPatch.compute(text, text, contextLines = 2, algorithm = DiffAlgorithm.LCS) { a, b ->
        comparisons++
        a == b
      }

    assertThat(patch.isEmpty()).isTrue()
    assertThat(comparisons).isEqualTo(15_000L)
  }

  @Test
  fun testCompute_lcsPreservesClosingBraceTieBreakingAcrossTrimBoundary() {
    // Shared header/footer exceed LCS_TRIM_MARGIN (16) so outer trimming activates. Keeping the 16-line margin prevents greedy prefix
    // trimming from pinning defaultConfig's closing brace before lintOptions, preserving full-file Hirschberg hunk boundaries.
    val header = (1..40).joinToString("") { "// header $it\n" }
    val footer = (1..40).joinToString("") { "// footer $it\n" }
    val before =
      header +
        """
        android {
          defaultConfig {
            versionCode = 1
            versionName = "1.0"
          }
          lintOptions {
            isCheckDependencies = true
          }
        }
        """
          .trimIndent() +
        "\n" +
        footer
    val after =
      header +
        """
        android {
          defaultConfig {
            versionCode = 1
            versionName = "1.0"
          }
            lint {
                checkDependencies = true
            }
        }
        """
          .trimIndent() +
        "\n" +
        footer

    val patch = TextPatch.compute(before, after, contextLines = 2, algorithm = DiffAlgorithm.LCS)

    assertThat(patch.toUnifiedString()).contains("-  }\n-  lintOptions {\n-    isCheckDependencies = true\n   }\n+    lint {")
    assertThat(patch.apply(before)).isEqualTo(after)
  }

  @Test
  fun testCompute_lcsIgnoreWhitespaceRetainsOriginalContextWhenAfterIsLonger() {
    // When after has more lines than before, diffLinesLcsInternal transposes the lists for O(min(N, M)) space; CONTEXT lines must still
    // carry before's original text so TextPatch.apply succeeds under fuzzy matchers.
    val before = "  keep_prefix\nold_mid\n  keep_suffix\n"
    val after = "keep_prefix  \nnew_mid_1\nnew_mid_2\nkeep_suffix  \n"

    val lcs =
      TextPatch.compute(before, after, contextLines = 1, algorithm = DiffAlgorithm.LCS, lineMatcher = LineMatchers.IGNORE_WHITESPACE)

    val result = lcs.apply(before)
    assertThat(result.splitWithLineSeparators().map { it.trim() }).isEqualTo(after.splitWithLineSeparators().map { it.trim() })
  }

  @Test
  fun testCompute_lcsIgnoreWhitespaceRetainsOriginalContextAcrossTrimBoundaryWhenAfterIsLonger() {
    // Shared header/footer exceed LCS_TRIM_MARGIN (16) and differ in surrounding whitespace, with contextLines = 25 spanning both the
    // trimmed prefix/suffix and the transposed middle window so CONTEXT anchoring to originalLines is verified on both paths together.
    val beforeHeader = (1..40).joinToString("") { "  header $it\n" }
    val afterHeader = (1..40).joinToString("") { "header $it  \n" }
    val beforeFooter = (1..40).joinToString("") { "  footer $it\n" }
    val afterFooter = (1..40).joinToString("") { "footer $it  \n" }
    val before = beforeHeader + "old_mid\n" + beforeFooter
    val after = afterHeader + "new_mid_1\nnew_mid_2\n" + afterFooter

    val lcs =
      TextPatch.compute(before, after, contextLines = 25, algorithm = DiffAlgorithm.LCS, lineMatcher = LineMatchers.IGNORE_WHITESPACE)

    assertThat(lcs.linesRemoved).isEqualTo(1)
    assertThat(lcs.linesAdded).isEqualTo(2)
    val result = lcs.apply(before)
    assertThat(result.splitWithLineSeparators().map { it.trim() }).isEqualTo(after.splitWithLineSeparators().map { it.trim() })
  }

  @Test
  fun testCompute_lcsAsymmetricMatcherPreservesArgumentOrderWhenAfterIsLonger() {
    // When after is longer than before, diffLinesLcsInternal transposes the lists for O(min(N, M)) space. Using an asymmetric matcher
    // ensures (originalLine, newLine) argument order is preserved across the transpose.
    val before = "keep_a\nold_mid\nkeep_b\n"
    val after = "keep_a_extended\nnew_mid_1\nnew_mid_2\nkeep_b_extended\n"
    val asymmetricMatcher: (String, String) -> Boolean = { orig, new -> new.startsWith(orig.trim()) }

    val lcs = TextPatch.compute(before, after, contextLines = 1, algorithm = DiffAlgorithm.LCS, lineMatcher = asymmetricMatcher)

    assertThat(lcs.linesRemoved).isEqualTo(1)
    assertThat(lcs.linesAdded).isEqualTo(2)
    val appliedLines = lcs.apply(before).splitWithLineSeparators()
    val afterLines = after.splitWithLineSeparators()
    assertThat(appliedLines).hasSize(afterLines.size)
    appliedLines.zip(afterLines).forEach { (actual, expected) -> assertThat(asymmetricMatcher(actual, expected)).isTrue() }
  }

  /** Returns up to 40 newline-terminated lines over a 4-letter alphabet, each padded with random leading and trailing whitespace. */
  private fun randomWhitespacePaddedText(random: Random): String {
    val padding = listOf("", " ", "  ", "\t")
    return (0 until random.nextInt(0, 40)).joinToString("") {
      padding.random(random) + ('a' + random.nextInt(4)) + padding.random(random) + "\n"
    }
  }

  /** Asserts that within every run of non-CONTEXT lines, no REMOVED line follows an ADDED line. */
  private fun assertEditBlocksNormalized(patch: TextPatch) {
    for (chunk in patch.chunks) {
      var seenAddedInBlock = false
      for ((index, line) in chunk.lines.withIndex()) {
        when (line.type) {
          LineType.CONTEXT -> seenAddedInBlock = false
          LineType.ADDED -> seenAddedInBlock = true
          LineType.REMOVED ->
            if (seenAddedInBlock) {
              throw AssertionError("REMOVED line after ADDED line at index $index of chunk starting at old line ${chunk.oldStart}")
            }
        }
      }
    }
  }
}
