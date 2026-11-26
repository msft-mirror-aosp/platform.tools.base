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

import java.io.Serializable

/**
 * Expand/scrollTo device spec usage and limit diagnostics for a single rendered preview.
 *
 * @param expandAxis The requested expand axis (`"vertical"` or `"horizontal"`), or `null` when not expanding.
 * @param hasCustomMaxSize Whether `maxHeight` or `maxWidth` was explicitly specified in the device spec.
 * @param scrollTo The requested scroll target (`"end"`), or `null` when not set.
 * @param hitExpandSizeCap Whether an expanded render reached the effective `maxHeight`/`maxWidth` cap (or 4096 px default).
 * @param hitMaxImageSizeLimit Whether the measured layout exceeded `RenderTask.MAX_IMAGE_SIZE` (8 MP) and was downscaled.
 * @param unsupportedUiToolingFallback Whether the project's `ui-tooling` lacked support for the requested parameter(s).
 */
data class PreviewRenderMetrics(
  val expandAxis: String? = null,
  val hasCustomMaxSize: Boolean = false,
  val scrollTo: String? = null,
  val hitExpandSizeCap: Boolean = false,
  val hitMaxImageSizeLimit: Boolean = false,
  val unsupportedUiToolingFallback: Boolean = false,
) : Serializable {
  companion object {
    private const val serialVersionUID: Long = 1L
  }
}
