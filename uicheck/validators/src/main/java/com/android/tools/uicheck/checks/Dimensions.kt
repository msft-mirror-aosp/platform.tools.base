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

package com.android.tools.uicheck.checks

import kotlin.math.roundToInt

internal const val MDPI_DENSITY_DPI = 160
internal const val COMPACT_WIDTH_BREAKPOINT_DP = 600

/**
 * Converts this pixel value to density-independent pixels at [densityDpi], rounded to the nearest integer dp to absorb 1px float-to-int
 * bounds quantization (unlike `StudioUiCheckAnalyzer.pxToDp`, which truncates).
 */
internal fun Int.pxToDp(densityDpi: Int): Int {
  val dpi = densityDpi.coerceAtLeast(1)
  return (this * MDPI_DENSITY_DPI.toFloat() / dpi).roundToInt()
}

/** Converts this density-independent pixel value to pixels at [densityDpi], rounded to the nearest integer px. */
internal fun Int.dpToPx(densityDpi: Int): Int {
  val dpi = densityDpi.coerceAtLeast(1)
  return (this * dpi.toFloat() / MDPI_DENSITY_DPI).roundToInt()
}

/** Converts this fractional density-independent pixel value to unrounded pixels at [densityDpi]. */
internal fun Float.dpToPx(densityDpi: Int): Float = this * (densityDpi.coerceAtLeast(1).toFloat() / MDPI_DENSITY_DPI)
