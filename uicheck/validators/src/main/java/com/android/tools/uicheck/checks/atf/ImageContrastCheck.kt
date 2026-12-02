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

import com.android.tools.uicheck.ComponentBounds
import com.android.tools.uicheck.ComponentTreeNode
import com.android.tools.uicheck.checks.CheckContext
import com.android.tools.uicheck.checks.ComponentTreeCheck
import com.android.tools.uicheck.checks.VIEW_BUTTON_NAMES
import com.android.tools.uicheck.checks.intersection
import com.android.tools.uicheck.checks.isImageOrIconComponent
import com.android.tools.uicheck.checks.isViewNode
import com.android.tools.uicheck.checks.simpleComponentName
import com.android.tools.uicheck.snapshot.UiCheckIssue
import com.android.tools.visuallint.VisualLintErrorType

/**
 * Finds images and icons whose rendered contrast with their background is below 3:1, mirroring ATF's `ImageContrastCheck`. Disabled
 * controls, decorative Compose icons (`contentDescription = null`), Compose nodes hidden from accessibility, and unmerged `Role.Image`
 * leaves merged into an ancestor control are skipped.
 */
internal object ImageContrastCheck : ComponentTreeCheck {
  private const val IMAGE_CONTRAST_THRESHOLD = 3.0
  private const val CONTRAST_TOLERANCE = 0.01
  private const val QUICK_CONTACT_BADGE_CLASS_NAME = "android.widget.QuickContactBadge"
  private const val HELP_URL = "https://support.google.com/accessibility/android/answer/7158390"

  /** Checks for enabled image or icon components whose contrast ratio is below 3:1 (with 0.01 tolerance). */
  override fun check(context: CheckContext): List<UiCheckIssue> {
    val image = context.renderedImage ?: return emptyList()
    val seenBounds = HashSet<ComponentBounds>()
    return buildList {
      for ((node, clip, insideMergingCompose, isEffectivelyDisabled) in context.visibleAccessibleNodes()) {
        if (isEffectivelyDisabled || !node.isImageContrastCandidate(insideMergingCompose)) continue
        val visibleBounds = node.bounds.intersection(clip)
        if (!node.isViewNode() && !seenBounds.add(visibleBounds)) continue
        val swatch = ContrastSwatch.extract(image, visibleBounds, context.screenWidthPx, context.screenHeightPx) ?: continue
        if (IMAGE_CONTRAST_THRESHOLD - swatch.contrastRatio <= CONTRAST_TOLERANCE) continue
        add(createIssueData(node, context, swatch))
      }
    }
  }

  /**
   * Returns true if this node is an `ImageView` (including `ImageButton`, `FloatingActionButton`, and `QuickContactBadge`) or a
   * visible-to-accessibility Compose `Role.Image` node that maps to `android.widget.ImageView` in
   * `AndroidComposeViewAccessibilityDelegateCompat`.
   *
   * Custom `ImageView` subclasses that override `getAccessibilityClassName()` cannot be matched without an exported superclass chain.
   * `TextView`-based buttons ([VIEW_BUTTON_NAMES]) are never `ImageView`s in ATF's class-chain match, so they are skipped even if their
   * `accessibilityClassName` is an image class (such as `ExtendedFloatingActionButton` set to `FloatingActionButton`).
   */
  private fun ComponentTreeNode.isImageContrastCandidate(insideMergingCompose: Boolean): Boolean {
    if (!isViewNode()) return isComposeExposedImage(insideMergingCompose)
    if (simpleComponentName() in VIEW_BUTTON_NAMES) return false
    return isImageOrIconComponent() || semantics?.get("accessibilityClassName") == QUICK_CONTACT_BADGE_CLASS_NAME
  }

  /** Creates an image contrast finding for [node] using explicit [swatch] colors. */
  private fun createIssueData(
    node: ComponentTreeNode,
    context: CheckContext,
    swatch: ContrastSwatch,
  ): UiCheckIssue =
    buildIssueData(
      node = node,
      context = context,
      errorType = VisualLintErrorType.ATF,
      message = "Insufficient image color contrast ratio",
      description =
        learnMore(
          "The image's contrast ratio is ${swatch.formattedRatio}. This ratio is based on an " +
            "estimated foreground color of ${swatch.foregroundHex} and an estimated background " +
            "color of ${swatch.backgroundHex}. Consider using a contrast ratio greater than " +
            "${ContrastSwatch.formatRatio(IMAGE_CONTRAST_THRESHOLD)}.",
          HELP_URL,
        ),
    )
}
