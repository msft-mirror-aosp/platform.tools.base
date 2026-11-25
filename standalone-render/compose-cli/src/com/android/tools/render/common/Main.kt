/*
 * Copyright (C) 2023 The Android Open Source Project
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

package com.android.tools.render.common

import com.android.tools.render.LibraryClassBinaryCache
import com.android.tools.render.RenderConfiguration
import com.android.tools.render.RenderEnvironmentBootstrapper
import com.android.tools.render.Renderer
import com.android.tools.render.animation.AnimationRenderOptions
import com.android.tools.render.animation.PreviewAnimationRenderingResult
import com.android.tools.render.animation.PreviewAnimationResult
import com.android.tools.render.animation.normalizeExplicitAtMillis
import com.android.tools.render.animation.parseAnimationAtMillis
import com.android.tools.render.framework.IJFramework
import com.android.tools.render.validation.ValidationResult
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.Disposer
import java.io.Closeable
import java.io.File
import java.io.PrintStream
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.system.exitProcess
import org.jetbrains.annotations.VisibleForTesting

/**
 * Snapshot of the environment inputs that require a full [Renderer] re-bootstrap when changed.
 *
 * Bootstrapping a [Renderer] via [RenderEnvironmentBootstrapper] is expensive because it initializes a headless IntelliJ
 * [com.intellij.openapi.project.Project], parses `res.apk` into an `ApkResourceRepository`, configures Layoutlib's `Bridge` /
 * `StudioAndroidTargetData`, and sets up `RenderService`.
 *
 * Notice that `projectClassPath` (the user's compiled project `.class` files/directories) is intentionally **excluded** from this key:
 * - When only `projectClassPath` changes between renders (the common case during iterative code edits in the persistent preview daemon),
 *   [WarmEnvironmentKey] remains unchanged (`warmKey == key`). This allows [StandalonePreviewRenderer] to reuse the warm [Renderer] and
 *   reload user classes into a fresh project classloader via [Renderer.refreshClassPath] on each warm batch while preserving external
 *   library classloaders in [LibraryClassBinaryCache].
 * - When resources (`resourceApkPath` / `resourceDirs`), `R.jar` files (`rClassJars`), external library dependencies
 *   (`stableDepsClassPath`), or their modification timestamps change, [WarmEnvironmentKey] changes (`warmKey != key`), triggering disposal
 *   of the stale [Renderer] and a clean re-bootstrap.
 */
private data class WarmEnvironmentKey(
  val fontsPath: String?,
  val resourceApkPath: String,
  val resourceApkLastModified: Long,
  val namespace: String,
  val layoutlibPath: String,
  val resourceDirs: List<String>,
  val resourceDirsTimestamps: List<Long>,
  val rClassJars: List<String>,
  val rClassJarTimestamps: List<Long>,
  val stableDepsClassPath: List<String>,
  val stableDepsTimestamps: List<Long>,
)

internal data class RendererBootstrapRequest(
  val fontsPath: String?,
  val resourceApkPath: String,
  val namespace: String,
  val classPath: List<String>,
  val projectClassPath: List<String>,
  val layoutlibPath: String,
  val resourceDirs: List<String>,
  val rClassJars: List<String>,
)

internal interface ManagedRenderer : Closeable {
  val isDisposed: Boolean

  /** Reloads user project classes from [newProjectClassPath] while keeping warm external dependencies intact. */
  fun refreshClassPath(newClassPath: List<String>, newProjectClassPath: List<String>)

  /**
   * Replaces the project classloader with a fresh one for the classpath of the last [refreshClassPath], [newClassPath] and
   * [newProjectClassPath], whose project classes did not change since.
   */
  fun renewProjectClassLoader(newClassPath: List<String>, newProjectClassPath: List<String>) {
    refreshClassPath(newClassPath, newProjectClassPath)
  }

  /** Renders [screenshot] into [outputFolderPath] according to [configuration]. */
  fun render(
    screenshot: PreviewScreenshot,
    outputFolderPath: String,
    configuration: RenderConfiguration = RenderConfiguration(),
  ): List<PreviewScreenshotResult>

  /**
   * Renders an animated [screenshot] across multiple `PreviewAnimationClock` timestamps into [outputFolderPath] according to [options],
   * emitting frame PNGs and an `<resultId>.animation.json` manifest per resolved preview. Defaults to an empty list for test doubles that
   * only exercise static [render].
   */
  fun renderAnimations(
    screenshot: PreviewScreenshot,
    outputFolderPath: String,
    options: AnimationRenderOptions,
  ): List<PreviewAnimationResult> = emptyList()

  /**
   * Reason why Layoutlib's single render thread is still blocked by the timed-out work of a previous request, as observed when the current
   * request probed it, or `null` if the render thread is available or recovered in place. Does not probe or block.
   */
  val renderThreadPoisonedReason: String?
    get() = null

  /**
   * Probes Layoutlib's single render thread after a batch if any timed-out or poisoned work is recorded, returning the poisoned reason if
   * it remains blocked or `null` if available. Defaults to [renderThreadPoisonedReason] for test doubles that do not implement probing.
   */
  fun checkRenderThreadPoisoned(): String? = renderThreadPoisonedReason

  /**
   * Whether Layoutlib's single render thread may still run the work of a preview that timed out, in this request or an earlier one. Does
   * not probe or block.
   */
  val renderThreadMayBeBlocked: Boolean
    get() = renderThreadPoisonedReason != null

  /** Disposes completed [RenderTask]s from the finished batch so sessions and view trees are not retained while idle. */
  fun disposeCompletedRenders() {}

  /** Whether this renderer records the project classes whose code runs (see [executedProjectClasses]). */
  val recordsExecutedProjectClasses: Boolean
    get() = false

  /** Forgets the project classes whose code ran so far (see [executedProjectClasses]). */
  fun clearExecutedProjectClasses() {}

  /**
   * The internal names of the project classes whose code ran since the last [clearExecutedProjectClasses], or `null` if they are unknown,
   * which disables selective rendering (see [SelectivePreviewCache]).
   */
  fun executedProjectClasses(): Set<String>? = null
}

/** Refreshes the project classloader of a warm batch (see [ManagedRenderer.refreshClassPath]). */
internal interface ProjectClassLoaderRefresher {
  /** Refreshes the project classloader once in the batch, before its first render, unless it is fresh already. */
  fun ensureFresh()

  /** Replaces the project classloader with a fresh one, so that the next render does not see the state left by the earlier ones. */
  fun renew()
}

@VisibleForTesting
internal class RealManagedRenderer
@VisibleForTesting
internal constructor(
  private val delegate: Renderer,
  private val postRequestRecoveryTimeoutMs: Long? = null,
) : ManagedRenderer {
  override val isDisposed: Boolean
    get() = delegate.project.isDisposed || delegate.module.isDisposed

  /** Reloads user project classes on [delegate]. */
  override fun refreshClassPath(newClassPath: List<String>, newProjectClassPath: List<String>) {
    delegate.refreshClassPath(newClassPath, newProjectClassPath)
  }

  override fun renewProjectClassLoader(newClassPath: List<String>, newProjectClassPath: List<String>) {
    delegate.renewProjectClassLoader()
  }

  /** Delegates rendering of [screenshot] to [delegate]. */
  override fun render(
    screenshot: PreviewScreenshot,
    outputFolderPath: String,
    configuration: RenderConfiguration,
  ): List<PreviewScreenshotResult> = delegate.render(screenshot, outputFolderPath, configuration)

  override fun renderAnimations(
    screenshot: PreviewScreenshot,
    outputFolderPath: String,
    options: AnimationRenderOptions,
  ): List<PreviewAnimationResult> = delegate.renderAnimations(screenshot, outputFolderPath, options)

  override val renderThreadPoisonedReason: String?
    get() = delegate.renderThreadPoisonedReason

  override fun checkRenderThreadPoisoned(): String? = delegate.checkRenderThreadPoisoned(postRequestRecoveryTimeoutMs)

  override val renderThreadMayBeBlocked: Boolean
    get() = delegate.renderThreadMayBeBlocked

  /** Drains and disposes completed [RenderTask]s from the finished batch. */
  override fun disposeCompletedRenders() {
    delegate.disposeCompletedRenders()
  }

  override val recordsExecutedProjectClasses: Boolean
    get() = true

  override fun clearExecutedProjectClasses() {
    delegate.clearExecutedProjectClasses()
  }

  override fun executedProjectClasses(): Set<String>? = delegate.executedProjectClasses()

  /** Disposes the underlying [Renderer]. */
  override fun close() {
    delegate.close()
  }
}

private val RESULT_COMPARATOR: Comparator<PreviewScreenshotResult> =
  compareBy(
    { it.imagePath.ifEmpty { null } ?: it.componentTreePath.orEmpty() },
    { it.methodFQN },
    { it.previewId },
    { it.displayName.orEmpty() },
  )

/**
 * The largest number of previews whose own project classes changed that a batch renders with a fresh project classloader each (see
 * [SelectivePreviewCache]).
 */
private const val MAX_ISOLATED_RENDERS = 4

/**
 * The number of previews that share a project classloader when a batch renders more than [MAX_ISOLATED_RENDERS] previews whose own project
 * classes changed. Not more than [MAX_ISOLATED_RENDERS], so that an edit that invalidates the previews of a single group renders them again
 * in fresh classloaders.
 */
private const val RENDERS_PER_SHARED_CLASSLOADER = 4

/** The image path that [Renderer] would have used for the first image of [screenshot], for results of screenshots that threw. */
private fun defaultErrorImagePath(screenshot: PreviewScreenshot, renderImage: Boolean): String {
  if (!renderImage) return ""
  val packagePath = Renderer.sanitizePackagePath(screenshot.methodFQN)
  val baseResultId = Renderer.sanitizeBaseResultId(screenshot.previewId, screenshot.methodFQN)
  return if (packagePath.isEmpty()) "${baseResultId}_0.png" else packagePath + File.separator + "${baseResultId}_0.png"
}

/**
 * Renders [PreviewScreenshot]s (e.g. Compose previews or Wear Tiles previews) outside of Android Studio.
 *
 * Supports two execution lifecycles controlled by `reuseEnvironment` in [render]:
 * 1. **Warm Daemon Mode (`reuseEnvironment = true`, default)**: Reuses a process-wide warm [Renderer] across invocations (such as repeated
 *    gRPC requests in `PreviewRendererServiceImpl`) as long as [WarmEnvironmentKey] matches, refreshing the project `.class` loader via
 *    [Renderer.refreshClassPath] before each warm batch that renders a preview while preserving the initialized Layoutlib environment and
 *    [LibraryClassBinaryCache]. Compose previews whose project classes did not change since the warm [Renderer] last rendered them are
 *    copied from its [SelectivePreviewCache] instead (see [PreviewRenderingResult.selectiveCacheHits]).
 * 2. **One-Shot CLI Mode (`reuseEnvironment = false`)**: Bootstraps a dedicated [Renderer] for a single batch and closes it immediately
 *    after rendering (used by [main]).
 */
class StandalonePreviewRenderer
/**
 * Allows tests to inject a fake [ManagedRenderer] through [rendererFactory] instead of bootstrapping a real [Renderer], and to bound the
 * [SelectivePreviewCache] of the warm renderer it bootstraps to [selectiveCacheMaxEntries] renders.
 */
internal constructor(
  private val fontsPath: String?,
  private val resourceApkPath: String,
  private val namespace: String,
  private val classPath: List<String>,
  private val projectClassPath: List<String>,
  private val layoutlibPath: String,
  private val resourceDirs: List<String>,
  private val rClassJars: List<String>,
  private val rendererFactory: (RendererBootstrapRequest) -> ManagedRenderer,
  private val selectiveCacheMaxEntries: Int = SelectivePreviewCache.DEFAULT_MAX_ENTRIES,
) {

  constructor(
    fontsPath: String?,
    resourceApkPath: String,
    namespace: String,
    classPath: List<String>,
    projectClassPath: List<String> = emptyList(),
    layoutlibPath: String,
    resourceDirs: List<String> = emptyList(),
    rClassJars: List<String> = emptyList(),
  ) : this(
    fontsPath = fontsPath,
    resourceApkPath = resourceApkPath,
    namespace = namespace,
    classPath = classPath,
    projectClassPath = projectClassPath,
    layoutlibPath = layoutlibPath,
    resourceDirs = resourceDirs,
    rClassJars = rClassJars,
    rendererFactory = ::defaultRendererFactory,
  )

  @JvmOverloads
  constructor(
    fontsPath: String?,
    resourceApkPath: String,
    namespace: String,
    classPath: List<String>,
    layoutlibPath: String,
    resourceDirs: List<String> = emptyList(),
    rClassJars: List<String> = emptyList(),
  ) : this(
    fontsPath = fontsPath,
    resourceApkPath = resourceApkPath,
    namespace = namespace,
    classPath = classPath,
    projectClassPath = emptyList(),
    layoutlibPath = layoutlibPath,
    resourceDirs = resourceDirs,
    rClassJars = rClassJars,
    rendererFactory = ::defaultRendererFactory,
  )

  /**
   * Renders the requested [screenshots] into [outputFolder] according to [configuration].
   *
   * This method does not throw: batch-level failures are returned in [PreviewRenderingResult.globalError]. Any [Error] evicts the warm
   * [Renderer] from the cache and closes it once no other caller is using it, since the error may have left it in an inconsistent state. A
   * [StackOverflowError] (for example, a user preview with unbounded recursion) is reported with [PreviewRenderingResult.isFatalJvmError]
   * set to `false`. Other [VirtualMachineError]s, such as [OutOfMemoryError], mean that the hosting JVM itself is no longer healthy, so
   * they are reported in [PreviewRenderingResult.globalError] with [PreviewRenderingResult.isFatalJvmError] set to `true` (and
   * [PreviewRenderingResult.fatalJvmError] set to the error class name) so long-running daemon callers can retire after answering while CLI
   * callers still write the results JSON file.
   *
   * Note: [configuration] intentionally has no default value on this overload so that 2-arg `render(screenshots, outputFolder)` and named
   * `render(screenshots, outputFolder, reuseEnvironment = ...)` calls remain unambiguous alongside the boolean `@JvmOverloads` overload.
   *
   * @param screenshots The list of preview configurations (method FQNs and parameters) to render.
   * @param outputFolder Destination directory for rendered PNG images and component tree JSON files.
   * @param configuration Output and inspection options controlling image rendering, component tree extraction, system UI decorations, and
   *   animation detection.
   * @param reuseEnvironment When `true`, acquires and reuses the process-wide warm [Renderer] via [acquireWarmRenderer] instead of
   *   bootstrapping and tearing down the environment on every call.
   * @param probeRenderThreadAfterBatch When `true` and [reuseEnvironment] is `true`, probes the render thread after the batch if a timeout
   *   or poison was recorded so long-lived hosts can retire eagerly even when the culprit was the last preview in the batch.
   * @return the per-screenshot results, or a [PreviewRenderingResult.globalError] when the batch could not be rendered.
   */
  @JvmOverloads
  fun render(
    screenshots: List<PreviewScreenshot>,
    outputFolder: String,
    configuration: RenderConfiguration,
    reuseEnvironment: Boolean = true,
    probeRenderThreadAfterBatch: Boolean = false,
  ): PreviewRenderingResult {
    return try {
      // Some callers supply R.jar files inside the general `classPath` rather than via `rClassJars`.
      // Extract them explicitly so ResourceIdManager can initialize library R-class resource IDs.
      val resolvedRClassJars = rClassJars.ifEmpty {
        classPath.filter { it.endsWith("/R.jar") || it.endsWith("\\R.jar") || it.endsWith("-R.jar") }
      }
      val bootstrapRequest =
        RendererBootstrapRequest(
          fontsPath = fontsPath,
          resourceApkPath = resourceApkPath,
          namespace = namespace,
          classPath = classPath,
          projectClassPath = projectClassPath,
          layoutlibPath = layoutlibPath,
          resourceDirs = resourceDirs,
          rClassJars = resolvedRClassJars,
        )
      if (reuseEnvironment) {
        // Combine `classPath` and `resolvedRClassJars` (preserving order while removing duplicates) to match
        // StandaloneModuleClassLoaderManager's full classpath.
        val fullClassPath = (classPath + resolvedRClassJars).distinct()
        repeat(2) {
          val acquired =
            try {
              acquireWarmRenderer(bootstrapRequest, fullClassPath, rendererFactory, selectiveCacheMaxEntries)
            } catch (e: Error) {
              // Errors thrown while rendering are already handled by `renderBatch`, which evicts the affected handle. Errors thrown
              // before a handle is acquired (computing the environment key or bootstrapping) also close the warm renderer.
              try {
                closeWarmRenderer()
              } catch (closeFailure: Throwable) {
                e.addSuppressed(closeFailure)
              }
              throw e
            }
          val batchOutcome =
            try {
              acquired.handle.renderBatch(fullClassPath, projectClassPath, acquired.freshlyBootstrapped) { managedRenderer, refresher ->
                val selectiveResults =
                  renderAllSelectively(managedRenderer, acquired.handle.selectiveCache, screenshots, outputFolder, configuration, refresher)
                val poisonedReason =
                  when {
                    probeRenderThreadAfterBatch -> managedRenderer.checkRenderThreadPoisoned()
                    // A batch that only copied cached renders started no request: the reason of an earlier one does not apply.
                    selectiveResults.renderedAny -> managedRenderer.renderThreadPoisonedReason
                    else -> null
                  }
                selectiveResults to poisonedReason
              }
            } finally {
              acquired.handle.unlockIfHeldByCurrentThread()
              acquired.handle.release()
            }
          if (batchOutcome != null) {
            val (selectiveResults, poisonedReason) = batchOutcome
            return PreviewRenderingResult(
              globalError = null,
              screenshotResults = selectiveResults.results,
              fatalJvmError = null,
              renderThreadPoisonedReason = poisonedReason,
              selectiveCacheHits = selectiveResults.cacheHits,
            )
          }
        }
        throw IllegalStateException("Warm renderer was repeatedly disposed or invalidated before rendering could start")
      }

      // Cold / one-shot path: bootstrap a fresh Renderer and close it immediately via `.use {}`. A fresh process cannot observe a render
      // thread blocked by a previous request, and the JVM exits right after writing results, so `renderThreadPoisonedReason` stays null.
      rendererFactory(bootstrapRequest).use { managedRenderer ->
        val results = renderAll(managedRenderer, screenshots, outputFolder, configuration)
        PreviewRenderingResult(
          globalError = null,
          screenshotResults = results,
          fatalJvmError = null,
          renderThreadPoisonedReason = null,
        )
      }
    } catch (e: StackOverflowError) {
      // The warm renderer has already been evicted (see the KDoc above), so the next request bootstraps a fresh one.
      PreviewRenderingResult(e.stackTraceToString(), emptyList())
    } catch (e: VirtualMachineError) {
      val errorName = e.javaClass.simpleName.ifEmpty { e.javaClass.name }
      val errorText = runCatching { e.stackTraceToString() }.getOrElse { e.javaClass.name }
      PreviewRenderingResult(errorText, emptyList(), fatalJvmError = errorName)
    } catch (t: Throwable) {
      PreviewRenderingResult(t.stackTraceToString(), emptyList())
    }
  }

  /**
   * Compatibility overload forwarding individual boolean flags to [render] via [RenderConfiguration].
   *
   * Preserves the 2-arg JVM signature `render(List, String)` and named boolean call sites across repositories.
   */
  @JvmOverloads
  fun render(
    screenshots: List<PreviewScreenshot>,
    outputFolder: String,
    includeComponentTree: Boolean = false,
    renderImage: Boolean = true,
    reuseEnvironment: Boolean = true,
    allowShowDecorations: Boolean = false,
    detectAnimations: Boolean = false,
    probeRenderThreadAfterBatch: Boolean = false,
  ): PreviewRenderingResult =
    render(
      screenshots = screenshots,
      outputFolder = outputFolder,
      configuration =
        RenderConfiguration(
          includeComponentTree = includeComponentTree,
          renderImage = renderImage,
          allowShowDecorations = allowShowDecorations,
          detectAnimations = detectAnimations,
        ),
      reuseEnvironment = reuseEnvironment,
      probeRenderThreadAfterBatch = probeRenderThreadAfterBatch,
    )

  /** Renders every screenshot in [screenshots] using [renderer], capturing non-fatal exceptions as per-screenshot errors. */
  private fun renderAll(
    renderer: ManagedRenderer,
    screenshots: List<PreviewScreenshot>,
    outputFolder: String,
    configuration: RenderConfiguration,
  ): List<PreviewScreenshotResult> =
    screenshots.flatMap { screenshot -> renderScreenshot(renderer, screenshot, outputFolder, configuration) }.sortedWith(RESULT_COMPARATOR)

  /** Renders [screenshot] using [renderer], capturing non-fatal exceptions as an error. */
  private fun renderScreenshot(
    renderer: ManagedRenderer,
    screenshot: PreviewScreenshot,
    outputFolder: String,
    configuration: RenderConfiguration,
  ): List<PreviewScreenshotResult> =
    try {
      renderer.render(screenshot, outputFolder, configuration)
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw e
    } catch (e: ProcessCanceledException) {
      throw e
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      listOf(
        PreviewScreenshotResult(
          previewId = screenshot.previewId,
          methodFQN = screenshot.methodFQN,
          imagePath = defaultErrorImagePath(screenshot, configuration.renderImage),
          error = e.toScreenshotError(),
        )
      )
    }

  /**
   * The results of [renderAllSelectively]: [cacheHits] screenshots were copied from [SelectivePreviewCache], and [renderedAny] when it
   * rendered previews instead of only copying cached renders.
   */
  private class SelectiveRenderResults(val results: List<PreviewScreenshotResult>, val cacheHits: Int, val renderedAny: Boolean)

  /**
   * Renders every screenshot in [screenshots] like [renderAll], except the screenshots whose renders [cache] holds, if none of the project
   * classes they depended on changed: their files are copied instead. A batch that only copies files neither refreshes the project
   * classloader nor runs Layoutlib.
   *
   * A render may depend on the state left in the project classloader by the earlier renders of the batch, like the caches they filled, so
   * each render is cached with the classes that ran before it in the same classloader. When the batch renders a few previews, the usual
   * case after an edit, each one gets a fresh project classloader, so that it depends on its own classes only. Otherwise, a fresh
   * classloader for every preview would cost more than it saves, so groups of [RENDERS_PER_SHARED_CLASSLOADER] previews share one, except
   * the previews whose own classes did not change: they render again only because of the classes of the previews they followed, so each one
   * gets a fresh classloader, and they do not depend on those classes anymore.
   */
  private fun renderAllSelectively(
    renderer: ManagedRenderer,
    cache: SelectivePreviewCache,
    screenshots: List<PreviewScreenshot>,
    outputFolder: String,
    configuration: RenderConfiguration,
    refresher: ProjectClassLoaderRefresher,
  ): SelectiveRenderResults {
    val rendered = HashMap<Int, List<PreviewScreenshotResult>>()
    var cacheHits = 0
    var renderedAny = false
    cache.startBatch(projectClassPath).use { batch ->
      val keys = screenshots.map { if (renderer.recordsExecutedProjectClasses) cache.keyOf(it, configuration) else null }
      // Copy all the reusable results before rendering the others, whose new entries could evict them.
      val reuses = keys.map { key -> key?.let { batch.reuse(it, outputFolder) } }
      reuses.forEachIndexed { index, reuse ->
        if (reuse is SelectivePreviewCache.Reuse.Hit) {
          rendered[index] = reuse.results
          cacheHits += reuse.results.size
        }
      }
      val (isolatedRenders, groupedRenders) =
        screenshots.indices.filter { it !in rendered }.partition { (reuses[it] as? SelectivePreviewCache.Reuse.Miss)?.isolate == true }
      val isolated = isolatedRenders.toSet()
      renderedAny = isolatedRenders.isNotEmpty() || groupedRenders.isNotEmpty()
      val rendersPerClassLoader =
        when {
          !renderer.recordsExecutedProjectClasses -> Int.MAX_VALUE
          groupedRenders.size <= MAX_ISOLATED_RENDERS -> 1
          else -> RENDERS_PER_SHARED_CLASSLOADER
        }
      var rendersInClassLoader = 0
      // The project classes whose code ran in the current project classloader, or null if they are unknown.
      var classLoaderClasses: MutableSet<String>? = HashSet()
      for (index in groupedRenders + isolatedRenders) {
        val maxRenders = if (index in isolated) 1 else rendersPerClassLoader
        // Renewing waits for the disposal of the earlier renders on the render thread, which a render that timed out may still block.
        if (rendersInClassLoader >= maxRenders && !renderer.renderThreadMayBeBlocked) {
          refresher.renew()
          rendersInClassLoader = 0
          classLoaderClasses = HashSet()
        } else {
          refresher.ensureFresh()
          if (rendersInClassLoader > 0) {
            // The code of the earlier renders may have kept running on other threads, like coroutines, and left more state.
            val lateClasses = renderer.executedProjectClasses()
            classLoaderClasses = if (lateClasses != null) classLoaderClasses?.apply { addAll(lateClasses) } else null
          }
        }
        rendersInClassLoader++
        renderer.clearExecutedProjectClasses()
        val results = renderScreenshot(renderer, screenshots[index], outputFolder, configuration)
        val executedClasses = renderer.executedProjectClasses()
        val earlierClasses = classLoaderClasses
        keys[index]?.let { key ->
          if (executedClasses != null && earlierClasses != null) {
            batch.store(key, results, outputFolder, executedClasses, earlierClasses)
          } else {
            batch.remove(key)
          }
        }
        classLoaderClasses = if (executedClasses != null) earlierClasses?.apply { addAll(executedClasses) } else null
        rendered[index] = results
      }
    }
    return SelectiveRenderResults(
      screenshots.indices.flatMap { rendered.getValue(it) }.sortedWith(RESULT_COMPARATOR),
      cacheHits,
      renderedAny,
    )
  }

  /**
   * Renders animated [screenshots] across multiple `PreviewAnimationClock` timestamps into [outputFolder], reusing the process-wide warm
   * [Renderer] when [reuseEnvironment] is `true`.
   */
  @JvmOverloads
  fun renderAnimations(
    screenshots: List<PreviewScreenshot>,
    outputFolder: String,
    options: AnimationRenderOptions = AnimationRenderOptions(),
    reuseEnvironment: Boolean = true,
    probeRenderThreadAfterBatch: Boolean = false,
  ): PreviewAnimationRenderingResult {
    return try {
      val normalizedOptions = options.copy(atMillis = normalizeExplicitAtMillis(options.atMillis))
      val resolvedRClassJars = rClassJars.ifEmpty {
        classPath.filter { it.endsWith("/R.jar") || it.endsWith("\\R.jar") || it.endsWith("-R.jar") }
      }
      val bootstrapRequest =
        RendererBootstrapRequest(
          fontsPath = fontsPath,
          resourceApkPath = resourceApkPath,
          namespace = namespace,
          classPath = classPath,
          projectClassPath = projectClassPath,
          layoutlibPath = layoutlibPath,
          resourceDirs = resourceDirs,
          rClassJars = resolvedRClassJars,
        )
      val animComparator: Comparator<PreviewAnimationResult> =
        compareBy(
          { it.manifestPath.ifEmpty { null } ?: it.framePaths.firstOrNull().orEmpty() },
          { it.methodFQN },
          { it.previewId },
          { it.displayName.orEmpty() },
        )
      if (reuseEnvironment) {
        val fullClassPath = (classPath + resolvedRClassJars).distinct()
        repeat(2) {
          val acquired =
            try {
              acquireWarmRenderer(bootstrapRequest, fullClassPath, rendererFactory, selectiveCacheMaxEntries)
            } catch (e: Error) {
              try {
                closeWarmRenderer()
              } catch (closeFailure: Throwable) {
                e.addSuppressed(closeFailure)
              }
              throw e
            }
          val batchOutcome =
            try {
              acquired.handle.renderBatch(fullClassPath, projectClassPath, acquired.freshlyBootstrapped) { managedRenderer, refresher ->
                refresher.ensureFresh()
                val animationResults = renderAllAnimations(managedRenderer, screenshots, outputFolder, normalizedOptions, animComparator)
                val poisonedReason =
                  if (probeRenderThreadAfterBatch) managedRenderer.checkRenderThreadPoisoned()
                  else managedRenderer.renderThreadPoisonedReason
                animationResults to poisonedReason
              }
            } finally {
              acquired.handle.unlockIfHeldByCurrentThread()
              acquired.handle.release()
            }
          if (batchOutcome != null) {
            val (results, poisonedReason) = batchOutcome
            return PreviewAnimationRenderingResult(
              globalError = null,
              animationResults = results,
              fatalJvmError = null,
              renderThreadPoisonedReason = poisonedReason,
            )
          }
        }
        throw IllegalStateException("Warm renderer was repeatedly disposed or invalidated before animation rendering could start")
      }

      rendererFactory(bootstrapRequest).use { managedRenderer ->
        val results = renderAllAnimations(managedRenderer, screenshots, outputFolder, normalizedOptions, animComparator)
        PreviewAnimationRenderingResult(
          globalError = null,
          animationResults = results,
          fatalJvmError = null,
          renderThreadPoisonedReason = null,
        )
      }
    } catch (e: StackOverflowError) {
      PreviewAnimationRenderingResult(e.stackTraceToString(), emptyList())
    } catch (e: VirtualMachineError) {
      val errorName = e.javaClass.simpleName.ifEmpty { e.javaClass.name }
      val errorText = runCatching { e.stackTraceToString() }.getOrElse { e.javaClass.name }
      PreviewAnimationRenderingResult(errorText, emptyList(), fatalJvmError = errorName)
    } catch (t: Throwable) {
      PreviewAnimationRenderingResult(t.stackTraceToString(), emptyList())
    }
  }

  private fun renderAllAnimations(
    renderer: ManagedRenderer,
    screenshots: List<PreviewScreenshot>,
    outputFolder: String,
    options: AnimationRenderOptions,
    comparator: Comparator<PreviewAnimationResult>,
  ): List<PreviewAnimationResult> =
    screenshots
      .flatMap { screenshot ->
        try {
          renderer.renderAnimations(screenshot, outputFolder, options)
        } catch (e: InterruptedException) {
          Thread.currentThread().interrupt()
          throw e
        } catch (e: ProcessCanceledException) {
          throw e
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          listOf(
            PreviewAnimationResult(
              previewId = screenshot.previewId,
              methodFQN = screenshot.methodFQN,
              manifestPath = "",
              framePaths = emptyList(),
              error = e.toScreenshotError(),
            )
          )
        }
      }
      .sortedWith(comparator)

  companion object {
    private fun defaultRendererFactory(request: RendererBootstrapRequest): ManagedRenderer =
      RealManagedRenderer(
        RenderEnvironmentBootstrapper(
            fontsPath = request.fontsPath,
            resourceApkPath = request.resourceApkPath,
            namespace = request.namespace,
            classPath = request.classPath,
            projectClassPath = request.projectClassPath,
            layoutlibPath = request.layoutlibPath,
            resourceDirs = request.resourceDirs,
            rClassJars = request.rClassJars,
          )
          .bootstrap()
      )

    private data class AcquiredWarmRenderer(
      val handle: WarmRendererHandle,
      val freshlyBootstrapped: Boolean,
    )

    /**
     * Ref-counted handle holding an active [ManagedRenderer] and its corresponding [WarmEnvironmentKey].
     *
     * Reference counting guarantees that if [closeWarmRenderer] or an environment eviction occurs while a render is actively executing on
     * another thread, the underlying [ManagedRenderer] is not closed until that render completes its work and releases its reference.
     *
     * Rendering and `projectClassPath` refreshes on a given handle are serialized via [renderLock], matching [Renderer]'s single-caller
     * contract. Every warm batch after the initial bootstrap that renders a preview refreshes `projectClassPath` first so modified user
     * `.class` files are reloaded into a fresh project classloader without leaking user static state across requests, while external
     * library classloaders remain cached in [LibraryClassBinaryCache].
     *
     * The renders of the previews whose project classes did not change are reused from [selectiveCache], which is dropped with this handle,
     * so it never outlives the resources and library classes ([key]) it was rendered with.
     */
    private class WarmRendererHandle(
      val key: WarmEnvironmentKey,
      val renderer: ManagedRenderer,
      private val bootstrapProjectClassPath: List<String>,
      selectiveCacheMaxEntries: Int,
    ) {
      private val refCount = AtomicInteger(1)
      private val renderLock = ReentrantLock()
      val selectiveCache = SelectivePreviewCache(maxEntries = selectiveCacheMaxEntries)
      @Volatile private var isEvicted = false
      @Volatile private var isCorrupted = false
      private var skipInitialClassPathRefresh = true

      val isUsable: Boolean
        get() = !isEvicted && !isCorrupted && !renderer.isDisposed

      /** Number of callers waiting to acquire [renderLock]. */
      val queuedRenderCallers: Int
        get() = renderLock.queueLength

      fun retain(): Boolean {
        while (true) {
          val current = refCount.get()
          if (current <= 0 || !isUsable) return false
          if (refCount.compareAndSet(current, current + 1)) {
            if (!isUsable) {
              release()
              return false
            }
            return true
          }
        }
      }

      /**
       * Acquires [renderLock] for the caller that just bootstrapped this handle before publishing it in [warmHandle], guaranteeing that the
       * bootstrapping caller runs its initial batch before any concurrent caller that queued on [bootstrapLock].
       */
      fun lockInitialRender() {
        renderLock.lock()
      }

      fun unlockIfHeldByCurrentThread() {
        if (renderLock.isHeldByCurrentThread) {
          renderLock.unlock()
        }
      }

      /**
       * Executes [block] under [renderLock]. [block] must call [ProjectClassLoaderRefresher.ensureFresh] before rendering, which refreshes
       * `projectClassPath` once in each warm batch (except the first batch run by the caller that freshly bootstrapped this handle with the
       * same `projectClassPath`).
       *
       * Any [CancellationException] (including [ProcessCanceledException]) thrown by [block] (including during an opt-in post-batch
       * render-thread probe submission) propagates out of [renderBatch] so the caller fails the batch rather than treating cancellation as
       * a poisoned render thread.
       *
       * @return the result of [block], or `null` if this handle was disposed or corrupted while waiting on [renderLock] so the caller can
       *   release this handle and acquire a fresh one.
       */
      fun <T> renderBatch(
        fullClassPath: List<String>,
        projectClassPath: List<String>,
        freshlyBootstrapped: Boolean,
        block: (renderer: ManagedRenderer, refresher: ProjectClassLoaderRefresher) -> T,
      ): T? {
        if (!freshlyBootstrapped) {
          renderLock.lock()
        } else {
          check(renderLock.isHeldByCurrentThread) { "Freshly bootstrapped WarmRendererHandle must already hold renderLock" }
        }
        try {
          // An evicted (but not corrupted) handle still serves callers that retained it before eviction; it closes once the last
          // caller releases it.
          if (isCorrupted || renderer.isDisposed) {
            evictWarmHandleIfMatch(this)
            return null
          }
          val skipRefresh = freshlyBootstrapped && skipInitialClassPathRefresh && projectClassPath == bootstrapProjectClassPath
          skipInitialClassPathRefresh = false
          var refreshed = skipRefresh
          var refreshFailed = false
          val handle = this
          val refresher =
            object : ProjectClassLoaderRefresher {
              override fun ensureFresh() {
                if (!refreshed) replace { renderer.refreshClassPath(fullClassPath, projectClassPath) }
              }

              override fun renew() {
                if (refreshed) replace { renderer.renewProjectClassLoader(fullClassPath, projectClassPath) } else ensureFresh()
              }

              private fun replace(action: () -> Unit) {
                refreshed = true
                try {
                  action()
                } catch (t: Throwable) {
                  // A failed refresh leaves the classloader in an unknown state for any Throwable, not only Errors, so mark the handle as
                  // corrupted here. The outer catch below repeats the eviction, which is then a no-op.
                  refreshFailed = true
                  isCorrupted = true
                  evictWarmHandleIfMatch(handle)
                  throw t
                }
              }
            }
          val results =
            try {
              block(renderer, refresher)
            } catch (t: Throwable) {
              if (t !is Error && !refreshFailed) {
                try {
                  renderer.disposeCompletedRenders()
                } catch (disposeFailure: Throwable) {
                  t.addSuppressed(disposeFailure)
                }
              }
              throw t
            }
          renderer.disposeCompletedRenders()
          return results
        } catch (t: Throwable) {
          if (t is Error) {
            isCorrupted = true
            evictWarmHandleIfMatch(this)
          }
          throw t
        } finally {
          renderLock.unlock()
        }
      }

      fun markEvicted() {
        isEvicted = true
      }

      fun release() {
        if (refCount.decrementAndGet() == 0) {
          try {
            renderer.close()
          } finally {
            selectiveCache.clear()
          }
        }
      }
    }

    /**
     * Lightweight lock guarding strictly O(1) in-memory reads/writes of [warmKey], [warmHandle], and [closeGeneration].
     *
     * Never held during filesystem walks, [ManagedRenderer.refreshClassPath], [RenderEnvironmentBootstrapper.bootstrap], or
     * [ManagedRenderer.close] disposal I/O.
     */
    private val warmStateLock = Any()

    /** Serializes slow-path cache misses so concurrent callers for the same environment bootstrap once instead of duplicating Projects. */
    private val bootstrapLock = ReentrantLock()

    private var warmKey: WarmEnvironmentKey? = null
    private var warmHandle: WarmRendererHandle? = null
    private var closeGeneration: Long = 0L

    /** Number of callers waiting for [bootstrapLock]. Lets tests wait deterministically for a caller to queue up. */
    internal val queuedBootstrapCallers: Int
      get() = bootstrapLock.queueLength

    /** Number of callers waiting to render on the cached warm handle. Lets tests wait deterministically for a caller to queue up. */
    internal val queuedWarmRenderCallers: Int
      get() = synchronized(warmStateLock) { warmHandle }?.queuedRenderCallers ?: 0

    /** The [SelectivePreviewCache] of the cached warm handle, if any. */
    internal val warmSelectiveCacheForTest: SelectivePreviewCache?
      get() = synchronized(warmStateLock) { warmHandle }?.selectiveCache

    private fun computeEnvironmentKey(request: RendererBootstrapRequest, fullClassPath: List<String>): WarmEnvironmentKey {
      val stableDeps = LibraryClassBinaryCache.computeStableDepsClassPath(fullClassPath, request.projectClassPath)
      return WarmEnvironmentKey(
        fontsPath = request.fontsPath,
        resourceApkPath = request.resourceApkPath,
        resourceApkLastModified = if (request.resourceApkPath.isNotEmpty()) File(request.resourceApkPath).lastModified() else 0L,
        namespace = request.namespace,
        layoutlibPath = request.layoutlibPath,
        resourceDirs = request.resourceDirs,
        // Walk the directories again: a batch whose previews are all cached can follow the previous one by less than the cache period.
        resourceDirsTimestamps = request.resourceDirs.map { LibraryClassBinaryCache.computePathTimestamp(it, maxCacheAgeMs = 0) },
        rClassJars = request.rClassJars,
        rClassJarTimestamps = request.rClassJars.map { File(it).lastModified() },
        stableDepsClassPath = stableDeps,
        stableDepsTimestamps = stableDeps.map { LibraryClassBinaryCache.computePathTimestamp(it, maxCacheAgeMs = 0) },
      )
    }

    /**
     * Returns a retained [WarmRendererHandle] matching [request], or bootstraps a new one if none exists or if environment inputs changed.
     * The caller MUST call [WarmRendererHandle.release] on [AcquiredWarmRenderer.handle] when done.
     */
    private fun acquireWarmRenderer(
      request: RendererBootstrapRequest,
      fullClassPath: List<String>,
      rendererFactory: (RendererBootstrapRequest) -> ManagedRenderer,
      selectiveCacheMaxEntries: Int,
    ): AcquiredWarmRenderer {
      // Compute environment timestamps outside all locks so filesystem walks never block `closeWarmRenderer()` or other callers.
      val fastKey = computeEnvironmentKey(request, fullClassPath)

      synchronized(warmStateLock) {
        val existing = warmHandle
        if (existing != null && warmKey == fastKey && existing.retain()) {
          return AcquiredWarmRenderer(existing, freshlyBootstrapped = false)
        }
      }

      bootstrapLock.lock()
      try {
        synchronized(warmStateLock) {
          val existing = warmHandle
          if (existing != null && warmKey == fastKey && existing.retain()) {
            return AcquiredWarmRenderer(existing, freshlyBootstrapped = false)
          }
        }

        // Re-read environment timestamps under bootstrapLock before evicting an existing handle so a thread preempted before
        // bootstrapLock cannot tag a fresh bootstrap with a stale pre-lock WarmEnvironmentKey.
        val key = computeEnvironmentKey(request, fullClassPath)
        val generationAtStart: Long
        var evictedHandle: WarmRendererHandle? = null
        synchronized(warmStateLock) {
          val existing = warmHandle
          if (existing != null && warmKey == key && existing.retain()) {
            return AcquiredWarmRenderer(existing, freshlyBootstrapped = false)
          }
          existing?.markEvicted()
          evictedHandle = existing
          warmHandle = null
          warmKey = null
          generationAtStart = closeGeneration
        }
        // Release the cache's reference outside warmStateLock so any resulting `renderer.close()` I/O does not hold warmStateLock.
        evictedHandle?.release()

        val freshRenderer = rendererFactory(request)
        val freshHandle =
          WarmRendererHandle(
            key = key,
            renderer = freshRenderer,
            bootstrapProjectClassPath = request.projectClassPath,
            selectiveCacheMaxEntries = selectiveCacheMaxEntries,
          )
        if (!freshHandle.retain()) {
          // `freshRenderer` reported `isDisposed == true` immediately after creation; release the initial refCount (1 -> 0) to close it.
          freshHandle.markEvicted()
          freshHandle.release()
          throw IllegalStateException("Bootstrapped Renderer was already disposed")
        }
        freshHandle.lockInitialRender()

        var dropCacheReference = false
        synchronized(warmStateLock) {
          if (closeGeneration == generationAtStart) {
            warmKey = key
            warmHandle = freshHandle
          } else {
            // `closeWarmRenderer()` was invoked while bootstrap was running; drop the cache reference so `freshHandle` closes
            // immediately when the current caller calls `freshHandle.release()`.
            freshHandle.markEvicted()
            dropCacheReference = true
          }
        }
        if (dropCacheReference) {
          freshHandle.release()
        }
        return AcquiredWarmRenderer(freshHandle, freshlyBootstrapped = true)
      } finally {
        bootstrapLock.unlock()
      }
    }

    private fun evictWarmHandleIfMatch(target: WarmRendererHandle) {
      var shouldRelease = false
      synchronized(warmStateLock) {
        if (warmHandle === target) {
          target.markEvicted()
          warmHandle = null
          warmKey = null
          shouldRelease = true
        }
      }
      if (shouldRelease) {
        target.release()
      }
    }

    /** Closes and clears the cached warm [Renderer] (if any) without disposing the global [IJFramework] application instance. */
    fun closeWarmRenderer() {
      val evicted: WarmRendererHandle?
      synchronized(warmStateLock) {
        closeGeneration++
        evicted = warmHandle
        evicted?.markEvicted()
        warmHandle = null
        warmKey = null
      }
      evicted?.release()
    }

    /**
     * Shuts down both the cached warm [Renderer] and the underlying headless [IJFramework].
     *
     * Must close the warm renderer first while [IJFramework] application services are still active.
     */
    fun disposeFramework() {
      closeWarmRenderer()
      Disposer.dispose(IJFramework)
    }
  }
}

internal data class CliArguments(
  val settingsFile: File,
  val animationOptions: AnimationRenderOptions? = null,
)

private const val ANIMATION_AT_MS_FLAG = "--animation-at-ms"

/**
 * Parses `compose-preview-renderer` CLI arguments.
 *
 * Supports `<path-to-rendering-settings-json>` and optional `--animation-at-ms <ms[,ms...]>` (or `--animation-at-ms=<ms[,ms...]>`),
 * normalizing explicit millisecond timestamps in ascending deduplicated order.
 */
internal fun parseCliArguments(args: Array<String>): CliArguments {
  var settingsPath: String? = null
  val rawAtMillisValues = mutableListOf<String>()
  var i = 0
  while (i < args.size) {
    val arg = args[i]
    when {
      arg == ANIMATION_AT_MS_FLAG -> {
        require(i + 1 < args.size) { "Missing value for $ANIMATION_AT_MS_FLAG (expected comma-separated ms, e.g. '0,150,300')." }
        rawAtMillisValues.add(args[i + 1])
        i += 2
      }
      arg.startsWith("$ANIMATION_AT_MS_FLAG=") -> {
        rawAtMillisValues.add(arg.substringAfter('='))
        i++
      }
      arg.startsWith("-") -> {
        throw IllegalArgumentException("Unknown option '$arg'. Run with --help for usage.")
      }
      else -> {
        require(settingsPath == null) { "Unexpected extra argument '$arg' (settings file already set to '$settingsPath')." }
        settingsPath = arg
        i++
      }
    }
  }
  val resolvedSettings = requireNotNull(settingsPath) { "Missing <path-to-rendering-settings-json> argument." }
  val animationOptions =
    if (rawAtMillisValues.isNotEmpty()) {
      val combinedTimestamps = normalizeExplicitAtMillis(rawAtMillisValues.flatMap { parseAnimationAtMillis(it) })
      AnimationRenderOptions(atMillis = combinedTimestamps)
    } else {
      null
    }
  return CliArguments(settingsFile = File(resolvedSettings), animationOptions = animationOptions)
}

fun main(args: Array<String>) {
  if (args.isEmpty() || args.contains("--help") || args.contains("-h")) {
    printUsage()
    return
  }
  var exitCode = 0
  try {
    renderPreview(parseCliArguments(args))
  } catch (t: Throwable) {
    System.err.println("Error: ${t.message ?: t.javaClass.simpleName}")
    exitCode = 1
  } finally {
    StandalonePreviewRenderer.disposeFramework()
  }
  exitProcess(exitCode)
}

private fun printUsage() {
  println("Usage: compose-preview-renderer [options] <path-to-rendering-settings-json>")
  println()
  println("Renders Compose previews as screenshots based on the provided JSON settings file.")
  println()
  println("Options:")
  println("  -h, --help                     Show this help message")
  println("  --animation-at-ms <ms[,ms...]> Capture animation frame PNGs at explicit timestamps (ms >= 0, sorted & deduplicated)")
  println()
  println("JSON Settings File Format:")
  println("  The JSON file must contain the following fields:")
  println("    layoutlibPath:    Path to layoutlib installation directory")
  println("    outputFolder:     Directory where screenshots will be saved")
  println("    metaDataFolder:   Directory where metadata is stored")
  println("    classPath:        List of classpath entries (project & dependencies)")
  println("    projectClassPath: List of project-only classpath entries")
  println("    namespace:        Application package name")
  println("    resourceApkPath:  Path to resource APK")
  println("    resultsFilePath:  Path to write the results JSON file")
  println("    screenshots:      List of screenshot configurations to render")
  println()
  println("  Each screenshot in the 'screenshots' list needs:")
  println("    methodFQN:        Fully qualified name of Composable function")
  println("    previewId:        Unique ID for the preview (used in filename)")
  println("    previewParams:    (Optional) Map of preview parameters")
  println()
  println("Example JSON:")
  println(
    """  {
    "layoutlibPath": "/path/to/layoutlib",
    "outputFolder": "/path/to/output",
    "metaDataFolder": "/path/to/metadata",
    "classPath": ["/path/to/classes", "/path/to/dependencies.jar"],
    "projectClassPath": ["/path/to/classes"],
    "namespace": "com.example.myapp",
    "resourceApkPath": "/path/to/app-debug.apk",
    "resultsFilePath": "/path/to/results.json",
    "screenshots": [
      {
        "methodFQN": "com.example.myapp.MainActivityKt.DefaultPreview",
        "previewId": "com.example.myapp.MainActivityKt.DefaultPreview_screenshot",
        "previewParams": { "showBackground": "true" }
      }
    ]
  }"""
  )
}

internal fun reportScreenshotError(
  methodFQN: String,
  previewId: String,
  error: ScreenshotError,
  err: PrintStream = System.err,
) {
  if (error.status == ValidationResult.VALIDATION_ERROR_STATUS) {
    val headerTarget =
      when {
        methodFQN.isEmpty() -> previewId
        previewId.isEmpty() || previewId == methodFQN -> methodFQN
        else -> "$methodFQN ($previewId)"
      }
    err.println("Validation error in $headerTarget:")
    if (error.problems.isNotEmpty()) {
      error.problems.forEach { problem ->
        err.println("  ${problem.html}")
        if (!problem.stackTrace.isNullOrEmpty()) {
          err.println(problem.stackTrace)
        }
      }
    } else if (error.message.isNotEmpty()) {
      err.println("  ${error.message}")
    }
    return
  }

  err.println("Error rendering $previewId: ${error.message}")
  if (error.stackTrace.isNotEmpty()) {
    err.println(error.stackTrace)
  }
  error.problems.forEach { problem ->
    err.println("  Problem: ${problem.html}")
    if (problem.stackTrace != null) {
      err.println(problem.stackTrace)
    }
  }
}

private fun renderPreview(cliArgs: CliArguments) {
  val previewRendering = cliArgs.settingsFile.reader().use { readPreviewRenderingJson(it) }
  val renderer =
    StandalonePreviewRenderer(
      fontsPath = previewRendering.fontsPath,
      resourceApkPath = previewRendering.resourceApkPath,
      namespace = previewRendering.namespace,
      classPath = previewRendering.classPath,
      projectClassPath = previewRendering.projectClassPath,
      layoutlibPath = previewRendering.layoutlibPath,
      resourceDirs = previewRendering.resourceDirs,
      rClassJars = previewRendering.rClassJars,
    )

  val outputFolder = File(previewRendering.outputFolder)
  val resultsFile = File(previewRendering.resultsFilePath)
  resultsFile.parentFile?.mkdirs()

  if (cliArgs.animationOptions != null) {
    val animationResult =
      renderer.renderAnimations(
        previewRendering.screenshots,
        previewRendering.outputFolder,
        cliArgs.animationOptions,
        reuseEnvironment = false,
      )
    val summaryResult =
      PreviewRenderingResult(
        globalError = animationResult.globalError,
        screenshotResults =
          animationResult.animationResults.map { res ->
            PreviewScreenshotResult(
              previewId = res.previewId,
              methodFQN = res.methodFQN,
              imagePath = res.framePaths.firstOrNull().orEmpty(),
              error = res.error,
              displayName = res.displayName,
            )
          },
      )
    resultsFile.writer().use { writePreviewRenderingResult(it, summaryResult) }

    var hasErrors = false
    if (animationResult.globalError != null) {
      System.err.println("Global error: ${animationResult.globalError}")
      hasErrors = true
    }
    animationResult.animationResults.forEach { result ->
      val error = result.error
      if (error != null) {
        reportScreenshotError(result.methodFQN, result.previewId, error)
        hasErrors = true
      } else {
        if (result.manifestPath.isNotEmpty()) {
          println(File(outputFolder, result.manifestPath).absolutePath)
        }
        result.framePaths.forEach { relFramePath -> println(File(outputFolder, relFramePath).absolutePath) }
      }
    }
    if (hasErrors) {
      throw RuntimeException("Rendering failed with errors")
    }
    return
  }

  val previewRenderingResult = renderer.render(previewRendering.screenshots, previewRendering.outputFolder, reuseEnvironment = false)
  resultsFile.writer().use { writePreviewRenderingResult(it, previewRenderingResult) }

  var hasErrors = false
  if (previewRenderingResult.globalError != null) {
    System.err.println("Global error: ${previewRenderingResult.globalError}")
    hasErrors = true
  }

  previewRenderingResult.screenshotResults.forEach { result ->
    val error = result.error
    if (error != null) {
      reportScreenshotError(result.methodFQN, result.previewId, error)
      hasErrors = true
    } else {
      val absolutePath = File(outputFolder, result.imagePath).absolutePath
      println(absolutePath)
    }
  }

  if (hasErrors) {
    throw RuntimeException("Rendering failed with errors")
  }
}
