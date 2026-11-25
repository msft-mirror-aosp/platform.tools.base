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

import com.android.tools.configurations.Configuration
import com.android.tools.render.common.ResolvedScreenshotLayout

/**
 * Data required to perform rendering by the standalone rendering library:
 *
 * @param configurationModifier A way to apply custom [Configuration] for rendering.
 * @param xmlLayoutsProvider A provider for the XML layouts to render. Generating layouts might require a rendering environment, therefore
 *   we allow their creation to be postponed.
 * @param resolvedLayoutsProvider An optional provider for [ResolvedScreenshotLayout]s. When provided, this preserves layout metadata such
 *   as custom parameter display names (from `PreviewParameterProvider.getDisplayName`) alongside the XML layout strings.
 * @param showDecorations Whether to render device system decorations (status/navigation bars, device frame).
 * @param transparentBackground Whether to render without the window background.
 * @param expandToContent Whether to expand the rendered canvas to fit the root view's bounds when decorations are disabled.
 * @param xmlLayoutResolver Optional configuration-aware XML resolver for each [ResolvedScreenshotLayout]. When null,
 *   [ResolvedScreenshotLayout.xmlLayout] is used directly.
 */
class RenderRequest
@JvmOverloads
constructor(
  val configurationModifier: Configuration.() -> Unit,
  val xmlLayoutsProvider: () -> Sequence<String>,
  val resolvedLayoutsProvider: (() -> Sequence<ResolvedScreenshotLayout>)? = null,
  val showDecorations: Boolean = false,
  val transparentBackground: Boolean = false,
  val expandToContent: Boolean = false,
  val xmlLayoutResolver: ((ResolvedScreenshotLayout, Configuration) -> String)? = null,
) {
  companion object {
    /**
     * Creates a [RenderRequest] from a [resolvedLayoutsProvider], automatically deriving [xmlLayoutsProvider] by extracting
     * [ResolvedScreenshotLayout.xmlLayout] from each layout.
     */
    @JvmOverloads
    fun withResolvedLayouts(
      configurationModifier: Configuration.() -> Unit,
      resolvedLayoutsProvider: () -> Sequence<ResolvedScreenshotLayout>,
      showDecorations: Boolean = false,
      transparentBackground: Boolean = false,
      expandToContent: Boolean = false,
      xmlLayoutResolver: ((ResolvedScreenshotLayout, Configuration) -> String)? = null,
    ): RenderRequest =
      RenderRequest(
        configurationModifier,
        { resolvedLayoutsProvider().map { it.xmlLayout } },
        resolvedLayoutsProvider,
        showDecorations,
        transparentBackground,
        expandToContent,
        xmlLayoutResolver,
      )
  }
}
