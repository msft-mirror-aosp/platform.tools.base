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

import com.android.tools.render.RenderConfiguration
import com.android.tools.render.common.ComponentBounds
import com.android.tools.render.common.ComponentTreeNode
import com.android.tools.render.common.PreviewComponentTree
import com.android.tools.render.common.PreviewScreenshot
import com.android.tools.render.common.PreviewScreenshotResult
import com.android.tools.render.common.ScreenshotError
import com.android.tools.render.common.writeComponentTreeToJson
import com.android.tools.render.compose.ComposeScreenshot
import com.android.tools.screenshot.renderer.Renderer
import com.google.common.truth.Truth.assertThat
import java.io.Closeable
import java.io.File
import java.io.InvalidClassException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.stream.Collectors
import org.junit.Assert.assertThrows
import org.junit.Test

class FailureComponentTreeCacheTest {

  private val sampleScreenshot =
    ComposeScreenshot(
      methodFQN = "com.example.FeedKt.FeedPreview",
      methodParams = emptyList(),
      previewParams = emptyMap(),
      previewId = "FeedPreview",
      discoverPreviews = false,
    )

  private fun resultFor(
    previewId: String = sampleScreenshot.previewId,
    imagePath: String = "0.png",
    displayName: String? = null,
    error: ScreenshotError? = null,
    componentTreePath: String? = null,
  ): PreviewScreenshotResult =
    PreviewScreenshotResult(
      previewId = previewId,
      methodFQN = sampleScreenshot.methodFQN,
      imagePath = imagePath,
      error = error,
      displayName = displayName,
      componentTreePath = componentTreePath,
    )

  @Test
  fun lazyCache_zeroRendersWhenNeverQueried() {
    val renderCalls = AtomicInteger(0)
    FailureComponentTreeCache(sampleScreenshot) { _, _, _ ->
      renderCalls.incrementAndGet()
      emptyList()
    }

    assertThat(renderCalls.get()).isEqualTo(0)
  }

  @Test
  fun getComponentTree_rendersOnceForMultipleFailingResultsAndDeletesTempDirImmediately() {
    val renderCalls = AtomicInteger(0)
    val observedConfig = AtomicReference<RenderConfiguration?>()
    val observedTempDir = AtomicReference<File?>()

    val cache =
      FailureComponentTreeCache(sampleScreenshot) { screenshot, outDir, config ->
        renderCalls.incrementAndGet()
        observedConfig.set(config)
        val root = File(outDir)
        observedTempDir.set(root)

        val rel0 = "pkg/preview_0.json"
        val rel1 = "pkg/preview_1.json"
        writeTree(File(root, rel0), previewId = "p0", nodeName = "FirstParam")
        writeTree(File(root, rel1), previewId = "p1", nodeName = "SecondParam")

        listOf(
          PreviewScreenshotResult("p0", screenshot.methodFQN, "pkg/preview_0.png", null, componentTreePath = rel0),
          PreviewScreenshotResult("p1", screenshot.methodFQN, "pkg/preview_1.png", null, componentTreePath = rel1),
        )
      }

    val query0 = resultFor(previewId = "p0", imagePath = "pkg/preview_0.png")
    val query1 = resultFor(previewId = "p1", imagePath = "pkg/preview_1.png")
    val tree0 = cache.getComponentTree(query0, renderer = null)
    val tree1 = cache.getComponentTree(query1, renderer = null)

    assertThat(renderCalls.get()).isEqualTo(1)
    assertThat(observedConfig.get()).isEqualTo(RenderConfiguration(includeComponentTree = true, renderImage = true))
    assertThat(tree0?.components?.single()?.name).isEqualTo("FirstParam")
    assertThat(tree1?.components?.single()?.name).isEqualTo("SecondParam")
    // Temp directory must be deleted immediately after JSON parsing.
    assertThat(observedTempDir.get()?.exists()).isFalse()

    // clear() releases cached trees and prevents any late re-render.
    cache.clear()
    assertThat(cache.getComponentTree(query0, renderer = null)).isNull()
    assertThat(renderCalls.get()).isEqualTo(1)
  }

  @Test
  fun getComponentTree_reorderedAndPartialReRender_matchesByIdentityAndReturnsNullForMissing() {
    val cache =
      FailureComponentTreeCache(sampleScreenshot) { screenshot, outDir, _ ->
        val root = File(outDir)
        writeTree(File(root, "dark.json"), previewId = "FeedPreview", nodeName = "DarkNode")
        writeTree(File(root, "light.json"), previewId = "FeedPreview", nodeName = "LightNode")

        // Re-render returns fewer results in reversed order (omitting "Missing").
        listOf(
          PreviewScreenshotResult(
            previewId = screenshot.previewId,
            methodFQN = screenshot.methodFQN,
            imagePath = "pkg/preview_dark.png",
            error = null,
            displayName = "Dark",
            componentTreePath = "dark.json",
          ),
          PreviewScreenshotResult(
            previewId = screenshot.previewId,
            methodFQN = screenshot.methodFQN,
            imagePath = "pkg/preview_light.png",
            error = null,
            displayName = "Light",
            componentTreePath = "light.json",
          ),
        )
      }

    val lightQuery = resultFor(imagePath = "pkg\\preview_light.png", displayName = "Light")
    val darkQuery = resultFor(imagePath = "pkg/preview_dark.png", displayName = "Dark")
    val missingQuery = resultFor(imagePath = "pkg/preview_missing.png", displayName = "Missing")
    val wrongDisplayNameQuery = resultFor(imagePath = "pkg/preview_light.png", displayName = "Dark")

    assertThat(cache.getComponentTree(lightQuery, renderer = null)?.components?.single()?.name).isEqualTo("LightNode")
    assertThat(cache.getComponentTree(darkQuery, renderer = null)?.components?.single()?.name).isEqualTo("DarkNode")
    assertThat(cache.getComponentTree(missingQuery, renderer = null)).isNull()
    assertThat(cache.getComponentTree(wrongDisplayNameQuery, renderer = null)).isNull()
  }

  @Test
  fun getComponentTree_collapsedErrorResultWithNonNullComponentTreePath_returnsNull() {
    val renderError =
      ScreenshotError(
        status = "SUCCESS",
        message = "Render logger reported errors",
        stackTrace = "",
        problems = emptyList(),
        brokenClasses = emptyList(),
        missingClasses = emptyList(),
      )
    val cache =
      FailureComponentTreeCache(sampleScreenshot) { screenshot, outDir, _ ->
        val root = File(outDir)
        writeTree(File(root, "degraded.json"), previewId = screenshot.previewId, nodeName = "DegradedNode")
        listOf(
          PreviewScreenshotResult(
            previewId = screenshot.previewId,
            methodFQN = screenshot.methodFQN,
            imagePath = "pkg/preview_0.png",
            error = renderError,
            displayName = null,
            componentTreePath = "degraded.json",
          )
        )
      }

    val query = resultFor(imagePath = "pkg/preview_0.png")
    assertThat(cache.getComponentTree(query, renderer = null)).isNull()
  }

  @Test
  fun getComponentTree_duplicateKeysInReRender_poisonsKeyInsteadOfLastWins() {
    val renderError =
      ScreenshotError(
        status = "ERROR_RENDER_TASK",
        message = "Duplicate failure",
        stackTrace = "",
        problems = emptyList(),
        brokenClasses = emptyList(),
        missingClasses = emptyList(),
      )
    val cache =
      FailureComponentTreeCache(sampleScreenshot) { screenshot, outDir, _ ->
        val root = File(outDir)
        writeTree(File(root, "dup_a.json"), previewId = screenshot.previewId, nodeName = "DupFirst")
        writeTree(File(root, "dup_b.json"), previewId = screenshot.previewId, nodeName = "DupSecond")
        writeTree(File(root, "mixed_ok.json"), previewId = screenshot.previewId, nodeName = "MixedValid")
        writeTree(File(root, "unique.json"), previewId = screenshot.previewId, nodeName = "UniqueValid")

        listOf(
          // Two valid results with colliding keys (also testing path-separator normalization).
          PreviewScreenshotResult(screenshot.previewId, screenshot.methodFQN, "pkg/dup.png", null, "Dup", componentTreePath = "dup_a.json"),
          PreviewScreenshotResult(
            screenshot.previewId,
            screenshot.methodFQN,
            "pkg\\dup.png",
            null,
            "Dup",
            componentTreePath = "dup_b.json",
          ),
          // Colliding key where one result has error != null and the other has a valid tree: still poisoned!
          PreviewScreenshotResult(
            screenshot.previewId,
            screenshot.methodFQN,
            "pkg/mixed.png",
            renderError,
            "Mixed",
            componentTreePath = null,
          ),
          PreviewScreenshotResult(
            screenshot.previewId,
            screenshot.methodFQN,
            "pkg/mixed.png",
            null,
            "Mixed",
            componentTreePath = "mixed_ok.json",
          ),
          // Unique sibling remains unaffected.
          PreviewScreenshotResult(
            screenshot.previewId,
            screenshot.methodFQN,
            "pkg/unique.png",
            null,
            "Unique",
            componentTreePath = "unique.json",
          ),
        )
      }

    assertThat(cache.getComponentTree(resultFor(imagePath = "pkg/dup.png", displayName = "Dup"), renderer = null)).isNull()
    assertThat(cache.getComponentTree(resultFor(imagePath = "pkg/mixed.png", displayName = "Mixed"), renderer = null)).isNull()
    assertThat(
        cache.getComponentTree(resultFor(imagePath = "pkg/unique.png", displayName = "Unique"), renderer = null)?.components?.single()?.name
      )
      .isEqualTo("UniqueValid")
  }

  @Test
  fun getComponentTree_blankImagePath_returnsNullWithoutRenderingOrLatching() {
    val renderCalls = AtomicInteger(0)
    val cache =
      FailureComponentTreeCache(sampleScreenshot) { screenshot, outDir, _ ->
        renderCalls.incrementAndGet()
        val root = File(outDir)
        writeTree(File(root, "valid.json"), previewId = screenshot.previewId, nodeName = "ValidNode")
        listOf(
          PreviewScreenshotResult(screenshot.previewId, screenshot.methodFQN, "", null, componentTreePath = "valid.json"),
          PreviewScreenshotResult(screenshot.previewId, screenshot.methodFQN, "pkg/valid.png", null, componentTreePath = "valid.json"),
        )
      }

    // Blank / whitespace imagePath must short-circuit before rendering or latching loaded = true.
    assertThat(cache.getComponentTree(resultFor(imagePath = ""), renderer = null)).isNull()
    assertThat(cache.getComponentTree(resultFor(imagePath = "   "), renderer = null)).isNull()
    assertThat(renderCalls.get()).isEqualTo(0)

    // Subsequent valid result triggers the single re-render and returns its tree.
    val validTree = cache.getComponentTree(resultFor(imagePath = "pkg/valid.png"), renderer = null)
    assertThat(renderCalls.get()).isEqualTo(1)
    assertThat(validTree?.components?.single()?.name).isEqualTo("ValidNode")
  }

  @Test
  fun getComponentTree_faultIsolationAndTempDirCleanupOnException() {
    val observedTempDir = AtomicReference<File?>()
    val cache =
      FailureComponentTreeCache(sampleScreenshot) { _, outDir, _ ->
        val root = File(outDir)
        observedTempDir.set(root)
        File(root, "partial.tmp").writeText("junk")
        throw IllegalStateException("Simulated Layoutlib failure")
      }

    assertThat(cache.getComponentTree(resultFor(), renderer = null)).isNull()
    assertThat(observedTempDir.get()?.exists()).isFalse()
  }

  @Test
  fun getComponentTree_corruptSiblingAndPathTraversalDoNotBreakValidTrees() {
    val escapeFileRef = AtomicReference<Path?>()
    try {
      val cache =
        FailureComponentTreeCache(sampleScreenshot) { screenshot, outDir, _ ->
          val root = File(outDir)
          File(root, "bad.json").writeText("{not valid json")
          val escapePath = Files.createTempFile(root.toPath().parent, "screenshot-blame-escape-", ".json")
          escapeFileRef.set(escapePath)
          writeTree(escapePath.toFile(), previewId = "p1", nodeName = "EscapedNode")
          writeTree(File(root, "good.json"), previewId = "p2", nodeName = "GoodNode")
          listOf(
            PreviewScreenshotResult("p0", screenshot.methodFQN, "0.png", null, componentTreePath = "bad.json"),
            PreviewScreenshotResult("p1", screenshot.methodFQN, "1.png", null, componentTreePath = "../${escapePath.fileName}"),
            PreviewScreenshotResult("p2", screenshot.methodFQN, "2.png", null, componentTreePath = "good.json"),
          )
        }

      assertThat(cache.getComponentTree(resultFor(previewId = "p0", imagePath = "0.png"), renderer = null)).isNull()
      assertThat(cache.getComponentTree(resultFor(previewId = "p1", imagePath = "1.png"), renderer = null)).isNull()
      assertThat(cache.getComponentTree(resultFor(previewId = "p2", imagePath = "2.png"), renderer = null)?.components?.single()?.name)
        .isEqualTo("GoodNode")
    } finally {
      escapeFileRef.get()?.let { Files.deleteIfExists(it) }
    }
  }

  class SingleTreeFakeRenderer : Closeable {
    fun render(
      screenshot: PreviewScreenshot,
      outputFolderPath: String,
      configuration: RenderConfiguration,
    ): List<PreviewScreenshotResult> {
      val outFile = File(outputFolderPath, "tree_0.json")
      outFile.parentFile.mkdirs()
      val tree =
        PreviewComponentTree(
          previewId = screenshot.previewId,
          methodFQN = screenshot.methodFQN,
          width = 100,
          height = 100,
          components = listOf(ComponentTreeNode(name = "RecoveredNode", bounds = ComponentBounds(0, 0, 50, 50))),
        )
      outFile.bufferedWriter().use { writeComponentTreeToJson(it, tree) }
      return listOf(PreviewScreenshotResult(screenshot.previewId, screenshot.methodFQN, "0.png", null, componentTreePath = "tree_0.json"))
    }

    override fun close() {}
  }

  private class TrackingIsolatingClassLoader(
    parent: ClassLoader,
    private val isolatedPrefixes: List<String>,
    private val blockedClasses: Set<String> = emptySet(),
  ) : ClassLoader(parent) {
    val previewScreenshotLookups = AtomicInteger(0)

    override fun loadClass(name: String, resolve: Boolean): Class<*> {
      if (name == PreviewScreenshot::class.java.name) {
        previewScreenshotLookups.incrementAndGet()
      }
      if (name in blockedClasses) {
        throw ClassNotFoundException(name)
      }
      val shouldIsolate = isolatedPrefixes.any { name.startsWith(it) }
      if (!shouldIsolate) {
        return super.loadClass(name, resolve)
      }
      synchronized(getClassLoadingLock(name)) {
        findLoadedClass(name)?.let {
          if (resolve) resolveClass(it)
          return it
        }
        val resource = name.replace('.', '/') + ".class"
        val bytes = parent.getResourceAsStream(resource)?.use { it.readBytes() } ?: throw ClassNotFoundException(name)
        val defined = defineClass(name, bytes, 0, bytes.size)
        if (resolve) resolveClass(defined)
        return defined
      }
    }
  }

  class LegacyTwoArgOnlyRenderer : Closeable {
    fun render(screenshot: PreviewScreenshot, outputFolderPath: String): List<PreviewScreenshotResult> =
      listOf(PreviewScreenshotResult(screenshot.previewId, screenshot.methodFQN, "0.png", null))

    override fun close() {}
  }

  class VersionSkewThrowingRenderer : Closeable {
    var mode: String = ""
    var renderCalls: Int = 0
    var lastOutputDir: String? = null

    fun render(
      screenshot: PreviewScreenshot,
      outputFolderPath: String,
      configuration: RenderConfiguration,
    ): List<PreviewScreenshotResult> {
      renderCalls++
      lastOutputDir = outputFolderPath
      when (mode) {
        "invalid_class" -> throw InvalidClassException("simulated serialVersionUID skew")
        "no_such_method_error" -> throw NoSuchMethodError("simulated method linkage skew")
        "no_class_def_found_error" -> throw NoClassDefFoundError("com/android/tools/render/MissingClass")
        else -> throw IllegalStateException("unexpected mode: $mode")
      }
    }

    override fun close() {}
  }

  @Test
  fun getComponentTree_versionSkewThroughRenderer_degradesToNullLatchesAndDeletesTempDir() {
    val tmpRoot = File(System.getProperty("java.io.tmpdir")).toPath()
    val blameDirsBefore = listBlameTempDirs(tmpRoot)
    val query = resultFor(imagePath = "0.png")

    // 1. NoSuchMethodException from legacy 2-arg-only renderer.
    val legacyLoader =
      TrackingIsolatingClassLoader(
        javaClass.classLoader,
        listOf("com.android.tools.render.", LegacyTwoArgOnlyRenderer::class.java.name),
      )
    val legacyInstance =
      legacyLoader.loadClass(LegacyTwoArgOnlyRenderer::class.java.name).getDeclaredConstructor().newInstance() as Closeable
    val legacyCache = FailureComponentTreeCache(sampleScreenshot)
    val legacyRenderer = Renderer(legacyLoader, legacyInstance)
    assertThat(legacyCache.getComponentTree(query, legacyRenderer)).isNull()
    val lookupsAfterFirstLegacy = legacyLoader.previewScreenshotLookups.get()
    assertThat(lookupsAfterFirstLegacy).isGreaterThan(0)
    assertThat(legacyCache.getComponentTree(query, legacyRenderer)).isNull()
    assertThat(legacyLoader.previewScreenshotLookups.get()).isEqualTo(lookupsAfterFirstLegacy)
    assertThat(listBlameTempDirs(tmpRoot)).isEqualTo(blameDirsBefore)

    // 2. ClassNotFoundException when RenderConfiguration is absent in isolated loader.
    val missingConfigLoader =
      TrackingIsolatingClassLoader(
        javaClass.classLoader,
        listOf("com.android.tools.render.", SingleTreeFakeRenderer::class.java.name),
        blockedClasses = setOf(RenderConfiguration::class.java.name),
      )
    val missingConfigInstance =
      missingConfigLoader.loadClass(SingleTreeFakeRenderer::class.java.name).getDeclaredConstructor().newInstance() as Closeable
    val missingConfigCache = FailureComponentTreeCache(sampleScreenshot)
    val missingConfigRenderer = Renderer(missingConfigLoader, missingConfigInstance)
    assertThat(missingConfigCache.getComponentTree(query, missingConfigRenderer)).isNull()
    val lookupsAfterFirstMissing = missingConfigLoader.previewScreenshotLookups.get()
    assertThat(lookupsAfterFirstMissing).isGreaterThan(0)
    assertThat(missingConfigCache.getComponentTree(query, missingConfigRenderer)).isNull()
    assertThat(missingConfigLoader.previewScreenshotLookups.get()).isEqualTo(lookupsAfterFirstMissing)
    assertThat(listBlameTempDirs(tmpRoot)).isEqualTo(blameDirsBefore)

    // 3-5. InvalidClassException, NoSuchMethodError, and NoClassDefFoundError thrown by isolated renderer.
    for (mode in listOf("invalid_class", "no_such_method_error", "no_class_def_found_error")) {
      val skewLoader =
        TrackingIsolatingClassLoader(
          javaClass.classLoader,
          listOf("com.android.tools.render.", VersionSkewThrowingRenderer::class.java.name),
        )
      val skewClass = skewLoader.loadClass(VersionSkewThrowingRenderer::class.java.name)
      val skewInstance = skewClass.getDeclaredConstructor().newInstance() as Closeable
      skewClass.getMethod("setMode", String::class.java).invoke(skewInstance, mode)

      val cache = FailureComponentTreeCache(sampleScreenshot)
      val renderer = Renderer(skewLoader, skewInstance)
      assertThat(cache.getComponentTree(query, renderer)).isNull()
      // Second call must hit the latched loaded=true state without invoking Renderer.render again.
      assertThat(cache.getComponentTree(query, renderer)).isNull()
      assertThat(skewClass.getMethod("getRenderCalls").invoke(skewInstance)).isEqualTo(1)
      val observedDir = skewClass.getMethod("getLastOutputDir").invoke(skewInstance) as String
      assertThat(File(observedDir).exists()).isFalse()
      assertThat(listBlameTempDirs(tmpRoot)).isEqualTo(blameDirsBefore)
    }
  }

  @Test
  fun getComponentTree_nullRendererDoesNotPermanentlyLatchEmpty() {
    val cache = FailureComponentTreeCache(sampleScreenshot)
    val query = resultFor(imagePath = "0.png")

    // First call with null renderer must return null WITHOUT latching loaded = true.
    assertThat(cache.getComponentTree(query, renderer = null)).isNull()

    // Subsequent call with a real Renderer must still load and cache the component tree.
    val renderer = Renderer(javaClass.classLoader, SingleTreeFakeRenderer())
    val tree = cache.getComponentTree(query, renderer = renderer)
    assertThat(tree?.components?.single()?.name).isEqualTo("RecoveredNode")
  }

  @Test
  fun getComponentTree_rethrowsFatalVirtualMachineErrorAndInterruptedException() {
    val oomCache =
      FailureComponentTreeCache(sampleScreenshot) { _, _, _ ->
        throw RuntimeException("wrapped", OutOfMemoryError("heap exhausted"))
      }
    assertThrows(OutOfMemoryError::class.java) { oomCache.getComponentTree(resultFor(), renderer = null) }

    val interruptedCache =
      FailureComponentTreeCache(sampleScreenshot) { _, _, _ ->
        throw RuntimeException("wrapped", InterruptedException("cancelled"))
      }
    try {
      assertThrows(InterruptedException::class.java) { interruptedCache.getComponentTree(resultFor(), renderer = null) }
      assertThat(Thread.currentThread().isInterrupted).isTrue()
    } finally {
      // Clear interrupt flag so subsequent tests are unaffected.
      Thread.interrupted()
    }
  }

  private fun listBlameTempDirs(tmpRoot: Path): Set<Path> =
    Files.list(tmpRoot).use { stream ->
      stream.filter { it.fileName.toString().startsWith("screenshot-blame-") }.collect(Collectors.toSet())
    }

  private fun writeTree(file: File, previewId: String, nodeName: String) {
    file.parentFile.mkdirs()
    val tree =
      PreviewComponentTree(
        previewId = previewId,
        methodFQN = sampleScreenshot.methodFQN,
        width = 100,
        height = 100,
        components = listOf(ComponentTreeNode(name = nodeName, bounds = ComponentBounds(0, 0, 50, 50))),
      )
    file.bufferedWriter().use { writeComponentTreeToJson(it, tree) }
  }
}
