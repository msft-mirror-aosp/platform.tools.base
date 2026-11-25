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
import com.android.tools.render.compose.ComposeScreenshot
import com.android.tools.render.drawable.DrawableScreenshot
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SelectivePreviewCacheTest {
  @get:Rule val tempFolder = TemporaryFolder()

  private val classesDir by lazy { tempFolder.newFolder("classes") }
  private val projectClassPath by lazy { listOf(classesDir.absolutePath) }
  private val configuration = RenderConfiguration()

  /** The key of `com.example.HomeKt.HomePreview`, or of the preview [previewId] of it. */
  private fun SelectivePreviewCache.homeKey(previewId: String = "home"): SelectivePreviewCache.Key =
    keyOf(ComposeScreenshot("com.example.HomeKt.HomePreview", emptyList(), emptyMap(), previewId), configuration)!!

  /** Writes the image of [previewId] into [outputFolder] and returns its successful result. */
  private fun renderHome(
    outputFolder: File,
    previewId: String = "home",
    image: ByteArray = byteArrayOf(1, 2, 3),
  ): List<PreviewScreenshotResult> {
    File(outputFolder, "$previewId.png").writeBytes(image)
    return listOf(PreviewScreenshotResult(previewId, "com.example.HomeKt.HomePreview", "$previewId.png", error = null))
  }

  private fun writeHomeClasses(colorsRevision: String = "1") {
    // Home.kt:    @Preview @Composable fun HomePreview() = Text(color = primary())
    // Colors.kt:  fun primary() = ...
    writeClasses(
      classesDir,
      TestClass("com/example/HomeKt").method("HomePreview") { callStatic("com/example/ColorsKt", "primary") },
      TestClass("com/example/ColorsKt").apply { revision = colorsRevision }.method("primary"),
    )
  }

  private val homeClasses = setOf("com/example/HomeKt", "com/example/ColorsKt")

  /** The results of the cached render of [key] copied into [outputFolder], or `null` if it cannot be reused. */
  private fun SelectivePreviewCache.Batch.reusedResults(
    key: SelectivePreviewCache.Key,
    outputFolder: String,
  ): List<PreviewScreenshotResult>? = (reuse(key, outputFolder) as? SelectivePreviewCache.Reuse.Hit)?.results

  @Test
  fun reusesARenderUntilAClassItDependsOnChanges() {
    writeHomeClasses()
    val cache = SelectivePreviewCache()
    val key = cache.homeKey()
    val firstOutput = tempFolder.newFolder("first")
    val results = renderHome(firstOutput)
    cache.startBatch(projectClassPath).use { batch -> batch.store(key, results, firstOutput.path, homeClasses) }
    assertThat(cache.size).isEqualTo(1)

    // An unchanged render is copied into the output folder of the next batch.
    val secondOutput = tempFolder.newFolder("second")
    cache.startBatch(projectClassPath).use { batch -> assertThat(batch.reusedResults(key, secondOutput.path)).isEqualTo(results) }
    assertThat(File(secondOutput, "home.png").readBytes()).isEqualTo(byteArrayOf(1, 2, 3))

    // Classes are recorded with `.` separators or repackaged by the classloader: both match their class files.
    cache.startBatch(projectClassPath).use { batch ->
      batch.store(key, results, firstOutput.path, setOf("com.example.HomeKt", "_layoutlib_/_internal_/com/example/ColorsKt"))
      assertThat(batch.reusedResults(key, secondOutput.path)).isEqualTo(results)
    }

    // An edit of a class the render depended on drops it.
    writeHomeClasses(colorsRevision = "2")
    cache.startBatch(projectClassPath).use { batch -> assertThat(batch.reusedResults(key, tempFolder.newFolder("third").path)).isNull() }
    assertThat(cache.size).isEqualTo(0)
  }

  @Test
  fun keysTellPreviewsAndConfigurationsApartAndSkipOtherScreenshots() {
    val cache = SelectivePreviewCache()
    val screenshot = ComposeScreenshot("com.example.HomeKt.HomePreview", emptyList(), emptyMap(), "home")

    assertThat(cache.keyOf(screenshot, configuration)).isEqualTo(cache.keyOf(screenshot.copy(), configuration))
    assertThat(cache.keyOf(screenshot, configuration))
      .isNotEqualTo(cache.keyOf(screenshot, RenderConfiguration(includeComponentTree = true)))
    assertThat(cache.keyOf(screenshot, configuration)).isNotEqualTo(cache.keyOf(screenshot.copy(previewId = "home_dark"), configuration))
    // A request that discovers the previews of a method renders a different set of results than a resolved preview.
    assertThat(cache.keyOf(screenshot, configuration)).isNotEqualTo(cache.keyOf(screenshot.copy(discoverPreviews = false), configuration))
    assertThat(cache.keyOf(DrawableScreenshot(methodFQN = "icon", previewId = "icon"), configuration)).isNull()
  }

  @Test
  fun doesNotCacheRendersWithErrorsOrWithoutThePreviewClassOrItsFiles() {
    writeHomeClasses()
    val cache = SelectivePreviewCache()
    val key = cache.homeKey()
    val output = tempFolder.newFolder("output")
    val results = renderHome(output)

    cache.startBatch(projectClassPath).use { batch ->
      // The preview method ran in HomeKt: recorded classes that miss it are incomplete.
      batch.store(key, results, output.path, setOf("com/example/ColorsKt"))
      assertThat(cache.size).isEqualTo(0)

      // Results outside the output folder, at an absolute path, or whose image is missing are not cached.
      File(output.parentFile, "home.png").writeBytes(byteArrayOf(4, 5, 6))
      batch.store(key, listOf(results.single().copy(imagePath = "../home.png")), output.path, homeClasses)
      assertThat(cache.size).isEqualTo(0)
      batch.store(key, listOf(results.single().copy(imagePath = "missing.png")), output.path, homeClasses)
      assertThat(cache.size).isEqualTo(0)
      batch.store(key, listOf(results.single().copy(imagePath = File(output, "home.png").absolutePath)), output.path, homeClasses)
      assertThat(cache.size).isEqualTo(0)

      // A failed render is not cached, and drops the earlier render of the preview.
      batch.store(key, results, output.path, homeClasses)
      assertThat(cache.size).isEqualTo(1)
      batch.store(key, listOf(results.single().copy(error = ScreenshotError(IllegalStateException("broken")))), output.path, homeClasses)
      assertThat(cache.size).isEqualTo(0)
    }
  }

  @Test
  fun cachesTheComponentTreesOfRendersWithoutImages() {
    writeHomeClasses()
    val cache = SelectivePreviewCache()
    val treeConfiguration = RenderConfiguration(includeComponentTree = true, renderImage = false)
    val key = cache.keyOf(ComposeScreenshot("com.example.HomeKt.HomePreview", emptyList(), emptyMap(), "home"), treeConfiguration)!!
    val output = tempFolder.newFolder("output")
    File(output, "pkg/home.json").apply {
      parentFile.mkdirs()
      writeText("{\"previewId\": \"home\"}")
    }
    File(output.parentFile, "home.json").writeText("{}")
    val result = PreviewScreenshotResult("home", "com.example.HomeKt.HomePreview", "", error = null, componentTreePath = "pkg/home.json")

    cache.startBatch(projectClassPath).use { batch ->
      // A missing component tree, or one outside the output folder, is not cached.
      for (treePath in listOf(null, "pkg/missing.json", "../home.json")) {
        batch.store(key, listOf(result.copy(componentTreePath = treePath)), output.path, homeClasses)
        assertThat(cache.size).isEqualTo(0)
      }
      batch.store(key, listOf(result), output.path, homeClasses)
      assertThat(cache.size).isEqualTo(1)
    }

    val reusedOutput = tempFolder.newFolder("reused")
    cache.startBatch(projectClassPath).use { batch -> assertThat(batch.reusedResults(key, reusedOutput.path)).containsExactly(result) }
    assertThat(File(reusedOutput, "pkg/home.json").readText()).isEqualTo("{\"previewId\": \"home\"}")
  }

  @Test
  fun findsTheClassOfPreviewsOfNestedClasses() {
    // Outer.kt:  class Outer { class Inner { @Preview @Composable fun HomePreview() {} } }
    TestClass("com/example/Outer\$Inner").method("HomePreview", static = false).writeTo(classesDir)
    val cache = SelectivePreviewCache()
    val key = cache.keyOf(ComposeScreenshot("com.example.Outer.Inner.HomePreview", emptyList(), emptyMap(), "home"), configuration)!!
    val output = tempFolder.newFolder("output")

    cache.startBatch(projectClassPath).use { batch ->
      batch.store(key, renderHome(output), output.path, setOf("com/example/Outer\$Inner"))
    }

    assertThat(cache.size).isEqualTo(1)
  }

  @Test
  fun dependsOnThePreviewWrapper() {
    // ThemeWrapper.kt:  class ThemeWrapper : PreviewWrapperProvider, used by `@PreviewWrapper(ThemeWrapper::class)`.
    writeHomeClasses()
    TestClass("com/example/ThemeWrapper").writeTo(classesDir)
    val cache = SelectivePreviewCache()
    val screenshot = ComposeScreenshot("com.example.HomeKt.HomePreview", emptyList(), emptyMap(), "home", "com.example.ThemeWrapper")
    val key = cache.keyOf(screenshot, configuration)!!
    assertThat(key).isNotEqualTo(cache.homeKey())
    val output = tempFolder.newFolder("output")
    val results = renderHome(output)
    cache.startBatch(projectClassPath).use { batch -> batch.store(key, results, output.path, homeClasses) }
    cache.startBatch(projectClassPath).use { batch -> assertThat(batch.reusedResults(key, output.path)).isEqualTo(results) }

    // The wrapper changes the image, even if its code did not run while rendering the preview.
    TestClass("com/example/ThemeWrapper").apply { revision = "2" }.writeTo(classesDir)

    cache.startBatch(projectClassPath).use { batch -> assertThat(batch.reusedResults(key, output.path)).isNull() }
  }

  @Test
  fun invalidatesWhenAPreviouslyMissingClassAppearsOnTheClassPath() {
    writeClasses(
      classesDir,
      TestClass("com/example/HomeKt").method("HomePreview", annotations = listOf("com/annotations/DevicePreview")) {
        callStatic("com/example/ColorsKt", "primary")
      },
      TestClass("com/example/ColorsKt").method("primary"),
    )
    val cache = SelectivePreviewCache()
    val wrapperScreenshot = ComposeScreenshot("com.example.HomeKt.HomePreview", emptyList(), emptyMap(), "home", "com.example.ThemeWrapper")
    val wrapperKey = cache.keyOf(wrapperScreenshot, configuration)!!
    val annotationKey = cache.homeKey()
    val output = tempFolder.newFolder("output")
    val results = renderHome(output)

    cache.startBatch(projectClassPath).use { batch ->
      batch.store(wrapperKey, results, output.path, homeClasses)
      batch.store(annotationKey, results, output.path, homeClasses)
    }
    assertThat(cache.size).isEqualTo(2)

    // Still reusable while the missing classes remain absent from the project classpath.
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(batch.reusedResults(wrapperKey, output.path)).isEqualTo(results)
      assertThat(batch.reusedResults(annotationKey, output.path)).isEqualTo(results)
    }

    // Compiling the missing preview wrapper onto the classpath invalidates the cached render even if HomeKt did not change.
    TestClass("com/example/ThemeWrapper").writeTo(classesDir)
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(batch.reuse(wrapperKey, output.path)).isEqualTo(SelectivePreviewCache.Reuse.Miss(isolate = false))
      // Unrelated missing annotation entry remains valid until DevicePreview itself appears.
      assertThat(batch.reusedResults(annotationKey, output.path)).isEqualTo(results)
    }
    assertThat(cache.size).isEqualTo(1)

    // Compiling the missing MultiPreview annotation class onto the classpath invalidates the cached render too.
    TestClass("com/annotations/DevicePreview").writeTo(classesDir)
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(batch.reuse(annotationKey, output.path)).isEqualTo(SelectivePreviewCache.Reuse.Miss(isolate = false))
    }
    assertThat(cache.size).isEqualTo(0)

    // With a non-empty missingClasses set (e.g. external library classes), an unreadable JAR on the classpath fails closed.
    val brokenKey = cache.homeKey("broken")
    cache.startBatch(projectClassPath).use { batch ->
      batch.store(brokenKey, renderHome(output, "broken"), output.path, homeClasses + "androidx/compose/ui/Modifier")
    }
    assertThat(cache.size).isEqualTo(1)
    val unreadableJar = File(tempFolder.root, "broken.jar").apply { writeText("not a zip") }
    cache.startBatch(projectClassPath + unreadableJar.absolutePath).use { batch ->
      assertThat(batch.reusedResults(brokenKey, output.path)).isNull()
    }
    assertThat(cache.size).isEqualTo(0)
  }

  @Test
  fun doesNotCacheRendersOfClassesModifiedDuringTheBatch() {
    writeHomeClasses()
    val cache = SelectivePreviewCache()
    val key = cache.homeKey()
    val output = tempFolder.newFolder("output")

    cache.startBatch(projectClassPath).use { batch ->
      // The classloader may have loaded the modified class: its digest may not be the one of the bytes the render ran.
      File(classesDir, "com/example/ColorsKt.class").setLastModified(System.currentTimeMillis() + 60_000)
      batch.store(key, renderHome(output), output.path, homeClasses)
    }

    assertThat(cache.size).isEqualTo(0)
  }

  @Test
  fun doesNotCacheRendersWhenAnExecutedOrEarlierClassDisappearsDuringTheBatch() {
    writeHomeClasses()
    TestClass("com/example/CacheKt").writeTo(classesDir)
    val cache = SelectivePreviewCache()
    val key = cache.homeKey()
    val output = tempFolder.newFolder("output")

    // Deleting an executed helper class mid-batch must fail closed rather than omitting it from classDigests.
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(File(classesDir, "com/example/ColorsKt.class").delete()).isTrue()
      File(classesDir, "com/example").setLastModified(System.currentTimeMillis() + 60_000)
      batch.store(key, renderHome(output), output.path, homeClasses)
    }
    assertThat(cache.size).isEqualTo(0)

    // Deleting an earlier class mid-batch must likewise prevent caching.
    writeHomeClasses()
    File(classesDir, "com/example").setLastModified(System.currentTimeMillis() - 60_000)
    File(classesDir, "com/example/HomeKt.class").setLastModified(System.currentTimeMillis() - 60_000)
    File(classesDir, "com/example/ColorsKt.class").setLastModified(System.currentTimeMillis() - 60_000)
    File(classesDir, "com/example/CacheKt.class").setLastModified(System.currentTimeMillis() - 60_000)
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(File(classesDir, "com/example/CacheKt.class").delete()).isTrue()
      File(classesDir, "com/example").setLastModified(System.currentTimeMillis() + 60_000)
      batch.store(key, renderHome(output), output.path, homeClasses, earlierClasses = setOf("com/example/CacheKt"))
    }
    assertThat(cache.size).isEqualTo(0)

    // Deleting the preview wrapper class mid-batch must likewise prevent caching.
    TestClass("com/example/ThemeWrapper").writeTo(classesDir)
    File(classesDir, "com/example").setLastModified(System.currentTimeMillis() - 60_000)
    File(classesDir, "com/example/ThemeWrapper.class").setLastModified(System.currentTimeMillis() - 60_000)
    val wrappedKey =
      cache.keyOf(
        ComposeScreenshot("com.example.HomeKt.HomePreview", emptyList(), emptyMap(), "home", "com.example.ThemeWrapper"),
        configuration,
      )!!
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(File(classesDir, "com/example/ThemeWrapper.class").delete()).isTrue()
      File(classesDir, "com/example").setLastModified(System.currentTimeMillis() + 60_000)
      batch.store(wrappedKey, renderHome(output), output.path, homeClasses)
    }
    assertThat(cache.size).isEqualTo(0)

    // Deleting a non-root dependency (such as an inlined class or MultiPreview annotation in another package) mid-batch must also prevent
    // caching, even when the roots' own package directory was not modified.
    writeClasses(
      classesDir,
      TestClass("com/example/HomeKt")
        .apply { sourceDebug = "SMAP\nHome.kt\nKotlin\n*S Kotlin\n*F\n+ 1 Tokens.kt\ncom/tokens/TokensKt\n*L\n1#1,2:1\n*E" }
        .method("HomePreview", annotations = listOf("com/annotations/DevicePreview")) { callStatic("com/example/ColorsKt", "primary") },
      TestClass("com/tokens/TokensKt"),
      TestClass("com/annotations/DevicePreview"),
    )
    classesDir.setLastModified(System.currentTimeMillis() - 60_000)
    for (rel in
      listOf(
        "com",
        "com/example",
        "com/example/HomeKt.class",
        "com/example/ColorsKt.class",
        "com/tokens",
        "com/tokens/TokensKt.class",
        "com/annotations",
        "com/annotations/DevicePreview.class",
      )) {
      File(classesDir, rel).setLastModified(System.currentTimeMillis() - 60_000)
    }
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(File(classesDir, "com/tokens/TokensKt.class").delete()).isTrue()
      File(classesDir, "com/tokens").setLastModified(System.currentTimeMillis() + 60_000)
      batch.store(key, renderHome(output), output.path, homeClasses)
    }
    assertThat(cache.size).isEqualTo(0)

    File(classesDir, "com/tokens").setLastModified(System.currentTimeMillis() - 60_000)
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(File(classesDir, "com/annotations/DevicePreview.class").delete()).isTrue()
      File(classesDir, "com/annotations").setLastModified(System.currentTimeMillis() + 60_000)
      batch.store(key, renderHome(output), output.path, homeClasses)
    }
    assertThat(cache.size).isEqualTo(0)
  }

  @Test
  fun ignoresNonProjectClassesRecordedInExecutedOrEarlierClasses() {
    writeHomeClasses()
    val cache = SelectivePreviewCache()
    val key = cache.homeKey()
    val output = tempFolder.newFolder("output")
    val results = renderHome(output)

    cache.startBatch(projectClassPath).use { batch ->
      batch.store(
        key,
        results,
        output.path,
        executedClasses = homeClasses + setOf("_layoutlib_/_internal_/kotlin/Unit", "androidx/compose/ui/Modifier"),
        earlierClasses = setOf("androidx/compose/runtime/Composer\$Companion"),
      )
    }
    assertThat(cache.size).isEqualTo(1)

    val reusedOutput = tempFolder.newFolder("reused")
    cache.startBatch(projectClassPath).use { batch -> assertThat(batch.reusedResults(key, reusedOutput.path)).isEqualTo(results) }

    // A malformed class name with an invalid path character fails closed without throwing InvalidPathException.
    cache.startBatch(projectClassPath).use { batch ->
      batch.store(key, results, output.path, executedClasses = homeClasses + "bad\u0000pkg/Broken")
    }
    assertThat(cache.size).isEqualTo(0)
  }

  @Test
  fun doesNotCacheRendersWhenAShadowingOverlayClassDisappearsDuringTheBatch() {
    writeHomeClasses(colorsRevision = "built")
    val overlay = tempFolder.newFolder("overlay")
    TestClass("com/example/ColorsKt").apply { revision = "overlay" }.writeTo(overlay)
    val overlayClassPath = listOf(overlay.absolutePath, classesDir.absolutePath)
    val cache = SelectivePreviewCache()
    val key = cache.homeKey()
    val output = tempFolder.newFolder("output")

    // Deleting the shadowing overlay class mid-batch causes resolution to fall through to the older built class: must not cache.
    cache.startBatch(overlayClassPath).use { batch ->
      assertThat(File(overlay, "com/example/ColorsKt.class").delete()).isTrue()
      File(overlay, "com/example").setLastModified(System.currentTimeMillis() + 60_000)
      batch.store(key, renderHome(output), output.path, homeClasses)
    }
    assertThat(cache.size).isEqualTo(0)

    // Deleting the entire shadowing overlay root mid-batch also prevents caching.
    cache.startBatch(overlayClassPath).use { batch ->
      assertThat(overlay.deleteRecursively()).isTrue()
      batch.store(key, renderHome(output), output.path, homeClasses)
    }
    assertThat(cache.size).isEqualTo(0)

    // When an untouched overlay directory shadows another class, caching succeeds normally.
    TestClass("com/example/HomeKt").writeTo(overlay)
    File(overlay, "com/example").setLastModified(System.currentTimeMillis() - 60_000)
    File(overlay, "com/example/HomeKt.class").setLastModified(System.currentTimeMillis() - 60_000)
    cache.startBatch(overlayClassPath).use { batch ->
      batch.store(key, renderHome(output), output.path, homeClasses)
    }
    assertThat(cache.size).isEqualTo(1)
  }

  @Test
  fun dependsOnTheClassesThatRanEarlierInTheSameClassLoader() {
    writeHomeClasses()
    TestClass("com/example/CacheKt").writeTo(classesDir)
    val cache = SelectivePreviewCache()
    val key = cache.homeKey()
    val output = tempFolder.newFolder("output")
    val results = renderHome(output)
    cache.startBatch(projectClassPath).use { batch ->
      batch.store(key, results, output.path, homeClasses, earlierClasses = setOf("com/example/CacheKt"))
    }

    // Only a class that ran earlier changed: rendered alone in a fresh project classloader, the preview no longer depends on it.
    TestClass("com/example/CacheKt").apply { revision = "2" }.writeTo(classesDir)
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(batch.reuse(key, output.path)).isEqualTo(SelectivePreviewCache.Reuse.Miss(isolate = true))
      // The render was dropped.
      assertThat(batch.reuse(key, output.path)).isEqualTo(SelectivePreviewCache.Reuse.Miss(isolate = false))
    }

    // A class the preview depends on through its own code changed: it shares a project classloader again.
    cache.startBatch(projectClassPath).use { batch ->
      batch.store(key, results, output.path, homeClasses, earlierClasses = setOf("com/example/CacheKt"))
    }
    writeHomeClasses(colorsRevision = "2")
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(batch.reuse(key, output.path)).isEqualTo(SelectivePreviewCache.Reuse.Miss(isolate = false))
    }

    // Both kinds of classes changed: it shares a project classloader again.
    cache.startBatch(projectClassPath).use { batch ->
      batch.store(key, results, output.path, homeClasses, earlierClasses = setOf("com/example/CacheKt"))
    }
    TestClass("com/example/CacheKt").apply { revision = "3" }.writeTo(classesDir)
    writeHomeClasses(colorsRevision = "3")
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(batch.reuse(key, output.path)).isEqualTo(SelectivePreviewCache.Reuse.Miss(isolate = false))
    }

    // A previously missing class referenced only by an earlier render appearing on the classpath isolates this preview.
    TestClass("com/example/CacheKt").clinit { callStatic("com/example/EarlierMissingKt", "helper") }.writeTo(classesDir)
    cache.startBatch(projectClassPath).use { batch ->
      batch.store(key, results, output.path, homeClasses, earlierClasses = setOf("com/example/CacheKt"))
    }
    TestClass("com/example/EarlierMissingKt").method("helper").writeTo(classesDir)
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(batch.reuse(key, output.path)).isEqualTo(SelectivePreviewCache.Reuse.Miss(isolate = true))
      assertThat(batch.reuse(key, output.path)).isEqualTo(SelectivePreviewCache.Reuse.Miss(isolate = false))
    }

    // If an own missing class appears at the same time as an earlier missing class, it does not isolate.
    val wrapperScreenshot =
      ComposeScreenshot("com.example.HomeKt.HomePreview", emptyList(), emptyMap(), "home", "com.example.OwnMissingWrapper")
    val wrapperKey = cache.keyOf(wrapperScreenshot, configuration)!!
    TestClass("com/example/CacheKt").clinit { callStatic("com/example/SecondEarlierMissingKt", "helper") }.writeTo(classesDir)
    cache.startBatch(projectClassPath).use { batch ->
      batch.store(wrapperKey, results, output.path, homeClasses, earlierClasses = setOf("com/example/CacheKt"))
    }
    TestClass("com/example/SecondEarlierMissingKt").method("helper").writeTo(classesDir)
    TestClass("com/example/OwnMissingWrapper").writeTo(classesDir)
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(batch.reuse(wrapperKey, output.path)).isEqualTo(SelectivePreviewCache.Reuse.Miss(isolate = false))
    }
  }

  @Test
  fun evictsTheLeastRecentlyUsedRendersBeyondTheEntryAndByteBounds() {
    writeHomeClasses()
    val output = tempFolder.newFolder("output")
    val entryBounded = SelectivePreviewCache(maxEntries = 2)
    entryBounded.startBatch(projectClassPath).use { batch ->
      for (previewId in listOf("a", "b")) batch.store(
        entryBounded.homeKey(previewId),
        renderHome(output, previewId),
        output.path,
        homeClasses,
      )
      // Using `a` makes `b` the least recently used render.
      assertThat(batch.reusedResults(entryBounded.homeKey("a"), output.path)).isNotNull()
      batch.store(entryBounded.homeKey("c"), renderHome(output, "c"), output.path, homeClasses)

      assertThat(entryBounded.size).isEqualTo(2)
      assertThat(batch.reusedResults(entryBounded.homeKey("b"), output.path)).isNull()
      assertThat(batch.reusedResults(entryBounded.homeKey("a"), output.path)).isNotNull()
      assertThat(batch.reusedResults(entryBounded.homeKey("c"), output.path)).isNotNull()
    }

    val byteBounded = SelectivePreviewCache(maxBytes = 10)
    byteBounded.startBatch(projectClassPath).use { batch ->
      batch.store(byteBounded.homeKey("a"), renderHome(output, "a", image = ByteArray(6)), output.path, homeClasses)
      batch.store(byteBounded.homeKey("b"), renderHome(output, "b", image = ByteArray(6)), output.path, homeClasses)
      assertThat(byteBounded.size).isEqualTo(1)
      assertThat(batch.reusedResults(byteBounded.homeKey("b"), output.path)).isNotNull()

      // A render larger than the cache is not cached, and does not evict the others.
      batch.store(byteBounded.homeKey("c"), renderHome(output, "c", image = ByteArray(11)), output.path, homeClasses)
      assertThat(byteBounded.size).isEqualTo(1)
      assertThat(batch.reusedResults(byteBounded.homeKey("c"), output.path)).isNull()
    }
  }

  @Test
  fun countsTheBytesOfTheCachedRendersAcrossClearsAndOverwrites() {
    writeHomeClasses()
    val output = tempFolder.newFolder("output")
    val cache = SelectivePreviewCache(maxBytes = 10)
    fun store(batch: SelectivePreviewCache.Batch, previewId: String, size: Int) =
      batch.store(cache.homeKey(previewId), renderHome(output, previewId, image = ByteArray(size)), output.path, homeClasses)

    cache.startBatch(projectClassPath).use { batch ->
      // Clearing the cache forgets the bytes of its renders.
      store(batch, "a", 6)
      cache.clear()
      store(batch, "b", 6)
      store(batch, "c", 4)
      assertThat(cache.size).isEqualTo(2)

      // Overwriting a render replaces its bytes: b (now 4 bytes) and c (4 bytes) leave room for d (2 bytes).
      store(batch, "b", 4)
      store(batch, "d", 2)
      assertThat(cache.size).isEqualTo(3)

      // Removing `d` reclaims its 2 bytes (leaving 8 bytes across `b` and `c`).
      batch.remove(cache.homeKey("d"))
      assertThat(cache.size).isEqualTo(2)
    }

    // A digest-mismatch miss on `c` (`removeIfCurrent`) reclaims its 4 bytes too, leaving 4 bytes (`b`) and room for `e` (6 bytes).
    writeHomeClasses(colorsRevision = "2")
    cache.startBatch(projectClassPath).use { batch ->
      assertThat(batch.reusedResults(cache.homeKey("c"), output.path)).isNull()
      store(batch, "e", 6)
      assertThat(cache.size).isEqualTo(2)
    }
  }

  @Test
  fun clearDropsAllRenders() {
    writeHomeClasses()
    val cache = SelectivePreviewCache()
    val output = tempFolder.newFolder("output")
    cache.startBatch(projectClassPath).use { batch -> batch.store(cache.homeKey(), renderHome(output), output.path, homeClasses) }
    assertThat(cache.size).isEqualTo(1)

    cache.clear()

    assertThat(cache.size).isEqualTo(0)
    cache.startBatch(projectClassPath).use { batch -> assertThat(batch.reusedResults(cache.homeKey(), output.path)).isNull() }
  }
}
