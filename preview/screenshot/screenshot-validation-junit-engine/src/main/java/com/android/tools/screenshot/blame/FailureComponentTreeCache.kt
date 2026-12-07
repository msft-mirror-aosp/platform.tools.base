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
import com.android.tools.render.common.PreviewComponentTree
import com.android.tools.render.common.PreviewScreenshotResult
import com.android.tools.render.compose.ComposeScreenshot
import com.android.tools.screenshot.renderer.Renderer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

private const val MAX_CAUSE_DEPTH = 16

/**
 * Walks the cause chain of [throwable] and rethrows fatal [VirtualMachineError]s (excluding [StackOverflowError]) and
 * [InterruptedException]s (restoring the thread's interrupt flag).
 */
internal fun rethrowIfFatalOrInterrupted(throwable: Throwable) {
  var current: Throwable? = throwable
  var depth = 0
  while (current != null && depth < MAX_CAUSE_DEPTH) {
    when (current) {
      is VirtualMachineError -> if (current !is StackOverflowError) throw current
      is InterruptedException -> {
        Thread.currentThread().interrupt()
        throw current
      }
    }
    current = current.cause
    depth++
  }
}

/**
 * Lazily re-renders a failing [ComposeScreenshot] **at most once** per
 * [com.android.tools.screenshot.descriptor.PreviewAnnotationDescriptor] with `includeComponentTree = true` and `renderImage = true`, parses
 * every valid `componentTreePath` JSON into memory keyed by preview identity (`previewId`, normalized `imagePath`, `displayName`), and
 * deletes the temporary directory immediately.
 *
 * Non-fatal version-skew exceptions and [LinkageError]s thrown by [Renderer.render] (such as [NoSuchMethodException],
 * [ClassNotFoundException], [java.io.ObjectStreamException], [NoSuchMethodError], or [NoClassDefFoundError]) are caught and degrade cleanly
 * to `null` so blame extraction never masks the underlying screenshot failure.
 *
 * Does **not** retain a [Renderer] reference (the caller passes `context.renderer` at failure time), and [clear] releases cached trees as
 * soon as the owning annotation's child tests finish so JUnit's `TestPlan` never pins component trees or Layoutlib classloaders.
 */
internal class FailureComponentTreeCache(
  private val previewScreenshot: ComposeScreenshot,
  private val renderOverride: ((ComposeScreenshot, String, RenderConfiguration) -> List<PreviewScreenshotResult>)? = null,
) {
  private data class CacheKey(val previewId: String, val imagePath: String, val displayName: String?)

  private val lock = Any()
  private var loaded = false
  private var cleared = false
  private var cachedTrees: Map<CacheKey, PreviewComponentTree>? = null

  /**
   * Returns the [PreviewComponentTree] matching [result]'s identity (`previewId`, normalized `imagePath`, and `displayName`), lazily
   * triggering a single warm re-render on the first failure.
   *
   * Returns `null` if [result] has a blank `imagePath` (without triggering a re-render or latching), if blame extraction fails or
   * encounters non-fatal version-skew exceptions or [LinkageError]s from [Renderer.render], if the re-render omits, errors on, or produces
   * duplicate keys for [result], or if this cache has already been cleared.
   */
  fun getComponentTree(result: PreviewScreenshotResult, renderer: Renderer?): PreviewComponentTree? {
    if (result.imagePath.isBlank()) return null
    val key = cacheKey(result)
    synchronized(lock) {
      if (cleared) return null
      if (!loaded) {
        val renderFn: (ComposeScreenshot, String, RenderConfiguration) -> List<PreviewScreenshotResult> =
          renderOverride ?: renderer?.let { r -> { s, dir, cfg -> r.render(s, dir, cfg) } } ?: return null
        loaded = true
        cachedTrees = loadComponentTrees(renderFn)
      }
      return cachedTrees?.get(key)
    }
  }

  /** Releases cached component trees and prevents any subsequent re-renders. */
  fun clear() {
    synchronized(lock) {
      cleared = true
      cachedTrees = null
    }
  }

  private fun cacheKey(result: PreviewScreenshotResult): CacheKey =
    CacheKey(
      previewId = result.previewId,
      imagePath = result.imagePath.replace('\\', '/'),
      displayName = result.displayName,
    )

  private fun loadComponentTrees(
    renderFn: (ComposeScreenshot, String, RenderConfiguration) -> List<PreviewScreenshotResult>
  ): Map<CacheKey, PreviewComponentTree>? {
    var tempDir: Path? = null
    return try {
      tempDir = Files.createTempDirectory("screenshot-blame-")
      val normalizedRoot = tempDir.toAbsolutePath().normalize()
      // renderImage MUST remain true so StaticPreviewCallbackRunner runs and component bounds match the failing PNG.
      val config = RenderConfiguration(includeComponentTree = true, renderImage = true)
      val results = renderFn(previewScreenshot, normalizedRoot.toString(), config)
      if (results.isEmpty()) return null

      // Count keys across ALL returned results (skipping blank imagePath) BEFORE filtering error != null
      // or componentTreePath == null so colliding keys are poisoned instead of resolved last-wins.
      val keyCounts = HashMap<CacheKey, Int>(results.size)
      for (result in results) {
        if (result.imagePath.isBlank()) continue
        val key = cacheKey(result)
        keyCounts[key] = (keyCounts[key] ?: 0) + 1
      }

      val trees = HashMap<CacheKey, PreviewComponentTree>(results.size)
      for (result in results) {
        if (result.imagePath.isBlank()) continue
        val key = cacheKey(result)
        if (keyCounts[key] != 1) continue
        if (result.error != null) continue
        val tree = readTreeSafely(normalizedRoot, result.componentTreePath) ?: continue
        trees[key] = tree
      }
      trees.takeIf { it.isNotEmpty() }
    } catch (t: Throwable) {
      rethrowIfFatalOrInterrupted(t)
      null
    } finally {
      tempDir?.let { dir ->
        try {
          dir.toFile().deleteRecursively()
        } catch (_: Throwable) {
          // Best-effort cleanup; never mask the underlying screenshot assertion failure.
        }
      }
    }
  }

  private fun readTreeSafely(rootDir: Path, relativePath: String?): PreviewComponentTree? {
    if (relativePath.isNullOrBlank()) return null
    return try {
      val treePath = rootDir.resolve(relativePath).normalize()
      if (!treePath.startsWith(rootDir) || !Files.isRegularFile(treePath)) return null
      Files.newBufferedReader(treePath, StandardCharsets.UTF_8).use { reader ->
        ComponentTreeJsonReader.read(reader)
      }
    } catch (t: Throwable) {
      rethrowIfFatalOrInterrupted(t)
      null
    }
  }
}
