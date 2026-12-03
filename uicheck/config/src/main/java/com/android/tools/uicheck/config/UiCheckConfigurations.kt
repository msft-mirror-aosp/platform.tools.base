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

import com.android.tools.render.common.PreviewScreenshot
import com.android.tools.render.compose.ComposeScreenshot
import com.android.tools.uicheck.snapshot.UiCheckSnapshot.Companion.DEFAULT_FONT_SCALE
import com.android.tools.visuallint.colorblindmode.ColorBlindMode
import kotlin.math.roundToInt

/**
 * Expands `@Preview`s across UI Check variations, like Android Studio's `UiCheckModeFilter`, so validators can check each preview on other
 * screen sizes, font scales, and themes.
 *
 * Unlike Android Studio, the variations are selected by [UiCheckPreset], a variation that would render the same as the base preview is
 * skipped, and system UI adds a single `showSystemUi` render instead of two navigation and cutout variants. Wear OS previews get Wear OS
 * devices and font scales instead, and their base preview always renders with `showSystemUi`. Color-blind modes are planned for the image
 * of the base preview instead of being rendered again.
 */
object UiCheckConfigurations {

  /**
   * Returns each of [baseScreenshots] followed by its variations for [preset]. Screenshots that are not Compose previews are returned
   * without variations, and only Wear OS previews get Wear OS devices.
   */
  fun plan(
    baseScreenshots: List<PreviewScreenshot>,
    preset: UiCheckPreset = UiCheckPreset.DEFAULT,
  ): List<PlannedPreview> = baseScreenshots.flatMap { expandPreviews(it, preset) }
}

/** Strategy for expanding a [ComposeScreenshot] into UI Check variations for one device family (such as phones/tablets or Wear OS). */
internal interface UiCheckExpander {

  /** Returns whether this expander handles [base]. */
  fun matches(base: ComposeScreenshot): Boolean

  /** Returns the base preview to render (for example, enabling system UI on Wear OS). */
  fun basePreview(base: ComposeScreenshot): ComposeScreenshot = base

  /** Returns the [UiCheckPreset.DEFAULT] variations of [base] (after [basePreview]). */
  fun expandDefault(base: ComposeScreenshot): List<PlannedPreview>

  /** Returns the [UiCheckPreset.FULL] variations of [base] (after [basePreview]). */
  fun expandFull(base: ComposeScreenshot): List<PlannedPreview>
}

/**
 * Returns [base] followed by its variations for [preset], delegating to the first matching [UiCheckExpander]. Non-Compose previews return
 * [base] alone.
 */
private fun expandPreviews(base: PreviewScreenshot, preset: UiCheckPreset): List<PlannedPreview> {
  val label = base.previewParams[PARAM_DEVICE]?.takeIf { it.isNotBlank() } ?: "Base"
  if (base !is ComposeScreenshot) return listOf(PlannedPreview(base, label))

  val expander = EXPANDERS.first { it.matches(base) }
  val checkedBase = expander.basePreview(base)
  val variations =
    when (preset) {
      UiCheckPreset.NONE -> emptyList()
      UiCheckPreset.DEFAULT -> expander.expandDefault(checkedBase)
      UiCheckPreset.FULL -> expander.expandFull(checkedBase)
    }
  val colorBlindModes = if (preset == UiCheckPreset.FULL) COLOR_BLIND_MODES else emptyList()
  return listOf(PlannedPreview(checkedBase, label, colorBlindModes)) + variations
}

/** Returns the `fontScale` of these `@Preview` parameters, or the default font scale when it is unset or not a positive number. */
internal fun Map<String, String>.fontScale(): Float =
  this[PARAM_FONT_SCALE]?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: DEFAULT_FONT_SCALE

/** Returns the `uiMode` of these `@Preview` parameters, or `0` when it is unset or not a number. */
internal fun Map<String, String>.uiMode(): Int = this[PARAM_UI_MODE]?.toIntOrNull() ?: 0

/** Returns a [PlannedPreview] rendering this screenshot on [device] with system UI enabled. */
internal fun ComposeScreenshot.withDevice(device: DevicePreset): PlannedPreview =
  withVariation(device.idSuffix, device.label, mapOf(PARAM_DEVICE to device.spec, PARAM_SHOW_SYSTEM_UI to "true"))

/** Returns a [PlannedPreview] rendering this screenshot at font [scale] (e.g., `"font130"`, `"Font scale 130%"`). */
internal fun ComposeScreenshot.withFontScale(scale: Float): PlannedPreview {
  val percent = (scale * 100).roundToInt()
  return withVariation("font$percent", "Font scale $percent%", mapOf(PARAM_FONT_SCALE to scale.toString()))
}

/**
 * Returns a [PlannedPreview] copying this screenshot with [overrides] applied and [idSuffix] appended to its preview ID. An override of
 * `showSystemUi` also drops the `showDecoration` of this screenshot, which would win over it.
 */
internal fun ComposeScreenshot.withVariation(
  idSuffix: String,
  label: String,
  overrides: Map<String, String>,
): PlannedPreview =
  PlannedPreview(
    copy(previewParams = previewParams.withoutDecorationFor(overrides) + overrides, previewId = "${previewId}_$idSuffix"),
    label,
  )

/** Returns these `@Preview` parameters without `showDecoration` when [overrides] sets `showSystemUi`, so the override takes effect. */
private fun Map<String, String>.withoutDecorationFor(overrides: Map<String, String>): Map<String, String> =
  if (PARAM_SHOW_SYSTEM_UI in overrides) this - PARAM_SHOW_DECORATION else this

// Ordered from most specific device family to the fallback default expander.
private val EXPANDERS: List<UiCheckExpander> = listOf(WearUiCheckExpander, DefaultUiCheckExpander)

// `@Preview` parameter keys.
internal const val PARAM_DEVICE = "device"
internal const val PARAM_FONT_SCALE = "fontScale"
internal const val PARAM_SHOW_SYSTEM_UI = "showSystemUi"
internal const val PARAM_SHOW_DECORATION = "showDecoration"
internal const val PARAM_UI_MODE = "uiMode"

// Color-blind modes simulated on the base preview of [UiCheckPreset.FULL], in Android Studio UI Check order. The base preview itself is
// already checked, so Studio's `ColorBlindMode.NONE` ("Original") render is left out.
private val COLOR_BLIND_MODES = ColorBlindMode.entries - ColorBlindMode.NONE

/** Reference device definition for UI Check window-size and Wear OS device variations. */
internal data class DevicePreset(val idSuffix: String, val label: String, val spec: String)
