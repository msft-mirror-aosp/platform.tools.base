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

package com.android.tools.screenshot.descriptor

import com.android.tools.render.common.BrokenClass
import com.android.tools.render.common.ComponentBounds
import com.android.tools.render.common.ComponentSourceLocation
import com.android.tools.render.common.ComponentTreeNode
import com.android.tools.render.common.PreviewComponentTree
import com.android.tools.render.common.PreviewScreenshotResult
import com.android.tools.render.common.RenderProblem
import com.android.tools.render.common.ScreenshotError
import com.android.tools.render.common.writeComponentTreeToJson
import com.android.tools.render.compose.ComposeScreenshot
import com.android.tools.screenshot.ImageComparisonAssertionError
import com.android.tools.screenshot.PreviewScreenshotExecutionContext
import com.android.tools.screenshot.ScreenshotRenderException
import com.android.tools.screenshot.blame.ClasspathPackageIndex
import com.android.tools.screenshot.blame.FailureComponentTreeCache
import com.google.common.truth.Truth.assertThat
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.platform.engine.EngineExecutionListener
import org.junit.platform.engine.TestDescriptor
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.UniqueId
import org.junit.platform.engine.reporting.ReportEntry
import org.junit.platform.engine.support.hierarchical.Node
import org.junit.rules.TemporaryFolder

class PreviewScreenshotDescriptorTest {

  @get:Rule val tempDir = TemporaryFolder()

  private val noopExecutionListener =
    object : EngineExecutionListener {
      override fun executionStarted(testDescriptor: TestDescriptor?) {}

      override fun executionFinished(
        testDescriptor: TestDescriptor?,
        testExecutionResult: TestExecutionResult?,
      ) {}

      override fun executionSkipped(testDescriptor: TestDescriptor?, reason: String?) {}

      override fun reportingEntryPublished(testDescriptor: TestDescriptor?, entry: ReportEntry?) {}

      override fun dynamicTestRegistered(testDescriptor: TestDescriptor?) {}
    }

  private val dummyDynamicTestExecutor =
    object : Node.DynamicTestExecutor {
      override fun execute(
        testDescriptor: TestDescriptor?,
        executionListener: EngineExecutionListener?,
      ): java.util.concurrent.Future<*>? {
        return null
      }

      override fun execute(testDescriptor: TestDescriptor?) {}

      override fun awaitFinished() {}
    }

  @Test
  fun execute_withScreenshotError_throwsScreenshotRenderException() {
    val screenshotError =
      ScreenshotError(
        status = "FAILED",
        message = "Simulated rendering exception in Layoutlib",
        stackTrace = "com.example.MyComposable.render(MyComposable.kt:10)",
        problems = listOf(RenderProblem("<html>Problem details</html>", "problemStack...")),
        brokenClasses = emptyList(),
        missingClasses = listOf("com.example.MissingClass"),
      )

    val result =
      PreviewScreenshotResult(
        previewId = "myPreviewId",
        methodFQN = "com.example.MyTestClass.myTestMethod",
        imagePath = "my_image.png",
        error = screenshotError,
      )

    val descriptor =
      PreviewScreenshotDescriptor(
        parentId = UniqueId.forEngine("preview-screenshot-test-engine"),
        className = "com.example.MyTestClass",
        methodName = "myTestMethod",
        previewName = "myPreviewName",
        previewDisplayName = "myPreviewDisplayName",
        previewScreenshotResultIndex = 0,
        previewScreenshotResult = result,
      )

    val context =
      PreviewScreenshotExecutionContext(
        executionListener = noopExecutionListener,
        methodNameToPreview = emptyMap(),
        previewImageOutputDir = tempDir.newFolder("output"),
        previewDiffImageOutputDir = tempDir.newFolder("diff"),
        referenceImageDir = tempDir.newFolder("ref"),
        projectRoot = tempDir.root,
      )

    val exception =
      assertThrows(ScreenshotRenderException::class.java) {
        descriptor.execute(context, dummyDynamicTestExecutor)
      }

    val msg = exception.message ?: ""
    assertThat(msg).contains("Screenshot rendering failed: Simulated rendering exception in Layoutlib")
    assertThat(msg).contains("Problem details")
    assertThat(msg).contains("Missing Classes: com.example.MissingClass")
  }

  @Test
  fun execute_withScreenshotErrorHavingBrokenClasses_throwsScreenshotRenderExceptionWithBrokenClassDetails() {
    val screenshotError =
      ScreenshotError(
        status = "FAILED",
        message = "Class initialization failed",
        stackTrace = "java.lang.NoClassDefFoundError: com/example/MyClass",
        problems = emptyList(),
        brokenClasses = listOf(BrokenClass("com.example.MyClass", "stacktrace details of broken class")),
        missingClasses = emptyList(),
      )

    val result =
      PreviewScreenshotResult(
        previewId = "myPreviewId",
        methodFQN = "com.example.MyTestClass.myTestMethod",
        imagePath = "my_image.png",
        error = screenshotError,
      )

    val descriptor =
      PreviewScreenshotDescriptor(
        parentId = UniqueId.forEngine("preview-screenshot-test-engine"),
        className = "com.example.MyTestClass",
        methodName = "myTestMethod",
        previewName = "myPreviewName",
        previewDisplayName = "myPreviewDisplayName",
        previewScreenshotResultIndex = 0,
        previewScreenshotResult = result,
      )

    val context =
      PreviewScreenshotExecutionContext(
        executionListener = noopExecutionListener,
        methodNameToPreview = emptyMap(),
        previewImageOutputDir = tempDir.newFolder("output"),
        previewDiffImageOutputDir = tempDir.newFolder("diff"),
        referenceImageDir = tempDir.newFolder("ref"),
        projectRoot = tempDir.root,
      )

    val exception =
      assertThrows(ScreenshotRenderException::class.java) {
        descriptor.execute(context, dummyDynamicTestExecutor)
      }

    val msg = exception.message ?: ""
    assertThat(msg).contains("Screenshot rendering failed: Class initialization failed")
    assertThat(msg).contains("Broken Classes:")
    assertThat(msg).contains("Class: com.example.MyClass")
    assertThat(msg).contains("stacktrace details of broken class")
  }

  @Test
  fun execute_passingScreenshot_omitsBlameReportEntriesAndSkipsReRender() {
    val outputDir = tempDir.newFolder("output")
    val diffDir = tempDir.newFolder("diff")
    val refDir = tempDir.newFolder("ref")
    writeSolidPng(File(outputDir, "pass.png"), 20, 20, 0xFF0000FF.toInt())
    writeSolidPng(File(refDir, "pass.png"), 20, 20, 0xFF0000FF.toInt())

    val publishedEntries = mutableMapOf<String, String>()
    val recordingListener =
      object : EngineExecutionListener by noopExecutionListener {
        override fun reportingEntryPublished(testDescriptor: TestDescriptor?, entry: ReportEntry?) {
          entry?.keyValuePairs?.let { publishedEntries.putAll(it) }
        }
      }

    val rerenderCalls = AtomicInteger(0)
    val screenshot = ComposeScreenshot("com.example.FeedKt.PassPreview", emptyList(), emptyMap(), "passId", discoverPreviews = false)
    val cache =
      FailureComponentTreeCache(screenshot) { _, _, _ ->
        rerenderCalls.incrementAndGet()
        emptyList()
      }

    val descriptor =
      PreviewScreenshotDescriptor(
        parentId = UniqueId.forEngine("preview-screenshot-test-engine"),
        className = "com.example.FeedKt",
        methodName = "PassPreview",
        previewName = "",
        previewDisplayName = "PassPreview",
        previewScreenshotResultIndex = 0,
        previewScreenshotResult = PreviewScreenshotResult("passId", screenshot.methodFQN, "pass.png", null),
        failureComponentTreeCache = cache,
      )

    val context =
      PreviewScreenshotExecutionContext(
        executionListener = recordingListener,
        methodNameToPreview = emptyMap(),
        previewImageOutputDir = outputDir,
        previewDiffImageOutputDir = diffDir,
        referenceImageDir = refDir,
        projectRoot = tempDir.root,
      )

    descriptor.execute(context, dummyDynamicTestExecutor)

    assertThat(rerenderCalls.get()).isEqualTo(0)
    assertThat(publishedEntries).doesNotContainKey("PreviewScreenshot.changedPixels")
    assertThat(publishedEntries).doesNotContainKey("PreviewScreenshot.diffRegions")
    assertThat(publishedEntries).doesNotContainKey("PreviewScreenshot.culpritComposables")
  }

  @Test
  fun execute_failingScreenshot_reportsSingleLineBlameEntries() {
    val outputDir = tempDir.newFolder("rendered")
    val diffDir = tempDir.newFolder("diffs")
    val refDir = tempDir.newFolder("ref")

    val expectedImg = BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB)
    val actualImg = BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until 40) {
      for (x in 0 until 40) {
        expectedImg.setRGB(x, y, 0xFFFFFFFF.toInt())
        actualImg.setRGB(x, y, 0xFFFFFFFF.toInt())
      }
    }
    for (y in 12 until 17) {
      for (x in 20 until 25) {
        actualImg.setRGB(x, y, 0xFFFF0000.toInt())
      }
    }
    ImageIO.write(expectedImg, "png", File(refDir, "feed.png"))
    ImageIO.write(actualImg, "png", File(outputDir, "feed.png"))

    val publishedEntries = mutableMapOf<String, String>()
    val recordingListener =
      object : EngineExecutionListener by noopExecutionListener {
        override fun reportingEntryPublished(testDescriptor: TestDescriptor?, entry: ReportEntry?) {
          entry?.keyValuePairs?.let { publishedEntries.putAll(it) }
        }
      }

    val appHash = ClasspathPackageIndex.packageNameHash("com.example.feed")
    val materialHash = ClasspathPackageIndex.packageNameHash("androidx.compose.material3")
    val screenshot =
      ComposeScreenshot("com.example.feed.FeedCardKt.FeedPreview", emptyList(), emptyMap(), "feedId", discoverPreviews = false)
    val cache =
      FailureComponentTreeCache(screenshot) { s, outDir, _ ->
        val jsonPath = "feed_0.json"
        val tree =
          PreviewComponentTree(
            previewId = "feedId",
            methodFQN = s.methodFQN,
            width = 40,
            height = 40,
            components =
              listOf(
                ComponentTreeNode(
                  name = "FeedCard",
                  bounds = ComponentBounds(0, 0, 40, 40),
                  sourceLocation = ComponentSourceLocation("FeedCard.kt", 12, appHash),
                  children =
                    listOf(
                      ComponentTreeNode(
                        name = "UnreadBadge",
                        bounds = ComponentBounds(18, 10, 28, 20),
                        sourceLocation = ComponentSourceLocation("FeedCard.kt", 84, appHash),
                        children =
                          listOf(
                            ComponentTreeNode(
                              name = "BasicText",
                              bounds = ComponentBounds(20, 12, 25, 17),
                              sourceLocation = ComponentSourceLocation("BasicText.kt", 142, materialHash),
                            )
                          ),
                      )
                    ),
                )
              ),
          )
        File(outDir, jsonPath).bufferedWriter().use { writeComponentTreeToJson(it, tree) }
        listOf(PreviewScreenshotResult("feedId", s.methodFQN, "feed.png", null, componentTreePath = jsonPath))
      }

    val descriptor =
      PreviewScreenshotDescriptor(
        parentId = UniqueId.forEngine("preview-screenshot-test-engine"),
        className = "com.example.feed.FeedCardKt",
        methodName = "FeedPreview",
        previewName = "",
        previewDisplayName = "FeedPreview",
        previewScreenshotResultIndex = 0,
        previewScreenshotResult = PreviewScreenshotResult("feedId", screenshot.methodFQN, "feed.png", null),
        failureComponentTreeCache = cache,
      )

    val context =
      PreviewScreenshotExecutionContext(
          executionListener = recordingListener,
          methodNameToPreview = emptyMap(),
          previewImageOutputDir = outputDir,
          previewDiffImageOutputDir = diffDir,
          referenceImageDir = refDir,
          projectRoot = tempDir.root,
        )
        .withClasspathPackageIndex(ClasspathPackageIndex(setOf(appHash), emptySet()))

    val error =
      assertThrows(ImageComparisonAssertionError::class.java) {
        descriptor.execute(context, dummyDynamicTestExecutor)
      }

    val msg = error.message
    assertThat(msg).contains("Image does not match. (1.56% difference) [25 of 1,600 px]")
    assertThat(msg).contains("Likely Composable: UnreadBadge (FeedCard.kt:84)")
    assertThat(msg).contains("Diff Regions: [1] 25 px at px=[20,12..25,17] norm=[0.500,0.300..0.625,0.425]")
    assertThat(msg).contains("Expected: ref/feed.png")
    assertThat(msg).contains("Actual: rendered/feed.png")
    assertThat(msg).contains("Diff Image: diffs/feed.png")
    assertThat(msg).doesNotContain("Difference:")

    assertThat(publishedEntries["PreviewScreenshot.changedPixels"]).isEqualTo("25/1600")
    assertThat(publishedEntries["PreviewScreenshot.diffRegions"]).isEqualTo("[1] 25px px=[20,12..25,17] norm=[0.500,0.300..0.625,0.425]")
    assertThat(publishedEntries["PreviewScreenshot.culpritComposables"]).isEqualTo("UnreadBadge (FeedCard.kt:84)")
    publishedEntries.values.forEach { value ->
      assertThat(value).doesNotContain("\n")
      assertThat(value).doesNotContain("\r")
    }
  }

  @Test
  fun execute_failingScreenshot_reRenderIdentityMismatchOmitsComposableBlameWithoutMisblaming() {
    val outputDir = tempDir.newFolder("rendered_mismatch")
    val diffDir = tempDir.newFolder("diffs_mismatch")
    val refDir = tempDir.newFolder("ref_mismatch")

    val expectedImg = BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB)
    val actualImg = BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until 40) {
      for (x in 0 until 40) {
        expectedImg.setRGB(x, y, 0xFFFFFFFF.toInt())
        actualImg.setRGB(x, y, 0xFFFFFFFF.toInt())
      }
    }
    for (y in 10 until 15) {
      for (x in 10 until 15) {
        actualImg.setRGB(x, y, 0xFFFF0000.toInt())
      }
    }
    ImageIO.write(expectedImg, "png", File(refDir, "feed_a.png"))
    ImageIO.write(actualImg, "png", File(outputDir, "feed_a.png"))

    val publishedEntries = mutableMapOf<String, String>()
    val recordingListener =
      object : EngineExecutionListener by noopExecutionListener {
        override fun reportingEntryPublished(testDescriptor: TestDescriptor?, entry: ReportEntry?) {
          entry?.keyValuePairs?.let { publishedEntries.putAll(it) }
        }
      }

    val appHash = ClasspathPackageIndex.packageNameHash("com.example.feed")
    val screenshot =
      ComposeScreenshot("com.example.feed.FeedCardKt.FeedPreview", emptyList(), emptyMap(), "feedId", discoverPreviews = false)
    val cache =
      FailureComponentTreeCache(screenshot) { s, outDir, _ ->
        // Re-render returns a different preview's result at index 0 (feed_b.png instead of feed_a.png).
        val jsonPath = "feed_b.json"
        val tree =
          PreviewComponentTree(
            previewId = "feedId",
            methodFQN = s.methodFQN,
            width = 40,
            height = 40,
            components =
              listOf(
                ComponentTreeNode(
                  name = "WrongPreviewComposable",
                  bounds = ComponentBounds(0, 0, 40, 40),
                  sourceLocation = ComponentSourceLocation("FeedCard.kt", 99, appHash),
                )
              ),
          )
        File(outDir, jsonPath).bufferedWriter().use { writeComponentTreeToJson(it, tree) }
        listOf(PreviewScreenshotResult("feedId", s.methodFQN, "feed_b.png", null, componentTreePath = jsonPath))
      }

    val descriptor =
      PreviewScreenshotDescriptor(
        parentId = UniqueId.forEngine("preview-screenshot-test-engine"),
        className = "com.example.feed.FeedCardKt",
        methodName = "FeedPreview",
        previewName = "",
        previewDisplayName = "FeedPreview",
        previewScreenshotResultIndex = 0,
        previewScreenshotResult = PreviewScreenshotResult("feedId", screenshot.methodFQN, "feed_a.png", null),
        failureComponentTreeCache = cache,
      )

    val context =
      PreviewScreenshotExecutionContext(
          executionListener = recordingListener,
          methodNameToPreview = emptyMap(),
          previewImageOutputDir = outputDir,
          previewDiffImageOutputDir = diffDir,
          referenceImageDir = refDir,
          projectRoot = tempDir.root,
        )
        .withClasspathPackageIndex(ClasspathPackageIndex(setOf(appHash), emptySet()))

    val error =
      assertThrows(ImageComparisonAssertionError::class.java) {
        descriptor.execute(context, dummyDynamicTestExecutor)
      }

    assertThat(error.message).contains("Diff Regions:")
    assertThat(error.message).doesNotContain("Likely Composable:")
    assertThat(error.message).doesNotContain("WrongPreviewComposable")
    assertThat(publishedEntries).containsKey("PreviewScreenshot.changedPixels")
    assertThat(publishedEntries).containsKey("PreviewScreenshot.diffRegions")
    assertThat(publishedEntries).doesNotContainKey("PreviewScreenshot.culpritComposables")
  }

  private fun writeSolidPng(file: File, width: Int, height: Int, argb: Int) {
    val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until height) {
      for (x in 0 until width) {
        img.setRGB(x, y, argb)
      }
    }
    ImageIO.write(img, "png", file)
  }
}
