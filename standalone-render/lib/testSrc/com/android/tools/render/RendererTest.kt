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

package com.android.tools.render

import com.android.SdkConstants
import com.android.ide.common.rendering.api.Result
import com.android.ide.common.rendering.api.SessionParams.RenderingMode
import com.android.ide.common.resources.Locale
import com.android.ide.common.resources.configuration.LocaleQualifier
import com.android.resources.ResourceType
import com.android.testutils.TestUtils
import com.android.tools.configurations.UiModeState.Companion.UI_MODE_TYPE_WATCH
import com.android.tools.configurations.Wallpaper
import com.android.tools.preview.ConfigurablePreviewElement
import com.android.tools.preview.PreviewConfiguration
import com.android.tools.preview.SingleComposePreviewElementInstance
import com.android.tools.preview.applyTo
import com.android.tools.render.common.ComponentBounds
import com.android.tools.render.common.ComponentTreeExtractor
import com.android.tools.render.common.PreviewComponentTree
import com.android.tools.render.common.PreviewScreenshot
import com.android.tools.render.common.PreviewScreenshotResult
import com.android.tools.render.common.ResolvedScreenshotLayout
import com.android.tools.render.common.ScreenshotPreviewElement
import com.android.tools.render.common.UnsupportedResourceScreenshot
import com.android.tools.render.common.readComponentTreeFromJson
import com.android.tools.render.common.toScreenshotError
import com.android.tools.render.compose.ComposeScreenshot
import com.android.tools.render.discovery.OverloadedCollidingPreviewTarget
import com.android.tools.render.discovery.SamplePreviewTarget
import com.android.tools.render.drawable.DrawableScreenshot
import com.android.tools.render.layout.LayoutScreenshot
import com.android.tools.rendering.RenderService
import com.android.tools.rendering.compose.ComposeViewInfo
import com.android.tools.rendering.compose.PxBounds
import com.android.tools.rendering.compose.SourceLocationImpl
import com.android.tools.res.FrameworkOverlay
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.intellij.openapi.util.Disposer
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ref.GCUtil
import java.awt.geom.Ellipse2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.lang.ref.WeakReference
import java.lang.reflect.InvocationTargetException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Paths
import java.util.Base64
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import javax.tools.ToolProvider
import kotlin.io.path.absolutePathString
import kotlin.math.abs
import kotlin.math.max
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

class RendererTest {
  @JvmField @Rule val tmpFolder = TemporaryFolder()

  @JvmField @Rule val renderTest = RenderTestRule()

  companion object {
    @AfterClass
    @JvmStatic
    fun stopExecutor() {
      // Make sure the queue is empty
      AppExecutorUtil.getAppScheduledExecutorService().submit {}.get(60, TimeUnit.SECONDS)
      AppExecutorUtil.shutdownApplicationScheduledExecutorService()
    }

    private const val TEST_DATA_DIR = "tools/base/standalone-render/lib/testData/rendered_images"
    private const val THRESHOLD = 1
  }

  @Test
  fun testSimpleLayoutRendering() {
    // language=xml
    val layout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="wrap_content"
          android:layout_height="wrap_content"
          android:orientation="vertical" >
          <TextView
              android:layout_width="match_parent"
              android:layout_height="wrap_content"
              android:gravity="top"
              android:text="Hello!" />
          <Button
              android:layout_width="100dp"
              android:layout_height="wrap_content"
              android:layout_gravity="end"
              android:text="Press me!" />
      </LinearLayout>
      """
        .trimIndent()

    val request = RenderRequest({}, { sequenceOf(layout) })

    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")

    var outputImage: BufferedImage? = null
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    bootstrapper.bootstrap().use {
      val (_, result) = it.render(request).single()
      assertNull("A single RenderResult is expected", outputImage)
      outputImage = result.renderedImage.copy
      result.dispose()
    }

    assertNotNull(outputImage)

    val goldenImagePath = TestUtils.resolveWorkspacePath("$TEST_DATA_DIR/img.png")
    val goldenImage = ImageIO.read(goldenImagePath.toFile())

    assertEquals(goldenImage.width, outputImage!!.width)
    assertEquals(goldenImage.height, outputImage!!.height)
    var lInfDiff = 0
    (0 until goldenImage.height).forEach { j ->
      (0 until goldenImage.width).forEach { i ->
        val goldenCol = goldenImage.getRGB(i, j)
        val imgCol = outputImage!!.getRGB(i, j)
        lInfDiff = max(lInfDiff, abs((goldenCol and 0xFF) - (imgCol and 0xFF)))
        lInfDiff = max(lInfDiff, abs(((goldenCol shl 8) and 0xFF) - ((imgCol shl 8) and 0xFF)))
        lInfDiff = max(lInfDiff, abs(((goldenCol shl 16) and 0xFF) - ((imgCol shl 16) and 0xFF)))
      }
    }
    assertTrue("The L-infinity image diff is $lInfDiff, higher than the threshold $THRESHOLD", lInfDiff <= THRESHOLD)
  }

  @Test
  fun testInflateOnlyRenderingAndComponentTreeExtraction() {
    // language=xml
    val layout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="match_parent"
          android:layout_height="wrap_content"
          android:orientation="vertical" >
          <TextView
              android:layout_width="match_parent"
              android:layout_height="wrap_content"
              android:text="Inflate only!" />
      </LinearLayout>
      """
        .trimIndent()

    val request = RenderRequest({}, { sequenceOf(layout) })
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    bootstrapper.bootstrap().use { renderer ->
      val (config, result) = renderer.render(request, renderImage = false).single()
      try {
        assertEquals(Result.Status.SUCCESS, result.renderResult.status)
        assertTrue(result.rootViews.isNotEmpty())

        val error = result.toScreenshotError(imageRendered = null, expectImage = false)
        assertNull(error)

        val tree =
          ComponentTreeExtractor.extract(
            previewId = "test_preview",
            methodFQN = "com.example.TestKt.Preview",
            displayName = "InflateOnly",
            config = config,
            renderResult = result,
          )
        assertEquals("test_preview", tree.previewId)
        assertNull(tree.locale)
        assertTrue(tree.components.isNotEmpty())
        assertTrue(tree.width > 0)
        assertTrue(tree.height > 0)
      } finally {
        result.dispose()
      }
    }
  }

  @Test
  fun testIncorrectLayoutlibPath() {
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = "",
      )
    val renderResults =
      bootstrapper.bootstrap().use {
        val invalidRequest = RenderRequest({}, { sequenceOf("") })
        it.render(invalidRequest).map { it.second }.toList()
      }

    assertEquals(1, renderResults.size)
    val renderResult = renderResults[0]
    assertEquals(Result.Status.ERROR_RENDER_TASK, renderResult.renderResult.status)
    assertTrue(renderResult.renderResult.exception is ExecutionException)
  }

  @Test
  fun testMissingResource() {
    // language=xml
    val layout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="wrap_content"
          android:layout_height="wrap_content"
          android:orientation="vertical" >
          <TextView
              android:layout_width="match_parent"
              android:layout_height="wrap_content"
              android:gravity="top"
              android:text="@string/hello" />
      </LinearLayout>
      """
        .trimIndent()

    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val renderResults = bootstrapper.bootstrap().use { it.render(RenderRequest({}, { sequenceOf(layout) })).map { it.second }.toList() }

    assertEquals(1, renderResults.size)
    val renderResult = renderResults[0]
    assertEquals(Result.Status.SUCCESS, renderResult.renderResult.status)
    val messages = renderResult.logger.messages
    assertEquals(1, messages.size)
    assertEquals("Couldn't resolve resource @string/hello", messages[0].html)
  }

  @Test
  fun testRenderComposeScreenshotWithEmptyPreviewParamsDiscoversAnnotations() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_screenshots").absolutePath
    val screenshot =
      ComposeScreenshot(
        previewId = "preview_auto_discover",
        methodFQN = "${SamplePreviewTarget::class.java.name}.SampleAnnotatedPreview",
        previewParams = emptyMap(),
        methodParams = emptyList(),
      )

    val results = bootstrapper.bootstrap().use { renderer -> renderer.render(screenshot, outputDir) }

    assertEquals(1, results.size)
    val result = results[0]
    val methodFQN = "${SamplePreviewTarget::class.java.name}.SampleAnnotatedPreview"
    // A discovered preview is reported with its own id, not the requested one.
    assertTrue(result.previewId, result.previewId.startsWith("${methodFQN}_"))
    assertEquals(methodFQN, result.methodFQN)
  }

  @Test
  fun testRenderComposeScreenshotWithInvalidPreviewParamsReturnsValidationError() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_screenshots_invalid").absolutePath
    val screenshot =
      ComposeScreenshot(
        previewId = "preview_invalid",
        methodFQN = "${SamplePreviewTarget::class.java.name}.SampleInvalidPreviewMethod",
        previewParams = emptyMap(),
        methodParams = emptyList(),
      )

    val results = bootstrapper.bootstrap().use { renderer -> renderer.render(screenshot, outputDir) }
    assertEquals(1, results.size)
    val result = results[0]
    assertNotNull("ScreenshotError should be present for validation errors", result.error)
    assertEquals("VALIDATION_ERROR", result.error?.status)
    assertTrue(result.error?.message?.contains("widthDp") == true)
  }

  @Test
  fun testRenderComposeScreenshotWithMultiPreviewRendersAllPreviews() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_screenshots_multi").absolutePath
    val screenshot =
      ComposeScreenshot(
        previewId = "multi_preview",
        methodFQN = "${SamplePreviewTarget::class.java.name}.SampleMultiPreviewMethod",
        previewParams = emptyMap(),
        methodParams = emptyList(),
      )

    val results = bootstrapper.bootstrap().use { renderer -> renderer.render(screenshot, outputDir) }

    assertEquals(2, results.size)
    val methodFQN = "${SamplePreviewTarget::class.java.name}.SampleMultiPreviewMethod"
    assertTrue(results[0].previewId, results[0].previewId.startsWith("${methodFQN}_Light Mode_"))
    assertTrue(results[1].previewId, results[1].previewId.startsWith("${methodFQN}_Dark Mode_"))
  }

  @Test
  fun testRenderComposeScreenshotWithDiscoverPreviewsFalseSkipsDiscovery() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_screenshots_no_discover").absolutePath
    val methodFQN = "${SamplePreviewTarget::class.java.name}.SampleMultiPreviewMethod"
    val screenshot =
      ComposeScreenshot(
        previewId = methodFQN,
        methodFQN = methodFQN,
        previewParams = emptyMap(),
        methodParams = emptyList(),
        discoverPreviews = false,
      )

    // Default value is true only when both previewParams and methodParams are empty.
    assertThat(ComposeScreenshot(methodFQN, emptyList(), emptyMap(), methodFQN).discoverPreviews).isTrue()
    assertThat(ComposeScreenshot(methodFQN, emptyList(), mapOf("name" to "Dark"), methodFQN).discoverPreviews).isFalse()
    assertThat(ComposeScreenshot(methodFQN, listOf(mapOf("provider" to "P")), emptyMap(), methodFQN).discoverPreviews).isFalse()

    // Verify discoverPreviews = false survives Java serialization across isolated classloaders.
    val serialized =
      ByteArrayOutputStream().use { out ->
        ObjectOutputStream(out).use { it.writeObject(screenshot) }
        out.toByteArray()
      }
    val deserialized = ObjectInputStream(ByteArrayInputStream(serialized)).use { it.readObject() as ComposeScreenshot }
    assertThat(deserialized.discoverPreviews).isFalse()

    bootstrapper.bootstrap().use { renderer ->
      val results = renderer.render(deserialized, outputDir)
      assertThat(results).hasSize(1)
      assertThat(results[0].previewId).isEqualTo(methodFQN)
      assertThat(results[0].methodFQN).isEqualTo(methodFQN)
      assertThat(results[0].imagePath).endsWith("SampleMultiPreviewMethod_0.png")

      val animationResults = renderer.renderAnimations(deserialized, outputDir)
      assertThat(animationResults).hasSize(1)
      assertThat(animationResults[0].previewId).isEqualTo(methodFQN)
      assertThat(animationResults[0].methodFQN).isEqualTo(methodFQN)
    }
  }

  @Test
  fun testRenderOverloadedMethodsWithCollidingBaseIdDoNotOverwriteEachOther() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val adapterDir = compileMinimalComposeViewAdapter()

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = listOf(adapterDir.absolutePath),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_screenshots_colliding_overloads").absolutePath
    val methodFQN = "${OverloadedCollidingPreviewTarget::class.java.name}.CollidingPreview"
    val screenshot =
      ComposeScreenshot(
        previewId = methodFQN,
        methodFQN = methodFQN,
        previewParams = emptyMap(),
        methodParams = emptyList(),
      )

    bootstrapper.bootstrap().use { renderer ->
      val results = renderer.render(screenshot, outputDir)
      assertThat(results).hasSize(3)
      val fileNames = results.map { File(it.imagePath).name }
      assertThat(fileNames).containsExactly("CollidingPreview_0.png", "CollidingPreview_1.png", "CollidingPreview_2.png")
      assertThat(results[0].error?.status).isEqualTo("VALIDATION_ERROR")
      assertThat(results.count { it.error?.status == "VALIDATION_ERROR" }).isEqualTo(1)

      val animationResults = renderer.renderAnimations(screenshot, outputDir)
      assertThat(animationResults).hasSize(3)
      assertThat(animationResults.map { it.previewId }).containsExactly(methodFQN, methodFQN, methodFQN)
      assertThat(animationResults[0].error?.status).isEqualTo("VALIDATION_ERROR")
      assertThat(animationResults.count { it.error?.status == "VALIDATION_ERROR" }).isEqualTo(1)
      assertThat(animationResults.map { it.manifestPath }.filter { it.isNotEmpty() }.map { File(it).name })
        .containsExactly("CollidingPreview_1.animation.json", "CollidingPreview_2.animation.json")
    }
  }

  @Test
  fun testRenderAnimationsDiscoversEachPreviewWithItsOwnId() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val adapterDir = compileMinimalComposeViewAdapter()

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = listOf(adapterDir.absolutePath),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_animations_multi_preview").absolutePath
    val methodFQN = "${SamplePreviewTarget::class.java.name}.SampleMultiPreviewMethod"
    val screenshot =
      ComposeScreenshot(
        previewId = "multi_preview",
        methodFQN = methodFQN,
        previewParams = emptyMap(),
        methodParams = emptyList(),
      )

    bootstrapper.bootstrap().use { renderer ->
      val results = renderer.renderAnimations(screenshot, outputDir)
      assertThat(results).hasSize(2)
      assertThat(results[0].previewId).startsWith("${methodFQN}_Light Mode_")
      assertThat(results[1].previewId).startsWith("${methodFQN}_Dark Mode_")
      assertThat(results[0].manifestPath)
        .endsWith("SampleMultiPreviewMethod_Light Mode_${results[0].previewId.takeLast(8)}_0.animation.json")
      assertThat(results[1].manifestPath)
        .endsWith("SampleMultiPreviewMethod_Dark Mode_${results[1].previewId.takeLast(8)}_0.animation.json")
      assertThat(results.map { it.methodFQN }).containsExactly(methodFQN, methodFQN)
      assertThat(results.none { it.error?.status == "VALIDATION_ERROR" }).isTrue()
    }
  }

  @Test
  fun testRenderAnimationsKeepsUndrawnAreasOfComposePreviewsTransparent() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val adapterDir = compileMinimalComposeViewAdapter()

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = listOf(adapterDir.absolutePath),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_animations_transparent_background")
    // The "Light Mode" preview has no showBackground, and the minimal ComposeViewAdapter draws nothing.
    val methodFQN = "${SamplePreviewTarget::class.java.name}.SampleMultiPreviewMethod"
    val screenshot =
      ComposeScreenshot(previewId = "multi_preview", methodFQN = methodFQN, previewParams = emptyMap(), methodParams = emptyList())

    bootstrapper.bootstrap().use { renderer ->
      val result = renderer.renderAnimations(screenshot, outputDir.absolutePath).first()

      assertNull(result.error)
      assertThat(result.framePaths).isNotEmpty()
      // Like the static image, and Android Studio, animation frames are rendered without decorations, so they have no window background.
      for (framePath in result.framePaths) {
        val frame = ImageIO.read(File(outputDir, framePath))
        assertEquals(framePath, 0, frame.getRGB(frame.width / 2, frame.height / 2) ushr 24)
      }
    }
  }

  @Test
  fun testRenderMixedMultiPreviewContinuesRenderingValidScreenshots() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_screenshots_mixed").absolutePath
    val screenshot =
      ComposeScreenshot(
        previewId = "mixed_preview",
        methodFQN = "${SamplePreviewTarget::class.java.name}.SampleMixedMultiPreviewMethod",
        previewParams = emptyMap(),
        methodParams = emptyList(),
      )

    val results = bootstrapper.bootstrap().use { renderer -> renderer.render(screenshot, outputDir) }

    assertEquals(2, results.size)

    // First preview is valid: should render through layoutlib without validation error
    val methodFQN = "${SamplePreviewTarget::class.java.name}.SampleMixedMultiPreviewMethod"
    val validResult = results[0]
    assertTrue(validResult.previewId, validResult.previewId.startsWith("${methodFQN}_Valid Preview_"))
    assertNotEquals("VALIDATION_ERROR", validResult.error?.status)

    // Second preview is invalid: should have VALIDATION_ERROR
    val invalidResult = results[1]
    assertTrue(invalidResult.previewId, invalidResult.previewId.startsWith("${methodFQN}_Invalid Dimension Preview_"))
    // An invalid preview reports the image path it would have had, from its own id.
    assertTrue(invalidResult.imagePath.endsWith("${Renderer.sanitizeBaseResultId(invalidResult.previewId, methodFQN)}_0.png"))
    assertNotNull("Invalid preview should produce a validation error", invalidResult.error)
    assertEquals("VALIDATION_ERROR", invalidResult.error?.status)
    assertTrue(invalidResult.error?.message?.contains("widthDp") == true)
  }

  @Test
  fun testRenderCustomMultiPreviewClassAnnotationRendersAllPreviews() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_screenshots_multipreview_class").absolutePath
    val screenshot =
      ComposeScreenshot(
        previewId = "multipreview_class",
        methodFQN = "${SamplePreviewTarget::class.java.name}.SampleMultiPreviewAnnotatedMethod",
        previewParams = emptyMap(),
        methodParams = emptyList(),
      )

    val results = bootstrapper.bootstrap().use { renderer -> renderer.render(screenshot, outputDir) }

    assertEquals(2, results.size)
    val methodFQN = "${SamplePreviewTarget::class.java.name}.SampleMultiPreviewAnnotatedMethod"
    assertTrue(results[0].previewId, results[0].previewId.startsWith("${methodFQN}_Phone Light_"))
    assertTrue(results[1].previewId, results[1].previewId.startsWith("${methodFQN}_Phone Dark_"))
    // Each preview has its own id, so the images of each are numbered from 0, in the directory of the class, without the class prefix.
    assertTrue(
      results[0].imagePath,
      results[0].imagePath.endsWith("SampleMultiPreviewAnnotatedMethod_Phone Light_${results[0].previewId.takeLast(8)}_0.png"),
    )
    assertTrue(
      results[1].imagePath,
      results[1].imagePath.endsWith("SampleMultiPreviewAnnotatedMethod_Phone Dark_${results[1].previewId.takeLast(8)}_0.png"),
    )
  }

  @Test
  fun testRenderNonComposablePreviewProducesValidationError() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_screenshots_non_composable").absolutePath
    val screenshot =
      ComposeScreenshot(
        previewId = "non_composable_preview",
        methodFQN = "${SamplePreviewTarget::class.java.name}.SampleNonComposablePreviewMethod",
        previewParams = emptyMap(),
        methodParams = emptyList(),
      )

    val results = bootstrapper.bootstrap().use { renderer -> renderer.render(screenshot, outputDir) }

    assertEquals(1, results.size)
    val result = results[0]
    assertEquals("non_composable_preview", result.previewId)
    assertEquals("VALIDATION_ERROR", result.error?.status)
    assertTrue(result.error?.message?.contains("must be annotated with @Composable") == true)
  }

  @Test
  fun testRenderMethodWithoutPreviewProducesValidationError() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_screenshots_no_preview").absolutePath
    val screenshot =
      ComposeScreenshot(
        previewId = "no_preview_method",
        methodFQN = "${SamplePreviewTarget::class.java.name}.sampleMethodWithoutAnnotation",
        previewParams = emptyMap(),
        methodParams = emptyList(),
      )

    val results = bootstrapper.bootstrap().use { renderer -> renderer.render(screenshot, outputDir) }

    assertEquals(1, results.size)
    val result = results[0]
    assertEquals("no_preview_method", result.previewId)
    assertEquals("VALIDATION_ERROR", result.error?.status)
    assertTrue(result.error?.message?.contains("No @Preview annotations found") == true)
  }

  @Test
  fun testRenderComposeScreenshotWithMultiPreviewAndBrokenParameterFailsEarlyWithSingleError() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_screenshots_multi_broken_param").absolutePath
    val screenshot =
      ComposeScreenshot(
        previewId = "multi_preview_broken_param",
        methodFQN = "${SamplePreviewTarget::class.java.name}.SampleMultiPreviewWithBrokenPreviewParameter",
        previewParams = emptyMap(),
        methodParams = emptyList(),
      )

    val results = bootstrapper.bootstrap().use { renderer -> renderer.render(screenshot, outputDir) }

    // Even though the method has multiple @Preview annotations (which normally expand to 4 preview images),
    // because @PreviewParameter is validated at the method level, discovery fails fast and only 1 error result is emitted.
    assertEquals("Should emit exactly 1 error result instead of duplicating across previews", 1, results.size)
    val result = results[0]
    assertEquals("multi_preview_broken_param", result.previewId)
    assertNotNull("ScreenshotError should be present for broken @PreviewParameter", result.error)
    assertEquals("VALIDATION_ERROR", result.error?.status)
    assertTrue(result.error?.message?.contains("limit") == true)
  }

  @Test
  fun testBaseConfigurationDefaults_withoutMaterial3InResources_fallsBackToPlatformTheme() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )

    bootstrapper.bootstrap().use { renderer ->
      val config = renderer.baseConfiguration
      // Without Material 3 styles in resources, defaults safely to the built-in platform framework theme.
      assertEquals("@android:style/Theme.Material.Light.NoActionBar", config.theme)
      assertEquals(Wallpaper.GREEN.resourcePath, config.wallpaperPath)
      assertTrue(config.isGestureNav)
      assertTrue(config.isEdgeToEdge)
      assertEquals(FrameworkOverlay.CUTOUT_NONE, config.cutoutOverlay)
      assertEquals(1.0f, config.fontScale, 0.001f)
      assertEquals("medium_phone", config.device?.id)
    }
  }

  @Test
  fun testComposePreviewWithoutDeviceUsesTheDefaultPreviewDeviceLikeAndroidStudio() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )

    bootstrapper.bootstrap().use { renderer ->
      fun deviceIdOf(previewParams: Map<String, String>): String? {
        val configuration = renderer.baseConfiguration.clone()
        ComposeScreenshot("com.example.PreviewKt.preview", emptyList(), previewParams, "com.example.PreviewKt.preview")
          .toPreviewElement(renderer.module)
          .applyToConfiguration(configuration)
        return configuration.device?.id
      }

      // Android Studio renders Compose previews without a device on getDefaultPreviewDevice() (pixel_5), not on the base device.
      assertEquals("pixel_5", deviceIdOf(emptyMap()))
      // Like in Android Studio, a device that can't be found also falls back to the default preview device.
      assertEquals("pixel_5", deviceIdOf(mapOf("device" to "id:unknown_device")))
      assertEquals("tv_1080p", deviceIdOf(mapOf("device" to "id:tv_1080p")))
      // The base configuration, used by layouts and drawables, keeps its default device.
      assertEquals("medium_phone", renderer.baseConfiguration.device?.id)
      // Other preview kinds without a device keep the device of the base configuration.
      val drawableConfiguration = renderer.baseConfiguration.clone()
      DrawableScreenshot(methodFQN = "@android:drawable/sym_def_app_icon", previewId = "sym_def_app_icon")
        .toPreviewElement(renderer.module)
        .applyToConfiguration(drawableConfiguration)
      assertEquals("medium_phone", drawableConfiguration.device?.id)
    }
  }

  @Test
  fun testComposePreviewsKeepTheDefaultThemeWithOrWithoutDevice() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib").absolutePathString()
    val resFolder = tmpFolder.newFolder("res")
    File(resFolder, "values")
      .apply { mkdirs() }
      .resolve("styles.xml")
      .writeText(
        """
        <?xml version="1.0" encoding="utf-8"?>
        <resources>
            <style name="Theme.Material3.DayNight.NoActionBar" parent="" />
        </resources>
        """
          .trimIndent()
      )

    fun assertComposePreviewsUseTheme(bootstrapper: RenderEnvironmentBootstrapper, expectedTheme: String) {
      bootstrapper.bootstrap().use { renderer ->
        for (previewParams in listOf(emptyMap(), mapOf("device" to "id:tv_1080p"))) {
          val configuration = renderer.baseConfiguration.clone()
          ComposeScreenshot("com.example.PreviewKt.preview", emptyList(), previewParams, "com.example.PreviewKt.preview")
            .toPreviewElement(renderer.module)
            .applyToConfiguration(configuration)
          // Applying a device resets the theme to the preferred theme, which must be the default theme of the base configuration.
          assertEquals("Theme of a preview with $previewParams", expectedTheme, configuration.theme)
        }
        assertEquals(expectedTheme, renderer.baseConfiguration.theme)
      }
    }

    assertComposePreviewsUseTheme(
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        resourceDirs = listOf(resFolder.absolutePath),
        namespace = "com.example.test",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath,
      ),
      "@style/Theme.Material3.DayNight.NoActionBar",
    )
    assertComposePreviewsUseTheme(
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath,
      ),
      "@android:style/Theme.Material.Light.NoActionBar",
    )
  }

  @Test
  fun testComposePreviewWithoutDecorationsHasATransparentBackgroundLikeAndroidStudio() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )

    bootstrapper.bootstrap().use { renderer ->
      val composeElement =
        ComposeScreenshot("com.example.PreviewKt.preview", emptyList(), emptyMap(), "com.example.PreviewKt.preview")
          .toPreviewElement(renderer.module)
      val drawableElement =
        DrawableScreenshot(methodFQN = "@android:drawable/sym_def_app_icon", previewId = "sym_def_app_icon")
          .toPreviewElement(renderer.module)

      // Android Studio renders Compose previews with useTransparentRendering = !showDecorations.
      assertTrue(composeElement.usesTransparentBackground(showDecorations = false))
      assertFalse(composeElement.usesTransparentBackground(showDecorations = true))
      // Drawables are always transparent.
      assertTrue(drawableElement.usesTransparentBackground(showDecorations = false))

      // The renderer draws the window background only with decorations, so the areas the preview doesn't draw stay transparent.
      val outputDir = tmpFolder.newFolder("output_transparent_background")
      fun centerAlpha(previewParams: Map<String, String>, renderConfiguration: RenderConfiguration): Int {
        val screenshot =
          object : PreviewScreenshot {
            override val methodFQN = "com.example.BackgroundPreviewKt.preview${previewParams.hashCode()}"
            override val previewParams = previewParams
            override val previewId = "${methodFQN}_screenshot"
            override val previewWrapperFqn: String? = null

            override fun toPreviewElement(module: StandaloneRenderModelModule): ScreenshotPreviewElement {
              val delegate = ComposeScreenshot(methodFQN, emptyList(), previewParams, previewId).toPreviewElement(module)
              return object : ScreenshotPreviewElement, ConfigurablePreviewElement<Unit> by delegate {
                override fun usesTransparentBackground(showDecorations: Boolean) = delegate.usesTransparentBackground(showDecorations)

                override fun resolveXmlLayouts(): Sequence<String> =
                  sequenceOf(
                    """
                    <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
                        android:layout_width="100dp"
                        android:layout_height="50dp" />
                    """
                      .trimIndent()
                  )
              }
            }
          }
        val result = renderer.render(screenshot, outputDir.absolutePath, renderConfiguration).single()
        assertNull(result.error)
        val image = ImageIO.read(File(outputDir, result.imagePath))
        return image.getRGB(image.width / 2, image.height / 2) ushr 24
      }
      assertEquals(0, centerAlpha(emptyMap(), RenderConfiguration()))
      assertEquals(255, centerAlpha(mapOf("showSystemUi" to "true"), RenderConfiguration(allowShowDecorations = true)))
    }
  }

  @Test
  fun testBaseConfigurationDefaults_withMaterial3InResources_usesMaterial3Theme() {
    val resFolder = tmpFolder.newFolder("res")
    val valuesFolder = File(resFolder, "values").apply { mkdirs() }
    File(valuesFolder, "styles.xml")
      .writeText(
        """
        <?xml version="1.0" encoding="utf-8"?>
        <resources>
            <style name="Theme.Material3.DayNight.NoActionBar" parent="" />
        </resources>
        """
          .trimIndent()
      )

    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        resourceDirs = listOf(resFolder.absolutePath),
        namespace = "com.example.test",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )

    bootstrapper.bootstrap().use { renderer ->
      val config = renderer.baseConfiguration
      assertEquals("@style/Theme.Material3.DayNight.NoActionBar", config.theme)
      assertEquals(Wallpaper.GREEN.resourcePath, config.wallpaperPath)
      assertTrue(config.isGestureNav)
      assertTrue(config.isEdgeToEdge)
      assertEquals(FrameworkOverlay.CUTOUT_NONE, config.cutoutOverlay)
      assertEquals(1.0f, config.fontScale, 0.001f)
      assertEquals("medium_phone", config.device?.id)
    }
  }

  @Test
  fun testSaveComponentTreeWritesCompanionJsonAndSerializesResult() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val childInfo =
      ComposeViewInfo(
        sourceLocation = SourceLocationImpl("HomeScreen.kt", 42, 999),
        bounds = PxBounds(10, 20, 110, 70),
        children = emptyList(),
        name = "Button",
      )
    val rootInfo =
      ComposeViewInfo(
        sourceLocation = SourceLocationImpl("HomeScreen.kt", 30, 999),
        bounds = PxBounds(0, 0, 300, 600),
        children = listOf(childInfo),
        name = "Column",
      )
    val outputDir = tmpFolder.newFolder("output_component_tree_test")
    val relativeImagePath = "pkg/Preview_0.png"
    val expectedTreePath = "pkg/Preview_0.json"

    bootstrapper.bootstrap().use { renderer ->
      val saved =
        renderer.saveComponentTree(
          previewId = "preview_id",
          methodFQN = "pkg.Preview",
          displayName = "Preview",
          outputFolderPath = outputDir.absolutePath,
          relativeComponentTreePath = expectedTreePath,
          viewInfos = listOf(rootInfo),
        )
      assertThat(saved).isTrue()
    }

    val expectedTreeFile = Paths.get(outputDir.absolutePath, expectedTreePath)
    assertThat(Files.exists(expectedTreeFile)).isTrue()
    // Verify that NO .bounds.json companion file was created
    val boundsFile = Paths.get(outputDir.absolutePath, "pkg/Preview_0.bounds.json")
    assertThat(Files.exists(boundsFile)).isFalse()

    val parsedTree =
      Files.newBufferedReader(expectedTreeFile, StandardCharsets.UTF_8).use {
        readComponentTreeFromJson(it)
      }
    assertThat(parsedTree.previewId).isEqualTo("preview_id")
    assertThat(parsedTree.methodFQN).isEqualTo("pkg.Preview")
    assertThat(parsedTree.displayName).isEqualTo("Preview")
    assertThat(parsedTree.width).isEqualTo(300)
    assertThat(parsedTree.height).isEqualTo(600)
    assertThat(parsedTree.deviceId).isEqualTo("medium_phone")
    assertThat(parsedTree.fontScale).isEqualTo(1.0f)
    assertThat(parsedTree.components).hasSize(1)
    assertThat(parsedTree.components[0].name).isEqualTo("Column")
    assertThat(parsedTree.components[0].children).hasSize(1)
    assertThat(parsedTree.components[0].children?.get(0)?.name).isEqualTo("Button")

    val screenshotResult =
      PreviewScreenshotResult(
        "preview_id",
        "pkg.Preview",
        relativeImagePath,
        null,
        "Preview",
        listOf(rootInfo),
        expectedTreePath,
      )
    val serializedBytes =
      ByteArrayOutputStream().use { baos ->
        ObjectOutputStream(baos).use { it.writeObject(screenshotResult) }
        baos.toByteArray()
      }
    val deserializedResult =
      ByteArrayInputStream(serializedBytes).use { bais ->
        ObjectInputStream(bais).use {
          it.readObject() as PreviewScreenshotResult
        }
      }
    assertThat(deserializedResult.viewInfos).containsExactly(rootInfo)
    assertThat(deserializedResult.componentTreePath).isEqualTo(expectedTreePath)
  }

  @Test
  fun testRenderScreenshotEndToEndWithComponentTreeAndNoImage() {
    // language=xml
    val xmlLayout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="match_parent"
          android:layout_height="wrap_content"
          android:orientation="vertical" >
          <TextView
              android:layout_width="match_parent"
              android:layout_height="wrap_content"
              android:text="End-to-end component tree!" />
      </LinearLayout>
      """
        .trimIndent()

    val xmlScreenshot =
      object : PreviewScreenshot {
        override val methodFQN = "com.example.XmlPreviewKt.SampleXmlPreview"
        override val previewParams = emptyMap<String, String>()
        override val previewId = "com.example.XmlPreviewKt.SampleXmlPreview_screenshot"
        override val previewWrapperFqn: String? = null

        override fun toPreviewElement(module: StandaloneRenderModelModule): ScreenshotPreviewElement {
          val delegate = ComposeScreenshot(methodFQN, emptyList(), previewParams, previewId).toPreviewElement(module)
          return object : ScreenshotPreviewElement, ConfigurablePreviewElement<Unit> by delegate {
            override fun resolveXmlLayouts(): Sequence<String> = sequenceOf(xmlLayout)
          }
        }
      }

    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_e2e_no_image")
    val results =
      bootstrapper.bootstrap().use { renderer ->
        renderer.render(
          xmlScreenshot,
          outputDir.absolutePath,
          RenderConfiguration(includeComponentTree = true, renderImage = false),
        )
      }

    assertThat(results).hasSize(1)
    val result = results[0]
    assertThat(result.error).isNull()
    assertThat(result.imagePath).isEmpty()
    val expectedRelativeTreePath =
      listOf("com", "example", "XmlPreviewKt", "SampleXmlPreview_screenshot_0.json").joinToString(File.separator)
    assertThat(result.componentTreePath).isEqualTo(expectedRelativeTreePath)

    val pngFile = Paths.get(outputDir.absolutePath, expectedRelativeTreePath.replace(".json", ".png"))
    assertThat(Files.exists(pngFile)).isFalse()

    val treeFile = Paths.get(outputDir.absolutePath, expectedRelativeTreePath)
    assertThat(Files.exists(treeFile)).isTrue()
    val parsedTree = Files.newBufferedReader(treeFile, StandardCharsets.UTF_8).use { readComponentTreeFromJson(it) }
    assertThat(parsedTree.previewId).isEqualTo(xmlScreenshot.previewId)
    assertThat(parsedTree.methodFQN).isEqualTo(xmlScreenshot.methodFQN)
    assertThat(parsedTree.components).isNotEmpty()
    assertThat(parsedTree.components[0].name).isEqualTo("android.widget.LinearLayout")
    assertThat(parsedTree.components[0].children?.get(0)?.semantics?.get("text")).isEqualTo("End-to-end component tree!")
  }

  @Test
  fun testSaveComponentTreeRejectsPathTraversal() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_traversal_check")
    bootstrapper.bootstrap().use { renderer ->
      val saved =
        renderer.saveComponentTree(
          previewId = "preview_id",
          methodFQN = "pkg.Preview",
          displayName = "Preview",
          outputFolderPath = outputDir.absolutePath,
          relativeComponentTreePath = "../escaped.json",
        )
      assertThat(saved).isFalse()
    }
    assertThat(Files.exists(outputDir.toPath().parent.resolve("escaped.json"))).isFalse()
  }

  @Test
  fun testRenderScreenshotPreservesSpacesInPreviewId() {
    // language=xml
    val xmlLayout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="match_parent"
          android:layout_height="wrap_content"
          android:orientation="vertical" >
          <TextView
              android:layout_width="match_parent"
              android:layout_height="wrap_content"
              android:text="Tile preview with spaces" />
      </LinearLayout>
      """
        .trimIndent()

    val xmlScreenshot =
      object : PreviewScreenshot {
        override val methodFQN = "com.example.TilePreviewKt.simpleTilePreview"
        override val previewParams = emptyMap<String, String>()
        override val previewId = "com.example.TilePreviewKt.simpleTilePreview_simple tile_7cfb9daa"
        override val previewWrapperFqn: String? = null

        override fun toPreviewElement(module: StandaloneRenderModelModule): ScreenshotPreviewElement {
          val delegate = ComposeScreenshot(methodFQN, emptyList(), previewParams, previewId).toPreviewElement(module)
          return object : ScreenshotPreviewElement, ConfigurablePreviewElement<Unit> by delegate {
            override fun resolveXmlLayouts(): Sequence<String> = sequenceOf(xmlLayout)
          }
        }
      }

    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_spaces_in_preview_id")
    val results =
      bootstrapper.bootstrap().use { renderer ->
        renderer.render(
          xmlScreenshot,
          outputDir.absolutePath,
          RenderConfiguration(includeComponentTree = true, renderImage = true),
        )
      }

    assertThat(results).hasSize(1)
    val result = results[0]
    assertThat(result.error).isNull()
    val expectedRelativeImagePath =
      listOf("com", "example", "TilePreviewKt", "simpleTilePreview_simple tile_7cfb9daa_0.png").joinToString(File.separator)
    val expectedRelativeTreePath =
      listOf("com", "example", "TilePreviewKt", "simpleTilePreview_simple tile_7cfb9daa_0.json").joinToString(File.separator)
    assertThat(result.imagePath).isEqualTo(expectedRelativeImagePath)
    assertThat(result.componentTreePath).isEqualTo(expectedRelativeTreePath)
    assertThat(Files.exists(Paths.get(outputDir.absolutePath, expectedRelativeImagePath))).isTrue()
    assertThat(Files.exists(Paths.get(outputDir.absolutePath, expectedRelativeTreePath))).isTrue()
  }

  @Test
  fun testBinaryCompatibilityOverloadsExist() {
    assertNotNull(Renderer::class.java.getMethod("render", PreviewScreenshot::class.java, String::class.java))
    assertNotNull(
      Renderer::class.java.getMethod("render", PreviewScreenshot::class.java, String::class.java, RenderConfiguration::class.java)
    )
    assertNotNull(Renderer::class.java.getMethod("renderResolvedLayouts", RenderRequest::class.java))
    assertNotNull(Renderer::class.java.getMethod("renderResolvedLayouts", RenderRequest::class.java, Boolean::class.javaPrimitiveType))
    assertNotNull(
      Renderer::class
        .java
        .getMethod(
          "renderResolvedLayouts\$default",
          Renderer::class.java,
          RenderRequest::class.java,
          Boolean::class.javaPrimitiveType,
          Int::class.javaPrimitiveType,
          Any::class.java,
        )
    )
    assertNotNull(
      RenderEnvironmentBootstrapper::class
        .java
        .getConstructor(
          String::class.java,
          String::class.java,
          String::class.java,
          List::class.java,
          List::class.java,
          String::class.java,
          List::class.java,
          List::class.java,
        )
    )
  }

  @Test
  fun testRenderReturnsErrorWhenPreviewElementCreationFails() {
    val result =
      renderFailingScreenshot(
        FailingPreviewScreenshot(methodFQN = "com.example.BrokenKt.BrokenPreview", previewId = "com.example.BrokenKt.BrokenPreview") {
          IllegalStateException("Cannot create preview element")
        }
      )

    assertEquals("com.example.BrokenKt.BrokenPreview", result.previewId)
    assertEquals("com${File.separator}example${File.separator}BrokenKt${File.separator}BrokenPreview_0.png", result.imagePath)
    assertNotNull(result.error)
    assertTrue(result.error?.message?.contains("Cannot create preview element") == true)
  }

  @Test
  fun testRenderReturnsErrorWhenPreviewElementCreationThrowsError() {
    val result =
      renderFailingScreenshot(
        FailingPreviewScreenshot(methodFQN = "com.example.BrokenKt.BrokenPreview", previewId = "com.example.BrokenKt.BrokenPreview") {
          NoClassDefFoundError("com/example/MissingClass")
        }
      )

    assertEquals("com.example.BrokenKt.BrokenPreview", result.previewId)
    assertNotNull(result.error)
    assertTrue(result.error?.message?.contains("com/example/MissingClass") == true)
  }

  @Test
  fun testRenderExecutingCallbacks_excludesRenderTimeFromTimeoutAndRunsSecondRoundForHandlerWorkPostedDuringRender() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val simulatedRenderNanos = AtomicLong(0L)
    val simulatedRenderClockKey = "com.android.tools.render.test.simulatedRenderNanos.handler"
    System.getProperties()[simulatedRenderClockKey] = simulatedRenderNanos
    try {
      val handlerViewDir =
        compileCustomView(
          "com.example",
          "SlowDrawHandlerTextView",
          """
          package com.example;
          import android.content.Context;
          import android.graphics.Canvas;
          import android.util.AttributeSet;
          import android.widget.TextView;
          import java.util.concurrent.TimeUnit;
          import java.util.concurrent.atomic.AtomicLong;
          public class SlowDrawHandlerTextView extends TextView {
            private int drawCount = 0;
            public SlowDrawHandlerTextView(Context context, AttributeSet attrs) {
              super(context, attrs);
              setText("Initial");
            }
            @Override
            protected void onDraw(Canvas canvas) {
              super.onDraw(canvas);
              drawCount++;
              // renderTask.inflate() does not draw, so drawCount == 1 is Round 1's renderTask.render().
              if (drawCount == 1) {
                AtomicLong clock = (AtomicLong) System.getProperties().get("$simulatedRenderClockKey");
                clock.addAndGet(TimeUnit.SECONDS.toNanos(10));
                post(() -> setText("Updated by Handler in round 2"));
              }
            }
          }
          """
            .trimIndent(),
        )
      // language=xml
      val handlerXmlLayout =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:orientation="vertical" >
            <com.example.SlowDrawHandlerTextView
                android:layout_width="match_parent"
                android:layout_height="wrap_content" />
        </LinearLayout>
        """
          .trimIndent()

      val bootstrapper =
        RenderEnvironmentBootstrapper(
          fontsPath = null,
          resourceApkPath = null,
          namespace = "com.example",
          classPath = emptyList(),
          projectClassPath = listOf(handlerViewDir.absolutePath),
          layoutlibPath = layoutlibPath.absolutePathString(),
        )
      val outputDir = tmpFolder.newFolder("output_handler_round2")
      val results =
        bootstrapper.bootstrap().use { renderer ->
          // Generous 5s wall-clock budget for callback steps, while onDraw advances nanoTime by 10s during round 1's render().
          renderer.callbackRunner.callbacksTimeoutMs = 5_000L
          renderer.callbackRunner.nanoTime = { System.nanoTime() + simulatedRenderNanos.get() }
          renderer.render(
            xmlPreviewScreenshot("com.example.PreviewKt.HandlerRound2", handlerXmlLayout),
            outputDir.absolutePath,
            RenderConfiguration(includeComponentTree = true, renderImage = true),
          )
        }

      assertThat(results).hasSize(1)
      val handlerResult = results[0]
      assertThat(handlerResult.error).isNull()
      val handlerTreeFile = Paths.get(outputDir.absolutePath, handlerResult.componentTreePath!!)
      val parsedHandlerTree = Files.newBufferedReader(handlerTreeFile, StandardCharsets.UTF_8).use { readComponentTreeFromJson(it) }
      assertThat(parsedHandlerTree.components[0].children?.get(0)?.semantics?.get("text")).isEqualTo("Updated by Handler in round 2")
    } finally {
      System.getProperties().remove(simulatedRenderClockKey)
    }
  }

  @Test
  fun testRenderExecutingCallbacks_excludesRenderTimeFromTimeoutForInfiniteChoreographerAnimationAcrossTwoRounds() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val simulatedRenderNanos = AtomicLong(0L)
    val simulatedRenderClockKey = "com.android.tools.render.test.simulatedRenderNanos.infiniteAnim"
    System.getProperties()[simulatedRenderClockKey] = simulatedRenderNanos
    try {
      val infiniteAnimViewDir =
        compileCustomView(
          "com.example",
          "SlowDrawInfiniteAnimationTextView",
          """
          package com.example;
          import android.content.Context;
          import android.graphics.Canvas;
          import android.util.AttributeSet;
          import android.view.Choreographer;
          import android.widget.TextView;
          import java.util.concurrent.TimeUnit;
          import java.util.concurrent.atomic.AtomicLong;
          public class SlowDrawInfiniteAnimationTextView extends TextView implements Choreographer.FrameCallback {
            private boolean started = false;
            private int drawCount = 0;
            private int frameCount = 0;
            public SlowDrawInfiniteAnimationTextView(Context context, AttributeSet attrs) {
              super(context, attrs);
              setText("Initial");
            }
            @Override
            protected void onAttachedToWindow() {
              super.onAttachedToWindow();
              if (!started) {
                started = true;
                Choreographer.getInstance().postFrameCallbackDelayed(this, 1);
              }
            }
            @Override
            public void doFrame(long frameTimeNanos) {
              frameCount++;
              setText("Frame " + frameCount);
              Choreographer.getInstance().postFrameCallbackDelayed(this, 1);
            }
            @Override
            protected void onDraw(Canvas canvas) {
              super.onDraw(canvas);
              drawCount++;
              // renderTask.inflate() does not draw, so drawCount == 1 is Round 1's renderTask.render()
              // after 10 animation frames.
              if (drawCount == 1) {
                AtomicLong clock = (AtomicLong) System.getProperties().get("$simulatedRenderClockKey");
                clock.addAndGet(TimeUnit.SECONDS.toNanos(10));
              }
            }
          }
          """
            .trimIndent(),
        )
      // language=xml
      val infiniteAnimXmlLayout =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:orientation="vertical" >
            <com.example.SlowDrawInfiniteAnimationTextView
                android:layout_width="match_parent"
                android:layout_height="wrap_content" />
        </LinearLayout>
        """
          .trimIndent()

      val bootstrapper =
        RenderEnvironmentBootstrapper(
          fontsPath = null,
          resourceApkPath = null,
          namespace = "com.example",
          classPath = emptyList(),
          projectClassPath = listOf(infiniteAnimViewDir.absolutePath),
          layoutlibPath = layoutlibPath.absolutePathString(),
        )
      val outputDir = tmpFolder.newFolder("output_infinite_anim_round2")
      val results =
        bootstrapper.bootstrap().use { renderer ->
          // Generous 5s wall-clock budget for callback steps, while onDraw advances nanoTime by 10s during round 1's render().
          renderer.callbackRunner.callbacksTimeoutMs = 5_000L
          renderer.callbackRunner.nanoTime = { System.nanoTime() + simulatedRenderNanos.get() }
          renderer.render(
            xmlPreviewScreenshot("com.example.PreviewKt.InfiniteAnimRound2", infiniteAnimXmlLayout),
            outputDir.absolutePath,
            RenderConfiguration(includeComponentTree = true, renderImage = true),
          )
        }

      assertThat(results).hasSize(1)
      val infiniteAnimResult = results[0]
      assertThat(infiniteAnimResult.error).isNull()
      val infiniteAnimTreeFile = Paths.get(outputDir.absolutePath, infiniteAnimResult.componentTreePath!!)
      val parsedInfiniteAnimTree =
        Files.newBufferedReader(infiniteAnimTreeFile, StandardCharsets.UTF_8).use { readComponentTreeFromJson(it) }
      val expectedTotalFrames = CALLBACK_EXECUTIONS_PER_ROUND * CALLBACK_ROUNDS
      assertThat(parsedInfiniteAnimTree.components[0].children?.get(0)?.semantics?.get("text")).isEqualTo("Frame $expectedTotalFrames")
    } finally {
      System.getProperties().remove(simulatedRenderClockKey)
    }
  }

  @Test
  fun testRenderExecutingCallbacks_runsSecondRoundForChoreographerCallbackPostedDuringRender() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val customViewDir =
      compileCustomView(
        "com.example",
        "ChoreographerDrawTextView",
        """
        package com.example;
        import android.content.Context;
        import android.graphics.Canvas;
        import android.util.AttributeSet;
        import android.view.Choreographer;
        import android.widget.TextView;
        public class ChoreographerDrawTextView extends TextView {
          private int drawCount = 0;
          public ChoreographerDrawTextView(Context context, AttributeSet attrs) {
            super(context, attrs);
            setText("Initial");
          }
          @Override
          protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            drawCount++;
            // renderTask.inflate() does not draw, so drawCount == 1 is Round 1's renderTask.render().
            if (drawCount == 1) {
              Choreographer.getInstance().postFrameCallback(frameTimeNanos -> setText("Updated by Choreographer in round 2"));
            }
          }
        }
        """
          .trimIndent(),
      )
    // language=xml
    val xmlLayout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="match_parent"
          android:layout_height="wrap_content"
          android:orientation="vertical" >
          <com.example.ChoreographerDrawTextView
              android:layout_width="match_parent"
              android:layout_height="wrap_content" />
      </LinearLayout>
      """
        .trimIndent()

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "com.example",
        classPath = emptyList(),
        projectClassPath = listOf(customViewDir.absolutePath),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_choreographer_round2")
    val results =
      bootstrapper.bootstrap().use { renderer ->
        renderer.render(
          xmlPreviewScreenshot("com.example.PreviewKt.ChoreographerRound2", xmlLayout),
          outputDir.absolutePath,
          RenderConfiguration(includeComponentTree = true, renderImage = true),
        )
      }

    assertThat(results).hasSize(1)
    val result = results[0]
    assertThat(result.error).isNull()
    val treeFile = Paths.get(outputDir.absolutePath, result.componentTreePath!!)
    val parsedTree = Files.newBufferedReader(treeFile, StandardCharsets.UTF_8).use { readComponentTreeFromJson(it) }
    assertThat(parsedTree.components[0].children?.get(0)?.semantics?.get("text")).isEqualTo("Updated by Choreographer in round 2")
  }

  @Test
  fun testPlainRenderRequest_doesNotExecuteCallbacksAndRestoresRenderThreadUncaughtExceptionHandler() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val customViewDir =
      compileCustomView(
        "com.example",
        "AttachCallbackTextView",
        """
        package com.example;
        import android.content.Context;
        import android.util.AttributeSet;
        import android.view.Choreographer;
        import android.widget.TextView;
        public class AttachCallbackTextView extends TextView {
          public AttachCallbackTextView(Context context, AttributeSet attrs) {
            super(context, attrs);
            setText("Initial");
          }
          @Override
          protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            post(() -> setText("Updated by callback"));
            Choreographer.getInstance().postFrameCallback(frameTimeNanos -> setText("Updated by callback"));
          }
        }
        """
          .trimIndent(),
      )
    // language=xml
    val xmlLayout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="match_parent"
          android:layout_height="wrap_content"
          android:orientation="vertical" >
          <com.example.AttachCallbackTextView
              android:layout_width="match_parent"
              android:layout_height="wrap_content" />
      </LinearLayout>
      """
        .trimIndent()

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "com.example",
        classPath = emptyList(),
        projectClassPath = listOf(customViewDir.absolutePath),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_plain_vs_preview")
    val inflateOnlyOutputDir = tmpFolder.newFolder("output_preview_inflate_only")
    bootstrapper.bootstrap().use { renderer ->
      val executor = RenderService.getRenderAsyncActionExecutor()
      val handlerBefore = executor.runAsyncAction(Callable { Thread.currentThread().uncaughtExceptionHandler }).get(10, TimeUnit.SECONDS)

      // 1. Plain RenderRequest must render once without executing layoutlib callbacks.
      val plainRequest = RenderRequest(configurationModifier = {}, xmlLayoutsProvider = { sequenceOf(xmlLayout) })
      val (plainConfig, plainResult) = renderer.render(plainRequest, renderImage = true).single()
      try {
        assertThat(plainResult.renderResult.status).isEqualTo(Result.Status.SUCCESS)
        val plainTree =
          ComponentTreeExtractor.extract(
            previewId = "plain",
            methodFQN = "com.example.Plain",
            displayName = null,
            config = plainConfig,
            renderResult = plainResult,
            viewInfos = emptyList(),
          )
        assertThat(plainTree.components[0].children?.get(0)?.semantics?.get("text")).isEqualTo("Initial")
      } finally {
        Disposer.dispose(plainResult)
      }

      // 2. Preview rendering in component-tree-only mode (renderImage = false) only inflates without executing layoutlib callbacks.
      val inflateOnlyResults =
        renderer.render(
          xmlPreviewScreenshot("com.example.PreviewKt.AttachCallbackInflateOnly", xmlLayout),
          inflateOnlyOutputDir.absolutePath,
          RenderConfiguration(includeComponentTree = true, renderImage = false),
        )
      assertThat(inflateOnlyResults).hasSize(1)
      assertThat(inflateOnlyResults[0].error).isNull()
      assertThat(inflateOnlyResults[0].imagePath).isEmpty()
      val inflateOnlyTreeFile = Paths.get(inflateOnlyOutputDir.absolutePath, inflateOnlyResults[0].componentTreePath!!)
      val parsedInflateOnlyTree = Files.newBufferedReader(inflateOnlyTreeFile, StandardCharsets.UTF_8).use { readComponentTreeFromJson(it) }
      assertThat(parsedInflateOnlyTree.components[0].children?.get(0)?.semantics?.get("text")).isEqualTo("Initial")

      // 3. Preview rendering with renderImage = true executes callbacks and restores the render thread's uncaughtExceptionHandler
      // afterwards.
      val previewResults =
        renderer.render(
          xmlPreviewScreenshot("com.example.PreviewKt.AttachCallback", xmlLayout),
          outputDir.absolutePath,
          RenderConfiguration(includeComponentTree = true, renderImage = true),
        )
      assertThat(previewResults).hasSize(1)
      assertThat(previewResults[0].error).isNull()
      val previewTreeFile = Paths.get(outputDir.absolutePath, previewResults[0].componentTreePath!!)
      val parsedPreviewTree = Files.newBufferedReader(previewTreeFile, StandardCharsets.UTF_8).use { readComponentTreeFromJson(it) }
      assertThat(parsedPreviewTree.components[0].children?.get(0)?.semantics?.get("text")).isEqualTo("Updated by callback")

      val handlerAfter = executor.runAsyncAction(Callable { Thread.currentThread().uncaughtExceptionHandler }).get(10, TimeUnit.SECONDS)
      assertSame(handlerBefore, handlerAfter)
    }
  }

  @Test
  fun testPoisonedRenderThread_failsRemainingPreviewsFastNamesCulpritWithDisplayNameAndRecoversAfterRefreshClassPath() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val blockLatch = CountDownLatch(1)
    val latchKey = "com.android.tools.render.test.poisonLatch"
    System.getProperties()[latchKey] = blockLatch
    try {
      val blockingViewDir =
        compileCustomView(
          "com.example",
          "BlockingCallbackTextView",
          """
          package com.example;
          import android.content.Context;
          import android.util.AttributeSet;
          import android.widget.TextView;
          import java.util.concurrent.CountDownLatch;
          import java.util.concurrent.TimeUnit;
          public class BlockingCallbackTextView extends TextView {
            public BlockingCallbackTextView(Context context, AttributeSet attrs) {
              super(context, attrs);
              setText("Initial");
            }
            @Override
            protected void onAttachedToWindow() {
              super.onAttachedToWindow();
              post(() -> {
                CountDownLatch latch = (CountDownLatch) System.getProperties().get("$latchKey");
                long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                while (latch.getCount() > 0 && System.nanoTime() < deadlineNanos) {
                  try {
                    latch.await(50, TimeUnit.MILLISECONDS);
                  } catch (InterruptedException ignored) {
                    // Ignore RenderTask's 500ms per-step interruption to simulate non-interruptible main-thread work.
                  }
                }
              });
            }
          }
          """
            .trimIndent(),
        )
      // language=xml
      val blockingXmlLayout =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:orientation="vertical" >
            <com.example.BlockingCallbackTextView
                android:layout_width="match_parent"
                android:layout_height="wrap_content" />
        </LinearLayout>
        """
          .trimIndent()
      // language=xml
      val simpleXmlLayout =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:orientation="vertical" >
            <TextView
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:text="After" />
        </LinearLayout>
        """
          .trimIndent()

      val bootstrapper =
        RenderEnvironmentBootstrapper(
          fontsPath = null,
          resourceApkPath = null,
          namespace = "com.example",
          classPath = emptyList(),
          projectClassPath = listOf(blockingViewDir.absolutePath),
          layoutlibPath = layoutlibPath.absolutePathString(),
        )
      val outputDir = tmpFolder.newFolder("output_poisoned_thread")
      bootstrapper.bootstrap().use { renderer ->
        try {
          renderer.callbackRunner.callbacksTimeoutMs = 150L
          renderer.callbackRunner.renderThreadRecoveryTimeoutMs = 100L

          val culpritResult =
            renderer.render(
              xmlPreviewScreenshot(
                fqn = "com.example.PreviewKt.BlockingPreview",
                xmlLayout = blockingXmlLayout,
                displayName = "param <0> & 1",
              ),
              outputDir.absolutePath,
            )
          val afterResult1 =
            renderer.render(
              xmlPreviewScreenshot("com.example.PreviewKt.AfterPreview1", simpleXmlLayout),
              outputDir.absolutePath,
            )
          val afterResult2 =
            renderer.render(
              xmlPreviewScreenshot("com.example.PreviewKt.AfterPreview2", simpleXmlLayout),
              outputDir.absolutePath,
            )

          assertThat(culpritResult).hasSize(1)
          assertThat(culpritResult[0].error).isNotNull()
          assertThat(culpritResult[0].error!!.problems.map { it.html }.joinToString("\n")).contains("did not complete within 150ms")

          // When previewId starts with methodFQN, previewId is used directly without repeating methodFQN, followed by [displayName],
          // with XML/HTML entities (< and &) escaped by RenderLogger.error -> HtmlBuilder.add.
          val expectedCulpritName = "com.example.PreviewKt.BlockingPreview_screenshot [param &lt;0> &amp; 1]"
          assertThat(afterResult1).hasSize(1)
          assertThat(afterResult1[0].error).isNotNull()
          assertThat(afterResult1[0].error!!.problems.map { it.html }.joinToString("\n")).contains(expectedCulpritName)

          assertThat(afterResult2).hasSize(1)
          assertThat(afterResult2[0].error).isNotNull()
          assertThat(afterResult2[0].error!!.problems.map { it.html }.joinToString("\n")).contains(expectedCulpritName)

          // Release the blocked render thread and verify that once the uncancelled pendingProbe completes on the render thread, the next
          // preview in the SAME batch recovers automatically even before refreshClassPath() is called.
          blockLatch.countDown()
          RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS)

          val recoveredInBatchResult =
            renderer.render(
              xmlPreviewScreenshot("com.example.PreviewKt.RecoveredInBatch", simpleXmlLayout),
              outputDir.absolutePath,
              RenderConfiguration(includeComponentTree = true, renderImage = true),
            )
          assertThat(recoveredInBatchResult).hasSize(1)
          assertThat(recoveredInBatchResult[0].error).isNull()

          // Also verify previewName formatting when previewId does not start with methodFQN ("methodFQN (previewId) [displayName]") and
          // recovery after refreshClassPath().
          val secondLatch = CountDownLatch(1)
          System.getProperties()[latchKey] = secondLatch
          try {
            val customIdCulprit =
              renderer.render(
                xmlPreviewScreenshot(
                  fqn = "com.example.PreviewKt.BlockingPreview",
                  xmlLayout = blockingXmlLayout,
                  previewId = "custom_preview_id",
                  displayName = "param 1",
                ),
                outputDir.absolutePath,
              )
            assertThat(customIdCulprit).hasSize(1)
            assertThat(customIdCulprit[0].error).isNotNull()

            val afterCustomId =
              renderer.render(
                xmlPreviewScreenshot("com.example.PreviewKt.AfterCustomId", simpleXmlLayout),
                outputDir.absolutePath,
              )
            assertThat(afterCustomId).hasSize(1)
            assertThat(afterCustomId[0].error).isNotNull()
            assertThat(afterCustomId[0].error!!.problems.map { it.html }.joinToString("\n"))
              .contains("com.example.PreviewKt.BlockingPreview (custom_preview_id) [param 1]")

            renderer.refreshClassPath(emptyList(), listOf(blockingViewDir.absolutePath))
            secondLatch.countDown()
            RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS)

            val recoveredAfterRefreshResult =
              renderer.render(
                xmlPreviewScreenshot("com.example.PreviewKt.AfterRefresh", simpleXmlLayout),
                outputDir.absolutePath,
                RenderConfiguration(includeComponentTree = true, renderImage = true),
              )
            assertThat(recoveredAfterRefreshResult).hasSize(1)
            assertThat(recoveredAfterRefreshResult[0].error).isNull()
          } finally {
            secondLatch.countDown()
          }
        } finally {
          blockLatch.countDown()
          runCatching { RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS) }
        }
      }
    } finally {
      blockLatch.countDown()
      System.getProperties().remove(latchKey)
      runCatching { RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS) }
    }
  }

  @Test
  fun testReleaseRender_disposesComposeViewAdapterAndClearsDispatcherWorkEvenWhenRenderFailsOrNoAdapterRecorded() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val simulatedClockNanos = AtomicLong(0L)
    val disposedAdapters = AtomicInteger(0)
    val leakedTasksEnqueued = AtomicInteger(0)
    val leakedTasksExecuted = AtomicInteger(0)
    val disposedBeforeHealthyInflate = AtomicInteger(-1)
    val queuedBeforeHealthyInflate = AtomicInteger(-1)
    val lastDispatcherClassLoader = AtomicReference<ClassLoader?>(null)
    val renderThreadEvents = java.util.Collections.synchronizedList(mutableListOf<String>())
    val clockKey = "com.android.tools.render.test.releaseRenderClockNanos"
    val disposedKey = "com.android.tools.render.test.disposedAdapters"
    val enqueuedKey = "com.android.tools.render.test.leakedTasksEnqueued"
    val leakedKey = "com.android.tools.render.test.leakedTasksExecuted"
    val disposedAtInflateKey = "com.android.tools.render.test.disposedBeforeHealthyInflate"
    val queuedAtInflateKey = "com.android.tools.render.test.queuedBeforeHealthyInflate"
    val classLoaderKey = "com.android.tools.render.test.lastDispatcherClassLoader"
    val eventsKey = "com.android.tools.render.test.renderThreadEvents"
    System.getProperties()[clockKey] = simulatedClockNanos
    System.getProperties()[disposedKey] = disposedAdapters
    System.getProperties()[enqueuedKey] = leakedTasksEnqueued
    System.getProperties()[leakedKey] = leakedTasksExecuted
    System.getProperties()[disposedAtInflateKey] = disposedBeforeHealthyInflate
    System.getProperties()[queuedAtInflateKey] = queuedBeforeHealthyInflate
    System.getProperties()[classLoaderKey] = lastDispatcherClassLoader
    System.getProperties()[eventsKey] = renderThreadEvents
    try {
      val customDir =
        compileCustomClasses(
          Triple(
            "androidx.compose.ui.platform",
            "AndroidUiDispatcher",
            """
            package androidx.compose.ui.platform;
            import android.os.Handler;
            import android.os.Looper;
            import java.util.ArrayList;
            import java.util.List;
            import java.util.concurrent.atomic.AtomicInteger;
            import java.util.concurrent.atomic.AtomicReference;
            public class AndroidUiDispatcher {
              public static final class MainLazy {
                private AndroidUiDispatcher value;
                public synchronized boolean isInitialized() {
                  return value != null;
                }
                public synchronized Object getValue() {
                  if (value == null) {
                    value = new AndroidUiDispatcher();
                  }
                  return value;
                }
              }
              public static final MainLazy Main${'$'}delegate = new MainLazy();
              public static AndroidUiDispatcher getMain() {
                @SuppressWarnings("unchecked")
                AtomicReference<ClassLoader> ref =
                    (AtomicReference<ClassLoader>) System.getProperties().get("$classLoaderKey");
                if (ref != null) {
                  ref.set(AndroidUiDispatcher.class.getClassLoader());
                }
                return (AndroidUiDispatcher) Main${'$'}delegate.getValue();
              }
              public final Object lock = new Object();
              public boolean scheduledTrampolineDispatch = false;
              public boolean scheduledFrameDispatch = false;
              public final List<Runnable> toRunTrampolined = new ArrayList<>();
              public final List<Object> toRunOnFrame = new ArrayList<>();
              public final Handler handler = new Handler(Looper.getMainLooper());
              public final Runnable dispatchCallback = new Runnable() {
                @Override
                public void run() {
                  List<Runnable> batch;
                  synchronized (lock) {
                    scheduledTrampolineDispatch = false;
                    if (toRunTrampolined.isEmpty()) return;
                    batch = new ArrayList<>(toRunTrampolined);
                    toRunTrampolined.clear();
                  }
                  for (Runnable task : batch) {
                    task.run();
                  }
                }
              };
              public void dispatch(Object context, Runnable block) {
                synchronized (lock) {
                  toRunTrampolined.add(block);
                  if (!scheduledTrampolineDispatch) {
                    scheduledTrampolineDispatch = true;
                    handler.post(dispatchCallback);
                  }
                }
              }
              public void enqueueLeakedWork(Runnable block) {
                synchronized (lock) {
                  AtomicInteger enqueued = (AtomicInteger) System.getProperties().get("$enqueuedKey");
                  if (enqueued != null) {
                    enqueued.incrementAndGet();
                  }
                  toRunTrampolined.add(block);
                  scheduledTrampolineDispatch = true;
                  scheduledFrameDispatch = true;
                }
              }
              public int queuedCount() {
                synchronized (lock) {
                  return toRunTrampolined.size() + toRunOnFrame.size();
                }
              }
            }
            """
              .trimIndent(),
          ),
          Triple(
            "androidx.compose.ui.tooling",
            "ComposeViewAdapter",
            """
            package androidx.compose.ui.tooling;
            import android.content.Context;
            import android.graphics.Canvas;
            import android.util.AttributeSet;
            import android.widget.TextView;
            import androidx.compose.ui.platform.AndroidUiDispatcher;
            import java.util.List;
            import java.util.concurrent.TimeUnit;
            import java.util.concurrent.atomic.AtomicInteger;
            import java.util.concurrent.atomic.AtomicLong;
            public class ComposeViewAdapter extends TextView {
              private boolean attachedOnce = false;
              private boolean postedRound1 = false;
              private boolean leakedInRound1 = false;
              public ComposeViewAdapter(Context context, AttributeSet attrs) {
                super(context, attrs);
                setText("Initial");
              }
              @Override
              protected void onAttachedToWindow() {
                super.onAttachedToWindow();
                if (attachedOnce) return;
                attachedOnce = true;
                Object tag = getTag();
                if ("timeout_before_render".equals(tag)) {
                  // Touch AndroidUiDispatcher.getMain() during inflation, then in Round 1's first callback step enqueue leaked work
                  // and advance the simulated clock past callbacksTimeoutMs so renderExecutingCallbacks returns before session.render()
                  // is ever called.
                  AndroidUiDispatcher.getMain();
                  post(() -> {
                    @SuppressWarnings("unchecked")
                    List<String> events = (List<String>) System.getProperties().get("$eventsKey");
                    Thread current = Thread.currentThread();
                    boolean scopedHandlerInstalled = current.getUncaughtExceptionHandler() != current.getThreadGroup();
                    events.add("timeout_callback_scoped_handler=" + scopedHandlerInstalled);
                    AtomicInteger leaked = (AtomicInteger) System.getProperties().get("$leakedKey");
                    AndroidUiDispatcher.getMain().enqueueLeakedWork(leaked::incrementAndGet);
                    AtomicLong clock = (AtomicLong) System.getProperties().get("$clockKey");
                    clock.addAndGet(TimeUnit.SECONDS.toNanos(10));
                  });
                } else if ("fail_on_draw".equals(tag)) {
                  @SuppressWarnings("unchecked")
                  List<String> events = (List<String>) System.getProperties().get("$eventsKey");
                  AtomicInteger disposed = (AtomicInteger) System.getProperties().get("$disposedKey");
                  events.add(
                      "fail_on_draw_inflate_disposed="
                          + disposed.get()
                          + ",queued="
                          + AndroidUiDispatcher.getMain().queuedCount());
                } else if ("healthy".equals(tag)) {
                  @SuppressWarnings("unchecked")
                  List<String> events = (List<String>) System.getProperties().get("$eventsKey");
                  events.add("healthy_inflate");
                  AtomicInteger disposed = (AtomicInteger) System.getProperties().get("$disposedKey");
                  AtomicInteger disposedAtInflate = (AtomicInteger) System.getProperties().get("$disposedAtInflateKey");
                  AtomicInteger queuedAtInflate = (AtomicInteger) System.getProperties().get("$queuedAtInflateKey");
                  disposedAtInflate.compareAndSet(-1, disposed.get());
                  queuedAtInflate.compareAndSet(-1, AndroidUiDispatcher.getMain().queuedCount());
                  AndroidUiDispatcher.getMain().dispatch(null, () -> setText("ComposeViewAdapter effect ran"));
                }
              }
              @Override
              protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                if ("fail_on_draw".equals(getTag())) {
                  if (!"Round 1".equals(getText().toString())) {
                    if (!postedRound1) {
                      postedRound1 = true;
                      post(() -> setText("Round 1"));
                    }
                  } else {
                    if (!leakedInRound1) {
                      leakedInRound1 = true;
                      AtomicInteger leaked = (AtomicInteger) System.getProperties().get("$leakedKey");
                      AndroidUiDispatcher.getMain().enqueueLeakedWork(leaked::incrementAndGet);
                    }
                    throw new RuntimeException("Simulated onDraw failure in ComposeViewAdapter");
                  }
                }
              }
              public void dispose() {
                if ("timeout_before_render".equals(getTag())) {
                  @SuppressWarnings("unchecked")
                  List<String> events = (List<String>) System.getProperties().get("$eventsKey");
                  Thread current = Thread.currentThread();
                  boolean handlerRestoredBeforeDispose = current.getUncaughtExceptionHandler() == current.getThreadGroup();
                  events.add("timeout_adapter_dispose_handler_restored=" + handlerRestoredBeforeDispose);
                }
                AtomicInteger disposed = (AtomicInteger) System.getProperties().get("$disposedKey");
                disposed.incrementAndGet();
              }
            }
            """
              .trimIndent(),
          ),
          Triple(
            "com.example",
            "PlainDispatcherLeakingTextView",
            """
            package com.example;
            import android.content.Context;
            import android.graphics.Canvas;
            import android.util.AttributeSet;
            import android.widget.TextView;
            import androidx.compose.ui.platform.AndroidUiDispatcher;
            import java.util.concurrent.atomic.AtomicInteger;
            public class PlainDispatcherLeakingTextView extends TextView {
              private boolean postedRound1 = false;
              private boolean leakedInRound1 = false;
              public PlainDispatcherLeakingTextView(Context context, AttributeSet attrs) {
                super(context, attrs);
                setText("Initial");
              }
              @Override
              protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                if (!"Round 1".equals(getText().toString())) {
                  if (!postedRound1) {
                    postedRound1 = true;
                    post(() -> setText("Round 1"));
                  }
                } else {
                  if (!leakedInRound1) {
                    leakedInRound1 = true;
                    AtomicInteger leaked = (AtomicInteger) System.getProperties().get("$leakedKey");
                    AndroidUiDispatcher.getMain().enqueueLeakedWork(leaked::incrementAndGet);
                  }
                  throw new RuntimeException("Simulated onDraw failure in PlainDispatcherLeakingTextView");
                }
              }
            }
            """
              .trimIndent(),
          ),
        )

      // language=xml
      val timeoutBeforeRenderLayout =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:orientation="vertical" >
            <androidx.compose.ui.tooling.ComposeViewAdapter
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:tag="timeout_before_render" />
        </LinearLayout>
        """
          .trimIndent()
      // language=xml
      val failingAdapterLayout =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:orientation="vertical" >
            <androidx.compose.ui.tooling.ComposeViewAdapter
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:tag="fail_on_draw" />
        </LinearLayout>
        """
          .trimIndent()
      // language=xml
      val failingPlainViewLayout =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:orientation="vertical" >
            <com.example.PlainDispatcherLeakingTextView
                android:layout_width="match_parent"
                android:layout_height="wrap_content" />
        </LinearLayout>
        """
          .trimIndent()
      // language=xml
      val healthyAdapterLayout =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:orientation="vertical" >
            <androidx.compose.ui.tooling.ComposeViewAdapter
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:tag="healthy" />
        </LinearLayout>
        """
          .trimIndent()

      val bootstrapper =
        RenderEnvironmentBootstrapper(
          fontsPath = null,
          resourceApkPath = null,
          namespace = "com.example",
          classPath = emptyList(),
          projectClassPath = listOf(customDir.absolutePath),
          layoutlibPath = layoutlibPath.absolutePathString(),
        )
      val outputDir = tmpFolder.newFolder("output_dispatcher_cleanup")
      bootstrapper.bootstrap().use { renderer ->
        renderer.callbackRunner.callbacksTimeoutMs = 5_000L
        renderer.callbackRunner.nanoTime = { System.nanoTime() + simulatedClockNanos.get() }

        // 1a. Preview 1a inflates ComposeViewAdapter (recorded right after inflate()), queues leaked work on AndroidUiDispatcher.Main
        // during Round 1 callbacks, and times out before session.render() is ever called.
        val timeoutBeforeRenderResults =
          renderer.render(
            xmlPreviewScreenshot("com.example.PreviewKt.TimeoutBeforeRenderPreview", timeoutBeforeRenderLayout),
            outputDir.absolutePath,
          )
        assertThat(timeoutBeforeRenderResults).hasSize(1)
        assertThat(timeoutBeforeRenderResults[0].error).isNotNull()

        // 1b. Preview 1b inflates ComposeViewAdapter, then throws during round 2's render() after queueing leftover work on
        // AndroidUiDispatcher.Main.
        val failingAdapterResults =
          renderer.render(
            xmlPreviewScreenshot("com.example.PreviewKt.FailingAdapterPreview", failingAdapterLayout),
            outputDir.absolutePath,
          )
        assertThat(failingAdapterResults).hasSize(1)
        assertThat(failingAdapterResults[0].error).isNotNull()

        // 2. Preview 2 inflates a plain View (so composeViewAdapters is empty) whose round 2 render() queues leftover work on
        // AndroidUiDispatcher.Main and throws. releaseRender must still clear AndroidUiDispatcher.Main via the module class loader.
        val failingPlainResults =
          renderer.render(
            xmlPreviewScreenshot("com.example.PreviewKt.FailingPlainPreview", failingPlainViewLayout),
            outputDir.absolutePath,
          )
        assertThat(failingPlainResults).hasSize(1)
        assertThat(failingPlainResults[0].error).isNotNull()

        // 3. Preview 3 renders immediately back-to-back on the same Renderer and module class loader (without manual render-thread
        // barriers between previews). When Preview 3 inflates on the render thread, Preview 1a and 1b's ComposeViewAdapters must
        // already be disposed and Preview 1a, 1b, and 2's leaked work must already be cleared in FIFO order.
        val healthyResults =
          renderer.render(
            xmlPreviewScreenshot("com.example.PreviewKt.HealthyAdapterPreview", healthyAdapterLayout),
            outputDir.absolutePath,
            RenderConfiguration(includeComponentTree = true, renderImage = true),
          )
        assertThat(healthyResults).hasSize(1)
        assertThat(healthyResults[0].error).isNull()
        val treeFile = Paths.get(outputDir.absolutePath, healthyResults[0].componentTreePath!!)
        val parsedTree = Files.newBufferedReader(treeFile, StandardCharsets.UTF_8).use { readComponentTreeFromJson(it) }
        assertThat(parsedTree.components[0].children?.get(0)?.semantics?.get("text")).isEqualTo("ComposeViewAdapter effect ran")

        val firstBatchClassLoader = lastDispatcherClassLoader.get()
        assertNotNull("Expected AndroidUiDispatcher.getMain() to have been called", firstBatchClassLoader)
        assertEquals(
          "Preview 1a and 1b ComposeViewAdapters must already be disposed in FIFO order before Preview 3 inflates",
          2,
          disposedBeforeHealthyInflate.get(),
        )
        assertEquals(
          "Leaked AndroidUiDispatcher.Main work must already be cleared in FIFO order before Preview 3 inflates",
          0,
          queuedBeforeHealthyInflate.get(),
        )
        // Verify the exact FIFO ordering on RenderingTopic.NOT_SPECIFIED:
        // (1) timed-out callback step runs with scoped uncaughtExceptionHandler installed,
        // (2) async uncaughtExceptionHandler restore runs before releaseRender's ComposeViewAdapter.dispose(),
        // (3) releaseRender's ComposeViewAdapter.dispose() + clearComposeUiDispatcherWork() and the recovery probe run before the next
        //     preview (Preview 1b / fail_on_draw) inflates,
        // (4) Preview 1b and Preview 2's releaseRender run before Preview 3 (healthy) inflates.
        assertEquals(
          listOf(
            "timeout_callback_scoped_handler=true",
            "timeout_adapter_dispose_handler_restored=true",
            "fail_on_draw_inflate_disposed=1,queued=0",
            "healthy_inflate",
          ),
          renderThreadEvents.toList(),
        )

        RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS)
        assertEquals(3, leakedTasksEnqueued.get())
        assertEquals("Preview 1a, Preview 1b, and Preview 3 ComposeViewAdapters must be disposed", 3, disposedAdapters.get())
        assertEquals(
          "Leaked AndroidUiDispatcher.Main work from Previews 1a, 1b, and 2 must be cleared before Preview 3",
          0,
          leakedTasksExecuted.get(),
        )
        assertEquals(false, hasPendingComposeUiDispatcherWork(firstBatchClassLoader!!))

        // 4. Refreshing the classpath creates a fresh module class loader with its own AndroidUiDispatcher.Main.
        renderer.refreshClassPath(emptyList(), listOf(customDir.absolutePath))
        val afterRefreshResults =
          renderer.render(
            xmlPreviewScreenshot("com.example.PreviewKt.AfterRefreshHealthyPreview", healthyAdapterLayout),
            outputDir.absolutePath,
            RenderConfiguration(includeComponentTree = true, renderImage = true),
          )
        assertThat(afterRefreshResults).hasSize(1)
        assertThat(afterRefreshResults[0].error).isNull()
        RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS)
        assertEquals(4, disposedAdapters.get())
        assertEquals(0, leakedTasksExecuted.get())
        assertNotNull(lastDispatcherClassLoader.get())
        assertNotEquals(firstBatchClassLoader, lastDispatcherClassLoader.get())
      }
    } finally {
      System.getProperties().remove(clockKey)
      System.getProperties().remove(disposedKey)
      System.getProperties().remove(enqueuedKey)
      System.getProperties().remove(leakedKey)
      System.getProperties().remove(disposedAtInflateKey)
      System.getProperties().remove(queuedAtInflateKey)
      System.getProperties().remove(classLoaderKey)
      System.getProperties().remove(eventsKey)
    }
  }

  /**
   * Compiles custom Java classes for tests that exercise layoutlib's render thread.
   *
   * Note: Compiled classes are loaded by [DefaultModuleClassLoader], which is isolated from the test class loader, so tests pass shared
   * state (`AtomicLong`, `CountDownLatch`, etc.) through `System.getProperties()` keys and clean them up in `finally`. `JarTestSuite` runs
   * tests sequentially in a single JVM because layoutlib has a single render thread.
   */
  private fun compileMinimalComposeViewAdapter(): File =
    compileCustomView(
      "androidx.compose.ui.tooling",
      "ComposeViewAdapter",
      """
      package androidx.compose.ui.tooling;
      import android.content.Context;
      import android.util.AttributeSet;
      import android.widget.TextView;
      public class ComposeViewAdapter extends TextView {
        public ComposeViewAdapter(Context context, AttributeSet attrs) {
          super(context, attrs);
          setText("Preview");
        }
        public void dispose() {}
      }
      """
        .trimIndent(),
    )

  private fun compileCustomView(pkg: String, className: String, javaSource: String): File =
    compileCustomClasses(Triple(pkg, className, javaSource))

  private fun compileCustomClasses(vararg sources: Triple<String, String, String>): File {
    val srcDir = tmpFolder.newFolder()
    val outDir = tmpFolder.newFolder()
    val javaFiles = sources.map { (pkg, className, javaSource) ->
      val pkgDir = File(srcDir, pkg.replace('.', File.separatorChar)).apply { mkdirs() }
      File(pkgDir, "$className.java").apply { writeText(javaSource) }.absolutePath
    }
    val compiler = ToolProvider.getSystemJavaCompiler()
    assertNotNull("System Java compiler is required to compile custom View test fixtures", compiler)
    val layoutlibJar = Paths.get(Class.forName("android.view.View").protectionDomain.codeSource.location.toURI()).toString()
    val classpath = layoutlibJar + File.pathSeparator + System.getProperty("java.class.path")
    val args = (listOf("-cp", classpath, "-d", outDir.absolutePath) + javaFiles).toTypedArray()
    assertEquals(0, compiler.run(null, null, null, *args))
    return outDir
  }

  @Test
  fun testAllowShowDecorationsHonorsPreviewShowSystemUiOnlyWhenOptedIn() {
    // language=xml
    val xmlLayout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="100dp"
          android:layout_height="50dp"
          android:orientation="vertical" />
      """
        .trimIndent()

    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_show_decorations")

    val previewWithSystemUi =
      xmlPreviewScreenshot(
        fqn = "com.example.DecorPreviewKt.WithSystemUi",
        xmlLayout = xmlLayout,
        previewParams = mapOf("showSystemUi" to "true"),
      )
    val previewWithoutSystemUi =
      xmlPreviewScreenshot(
        fqn = "com.example.DecorPreviewKt.WithoutSystemUi",
        xmlLayout = xmlLayout,
        previewParams = mapOf("showSystemUi" to "false"),
      )

    bootstrapper.bootstrap().use { renderer ->
      // 1. Default (allowShowDecorations = false) ignores showSystemUi = true and renders shrink-wrapped content.
      val defaultResult =
        renderer.render(previewWithSystemUi, outputDir.absolutePath, RenderConfiguration(includeComponentTree = true)).single()
      assertNull(defaultResult.error)
      val defaultImg = ImageIO.read(File(outputDir, defaultResult.imagePath))
      assertThat(defaultImg.height).isLessThan(300)
      assertThat(readComponentTree(outputDir, defaultResult).showSystemUi).isFalse()

      // 2. Opting in (allowShowDecorations = true) does NOT add system UI when showSystemUi = false.
      val noSysUiResult =
        renderer
          .render(
            previewWithoutSystemUi,
            outputDir.absolutePath,
            RenderConfiguration(allowShowDecorations = true, includeComponentTree = true),
          )
          .single()
      assertNull(noSysUiResult.error)
      val noSysUiImg = ImageIO.read(File(outputDir, noSysUiResult.imagePath))
      assertThat(noSysUiImg.height).isLessThan(300)
      assertThat(readComponentTree(outputDir, noSysUiResult).showSystemUi).isFalse()

      // 3. Opting in (allowShowDecorations = true) renders full device frame + decorations when showSystemUi = true.
      val sysUiResult =
        renderer
          .render(
            previewWithSystemUi,
            outputDir.absolutePath,
            RenderConfiguration(allowShowDecorations = true, includeComponentTree = true),
          )
          .single()
      assertNull(sysUiResult.error)
      val sysUiImg = ImageIO.read(File(outputDir, sysUiResult.imagePath))
      assertThat(sysUiImg.width).isEqualTo(1080)
      assertThat(sysUiImg.height).isEqualTo(2400)
      assertThat(readComponentTree(outputDir, sysUiResult).showSystemUi).isTrue()

      // 4. Wear never renders system UI (RenderTask forces no decor), even when opted in.
      val wearResult =
        renderer
          .render(
            xmlPreviewScreenshot(
              fqn = "com.example.DecorPreviewKt.WearWithSystemUi",
              xmlLayout = xmlLayout,
              previewParams = mapOf("showSystemUi" to "true", "device" to "id:wearos_small_round"),
            ),
            outputDir.absolutePath,
            RenderConfiguration(allowShowDecorations = true, includeComponentTree = true),
          )
          .single()
      assertNull(wearResult.error)
      assertThat(readComponentTree(outputDir, wearResult).showSystemUi).isFalse()

      // 5. Wear with showDecorations = true and expandToContent = true keeps uncropped bounds (no double-offset).
      val offsetXmlLayout =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="100dp"
            android:layout_height="50dp"
            android:layout_marginLeft="20dp"
            android:layout_marginTop="20dp"
            android:orientation="vertical" />
        """
          .trimIndent()
      val wearExpandedResult =
        renderer
          .render(
            xmlPreviewScreenshot(
              fqn = "com.example.DecorPreviewKt.WearExpandedWithSystemUi",
              xmlLayout = offsetXmlLayout,
              previewParams = mapOf("showSystemUi" to "true", "device" to "id:wearos_small_round"),
              expandToContent = true,
            ),
            outputDir.absolutePath,
            RenderConfiguration(allowShowDecorations = true, includeComponentTree = true),
          )
          .single()
      assertNull(wearExpandedResult.error)
      val wearExpandedTree = readComponentTree(outputDir, wearExpandedResult)
      assertThat(wearExpandedTree.showSystemUi).isFalse()
      assertThat(wearExpandedTree.components.single().bounds.left).isGreaterThan(0)
    }
  }

  /** Reads the component tree JSON that [result] wrote under [outputDir]. */
  private fun readComponentTree(outputDir: File, result: PreviewScreenshotResult): PreviewComponentTree =
    Files.newBufferedReader(Paths.get(outputDir.absolutePath, result.componentTreePath!!), StandardCharsets.UTF_8).use {
      readComponentTreeFromJson(it)
    }

  /** Verifies that the component tree takes `isWearDevice` and `isScreenRound` from the rendered device profile and watch uiMode. */
  @Test
  fun testComponentTreeRecordsWearAndScreenRoundFromDevice() {
    // language=xml
    val xmlLayout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="match_parent"
          android:layout_height="match_parent" />
      """
        .trimIndent()
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_wear_flags")
    val config = RenderConfiguration(includeComponentTree = true)
    val roundWatch =
      xmlPreviewScreenshot("com.example.WearPreviewKt.Round", xmlLayout, previewParams = mapOf("device" to "id:wearos_small_round"))
    val squareWatch =
      xmlPreviewScreenshot("com.example.WearPreviewKt.Square", xmlLayout, previewParams = mapOf("device" to "id:wearos_square"))
    val phone = xmlPreviewScreenshot("com.example.WearPreviewKt.Phone", xmlLayout)
    val watchUiModeNoDevice =
      xmlPreviewScreenshot("com.example.WearPreviewKt.WatchUiMode", xmlLayout, previewParams = mapOf("uiMode" to "$UI_MODE_TYPE_WATCH"))

    bootstrapper.bootstrap().use { renderer ->
      val roundTree = readComponentTree(outputDir, renderer.render(roundWatch, outputDir.absolutePath, config).single())
      assertThat(roundTree.isWearDevice).isTrue()
      assertThat(roundTree.isScreenRound).isTrue()

      val squareTree = readComponentTree(outputDir, renderer.render(squareWatch, outputDir.absolutePath, config).single())
      assertThat(squareTree.isWearDevice).isTrue()
      assertThat(squareTree.isScreenRound).isFalse()

      val phoneTree = readComponentTree(outputDir, renderer.render(phone, outputDir.absolutePath, config).single())
      assertThat(phoneTree.isWearDevice).isFalse()
      assertThat(phoneTree.isScreenRound).isFalse()

      // Matches Studio, which treats a watch uiMode as Wear even without an explicit device.
      val watchUiModeTree = readComponentTree(outputDir, renderer.render(watchUiModeNoDevice, outputDir.absolutePath, config).single())
      assertThat(watchUiModeTree.isWearDevice).isTrue()
      assertThat(watchUiModeTree.isScreenRound).isFalse()
    }
  }

  /** Verifies the component tree records accessibility metadata read from real Layoutlib views. */
  @Test
  fun testComponentTreeRecordsViewAccessibilityMetadata() {
    val customDir =
      compileCustomClasses(
        Triple(
          "com.example.custom",
          "CustomButton",
          """
          package com.example.custom;
          public class CustomButton extends android.widget.Button {
            public CustomButton(android.content.Context c, android.util.AttributeSet a) { super(c, a); }
          }
          """
            .trimIndent(),
        ),
        Triple(
          "com.example.custom",
          "CardLikeLayout",
          """
          package com.example.custom;
          import android.view.accessibility.AccessibilityNodeInfo;
          public class CardLikeLayout extends android.widget.FrameLayout {
            public CardLikeLayout(android.content.Context c, android.util.AttributeSet a) { super(c, a); }
            @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
              super.onInitializeAccessibilityNodeInfo(info);
              info.setClassName("androidx.cardview.widget.CardView");
            }
          }
          """
            .trimIndent(),
        ),
      )
    // language=xml
    val xmlLayout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="200dp"
          android:layout_height="600dp"
          android:orientation="vertical">
          <EditText android:layout_width="160dp" android:layout_height="wrap_content" android:text="Input" />
          <CheckBox android:layout_width="wrap_content" android:layout_height="wrap_content" android:checked="true" />
          <ScrollView android:layout_width="120dp" android:layout_height="40dp">
              <View android:layout_width="120dp" android:layout_height="200dp" android:minHeight="200dp" />
          </ScrollView>
          <TextView android:layout_width="40dp" android:layout_height="12dp" android:text="Line 1\nLine 2\nLine 3" />
          <TextView android:layout_width="wrap_content" android:layout_height="wrap_content" android:text="Copy"
              android:textIsSelectable="true" />
          <View android:layout_width="10dp" android:layout_height="10dp" android:importantForAccessibility="noHideDescendants" />
          <com.example.custom.CustomButton android:layout_width="wrap_content" android:layout_height="wrap_content" />
          <com.example.custom.CardLikeLayout android:layout_width="80dp" android:layout_height="40dp" />
      </LinearLayout>
      """
        .trimIndent()
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "com.example.custom",
        classPath = emptyList(),
        projectClassPath = listOf(customDir.absolutePath),
        layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib").absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_view_a11y")

    bootstrapper.bootstrap().use { renderer ->
      val preview = xmlPreviewScreenshot("com.example.A11yPreviewKt.Views", xmlLayout)
      val result = renderer.render(preview, outputDir.absolutePath, RenderConfiguration(includeComponentTree = true)).single()
      assertNull(result.error)
      val root = readComponentTree(outputDir, result).components.single()
      assertThat(root.semantics).containsAtLeast("isViewGroup", "true", "accessibilityClassName", "android.widget.LinearLayout")
      val children = root.children!!.map { it.semantics.orEmpty() }

      assertThat(children[0]).containsAtLeast("accessibilityClassName", "android.widget.EditText", "editable", "true")
      assertThat(children[1]).containsAtLeast("checkable", "true", "checked", "true")
      assertThat(children[2]).containsAtLeast("isViewGroup", "true", "scrollable", "true", "scrollAxis", "vertical")
      // Clipped text can scroll internally, but it is not a scroll container.
      assertThat(children[3]).doesNotContainKey("scrollAxis")
      // A selectable TextView is clickable as a View, but its accessibility node info says it is not.
      assertThat(children[4]).doesNotContainKey("clickable")
      assertThat(children[5]).containsEntry("importantForAccessibility", "noHideDescendants")
      assertThat(children[6]).containsAtLeast("accessibilityClassName", "android.widget.Button", "clickable", "true")
      assertThat(children[7]).containsEntry("accessibilityClassName", "androidx.cardview.widget.CardView")
    }
  }

  /**
   * Verifies end-to-end XML `TextView` link span extraction (`ClickableSpan`, `URLSpan`, `autoLink`, ignoring `StyleSpan` and `NoCopySpan`)
   * and preview `locale` export through `Renderer` -> `ComponentTreeExtractor` -> JSON.
   */
  @Test
  fun testRenderExportsViewLinkSpansAndLocale() {
    val customDir =
      compileCustomClasses(
        Triple(
          "com.example.custom",
          "LinkTextView",
          """
          package com.example.custom;
          import android.graphics.Typeface;
          import android.text.NoCopySpan;
          import android.text.SpannableString;
          import android.text.Spanned;
          import android.text.style.ClickableSpan;
          import android.text.style.StyleSpan;
          import android.text.style.URLSpan;
          import android.view.View;
          public class LinkTextView extends android.widget.TextView {
            private static class TransientClickableSpan extends ClickableSpan implements NoCopySpan {
              @Override public void onClick(View widget) {}
            }
            public LinkTextView(android.content.Context c, android.util.AttributeSet a) {
              super(c, a);
              if ("single".equals(getTag())) {
                SpannableString single = new SpannableString("x");
                single.setSpan(new URLSpan("https://example.com/x"), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                setText(single);
                return;
              }
              SpannableString s = new SpannableString("Read more, click here, or skip temp.");
              s.setSpan(new StyleSpan(Typeface.BOLD), 0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
              s.setSpan(new URLSpan("https://example.com"), 0, 9, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
              s.setSpan(new ClickableSpan() { @Override public void onClick(View w) {} }, 11, 21, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
              s.setSpan(new TransientClickableSpan(), 31, 35, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
              // Trailing 1-char span [length - 1, length) is dropped to match ATF SpannableStringAndroid.getSpansAndroid (length - 1).
              s.setSpan(new URLSpan("https://example.com/end"), s.length() - 1, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
              setText(s);
            }
          }
          """
            .trimIndent(),
        )
      )
    // language=xml
    val xmlLayout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="240dp"
          android:layout_height="200dp"
          android:orientation="vertical">
          <com.example.custom.LinkTextView android:layout_width="wrap_content" android:layout_height="wrap_content" />
          <TextView android:layout_width="wrap_content" android:layout_height="wrap_content"
              android:text="Visit https://example.com" android:autoLink="web" />
          <TextView android:layout_width="wrap_content" android:layout_height="wrap_content"
              android:text="Plain text" />
          <com.example.custom.LinkTextView android:tag="single" android:layout_width="wrap_content" android:layout_height="wrap_content" />
      </LinearLayout>
      """
        .trimIndent()
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "com.example.custom",
        classPath = emptyList(),
        projectClassPath = listOf(customDir.absolutePath),
        layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib").absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_view_links")

    bootstrapper.bootstrap().use { renderer ->
      val preview =
        xmlPreviewScreenshot(
          "com.example.LinkPreviewKt.Views",
          xmlLayout,
          previewParams = mapOf("locale" to "es-rMX"),
        )
      val result = renderer.render(preview, outputDir.absolutePath, RenderConfiguration(includeComponentTree = true)).single()
      assertNull(result.error)
      val tree = readComponentTree(outputDir, result)
      assertThat(tree.locale).isEqualTo("es-MX")
      val children = tree.components.single().children!!
      assertThat(children[0].linkSpans).containsExactly("Read more", "click here").inOrder()
      assertThat(children[1].linkSpans).containsExactly("https://example.com")
      assertThat(children[2].linkSpans).isNull()
      assertThat(children[3].linkSpans).containsExactly("x")

      // Default render exports the English configuration locale rather than carrying over the previous preview's locale.
      val defaultPreview = xmlPreviewScreenshot("com.example.LinkPreviewKt.DefaultLocale", xmlLayout)
      val defaultResult = renderer.render(defaultPreview, outputDir.absolutePath, RenderConfiguration(includeComponentTree = true)).single()
      assertNull(defaultResult.error)
      assertThat(readComponentTree(outputDir, defaultResult).locale).isEqualTo("en")

      // Non-singleton fake LocaleQualifier returns "__" from toLocaleId(), so hasLanguage() must filter it to null.
      val fakeLocaleConfig =
        renderer.baseConfiguration.clone().apply { locale = Locale.create(LocaleQualifier(LocaleQualifier.FAKE_VALUE)) }
      assertThat(ComponentTreeExtractor.extract("p_fake", "com.example.FakeKt.P", null, fakeLocaleConfig).locale).isNull()
    }
  }

  private fun xmlPreviewScreenshot(
    fqn: String,
    xmlLayout: String,
    previewId: String = "${fqn}_screenshot",
    displayName: String? = null,
    previewParams: Map<String, String> = emptyMap(),
    expandToContent: Boolean = false,
  ): PreviewScreenshot =
    object : PreviewScreenshot {
      override val methodFQN = fqn
      override val previewParams = previewParams
      override val previewId = previewId
      override val previewWrapperFqn: String? = null

      override fun toPreviewElement(module: StandaloneRenderModelModule): ScreenshotPreviewElement {
        val delegate = ComposeScreenshot(methodFQN, emptyList(), previewParams, previewId).toPreviewElement(module)
        return object : ScreenshotPreviewElement, ConfigurablePreviewElement<Unit> by delegate {
          override val expandToContent: Boolean = expandToContent

          override fun resolveXmlLayouts(): Sequence<String> = sequenceOf(xmlLayout)

          override fun resolveLayouts(): Sequence<ResolvedScreenshotLayout> =
            sequenceOf(
              ResolvedScreenshotLayout(
                xmlLayout,
                displayName = displayName,
                deviceSpec = delegate.configuration.deviceSpec.takeIf { it.isNotEmpty() },
              )
            )
        }
      }
    }

  @Test
  fun testCloseDisposesModuleAndProjectIdempotently() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val renderer =
      RenderEnvironmentBootstrapper(
          fontsPath = null,
          resourceApkPath = null,
          namespace = "",
          classPath = emptyList(),
          projectClassPath = emptyList(),
          layoutlibPath = layoutlibPath.absolutePathString(),
        )
        .bootstrap()

    var moduleChildDisposed = false
    Disposer.register(renderer.module.parentDisposable) { moduleChildDisposed = true }
    assertThat(renderer.module.isDisposed).isFalse()
    assertThat(renderer.project.isDisposed).isFalse()

    renderer.close()

    assertThat(renderer.module.isDisposed).isTrue()
    assertThat(moduleChildDisposed).isTrue()
    assertThat(renderer.project.isDisposed).isTrue()

    // A second close() (or closing after module/project was already disposed) must be a safe no-op.
    renderer.close()
  }

  @Test
  fun testRenderPropagatesInterruptedExceptionAndFatalVirtualMachineError() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val enteredKey = "renderer.test.interrupt.entered.${System.nanoTime()}"
    val releaseKey = "renderer.test.interrupt.release.${System.nanoTime()}"
    val secondInflatedKey = "renderer.test.interrupt.second.${System.nanoTime()}"
    val enteredLatch = CountDownLatch(1)
    val releaseLatch = CountDownLatch(1)
    val secondInflated = AtomicInteger(0)
    System.getProperties()[enteredKey] = enteredLatch
    System.getProperties()[releaseKey] = releaseLatch
    System.getProperties()[secondInflatedKey] = secondInflated

    val customDir =
      compileCustomClasses(
        Triple(
          "com.example.custom",
          "OomView",
          """
          package com.example.custom;
          import android.content.Context;
          import android.graphics.Canvas;
          import android.util.AttributeSet;
          import android.view.View;
          public class OomView extends View {
            public OomView(Context context, AttributeSet attrs) { super(context, attrs); }
            @Override protected void onDraw(Canvas canvas) {
              throw new OutOfMemoryError("simulated render-thread OOM");
            }
          }
          """
            .trimIndent(),
        ),
        Triple(
          "com.example.custom",
          "BlockingView",
          """
          package com.example.custom;
          import android.content.Context;
          import android.util.AttributeSet;
          import android.view.View;
          import java.util.concurrent.CountDownLatch;
          import java.util.concurrent.TimeUnit;
          public class BlockingView extends View {
            public BlockingView(Context context, AttributeSet attrs) {
              super(context, attrs);
              CountDownLatch entered = (CountDownLatch) System.getProperties().get("$enteredKey");
              CountDownLatch release = (CountDownLatch) System.getProperties().get("$releaseKey");
              entered.countDown();
              try {
                release.await(10, TimeUnit.SECONDS);
              } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
              }
            }
          }
          """
            .trimIndent(),
        ),
        Triple(
          "com.example.custom",
          "TrackingView",
          """
          package com.example.custom;
          import android.content.Context;
          import android.util.AttributeSet;
          import android.view.View;
          import java.util.concurrent.atomic.AtomicInteger;
          public class TrackingView extends View {
            public TrackingView(Context context, AttributeSet attrs) {
              super(context, attrs);
              ((AtomicInteger) System.getProperties().get("$secondInflatedKey")).incrementAndGet();
            }
          }
          """
            .trimIndent(),
        ),
      )

    val oomLayout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <com.example.custom.OomView xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="40dp"
          android:layout_height="40dp" />
      """
        .trimIndent()
    val blockingLayout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <com.example.custom.BlockingView xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="40dp"
          android:layout_height="40dp" />
      """
        .trimIndent()
    val trackingLayout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <com.example.custom.TrackingView xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="40dp"
          android:layout_height="40dp" />
      """
        .trimIndent()

    val executor = Executors.newSingleThreadExecutor()
    try {
      RenderEnvironmentBootstrapper(
          fontsPath = null,
          resourceApkPath = null,
          namespace = "com.example.custom",
          classPath = emptyList(),
          projectClassPath = listOf(customDir.absolutePath),
          layoutlibPath = layoutlibPath.absolutePathString(),
        )
        .bootstrap()
        .use { renderer ->
          val outputDir = tmpFolder.newFolder().absolutePath

          // 1. Recoverable Errors (StackOverflowError, LinkageError) remain isolated per-preview errors.
          val stackOverflowResults =
            renderer.render(
              FailingPreviewScreenshot("com.example.PreviewKt.Recursive", "Recursive") { StackOverflowError("unbounded recursion") },
              outputDir,
            )
          assertThat(stackOverflowResults.single().error).isNotNull()

          val linkageResults =
            renderer.render(
              FailingPreviewScreenshot("com.example.PreviewKt.Linkage", "Linkage") { LinkageError("missing symbol") },
              outputDir,
            )
          assertThat(linkageResults.single().error).isNotNull()

          // 2. Direct and reflection-wrapped OutOfMemoryErrors during preview setup propagate out of Renderer.render().
          assertThrows(OutOfMemoryError::class.java) {
            renderer.render(FailingPreviewScreenshot("com.example.PreviewKt.Oom", "Oom") { OutOfMemoryError("direct OOM") }, outputDir)
          }
          assertThrows(OutOfMemoryError::class.java) {
            renderer.render(
              FailingPreviewScreenshot("com.example.PreviewKt.WrappedOom", "WrappedOom") {
                InvocationTargetException(OutOfMemoryError("wrapped OOM"))
              },
              outputDir,
            )
          }

          // 3. OutOfMemoryError thrown on the Layoutlib render thread propagates out of Renderer.render() instead of being swallowed.
          val renderThreadOom =
            assertThrows(OutOfMemoryError::class.java) {
              renderer.render(xmlPreviewScreenshot("com.example.PreviewKt.RenderThreadOom", oomLayout), outputDir)
            }
          assertThat(renderThreadOom).hasMessageThat().contains("simulated render-thread OOM")

          // 4. Interrupting the caller thread aborts multi-layout rendering immediately and preserves the thread's interrupt status.
          val multiLayoutScreenshot =
            object : PreviewScreenshot {
              override val methodFQN = "com.example.PreviewKt.Multi"
              override val previewParams = emptyMap<String, String>()
              override val previewId = "Multi"
              override val previewWrapperFqn: String? = null

              override fun toPreviewElement(module: StandaloneRenderModelModule): ScreenshotPreviewElement {
                val delegate = ComposeScreenshot(methodFQN, emptyList(), previewParams, previewId).toPreviewElement(module)
                return object : ScreenshotPreviewElement, ConfigurablePreviewElement<Unit> by delegate {
                  override fun resolveXmlLayouts(): Sequence<String> = sequenceOf(blockingLayout, trackingLayout)

                  override fun resolveLayouts(): Sequence<ResolvedScreenshotLayout> =
                    sequenceOf(ResolvedScreenshotLayout(blockingLayout, "first"), ResolvedScreenshotLayout(trackingLayout, "second"))
                }
              }
            }

          val callerThreadRef = AtomicReference<Thread>(null)
          val callerInterruptedFlag = AtomicReference<Boolean>(null)
          val renderFuture =
            executor.submit(
              Callable<Throwable?> {
                callerThreadRef.set(Thread.currentThread())
                try {
                  renderer.render(multiLayoutScreenshot, outputDir)
                  null
                } catch (t: Throwable) {
                  callerInterruptedFlag.set(Thread.currentThread().isInterrupted)
                  Thread.interrupted()
                  t
                }
              }
            )

          assertWithMessage("Render thread did not enter BlockingView").that(enteredLatch.await(5, TimeUnit.SECONDS)).isTrue()
          callerThreadRef.get()!!.interrupt()
          val thrown = renderFuture.get(5, TimeUnit.SECONDS)
          assertThat(thrown).isInstanceOf(InterruptedException::class.java)
          assertWithMessage("Caller thread interrupt status must remain set").that(callerInterruptedFlag.get()).isTrue()
          releaseLatch.countDown()
          RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS)
          assertWithMessage("Second layout must not be inflated after interruption").that(secondInflated.get()).isEqualTo(0)
        }
    } finally {
      releaseLatch.countDown()
      executor.shutdownNow()
      RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS)
      System.getProperties().remove(enteredKey)
      System.getProperties().remove(releaseKey)
      System.getProperties().remove(secondInflatedKey)
    }
  }

  private fun renderFailingScreenshot(screenshot: FailingPreviewScreenshot): PreviewScreenshotResult {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder().absolutePath

    val results = bootstrapper.bootstrap().use { renderer -> renderer.render(screenshot, outputDir) }

    assertEquals(1, results.size)
    return results[0]
  }

  // Regression test for b/575469767
  @Test
  fun testRtlLayoutRendering_enabledWithSupportsRtlInManifestFile() {
    // Layout with a View aligned to start (top-left in LTR, top-right in RTL).
    val layout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="match_parent"
          android:layout_height="match_parent">
          <View
              android:layout_width="40dp"
              android:layout_height="40dp"
              android:layout_gravity="start|top"
              android:background="#FFFF0000" />
      </FrameLayout>
      """
        .trimIndent()

    val manifestFile = tmpFolder.newFile("AndroidManifest.xml")
    manifestFile.writeText(
      """
      <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.example.test">
          <application android:supportsRtl="true" />
      </manifest>
      """
        .trimIndent()
    )

    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapperWithRtl =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        manifest = StandaloneRenderModelManifest.fromPath(manifestFile.absolutePath),
        namespace = "com.example.test",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )

    val requestRtl = RenderRequest({ setLocale(Locale.create("ar")) }, { sequenceOf(layout) })

    var outputImageRtl: BufferedImage? = null
    bootstrapperWithRtl.bootstrap().use {
      val (_, result) = it.render(requestRtl).single()
      outputImageRtl = result.renderedImage.copy
      result.dispose()
    }

    assertNotNull(outputImageRtl)
    val redColor = 0xFFFF0000.toInt()
    // In RTL with supportsRtl="true", the 40dp View with layout_gravity="start" mirrors to the right side of the screen.
    // Left side (x=10, y=10) should not be red.
    // Right side (x=width-10, y=10) should be red (#FFFF0000).
    assertNotEquals(redColor, outputImageRtl!!.getRGB(10, 10))
    assertEquals(redColor, outputImageRtl!!.getRGB(outputImageRtl!!.width - 10, 10))

    // When the manifest does not support RTL (supportsRtl="false"), RTL layout is not enabled even with RTL locale.
    val manifestNoRtlFile = tmpFolder.newFile("AndroidManifest_no_rtl.xml")
    manifestNoRtlFile.writeText(
      """
      <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.example.test">
          <application android:supportsRtl="false" />
      </manifest>
      """
        .trimIndent()
    )

    val bootstrapperNoRtl =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        manifest = StandaloneRenderModelManifest.fromPath(manifestNoRtlFile.absolutePath),
        namespace = "com.example.test",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )

    var outputImageNoRtl: BufferedImage? = null
    bootstrapperNoRtl.bootstrap().use {
      val (_, result) = it.render(requestRtl).single()
      outputImageNoRtl = result.renderedImage.copy
      result.dispose()
    }

    assertNotNull(outputImageNoRtl)
    // Without RTL support, the View remains on the left side (x=10 is red, x=width-10 is not red).
    assertEquals(redColor, outputImageNoRtl!!.getRGB(10, 10))
    assertNotEquals(redColor, outputImageNoRtl!!.getRGB(outputImageNoRtl!!.width - 10, 10))
  }

  // Regression test for b/575469767
  @Test
  fun testRtlLayoutRendering_enabledWithBinaryManifestInApk() {
    val layout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="match_parent"
          android:layout_height="match_parent">
          <View
              android:layout_width="40dp"
              android:layout_height="40dp"
              android:layout_gravity="start|top"
              android:background="#FFFF0000" />
      </FrameLayout>
      """
        .trimIndent()

    val apkFile = tmpFolder.newFile("app_binary_rtl.apk")
    val binaryManifestBytes = Base64.getDecoder().decode(StandaloneRenderModelManifestTest.BXML_SUPPORTS_RTL_BASE64)
    ZipOutputStream(FileOutputStream(apkFile)).use { zos ->
      zos.putNextEntry(ZipEntry(SdkConstants.FN_ANDROID_MANIFEST_XML))
      zos.write(binaryManifestBytes)
      zos.closeEntry()
    }

    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = apkFile.absolutePath,
        namespace = "com.example.myapplication",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )

    val requestRtl = RenderRequest({ setLocale(Locale.create("ar")) }, { sequenceOf(layout) })

    var outputImage: BufferedImage? = null
    bootstrapper.bootstrap().use {
      val (_, result) = it.render(requestRtl).single()
      outputImage = result.renderedImage.copy
      result.dispose()
    }

    assertNotNull(outputImage)
    val redColor = 0xFFFF0000.toInt()
    assertNotEquals(redColor, outputImage!!.getRGB(10, 10))
    assertEquals(redColor, outputImage!!.getRGB(outputImage!!.width - 10, 10))
  }

  @Test
  fun testWarmRendersDoNotLeakClassLoaders() {
    val layout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="40dp"
          android:layout_height="40dp" />
      """
        .trimIndent()

    val request = RenderRequest({}, { sequenceOf(layout) })
    assertWarmRendersReleaseClassLoaders { renderer ->
      val (_, result) = renderer.render(request).single()
      Disposer.dispose(result)
      renderer.disposeCompletedRenders()
    }
  }

  @Test
  fun testExecutedProjectClassesAndRenewProjectClassLoader() {
    // CountingView.java: a project view whose constructor counts its instances in a static field, like the state previews leave in the
    // classes of the project classloader.
    val projectDir =
      compileCustomView(
        "com.example.app",
        "CountingView",
        """
        package com.example.app;
        import android.content.Context;
        import android.util.AttributeSet;
        import android.view.View;
        public class CountingView extends View {
          public static int instances = 0;
          public CountingView(Context context, AttributeSet attrs) {
            super(context, attrs);
            instances++;
          }
        }
        """
          .trimIndent(),
      )
    // language=xml
    val layout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <com.example.app.CountingView xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="40dp"
          android:layout_height="40dp" />
      """
        .trimIndent()
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "com.example.app",
        classPath = emptyList(),
        projectClassPath = listOf(projectDir.absolutePath),
        layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib").absolutePathString(),
      )

    bootstrapper.bootstrap().use { renderer ->
      fun renderCountingView(): Int {
        val (_, result) = renderer.render(RenderRequest({}, { sequenceOf(layout) })).single()
        Disposer.dispose(result)
        renderer.disposeCompletedRenders()
        val countingView =
          renderer.module.environment.moduleClassLoaderManager.getShared(null).classLoader.loadClass("com.example.app.CountingView")
        return countingView.getField("instances").getInt(null)
      }

      renderer.clearExecutedProjectClasses()
      val firstInstances = renderCountingView()
      assertThat(firstInstances).isGreaterThan(0)
      assertThat(renderer.executedProjectClasses()).contains("com/example/app/CountingView")
      renderer.clearExecutedProjectClasses()
      assertThat(renderer.executedProjectClasses()).isEmpty()

      // Rendering in the same project classloader keeps counting.
      assertThat(renderCountingView()).isEqualTo(2 * firstInstances)

      // A renewed project classloader starts from fresh static state, and records the classes that run in it.
      val retiredLoader = captureSharedClassLoaderRef(renderer).get()
      renderer.clearExecutedProjectClasses()
      renderer.renewProjectClassLoader()
      assertThat(renderer.module.isDisposed).isFalse()
      assertThat(renderCountingView()).isEqualTo(firstInstances)
      assertThat((retiredLoader as DefaultModuleClassLoader).isDisposed).isTrue()
      assertThat(captureSharedClassLoaderRef(renderer).get() === retiredLoader).isFalse()
      assertThat(renderer.executedProjectClasses()).contains("com/example/app/CountingView")
    }
  }

  @Test
  fun testExecutedProjectClassesDrainsInFlightDisposals() {
    val projectDir =
      compileCustomClasses(
        Triple(
          "com.example.app",
          "DisposeHook",
          """
          package com.example.app;
          public class DisposeHook {
            public static void onDispose() {}
          }
          """
            .trimIndent(),
        ),
        Triple(
          "androidx.compose.ui.tooling",
          "ComposeViewAdapter",
          """
          package androidx.compose.ui.tooling;
          import android.content.Context;
          import android.util.AttributeSet;
          import android.view.View;
          import com.example.app.DisposeHook;
          public class ComposeViewAdapter extends View {
            public ComposeViewAdapter(Context context, AttributeSet attrs) {
              super(context, attrs);
            }
            public void dispose() {
              try {
                Thread.sleep(30);
              } catch (InterruptedException ignored) {
              }
              DisposeHook.onDispose();
            }
          }
          """
            .trimIndent(),
        ),
      )
    // language=xml
    val layout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <androidx.compose.ui.tooling.ComposeViewAdapter xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="40dp"
          android:layout_height="40dp" />
      """
        .trimIndent()
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "com.example.app",
        classPath = listOf(projectDir.absolutePath),
        projectClassPath = listOf(projectDir.absolutePath),
        layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib").absolutePathString(),
      )

    bootstrapper.bootstrap().use { renderer ->
      renderer.clearExecutedProjectClasses()
      val (_, result) = renderer.render(RenderRequest({}, { sequenceOf(layout) })).single()
      Disposer.dispose(result)
      // Do not call disposeCompletedRenders() first: executedProjectClasses() drains in-flight render disposals itself.
      assertThat(renderer.executedProjectClasses()).contains("com/example/app/DisposeHook")
    }
  }

  @Test
  fun testRenewProjectClassLoaderKeepsTheRenderThreadPoisonedForTheRestOfTheRequest() {
    StaticPreviewCallbackRunner.globalRenderThreadTimeoutState.reset()
    val blockLatch = CountDownLatch(1)
    val latchKey = "com.android.tools.render.test.renewPoisonLatch"
    System.getProperties()[latchKey] = blockLatch
    try {
      // BlockingTextView.java: a view whose posted callback blocks the render thread until the test releases it.
      val blockingViewDir =
        compileCustomView(
          "com.example",
          "BlockingTextView",
          """
          package com.example;
          import android.content.Context;
          import android.util.AttributeSet;
          import android.widget.TextView;
          import java.util.concurrent.CountDownLatch;
          import java.util.concurrent.TimeUnit;
          public class BlockingTextView extends TextView {
            public BlockingTextView(Context context, AttributeSet attrs) {
              super(context, attrs);
            }
            @Override
            protected void onAttachedToWindow() {
              super.onAttachedToWindow();
              post(() -> {
                CountDownLatch latch = (CountDownLatch) System.getProperties().get("$latchKey");
                long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                while (latch.getCount() > 0 && System.nanoTime() < deadlineNanos) {
                  try {
                    latch.await(50, TimeUnit.MILLISECONDS);
                  } catch (InterruptedException ignored) {
                    // Ignore the interruptions of RenderTask to simulate work that cannot be interrupted.
                  }
                }
              });
            }
          }
          """
            .trimIndent(),
        )
      // language=xml
      val blockingLayout =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <com.example.BlockingTextView xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="match_parent"
            android:layout_height="wrap_content" />
        """
          .trimIndent()
      // language=xml
      val simpleLayout =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <TextView xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:text="After" />
        """
          .trimIndent()
      val bootstrapper =
        RenderEnvironmentBootstrapper(
          fontsPath = null,
          resourceApkPath = null,
          namespace = "com.example",
          classPath = emptyList(),
          projectClassPath = listOf(blockingViewDir.absolutePath),
          layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib").absolutePathString(),
        )
      val outputDir = tmpFolder.newFolder("output_renew_poisoned")
      bootstrapper.bootstrap().use { renderer ->
        try {
          renderer.callbackRunner.callbacksTimeoutMs = 150L
          renderer.callbackRunner.renderThreadRecoveryTimeoutMs = 100L
          fun renderErrors(fqn: String, layout: String): String? =
            renderer.render(xmlPreviewScreenshot(fqn, layout), outputDir.absolutePath).single().error?.problems?.joinToString("\n") {
              it.html
            }
          assertThat(renderer.renderThreadMayBeBlocked).isFalse()

          assertThat(renderErrors("com.example.PreviewKt.BlockingPreview", blockingLayout)).contains("did not complete within 150ms")
          assertThat(renderer.renderThreadMayBeBlocked).isTrue()
          assertThat(renderErrors("com.example.PreviewKt.AfterPreview", simpleLayout)).contains("com.example.PreviewKt.BlockingPreview")
          // Only the first render of a request that finds the render thread still blocked reports it as unrecovered.
          assertThat(renderer.renderThreadPoisonedReason).isNull()

          // Renewing the project classloader does not start a new request, unlike refreshClassPath: the next render still fails, without
          // reporting the render thread as unrecovered from an earlier request.
          renderer.renewProjectClassLoader()
          assertThat(renderer.renderThreadMayBeBlocked).isTrue()
          assertThat(renderErrors("com.example.PreviewKt.AfterRenew", simpleLayout)).contains("com.example.PreviewKt.BlockingPreview")
          assertThat(renderer.renderThreadPoisonedReason).isNull()

          // A refresh starts a new request, whose first render reports it.
          renderer.refreshClassPath(emptyList(), listOf(blockingViewDir.absolutePath))
          assertThat(renderErrors("com.example.PreviewKt.AfterRefresh", simpleLayout)).contains("com.example.PreviewKt.BlockingPreview")
          assertThat(renderer.renderThreadPoisonedReason).isNotNull()
        } finally {
          // Release the render thread before closing the renderer, which waits for the disposal of the blocked render.
          blockLatch.countDown()
          runCatching { RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS) }
        }
      }
    } finally {
      blockLatch.countDown()
      System.getProperties().remove(latchKey)
      runCatching { RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS) }
      StaticPreviewCallbackRunner.globalRenderThreadTimeoutState.reset()
    }
  }

  @Test
  fun testWarmComposeRendersDoNotLeakClassLoaders() {
    val classesDir =
      compileCustomClasses(
        Triple(
          "androidx.compose.ui.tooling",
          "ComposeViewAdapter",
          """
          package androidx.compose.ui.tooling;
          import android.content.Context;
          import android.util.AttributeSet;
          import android.widget.TextView;
          public class ComposeViewAdapter extends TextView {
            public ComposeViewAdapter(Context context, AttributeSet attrs) {
              super(context, attrs);
              setText("Preview");
            }
            public void dispose() {}
          }
          """
            .trimIndent(),
        )
      )
    val classPath = listOf(classesDir.absolutePath)
    val outputDir = tmpFolder.newFolder("warm_compose_screenshots").absolutePath
    val screenshot =
      ComposeScreenshot(
        previewId = "preview_auto_discover",
        methodFQN = "${SamplePreviewTarget::class.java.name}.SampleAnnotatedPreview",
        previewParams = emptyMap(),
        methodParams = emptyList(),
      )

    assertWarmRendersReleaseClassLoaders(classPath = classPath, projectClassPath = classPath) { renderer ->
      val results = renderer.render(screenshot, outputDir)
      assertThat(results).hasSize(1)
      assertThat(results.single().error).isNull()
      renderer.disposeCompletedRenders()
    }
  }

  @Test
  fun testRenderReadsComposeViewInfosOnlyWithComponentTree() {
    val viewInfoReadsKey = "RendererTest.composeViewInfoReads_${UUID.randomUUID()}"
    // A ComposeViewAdapter whose hierarchy is a single "FakeNode" composable, which counts how many times the renderer reads it.
    val classesDir =
      compileCustomClasses(
        Triple(
          "androidx.compose.ui.tooling",
          "ComposeViewAdapter",
          """
          package androidx.compose.ui.tooling;
          import android.content.Context;
          import android.util.AttributeSet;
          import android.widget.TextView;
          import java.util.Collections;
          import java.util.List;
          public class ComposeViewAdapter extends TextView {
            public ComposeViewAdapter(Context context, AttributeSet attrs) {
              super(context, attrs);
              setText("Preview");
            }
            public void dispose() {}
            public List<Object> getViewInfos() {
              // Bridge read count across Layoutlib's isolated ModuleClassLoader so the test can assert whether getViewInfos() was invoked.
              String key = "$viewInfoReadsKey";
              System.setProperty(key, String.valueOf(Integer.getInteger(key, 0) + 1));
              return Collections.singletonList(new FakeViewInfo());
            }
          }
          """
            .trimIndent(),
        ),
        Triple(
          "androidx.compose.ui.tooling",
          "FakeViewInfo",
          """
          package androidx.compose.ui.tooling;
          import java.util.Collections;
          import java.util.List;
          public class FakeViewInfo {
            public String getFileName() { return "Fake.kt"; }
            public int getLineNumber() { return 7; }
            public String getName() { return "FakeNode"; }
            public FakeBounds getBounds() { return new FakeBounds(); }
            public List<Object> getChildren() { return Collections.emptyList(); }
          }
          """
            .trimIndent(),
        ),
        Triple(
          "androidx.compose.ui.tooling",
          "FakeBounds",
          """
          package androidx.compose.ui.tooling;
          public class FakeBounds {
            public int getLeft() { return 0; }
            public int getTop() { return 0; }
            public int getRight() { return 10; }
            public int getBottom() { return 20; }
          }
          """
            .trimIndent(),
        ),
      )
    val classPath = listOf(classesDir.absolutePath)
    val screenshot =
      ComposeScreenshot(
        previewId = "preview_view_infos",
        methodFQN = "${SamplePreviewTarget::class.java.name}.SampleAnnotatedPreview",
        previewParams = emptyMap(),
        methodParams = emptyList(),
      )
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "com.example.myapplication",
        classPath = classPath,
        projectClassPath = classPath,
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    try {
      bootstrapper.bootstrap().use { renderer ->
        val withoutTree =
          renderer
            .render(
              screenshot,
              tmpFolder.newFolder("view_infos_without_tree").absolutePath,
              RenderConfiguration(includeComponentTree = false),
            )
            .single()
        assertThat(withoutTree.error).isNull()
        assertThat(withoutTree.viewInfos).isEmpty()
        assertThat(withoutTree.componentTreePath).isNull()
        assertThat(Integer.getInteger(viewInfoReadsKey, 0)).isEqualTo(0)

        val withTree =
          renderer
            .render(
              screenshot,
              tmpFolder.newFolder("view_infos_with_tree").absolutePath,
              RenderConfiguration(includeComponentTree = true),
            )
            .single()
        assertThat(withTree.error).isNull()
        assertThat(withTree.viewInfos.map { it.name }).containsExactly("FakeNode")
        assertThat(withTree.componentTreePath).isNotNull()
        assertThat(Integer.getInteger(viewInfoReadsKey, 0)).isAtLeast(1)
      }
    } finally {
      System.clearProperty(viewInfoReadsKey)
    }
  }

  @Test
  fun testWarmRendersWithThreadLocalEventLoopDoNotLeakClassLoaders() {
    // Compile _layoutlib_._internal_.kotlinx.coroutines.* directly rather than going through DefaultModuleClassLoader's bytecode
    // repackaging; this exercises the same ThreadLocalEventLoop -> BlockingEventLoop -> ClassLoader pinning cycle.
    val classesDir =
      compileCustomClasses(
        Triple(
          "_layoutlib_._internal_.kotlinx.coroutines",
          "BlockingEventLoop",
          """
          package _layoutlib_._internal_.kotlinx.coroutines;
          public final class BlockingEventLoop {}
          """
            .trimIndent(),
        ),
        Triple(
          "_layoutlib_._internal_.kotlinx.coroutines",
          "ThreadLocalEventLoop",
          """
          package _layoutlib_._internal_.kotlinx.coroutines;
          public final class ThreadLocalEventLoop {
            public static final ThreadLocalEventLoop INSTANCE = new ThreadLocalEventLoop();
            private static final ThreadLocal<Object> ref = new ThreadLocal<>();
            private ThreadLocalEventLoop() {}
            public static void cacheOnCurrentThread() {
              ref.set(new BlockingEventLoop());
            }
          }
          """
            .trimIndent(),
        ),
        Triple(
          "com.example.myapplication",
          "CoroutineEventLoopView",
          """
          package com.example.myapplication;
          import android.content.Context;
          import android.util.AttributeSet;
          import android.view.View;
          import _layoutlib_._internal_.kotlinx.coroutines.ThreadLocalEventLoop;
          public class CoroutineEventLoopView extends View {
            public CoroutineEventLoopView(Context context, AttributeSet attrs) {
              super(context, attrs);
              ThreadLocalEventLoop.cacheOnCurrentThread();
            }
          }
          """
            .trimIndent(),
        ),
      )

    val layout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <com.example.myapplication.CoroutineEventLoopView xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="40dp"
          android:layout_height="40dp" />
      """
        .trimIndent()

    val classPath = listOf(classesDir.absolutePath)
    val request = RenderRequest({}, { sequenceOf(layout) })

    assertWarmRendersReleaseClassLoaders(classPath = classPath, projectClassPath = classPath) { renderer ->
      val (_, result) = renderer.render(request).single()
      assertEquals(Result.Status.SUCCESS, result.renderResult.status)
      Disposer.dispose(result)
      renderer.disposeCompletedRenders()
    }
  }

  @Test
  fun testPreviewRendersWithoutDisposeCompletedRendersReleaseEarlierRenderSessions() {
    // The screenshot test JUnit engine renders every preview of a module in one JVM, calling render() once per preview and never
    // disposeCompletedRenders(). Each preview's RenderTask (its LayoutlibCallback in Disposer, RenderSession, BridgeContext, views and
    // Layoutlib's native renderer) must still be disposed during the batch, or native memory grows with every preview (b/574322345).
    val refsKey = "RendererTest.renderSessionRefs.${System.nanoTime()}"
    val adapterRefs = CopyOnWriteArrayList<WeakReference<Any>>()
    val contextRefs = CopyOnWriteArrayList<WeakReference<Any>>()
    System.getProperties()[refsKey] = arrayOf<Any>(adapterRefs, contextRefs)
    try {
      val classesDir =
        compileCustomClasses(
          Triple(
            "androidx.compose.ui.tooling",
            "ComposeViewAdapter",
            """
            package androidx.compose.ui.tooling;
            import android.content.Context;
            import android.util.AttributeSet;
            import android.widget.TextView;
            import java.lang.ref.WeakReference;
            import java.util.List;
            public class ComposeViewAdapter extends TextView {
              @SuppressWarnings("unchecked")
              public ComposeViewAdapter(Context context, AttributeSet attrs) {
                super(context, attrs);
                setText("Preview");
                Object[] refs = (Object[]) System.getProperties().get("$refsKey");
                ((List<Object>) refs[0]).add(new WeakReference<Object>(this));
                ((List<Object>) refs[1]).add(new WeakReference<Object>(context));
              }
              public void dispose() {}
            }
            """
              .trimIndent(),
          )
        )
      val classPath = listOf(classesDir.absolutePath)
      val outputDir = tmpFolder.newFolder("render_session_retention").absolutePath
      val screenshot =
        ComposeScreenshot(
          previewId = "preview_render_session_retention",
          methodFQN = "${SamplePreviewTarget::class.java.name}.SampleAnnotatedPreview",
          previewParams = emptyMap(),
          methodParams = emptyList(),
        )
      val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
      val bootstrapper =
        RenderEnvironmentBootstrapper(
          fontsPath = null,
          resourceApkPath = null,
          namespace = "com.example.myapplication",
          classPath = classPath,
          projectClassPath = classPath,
          layoutlibPath = layoutlibPath.absolutePathString(),
        )
      val renderCount = 8

      bootstrapper.bootstrap().use { renderer ->
        repeat(renderCount) {
          val result = renderer.render(screenshot, outputDir).single()
          assertThat(result.error).isNull()
          assertThat(File(outputDir, result.imagePath).isFile).isTrue()
        }
        assertThat(adapterRefs).hasSize(renderCount)
        assertThat(contextRefs).hasSize(renderCount)

        // A preview's RenderTask is disposed by a later render() once the preview's render-thread cleanup has finished, so the two most
        // recent previews may still be alive until the next render or close().
        val earlierPreviewRefs = adapterRefs.take(renderCount - 2) + contextRefs.take(renderCount - 2)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline && earlierPreviewRefs.any { it.get() != null }) {
          GCUtil.tryGcSoftlyReachableObjects()
          Thread.sleep(50)
        }
        assertWithMessage("ComposeViewAdapters and BridgeContexts of earlier previews still reachable")
          .that(earlierPreviewRefs.mapNotNull { it.get() })
          .isEmpty()
      }
    } finally {
      System.getProperties().remove(refsKey)
    }
  }

  @Test
  fun testWarmComposeRendersRetainWarmDepsClassLoaderReleaseChildLoadersAndPreserveGlobalSnapshotManager() {
    val childLoaderKey = "RendererTest.warmDeps.childLoader.${System.nanoTime()}"
    val warmLoaderKey = "RendererTest.warmDeps.warmLoader.${System.nanoTime()}"
    val snapshotClassKey = "RendererTest.warmDeps.snapshotClass.${System.nanoTime()}"
    val appliedEventsKey = "RendererTest.warmDeps.appliedEvents.${System.nanoTime()}"
    val disposedAdaptersKey = "RendererTest.warmDeps.disposedAdapters.${System.nanoTime()}"

    val childLoaderHolder = AtomicReference<WeakReference<ClassLoader>>()
    val warmLoaderHolder = AtomicReference<WeakReference<ClassLoader>>()
    val snapshotClassHolder = AtomicReference<WeakReference<Class<*>>>()
    val appliedEvents = CopyOnWriteArrayList<String>()
    val disposedAdapters = AtomicInteger(0)

    System.getProperties()[childLoaderKey] = childLoaderHolder
    System.getProperties()[warmLoaderKey] = warmLoaderHolder
    System.getProperties()[snapshotClassKey] = snapshotClassHolder
    System.getProperties()[appliedEventsKey] = appliedEvents
    System.getProperties()[disposedAdaptersKey] = disposedAdapters

    try {
      val composeDepsJars = extractComposeRuntimeAndUiDepsJars()
      val mutableDepJar = File(tmpFolder.root, "mutable-dep.jar")
      writeMinimalEmptyJar(mutableDepJar, lastModifiedMs = 1_000_000L)
      val depsClassPath = composeDepsJars + mutableDepJar.absolutePath

      val projectDirV1 =
        compileWarmComposeAdapterClasses(
          composeDepsJars,
          versionTag = "v1",
          childLoaderKey = childLoaderKey,
          warmLoaderKey = warmLoaderKey,
          snapshotClassKey = snapshotClassKey,
          appliedEventsKey = appliedEventsKey,
          disposedAdaptersKey = disposedAdaptersKey,
        )
      val projectDirV2 =
        compileWarmComposeAdapterClasses(
          composeDepsJars,
          versionTag = "v2",
          childLoaderKey = childLoaderKey,
          warmLoaderKey = warmLoaderKey,
          snapshotClassKey = snapshotClassKey,
          appliedEventsKey = appliedEventsKey,
          disposedAdaptersKey = disposedAdaptersKey,
        )

      // language=xml
      val adapterLayout =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="100dp"
            android:layout_height="50dp"
            android:orientation="vertical" >
            <androidx.compose.ui.tooling.ComposeViewAdapter
                android:layout_width="match_parent"
                android:layout_height="wrap_content" />
        </LinearLayout>
        """
          .trimIndent()

      val classPathV1 = depsClassPath + projectDirV1.absolutePath
      val projectClassPathV1 = listOf(projectDirV1.absolutePath)
      val classPathV2 = depsClassPath + projectDirV2.absolutePath
      val projectClassPathV2 = listOf(projectDirV2.absolutePath)

      val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
      val bootstrapper =
        RenderEnvironmentBootstrapper(
          fontsPath = null,
          resourceApkPath = null,
          namespace = "com.example",
          classPath = classPathV1,
          projectClassPath = projectClassPathV1,
          layoutlibPath = layoutlibPath.absolutePathString(),
        )
      val outputDir = tmpFolder.newFolder("output_warm_deps_gsm")

      bootstrapper.bootstrap().use { renderer ->
        // Batch 1: initializes AndroidUiDispatcher.Main + GlobalSnapshotManager in WarmDepsClassLoader,
        // mutates a MutableState inside a posted main-looper callback (modeling LaunchedEffect), and
        // verifies GlobalSnapshotManager dispatches Snapshot.sendApplyNotifications().
        val batch1Refs =
          renderWarmComposeBatchAndCaptureRefs(
            renderer = renderer,
            adapterLayout = adapterLayout,
            outputDir = outputDir,
            methodFqn = "com.example.PreviewKt.Batch1Preview",
            childLoaderHolder = childLoaderHolder,
            warmLoaderHolder = warmLoaderHolder,
            snapshotClassHolder = snapshotClassHolder,
          )
        renderer.disposeCompletedRenders()
        assertThat(appliedEvents).containsExactly("v1:v1-effect")

        // Refreshing projectClassPath drains RenderTask.disposeAsync() (which runs RenderSessionCleaner.dispose
        // and clears SnapshotKt.globalWriteObservers), retires child DefaultModuleClassLoader #1, retains
        // WarmDepsClassLoader, and restores GlobalSnapshotManager's write observer.
        renderer.refreshClassPath(classPathV2, projectClassPathV2)
        assertThat(disposedAdapters.get()).isEqualTo(1)

        // Batch 2: reloads ComposeViewAdapter in a fresh child DefaultModuleClassLoader while retaining
        // the same WarmDepsClassLoader and Snapshot class, and verifies MutableState mutation inside a
        // posted main-looper callback still triggers GlobalSnapshotManager apply notifications!
        val batch2Refs =
          renderWarmComposeBatchAndCaptureRefs(
            renderer = renderer,
            adapterLayout = adapterLayout,
            outputDir = outputDir,
            methodFqn = "com.example.PreviewKt.Batch2Preview",
            childLoaderHolder = childLoaderHolder,
            warmLoaderHolder = warmLoaderHolder,
            snapshotClassHolder = snapshotClassHolder,
          )
        renderer.disposeCompletedRenders()
        assertThat(appliedEvents).containsExactly("v1:v1-effect", "v2:v2-effect").inOrder()
        assertThat(batch2Refs.warmLoaderRef.get()).isNotNull()
        assertThat(batch2Refs.warmLoaderRef.get()).isSameInstanceAs(batch1Refs.warmLoaderRef.get())
        assertThat(batch2Refs.snapshotClassRef.get()).isSameInstanceAs(batch1Refs.snapshotClassRef.get())

        // Retired child DefaultModuleClassLoader from batch 1 must be garbage-collected while
        // WarmDepsClassLoader remains alive.
        awaitWeakRefCollected("retired batch-1 child DefaultModuleClassLoader", batch1Refs.childLoaderRef)
        assertThat(batch1Refs.warmLoaderRef.get()).isNotNull()

        // Updating a library JAR timestamp evicts and closes WarmDepsClassLoader #1 (even after
        // ThreadLocalEventLoop was populated on the render thread); verify both batch-2 child loader
        // and evicted WarmDepsClassLoader #1 are garbage-collected while Renderer remains open.
        writeMinimalEmptyJar(mutableDepJar, lastModifiedMs = 2_000_000L)
        renderer.refreshClassPath(classPathV2, projectClassPathV2)
        assertThat(disposedAdapters.get()).isEqualTo(2)

        val batch3Refs =
          renderWarmComposeBatchAndCaptureRefs(
            renderer = renderer,
            adapterLayout = adapterLayout,
            outputDir = outputDir,
            methodFqn = "com.example.PreviewKt.Batch3Preview",
            childLoaderHolder = childLoaderHolder,
            warmLoaderHolder = warmLoaderHolder,
            snapshotClassHolder = snapshotClassHolder,
          )
        renderer.disposeCompletedRenders()
        assertThat(appliedEvents).containsExactly("v1:v1-effect", "v2:v2-effect", "v2:v2-effect").inOrder()
        assertThat(batch3Refs.warmLoaderRef.get()).isNotNull()
        assertThat(batch3Refs.warmLoaderRef.get()).isNotSameInstanceAs(batch1Refs.warmLoaderRef.get())

        awaitWeakRefCollected("retired batch-2 child DefaultModuleClassLoader", batch2Refs.childLoaderRef)
        awaitWeakRefCollected("evicted batch-1 WarmDepsClassLoader", batch1Refs.warmLoaderRef)
      }
      assertThat(disposedAdapters.get()).isEqualTo(3)
    } finally {
      System.getProperties().remove(childLoaderKey)
      System.getProperties().remove(warmLoaderKey)
      System.getProperties().remove(snapshotClassKey)
      System.getProperties().remove(appliedEventsKey)
      System.getProperties().remove(disposedAdaptersKey)
      LibraryClassBinaryCache.clearForTest()
    }
  }

  private class WarmComposeBatchRefs(
    val childLoaderRef: WeakReference<ClassLoader>,
    val warmLoaderRef: WeakReference<ClassLoader>,
    val snapshotClassRef: WeakReference<Class<*>>,
  )

  private fun renderWarmComposeBatchAndCaptureRefs(
    renderer: Renderer,
    adapterLayout: String,
    outputDir: File,
    methodFqn: String,
    childLoaderHolder: AtomicReference<WeakReference<ClassLoader>>,
    warmLoaderHolder: AtomicReference<WeakReference<ClassLoader>>,
    snapshotClassHolder: AtomicReference<WeakReference<Class<*>>>,
  ): WarmComposeBatchRefs {
    val results =
      renderer.render(
        xmlPreviewScreenshot(methodFqn, adapterLayout),
        outputDir.absolutePath,
        RenderConfiguration(includeComponentTree = false, renderImage = true),
      )
    assertThat(results).hasSize(1)
    assertThat(results.single().error).isNull()
    val childRef = childLoaderHolder.getAndSet(null)
    val warmRef = warmLoaderHolder.getAndSet(null)
    val snapshotRef = snapshotClassHolder.getAndSet(null)
    assertThat(childRef).isNotNull()
    assertThat(warmRef).isNotNull()
    assertThat(snapshotRef).isNotNull()
    return WarmComposeBatchRefs(childRef!!, warmRef!!, snapshotRef!!)
  }

  private fun awaitWeakRefCollected(description: String, ref: WeakReference<*>) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (System.nanoTime() < deadline && ref.get() != null) {
      GCUtil.tryGcSoftlyReachableObjects()
      System.gc()
      Thread.sleep(10)
    }
    assertWithMessage("Expected $description to be garbage-collected").that(ref.get()).isNull()
  }

  private fun extractComposeRuntimeAndUiDepsJars(): List<String> {
    val aarPaths =
      listOf(
        "androidx/compose/ui/ui-android/1.9.5/ui-android-1.9.5.aar",
        "androidx/compose/runtime/runtime-android/1.9.5/runtime-android-1.9.5.aar",
        "androidx/core/core/1.15.0/core-1.15.0.aar",
      )
    val extractedAarJars = aarPaths.mapIndexed { index, mavenPath ->
      val aarFile = TestUtils.getLocalMavenRepoFile(mavenPath).toFile()
      assertWithMessage("Missing prebuilt AAR: $aarFile").that(aarFile.isFile).isTrue()
      val outJar = File(tmpFolder.root, "compose_dep_$index.jar")
      ZipFile(aarFile).use { zip ->
        val entry = zip.getEntry("classes.jar")
        assertWithMessage("Missing classes.jar in $aarFile").that(entry).isNotNull()
        zip.getInputStream(entry).use { input ->
          Files.copy(input, outJar.toPath())
        }
      }
      outJar.absolutePath
    }
    val directJarPaths =
      listOf(
          "androidx/collection/collection-jvm/1.5.0/collection-jvm-1.5.0.jar",
          "org/jetbrains/kotlin/kotlin-stdlib/2.0.21/kotlin-stdlib-2.0.21.jar",
          "org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.8.1/kotlinx-coroutines-core-jvm-1.8.1.jar",
          "org/jetbrains/kotlinx/kotlinx-coroutines-android/1.8.1/kotlinx-coroutines-android-1.8.1.jar",
        )
        .map { mavenPath ->
          val jarFile = TestUtils.getLocalMavenRepoFile(mavenPath).toFile()
          assertWithMessage("Missing prebuilt JAR: $jarFile").that(jarFile.isFile).isTrue()
          jarFile.absolutePath
        }
    return extractedAarJars + directJarPaths
  }

  private fun writeMinimalEmptyJar(jarFile: File, lastModifiedMs: Long) {
    ZipOutputStream(FileOutputStream(jarFile)).use { zos ->
      zos.putNextEntry(ZipEntry("META-INF/MANIFEST.MF"))
      zos.write("Manifest-Version: 1.0\n".toByteArray(StandardCharsets.UTF_8))
      zos.closeEntry()
    }
    jarFile.setLastModified(lastModifiedMs)
  }

  private fun compileWarmComposeAdapterClasses(
    composeDepsJars: List<String>,
    versionTag: String,
    childLoaderKey: String,
    warmLoaderKey: String,
    snapshotClassKey: String,
    appliedEventsKey: String,
    disposedAdaptersKey: String,
  ): File {
    val srcDir = tmpFolder.newFolder()
    val outDir = tmpFolder.newFolder()
    val pkgDir = File(srcDir, "androidx/compose/ui/tooling").apply { mkdirs() }
    val javaFile =
      File(pkgDir, "ComposeViewAdapter.java").apply {
        writeText(
          """
          package androidx.compose.ui.tooling;
          import android.content.Context;
          import android.util.AttributeSet;
          import android.widget.TextView;
          import androidx.compose.runtime.MutableState;
          import androidx.compose.runtime.SnapshotStateKt;
          import androidx.compose.runtime.snapshots.ObserverHandle;
          import androidx.compose.runtime.snapshots.Snapshot;
          import androidx.compose.ui.platform.AndroidUiDispatcher;
          import androidx.compose.ui.platform.GlobalSnapshotManager;
          import java.lang.ref.WeakReference;
          import java.util.List;
          import java.util.Set;
          import java.util.concurrent.atomic.AtomicInteger;
          import java.util.concurrent.atomic.AtomicReference;
          import kotlin.Unit;
          import kotlin.coroutines.ContinuationInterceptor;
          import kotlin.coroutines.CoroutineContext;
          import kotlin.jvm.functions.Function2;
          import kotlinx.coroutines.CoroutineDispatcher;
          import kotlinx.coroutines.ThreadLocalEventLoop;

          public class ComposeViewAdapter extends TextView {
            private final ObserverHandle applyObserverHandle;

            @SuppressWarnings("unchecked")
            public ComposeViewAdapter(Context context, AttributeSet attrs) {
              super(context, attrs);
              setText("$versionTag");

              ClassLoader childLoader = ComposeViewAdapter.class.getClassLoader();
              ((AtomicReference<WeakReference<ClassLoader>>) System.getProperties().get("$childLoaderKey"))
                  .set(new WeakReference<>(childLoader));
              ((AtomicReference<WeakReference<ClassLoader>>) System.getProperties().get("$warmLoaderKey"))
                  .set(new WeakReference<>(childLoader.getParent()));
              ((AtomicReference<WeakReference<Class<?>>>) System.getProperties().get("$snapshotClassKey"))
                  .set(new WeakReference<>(Snapshot.class));

              // Populate ThreadLocalEventLoop on the Layoutlib render thread inside WarmDepsClassLoader.
              ThreadLocalEventLoop.INSTANCE.getEventLoop${'$'}kotlinx_coroutines_core();

              // Initialize AndroidUiDispatcher.Main and start GlobalSnapshotManager (no-op on warm render #2+).
              CoroutineContext mainContext = AndroidUiDispatcher.Companion.getMain();
              GlobalSnapshotManager.INSTANCE.ensureStarted();

              final MutableState<String> state =
                  SnapshotStateKt.mutableStateOf("init", SnapshotStateKt.structuralEqualityPolicy());
              final List<String> appliedEvents =
                  (List<String>) System.getProperties().get("$appliedEventsKey");

              applyObserverHandle =
                  Snapshot.Companion.registerApplyObserver(
                      new Function2<Set<?>, Snapshot, Unit>() {
                        @Override
                        public Unit invoke(Set<?> changed, Snapshot snapshot) {
                          if (changed.contains(state)) {
                            appliedEvents.add("$versionTag:" + state.getValue());
                          }
                          return Unit.INSTANCE;
                        }
                      });

              // Dispatch a task onto AndroidUiDispatcher.Main that mutates MutableState (modeling LaunchedEffect),
              // which relies on GlobalSnapshotManager's write observer to trigger Snapshot.sendApplyNotifications().
              CoroutineDispatcher mainDispatcher =
                  (CoroutineDispatcher) mainContext.get(ContinuationInterceptor.Key);
              mainDispatcher.dispatch(
                  mainContext,
                  new Runnable() {
                    @Override
                    public void run() {
                      state.setValue("$versionTag-effect");
                    }
                  });
            }

            public void dispose() {
              applyObserverHandle.dispose();
              ((AtomicInteger) System.getProperties().get("$disposedAdaptersKey")).incrementAndGet();
            }
          }
          """
            .trimIndent()
        )
      }
    val compiler = ToolProvider.getSystemJavaCompiler()
    assertWithMessage("System Java compiler is required").that(compiler).isNotNull()
    val layoutlibJar = Paths.get(Class.forName("android.view.View").protectionDomain.codeSource.location.toURI()).toString()
    val classpath = (listOf(layoutlibJar) + composeDepsJars).joinToString(File.pathSeparator)
    val args = arrayOf("-cp", classpath, "-d", outDir.absolutePath, javaFile.absolutePath)
    assertThat(compiler.run(null, null, null, *args)).isEqualTo(0)
    return outDir
  }

  private fun assertWarmRendersReleaseClassLoaders(
    classPath: List<String> = emptyList(),
    projectClassPath: List<String> = emptyList(),
    renderOnce: (Renderer) -> Unit,
  ) {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "com.example.myapplication",
        classPath = classPath,
        projectClassPath = projectClassPath,
        layoutlibPath = layoutlibPath.absolutePathString(),
      )

    val oldClassLoaderRefs = mutableListOf<WeakReference<ClassLoader>>()

    bootstrapper.bootstrap().use { renderer ->
      repeat(5) {
        renderOnce(renderer)
        oldClassLoaderRefs.add(captureSharedClassLoaderRef(renderer))
        renderer.refreshClassPath(classPath, projectClassPath)
        assertThat(renderer.module.isDisposed).isFalse()
      }

      // Trigger one more render so the last reset's classloader is no longer the active shared classloader.
      renderOnce(renderer)
      assertThat(renderer.module.isDisposed).isFalse()

      // Wait for async RenderTask disposal, render-thread cleanup, and GC to collect all previous module classloaders.
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
      while (System.nanoTime() < deadline && oldClassLoaderRefs.any { it.get() != null }) {
        GCUtil.tryGcSoftlyReachableObjects()
        Thread.sleep(50)
      }

      val surviving = oldClassLoaderRefs.mapNotNull { it.get() }
      assertWithMessage("Expected all retired module classloaders to be collected, but ${surviving.size} survived: $surviving")
        .that(surviving)
        .isEmpty()
    }
  }

  @Test
  fun testSlowInFlightDisposalSurvivesEndOfBatchTimeoutAndIsAwaitedOnRefresh() {
    val propertyKey = "com.android.tools.render.test.slowComposeDispose"
    val classesDir =
      compileCustomClasses(
        Triple(
          "androidx.compose.ui.tooling",
          "ComposeViewAdapter",
          """
          package androidx.compose.ui.tooling;
          import android.content.Context;
          import android.util.AttributeSet;
          import android.widget.TextView;
          import java.util.concurrent.CountDownLatch;
          import java.util.concurrent.TimeUnit;
          import java.util.concurrent.atomic.AtomicBoolean;
          public class ComposeViewAdapter extends TextView {
            public ComposeViewAdapter(Context context, AttributeSet attrs) {
              super(context, attrs);
              setText("Preview");
            }
            public void dispose() {
              Object raw = System.getProperties().get("$propertyKey");
              if (raw instanceof Object[]) {
                Object[] sync = (Object[]) raw;
                ((CountDownLatch) sync[0]).countDown();
                try {
                  ((CountDownLatch) sync[1]).await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                }
                ((AtomicBoolean) sync[2]).set(true);
              }
            }
          }
          """
            .trimIndent(),
        )
      )
    val classPath = listOf(classesDir.absolutePath)
    val outputDir = tmpFolder.newFolder("slow_compose_dispose").absolutePath
    val screenshot =
      ComposeScreenshot(
        previewId = "preview_slow_dispose",
        methodFQN = "${SamplePreviewTarget::class.java.name}.SampleAnnotatedPreview",
        previewParams = emptyMap(),
        methodParams = emptyList(),
      )
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "com.example.myapplication",
        classPath = classPath,
        projectClassPath = classPath,
        layoutlibPath = layoutlibPath.absolutePathString(),
      )

    val disposeStarted = CountDownLatch(1)
    val allowDisposeToFinish = CountDownLatch(1)
    val disposeFinished = AtomicBoolean(false)
    val executor = Executors.newSingleThreadExecutor()
    System.getProperties()[propertyKey] = arrayOf<Any>(disposeStarted, allowDisposeToFinish, disposeFinished)
    try {
      bootstrapper.bootstrap().use { renderer ->
        val firstResults = renderer.render(screenshot, outputDir)
        assertThat(firstResults).hasSize(1)
        assertThat(firstResults.single().error).isNull()
        assertThat(disposeStarted.await(5, TimeUnit.SECONDS)).isTrue()

        // End-of-batch disposal times out after 250ms while ComposeViewAdapter.dispose() is still blocked on allowDisposeToFinish.
        renderer.disposeCompletedRenders()
        assertThat(disposeFinished.get()).isFalse()

        // Non-destructive snapshotting must keep the in-flight disposal queued so refreshClassPath() still waits for it to finish.
        val refreshFuture = executor.submit { renderer.refreshClassPath(classPath, classPath) }
        Thread.sleep(50)
        assertThat(refreshFuture.isDone).isFalse()
        allowDisposeToFinish.countDown()
        refreshFuture.get(5, TimeUnit.SECONDS)
        assertThat(disposeFinished.get()).isTrue()

        // Also verify rendering again directly after disposeCompletedRenders() awaits any outstanding RenderTask disposal cleanly.
        System.getProperties().remove(propertyKey)
        val secondResults = renderer.render(screenshot, outputDir)
        assertThat(secondResults.single().error).isNull()
        renderer.disposeCompletedRenders()
        val thirdResults = renderer.render(screenshot, outputDir)
        assertThat(thirdResults.single().error).isNull()
      }
    } finally {
      allowDisposeToFinish.countDown()
      System.getProperties().remove(propertyKey)
      executor.shutdownNow()
    }
  }

  @Test
  fun testRenderConfigurationDefaultsOverloadsAndSerialization() {
    val defaults = RenderConfiguration()
    assertThat(defaults.includeComponentTree).isFalse()
    assertThat(defaults.renderImage).isTrue()
    assertThat(defaults.allowShowDecorations).isFalse()
    assertThat(defaults.detectAnimations).isFalse()

    // Verify all @JvmOverloads constructors exist and initialize omitted properties to their defaults.
    val zeroArg = RenderConfiguration::class.java.getConstructor().newInstance()
    assertThat(zeroArg).isEqualTo(defaults)

    val oneArg = RenderConfiguration::class.java.getConstructor(Boolean::class.javaPrimitiveType).newInstance(true)
    assertThat(oneArg).isEqualTo(RenderConfiguration(includeComponentTree = true))

    val twoArg =
      RenderConfiguration::class
        .java
        .getConstructor(Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
        .newInstance(true, false)
    assertThat(twoArg).isEqualTo(RenderConfiguration(includeComponentTree = true, renderImage = false))

    val threeArg =
      RenderConfiguration::class
        .java
        .getConstructor(
          Boolean::class.javaPrimitiveType,
          Boolean::class.javaPrimitiveType,
          Boolean::class.javaPrimitiveType,
        )
        .newInstance(true, false, true)
    assertThat(threeArg).isEqualTo(RenderConfiguration(includeComponentTree = true, renderImage = false, allowShowDecorations = true))

    val fourArg =
      RenderConfiguration::class
        .java
        .getConstructor(
          Boolean::class.javaPrimitiveType,
          Boolean::class.javaPrimitiveType,
          Boolean::class.javaPrimitiveType,
          Boolean::class.javaPrimitiveType,
        )
        .newInstance(true, false, true, true)
    assertThat(fourArg)
      .isEqualTo(
        RenderConfiguration(
          includeComponentTree = true,
          renderImage = false,
          allowShowDecorations = true,
          detectAnimations = true,
        )
      )

    // Verify Serializable round-trip.
    val serializedBytes =
      ByteArrayOutputStream().use { baos ->
        ObjectOutputStream(baos).use { it.writeObject(fourArg) }
        baos.toByteArray()
      }
    val deserialized =
      ByteArrayInputStream(serializedBytes).use { bais ->
        ObjectInputStream(bais).use { it.readObject() as RenderConfiguration }
      }
    assertThat(deserialized).isEqualTo(fourArg)
  }

  private fun captureSharedClassLoaderRef(renderer: Renderer): WeakReference<ClassLoader> =
    WeakReference(renderer.module.environment.moduleClassLoaderManager.getShared(null).classLoader)

  private fun <T> withDrawableRenderer(setupResources: (File) -> Unit, block: (Renderer, File) -> T): T {
    val resFolder = tmpFolder.newFolder()
    setupResources(resFolder)
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        manifest = StandaloneRenderModelManifest(isRtlSupported = true),
        resourceDirs = listOf(resFolder.absolutePath),
        namespace = "com.example.app",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib").absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder()
    return bootstrapper.bootstrap().use { renderer -> block(renderer, outputDir) }
  }

  private fun writeVectorDrawable(drawableFolder: File, name: String, fillColor: String, pathData: String = "M0,0h24v24h-24z") {
    drawableFolder
      .resolve("$name.xml")
      .writeText(
        """
        <vector xmlns:android="http://schemas.android.com/apk/res/android"
            android:width="24dp" android:height="24dp"
            android:viewportWidth="24" android:viewportHeight="24">
            <path android:fillColor="$fillColor" android:pathData="$pathData" />
        </vector>
        """
          .trimIndent()
      )
  }

  @Test
  fun testRenderDrawableScreenshot_rendersDrawable() {
    withDrawableRenderer({ resFolder ->
      val drawableFolder = File(resFolder, "drawable").apply { mkdirs() }
      // Left half filled, right half transparent.
      writeVectorDrawable(drawableFolder, "ic_left_half", "#FFFF0000", pathData = "M0,0h12v24h-12z")
      writeVectorDrawable(File(resFolder, "mipmap").apply { mkdirs() }, "ic_launcher", "#FF00FF00")
    }) { renderer, outputDir ->
      val defaultRender =
        renderer.render(DrawableScreenshot(methodFQN = "R.drawable.ic_left_half", previewId = "ic_left_half"), outputDir.absolutePath)
      assertEquals(1, defaultRender.size)
      assertNull(defaultRender[0].error)
      assertEquals("drawable${File.separator}ic_left_half_0.png", defaultRender[0].imagePath)
      val image = ImageIO.read(outputDir.resolve(defaultRender[0].imagePath!!))
      assertTrue(image.width > 0 && image.width == image.height)
      assertEquals(0xFFFF0000.toInt(), image.getRGB(image.width / 4, image.height / 2))
      assertEquals(0, image.getRGB(image.width * 3 / 4, image.height / 2) ushr 24)

      val mipmap =
        renderer.render(DrawableScreenshot(methodFQN = "R.mipmap.ic_launcher", previewId = "ic_launcher"), outputDir.absolutePath)
      assertNull(mipmap[0].error)
      assertEquals("mipmap${File.separator}ic_launcher_0.png", mipmap[0].imagePath)
      val mipmapImage = ImageIO.read(outputDir.resolve(mipmap[0].imagePath!!))
      assertEquals(image.width, mipmapImage.width)
      assertEquals(0xFF00FF00.toInt(), mipmapImage.getRGB(mipmapImage.width / 2, mipmapImage.height / 2))

      val framework =
        renderer.render(
          DrawableScreenshot(methodFQN = "@android:drawable/sym_def_app_icon", previewId = "sym_def_app_icon"),
          outputDir.absolutePath,
        )
      assertNull(framework[0].error)
      val frameworkImage = ImageIO.read(outputDir.resolve(framework[0].imagePath!!))
      assertTrue(frameworkImage.width > 0 && frameworkImage.height > 0)

      val missing = renderer.render(DrawableScreenshot(methodFQN = "R.drawable.missing", previewId = "missing"), outputDir.absolutePath)
      assertTrue(missing[0].error?.message?.contains("Drawable resource '@drawable/missing' not found") == true)
    }
  }

  @Test
  fun testRenderDrawableScreenshot_appliesSizeThemeAndBackground() {
    withDrawableRenderer({ resFolder ->
      val drawableFolder = File(resFolder, "drawable").apply { mkdirs() }
      writeVectorDrawable(drawableFolder, "ic_square", "#FFFF0000")
      writeVectorDrawable(drawableFolder, "ic_accent", "?android:attr/colorAccent")
      writeVectorDrawable(drawableFolder, "ic_left_half", "#FFFF0000", pathData = "M0,0h12v24h-12z")
      writeVectorDrawable(File(resFolder, "drawable-w250dp").apply { mkdirs() }, "ic_square", "#FF0000FF")
      File(resFolder, "values")
        .apply { mkdirs() }
        .resolve("themes.xml")
        .writeText(
          """
          <resources>
              <style name="GreenAccent" parent="android:Theme.Material.Light">
                  <item name="android:colorAccent">#FF00FF00</item>
              </style>
              <style name="Theme.GreenAccent" parent="GreenAccent" />
          </resources>
          """
            .trimIndent()
        )
    }) { renderer, outputDir ->
      val device = "spec:width=400px,height=400px,dpi=320"
      fun renderDrawable(target: String, params: Map<String, String> = emptyMap(), previewId: String = target): BufferedImage {
        val result =
          renderer
            .render(
              DrawableScreenshot(methodFQN = target, previewParams = mapOf("device" to device) + params, previewId = previewId),
              outputDir.absolutePath,
            )
            .single()
        assertNull(result.error)
        return ImageIO.read(outputDir.resolve(result.imagePath!!))
      }

      // 24dp on a 320 dpi device renders at 48x48px; widthDp/heightDp resize the ImageView.
      val defaultSize = renderDrawable("R.drawable.ic_square")
      assertEquals(48, defaultSize.width)
      assertEquals(48, defaultSize.height)
      val resized = renderDrawable("@drawable/ic_square", mapOf("widthDp" to "100", "heightDp" to "100"), "ic_square_large")
      assertEquals(200, resized.width)
      assertEquals(200, resized.height)
      assertEquals(0xFFFF0000.toInt(), resized.getRGB(100, 100))

      // In RTL with supportsRtl="true", FULL_EXPAND aligns the narrower ImageView to the right of the 400px canvas; cropping and
      // component tree bounds both offset by left.
      val rtlResult =
        renderer
          .render(
            DrawableScreenshot(
              methodFQN = "@drawable/ic_square",
              previewParams = mapOf("device" to device, "locale" to "ar", "widthDp" to "100", "heightDp" to "100"),
              previewId = "ic_square_rtl",
            ),
            outputDir.absolutePath,
            RenderConfiguration(includeComponentTree = true),
          )
          .single()
      assertNull(rtlResult.error)
      val rtlResized = ImageIO.read(outputDir.resolve(rtlResult.imagePath!!))
      assertEquals(200, rtlResized.width)
      assertEquals(200, rtlResized.height)
      assertEquals(0xFFFF0000.toInt(), rtlResized.getRGB(100, 100))
      val rtlTree = outputDir.resolve(rtlResult.componentTreePath!!).bufferedReader().use { readComponentTreeFromJson(it) }
      assertEquals(200, rtlTree.width)
      assertEquals(200, rtlTree.height)
      assertEquals(ComponentBounds(0, 0, 200, 200), rtlTree.components.single().bounds)

      // Explicit widthDp/heightDp larger than the 200x200dp screen expand via FULL_EXPAND without changing device qualifiers.
      val expanded =
        renderDrawable(
          "R.drawable.ic_square",
          mapOf("widthDp" to "300", "heightDp" to "250", "scaleType" to "fitXY"),
          "ic_square_expanded",
        )
      assertEquals(600, expanded.width)
      assertEquals(500, expanded.height)
      assertEquals(0xFFFF0000.toInt(), expanded.getRGB(300, 250))

      // Single-axis widthDp or heightDp larger than the screen preserves aspect ratio on the wrap_content axis without trailing blank area.
      val expandedWidth = renderDrawable("R.drawable.ic_square", mapOf("widthDp" to "300"), "ic_square_expanded_width")
      assertEquals(600, expandedWidth.width)
      assertEquals(600, expandedWidth.height)
      assertEquals(0xFFFF0000.toInt(), expandedWidth.getRGB(300, 599))
      val expandedHeight = renderDrawable("R.drawable.ic_square", mapOf("heightDp" to "250"), "ic_square_expanded_height")
      assertEquals(500, expandedHeight.width)
      assertEquals(500, expandedHeight.height)
      assertEquals(0xFFFF0000.toInt(), expandedHeight.getRGB(499, 250))

      // RenderTask scales down images over 8 MiB pixels: 1500x1500dp at 320 dpi is 3000x3000px (9M pixels), scaled to 2896x2896px.
      val downscaled =
        renderDrawable("R.drawable.ic_left_half", mapOf("widthDp" to "1500", "heightDp" to "1500"), "ic_left_half_downscaled")
      assertEquals(2896, downscaled.width)
      assertEquals(2896, downscaled.height)

      // backgroundColor fills areas the drawable does not cover, and theme resolves ?attr/ references.
      assertEquals(
        0xFF0000FF.toInt(),
        renderDrawable("R.drawable.ic_left_half", mapOf("backgroundColor" to "#FF0000FF"), "ic_left_half_bg").getRGB(36, 24),
      )
      assertEquals(0xFF00FF00.toInt(), renderDrawable("R.drawable.ic_accent", mapOf("theme" to "GreenAccent")).getRGB(24, 24))
      // A plain theme name with dots is also the project's style.
      assertEquals(
        0xFF00FF00.toInt(),
        renderDrawable("R.drawable.ic_accent", mapOf("theme" to "Theme.GreenAccent"), "ic_accent_dotted").getRGB(24, 24),
      )
    }
  }

  @Test
  fun testRenderDrawableScreenshot_appliesStateAndLevel() {
    withDrawableRenderer({ resFolder ->
      val drawableFolder = File(resFolder, "drawable").apply { mkdirs() }
      writeVectorDrawable(drawableFolder, "ic_red", "#FFFF0000")
      writeVectorDrawable(drawableFolder, "ic_green", "#FF00FF00")
      writeVectorDrawable(drawableFolder, "ic_blue", "#FF0000FF")
      writeVectorDrawable(drawableFolder, "ic_yellow", "#FFFFFF00")
      drawableFolder
        .resolve("selector.xml")
        .writeText(
          """
          <selector xmlns:android="http://schemas.android.com/apk/res/android">
              <item android:state_window_focused="false" android:state_enabled="true" android:drawable="@drawable/ic_red" />
              <item android:state_enabled="false" android:drawable="@drawable/ic_blue" />
              <item android:state_pressed="true" android:drawable="@drawable/ic_green" />
              <item android:state_focused="true" android:drawable="@drawable/ic_yellow" />
              <item android:drawable="@drawable/ic_red" />
          </selector>
          """
            .trimIndent()
        )
      drawableFolder
        .resolve("levels.xml")
        .writeText(
          """
          <level-list xmlns:android="http://schemas.android.com/apk/res/android">
              <item android:maxLevel="1" android:drawable="@drawable/ic_red" />
              <item android:maxLevel="2" android:drawable="@drawable/ic_green" />
          </level-list>
          """
            .trimIndent()
        )
    }) { renderer, outputDir ->
      val device = "spec:width=400px,height=400px,dpi=320"
      fun renderDrawable(name: String, params: Map<String, String> = emptyMap(), previewId: String = name): BufferedImage {
        val result =
          renderer
            .render(
              DrawableScreenshot(methodFQN = "R.drawable.$name", previewParams = mapOf("device" to device) + params, previewId = previewId),
              outputDir.absolutePath,
            )
            .single()
        assertNull(result.error)
        return ImageIO.read(outputDir.resolve(result.imagePath!!))
      }

      assertEquals(0xFFFF0000.toInt(), renderDrawable("selector").getRGB(24, 24))
      assertEquals(0xFF00FF00.toInt(), renderDrawable("selector", mapOf("state" to "pressed"), "selector_pressed").getRGB(24, 24))
      assertEquals(0xFFFFFF00.toInt(), renderDrawable("selector", mapOf("state" to "focused"), "selector_focused").getRGB(24, 24))
      assertEquals(0xFF0000FF.toInt(), renderDrawable("selector", mapOf("state" to "disabled"), "selector_disabled").getRGB(24, 24))

      assertEquals(0xFFFF0000.toInt(), renderDrawable("levels", mapOf("level" to "1")).getRGB(24, 24))
      assertEquals(0xFF00FF00.toInt(), renderDrawable("levels", mapOf("level" to "2"), "levels_2").getRGB(24, 24))

      val invalidLevel =
        renderer
          .render(
            DrawableScreenshot(methodFQN = "R.drawable.levels", previewParams = mapOf("level" to "10001"), previewId = "bad_level"),
            outputDir.absolutePath,
          )
          .single()
      assertEquals("VALIDATION_ERROR", invalidLevel.error?.status)
      assertTrue(invalidLevel.error?.message?.contains("Parameter 'level' must be between 0 and 10000") == true)

      val invalidState =
        renderer
          .render(
            DrawableScreenshot(
              methodFQN = "R.drawable.selector",
              previewParams = mapOf("state" to "pressed,clicked"),
              previewId = "bad_state",
            ),
            outputDir.absolutePath,
          )
          .single()
      assertEquals("VALIDATION_ERROR", invalidState.error?.status)
      assertTrue(invalidState.error?.message?.contains("Parameter 'state' has invalid state 'clicked'") == true)

      val duplicateState =
        renderer
          .render(
            DrawableScreenshot(
              methodFQN = "R.drawable.selector",
              previewParams = mapOf("state" to "pressed,pressed"),
              previewId = "dup_state",
            ),
            outputDir.absolutePath,
          )
          .single()
      assertThat(duplicateState.error?.status).isEqualTo("VALIDATION_ERROR")
      assertThat(duplicateState.error?.message).contains("duplicate state 'pressed'")

      val invalidScaleType =
        renderer
          .render(
            DrawableScreenshot(
              methodFQN = "R.drawable.selector",
              previewParams = mapOf("scaleType" to "stretch"),
              previewId = "bad_scale_type",
            ),
            outputDir.absolutePath,
          )
          .single()
      assertThat(invalidScaleType.error?.status).isEqualTo("VALIDATION_ERROR")
      assertThat(invalidScaleType.error?.message).contains("Invalid scaleType 'stretch'")
    }
  }

  @Test
  fun testRenderDrawableScreenshot_rendersBitmapsAndNinePatches() {
    withDrawableRenderer({ resFolder ->
      val drawableFolder = File(resFolder, "drawable").apply { mkdirs() }
      val photo = BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB)
      for (x in 0 until 24) for (y in 0 until 24) photo.setRGB(x, y, 0xFFFF0000.toInt())
      ImageIO.write(photo, "png", drawableFolder.resolve("photo.png"))
      // A nine-patch with 24x24px of content and a 1px stretchable-area border.
      val ninePatch = BufferedImage(26, 26, BufferedImage.TYPE_INT_ARGB)
      for (x in 1 until 25) for (y in 1 until 25) ninePatch.setRGB(x, y, 0xFF00FF00.toInt())
      for (i in 10 until 16) {
        ninePatch.setRGB(i, 0, 0xFF000000.toInt())
        ninePatch.setRGB(0, i, 0xFF000000.toInt())
      }
      ImageIO.write(ninePatch, "png", drawableFolder.resolve("panel.9.png"))
    }) { renderer, outputDir ->
      fun render(target: String): BufferedImage {
        val result =
          renderer
            .render(DrawableScreenshot(methodFQN = target, previewId = target.substringAfterLast('.')), outputDir.absolutePath)
            .single()
        assertNull(result.error)
        return ImageIO.read(outputDir.resolve(result.imagePath!!))
      }

      val photoImage = render("R.drawable.photo")
      assertTrue(photoImage.width >= 24 && photoImage.width == photoImage.height)
      assertEquals(0xFFFF0000.toInt(), photoImage.getRGB(photoImage.width / 2, photoImage.height / 2))

      // Layoutlib needs com.android.ninepatch.NinePatch from the host classpath to draw nine-patches; the 1px border is excluded.
      val ninePatchImage = render("R.drawable.panel")
      assertEquals(photoImage.width, ninePatchImage.width)
      assertEquals(photoImage.height, ninePatchImage.height)
      assertEquals(0xFF00FF00.toInt(), ninePatchImage.getRGB(ninePatchImage.width / 2, ninePatchImage.height / 2))
    }
  }

  @Test
  fun testRenderLayoutScreenshot_rendersLayoutWithBackgroundThemeAndSize() {
    val resFolder = tmpFolder.newFolder("res_layout")
    File(resFolder, "layout")
      .apply { mkdirs() }
      .apply {
        // A 20x20dp square in the top-left corner, filled with the theme's accent color.
        resolve("main.xml")
          .writeText(
            """
            <FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
                android:layout_width="match_parent"
                android:layout_height="match_parent">
                <View
                    android:layout_width="20dp"
                    android:layout_height="20dp"
                    android:background="?android:attr/colorAccent" />
            </FrameLayout>
            """
              .trimIndent()
          )
        // A <merge> layout with a square of the @color/square color, which has a night variant.
        resolve("merged.xml")
          .writeText(
            """
            <merge xmlns:android="http://schemas.android.com/apk/res/android">
                <View
                    android:layout_width="20dp"
                    android:layout_height="20dp"
                    android:background="@color/square" />
            </merge>
            """
              .trimIndent()
          )
      }
    File(resFolder, "values")
      .apply { mkdirs() }
      .resolve("values.xml")
      .writeText(
        """
        <resources>
            <color name="square">#FFFF0000</color>
            <style name="GreenAccent" parent="android:Theme.Material.Light">
                <item name="android:colorAccent">#FF00FF00</item>
                <item name="android:windowBackground">@android:color/white</item>
            </style>
            <style name="Theme.GreenAccent" parent="GreenAccent" />
        </resources>
        """
          .trimIndent()
      )
    File(resFolder, "values-night")
      .apply { mkdirs() }
      .resolve("values.xml")
      .writeText("""<resources><color name="square">#FF0000FF</color></resources>""")

    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        resourceDirs = listOf(resFolder.absolutePath),
        namespace = "com.example.app",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_layout")
    // 200x300px at 320 dpi: 20dp is 40px.
    val device = "spec:width=200px,height=300px,dpi=320"

    bootstrapper.bootstrap().use { renderer ->
      fun renderLayout(name: String, params: Map<String, String> = emptyMap(), previewId: String = name): BufferedImage {
        val result =
          renderer
            .render(
              LayoutScreenshot(methodFQN = "R.layout.$name", previewParams = mapOf("device" to device) + params, previewId = previewId),
              outputDir.absolutePath,
            )
            .single()
        assertNull(result.error)
        return ImageIO.read(outputDir.resolve(result.imagePath!!))
      }

      // By default, the layout fills the device and has the theme's window background.
      val default = renderLayout("main", mapOf("theme" to "GreenAccent"))
      assertEquals(200, default.width)
      assertEquals(300, default.height)
      assertEquals(0xFF00FF00.toInt(), default.getRGB(20, 20))
      assertEquals(0xFFFFFFFF.toInt(), default.getRGB(100, 200))

      // A plain theme name with dots is also the project's style.
      val dotted = renderLayout("main", mapOf("theme" to "Theme.GreenAccent"), "main_dotted_theme")
      assertEquals(0xFF00FF00.toInt(), dotted.getRGB(20, 20))
      assertEquals(0xFFFFFFFF.toInt(), dotted.getRGB(100, 200))

      // A plain theme name that isn't a project style is the framework style: Theme.Material has a teal accent and a dark window
      // background.
      val framework = renderLayout("main", mapOf("theme" to "Theme.Material"), "main_framework_theme")
      assertEquals(0xFF80CBC4.toInt(), framework.getRGB(20, 20))
      val background = framework.getRGB(100, 200)
      assertEquals(0xFF, background ushr 24)
      assertTrue("Expected a dark background, got ${Integer.toHexString(background)}", (background and 0xFF) < 0x80)

      // showBackground=false makes the background transparent.
      val transparent = renderLayout("main", mapOf("theme" to "GreenAccent", "showBackground" to "false"), "main_transparent")
      assertEquals(0xFF00FF00.toInt(), transparent.getRGB(20, 20))
      assertEquals(0, transparent.getRGB(100, 200) ushr 24)

      // backgroundColor replaces the window background, and widthDp and heightDp size the layout's parent. Values are trimmed.
      val sized =
        renderLayout(
          "main",
          mapOf("theme" to "GreenAccent", "backgroundColor" to " #FF0000FF ", "widthDp" to " 50 ", "heightDp" to "40 "),
          "main_sized",
        )
      assertEquals(100, sized.width)
      assertEquals(80, sized.height)
      assertEquals(0xFF0000FF.toInt(), sized.getRGB(80, 60))

      // widthDp and heightDp can be larger than the device screen (100x150dp), and the other dimension still fills the screen.
      val wide = renderLayout("main", mapOf("theme" to "GreenAccent", "widthDp" to "150"), "main_wide")
      assertEquals(300, wide.width)
      assertEquals(300, wide.height)
      assertEquals(0xFF00FF00.toInt(), wide.getRGB(20, 20))
      assertEquals(0xFFFFFFFF.toInt(), wide.getRGB(250, 250))
      val tall = renderLayout("main", mapOf("theme" to "GreenAccent", "heightDp" to "200"), "main_tall")
      assertEquals(200, tall.width)
      assertEquals(400, tall.height)
      assertEquals(0xFFFFFFFF.toInt(), tall.getRGB(150, 350))

      // -1 is an undefined size, as in Compose's @Preview: the layout's parent fills the screen.
      val undefined = renderLayout("main", mapOf("theme" to "GreenAccent", "widthDp" to "-1", "heightDp" to " -1 "), "main_undefined")
      assertEquals(200, undefined.width)
      assertEquals(300, undefined.height)
      assertEquals(0xFFFFFFFF.toInt(), undefined.getRGB(100, 200))

      // <merge> layouts render, and uiMode selects night resources.
      assertEquals(0xFFFF0000.toInt(), renderLayout("merged").getRGB(20, 20))
      assertEquals(0xFF0000FF.toInt(), renderLayout("merged", mapOf("uiMode" to "33"), "merged_night").getRGB(20, 20))
    }
  }

  @Test
  fun testRenderLayoutScreenshot_honorsMergeParentTag() {
    val resFolder = tmpFolder.newFolder("res_layout_merge_parent")
    File(resFolder, "layout")
      .apply { mkdirs() }
      .apply {
        // Uses non-default tools:orientation="vertical" (declared before android:orientation="horizontal") and tools:layout_height
        // to verify xmlns:tools hoisting and tools: override precedence end-to-end.
        resolve("merge_linear.xml")
          .writeText(
            """
            <merge xmlns:a="http://schemas.android.com/apk/res/android"
                xmlns:t="http://schemas.android.com/tools"
                t:parentTag="android.widget.LinearLayout"
                t:orientation="vertical"
                a:orientation="horizontal"
                a:background="#FF0000FF"
                a:layout_width="wrap_content"
                t:layout_height="120dp">
                <View a:layout_width="20dp" a:layout_height="20dp" a:background="#FFFF0000" />
                <View a:layout_width="20dp" a:layout_height="20dp" a:background="#FF00FF00" />
            </merge>
            """
              .trimIndent()
          )
        resolve("merge_or_frame.xml")
          .writeText(
            """
            <merge xmlns:android="http://schemas.android.com/apk/res/android"
                xmlns:tools="http://schemas.android.com/tools"
                tools:parentTag="LinearLayout"
                tools:orientation="vertical">
                <View android:layout_width="20dp" android:layout_height="20dp" android:background="#FFFF0000" />
                <View android:layout_width="20dp" android:layout_height="20dp" android:background="#FF00FF00" />
            </merge>
            """
              .trimIndent()
          )
        resolve("merge_unset_attr.xml")
          .writeText(
            """
            <merge xmlns:android="http://schemas.android.com/apk/res/android"
                xmlns:tools="http://schemas.android.com/tools"
                tools:parentTag="LinearLayout"
                android:orientation="vertical"
                tools:orientation=""
                android:background="#FF0000FF"
                tools:background="">
                <View android:layout_width="20dp" android:layout_height="20dp" android:background="#FFFF0000" />
                <View android:layout_width="20dp" android:layout_height="20dp" android:background="#FF00FF00" />
            </merge>
            """
              .trimIndent()
          )
      }
    File(resFolder, "layout-land")
      .apply { mkdirs() }
      .apply {
        resolve("merge_linear.xml")
          .writeText(
            """
            <merge xmlns:android="http://schemas.android.com/apk/res/android"
                xmlns:tools="http://schemas.android.com/tools"
                tools:parentTag="LinearLayout"
                android:orientation="horizontal">
                <View android:layout_width="20dp" android:layout_height="20dp" android:background="#FFFF0000" />
                <View android:layout_width="20dp" android:layout_height="20dp" android:background="#FF00FF00" />
            </merge>
            """
              .trimIndent()
          )
        // Non-merge qualifier variant: children overlap in FrameLayout so green covers red at (20, 20).
        resolve("merge_or_frame.xml")
          .writeText(
            """
            <FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
                android:layout_width="match_parent"
                android:layout_height="match_parent">
                <View android:layout_width="20dp" android:layout_height="20dp" android:background="#FFFF0000" />
                <View android:layout_width="20dp" android:layout_height="20dp" android:background="#FF00FF00" />
            </FrameLayout>
            """
              .trimIndent()
          )
      }

    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        resourceDirs = listOf(resFolder.absolutePath),
        namespace = "com.example.app",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
      .bootstrap()
      .use { renderer ->
        val outputDir = tmpFolder.newFolder("out_merge_parent")
        fun renderLayout(name: String, device: String, id: String): BufferedImage {
          val result =
            renderer
              .render(
                LayoutScreenshot(
                  methodFQN = "R.layout.$name",
                  previewParams = mapOf("device" to device, "backgroundColor" to "#FFFFFFFF"),
                  previewId = id,
                ),
                outputDir.absolutePath,
              )
              .single()
          assertThat(result.error).isNull()
          return ImageIO.read(File(outputDir, result.imagePath))
        }

        // Portrait (320dpi => 2px/dp): t:orientation="vertical" overrides a:orientation="horizontal", stacking red above green.
        val portrait = renderLayout("merge_linear", "spec:width=200px,height=300px,dpi=320", "merge_portrait")
        assertThat(portrait.getRGB(20, 20)).isEqualTo(0xFFFF0000.toInt())
        assertThat(portrait.getRGB(20, 60)).isEqualTo(0xFF00FF00.toInt())
        // t:layout_height="120dp" (240px) fills blue below the children and stops before y=260; wrap_content stops before x=60.
        assertThat(portrait.getRGB(20, 200)).isEqualTo(0xFF0000FF.toInt())
        assertThat(portrait.getRGB(20, 260)).isEqualTo(0xFFFFFFFF.toInt())
        assertThat(portrait.getRGB(60, 20)).isEqualTo(0xFFFFFFFF.toInt())

        // Landscape selects layout-land/merge_linear.xml with horizontal LinearLayout: red sits left of green.
        val landscape = renderLayout("merge_linear", "spec:width=300px,height=200px,dpi=320", "merge_landscape")
        assertThat(landscape.getRGB(20, 20)).isEqualTo(0xFFFF0000.toInt())
        assertThat(landscape.getRGB(60, 20)).isEqualTo(0xFF00FF00.toInt())
        assertThat(landscape.getRGB(20, 60)).isEqualTo(0xFFFFFFFF.toInt())

        // Portrait uses <merge tools:parentTag="LinearLayout" tools:orientation="vertical">; landscape switches to non-merge FrameLayout.
        val variantPortrait = renderLayout("merge_or_frame", "spec:width=200px,height=300px,dpi=320", "variant_portrait")
        assertThat(variantPortrait.getRGB(20, 20)).isEqualTo(0xFFFF0000.toInt())
        assertThat(variantPortrait.getRGB(20, 60)).isEqualTo(0xFF00FF00.toInt())
        val variantLandscape = renderLayout("merge_or_frame", "spec:width=300px,height=200px,dpi=320", "variant_landscape")
        assertThat(variantLandscape.getRGB(20, 20)).isEqualTo(0xFF00FF00.toInt())
        assertThat(variantLandscape.getRGB(20, 60)).isEqualTo(0xFFFFFFFF.toInt())

        // tools:orientation="" unsets android:orientation="vertical" (falling back to horizontal) and tools:background="" unsets blue.
        val unsetAttr = renderLayout("merge_unset_attr", "spec:width=300px,height=200px,dpi=320", "merge_unset_attr")
        assertThat(unsetAttr.getRGB(20, 20)).isEqualTo(0xFFFF0000.toInt())
        assertThat(unsetAttr.getRGB(60, 20)).isEqualTo(0xFF00FF00.toInt())
        assertThat(unsetAttr.getRGB(20, 60)).isEqualTo(0xFFFFFFFF.toInt())

        val resolvedRequest =
          RenderRequest(
            configurationModifier = {},
            xmlLayoutsProvider = { sequenceOf("<FrameLayout/>") },
            xmlLayoutResolver = { _, _ ->
              """
              <FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
                  android:layout_width="match_parent" android:layout_height="match_parent">
                <View android:layout_width="20dp" android:layout_height="20dp" android:background="#FF123456" />
              </FrameLayout>
              """
                .trimIndent()
            },
          )
        val (_, resolvedResult) = renderer.render(resolvedRequest, renderImage = true).single()
        try {
          assertThat(resolvedResult.renderResult.status).isEqualTo(Result.Status.SUCCESS)
          assertThat(resolvedResult.renderedImage.copy?.getRGB(10, 10)).isEqualTo(0xFF123456.toInt())
        } finally {
          Disposer.dispose(resolvedResult)
        }
      }
  }

  @Test
  fun testRenderLayoutScreenshot_invalidParametersReturnErrors() {
    val resFolder = tmpFolder.newFolder("res_layout_invalid")
    File(resFolder, "layout")
      .apply { mkdirs() }
      .resolve("empty.xml")
      .writeText(
        """
        <FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
            android:layout_width="match_parent" android:layout_height="match_parent" />
        """
          .trimIndent()
      )
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        resourceDirs = listOf(resFolder.absolutePath),
        namespace = "com.example.app",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_layout_invalid")

    bootstrapper.bootstrap().use { renderer ->
      fun error(params: Map<String, String>): String? =
        renderer
          .render(LayoutScreenshot(methodFQN = "R.layout.empty", previewParams = params, previewId = "empty"), outputDir.absolutePath)
          .single()
          .error
          ?.message

      assertThat(error(mapOf("apiLevel" to "abc"))).contains("Parameter 'apiLevel' must be an integer, got: 'abc'")
      assertThat(error(mapOf("apiLevel" to "0"))).contains("Parameter 'apiLevel' must be -1 (undefined) or an API level between")
      assertThat(error(mapOf("fontScale" to "abc"))).contains("Parameter 'fontScale' must be a valid float number, got: 'abc'")
      assertThat(error(mapOf("fontScale" to "NaN"))).contains("Parameter 'fontScale' must be a valid float number, got: 'NaN'")
      assertThat(error(mapOf("fontScale" to "0"))).contains("Parameter 'fontScale' must be strictly positive")
      assertThat(error(mapOf("widthDp" to "abc"))).contains("Parameter 'widthDp' must be an integer, got: 'abc'")
      assertThat(error(mapOf("widthDp" to "0"))).contains("Dimension 'widthDp' must be positive")
      assertThat(error(mapOf("heightDp" to "abc"))).contains("Parameter 'heightDp' must be an integer, got: 'abc'")
      assertThat(error(mapOf("uiMode" to "night"))).contains("Parameter 'uiMode' must be an integer, got: 'night'")
      assertThat(error(mapOf("uiMode" to "48"))).contains("Parameter 'uiMode' must be a valid Configuration.UI_MODE_* bitmask, got: 48")
      assertThat(error(mapOf("wallpaper" to "red"))).contains("Parameter 'wallpaper' must be an integer, got: 'red'")
      assertThat(error(mapOf("wallpaper" to "4"))).contains("Parameter 'wallpaper' must be -1 (none) or between 0 and 3, got: 4")
      val invalidShowBgResult =
        renderer
          .render(
            LayoutScreenshot(methodFQN = "R.layout.empty", previewParams = mapOf("showBackground" to "yes"), previewId = "bad_show_bg"),
            outputDir.absolutePath,
          )
          .single()
      assertThat(invalidShowBgResult.error?.status).isEqualTo("VALIDATION_ERROR")
      assertThat(invalidShowBgResult.error?.message).contains("Invalid showBackground 'yes': expected true or false")
      val invalidThemeResult =
        renderer
          .render(
            LayoutScreenshot(methodFQN = "R.layout.empty", previewParams = mapOf("theme" to "@color/accent"), previewId = "bad_theme"),
            outputDir.absolutePath,
          )
          .single()
      assertThat(invalidThemeResult.error?.status).isEqualTo("VALIDATION_ERROR")
      assertThat(invalidThemeResult.error?.message).contains("Invalid theme '@color/accent'")
      assertThat(error(mapOf("backgroundColor" to "red"))).contains("Parameter 'backgroundColor' must be #RGB, #ARGB, #RRGGBB, #AARRGGBB")
      assertThat(error(mapOf("backgroundColor" to "0xFF0000FF")))
        .contains("Parameter 'backgroundColor' must be #RGB, #ARGB, #RRGGBB, #AARRGGBB")
      assertNull(error(mapOf("fontScale" to "1.5", "uiMode" to "33", "showBackground" to "False", "widthDp" to "200")))
      assertNull(
        error(
          mapOf(
            "widthDp" to " 100 ",
            "heightDp" to " -1 ",
            "apiLevel" to " 34 ",
            "fontScale" to " 1.5 ",
            "locale" to " fr ",
            "wallpaper" to " -1 ",
            "showBackground" to " true ",
            "backgroundColor" to " ?android:attr/colorBackground ",
          )
        )
      )
    }
  }

  @Test
  fun testRenderLayoutScreenshot_missingLayoutReturnsError() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "com.example.app",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_layout_missing").absolutePath

    val result =
      bootstrapper.bootstrap().use { renderer ->
        renderer.render(LayoutScreenshot(methodFQN = "R.layout.missing", previewId = "missing"), outputDir).single()
      }

    assertNotNull(result.error)
    assertTrue(result.error?.message?.contains("Layout resource '@layout/missing' not found") == true)
  }

  @Test
  fun testRenderUnsupportedResourceScreenshot_returnsError() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "com.example.app",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_unsupported_resource").absolutePath
    val screenshot = UnsupportedResourceScreenshot(methodFQN = "R.menu.main", previewId = "main", resourceType = ResourceType.MENU)

    val results = bootstrapper.bootstrap().use { renderer -> renderer.render(screenshot, outputDir) }

    assertEquals(1, results.size)
    val result = results[0]
    assertEquals("main", result.previewId)
    assertEquals("menu${File.separator}main_0.png", result.imagePath)
    assertNotNull(result.error)
    assertTrue(result.error?.message?.contains("Previews of menu resources are not supported") == true)
  }

  private fun createUiToolingJar(supportedParameters: String): File {
    val writer = ClassWriter(0)
    writer.visit(
      Opcodes.V17,
      Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL or Opcodes.ACC_SUPER,
      "androidx/compose/ui/tooling/PreviewDeviceSpec",
      null,
      "java/lang/Object",
      null,
    )
    writer
      .visitField(
        Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL,
        "SUPPORTED_PARAMETERS",
        "Ljava/lang/String;",
        null,
        supportedParameters,
      )
      .visitEnd()
    writer.visitEnd()
    val jar = tmpFolder.newFile()
    JarOutputStream(jar.outputStream()).use { out ->
      out.putNextEntry(JarEntry("androidx/compose/ui/tooling/PreviewDeviceSpec.class"))
      out.write(writer.toByteArray())
      out.closeEntry()
    }
    return jar
  }

  @Test
  fun testRenderWithScrollToDeviceSpec() {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib").absolutePathString()
    val outputDir = tmpFolder.newFolder("output_scroll_to")
    // language=xml
    val tallLayout =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="wrap_content"
          android:layout_height="wrap_content"
          android:orientation="vertical">
          <View
              android:layout_width="200dp"
              android:layout_height="600dp"
              android:background="#FFFF0000" />
      </LinearLayout>
      """
        .trimIndent()

    fun bootstrapper(uiToolingJar: File) =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = listOf(uiToolingJar.absolutePath),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath,
      )

    val supportedUiTooling = createUiToolingJar("windowPosture,expand,maxHeight,maxWidth,scrollTo")
    bootstrapper(supportedUiTooling).bootstrap().use { renderer ->
      val parentSpec = "spec:parent=pixel_7,scrollTo=end"
      val validCompose =
        ComposeScreenshot(
          previewId = "valid_scroll_to",
          methodFQN = "com.example.ScrollToPreviewKt.ValidScrollTo",
          previewParams = mapOf("device" to parentSpec),
          methodParams = emptyList(),
        )
      val resolved = validCompose.toPreviewElement(renderer.module).resolveLayouts().single()
      assertThat(resolved.deviceSpec).isEqualTo(parentSpec)
      assertThat(resolved.expandSettings).isNull()
      assertThat(resolved.xmlLayout).contains("tools:device=\"$parentSpec\"")

      // Validation must accept scrollTo=end and reject invalid scrollTo values.
      val validResult = renderer.render(validCompose, outputDir.absolutePath).single()
      assertThat(validResult.error?.status).isNotEqualTo("VALIDATION_ERROR")

      val invalidCompose =
        ComposeScreenshot(
          previewId = "invalid_scroll_to",
          methodFQN = "com.example.ScrollToPreviewKt.InvalidScrollTo",
          previewParams = mapOf("device" to "spec:parent=pixel_7,scrollTo=middle"),
          methodParams = emptyList(),
        )
      val invalidResult = renderer.render(invalidCompose, outputDir.absolutePath).single()
      assertThat(invalidResult.error?.status).isEqualTo("VALIDATION_ERROR")
      assertThat(invalidResult.error?.message).contains("'scrollTo' must be 'end'")

      // scrollTo renders at the fixed device size (not expanded) and succeeds end-to-end.
      val customSpec = "spec:width=200dp,height=200dp,dpi=160,scrollTo=end"
      val preview =
        xmlPreviewScreenshot(
          fqn = "com.example.ScrollToPreviewKt.ScrollToXml",
          xmlLayout = tallLayout,
          previewParams = mapOf("device" to customSpec, "showSystemUi" to "true"),
        )
      val xmlResult = renderer.render(preview, outputDir.absolutePath, RenderConfiguration(allowShowDecorations = true)).single()
      assertThat(xmlResult.error).isNull()
      val image = ImageIO.read(File(outputDir, xmlResult.imagePath))
      assertThat(image.width).isEqualTo(200)
      assertThat(image.height).isEqualTo(200)

      val element =
        SingleComposePreviewElementInstance.forTesting<Unit>(
          "com.example.ScrollToPreviewKt.ScrollToResolved",
          configuration = PreviewConfiguration.cleanAndGet(device = customSpec),
        )
      val request =
        RenderRequest.withResolvedLayouts(
          configurationModifier = element::applyTo,
          resolvedLayoutsProvider = { sequenceOf(ResolvedScreenshotLayout(tallLayout, deviceSpec = customSpec)) },
        )
      val (_, renderResult, layout) = renderer.renderResolvedLayouts(request).single()
      try {
        assertThat(renderResult.renderResult.status).isEqualTo(Result.Status.SUCCESS)
        assertThat(renderResult.renderingMode).isNotEqualTo(RenderingMode.V_SCROLL)
        assertThat(renderResult.renderingMode).isNotEqualTo(RenderingMode.H_SCROLL)
        assertThat(renderResult.renderedImage.height).isAtMost(200)
        assertThat(layout.expandSettings).isNull()
        assertThat(renderResult.logger.messages).isEmpty()
      } finally {
        Disposer.dispose(renderResult)
      }
    }

    // Older ui-tooling without scrollTo still renders at device size and logs the unsupported-parameter warning.
    val olderUiTooling = createUiToolingJar("windowPosture,expand,maxHeight,maxWidth")
    bootstrapper(olderUiTooling).bootstrap().use { renderer ->
      val customSpec = "spec:width=200dp,height=200dp,dpi=160,scrollTo=end"
      val element =
        SingleComposePreviewElementInstance.forTesting<Unit>(
          "com.example.ScrollToPreviewKt.ScrollToUnsupported",
          configuration = PreviewConfiguration.cleanAndGet(device = customSpec),
        )
      val request =
        RenderRequest.withResolvedLayouts(
          configurationModifier = element::applyTo,
          resolvedLayoutsProvider = { sequenceOf(ResolvedScreenshotLayout(tallLayout, deviceSpec = customSpec)) },
        )
      val (_, renderResult, layout) = renderer.renderResolvedLayouts(request).single()
      try {
        assertThat(renderResult.renderResult.status).isEqualTo(Result.Status.SUCCESS)
        assertThat(renderResult.renderedImage.height).isAtMost(200)
        assertThat(layout.expandSettings).isNull()
        assertThat(renderResult.logger.messages.map { it.html })
          .contains("scrollTo in the device spec requires a newer version of androidx.compose.ui:ui-tooling and will be ignored.")
      } finally {
        Disposer.dispose(renderResult)
      }
    }
  }

  @Test
  fun testRenderLayoutScreenshot_rendersRecyclerViewDefaultAndToolsItems() {
    val standaloneLoader = DefaultModuleClassLoader(parent = null, classPath = emptyList(), projectClassPath = emptyList())
    try {
      for (fqcn in
        listOf(
          "com.android.layoutlib.bridge.android.androidx.Adapter",
          "com.android.layoutlib.bridge.android.androidx.Adapter\$ViewHolder",
          "com.android.layoutlib.bridge.android.androidx.Adapter\$MyTextView",
          "com.android.layoutlib.bridge.android.support.Adapter",
          "com.android.layoutlib.bridge.android.support.Adapter\$ViewHolder",
          "com.android.layoutlib.bridge.android.support.Adapter\$MyTextView",
        )) {
        assertThat(standaloneLoader.loadClassBytes(fqcn)).isNotNull()
      }
      assertThrows(ClassNotFoundException::class.java) {
        standaloneLoader.loadClassBytes("com.android.layoutlib.bridge.android.androidx.Unknown")
      }
    } finally {
      standaloneLoader.dispose()
    }

    val resFolder = tmpFolder.newFolder("res_recyclerview")
    File(resFolder, "layout")
      .apply { mkdirs() }
      .apply {
        resolve("default_rv.xml")
          .writeText(
            """
            <androidx.recyclerview.widget.RecyclerView
                xmlns:android="http://schemas.android.com/apk/res/android"
                android:layout_width="match_parent"
                android:layout_height="match_parent" />
            """
              .trimIndent()
          )
        resolve("item_row.xml")
          .writeText(
            """
            <View xmlns:android="http://schemas.android.com/apk/res/android"
                android:layout_width="match_parent"
                android:layout_height="20dp"
                android:background="#FF00FF00" />
            """
              .trimIndent()
          )
        resolve("tools_rv.xml")
          .writeText(
            """
            <androidx.recyclerview.widget.RecyclerView
                xmlns:android="http://schemas.android.com/apk/res/android"
                xmlns:tools="http://schemas.android.com/tools"
                android:layout_width="match_parent"
                android:layout_height="match_parent"
                tools:itemCount="3"
                tools:listitem="@layout/item_row" />
            """
              .trimIndent()
          )
      }

    val aarSpecs =
      listOf(
        "androidx.recyclerview" to "androidx/recyclerview/recyclerview/1.3.2/recyclerview-1.3.2.aar",
        "androidx.customview" to "androidx/customview/customview/1.1.0/customview-1.1.0.aar",
        "androidx.customview.poolingcontainer" to
          "androidx/customview/customview-poolingcontainer/1.0.0/customview-poolingcontainer-1.0.0.aar",
        "androidx.core" to "androidx/core/core/1.15.0/core-1.15.0.aar",
      )
    val rSrcDir = tmpFolder.newFolder("rv_r_src")
    val rJavaFiles = mutableListOf<String>()
    val extractedAarJars = aarSpecs.mapIndexed { index, (pkg, mavenPath) ->
      val aarFile = TestUtils.getLocalMavenRepoFile(mavenPath).toFile()
      assertWithMessage("Missing prebuilt AAR: $aarFile").that(aarFile.isFile).isTrue()
      val outJar = File(tmpFolder.root, "rv_dep_$index.jar")
      ZipFile(aarFile).use { zip ->
        val entry = zip.getEntry("classes.jar")
        assertWithMessage("Missing classes.jar in $aarFile").that(entry).isNotNull()
        zip.getInputStream(entry).use { Files.copy(it, outJar.toPath()) }
        zip.getEntry("res/values/values.xml")?.let { valuesEntry ->
          val outValues = File(resFolder, "values/aar_${index}_values.xml").apply { parentFile.mkdirs() }
          zip.getInputStream(valuesEntry).use { Files.copy(it, outValues.toPath()) }
        }
        zip.getEntry("R.txt")?.let { rTxtEntry ->
          val fieldsByType = linkedMapOf<String, MutableList<String>>()
          zip.getInputStream(rTxtEntry).bufferedReader().useLines { lines ->
            for (line in lines) {
              val trimmed = line.trim()
              if (trimmed.isEmpty()) continue
              val parts = trimmed.split(' ', limit = 4)
              val fieldType = parts[0]
              val resType = parts[1]
              val name = parts[2]
              val rhs = parts[3]
              val decl =
                if (fieldType == "int[]") {
                  "public static int[] $name = new int[] $rhs;"
                } else {
                  "public static int $name = $rhs;"
                }
              fieldsByType.getOrPut(resType) { mutableListOf() }.add(decl)
            }
          }
          val rJava =
            File(rSrcDir, "${pkg.replace('.', '/')}/R.java")
              .apply { parentFile.mkdirs() }
              .also { file ->
                file.writeText(
                  buildString {
                    appendLine("package $pkg;")
                    appendLine("public final class R {")
                    for ((resType, decls) in fieldsByType) {
                      appendLine("  public static final class $resType {")
                      decls.forEach { appendLine("    $it") }
                      appendLine("  }")
                    }
                    appendLine("}")
                  }
                )
              }
          rJavaFiles.add(rJava.absolutePath)
        }
      }
      outJar.absolutePath
    }
    val directJarPaths =
      listOf(
          "androidx/collection/collection-jvm/1.5.0/collection-jvm-1.5.0.jar",
          "org/jetbrains/kotlin/kotlin-stdlib/2.0.21/kotlin-stdlib-2.0.21.jar",
        )
        .map { mavenPath ->
          val jarFile = TestUtils.getLocalMavenRepoFile(mavenPath).toFile()
          assertWithMessage("Missing prebuilt JAR: $jarFile").that(jarFile.isFile).isTrue()
          jarFile.absolutePath
        }

    val rOutDir = tmpFolder.newFolder("rv_r_classes")
    val compiler = ToolProvider.getSystemJavaCompiler()
    assertWithMessage("System Java compiler is required").that(compiler).isNotNull()
    assertThat(compiler.run(null, null, null, *(listOf("-d", rOutDir.absolutePath) + rJavaFiles).toTypedArray())).isEqualTo(0)

    val rJarFile = File(tmpFolder.root, "rv_r.jar")
    ZipOutputStream(FileOutputStream(rJarFile)).use { zos ->
      rOutDir
        .walkTopDown()
        .filter { it.isFile && it.extension == "class" }
        .forEach { cls ->
          val rel = rOutDir.toPath().relativize(cls.toPath()).toString().replace('\\', '/')
          zos.putNextEntry(ZipEntry(rel))
          Files.copy(cls.toPath(), zos)
          zos.closeEntry()
        }
    }

    val depsClassPath = extractedAarJars + directJarPaths + listOf(rJarFile.absolutePath)
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = layoutlibPath.resolve("data/fonts").absolutePathString(),
        resourceApkPath = null,
        resourceDirs = listOf(resFolder.absolutePath),
        namespace = "com.example.app",
        classPath = depsClassPath,
        projectClassPath = emptyList(),
        rClassJars = listOf(rJarFile.absolutePath),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val outputDir = tmpFolder.newFolder("output_recyclerview")
    val device = "spec:width=200px,height=400px,dpi=160"

    bootstrapper.bootstrap().use { renderer ->
      val defaultResult =
        renderer
          .render(
            LayoutScreenshot(
              methodFQN = "R.layout.default_rv",
              previewParams = mapOf("device" to device, "backgroundColor" to "#FFFFFFFF"),
              previewId = "default_rv",
            ),
            outputDir.absolutePath,
            RenderConfiguration(includeComponentTree = true),
          )
          .single()
      assertThat(defaultResult.error).isNull()
      val defaultTree = outputDir.resolve(defaultResult.componentTreePath!!).bufferedReader().use { readComponentTreeFromJson(it) }
      val defaultRvNode = defaultTree.components.single().children!!.single()
      assertThat(defaultRvNode.name).isEqualTo("androidx.recyclerview.widget.RecyclerView")
      assertThat(defaultRvNode.children).isNotEmpty()
      assertThat(defaultRvNode.children!!.first().semantics?.get("text")).isEqualTo("Item 0")

      val toolsResult =
        renderer
          .render(
            LayoutScreenshot(
              methodFQN = "R.layout.tools_rv",
              previewParams = mapOf("device" to device, "theme" to "Theme.Material.Light", "backgroundColor" to "#FFFFFFFF"),
              previewId = "tools_rv",
            ),
            outputDir.absolutePath,
            RenderConfiguration(includeComponentTree = true),
          )
          .single()
      assertThat(toolsResult.error).isNull()
      val toolsTree = outputDir.resolve(toolsResult.componentTreePath!!).bufferedReader().use { readComponentTreeFromJson(it) }
      val toolsRvNode = toolsTree.components.single().children!!.single()
      assertThat(toolsRvNode.name).isEqualTo("androidx.recyclerview.widget.RecyclerView")
      assertThat(toolsRvNode.children).hasSize(3)
      assertThat(toolsRvNode.children!!.map { it.bounds })
        .containsExactly(
          ComponentBounds(0, 0, 200, 20),
          ComponentBounds(0, 20, 200, 40),
          ComponentBounds(0, 40, 200, 60),
        )
        .inOrder()
      val toolsImg = ImageIO.read(outputDir.resolve(toolsResult.imagePath!!))
      // 3 items x 20dp at 160dpi = 60px of green rows at y=0..59, and empty background below y=60.
      for (y in listOf(10, 30, 50)) {
        val px = toolsImg.getRGB(100, y)
        assertThat((px ushr 16) and 0xFF).isEqualTo(0)
        assertThat((px ushr 8) and 0xFF).isGreaterThan(0xF0)
        assertThat(px and 0xFF).isEqualTo(0)
      }
      assertThat(toolsImg.getRGB(100, 100)).isEqualTo(toolsImg.getRGB(100, 350))
      assertThat(toolsImg.getRGB(100, 100)).isNotEqualTo(toolsImg.getRGB(100, 10))
    }
  }

  @Test
  fun testRecordRenderTimeoutExtractsBudgetAndTriggersPostRequestCheck() {
    StaticPreviewCallbackRunner.globalRenderThreadTimeoutState.reset()
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    try {
      bootstrapper.bootstrap().use { renderer ->
        renderer.callbackRunner.renderThreadRecoveryTimeoutMs = 10L
        renderer.callbackRunner.postRequestRecoveryTimeoutMs = 10L

        // Non-timeout throwables must not record a timeout.
        renderer.recordRenderTimeout("pkg.PreviewKt.NotATimeout", IllegalStateException("other failure"))
        assertThat(StaticPreviewCallbackRunner.globalRenderThreadTimeoutState.evaluateAfterRequest())
          .isEqualTo(RenderThreadTimeoutState.PostRequestProbePlan.Ready)
        assertNull(renderer.checkRenderThreadPoisoned())

        // Wrapped RenderExecutor TimeoutException extracts its budget (12345ms) and triggers recovery probing.
        renderer.recordRenderTimeout(
          "pkg.PreviewKt.NoImageTimeout",
          ExecutionException(TimeoutException("The render action was too slow to execute (12345ms)")),
        )
        val errors = mutableListOf<String>()
        val available =
          renderer.callbackRunner.ensureRenderThreadAvailable(
            runAsyncOnRenderThread = { CompletableFuture() },
            reportError = { msg, _ -> errors.add(msg) },
          )
        assertThat(available).isFalse()
        assertThat(errors.single()).contains("pkg.PreviewKt.NoImageTimeout")
        assertThat(errors.single()).contains("12345ms")

        // Plain TimeoutException without an embedded budget falls back to RENDER_TIMEOUT_SECONDS (100000ms) and null previewName defaults
        // to "preview".
        StaticPreviewCallbackRunner.globalRenderThreadTimeoutState.reset()
        renderer.recordRenderTimeout(null, TimeoutException("Plain timeout"))
        val fallbackErrors = mutableListOf<String>()
        val availableFallback =
          renderer.callbackRunner.ensureRenderThreadAvailable(
            runAsyncOnRenderThread = { CompletableFuture() },
            reportError = { msg, _ -> fallbackErrors.add(msg) },
          )
        assertThat(availableFallback).isFalse()
        assertThat(fallbackErrors.single()).contains("(preview)")
        assertThat(fallbackErrors.single()).contains("100000ms")

        // Healthy render thread recovers when checkRenderThreadPoisoned() probes it after a recorded timeout.
        StaticPreviewCallbackRunner.globalRenderThreadTimeoutState.reset()
        renderer.callbackRunner.postRequestRecoveryTimeoutMs = 5_000L
        renderer.recordRenderTimeout("pkg.PreviewKt.Recovered", TimeoutException("Plain timeout"))
        assertNull(renderer.checkRenderThreadPoisoned())
      }
    } finally {
      StaticPreviewCallbackRunner.globalRenderThreadTimeoutState.reset()
    }
  }

  @Test
  fun testNoImageRenderTimeoutRecordsTimeoutAndFailsPostRequestCheckWhenRenderThreadBlocked() {
    StaticPreviewCallbackRunner.globalRenderThreadTimeoutState.reset()
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val outputDir = tmpFolder.newFolder("output_no_image_timeout").absolutePath
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "com.example",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val blockLatch = CountDownLatch(1)
    try {
      // Case 1: inflateTask future fails with TimeoutException during Renderer.render(..., renderImage = false).
      bootstrapper.bootstrap().use { throwingBootstrapped ->
        Renderer(
            project = throwingBootstrapped.project,
            module = throwingBootstrapped.module,
            renderService = throwingBootstrapped.renderService,
            baseConfiguration = throwingBootstrapped.baseConfiguration,
            moduleClassLoaderManager = throwingBootstrapped.moduleClassLoaderManager,
            inflateTask = {
              CompletableFuture.failedFuture(TimeoutException("The render action was too slow to execute (12345ms)"))
            },
          )
          .use { throwingInflateRenderer ->
            throwingInflateRenderer.callbackRunner.postRequestRecoveryTimeoutMs = 20L
            val noImageConfig = RenderConfiguration(includeComponentTree = true, renderImage = false)
            val throwingResults =
              throwingInflateRenderer.render(
                xmlPreviewScreenshot("com.example.PreviewKt.ThrowingNoImage", "<LinearLayout/>"),
                outputDir,
                noImageConfig,
              )
            assertThat(throwingResults).hasSize(1)
            assertThat(throwingResults.single().error).isNotNull()

            // Hold the render thread while checkRenderThreadPoisoned() probes so it times out and returns the recorded culprit + budget.
            val blockerStarted = CountDownLatch(1)
            RenderService.getRenderAsyncActionExecutor().runAsyncAction {
              blockerStarted.countDown()
              blockLatch.await(10, TimeUnit.SECONDS)
            }
            assertTrue(blockerStarted.await(5, TimeUnit.SECONDS))
            try {
              val throwingPoisoned = throwingInflateRenderer.checkRenderThreadPoisoned()
              assertThat(throwingPoisoned).contains("com.example.PreviewKt.ThrowingNoImage")
              assertThat(throwingPoisoned).contains("12345ms")
            } finally {
              blockLatch.countDown()
              RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS)
            }
          }
      }

      // Case 2: inflateTask returns an unsuccessful RenderResult carrying a TimeoutException (e.g. 100000ms).
      StaticPreviewCallbackRunner.globalRenderThreadTimeoutState.reset()
      val resultTimeoutLatch = CountDownLatch(1)
      bootstrapper.bootstrap().use { resultBootstrapped ->
        Renderer(
            project = resultBootstrapped.project,
            module = resultBootstrapped.module,
            renderService = resultBootstrapped.renderService,
            baseConfiguration = resultBootstrapped.baseConfiguration,
            moduleClassLoaderManager = resultBootstrapped.moduleClassLoaderManager,
            inflateTask = {
              val resultLogger = resultBootstrapped.renderService.createLogger(resultBootstrapped.project)
              CompletableFuture.completedFuture(
                resultBootstrapped.createRenderTaskErrorResult(
                  resultLogger,
                  TimeoutException("The render action was too slow to execute (100000ms)"),
                )
              )
            },
          )
          .use { resultInflateRenderer ->
            resultInflateRenderer.callbackRunner.postRequestRecoveryTimeoutMs = 20L
            val noImageConfig = RenderConfiguration(includeComponentTree = true, renderImage = false)
            val errorResults =
              resultInflateRenderer.render(
                xmlPreviewScreenshot("com.example.PreviewKt.ResultNoImage", "<LinearLayout/>"),
                outputDir,
                noImageConfig,
              )
            assertThat(errorResults).hasSize(1)
            assertThat(errorResults.single().error).isNotNull()

            val blocker2Started = CountDownLatch(1)
            RenderService.getRenderAsyncActionExecutor().runAsyncAction {
              blocker2Started.countDown()
              resultTimeoutLatch.await(10, TimeUnit.SECONDS)
            }
            assertTrue(blocker2Started.await(5, TimeUnit.SECONDS))
            try {
              val resultPoisoned = resultInflateRenderer.checkRenderThreadPoisoned()
              assertThat(resultPoisoned).contains("com.example.PreviewKt.ResultNoImage")
              assertThat(resultPoisoned).contains("100000ms")
            } finally {
              resultTimeoutLatch.countDown()
              RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS)
            }
          }
      }
    } finally {
      blockLatch.countDown()
      runCatching { RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS) }
      StaticPreviewCallbackRunner.globalRenderThreadTimeoutState.reset()
    }
  }

  @Test
  fun testDirectRenderTimeoutRecordsTimeoutAndFailsPostRequestCheckWhenRenderThreadBlocked() {
    StaticPreviewCallbackRunner.globalRenderThreadTimeoutState.reset()
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "com.example",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    val xmlRequest = RenderRequest({}, { sequenceOf("<LinearLayout/>") })
    try {
      // Case 1: renderImage = true, executeCallbacks = false fails with TimeoutException from renderTaskAction.
      bootstrapper.bootstrap().use { throwingBootstrapped ->
        Renderer(
            project = throwingBootstrapped.project,
            module = throwingBootstrapped.module,
            renderService = throwingBootstrapped.renderService,
            baseConfiguration = throwingBootstrapped.baseConfiguration,
            moduleClassLoaderManager = throwingBootstrapped.moduleClassLoaderManager,
            renderTaskAction = {
              CompletableFuture.failedFuture(TimeoutException("The render action was too slow to execute (12345ms)"))
            },
          )
          .use { throwingRenderer ->
            throwingRenderer.callbackRunner.postRequestRecoveryTimeoutMs = 20L
            val (_, throwingResult) = throwingRenderer.render(xmlRequest, renderImage = true).single()
            try {
              assertThat(throwingResult.renderResult.isSuccess).isFalse()
            } finally {
              Disposer.dispose(throwingResult)
            }

            val blockLatch = CountDownLatch(1)
            val blockerStarted = CountDownLatch(1)
            RenderService.getRenderAsyncActionExecutor().runAsyncAction {
              blockerStarted.countDown()
              blockLatch.await(10, TimeUnit.SECONDS)
            }
            assertTrue(blockerStarted.await(5, TimeUnit.SECONDS))
            try {
              val poisoned = throwingRenderer.checkRenderThreadPoisoned()
              assertThat(poisoned).contains("12345ms")
            } finally {
              blockLatch.countDown()
              RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS)
            }
          }
      }

      // Case 2: renderImage = true, executeCallbacks = false returns an unsuccessful RenderResult carrying TimeoutException.
      StaticPreviewCallbackRunner.globalRenderThreadTimeoutState.reset()
      bootstrapper.bootstrap().use { resultBootstrapped ->
        Renderer(
            project = resultBootstrapped.project,
            module = resultBootstrapped.module,
            renderService = resultBootstrapped.renderService,
            baseConfiguration = resultBootstrapped.baseConfiguration,
            moduleClassLoaderManager = resultBootstrapped.moduleClassLoaderManager,
            renderTaskAction = {
              val resultLogger = resultBootstrapped.renderService.createLogger(resultBootstrapped.project)
              CompletableFuture.completedFuture(
                resultBootstrapped.createRenderTaskErrorResult(
                  resultLogger,
                  TimeoutException("The render action was too slow to execute (100000ms)"),
                )
              )
            },
          )
          .use { resultRenderer ->
            resultRenderer.callbackRunner.postRequestRecoveryTimeoutMs = 20L
            val (_, errorResult) = resultRenderer.render(xmlRequest, renderImage = true).single()
            try {
              assertThat(errorResult.renderResult.isSuccess).isFalse()
            } finally {
              Disposer.dispose(errorResult)
            }

            val blockLatch = CountDownLatch(1)
            val blockerStarted = CountDownLatch(1)
            RenderService.getRenderAsyncActionExecutor().runAsyncAction {
              blockerStarted.countDown()
              blockLatch.await(10, TimeUnit.SECONDS)
            }
            assertTrue(blockerStarted.await(5, TimeUnit.SECONDS))
            try {
              val poisoned = resultRenderer.checkRenderThreadPoisoned()
              assertThat(poisoned).contains("100000ms")
            } finally {
              blockLatch.countDown()
              RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS)
            }
          }
      }
    } finally {
      runCatching { RenderService.getRenderAsyncActionExecutor().runAsyncAction {}.get(10, TimeUnit.SECONDS) }
      StaticPreviewCallbackRunner.globalRenderThreadTimeoutState.reset()
    }
  }

  @Test
  fun testClipImageToShapeMasksCircularAndCapsuleRegionsWithoutMutatingSource() {
    val semiTransparentGreen = 0x8000FF00.toInt()
    val width = 40
    val height = 40
    val source = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val fill = IntArray(width * height) { semiTransparentGreen }
    source.setRGB(0, 0, width, height, fill, 0, width)

    val circle = Ellipse2D.Double(0.0, 0.0, width.toDouble(), height.toDouble())
    val clippedCircle = clipImageToShape(source, circle)

    assertThat(clippedCircle.type).isEqualTo(BufferedImage.TYPE_INT_ARGB)
    assertThat(clippedCircle.width).isEqualTo(width)
    assertThat(clippedCircle.height).isEqualTo(height)
    for ((x, y) in listOf(0 to 0, width - 1 to 0, 0 to height - 1, width - 1 to height - 1)) {
      assertWithMessage("corner ($x, $y)").that(clippedCircle.getRGB(x, y)).isEqualTo(0)
    }
    assertThat(clippedCircle.getRGB(width / 2, height / 2)).isEqualTo(semiTransparentGreen)
    assertThat(source.getRGB(0, 0)).isEqualTo(semiTransparentGreen)

    val capsule = RoundRectangle2D.Double(0.0, 0.0, width.toDouble(), height.toDouble(), 20.0, 20.0)
    val clippedCapsule = clipImageToShape(source, capsule)
    assertThat(clippedCapsule.getRGB(0, 0)).isEqualTo(0)
    assertThat(clippedCapsule.getRGB(width / 2, 1)).isEqualTo(semiTransparentGreen)

    val singlePixel = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, semiTransparentGreen) }
    val clippedSinglePixel = clipImageToShape(singlePixel, Ellipse2D.Double(0.0, 0.0, 1.0, 1.0))
    assertThat(clippedSinglePixel.getRGB(0, 0)).isEqualTo(semiTransparentGreen)

    val premulSource = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE).apply { setRGB(0, 0, width, height, fill, 0, width) }
    val clippedPremul = clipImageToShape(premulSource, circle)
    assertThat(clippedPremul.type).isEqualTo(BufferedImage.TYPE_INT_ARGB)
    assertThat(clippedPremul.getRGB(0, 0)).isEqualTo(0)
    assertThat(clippedPremul.getRGB(width / 2, height / 2)).isEqualTo(semiTransparentGreen)
  }

  @Test
  fun testCropImageCopiesSubregionPreservingAlphaAndSource() {
    val source = BufferedImage(6, 5, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until 5) {
      for (x in 0 until 6) {
        val alpha = 0x40 + y * 0x20
        val argb = (alpha shl 24) or ((x * 30) shl 16) or ((y * 40) shl 8) or 0x55
        source.setRGB(x, y, argb)
      }
    }

    val cropped = cropImage(source, srcX = 2, srcY = 1, width = 3, height = 2)

    assertThat(cropped.type).isEqualTo(BufferedImage.TYPE_INT_ARGB)
    assertThat(cropped.width).isEqualTo(3)
    assertThat(cropped.height).isEqualTo(2)
    for (y in 0 until 2) {
      for (x in 0 until 3) {
        assertWithMessage("pixel ($x, $y)").that(cropped.getRGB(x, y)).isEqualTo(source.getRGB(x + 2, y + 1))
      }
    }

    val premulSource = BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB_PRE)
    val semiTransparentGreen = 0x8000FF00.toInt()
    premulSource.setRGB(1, 1, semiTransparentGreen)
    val croppedPremul = cropImage(premulSource, srcX = 1, srcY = 1, width = 2, height = 2)
    assertThat(croppedPremul.type).isEqualTo(BufferedImage.TYPE_INT_ARGB)
    assertThat(croppedPremul.getRGB(0, 0)).isEqualTo(semiTransparentGreen)
  }
}

/** A [PreviewScreenshot] whose preview element cannot be created: [toPreviewElement] throws the result of [failure]. */
private data class FailingPreviewScreenshot(
  override val methodFQN: String,
  override val previewId: String,
  override val previewParams: Map<String, String> = emptyMap(),
  override val previewWrapperFqn: String? = null,
  private val failure: () -> Throwable,
) : PreviewScreenshot {
  override fun toPreviewElement(module: StandaloneRenderModelModule): ScreenshotPreviewElement = throw failure()
}
