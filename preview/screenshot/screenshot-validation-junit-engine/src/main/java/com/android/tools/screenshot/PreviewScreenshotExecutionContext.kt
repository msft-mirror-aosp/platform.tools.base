/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.tools.screenshot

import com.android.tools.preview.multipreview.PreviewMethod
import com.android.tools.screenshot.blame.ClasspathPackageIndex
import com.android.tools.screenshot.renderer.Renderer
import java.io.File
import org.junit.platform.engine.EngineExecutionListener
import org.junit.platform.engine.support.hierarchical.EngineExecutionContext

data class PreviewScreenshotExecutionContext(
  val executionListener: EngineExecutionListener,
  val methodNameToPreview: Map<String, PreviewMethod>,
  val previewImageOutputDir: File,
  val previewDiffImageOutputDir: File,
  val referenceImageDir: File,
  val projectRoot: File,
  val renderer: Renderer? = null,
) : EngineExecutionContext {
  @Volatile private var classpathPackageIndexOverride: ClasspathPackageIndex? = null

  private val defaultClasspathPackageIndex: Lazy<ClasspathPackageIndex> = lazy {
    ClasspathPackageIndex.fromRendererInput()
  }

  internal fun getClasspathPackageIndex(): ClasspathPackageIndex = classpathPackageIndexOverride ?: defaultClasspathPackageIndex.value

  internal fun withClasspathPackageIndex(index: ClasspathPackageIndex): PreviewScreenshotExecutionContext =
    copy().also { it.classpathPackageIndexOverride = index }

  internal fun withRenderer(renderer: Renderer?): PreviewScreenshotExecutionContext =
    copy(renderer = renderer).also { it.classpathPackageIndexOverride = this.classpathPackageIndexOverride }
}
