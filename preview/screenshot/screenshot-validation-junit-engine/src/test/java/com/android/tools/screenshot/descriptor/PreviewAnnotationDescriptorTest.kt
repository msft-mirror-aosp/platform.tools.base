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

import com.android.tools.preview.multipreview.BaseAnnotationRepresentation
import com.android.tools.preview.multipreview.ComposePreviewMethod
import com.android.tools.preview.multipreview.MethodRepresentation
import com.android.tools.preview.multipreview.ParameterRepresentation
import com.android.tools.preview.multipreview.WearTilePreviewMethod
import com.android.tools.render.RenderConfiguration
import com.android.tools.render.common.ComponentBounds
import com.android.tools.render.common.ComponentSourceLocation
import com.android.tools.render.common.ComponentTreeNode
import com.android.tools.render.common.PreviewComponentTree
import com.android.tools.render.common.PreviewScreenshot
import com.android.tools.render.common.PreviewScreenshotResult
import com.android.tools.render.common.writeComponentTreeToJson
import com.android.tools.screenshot.ImageComparisonAssertionError
import com.android.tools.screenshot.PreviewScreenshotExecutionContext
import com.android.tools.screenshot.blame.ClasspathPackageIndex
import com.android.tools.screenshot.renderer.Renderer
import com.google.common.truth.Truth.assertThat
import java.awt.image.BufferedImage
import java.io.Closeable
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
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

class PreviewAnnotationDescriptorTest {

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

  class FakeMultiResultRenderer(
    private val imageSpecs: List<Pair<String, String?>>,
    private val treeSpecs: List<Triple<String, String, Int>> = emptyList(),
    private val packageHash: Int = 0,
  ) : Closeable {
    val twoArgCalls = AtomicInteger(0)
    val threeArgCalls = AtomicInteger(0)
    var lastConfig: RenderConfiguration? = null

    fun render(screenshot: PreviewScreenshot, outputFolderPath: String): List<PreviewScreenshotResult> {
      twoArgCalls.incrementAndGet()
      return imageSpecs.mapIndexed { idx, (fileName, displayName) ->
        writeImageWithRedPatch(File(outputFolderPath, fileName))
        PreviewScreenshotResult(
          previewId = screenshot.previewId,
          methodFQN = screenshot.methodFQN,
          imagePath = fileName,
          error = null,
          displayName = displayName,
        )
      }
    }

    fun render(
      screenshot: PreviewScreenshot,
      outputFolderPath: String,
      configuration: RenderConfiguration,
    ): List<PreviewScreenshotResult> {
      threeArgCalls.incrementAndGet()
      lastConfig = configuration
      return imageSpecs.mapIndexed { idx, (fileName, displayName) ->
        val (nodeName, sourceFile, lineNumber) = treeSpecs[idx]
        val treeFileName = "tree_$idx.json"
        val tree =
          PreviewComponentTree(
            previewId = screenshot.previewId,
            methodFQN = screenshot.methodFQN,
            width = 20,
            height = 20,
            components =
              listOf(
                ComponentTreeNode(
                  name = nodeName,
                  bounds = ComponentBounds(4, 4, 12, 12),
                  sourceLocation = ComponentSourceLocation(sourceFile, lineNumber, packageHash),
                )
              ),
          )
        File(outputFolderPath, treeFileName).bufferedWriter().use { writeComponentTreeToJson(it, tree) }
        PreviewScreenshotResult(
          previewId = screenshot.previewId,
          methodFQN = screenshot.methodFQN,
          imagePath = fileName,
          error = null,
          displayName = displayName,
          componentTreePath = treeFileName,
        )
      }
    }

    override fun close() {}
  }

  private class DeferredDynamicTestExecutor(
    private val onAwait: (List<PreviewScreenshotDescriptor>) -> Unit,
    private val failOnSecondExecute: Boolean = false,
  ) : Node.DynamicTestExecutor {
    val queuedChildren = mutableListOf<PreviewScreenshotDescriptor>()
    var awaitFinishedCalls = 0
      private set

    override fun execute(testDescriptor: TestDescriptor) {
      if (failOnSecondExecute && queuedChildren.size == 1) {
        throw IllegalStateException("Simulated executor submission failure")
      }
      queuedChildren.add(testDescriptor as PreviewScreenshotDescriptor)
    }

    override fun execute(
      testDescriptor: TestDescriptor,
      executionListener: EngineExecutionListener,
    ): Future<*> {
      execute(testDescriptor)
      return CompletableFuture.completedFuture(null)
    }

    override fun awaitFinished() {
      awaitFinishedCalls++
      onAwait(queuedChildren.toList())
    }
  }

  @Test
  fun execute_composePreviewWithParameters_sharesCacheAcrossFailingSiblingsAndClearsAfterAwaitFinished() {
    val outputDir = tempDir.newFolder("output")
    val diffDir = tempDir.newFolder("diff")
    val refDir = tempDir.newFolder("ref")
    writeSolidWhitePng(File(refDir, "param_0.png"))
    writeSolidWhitePng(File(refDir, "param_1.png"))

    val appHash = ClasspathPackageIndex.packageNameHash("com.example.feed")
    val fakeRenderer =
      FakeMultiResultRenderer(
        imageSpecs = listOf("param_0.png" to "Light", "param_1.png" to "Dark"),
        treeSpecs = listOf(Triple("LightBadge", "FeedCard.kt", 31), Triple("DarkBadge", "FeedCard.kt", 62)),
        packageHash = appHash,
      )
    val renderer = Renderer(javaClass.classLoader, fakeRenderer)

    val annotation = BaseAnnotationRepresentation(mapOf("name" to "CardPreview"))
    val previewMethod =
      ComposePreviewMethod(
        method =
          MethodRepresentation(
            methodFqn = "com.example.feed.FeedCardKt.FeedPreview",
            parameters = listOf(ParameterRepresentation(mapOf("limit" to 2))),
          ),
        previewAnnotations = setOf(annotation),
      )

    val descriptor =
      PreviewAnnotationDescriptor(
        parentId = UniqueId.forEngine("preview-screenshot-test-engine"),
        className = "com.example.feed.FeedCardKt",
        methodName = "FeedPreview",
        preview = previewMethod,
        previewAnnotation = annotation,
        displayNameIncludesParams = false,
      )

    val context =
      PreviewScreenshotExecutionContext(
          executionListener = noopExecutionListener,
          methodNameToPreview = emptyMap(),
          previewImageOutputDir = outputDir,
          previewDiffImageOutputDir = diffDir,
          referenceImageDir = refDir,
          projectRoot = tempDir.root,
          renderer = renderer,
        )
        .withClasspathPackageIndex(ClasspathPackageIndex(setOf(appHash), emptySet()))

    val capturedErrors = mutableListOf<ImageComparisonAssertionError>()
    val executor =
      DeferredDynamicTestExecutor(
        onAwait = { children ->
          // Deferred children run DURING awaitFinished(), before finally clears the shared cache.
          for (child in children) {
            val error =
              assertThrows(ImageComparisonAssertionError::class.java) {
                child.execute(context, this@PreviewAnnotationDescriptorTest.noopExecutor())
              }
            capturedErrors.add(error)
          }
        }
      )

    descriptor.execute(context, executor)

    assertThat(executor.awaitFinishedCalls).isEqualTo(1)
    assertThat(executor.queuedChildren).hasSize(2)
    assertThat(fakeRenderer.twoArgCalls.get()).isEqualTo(1)
    // Shared FailureComponentTreeCache must re-render AT MOST ONCE across both failing @PreviewParameter siblings.
    assertThat(fakeRenderer.threeArgCalls.get()).isEqualTo(1)
    assertThat(fakeRenderer.lastConfig).isEqualTo(RenderConfiguration(includeComponentTree = true, renderImage = true))

    assertThat(capturedErrors).hasSize(2)
    assertThat(capturedErrors[0].message).contains("Likely Composable: LightBadge (FeedCard.kt:31)")
    assertThat(capturedErrors[1].message).contains("Likely Composable: DarkBadge (FeedCard.kt:62)")

    // After execute() returns, the cache MUST be cleared: re-running a child must not re-render or report stale blame.
    val postClearError =
      assertThrows(ImageComparisonAssertionError::class.java) {
        executor.queuedChildren.first().execute(context, noopExecutor())
      }
    assertThat(fakeRenderer.threeArgCalls.get()).isEqualTo(1)
    assertThat(postClearError.message).doesNotContain("Likely Composable:")
  }

  @Test
  fun execute_childSubmissionFailure_stillAwaitsSubmittedChildrenAndClearsCacheInFinally() {
    val outputDir = tempDir.newFolder("output_fail")
    val diffDir = tempDir.newFolder("diff_fail")
    val refDir = tempDir.newFolder("ref_fail")
    writeSolidWhitePng(File(refDir, "param_0.png"))
    writeSolidWhitePng(File(refDir, "param_1.png"))

    val appHash = ClasspathPackageIndex.packageNameHash("com.example.feed")
    val fakeRenderer =
      FakeMultiResultRenderer(
        imageSpecs = listOf("param_0.png" to "First", "param_1.png" to "Second"),
        treeSpecs = listOf(Triple("FirstBadge", "FeedCard.kt", 15), Triple("SecondBadge", "FeedCard.kt", 25)),
        packageHash = appHash,
      )
    val renderer = Renderer(javaClass.classLoader, fakeRenderer)

    val annotation = BaseAnnotationRepresentation(emptyMap())
    val previewMethod =
      ComposePreviewMethod(
        method = MethodRepresentation("com.example.feed.FeedCardKt.FeedPreview", emptyList()),
        previewAnnotations = setOf(annotation),
      )

    val descriptor =
      PreviewAnnotationDescriptor(
        parentId = UniqueId.forEngine("preview-screenshot-test-engine"),
        className = "com.example.feed.FeedCardKt",
        methodName = "FeedPreview",
        preview = previewMethod,
        previewAnnotation = annotation,
        displayNameIncludesParams = false,
      )

    val context =
      PreviewScreenshotExecutionContext(
          executionListener = noopExecutionListener,
          methodNameToPreview = emptyMap(),
          previewImageOutputDir = outputDir,
          previewDiffImageOutputDir = diffDir,
          referenceImageDir = refDir,
          projectRoot = tempDir.root,
          renderer = renderer,
        )
        .withClasspathPackageIndex(ClasspathPackageIndex(setOf(appHash), emptySet()))

    val firstChildErrors = mutableListOf<ImageComparisonAssertionError>()
    val executor =
      DeferredDynamicTestExecutor(
        failOnSecondExecute = true,
        onAwait = { children ->
          for (child in children) {
            firstChildErrors.add(assertThrows(ImageComparisonAssertionError::class.java) { child.execute(context, noopExecutor()) })
          }
        },
      )

    assertThrows(IllegalStateException::class.java) { descriptor.execute(context, executor) }

    // Even when submission of child 2 throws, finally awaits child 1 (with live cache) and then clears cache.
    assertThat(executor.awaitFinishedCalls).isEqualTo(1)
    assertThat(firstChildErrors).hasSize(1)
    assertThat(firstChildErrors.single().message).contains("Likely Composable: FirstBadge (FeedCard.kt:15)")
    assertThat(fakeRenderer.threeArgCalls.get()).isEqualTo(1)

    val postFinallyError =
      assertThrows(ImageComparisonAssertionError::class.java) {
        executor.queuedChildren.single().execute(context, noopExecutor())
      }
    assertThat(postFinallyError.message).doesNotContain("Likely Composable:")
    assertThat(fakeRenderer.threeArgCalls.get()).isEqualTo(1)
  }

  @Test
  fun execute_wearTilePreview_skipsFailureComponentTreeCacheAndComponentTreeReRender() {
    val outputDir = tempDir.newFolder("wear_output")
    val diffDir = tempDir.newFolder("wear_diff")
    val refDir = tempDir.newFolder("wear_ref")
    writeSolidWhitePng(File(refDir, "tile_0.png"))

    val fakeRenderer = FakeMultiResultRenderer(imageSpecs = listOf("tile_0.png" to null))
    val renderer = Renderer(javaClass.classLoader, fakeRenderer)

    val annotation = BaseAnnotationRepresentation(emptyMap())
    val wearMethod =
      WearTilePreviewMethod(
        method = MethodRepresentation("com.example.wear.TilePreviewKt.TilePreview", emptyList()),
        previewAnnotations = setOf(annotation),
      )

    val descriptor =
      PreviewAnnotationDescriptor(
        parentId = UniqueId.forEngine("preview-screenshot-test-engine"),
        className = "com.example.wear.TilePreviewKt",
        methodName = "TilePreview",
        preview = wearMethod,
        previewAnnotation = annotation,
        displayNameIncludesParams = false,
      )

    val context =
      PreviewScreenshotExecutionContext(
        executionListener = noopExecutionListener,
        methodNameToPreview = emptyMap(),
        previewImageOutputDir = outputDir,
        previewDiffImageOutputDir = diffDir,
        referenceImageDir = refDir,
        projectRoot = tempDir.root,
        renderer = renderer,
      )

    val capturedErrors = mutableListOf<ImageComparisonAssertionError>()
    val executor =
      DeferredDynamicTestExecutor(
        onAwait = { children ->
          for (child in children) {
            capturedErrors.add(assertThrows(ImageComparisonAssertionError::class.java) { child.execute(context, noopExecutor()) })
          }
        }
      )

    descriptor.execute(context, executor)

    assertThat(executor.awaitFinishedCalls).isEqualTo(1)
    assertThat(fakeRenderer.twoArgCalls.get()).isEqualTo(1)
    assertThat(fakeRenderer.threeArgCalls.get()).isEqualTo(0)
    assertThat(capturedErrors).hasSize(1)
    assertThat(capturedErrors.single().message).contains("Diff Regions:")
    assertThat(capturedErrors.single().message).doesNotContain("Likely Composable:")
  }

  private fun noopExecutor(): Node.DynamicTestExecutor =
    object : Node.DynamicTestExecutor {
      override fun execute(testDescriptor: TestDescriptor?) {}

      override fun execute(
        testDescriptor: TestDescriptor?,
        executionListener: EngineExecutionListener?,
      ): Future<*>? = null

      override fun awaitFinished() {}
    }

  companion object {
    private fun writeSolidWhitePng(file: File) {
      file.parentFile.mkdirs()
      val img = BufferedImage(20, 20, BufferedImage.TYPE_INT_ARGB)
      for (y in 0 until 20) {
        for (x in 0 until 20) {
          img.setRGB(x, y, 0xFFFFFFFF.toInt())
        }
      }
      ImageIO.write(img, "png", file)
    }

    private fun writeImageWithRedPatch(file: File) {
      file.parentFile.mkdirs()
      val img = BufferedImage(20, 20, BufferedImage.TYPE_INT_ARGB)
      for (y in 0 until 20) {
        for (x in 0 until 20) {
          img.setRGB(x, y, 0xFFFFFFFF.toInt())
        }
      }
      for (y in 6 until 10) {
        for (x in 6 until 10) {
          img.setRGB(x, y, 0xFFFF0000.toInt())
        }
      }
      ImageIO.write(img, "png", file)
    }
  }
}
