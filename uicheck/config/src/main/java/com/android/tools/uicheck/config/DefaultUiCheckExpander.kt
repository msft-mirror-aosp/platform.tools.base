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

package com.android.tools.uicheck.config

import com.android.tools.render.compose.ComposeScreenshot

/** Default UI Check expander for phones, foldables, tablets, and desktops. */
internal object DefaultUiCheckExpander : UiCheckExpander {

  /** Matches any [ComposeScreenshot] not claimed by a more specific expander. */
  override fun matches(base: ComposeScreenshot): Boolean = true

  /**
   * Expands [base] into [UiCheckPreset.DEFAULT] variations (Medium Tablet and 200% font scale), skipping each when [base] already sets its
   * own `device` or `fontScale`.
   */
  override fun expandDefault(base: ComposeScreenshot): List<PlannedPreview> = buildList {
    if (base.previewParams[PARAM_DEVICE].isNullOrBlank()) add(base.withDevice(TABLET))
    if (base.previewParams[PARAM_FONT_SCALE].isNullOrBlank()) add(base.withFontScale(FONT_SCALES.last()))
  }

  /**
   * Expands [base] into all [UiCheckPreset.FULL] variations (window sizes, font scales, opposite theme, and system UI), skipping any
   * variation that matches [base]'s existing configuration.
   */
  override fun expandFull(base: ComposeScreenshot): List<PlannedPreview> {
    val params = base.previewParams
    val showsSystemUi = params.showsSystemUi()
    val currentFontScale = params.fontScale()
    val uiMode = params.uiMode()
    val isNight = (uiMode and UI_MODE_NIGHT_MASK) == UI_MODE_NIGHT_YES
    val flipped = (uiMode and UI_MODE_NIGHT_MASK.inv()) or (if (isNight) UI_MODE_NIGHT_NO else UI_MODE_NIGHT_YES)
    val (themeKey, themeLabel) = if (isNight) "light" to "Light" else "dark" to "Dark"

    return buildList {
      WINDOW_SIZE_DEVICES.filterNot { params[PARAM_DEVICE] == it.spec && showsSystemUi }.forEach { add(base.withDevice(it)) }
      FONT_SCALES.filter { it != currentFontScale }.forEach { add(base.withFontScale(it)) }
      add(base.withVariation(themeKey, themeLabel, mapOf(PARAM_UI_MODE to flipped.toString())))
      if (!showsSystemUi) add(base.withVariation("system_ui", "System UI", mapOf(PARAM_SHOW_SYSTEM_UI to "true")))
    }
  }
}

/** Whether these `@Preview` parameters render system UI, through `showSystemUi` or its `showDecoration` alias. */
private fun Map<String, String>.showsSystemUi(): Boolean =
  this[PARAM_SHOW_SYSTEM_UI].equals("true", ignoreCase = true) || this[PARAM_SHOW_DECORATION].equals("true", ignoreCase = true)

// `android.content.res.Configuration.uiMode` night-mode bitmask and values.
private const val UI_MODE_NIGHT_MASK = 0x30
private const val UI_MODE_NIGHT_NO = 0x10
private const val UI_MODE_NIGHT_YES = 0x20

// UI Check font-scale and reference-device presets (in Android Studio UI Check order).
private val FONT_SCALES = listOf(0.85f, 1.0f, 1.15f, 1.3f, 1.8f, 2.0f)
private val TABLET = DevicePreset("tablet", "Medium Tablet", "spec:width=1280dp,height=800dp,dpi=240")
private val WINDOW_SIZE_DEVICES =
  listOf(
    DevicePreset("phone", "Medium Phone", "spec:width=411dp,height=891dp"),
    DevicePreset("foldable", "Unfolded Foldable", "spec:width=673dp,height=841dp"),
    TABLET,
    DevicePreset("desktop", "Desktop", "spec:width=1920dp,height=1080dp,dpi=160"),
    DevicePreset("landscape", "Medium Phone-Landscape", "spec:width=891dp,height=411dp"),
  )
