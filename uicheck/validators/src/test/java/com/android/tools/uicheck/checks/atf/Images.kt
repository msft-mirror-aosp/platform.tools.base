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

package com.android.tools.uicheck.checks.atf

import java.awt.image.BufferedImage

internal const val WHITE = 0xFFFFFFFF.toInt()
internal const val BLACK = 0xFF000000.toInt()
internal const val LIGHT_GRAY = 0xFFCCCCCC.toInt()

/** A [width]x[height] image filled with [argb]. */
internal fun solidImage(width: Int, height: Int, argb: Int = WHITE): BufferedImage =
  BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).fill(0, 0, width, height, argb)

/** Paints the rectangle from ([left], [top]) to ([right], [bottom]) with [argb]. */
internal fun BufferedImage.fill(
  left: Int,
  top: Int,
  right: Int,
  bottom: Int,
  argb: Int,
): BufferedImage = apply {
  for (y in top until bottom) {
    for (x in left until right) {
      setRGB(x, y, argb)
    }
  }
}
