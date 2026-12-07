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

package com.android.tools.screenshot.renderer

import com.android.tools.render.RenderConfiguration
import com.android.tools.render.common.PreviewScreenshot
import com.android.tools.render.common.PreviewScreenshotResult
import com.android.tools.render.compose.ComposeScreenshot
import com.google.common.truth.Truth.assertThat
import java.io.Closeable
import java.io.InvalidClassException
import java.io.Serializable
import org.junit.Assert.assertThrows
import org.junit.Test

class RendererTest {

  private val sampleScreenshot =
    ComposeScreenshot(
      methodFQN = "com.example.FeedKt.FeedPreview",
      methodParams = emptyList(),
      previewParams = emptyMap(),
      previewId = "FeedPreview",
      discoverPreviews = false,
    )

  /** Child-first classloader that isolates `com.android.tools.render.*` and test fake classes to exercise real `copyObject` calls. */
  private class IsolatingClassLoader(
    parent: ClassLoader,
    private val isolatedPrefixes: List<String>,
    private val blockedClasses: Set<String> = emptySet(),
  ) : ClassLoader(parent) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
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

  class FullFakeIsolatedRenderer : Closeable {
    var twoArgCalls: Int = 0
    var threeArgCalls: Int = 0
    var lastIncludeComponentTree: Boolean? = null
    var lastRenderImage: Boolean? = null
    var closed: Boolean = false
    var closeCalls: Int = 0

    fun render(screenshot: PreviewScreenshot, outputFolderPath: String): List<PreviewScreenshotResult> {
      twoArgCalls++
      return listOf(PreviewScreenshotResult(screenshot.previewId, screenshot.methodFQN, "$outputFolderPath/two_arg.png", null))
    }

    fun render(
      screenshot: PreviewScreenshot,
      outputFolderPath: String,
      configuration: RenderConfiguration,
    ): List<PreviewScreenshotResult> {
      threeArgCalls++
      lastIncludeComponentTree = configuration.includeComponentTree
      lastRenderImage = configuration.renderImage
      return listOf(
        PreviewScreenshotResult(
          screenshot.previewId,
          screenshot.methodFQN,
          "$outputFolderPath/three_arg.png",
          null,
          componentTreePath = "pkg/tree_0.json",
        )
      )
    }

    override fun close() {
      closed = true
      closeCalls++
    }
  }

  class LegacyTwoArgOnlyIsolatedRenderer : Closeable {
    fun render(screenshot: PreviewScreenshot, outputFolderPath: String): List<PreviewScreenshotResult> =
      listOf(PreviewScreenshotResult(screenshot.previewId, screenshot.methodFQN, "$outputFolderPath/legacy.png", null))

    override fun close() {}
  }

  class SkewedDeserializationIsolatedRenderer : Closeable {
    class SkewedResultPayload : Serializable {
      private fun readObject(input: java.io.ObjectInputStream) {
        throw ClassNotFoundException("simulated class absent from host classloader")
      }
    }

    fun render(
      screenshot: PreviewScreenshot,
      outputFolderPath: String,
      configuration: RenderConfiguration,
    ): List<Any> = listOf(SkewedResultPayload())

    override fun close() {}
  }

  class ThrowingIsolatedRenderer : Closeable {
    var mode: String = "oom"

    fun render(
      screenshot: PreviewScreenshot,
      outputFolderPath: String,
      configuration: RenderConfiguration,
    ): List<PreviewScreenshotResult> {
      when (mode) {
        "oom" -> throw OutOfMemoryError("simulated OOM")
        "interrupted" -> throw InterruptedException("simulated interrupt")
        "invalid_class" -> throw InvalidClassException("simulated serialVersionUID skew")
        else -> throw IllegalStateException("other")
      }
    }

    override fun close() {}
  }

  @Test
  fun render_defaultConfigUsesTwoArgAndNonDefaultUsesThreeArgAcrossIsolatedClassLoader() {
    val isolatedLoader =
      IsolatingClassLoader(
        parent = javaClass.classLoader,
        isolatedPrefixes =
          listOf(
            "com.android.tools.render.",
            "com.android.tools.rendering.compose.",
            FullFakeIsolatedRenderer::class.java.name,
          ),
      )
    val fakeClass = isolatedLoader.loadClass(FullFakeIsolatedRenderer::class.java.name)
    assertThat(fakeClass.classLoader).isSameInstanceAs(isolatedLoader)
    val fakeInstance = fakeClass.getDeclaredConstructor().newInstance() as Closeable

    val renderer = Renderer(isolatedLoader, fakeInstance)

    // Default RenderConfiguration() hits 2-arg overload.
    val twoArgResults = renderer.render(sampleScreenshot, "/tmp/out")
    assertThat(twoArgResults).hasSize(1)
    assertThat(twoArgResults.single().imagePath).isEqualTo("/tmp/out/two_arg.png")
    assertThat(fakeClass.getMethod("getTwoArgCalls").invoke(fakeInstance)).isEqualTo(1)
    assertThat(fakeClass.getMethod("getThreeArgCalls").invoke(fakeInstance)).isEqualTo(0)

    // Non-default RenderConfiguration crosses isolated ClassLoader and hits 3-arg overload.
    val threeArgResults =
      renderer.render(sampleScreenshot, "/tmp/blame", RenderConfiguration(includeComponentTree = true, renderImage = true))
    assertThat(threeArgResults).hasSize(1)
    assertThat(threeArgResults.single().componentTreePath).isEqualTo("pkg/tree_0.json")
    assertThat(fakeClass.getMethod("getThreeArgCalls").invoke(fakeInstance)).isEqualTo(1)
    assertThat(fakeClass.getMethod("getLastIncludeComponentTree").invoke(fakeInstance)).isEqualTo(true)
    assertThat(fakeClass.getMethod("getLastRenderImage").invoke(fakeInstance)).isEqualTo(true)

    renderer.close()
    assertThat(fakeClass.getMethod("getClosed").invoke(fakeInstance)).isEqualTo(true)
    assertThat(fakeClass.getMethod("getCloseCalls").invoke(fakeInstance)).isEqualTo(1)

    // Calling close() again is idempotent, and subsequent render() calls fail fast.
    renderer.close()
    assertThat(fakeClass.getMethod("getCloseCalls").invoke(fakeInstance)).isEqualTo(1)
    assertThrows(IllegalStateException::class.java) { renderer.render(sampleScreenshot, "/tmp/out") }
    assertThrows(IllegalStateException::class.java) {
      renderer.render(sampleScreenshot, "/tmp/blame", RenderConfiguration(includeComponentTree = true, renderImage = true))
    }
  }

  @Test
  fun render_versionSkewPropagatesOnNonDefaultConfiguration() {
    val nonDefault = RenderConfiguration(includeComponentTree = true, renderImage = true)

    // 1. Legacy renderer without 3-arg render: default 2-arg render still works, non-default throws NoSuchMethodException.
    val legacyLoader =
      IsolatingClassLoader(
        javaClass.classLoader,
        listOf("com.android.tools.render.", LegacyTwoArgOnlyIsolatedRenderer::class.java.name),
      )
    val legacyInstance =
      legacyLoader.loadClass(LegacyTwoArgOnlyIsolatedRenderer::class.java.name).getDeclaredConstructor().newInstance() as Closeable
    val legacyRenderer = Renderer(legacyLoader, legacyInstance)
    assertThat(legacyRenderer.render(sampleScreenshot, "/tmp/out")).hasSize(1)
    assertThrows(NoSuchMethodException::class.java) { legacyRenderer.render(sampleScreenshot, "/tmp/out", nonDefault) }

    // 2. RenderConfiguration class missing in isolated loader -> ClassNotFoundException.
    val missingConfigLoader =
      IsolatingClassLoader(
        javaClass.classLoader,
        listOf("com.android.tools.render.", FullFakeIsolatedRenderer::class.java.name),
        blockedClasses = setOf(RenderConfiguration::class.java.name),
      )
    val fakeInstance =
      missingConfigLoader.loadClass(FullFakeIsolatedRenderer::class.java.name).getDeclaredConstructor().newInstance() as Closeable
    assertThrows(ClassNotFoundException::class.java) {
      Renderer(missingConfigLoader, fakeInstance).render(sampleScreenshot, "/tmp/out", nonDefault)
    }

    // 3. InvalidClassException (ObjectStreamException) inside target -> unwrapped and rethrown.
    val skewLoader =
      IsolatingClassLoader(
        javaClass.classLoader,
        listOf("com.android.tools.render.", ThrowingIsolatedRenderer::class.java.name),
      )
    val skewClass = skewLoader.loadClass(ThrowingIsolatedRenderer::class.java.name)
    val skewInstance = skewClass.getDeclaredConstructor().newInstance() as Closeable
    skewClass.getMethod("setMode", String::class.java).invoke(skewInstance, "invalid_class")
    assertThrows(InvalidClassException::class.java) {
      Renderer(skewLoader, skewInstance).render(sampleScreenshot, "/tmp/out", nonDefault)
    }

    // 4. ClassNotFoundException during result copy-back across classloaders -> propagated.
    val resultSkewLoader =
      IsolatingClassLoader(
        javaClass.classLoader,
        listOf(
          "com.android.tools.render.",
          SkewedDeserializationIsolatedRenderer::class.java.name,
        ),
      )
    val resultSkewInstance =
      resultSkewLoader.loadClass(SkewedDeserializationIsolatedRenderer::class.java.name).getDeclaredConstructor().newInstance() as Closeable
    assertThrows(ClassNotFoundException::class.java) {
      Renderer(resultSkewLoader, resultSkewInstance).render(sampleScreenshot, "/tmp/out", nonDefault)
    }
  }

  @Test
  fun render_unwrapsAndRethrowsFatalErrorsFromInvocationTargetException() {
    val nonDefault = RenderConfiguration(includeComponentTree = true, renderImage = true)
    val loader =
      IsolatingClassLoader(
        javaClass.classLoader,
        listOf("com.android.tools.render.", ThrowingIsolatedRenderer::class.java.name),
      )
    val clazz = loader.loadClass(ThrowingIsolatedRenderer::class.java.name)
    val instance = clazz.getDeclaredConstructor().newInstance() as Closeable
    val renderer = Renderer(loader, instance)

    clazz.getMethod("setMode", String::class.java).invoke(instance, "oom")
    assertThrows(OutOfMemoryError::class.java) { renderer.render(sampleScreenshot, "/tmp/out", nonDefault) }

    clazz.getMethod("setMode", String::class.java).invoke(instance, "interrupted")
    try {
      assertThrows(InterruptedException::class.java) { renderer.render(sampleScreenshot, "/tmp/out", nonDefault) }
      assertThat(Thread.currentThread().isInterrupted).isTrue()
    } finally {
      Thread.interrupted()
    }
  }
}
