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

import com.android.tools.uicheck.PreviewComponentTree
import com.android.tools.uicheck.checks.atf.DuplicateClickableBoundsCheck
import com.android.tools.uicheck.checks.atf.DuplicateSpeakableTextCheck
import com.android.tools.uicheck.checks.atf.EditableContentDescCheck
import com.android.tools.uicheck.checks.atf.ImageContrastCheck
import com.android.tools.uicheck.checks.atf.RedundantDescriptionCheck
import com.android.tools.uicheck.checks.atf.SpeakableTextPresentCheck
import com.android.tools.uicheck.checks.atf.TextContrastCheck
import com.android.tools.uicheck.checks.atf.TouchTargetSizeCheck
import com.android.tools.uicheck.snapshot.UiCheckSnapshot
import com.android.tools.uicheck.snapshot.UiCheckSnapshot.Companion.DEFAULT_DENSITY_DPI
import com.android.tools.uicheck.snapshot.UiCheckSnapshot.Companion.DEFAULT_FONT_SCALE
import java.awt.image.BufferedImage

/** Runs the component tree checks on one rendered preview configuration and collects their findings into a snapshot. */
object UiCheckAnalyzer {
  /** Checks for every device, Wear OS included, like Studio's basic analyzers. */
  private val BASIC_CHECKS: List<ComponentTreeCheck> =
    listOf(
      BoundsCheck,
      DuplicateClickableBoundsCheck,
      DuplicateSpeakableTextCheck,
      OverlapCheck,
      EditableContentDescCheck,
      TouchTargetSizeCheck,
      RedundantDescriptionCheck,
      SpeakableTextPresentCheck,
      TextContrastCheck,
      ImageContrastCheck,
    )

  /** Checks for phones, foldables, tablets and desktops, which don't apply to Wear OS. */
  private val ADAPTIVE_CHECKS: List<ComponentTreeCheck> =
    listOf(
      ButtonSizeCheck,
      TextFieldSizeCheck,
      BottomNavCheck,
      BottomAppBarCheck,
      LongTextCheck,
      SystemUiCheck,
    )

  /** Checks for Wear OS watches. */
  private val WEAR_CHECKS: List<ComponentTreeCheck> = listOf(WearMarginCheck)

  /**
   * Checks [componentTree], the rendered configuration [configDescription] of [previewName].
   *
   * @param renderedImage the rendered PNG, or null to skip the pixel checks. With `showSystemUi`, a full-scale image adds the status and
   *   navigation bars, which the component tree's own size leaves out; if `RenderTask.MAX_IMAGE_SIZE` downscales a `showSystemUi` render
   *   below the tree size, both `SystemUiCheck` and pixel contrast checks are skipped because the bar-less tree size cannot map full-screen
   *   bounds into the downscaled image.
   * @param userCode decides which call sites are the user's, so findings point at the user's code rather than a library's.
   */
  fun analyze(
    previewName: String,
    configDescription: String,
    componentTree: PreviewComponentTree,
    renderedImage: BufferedImage?,
    userCode: UserCodeFilter,
  ): UiCheckSnapshot {
    // SystemUiCheck needs full unscaled screen height from renderedImage (componentTree.height omits system bars).
    // If RenderTask downscaled renderedImage below unscaled tree bounds, skip showSystemUi and pixel checks whose bounds are full-screen.
    val unscaledImage = renderedImage?.takeIf { it.width >= componentTree.width && it.height >= componentTree.height }
    val context =
      CheckContext(
        roots = componentTree.components,
        screenWidthPx = unscaledImage?.width ?: componentTree.width,
        screenHeightPx = unscaledImage?.height ?: componentTree.height,
        densityDpi = componentTree.densityDpi?.takeIf { it > 0 } ?: DEFAULT_DENSITY_DPI,
        fontScale = componentTree.fontScale?.takeIf { it.isFinite() && it > 0f } ?: DEFAULT_FONT_SCALE,
        isRoundDevice = componentTree.isScreenRound,
        showSystemUi = componentTree.showSystemUi && unscaledImage != null,
        renderedImage = if (componentTree.showSystemUi) unscaledImage else renderedImage,
        sourceLocations = SourceLocations.resolve(componentTree.components, userCode),
      )
    val checks = BASIC_CHECKS + (if (componentTree.isWearDevice) WEAR_CHECKS else ADAPTIVE_CHECKS)

    return UiCheckSnapshot(
      name = previewName,
      configurationDescription = configDescription,
      screenWidthPx = context.screenWidthPx,
      screenHeightPx = context.screenHeightPx,
      densityDpi = context.densityDpi,
      fontScale = context.fontScale,
      issues = checks.flatMap { it.check(context) },
      previewId = componentTree.previewId,
    )
  }
}
