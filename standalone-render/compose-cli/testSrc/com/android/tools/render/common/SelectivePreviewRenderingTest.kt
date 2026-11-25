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

package com.android.tools.render.common

import com.android.tools.render.RenderConfiguration
import com.android.tools.render.common.TestClass.ParameterAnnotation
import com.android.tools.render.compose.ComposeScreenshot
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Tests of the selective rendering of warm batches (see [SelectivePreviewCache]) with a fake renderer and real class files. */
class SelectivePreviewRenderingTest {
  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var resApk: File
  private lateinit var depJar: File
  private lateinit var classesDir: File
  private val createdRenderers = CopyOnWriteArrayList<FakeRenderer>()

  /** The project classes whose code runs when each preview renders, by preview ID, as the project classloader would record them. */
  private val executedClasses = mutableMapOf<String, Set<String>>()
  /** Previews whose render fails. */
  private val failingPreviews = mutableSetOf<String>()
  /**
   * Classes whose state the first preview that uses them in a project classloader computes, with the classes that compute it, like a cache
   * filled by a method: the next previews in the same classloader do not run those.
   */
  private val lazyState = mutableMapOf<String, Set<String>>()
  /** Called while rendering each preview, with its ID. */
  private var onRender: (String) -> Unit = {}
  /** Project classes whose code runs on other threads after each preview rendered, by preview ID, like the code of a coroutine. */
  private val lateClasses = mutableMapOf<String, Set<String>>()
  /** Previews after whose render the project classes whose code ran cannot be read. */
  private val unknownExecutedClasses = mutableSetOf<String>()

  @Before
  fun setUp() {
    StandalonePreviewRenderer.closeWarmRenderer()
    resApk = tempFolder.newFile("res.apk").apply { writeText("apk") }
    depJar = tempFolder.newFile("design-system.jar").apply { writeText("v1") }
    classesDir = tempFolder.newFolder("classes")
  }

  @After
  fun tearDown() {
    StandalonePreviewRenderer.closeWarmRenderer()
  }

  /** A renderer that writes an image (and a component tree, if requested) naming the preview and the render that wrote it. */
  private inner class FakeRenderer : ManagedRenderer {
    val refreshCalls = AtomicInteger()
    val renewCalls = AtomicInteger()
    val rendered = CopyOnWriteArrayList<String>()
    /** Whether the render thread is blocked by a render that timed out, after which renders fail without running. */
    var renderThreadBlocked = false
    /** The reason why the render thread did not recover from timed-out work, which the renderer reports until a new request starts. */
    var poisonedReason: String? = null
    private var lastRendered: String? = null
    private var tracked: Set<String>? = null
    /** The classes of [lateClasses] the last render records after it returns. */
    private var pendingLateClasses: Set<String> = emptySet()
    private val renderCount = AtomicInteger()
    /** The classes of [lazyState] whose state the current project classloader computed. */
    private val initializedState = mutableSetOf<String>()

    override val isDisposed = false

    override val recordsExecutedProjectClasses = true

    override fun refreshClassPath(newClassPath: List<String>, newProjectClassPath: List<String>) {
      refreshCalls.incrementAndGet()
      initializedState.clear()
    }

    override fun renewProjectClassLoader(newClassPath: List<String>, newProjectClassPath: List<String>) {
      renewCalls.incrementAndGet()
      initializedState.clear()
    }

    override val renderThreadMayBeBlocked: Boolean
      get() = renderThreadBlocked

    override val renderThreadPoisonedReason: String?
      get() = poisonedReason

    override fun render(
      screenshot: PreviewScreenshot,
      outputFolderPath: String,
      configuration: RenderConfiguration,
    ): List<PreviewScreenshotResult> {
      if (renderThreadBlocked) {
        return listOf(
          PreviewScreenshotResult(screenshot.previewId, screenshot.methodFQN, "", ScreenshotError(IllegalStateException("Blocked")))
        )
      }
      rendered.add(screenshot.previewId)
      lastRendered = screenshot.previewId
      onRender(screenshot.previewId)
      val executed = executedClasses[screenshot.previewId].orEmpty()
      tracked = executed + executed.flatMap { lazyState[it]?.takeIf { _ -> initializedState.add(it) }.orEmpty() }
      pendingLateClasses = lateClasses[screenshot.previewId].orEmpty()
      val imagePath = "pkg/${screenshot.previewId}_0.png"
      File(outputFolderPath, imagePath).apply {
        parentFile.mkdirs()
        writeText("${screenshot.previewId} render ${renderCount.incrementAndGet()}")
      }
      val treePath =
        if (configuration.includeComponentTree) {
          "pkg/${screenshot.previewId}_0.json".also { File(outputFolderPath, it).writeText("{\"previewId\": \"${screenshot.previewId}\"}") }
        } else {
          null
        }
      val error = if (screenshot.previewId in failingPreviews) ScreenshotError(IllegalStateException("Render failed")) else null
      return listOf(PreviewScreenshotResult(screenshot.previewId, screenshot.methodFQN, imagePath, error, componentTreePath = treePath))
    }

    override fun clearExecutedProjectClasses() {
      tracked = null
    }

    override fun executedProjectClasses(): Set<String>? =
      if (lastRendered in unknownExecutedClasses) {
        null
      } else {
        tracked.orEmpty().also {
          tracked = it + pendingLateClasses
          pendingLateClasses = emptySet()
        }
      }

    override fun close() {}
  }

  private fun newRenderer(
    projectClassPath: List<String> = listOf(classesDir.absolutePath),
    selectiveCacheMaxEntries: Int = SelectivePreviewCache.DEFAULT_MAX_ENTRIES,
    libraries: List<String> = listOf(depJar.absolutePath),
    resourceDirs: List<String> = emptyList(),
  ) =
    StandalonePreviewRenderer(
      fontsPath = null,
      resourceApkPath = resApk.absolutePath,
      namespace = "com.example",
      classPath = projectClassPath + libraries,
      projectClassPath = projectClassPath,
      layoutlibPath = "/opt/layoutlib",
      resourceDirs = resourceDirs,
      rClassJars = emptyList(),
      rendererFactory = { FakeRenderer().also { createdRenderers.add(it) } },
      selectiveCacheMaxEntries = selectiveCacheMaxEntries,
    )

  private fun renderer() = createdRenderers.last()

  private fun render(
    screenshots: List<ComposeScreenshot>,
    outDir: File = tempFolder.root.resolve("out"),
    configuration: RenderConfiguration = RenderConfiguration(),
    projectClassPath: List<String> = listOf(classesDir.absolutePath),
    selectiveCacheMaxEntries: Int = SelectivePreviewCache.DEFAULT_MAX_ENTRIES,
    libraries: List<String> = listOf(depJar.absolutePath),
    resourceDirs: List<String> = emptyList(),
  ): PreviewRenderingResult {
    createdRenderers.lastOrNull()?.rendered?.clear()
    return newRenderer(projectClassPath, selectiveCacheMaxEntries, libraries, resourceDirs)
      .render(screenshots, outDir.absolutePath, configuration)
      .also {
        assertThat(it.globalError).isNull()
      }
  }

  private fun preview(method: String, file: String = "MultiPreviewsKt") =
    ComposeScreenshot("com.example.$file.$method", emptyList(), emptyMap(), method)

  /**
   * MultiPreviews.kt:
   * ```
   * @Preview @Composable fun ScreenAPreview() = ScreenA()
   * @Preview @Composable fun ScreenBPreview() = ScreenB()
   * ```
   */
  private fun writeMultiPreviews(screenARevision: String = "1", screenBRevision: String = "1", root: File = classesDir) {
    writeClasses(
      root,
      TestClass("com/example/MultiPreviewsKt")
        .method("ScreenAPreview") { callStatic("com/example/ScreenAKt", "ScreenA") }
        .method("ScreenBPreview") { callStatic("com/example/ScreenBKt", "ScreenB") },
      TestClass("com/example/ScreenAKt").apply { revision = screenARevision }.method("ScreenA"),
      TestClass("com/example/ScreenBKt").apply { revision = screenBRevision }.method("ScreenB"),
    )
    executedClasses["ScreenAPreview"] = setOf("com/example/MultiPreviewsKt", "com/example/ScreenAKt")
    executedClasses["ScreenBPreview"] = setOf("com/example/MultiPreviewsKt", "com/example/ScreenBKt")
  }

  private val screenA = preview("ScreenAPreview")
  private val screenB = preview("ScreenBPreview")

  @Test
  fun reusesThePreviewsWhoseClassesDidNotChange() {
    writeMultiPreviews()
    val outDir = tempFolder.newFolder("out_multi")
    assertThat(render(listOf(screenA, screenB), outDir).selectiveCacheHits).isEqualTo(0)
    assertThat(renderer().rendered).containsExactly("ScreenAPreview", "ScreenBPreview")
    val imageA = File(outDir, "pkg/ScreenAPreview_0.png").readText()

    // Editing ScreenB.kt renders ScreenBPreview again and reuses ScreenAPreview.
    writeMultiPreviews(screenBRevision = "2")
    val result = render(listOf(screenA, screenB), outDir)
    assertThat(result.selectiveCacheHits).isEqualTo(1)
    assertThat(renderer().rendered).containsExactly("ScreenBPreview")
    assertThat(result.screenshotResults.map { it.previewId }).containsExactly("ScreenAPreview", "ScreenBPreview")
    assertThat(File(outDir, "pkg/ScreenAPreview_0.png").readText()).isEqualTo(imageA)

    // Editing ScreenA.kt renders ScreenAPreview only.
    writeMultiPreviews(screenARevision = "2", screenBRevision = "2")
    assertThat(render(listOf(screenA, screenB), outDir).selectiveCacheHits).isEqualTo(1)
    assertThat(renderer().rendered).containsExactly("ScreenAPreview")
  }

  @Test
  fun reusesCachedPreviewsBeforeCachingTheRendersThatWouldEvictThem() {
    // ScreenC.kt: @Preview @Composable fun ScreenCPreview() {}
    writeMultiPreviews()
    writeClasses(classesDir, TestClass("com/example/ScreenCKt").method("ScreenCPreview"))
    executedClasses["ScreenCPreview"] = setOf("com/example/ScreenCKt")
    val screenC = preview("ScreenCPreview", file = "ScreenCKt")
    render(listOf(screenA, screenB), selectiveCacheMaxEntries = 2)

    // Caching the render of ScreenCPreview evicts one of the 2 cached renders, after they were reused.
    val result = render(listOf(screenC, screenA, screenB), selectiveCacheMaxEntries = 2)

    assertThat(result.selectiveCacheHits).isEqualTo(2)
    assertThat(renderer().rendered).containsExactly("ScreenCPreview")
  }

  @Test
  fun batchThatOnlyReusesPreviewsDoesNotRefreshTheClassLoaderNorRender() {
    writeMultiPreviews()
    render(listOf(screenA, screenB))
    // The fresh classloader of the bootstrap renders ScreenAPreview, and a renewed one ScreenBPreview.
    assertThat(renderer().refreshCalls.get()).isEqualTo(0)
    assertThat(renderer().renewCalls.get()).isEqualTo(1)

    val result = render(listOf(screenA, screenB))

    assertThat(result.selectiveCacheHits).isEqualTo(2)
    assertThat(renderer().rendered).isEmpty()
    assertThat(renderer().refreshCalls.get()).isEqualTo(0)
    assertThat(renderer().renewCalls.get()).isEqualTo(1)

    // The next batch that renders a preview refreshes the classloader first.
    writeMultiPreviews(screenARevision = "2")
    render(listOf(screenA, screenB))
    assertThat(renderer().rendered).containsExactly("ScreenAPreview")
    assertThat(renderer().refreshCalls.get()).isEqualTo(1)
    assertThat(renderer().renewCalls.get()).isEqualTo(1)
  }

  @Test
  fun rendersEachPreviewInAFreshClassLoaderSoItRecordsTheStateItReads() {
    // Cache.kt: object ThemeCache { fun palette() = cached ?: primary().also { cached = it } }, where primary() is in Colors.kt.
    // Both previews read the palette, but only the first one that does so in a classloader runs primary().
    writeMultiPreviews()
    fun writeColors(revision: String) =
      writeClasses(
        classesDir,
        TestClass("com/example/ThemeCache").method("palette", static = false) { callStatic("com/example/ColorsKt", "primary") },
        TestClass("com/example/ColorsKt").also { it.revision = revision }.method("primary"),
      )
    writeColors("1")
    lazyState["com/example/ThemeCache"] = setOf("com/example/ColorsKt")
    executedClasses["ScreenAPreview"] = executedClasses.getValue("ScreenAPreview") + "com/example/ThemeCache"
    executedClasses["ScreenBPreview"] = executedClasses.getValue("ScreenBPreview") + "com/example/ThemeCache"
    render(listOf(screenA, screenB))

    writeColors("2")

    assertThat(render(listOf(screenA, screenB)).selectiveCacheHits).isEqualTo(0)
    assertThat(renderer().rendered).containsExactly("ScreenAPreview", "ScreenBPreview")
  }

  @Test
  fun previewsOfLargeBatchesShareClassLoadersAndDependOnEachOtherUntilRenderedAgain() {
    // Gallery.kt: @Preview fun Preview1() = Screen1() ... @Preview fun Preview6() = Screen6()
    fun writeGallery(screen1Revision: String) {
      writeClasses(
        classesDir,
        TestClass("com/example/GalleryKt").apply {
          (1..6).forEach { method("Preview$it") { callStatic("com/example/Screen${it}Kt", "Screen") } }
        },
        *(1..6)
          .map { TestClass("com/example/Screen${it}Kt").apply { if (it == 1) revision = screen1Revision }.method("Screen") }
          .toTypedArray(),
      )
    }
    writeGallery(screen1Revision = "1")
    val previews = (1..6).map { preview("Preview$it", file = "GalleryKt") }
    (1..6).forEach { executedClasses["Preview$it"] = setOf("com/example/GalleryKt", "com/example/Screen${it}Kt") }

    // Rendering 6 previews, the first 4 share a classloader, and the last 2 another one.
    render(previews)
    assertThat(renderer().renewCalls.get()).isEqualTo(1)

    // Preview2 to Preview4 rendered after Preview1 in its classloader, so they may depend on the state Screen1 left.
    writeGallery(screen1Revision = "2")
    assertThat(render(previews).selectiveCacheHits).isEqualTo(2)
    assertThat(renderer().rendered).containsExactly("Preview1", "Preview2", "Preview3", "Preview4")

    // Rendered again in their own classloaders, they no longer do.
    writeGallery(screen1Revision = "3")
    assertThat(render(previews).selectiveCacheHits).isEqualTo(5)
    assertThat(renderer().rendered).containsExactly("Preview1")
  }

  /**
   * Gallery.kt: `@Preview fun Preview1() = Screen1()` ... `@Preview fun Preview6() = Screen6()`, where Screen1() also starts a coroutine
   * whose code is in Sync.kt.
   */
  private fun writeGalleryWithSync(syncRevision: String) {
    writeClasses(
      classesDir,
      TestClass("com/example/GalleryKt").apply {
        (1..6).forEach { method("Preview$it") { callStatic("com/example/Screen${it}Kt", "Screen") } }
      },
      *(1..6).map { TestClass("com/example/Screen${it}Kt").method("Screen") }.toTypedArray(),
      TestClass("com/example/SyncKt").apply { revision = syncRevision }.method("sync"),
    )
    (1..6).forEach { executedClasses["Preview$it"] = setOf("com/example/GalleryKt", "com/example/Screen${it}Kt") }
    lateClasses["Preview1"] = setOf("com/example/SyncKt")
  }

  @Test
  fun previewsDependOnTheCodeThatEarlierPreviewsOfTheirClassLoaderRanOnOtherThreads() {
    writeGalleryWithSync(syncRevision = "1")
    val previews = (1..6).map { preview("Preview$it", file = "GalleryKt") }
    render(previews)

    // Preview2 to Preview4 rendered after the code of Sync.kt ran in their classloader.
    writeGalleryWithSync(syncRevision = "2")
    assertThat(render(previews).selectiveCacheHits).isEqualTo(3)
    assertThat(renderer().rendered).containsExactly("Preview2", "Preview3", "Preview4")
  }

  @Test
  fun doesNotCacheRendersWhoseExecutedClassesAreUnknownNorTheLaterRendersOfTheirClassLoader() {
    // Gallery.kt: @Preview fun Preview1() = Screen1() ... @Preview fun Preview6() = Screen6()
    writeClasses(
      classesDir,
      TestClass("com/example/GalleryKt").apply {
        (1..6).forEach { method("Preview$it") { callStatic("com/example/Screen${it}Kt", "Screen") } }
      },
      *(1..6).map { TestClass("com/example/Screen${it}Kt").method("Screen") }.toTypedArray(),
    )
    val previews = (1..6).map { preview("Preview$it", file = "GalleryKt") }
    (1..6).forEach { executedClasses["Preview$it"] = setOf("com/example/GalleryKt", "com/example/Screen${it}Kt") }
    unknownExecutedClasses.add("Preview2")

    render(previews)

    // Preview3 and Preview4 rendered after Preview2 in its classloader, so they may depend on state left by classes that are unknown.
    assertThat(render(previews).selectiveCacheHits).isEqualTo(3)
    assertThat(renderer().rendered).containsExactly("Preview2", "Preview3", "Preview4")
  }

  @Test
  fun batchesThatOnlyCopyRendersDoNotReportTheRenderThreadOfAnEarlierRequestAsPoisoned() {
    writeMultiPreviews()
    onRender = { renderer().poisonedReason = "The render thread is still blocked by an earlier preview" }
    assertThat(render(listOf(screenA)).renderThreadPoisonedReason).isEqualTo("The render thread is still blocked by an earlier preview")

    val copied = render(listOf(screenA))

    assertThat(copied.selectiveCacheHits).isEqualTo(1)
    assertThat(copied.renderThreadPoisonedReason).isNull()
  }

  @Test
  fun doesNotRenewTheClassLoaderOnceTheRenderThreadIsBlocked() {
    writeGalleryWithSync(syncRevision = "1")
    val previews = (1..6).map { preview("Preview$it", file = "GalleryKt") }
    onRender = { previewId -> if (previewId == "Preview2") renderer().renderThreadBlocked = true }

    val result = render(previews)

    assertThat(renderer().rendered).containsExactly("Preview1", "Preview2")
    assertThat(result.screenshotResults.filter { it.error != null }.map { it.previewId })
      .containsExactly("Preview3", "Preview4", "Preview5", "Preview6")
    assertThat(renderer().renewCalls.get()).isEqualTo(0)
  }

  @Test
  fun doesNotCacheRendersOfClassFilesModifiedDuringTheBatch() {
    writeMultiPreviews()
    // A build rewrites the class of ScreenA.kt while the preview renders: the image may be of the older class.
    onRender = { previewId ->
      if (previewId == "ScreenAPreview") {
        TestClass("com/example/ScreenAKt")
          .apply { revision = "rebuilt" }
          .method("ScreenA")
          .writeTo(classesDir)
          .apply {
            // Later than the start of the batch, whatever the precision of the clock of the file system.
            setLastModified(System.currentTimeMillis() + 2_000)
          }
      }
    }
    render(listOf(screenA, screenB))
    onRender = {}

    assertThat(render(listOf(screenA, screenB)).selectiveCacheHits).isEqualTo(1)
    assertThat(renderer().rendered).containsExactly("ScreenAPreview")
  }

  @Test
  fun copiesReusedFilesIntoTheOutputFolderOfTheBatch() {
    writeMultiPreviews()
    val firstOutDir = tempFolder.newFolder("out_first")
    render(listOf(screenA), firstOutDir, RenderConfiguration(includeComponentTree = true))

    val secondOutDir = tempFolder.newFolder("out_second")
    val result = render(listOf(screenA), secondOutDir, RenderConfiguration(includeComponentTree = true))

    assertThat(result.selectiveCacheHits).isEqualTo(1)
    assertThat(File(secondOutDir, "pkg/ScreenAPreview_0.png").readText())
      .isEqualTo(File(firstOutDir, "pkg/ScreenAPreview_0.png").readText())
    assertThat(File(secondOutDir, "pkg/ScreenAPreview_0.json").exists()).isTrue()
  }

  @Test
  fun rendersAgainWithAnotherConfiguration() {
    writeMultiPreviews()
    render(listOf(screenA))

    assertThat(render(listOf(screenA), configuration = RenderConfiguration(includeComponentTree = true)).selectiveCacheHits).isEqualTo(0)
    assertThat(renderer().rendered).containsExactly("ScreenAPreview")
  }

  @Test
  fun doesNotCacheFailedRenders() {
    writeMultiPreviews()
    failingPreviews.add("ScreenAPreview")
    render(listOf(screenA))

    assertThat(render(listOf(screenA)).selectiveCacheHits).isEqualTo(0)
    assertThat(renderer().rendered).containsExactly("ScreenAPreview")
  }

  @Test
  fun doesNotCacheRendersWhoseRecordedClassesMissThePreviewClass() {
    writeMultiPreviews()
    executedClasses["ScreenAPreview"] = setOf("com/example/ScreenAKt")
    render(listOf(screenA))

    assertThat(render(listOf(screenA)).selectiveCacheHits).isEqualTo(0)
  }

  @Test
  fun rendersAgainWhenAClassInitializedByAnotherPreviewChanges() {
    // Theme.kt: val primary = computePrimary(), initialized by the first preview that reads it; both previews read it.
    writeMultiPreviews()
    fun writeTheme(helperRevision: String) =
      writeClasses(
        classesDir,
        TestClass("com/example/ThemeKt").clinit { callStatic("com/example/HelperKt", "computePrimary") },
        TestClass("com/example/HelperKt").apply { revision = helperRevision }.method("computePrimary"),
      )
    writeTheme(helperRevision = "1")
    executedClasses["ScreenAPreview"] = executedClasses.getValue("ScreenAPreview") + "com/example/ThemeKt" + "com/example/HelperKt"
    // ScreenBPreview renders second in the same classloader, so its recorded classes miss the static initializer of ThemeKt.
    executedClasses["ScreenBPreview"] = executedClasses.getValue("ScreenBPreview") + "com/example/ThemeKt"
    render(listOf(screenA, screenB))

    writeTheme(helperRevision = "2")

    assertThat(render(listOf(screenA, screenB)).selectiveCacheHits).isEqualTo(0)
    assertThat(renderer().rendered).containsExactly("ScreenAPreview", "ScreenBPreview")
  }

  @Test
  fun rendersAgainWhenAnAnnotationOfThePreviewChanges() {
    // Previews.kt: @ThemePreviews @Composable fun UserPreview(@PreviewParameter(UserProvider::class) user: User)
    fun writePreviews(themeRevision: String, providerRevision: String) =
      writeClasses(
        classesDir,
        TestClass("com/example/PreviewsKt")
          .method(
            "UserPreview",
            "(Ljava/lang/Object;)V",
            annotations = listOf("com/example/ThemePreviews"),
            parameterAnnotations =
              listOf(ParameterAnnotation("androidx/compose/ui/tooling/preview/PreviewParameter", "com/example/UserProvider")),
          ),
        TestClass("com/example/ThemePreviews").apply { revision = themeRevision },
        TestClass("com/example/UserProvider").apply { revision = providerRevision },
      )
    val userPreview = preview("UserPreview", file = "PreviewsKt")
    executedClasses["UserPreview"] = setOf("com/example/PreviewsKt")
    writePreviews(themeRevision = "1", providerRevision = "1")
    render(listOf(userPreview))
    assertThat(render(listOf(userPreview)).selectiveCacheHits).isEqualTo(1)

    writePreviews(themeRevision = "2", providerRevision = "1")
    assertThat(render(listOf(userPreview)).selectiveCacheHits).isEqualTo(0)

    writePreviews(themeRevision = "2", providerRevision = "2")
    assertThat(render(listOf(userPreview)).selectiveCacheHits).isEqualTo(0)
  }

  @Test
  fun rendersAgainWhenAnInlinedFunctionChanges() {
    // ScreenA.kt inlines `inline fun spacing()` of Tokens.kt.
    writeMultiPreviews()
    fun writeTokens(revision: String) {
      writeClasses(
        classesDir,
        TestClass("com/example/ScreenAKt").apply {
          sourceDebug =
            "SMAP\nScreenA.kt\nKotlin\n*S Kotlin\n*F\n+ 1 ScreenA.kt\ncom/example/ScreenAKt\n+ 2 Tokens.kt\ncom/example/TokensKt\n*L\n*E\n"
        },
        TestClass("com/example/TokensKt").also { it.revision = revision }.method("spacing"),
      )
    }
    writeTokens("1")
    render(listOf(screenA))

    writeTokens("2")

    assertThat(render(listOf(screenA)).selectiveCacheHits).isEqualTo(0)
  }

  @Test
  fun rendersAgainWhenACallerOfAChangedConstantIsRecompiled() {
    // Tokens.kt: const val CORNER = 8, inlined in ScreenA.kt, whose class the incremental compilation recompiles when CORNER changes.
    writeMultiPreviews()
    writeClasses(classesDir, TestClass("com/example/ScreenAKt").method("ScreenA") { ldc(8) })
    render(listOf(screenA, screenB))

    writeClasses(classesDir, TestClass("com/example/ScreenAKt").method("ScreenA") { ldc(12) })

    assertThat(render(listOf(screenA, screenB)).selectiveCacheHits).isEqualTo(1)
    assertThat(renderer().rendered).containsExactly("ScreenAPreview")
  }

  @Test
  fun overlayClassesShadowTheBuiltClasses() {
    writeMultiPreviews()
    render(listOf(screenA, screenB))

    // A fast compilation writes the edited ScreenB.kt classes into a new overlay directory placed before the build outputs.
    val overlay = tempFolder.newFolder("overlay")
    writeClasses(overlay, TestClass("com/example/ScreenBKt").apply { revision = "edited" }.method("ScreenB"))
    val projectClassPath = listOf(overlay.absolutePath, classesDir.absolutePath)

    assertThat(render(listOf(screenA, screenB), projectClassPath = projectClassPath).selectiveCacheHits).isEqualTo(1)
    assertThat(renderer().rendered).containsExactly("ScreenBPreview")

    // The next fast compilation uses another overlay directory: the overlay path is not part of the cache key.
    val nextOverlay = tempFolder.newFolder("overlay2")
    writeClasses(nextOverlay, TestClass("com/example/ScreenBKt").apply { revision = "edited" }.method("ScreenB"))
    assertThat(
        render(listOf(screenA, screenB), projectClassPath = listOf(nextOverlay.absolutePath, classesDir.absolutePath)).selectiveCacheHits
      )
      .isEqualTo(2)
  }

  @Test
  fun rendersAgainWhenResourcesOrLibrariesChange() {
    writeMultiPreviews()
    render(listOf(screenA))
    assertThat(render(listOf(screenA)).selectiveCacheHits).isEqualTo(1)

    // Resources are not in any class: rebuilding res.apk bootstraps a new renderer with an empty cache.
    resApk.setLastModified(resApk.lastModified() + 10_000)
    assertThat(render(listOf(screenA)).selectiveCacheHits).isEqualTo(0)
    assertThat(createdRenderers).hasSize(2)

    // Neither are the classes of other modules, which are libraries of the project: rebuilding their JAR does the same.
    depJar.writeText("v2")
    depJar.setLastModified(depJar.lastModified() + 10_000)
    assertThat(render(listOf(screenA)).selectiveCacheHits).isEqualTo(0)
    assertThat(createdRenderers).hasSize(3)
  }

  @Test
  fun rendersAgainWhenAFileOfAResourceOrLibraryDirectoryChanges() {
    writeMultiPreviews()
    val resDir = tempFolder.newFolder("res")
    val strings =
      File(resDir, "values/strings.xml").apply {
        parentFile.mkdirs()
        writeText("<resources/>")
      }
    val libraryDir = tempFolder.newFolder("design-system-classes")
    val token =
      File(libraryDir, "com/example/design/TokenKt.class").apply {
        parentFile.mkdirs()
        writeText("v1")
      }
    val libraries = listOf(depJar.absolutePath, libraryDir.absolutePath)
    fun renderScreenA() = render(listOf(screenA), libraries = libraries, resourceDirs = listOf(resDir.absolutePath))
    renderScreenA()
    assertThat(renderScreenA().selectiveCacheHits).isEqualTo(1)

    // The timestamps of directories are read for every batch, however soon it follows the previous one.
    strings.setLastModified(strings.lastModified() + 2_000)
    assertThat(renderScreenA().selectiveCacheHits).isEqualTo(0)
    assertThat(createdRenderers).hasSize(2)

    token.setLastModified(token.lastModified() + 2_000)
    assertThat(renderScreenA().selectiveCacheHits).isEqualTo(0)
    assertThat(createdRenderers).hasSize(3)
  }

  @Test
  fun closingTheWarmRendererDropsTheCache() {
    writeMultiPreviews()
    render(listOf(screenA, screenB))
    val cache = StandalonePreviewRenderer.warmSelectiveCacheForTest!!
    assertThat(cache.size).isEqualTo(2)

    StandalonePreviewRenderer.closeWarmRenderer()

    assertThat(cache.size).isEqualTo(0)
    assertThat(StandalonePreviewRenderer.warmSelectiveCacheForTest).isNull()
  }

  @Test
  fun doesNotCacheOneShotRenders() {
    writeMultiPreviews()
    val result = newRenderer().render(listOf(screenA), tempFolder.newFolder("out_one_shot").absolutePath, reuseEnvironment = false)

    assertThat(result.selectiveCacheHits).isEqualTo(0)
    assertThat(StandalonePreviewRenderer.warmSelectiveCacheForTest).isNull()
  }

  @Test
  fun previewsThatOnlyDependedOnChangedClassesOfEarlierPreviewsRenderAloneAndNoLongerDependOnThem() {
    // Gallery.kt: @Preview fun Preview1() = Screen1() ... @Preview fun Preview10() = Screen10()
    val revisions = (1..10).associateWith { "1" }.toMutableMap()
    fun writeGallery() {
      writeClasses(
        classesDir,
        TestClass("com/example/GalleryKt").apply {
          (1..10).forEach { method("Preview$it") { callStatic("com/example/Screen${it}Kt", "Screen") } }
        },
        *(1..10).map { TestClass("com/example/Screen${it}Kt").apply { revision = revisions.getValue(it) }.method("Screen") }.toTypedArray(),
      )
    }
    fun edit(vararg screens: Int) {
      screens.forEach { revisions[it] = revisions.getValue(it) + "'" }
      writeGallery()
    }
    writeGallery()
    val previews = (1..10).map { preview("Preview$it", file = "GalleryKt") }
    (1..10).forEach { executedClasses["Preview$it"] = setOf("com/example/GalleryKt", "com/example/Screen${it}Kt") }
    // Preview1 to Preview4 share a classloader, Preview5 to Preview8 another one, and Preview9 and Preview10 a third one.
    render(previews)

    // The previews whose own classes changed share classloaders by groups of 4: Preview1, Preview3, Preview5 and Preview9, then Preview10.
    // The others only depended on Screen1, Screen3 or Screen5 through the previews they followed, so each one renders alone.
    edit(1, 3, 5, 9, 10)
    val renewsBefore = renderer().renewCalls.get()
    assertThat(render(previews).selectiveCacheHits).isEqualTo(0)
    assertThat(renderer().renewCalls.get() - renewsBefore).isEqualTo(6)

    // Since then, they only depend on their own classes; isolated renders do not force <= 4 changed previews to share a classloader.
    edit(1, 10)
    assertThat(render(previews).selectiveCacheHits).isEqualTo(5)
    assertThat(renderer().rendered).containsExactly("Preview1", "Preview10", "Preview3", "Preview5", "Preview9")

    // Preview10, Preview3, Preview5 and Preview9 rendered alone too.
    edit(1)
    assertThat(render(previews).selectiveCacheHits).isEqualTo(9)
    assertThat(renderer().rendered).containsExactly("Preview1")
  }
}
