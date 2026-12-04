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

/** UI Check expander for Wear OS previews, matching Studio's Wear UI Check devices and font scales. */
internal object WearUiCheckExpander : UiCheckExpander {

  /**
   * Whether [base] targets Wear OS, like Studio's `Device.isWear` on the device that `PreviewConfiguration.applyTo` resolves: a watch
   * `uiMode`, or a `device` that is a Wear OS device. Unlike Studio, which looks the device up and reads its `android-wear` tag, devices
   * are matched by their ID and name prefixes.
   */
  override fun matches(base: ComposeScreenshot): Boolean =
    (base.previewParams.uiMode() and UI_MODE_TYPE_MASK) == UI_MODE_TYPE_WATCH ||
      base.previewParams[PARAM_DEVICE]?.let(::isWearDevice) == true

  /**
   * Returns [base] with `showSystemUi` enabled and `showDecoration` removed, so it renders the whole watch screen like Studio's Wear UI
   * Check previews, which all set `showDecoration`.
   */
  override fun basePreview(base: ComposeScreenshot): ComposeScreenshot =
    base.copy(previewParams = base.previewParams - PARAM_SHOW_DECORATION + (PARAM_SHOW_SYSTEM_UI to "true"))

  /**
   * Expands a Wear OS [base] into [UiCheckPreset.DEFAULT] variations: the largest Wear OS font scale, skipped when [base] sets its own
   * `fontScale`.
   */
  override fun expandDefault(base: ComposeScreenshot): List<PlannedPreview> =
    if (base.previewParams[PARAM_FONT_SCALE].isNullOrBlank()) listOf(base.withFontScale(WEAR_FONT_SCALES.last())) else emptyList()

  /**
   * Expands a Wear OS [base] (already configured with system UI enabled) into [UiCheckPreset.FULL] variations, like Studio's Wear UI Check:
   * Wear OS devices and font scales, without window sizes, theme, or system UI variations. Skips the device and font scale that [base]
   * already renders.
   */
  override fun expandFull(base: ComposeScreenshot): List<PlannedPreview> {
    val params = base.previewParams
    val currentFontScale = params.fontScale()
    return buildList {
      WEAR_DEVICES.filterNot { params[PARAM_DEVICE] == it.spec }.forEach { add(base.withDevice(it)) }
      WEAR_FONT_SCALES.filter { it != currentFontScale }.forEach { add(base.withFontScale(it)) }
    }
  }
}

/**
 * Whether [device], a `@Preview(device = ...)` value, is one of the `wearos_*` devices of the SDK device catalog: by ID (e.g.,
 * `id:wearos_small_round`), by name (e.g., `name:Wear OS Square`), or as the `parent` of a `spec:`. Prefixes are case-sensitive like
 * Studio's device lookup.
 */
private fun isWearDevice(device: String): Boolean =
  when {
    device.startsWith(DEVICE_ID_PREFIX) -> device.removePrefix(DEVICE_ID_PREFIX).startsWith(WEAR_DEVICE_ID_PREFIX)
    device.startsWith(DEVICE_NAME_PREFIX) -> device.removePrefix(DEVICE_NAME_PREFIX).startsWith(WEAR_DEVICE_NAME_PREFIX)
    device.startsWith(DEVICE_SPEC_PREFIX) -> specParent(device)?.startsWith(WEAR_DEVICE_ID_PREFIX) == true
    else -> false
  }

/**
 * Returns the `parent` device ID of a `spec:` [device] (e.g., `"wearos_large_round"` for `"spec:parent=wearos_large_round"`), or `null`
 * when it has none. Splits and trims entries like Studio's `parseDeviceSpecParameters`, where the last `parent` wins.
 */
private fun specParent(device: String): String? =
  device
    .removePrefix(DEVICE_SPEC_PREFIX)
    .split(',')
    .filter { '=' in it }
    .lastOrNull { it.substringBefore('=').trim() == SPEC_PARENT }
    ?.substringAfter('=')
    ?.trim()

// `android.content.res.Configuration.uiMode` device-type bitmask and watch value.
private const val UI_MODE_TYPE_MASK = 0x0f
private const val UI_MODE_TYPE_WATCH = 0x06

// `@Preview(device = ...)` prefixes, and the prefixes of the Wear OS device IDs and names in the SDK device catalog.
private const val DEVICE_ID_PREFIX = "id:"
private const val DEVICE_NAME_PREFIX = "name:"
private const val DEVICE_SPEC_PREFIX = "spec:"
private const val SPEC_PARENT = "parent"
private const val WEAR_DEVICE_ID_PREFIX = "wearos_"
private const val WEAR_DEVICE_NAME_PREFIX = "Wear OS"

// Wear OS font scales and devices, in Android Studio UI Check order (`UiCheckModeFilter.wearFontScales` and `wearSpecToName`).
private val WEAR_FONT_SCALES = listOf(0.94f, 1.0f, 1.06f, 1.12f, 1.18f, 1.24f)
private val WEAR_DEVICES =
  listOf(
    DevicePreset("wear_large_round", "Wear OS Large Round", "id:wearos_large_round"),
    DevicePreset("wear_small_round", "Wear OS Small Round", "id:wearos_small_round"),
  )
