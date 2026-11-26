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

package com.android.tools.render

import com.android.ide.common.rendering.api.RecyclableImage
import com.android.ide.common.rendering.api.Result
import com.android.ide.common.rendering.api.SessionParams.RenderingMode
import com.android.ide.common.rendering.api.ViewInfo
import com.android.testutils.TestUtils
import com.android.tools.configurations.Configuration
import com.android.tools.preview.ConfigurablePreviewElement
import com.android.tools.preview.PreviewConfiguration
import com.android.tools.preview.SingleComposePreviewElementInstance
import com.android.tools.preview.applyTo
import com.android.tools.render.common.PreviewScreenshot
import com.android.tools.render.common.ResolvedScreenshotLayout
import com.android.tools.render.common.ScreenshotPreviewElement
import com.android.tools.render.compose.ComposeScreenshot
import com.android.tools.rendering.RenderLogger
import com.android.tools.rendering.RenderResult
import com.android.tools.rendering.RenderResultStats
import com.android.tools.rendering.compose.unsupportedComposePreviewDeviceSpecWarning
import com.google.common.collect.ImmutableList
import com.google.common.collect.ImmutableMap
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.util.Disposer
import java.awt.Dimension
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.absolutePathString
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

class PreviewRenderMetricsTest {
  @get:Rule val temporaryFolder = TemporaryFolder()

  @get:Rule val renderTest = RenderTestRule()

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
    val jar = temporaryFolder.newFile()
    JarOutputStream(jar.outputStream()).use { out ->
      out.putNextEntry(JarEntry("androidx/compose/ui/tooling/PreviewUtilsKt.class"))
      out.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
      out.closeEntry()
      out.putNextEntry(JarEntry("androidx/compose/ui/tooling/PreviewDeviceSpec.class"))
      out.write(writer.toByteArray())
      out.closeEntry()
    }
    return jar
  }

  private fun <T> withRenderer(classPath: List<File> = emptyList(), block: (Renderer) -> T): T {
    val layoutlibPath = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = classPath.map { it.absolutePath },
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibPath.absolutePathString(),
      )
    return bootstrapper.bootstrap().use(block)
  }

  private fun configForDeviceSpec(renderer: Renderer, deviceSpec: String): Configuration =
    renderer.baseConfiguration.clone().also { config ->
      SingleComposePreviewElementInstance.forTesting<Unit>(
          "com.example.MetricsPreviewKt.Preview",
          configuration = PreviewConfiguration.cleanAndGet(device = deviceSpec),
        )
        .applyTo(config)
    }

  private fun createRenderResult(
    renderer: Renderer,
    status: Result.Status = Result.Status.SUCCESS,
    width: Int,
    height: Int,
    renderingMode: RenderingMode,
    logger: RenderLogger = RenderLogger(),
    rootViews: List<ViewInfo> = emptyList(),
    systemRootViews: List<ViewInfo> = emptyList(),
  ): RenderResult =
    RenderResult(
      { throw NotImplementedError() },
      renderer.project,
      renderer.module,
      logger,
      null,
      false,
      if (status == Result.Status.SUCCESS) status.createResult() else status.createResult("Render error", null),
      ImmutableList.copyOf(rootViews),
      ImmutableList.copyOf(systemRootViews),
      RecyclableImage.NULL,
      ImmutableMap.of(),
      ImmutableMap.of(),
      null,
      Dimension(width, height),
      RenderResultStats.EMPTY,
      renderingMode,
    )

  private fun solidViewLayout(widthDp: Int, heightDp: Int): String =
    """
    <?xml version="1.0" encoding="utf-8"?>
    <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:orientation="vertical">
        <View
            android:layout_width="${widthDp}dp"
            android:layout_height="${heightDp}dp"
            android:background="#FFFF0000" />
    </LinearLayout>
    """
      .trimIndent()

  private fun xmlPreviewScreenshot(
    fqn: String,
    xmlLayout: String,
    previewParams: Map<String, String>,
  ): PreviewScreenshot =
    object : PreviewScreenshot {
      override val methodFQN = fqn
      override val previewParams = previewParams
      override val previewId = "${fqn}_screenshot"
      override val previewWrapperFqn: String? = null

      override fun toPreviewElement(module: StandaloneRenderModelModule): ScreenshotPreviewElement {
        val delegate = ComposeScreenshot(methodFQN, emptyList(), previewParams, previewId).toPreviewElement(module)
        return object : ScreenshotPreviewElement, ConfigurablePreviewElement<Unit> by delegate {
          override fun resolveXmlLayouts(): Sequence<String> = sequenceOf(xmlLayout)

          override fun resolveLayouts(): Sequence<ResolvedScreenshotLayout> =
            sequenceOf(
              ResolvedScreenshotLayout(
                xmlLayout = xmlLayout,
                displayName = null,
                deviceSpec = delegate.configuration.deviceSpec.takeIf { it.isNotEmpty() },
              )
            )
        }
      }
    }

  @Test
  fun returnsNullWhenExpandAndScrollToAreAbsent() {
    withRenderer { renderer ->
      val config = renderer.baseConfiguration.clone()
      val result = createRenderResult(renderer, width = 400, height = 800, renderingMode = RenderingMode.NORMAL)
      try {
        assertThat(computePreviewRenderMetrics(null, result, config)).isNull()
        assertThat(computePreviewRenderMetrics("", result, config)).isNull()
        assertThat(computePreviewRenderMetrics("id:pixel_7", result, config)).isNull()
        assertThat(computePreviewRenderMetrics("spec:width=411dp,height=891dp", result, config)).isNull()
      } finally {
        Disposer.dispose(result)
      }
    }
  }

  @Test
  fun verticalHitExpandSizeCapBoundaries() {
    withRenderer { renderer ->
      // maxHeight=1000dp at 320dpi => 2000px cap
      val spec = "spec:width=411dp,height=891dp,dpi=320,expand=vertical,maxHeight=1000dp"
      val config = configForDeviceSpec(renderer, spec)

      val belowCap = createRenderResult(renderer, width = 822, height = 1999, renderingMode = RenderingMode.V_SCROLL)
      val atCap = createRenderResult(renderer, width = 822, height = 2000, renderingMode = RenderingMode.V_SCROLL)
      val wrongMode = createRenderResult(renderer, width = 822, height = 2000, renderingMode = RenderingMode.SHRINK)

      val defaultSpec = "spec:width=411dp,height=891dp,dpi=320,expand=vertical"
      val defaultConfig = configForDeviceSpec(renderer, defaultSpec)
      val belowDefaultCap = createRenderResult(renderer, width = 822, height = 4095, renderingMode = RenderingMode.V_SCROLL)
      val atDefaultCap = createRenderResult(renderer, width = 822, height = 4096, renderingMode = RenderingMode.V_SCROLL)

      try {
        val belowMetrics = computePreviewRenderMetrics(spec, belowCap, config)!!
        assertThat(belowMetrics.expandAxis).isEqualTo("vertical")
        assertThat(belowMetrics.hasCustomMaxSize).isTrue()
        assertThat(belowMetrics.hitExpandSizeCap).isFalse()

        assertThat(computePreviewRenderMetrics(spec, atCap, config)!!.hitExpandSizeCap).isTrue()
        assertThat(computePreviewRenderMetrics(spec, wrongMode, config)!!.hitExpandSizeCap).isFalse()

        val belowDefaultMetrics = computePreviewRenderMetrics(defaultSpec, belowDefaultCap, defaultConfig)!!
        assertThat(belowDefaultMetrics.hasCustomMaxSize).isFalse()
        assertThat(belowDefaultMetrics.hitExpandSizeCap).isFalse()
        assertThat(computePreviewRenderMetrics(defaultSpec, atDefaultCap, defaultConfig)!!.hitExpandSizeCap).isTrue()
      } finally {
        Disposer.dispose(belowCap)
        Disposer.dispose(atCap)
        Disposer.dispose(wrongMode)
        Disposer.dispose(belowDefaultCap)
        Disposer.dispose(atDefaultCap)
      }
    }
  }

  @Test
  fun horizontalHitExpandSizeCapBoundaries() {
    withRenderer { renderer ->
      // maxWidth=500dp at 320dpi => 1000px cap
      val spec = "spec:width=411dp,height=891dp,dpi=320,expand=horizontal,maxWidth=500dp"
      val config = configForDeviceSpec(renderer, spec)

      val belowCap = createRenderResult(renderer, width = 999, height = 1000, renderingMode = RenderingMode.H_SCROLL)
      val atCap = createRenderResult(renderer, width = 1000, height = 1000, renderingMode = RenderingMode.H_SCROLL)
      val wrongMode = createRenderResult(renderer, width = 1000, height = 1000, renderingMode = RenderingMode.V_SCROLL)

      try {
        val belowMetrics = computePreviewRenderMetrics(spec, belowCap, config)!!
        assertThat(belowMetrics.expandAxis).isEqualTo("horizontal")
        assertThat(belowMetrics.hasCustomMaxSize).isTrue()
        assertThat(belowMetrics.hitExpandSizeCap).isFalse()

        assertThat(computePreviewRenderMetrics(spec, atCap, config)!!.hitExpandSizeCap).isTrue()
        assertThat(computePreviewRenderMetrics(spec, wrongMode, config)!!.hitExpandSizeCap).isFalse()
      } finally {
        Disposer.dispose(belowCap)
        Disposer.dispose(atCap)
        Disposer.dispose(wrongMode)
      }
    }
  }

  @Test
  fun decoratedPreviewUsesRootViewsForHitExpandSizeCap() {
    withRenderer { renderer ->
      // maxHeight=500dp at 320dpi => 1000px cap, smaller than the decorated screen height (1782px).
      val spec = "spec:width=411dp,height=891dp,dpi=320,expand=vertical,maxHeight=500dp"
      val config = configForDeviceSpec(renderer, spec)

      val belowCapWithDecorations =
        createRenderResult(
          renderer,
          width = 822,
          height = 1782,
          renderingMode = RenderingMode.V_SCROLL,
          rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 50, 822, 650)),
          systemRootViews = listOf(ViewInfo("DecorView", null, 0, 0, 822, 1782)),
        )
      val atCapWithDecorations =
        createRenderResult(
          renderer,
          width = 4096,
          height = 2500,
          renderingMode = RenderingMode.V_SCROLL,
          rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 50, 822, 1050)),
          systemRootViews = listOf(ViewInfo("DecorView", null, 0, 0, 4096, 2500)),
        )

      try {
        val belowMetrics = computePreviewRenderMetrics(spec, belowCapWithDecorations, config)!!
        assertThat(belowMetrics.hitExpandSizeCap).isFalse()
        assertThat(belowMetrics.hitMaxImageSizeLimit).isFalse()

        val atMetrics = computePreviewRenderMetrics(spec, atCapWithDecorations, config)!!
        assertThat(atMetrics.hitExpandSizeCap).isTrue()
        assertThat(atMetrics.hitMaxImageSizeLimit).isTrue()
      } finally {
        Disposer.dispose(belowCapWithDecorations)
        Disposer.dispose(atCapWithDecorations)
      }

      // End-to-end decorated render with showSystemUi = true and allowShowDecorations = true:
      // content is 100dp while decorated device height is 600dp and maxHeight cap is 500dp.
      val outputDir = temporaryFolder.newFolder("decorated_metrics")
      val uiTooling = createUiToolingJar("expand,maxHeight,maxWidth")
      withRenderer(listOf(uiTooling)) { expandRenderer ->
        val decoratedBelowCapPreview =
          xmlPreviewScreenshot(
            fqn = "com.example.MetricsPreviewKt.DecoratedBelowCap",
            xmlLayout = solidViewLayout(widthDp = 200, heightDp = 100),
            previewParams =
              mapOf(
                "device" to "spec:width=200dp,height=600dp,dpi=160,expand=vertical,maxHeight=500dp",
                "showSystemUi" to "true",
              ),
          )
        val renderedBelow =
          expandRenderer.render(decoratedBelowCapPreview, outputDir.absolutePath, RenderConfiguration(allowShowDecorations = true)).single()
        assertThat(renderedBelow.error).isNull()
        assertThat(renderedBelow.renderMetrics).isNotNull()
        assertThat(renderedBelow.renderMetrics!!.hitExpandSizeCap).isFalse()
        assertThat(renderedBelow.renderMetrics!!.unsupportedUiToolingFallback).isFalse()

        // Content height 600dp reaches maxHeight=500dp cap.
        val decoratedAtCapPreview =
          xmlPreviewScreenshot(
            fqn = "com.example.MetricsPreviewKt.DecoratedAtCap",
            xmlLayout = solidViewLayout(widthDp = 200, heightDp = 600),
            previewParams =
              mapOf(
                "device" to "spec:width=200dp,height=200dp,dpi=160,expand=vertical,maxHeight=500dp",
                "showSystemUi" to "true",
              ),
          )
        val renderedAt =
          expandRenderer.render(decoratedAtCapPreview, outputDir.absolutePath, RenderConfiguration(allowShowDecorations = true)).single()
        assertThat(renderedAt.error).isNull()
        assertThat(renderedAt.renderMetrics).isNotNull()
        assertThat(renderedAt.renderMetrics!!.hitExpandSizeCap).isTrue()
        assertThat(renderedAt.renderMetrics!!.unsupportedUiToolingFallback).isFalse()
      }
    }
  }

  @Test
  fun maxImageSizeBoundaryCanvasDimensionsAndRenderImageFalse() {
    withRenderer { renderer ->
      // Exact 8 MP boundary (2048 x 4096) on a 2048x2048dp@160dpi device.
      val spec = "spec:width=2048dp,height=2048dp,dpi=160,expand=vertical,maxHeight=10000dp"
      val config = configForDeviceSpec(renderer, spec)

      val atLimit = createRenderResult(renderer, width = 2048, height = 4096, renderingMode = RenderingMode.V_SCROLL)
      val overLimit = createRenderResult(renderer, width = 2048, height = 4097, renderingMode = RenderingMode.V_SCROLL)

      // Undecorated horizontal expand: rootViews is 4096x525 (2.15 MP), while device canvas height is 2400 (9.83 MP > 8 MP).
      val hExpandSpec = "spec:parent=pixel_7,expand=horizontal"
      val hExpandConfig = configForDeviceSpec(renderer, hExpandSpec)
      val hExpandResult =
        createRenderResult(
          renderer,
          width = 4096,
          height = 525,
          renderingMode = RenderingMode.H_SCROLL,
          rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 4096, 525)),
        )

      // NORMAL mode (scrollTo only) on a 4000x3000 device (12 MP > 8 MP) even when content rootViewDimensions is small.
      val normalLargeDeviceSpec = "spec:width=4000dp,height=3000dp,dpi=160,scrollTo=end"
      val normalLargeDeviceConfig = configForDeviceSpec(renderer, normalLargeDeviceSpec)
      val normalSmallContent = createRenderResult(renderer, width = 500, height = 500, renderingMode = RenderingMode.NORMAL)

      // Wear no-decor fallback: RenderTask disables decor when Device.isWear(device), leaving systemRootViews empty and
      // rootViewDimensions at Dimension(0, 0) while rootViews holds the expanded bounds.
      val wearNoDecorSpec = "spec:parent=wearos_small_round,expand=vertical,maxHeight=20000dp"
      val wearNoDecorConfig = configForDeviceSpec(renderer, wearNoDecorSpec)
      val wearNoDecorResult =
        createRenderResult(
          renderer,
          width = 0,
          height = 0,
          renderingMode = RenderingMode.V_SCROLL,
          rootViews = listOf(ViewInfo("ComposeViewAdapter", null, 0, 0, 384, 30000)),
        )

      try {
        assertThat(computePreviewRenderMetrics(spec, atLimit, config, renderImage = true)!!.hitMaxImageSizeLimit).isFalse()
        assertThat(computePreviewRenderMetrics(spec, overLimit, config, renderImage = true)!!.hitMaxImageSizeLimit).isTrue()
        assertThat(computePreviewRenderMetrics(spec, overLimit, config, renderImage = false)!!.hitMaxImageSizeLimit).isFalse()

        val hExpandMetrics = computePreviewRenderMetrics(hExpandSpec, hExpandResult, hExpandConfig, renderImage = true)!!
        assertThat(hExpandMetrics.hitExpandSizeCap).isTrue()
        assertThat(hExpandMetrics.hitMaxImageSizeLimit).isTrue()

        val wearNoDecorMetrics = computePreviewRenderMetrics(wearNoDecorSpec, wearNoDecorResult, wearNoDecorConfig, renderImage = true)!!
        assertThat(wearNoDecorMetrics.hitExpandSizeCap).isFalse()
        assertThat(wearNoDecorMetrics.hitMaxImageSizeLimit).isTrue()

        assertThat(
            computePreviewRenderMetrics(normalLargeDeviceSpec, normalSmallContent, normalLargeDeviceConfig, renderImage = true)!!
              .hitMaxImageSizeLimit
          )
          .isTrue()
        assertThat(
            computePreviewRenderMetrics(normalLargeDeviceSpec, normalSmallContent, normalLargeDeviceConfig, renderImage = false)!!
              .hitMaxImageSizeLimit
          )
          .isFalse()
      } finally {
        Disposer.dispose(atLimit)
        Disposer.dispose(overLimit)
        Disposer.dispose(hExpandResult)
        Disposer.dispose(wearNoDecorResult)
        Disposer.dispose(normalSmallContent)
      }

      // End-to-end inflate-only (renderImage = false) never sets hitMaxImageSizeLimit = true.
      val outputDir = temporaryFolder.newFolder("inflate_only_metrics")
      val largePreview =
        xmlPreviewScreenshot(
          fqn = "com.example.MetricsPreviewKt.InflateOnlyLarge",
          xmlLayout = solidViewLayout(widthDp = 4000, heightDp = 3000),
          previewParams = mapOf("device" to "spec:width=4000dp,height=3000dp,dpi=160,scrollTo=end"),
        )
      val inflateResult = renderer.render(largePreview, outputDir.absolutePath, RenderConfiguration(renderImage = false)).single()
      assertThat(inflateResult.error).isNull()
      assertThat(inflateResult.renderMetrics).isNotNull()
      assertThat(inflateResult.renderMetrics!!.scrollTo).isEqualTo("end")
      assertThat(inflateResult.renderMetrics!!.hitMaxImageSizeLimit).isFalse()
    }
  }

  @Test
  fun loggerErrorsAndFailedRenderDisableCapAndImageLimitAndReportUnsupportedFallback() {
    withRenderer { renderer ->
      val spec = "spec:width=2048dp,height=2048dp,dpi=160,expand=vertical,maxHeight=1000dp"
      val config = configForDeviceSpec(renderer, spec)

      val warningLogger =
        RenderLogger().apply {
          warning(null, unsupportedComposePreviewDeviceSpecWarning(spec, hasExpandSettings = true) { emptySet() }!!, null, null)
        }
      val failedRender =
        createRenderResult(
          renderer,
          status = Result.Status.ERROR_RENDER_TASK,
          width = 2048,
          height = 10000,
          renderingMode = RenderingMode.V_SCROLL,
          logger = warningLogger,
        )

      val errorLogger = RenderLogger().apply { error(null, "CompositionError", null, null) }
      val loggerErrorRender =
        createRenderResult(
          renderer,
          status = Result.Status.SUCCESS,
          width = 2048,
          height = 10000,
          renderingMode = RenderingMode.V_SCROLL,
          logger = errorLogger,
        )

      val successStatusMissingImage =
        createRenderResult(
          renderer,
          status = Result.Status.SUCCESS,
          width = 2048,
          height = 10000,
          renderingMode = RenderingMode.V_SCROLL,
        )

      try {
        val failedMetrics = computePreviewRenderMetrics(spec, failedRender, config)!!
        assertThat(failedMetrics.hitExpandSizeCap).isFalse()
        assertThat(failedMetrics.hitMaxImageSizeLimit).isFalse()
        assertThat(failedMetrics.unsupportedUiToolingFallback).isTrue()

        val loggerErrorMetrics = computePreviewRenderMetrics(spec, loggerErrorRender, config)!!
        assertThat(loggerErrorMetrics.hitExpandSizeCap).isFalse()
        assertThat(loggerErrorMetrics.hitMaxImageSizeLimit).isFalse()
        assertThat(loggerErrorMetrics.unsupportedUiToolingFallback).isFalse()

        val missingImageMetrics = computePreviewRenderMetrics(spec, successStatusMissingImage, config, isRenderSuccess = false)!!
        assertThat(missingImageMetrics.hitExpandSizeCap).isFalse()
        assertThat(missingImageMetrics.hitMaxImageSizeLimit).isFalse()
      } finally {
        Disposer.dispose(failedRender)
        Disposer.dispose(loggerErrorRender)
        Disposer.dispose(successStatusMissingImage)
      }
    }
  }
}
