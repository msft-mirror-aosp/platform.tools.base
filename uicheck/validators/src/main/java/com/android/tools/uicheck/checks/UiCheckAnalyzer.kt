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
import com.android.tools.uicheck.checks.atf.ColorBlindContrastCheck
import com.android.tools.uicheck.checks.atf.DuplicateClickableBoundsCheck
import com.android.tools.uicheck.checks.atf.DuplicateSpeakableTextCheck
import com.android.tools.uicheck.checks.atf.EditableContentDescCheck
import com.android.tools.uicheck.checks.atf.ImageContrastCheck
import com.android.tools.uicheck.checks.atf.LinkPurposeUnclearCheck
import com.android.tools.uicheck.checks.atf.RedundantDescriptionCheck
import com.android.tools.uicheck.checks.atf.SpeakableTextPresentCheck
import com.android.tools.uicheck.checks.atf.TextContrastCheck
import com.android.tools.uicheck.checks.atf.TouchTargetSizeCheck
import com.android.tools.uicheck.colorblindmode.ColorBlindMode
import com.android.tools.uicheck.snapshot.UiCheckSnapshot
import com.android.tools.uicheck.snapshot.UiCheckSnapshot.Companion.DEFAULT_DENSITY_DPI
import com.android.tools.uicheck.snapshot.UiCheckSnapshot.Companion.DEFAULT_FONT_SCALE
import java.awt.image.BufferedImage
import java.util.Locale

/**
 * Result of analyzing one rendered preview configuration: the base [snapshot], plus one [ColorBlindSnapshot] for each requested color-blind
 * mode that reported issues.
 */
data class UiCheckAnalysisResult(
  val snapshot: UiCheckSnapshot,
  val colorBlindSnapshots: List<ColorBlindSnapshot> = emptyList(),
)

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
      LinkPurposeUnclearCheck,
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
   * Checks [componentTree], the rendered configuration [configDescription] of [previewName], and optionally evaluates
   * [ColorBlindContrastCheck] for each requested mode in [colorBlindModes].
   *
   * @param renderedImage the rendered PNG, or null to skip the pixel checks. With `showSystemUi`, a full-scale image adds the status and
   *   navigation bars, which the component tree's own size leaves out; if `RenderTask.MAX_IMAGE_SIZE` downscales a `showSystemUi` render
   *   below the tree size, both `SystemUiCheck` and pixel contrast checks are skipped because the bar-less tree size cannot map full-screen
   *   bounds into the downscaled image.
   * @param userCode decides which call sites are the user's, so findings point at the user's code rather than a library's.
   * @param colorBlindModes color-blind modes to simulate via 3D LUT on [renderedImage] without re-rendering; [ColorBlindMode.NONE] and
   *   duplicate entries are ignored, and only modes with findings are returned in [UiCheckAnalysisResult.colorBlindSnapshots].
   */
  fun analyze(
    previewName: String,
    configDescription: String,
    componentTree: PreviewComponentTree,
    renderedImage: BufferedImage?,
    userCode: UserCodeFilter,
    colorBlindModes: List<ColorBlindMode> = emptyList(),
  ): UiCheckAnalysisResult {
    val context = buildCheckContext(componentTree, renderedImage, userCode)
    val checks = BASIC_CHECKS + (if (componentTree.isWearDevice) WEAR_CHECKS else ADAPTIVE_CHECKS)
    val baseSnapshot =
      UiCheckSnapshot(
        name = previewName,
        configurationDescription = configDescription,
        screenWidthPx = context.screenWidthPx,
        screenHeightPx = context.screenHeightPx,
        densityDpi = context.densityDpi,
        fontScale = context.fontScale,
        issues = checks.flatMap { it.check(context) },
        previewId = componentTree.previewId,
      )
    val colorBlindSnapshots = evaluateColorBlindModes(context, baseSnapshot, colorBlindModes)
    return UiCheckAnalysisResult(baseSnapshot, colorBlindSnapshots)
  }

  /**
   * Evaluates [ColorBlindContrastCheck] for each distinct non-`NONE` mode in [colorBlindModes] on [context]'s rendered image, returning one
   * [ColorBlindSnapshot] per mode that produced findings, in input order.
   */
  private fun evaluateColorBlindModes(
    context: CheckContext,
    baseSnapshot: UiCheckSnapshot,
    colorBlindModes: List<ColorBlindMode>,
  ): List<ColorBlindSnapshot> {
    val activeModes = colorBlindModes.filter { it != ColorBlindMode.NONE }.distinct()
    val image = context.renderedImage
    if (activeModes.isEmpty() || image == null) return emptyList()
    val width = image.width
    val height = image.height
    val sourcePixels = IntArray(width * height).also { image.getRGB(0, 0, width, height, it, 0, width) }
    val opaqueScratch = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE)
    return activeModes.mapNotNull { mode ->
      val simulatedImage =
        ColorBlindContrastCheck.simulateColorBlindness(sourcePixels, width, height, mode, opaqueScratch) ?: return@mapNotNull null
      val issues = ColorBlindContrastCheck(mode).checkSimulated(context, simulatedImage)
      if (issues.isEmpty()) return@mapNotNull null
      val modeDescription =
        if (baseSnapshot.configurationDescription.isBlank()) mode.displayName
        else "${mode.displayName} - ${baseSnapshot.configurationDescription}"
      ColorBlindSnapshot(
        mode = mode,
        snapshot =
          baseSnapshot.copy(
            configurationDescription = modeDescription,
            issues = issues,
            previewId = "${baseSnapshot.previewId}_${mode.name.lowercase(Locale.ROOT)}",
          ),
        simulatedImage = simulatedImage,
      )
    }
  }

  /** Builds the [CheckContext] for [componentTree] and [renderedImage], resolving user source locations against [userCode]. */
  private fun buildCheckContext(
    componentTree: PreviewComponentTree,
    renderedImage: BufferedImage?,
    userCode: UserCodeFilter,
  ): CheckContext {
    // SystemUiCheck needs full unscaled screen height from renderedImage (componentTree.height omits system bars).
    // If RenderTask downscaled renderedImage below unscaled tree bounds, skip showSystemUi and pixel checks whose bounds are full-screen.
    val unscaledImage = renderedImage?.takeIf { it.width >= componentTree.width && it.height >= componentTree.height }
    return CheckContext(
      roots = componentTree.components,
      screenWidthPx = unscaledImage?.width ?: componentTree.width,
      screenHeightPx = unscaledImage?.height ?: componentTree.height,
      densityDpi = componentTree.densityDpi?.takeIf { it > 0 } ?: DEFAULT_DENSITY_DPI,
      fontScale = componentTree.fontScale?.takeIf { it.isFinite() && it > 0f } ?: DEFAULT_FONT_SCALE,
      isRoundDevice = componentTree.isScreenRound,
      showSystemUi = componentTree.showSystemUi && unscaledImage != null,
      renderedImage = if (componentTree.showSystemUi) unscaledImage else renderedImage,
      locale = componentTree.locale?.takeIf { it.isNotBlank() }?.let(Locale::forLanguageTag) ?: Locale.ENGLISH,
      sourceLocations = SourceLocations.resolve(componentTree.components, userCode),
    )
  }
}
