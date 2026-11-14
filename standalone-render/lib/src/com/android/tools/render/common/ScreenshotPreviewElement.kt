/*
 * Copyright (C) 2024 The Android Open Source Project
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

import com.android.tools.configurations.Configuration
import com.android.tools.preview.ConfigurablePreviewElement
import com.android.tools.preview.applyTo
import com.android.tools.preview.config.ExpandSettings
import com.android.tools.preview.config.parseExpandSettings

/**
 * Represents a resolved preview layout along with an optional display name from a parameter provider (e.g.
 * [androidx.compose.ui.tooling.preview.PreviewParameterProvider.getDisplayName]).
 *
 * @param deviceSpec The raw `device` string of the preview (e.g. `"spec:parent=pixel_7,expand=vertical"`), or null if not set.
 * @param expandSettings The [ExpandSettings] of the preview, parsed from [deviceSpec] by default, null if the render area of the preview
 *   does not grow to fit its scrollable content.
 */
data class ResolvedScreenshotLayout(
  val xmlLayout: String,
  val displayName: String? = null,
  val deviceSpec: String? = null,
  val expandSettings: ExpandSettings? = deviceSpec?.let { parseExpandSettings(it) },
)

/** Interface required to be implemented for a [PreviewScreenshot] to be rendered. */
interface ScreenshotPreviewElement : ConfigurablePreviewElement<Unit> {
  /**
   * Whether to render without the window background, so that areas the preview does not draw stay transparent, when the preview is
   * rendered with ([showDecorations] true) or without system UI decorations. By default, false.
   */
  fun usesTransparentBackground(showDecorations: Boolean): Boolean = false

  /**
   * Whether to expand the rendered canvas to fit the root view's bounds when decorations are disabled, rather than clamping it to the
   * device screen.
   */
  val expandToContent: Boolean
    get() = false

  /**
   * Applies the configuration of this preview, such as its device, to [configuration].
   *
   * By default, a preview without a device keeps the device of [configuration], like Android Studio does for this kind of preview.
   */
  fun applyToConfiguration(configuration: Configuration) {
    applyTo(configuration)
  }

  /**
   * This method returns a sequence of XML layouts for each preview.
   *
   * By default, extracts [ResolvedScreenshotLayout.xmlLayout] from [resolveLayouts].
   */
  fun resolveXmlLayouts(): Sequence<String> = resolveLayouts().map { it.xmlLayout }

  /**
   * This method returns a sequence of [ResolvedScreenshotLayout] for each preview, preserving any metadata such as custom parameter display
   * names.
   *
   * By default, wraps each XML layout from [resolveXmlLayouts] with a null display name.
   */
  fun resolveLayouts(): Sequence<ResolvedScreenshotLayout> = resolveXmlLayouts().map { ResolvedScreenshotLayout(it) }

  /**
   * Returns the XML layout to render for [layout] under [configuration].
   *
   * By default, returns [ResolvedScreenshotLayout.xmlLayout]. Implementations whose wrapper XML depends on configuration-selected
   * resources (such as `<merge tools:parentTag>` layouts with qualifier variants) can override this.
   */
  fun resolveXmlLayout(layout: ResolvedScreenshotLayout, configuration: Configuration): String = layout.xmlLayout
}
