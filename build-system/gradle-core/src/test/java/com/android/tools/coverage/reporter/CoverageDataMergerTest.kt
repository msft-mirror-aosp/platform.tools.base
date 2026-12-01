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

package com.android.tools.coverage.reporter

import com.android.tools.coverage.proto.CoverageMetadataProto.BlockMetadata
import com.android.tools.coverage.proto.CoverageMetadataProto.ClassMetadata
import com.android.tools.coverage.proto.CoverageMetadataProto.CoverageMetadata
import com.android.tools.coverage.proto.CoverageMetadataProto.LineMetadata
import com.android.tools.coverage.proto.CoverageMetadataProto.MethodMetadata
import com.google.common.truth.Truth.assertThat
import java.util.BitSet
import org.junit.Test

class CoverageDataMergerTest {

  private val merger = CoverageDataMerger()

  @Test
  fun aBlockIsHitWhenAnyRunHitsIt() {
    // Each run takes one branch of the same method, and numbers its blocks differently.
    val thenRun = run(listOf(fooClass(ifMethod("bar", ifId = 10, thenId = 11, elseId = 12))), 10, 11)
    val elseRun = run(listOf(fooClass(ifMethod("bar", ifId = 3, thenId = 5, elseId = 9))), 3, 9)

    for (singleRun in listOf(thenRun, elseRun)) {
      val report = report(singleRun)
      assertThat(report.instructions).isEqualTo(Counter(covered = 6, missed = 4))
      assertThat(report.branches).isEqualTo(Counter(covered = 1, missed = 1))
    }

    val report = report(merger.merge(listOf(thenRun, elseRun)))

    // Every counter is that of a single run of both branches, from the method up to the report and in the lines of the source file.
    val pkg = report.packages.getValue("com/example")
    val method = pkg.classes.getValue("com/example/Foo").methods.single()
    for (element in listOf(method, pkg.classes.getValue("com/example/Foo"), pkg.sourceFiles.getValue("Foo.kt"), pkg, report)) {
      assertThat(element.instructions).isEqualTo(Counter(covered = 10, missed = 0))
      assertThat(element.branches).isEqualTo(Counter(covered = 2, missed = 0))
      assertThat(element.lines).isEqualTo(Counter(covered = 3, missed = 0))
    }
  }

  @Test
  fun theIdsOfARunOnlyApplyToThatRun() {
    // The runs load the methods in a different order, so the id of a block that one hit is the id of another block in the other.
    val firstRun = run(listOf(fooClass(method("a", blockId = 0, line = 3), method("b", blockId = 1, line = 5))), 0)
    val secondRun = run(listOf(fooClass(method("b", blockId = 0, line = 5), method("a", blockId = 1, line = 3))))

    val methods =
      report(merger.merge(listOf(firstRun, secondRun))).packages.getValue("com/example").classes.getValue("com/example/Foo").methods

    assertThat(methods.map { it.name }).containsExactly("a", "b").inOrder()
    assertThat(methods[0].instructions).isEqualTo(Counter(covered = 2, missed = 0))
    assertThat(methods[1].instructions).isEqualTo(Counter(covered = 0, missed = 2))
  }

  @Test
  fun theClassesAndMethodsOfEveryRunAreKept() {
    val firstRun = run(listOf(fooClass(method("a", blockId = 0, line = 3))), 0)
    val barClass =
      ClassMetadata.newBuilder()
        .setClassName("com/example/Bar")
        .setSourceFile("Bar.kt")
        .addMethods(method("c", blockId = 0, line = 7))
        .build()
    val secondRun = run(listOf(barClass, fooClass(method("b", blockId = 1, line = 5), method("a", blockId = 2, line = 3))), 0, 1)

    val classes = report(merger.merge(listOf(firstRun, secondRun))).packages.getValue("com/example").classes

    assertThat(classes.keys).containsExactly("com/example/Bar", "com/example/Foo")
    assertThat(classes.getValue("com/example/Foo").methods.map { it.name }).containsExactly("a", "b").inOrder()
    assertThat(classes.getValue("com/example/Foo").instructions).isEqualTo(Counter(covered = 4, missed = 0))
    assertThat(classes.getValue("com/example/Bar").instructions).isEqualTo(Counter(covered = 2, missed = 0))
  }

  @Test
  fun theSuccessorsThatAMethodDoesNotListAsBlocksAreMatchedToo() {
    // A method lists the blocks that have reported instructions, and a branch can lead to a block without any. A branch is covered when
    // the block that it leads to is hit.
    fun switchMethod(blockId: Int, firstTarget: Int, secondTarget: Int) =
      MethodMetadata.newBuilder()
        .setName("bar")
        .setSignature("()V")
        .addBlocks(
          BlockMetadata.newBuilder()
            .setBlockId(blockId)
            .setBranchCount(2)
            .addSuccessorBlockIds(firstTarget)
            .addSuccessorBlockIds(secondTarget)
            .addLines(LineMetadata.newBuilder().setLineNumber(3).setInstructionCount(2))
        )
        .build()
    val firstRun = run(listOf(fooClass(switchMethod(blockId = 4, firstTarget = 5, secondTarget = 6))), 4, 5)
    val secondRun = run(listOf(fooClass(switchMethod(blockId = 20, firstTarget = 22, secondTarget = 27))), 20, 27)

    assertThat(report(firstRun).branches).isEqualTo(Counter(covered = 1, missed = 1))
    assertThat(report(secondRun).branches).isEqualTo(Counter(covered = 1, missed = 1))
    assertThat(report(merger.merge(listOf(firstRun, secondRun))).branches).isEqualTo(Counter(covered = 2, missed = 0))
  }

  @Test
  fun aMethodWithOtherBlocksInAnotherRunKeepsTheRunThatCoversItMost() {
    // The runs didn't execute the same code for the method, so their hits can't be matched.
    val oneBlock = run(listOf(fooClass(method("a", blockId = 0, line = 3))), 0)
    val twoBlocks =
      run(
        listOf(
          fooClass(
            MethodMetadata.newBuilder()
              .setName("a")
              .setSignature("()V")
              .addBlocks(
                BlockMetadata.newBuilder().setBlockId(0).addLines(LineMetadata.newBuilder().setLineNumber(3).setInstructionCount(4))
              )
              .addBlocks(
                BlockMetadata.newBuilder().setBlockId(1).addLines(LineMetadata.newBuilder().setLineNumber(4).setInstructionCount(4))
              )
              .build()
          )
        ),
        1,
      )
    val twoBlocksWithoutHits = CoverageData(twoBlocks.metadata, BitSet())

    for (runs in listOf(listOf(oneBlock, twoBlocks), listOf(twoBlocks, oneBlock))) {
      assertThat(report(merger.merge(runs)).instructions).isEqualTo(Counter(covered = 4, missed = 4))
    }
    for (runs in listOf(listOf(oneBlock, twoBlocksWithoutHits), listOf(twoBlocksWithoutHits, oneBlock))) {
      assertThat(report(merger.merge(runs)).instructions).isEqualTo(Counter(covered = 2, missed = 0))
    }
  }

  @Test
  fun aUnionCanBeMergedWithOtherRuns() {
    // As for the union of test suites that each have the union of their runs.
    val thenRun = run(listOf(fooClass(ifMethod("bar", ifId = 10, thenId = 11, elseId = 12))), 10, 11)
    val elseRun = run(listOf(fooClass(ifMethod("bar", ifId = 3, thenId = 5, elseId = 9))), 3, 9)
    val noHits = run(listOf(fooClass(method("baz", blockId = 0, line = 9), ifMethod("bar", ifId = 1, thenId = 2, elseId = 3))))

    val report = report(merger.merge(listOf(noHits, merger.merge(listOf(thenRun, elseRun)))))

    val methods = report.packages.getValue("com/example").classes.getValue("com/example/Foo").methods.associateBy { it.name }
    assertThat(methods.getValue("bar").instructions).isEqualTo(Counter(covered = 10, missed = 0))
    assertThat(methods.getValue("bar").branches).isEqualTo(Counter(covered = 2, missed = 0))
    assertThat(methods.getValue("baz").instructions).isEqualTo(Counter(covered = 0, missed = 2))
  }

  @Test
  fun aSingleRunIsReturnedAsIs() {
    val singleRun = run(listOf(fooClass(method("a", blockId = 7, line = 3))), 7)

    assertThat(merger.merge(listOf(singleRun))).isSameInstanceAs(singleRun)
  }

  private fun report(data: CoverageData): ReportModel = ReportAggregator().aggregate(data, "test")

  private fun run(classes: List<ClassMetadata>, vararg hitBlockIds: Int): CoverageData =
    CoverageData(CoverageMetadata.newBuilder().setVersion(1).addAllClasses(classes).build(), BitSet().apply { hitBlockIds.forEach(::set) })

  private fun fooClass(vararg methods: MethodMetadata): ClassMetadata =
    ClassMetadata.newBuilder().setClassName("com/example/Foo").setSourceFile("Foo.kt").addAllMethods(methods.asList()).build()

  /** A method with a single block of two instructions. */
  private fun method(name: String, blockId: Int, line: Int): MethodMetadata =
    MethodMetadata.newBuilder()
      .setName(name)
      .setSignature("()V")
      .addBlocks(
        BlockMetadata.newBuilder().setBlockId(blockId).addLines(LineMetadata.newBuilder().setLineNumber(line).setInstructionCount(2))
      )
      .build()

  /**
   * A method with an `if` of two instructions on line 3, which leads to a block of four instructions on line 4 or to another one on line 5.
   */
  private fun ifMethod(name: String, ifId: Int, thenId: Int, elseId: Int): MethodMetadata =
    MethodMetadata.newBuilder()
      .setName(name)
      .setSignature("(Z)V")
      .addBlocks(
        BlockMetadata.newBuilder()
          .setBlockId(ifId)
          .setBranchCount(2)
          .addSuccessorBlockIds(thenId)
          .addSuccessorBlockIds(elseId)
          .addLines(LineMetadata.newBuilder().setLineNumber(3).setInstructionCount(2))
      )
      .addBlocks(BlockMetadata.newBuilder().setBlockId(thenId).addLines(LineMetadata.newBuilder().setLineNumber(4).setInstructionCount(4)))
      .addBlocks(BlockMetadata.newBuilder().setBlockId(elseId).addLines(LineMetadata.newBuilder().setLineNumber(5).setInstructionCount(4)))
      .build()
}
