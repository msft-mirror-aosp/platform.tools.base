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
import com.android.tools.uicheck.checks.VIEW_SWITCH_NAMES
import com.android.tools.uicheck.checks.childViewportClip
import com.android.tools.uicheck.checks.findBottomBars
import com.android.tools.uicheck.checks.intersection
import com.android.tools.uicheck.checks.intersects
import com.android.tools.uicheck.checks.isButtonComponent
import com.android.tools.uicheck.checks.isTextComponent
import com.android.tools.uicheck.checks.isTextFieldComponent
import com.android.tools.uicheck.checks.isViewNode
import com.android.tools.uicheck.checks.isViewTextOrButton
import com.android.tools.uicheck.checks.isVisible
import com.android.tools.uicheck.checks.simpleComponentName
import com.android.tools.uicheck.snapshot.UiCheckIssue
import com.android.tools.visuallint.VisualLintErrorType

/** Dedup key for Compose text contrast checks sharing visible bounds and WCAG threshold. */
private data class ComposeContrastKey(val bounds: ComponentBounds, val requiredRatio: Double)

/** Stack entry for iterative text-contrast traversal carrying viewport clip and Compose ancestor state. */
private data class TextWorkItem(
  val node: ComponentTreeNode,
  val clip: ComponentBounds,
  val insideMergingCompose: Boolean,
  val insideDisabledMergingCompose: Boolean,
  val enclosingTextBounds: ComponentBounds?,
  val insideTextFieldRoot: Boolean,
)

/** Visible node yielded by [TextContrastCheck] traversal with its effective Compose ancestor state. */
private data class TextTraversalNode(
  val node: ComponentTreeNode,
  val clip: ComponentBounds,
  val insideMergingCompose: Boolean,
  val isEffectivelyDisabled: Boolean,
  val enclosingTextBounds: ComponentBounds?,
  val insideTextFieldRoot: Boolean,
)

/**
 * Finds text whose rendered color contrast is below 4.5:1, or 3.0:1 for large text, mirroring ATF's `TextContrastCheck`
 * (`CONTRAST_RATIO_WCAG_NORMAL_TEXT = 4.5`, `CONTRAST_RATIO_WCAG_LARGE_TEXT = 3.0`, `CONTRAST_TOLERANCE = 0.01`).
 *
 * When `fontSize` is not exported (such as themed Compose styles or classic Views), this check uses the 4.5:1 threshold and mentions both
 * small (4.50) and large (3.00) targets.
 */
internal object TextContrastCheck : ComponentTreeCheck {
  private const val NORMAL_TEXT_CONTRAST_THRESHOLD = 4.5
  private const val LARGE_TEXT_CONTRAST_THRESHOLD = 3.0
  private const val CONTRAST_TOLERANCE = 0.01
  private const val LARGE_FONT_SIZE_DP = 18f
  private const val BOLD_LARGE_FONT_SIZE_DP = 14f
  private const val BOLD_FONT_WEIGHT = 700
  private const val VIEW_SWITCH_ACCESSIBILITY_CLASS_NAME = "android.widget.Switch"
  // Compose roles mapped to Spinner/NumberPicker; Role.ValuePicker.toString() is "Picker".
  private val COMPOSE_NON_TEXT_ROLES = setOf("DropdownList", "Picker")
  // Matches the Compose `FontWeight(700)` parameter string written by the component tree extractor.
  private val FONT_WEIGHT_REGEX = Regex("""^FontWeight\((\d+)\)$""")
  private const val HELP_URL = "https://support.google.com/accessibility/android/answer/7158390"

  /** Checks for enabled text components with color contrast below 4.5:1 (or 3:1 for large text), applying ATF's 0.01 tolerance. */
  override fun check(context: CheckContext): List<UiCheckIssue> {
    val image = context.renderedImage ?: return emptyList()
    val bottomBars = context.findBottomBars()
    val seenComposeKeys = HashSet<ComposeContrastKey>()
    return buildList {
      for (entry in context.collectTextNodes(bottomBars)) {
        val node = entry.node
        if (entry.isEffectivelyDisabled || node.isHiddenComposeNode()) continue
        val isView = node.isViewNode()
        if (!isView && node.isTextComponent() && entry.enclosingTextBounds == node.bounds) continue
        if (
          !node.isTextContrastCandidate(
            entry.insideMergingCompose,
            entry.insideTextFieldRoot,
            entry.clip,
            bottomBars,
            context.screenHeightPx,
          )
        ) {
          continue
        }
        val visibleBounds = node.bounds.intersection(entry.clip)
        val swatch = ContrastSwatch.extract(image, visibleBounds, context.screenWidthPx, context.screenHeightPx) ?: continue
        val isLargeText = node.isLargeText(context.fontScale)
        val requiredRatio = if (isLargeText == true) LARGE_TEXT_CONTRAST_THRESHOLD else NORMAL_TEXT_CONTRAST_THRESHOLD
        if (!isView && !seenComposeKeys.add(ComposeContrastKey(visibleBounds, requiredRatio))) continue
        if (requiredRatio - swatch.contrastRatio <= CONTRAST_TOLERANCE) continue
        add(createIssueData(node, context, swatch, isLargeText, requiredRatio))
      }
    }
  }

  /**
   * Collects visible nodes in pre-order along with viewport clipping, Compose merging/disabled state, enclosing `Text` bounds, and
   * semantics-free `TextField` wrapper state for same-bounds `Text` deduplication and read-only Compose text fields.
   */
  private fun CheckContext.collectTextNodes(bottomBars: List<ComponentBounds>): List<TextTraversalNode> {
    val screenClip = ComponentBounds(0, 0, screenWidthPx.coerceAtLeast(0), screenHeightPx.coerceAtLeast(0))
    val pending = ArrayDeque<TextWorkItem>(roots.size)
    for (i in roots.indices.reversed()) {
      pending.addLast(
        TextWorkItem(
          node = roots[i],
          clip = screenClip,
          insideMergingCompose = false,
          insideDisabledMergingCompose = false,
          enclosingTextBounds = null,
          insideTextFieldRoot = false,
        )
      )
    }
    return buildList {
      while (pending.isNotEmpty()) {
        val (node, clip, insideMergingCompose, insideDisabledMergingCompose, enclosingTextBounds, insideTextFieldRoot) =
          pending.removeLast()
        if (!node.isVisible() || !node.bounds.intersects(clip) || node.hidesComposeSubtree()) continue
        val isView = node.isViewNode()
        val isMerging = !isView && node.isMergingSemantics()
        val isEffectivelyDisabled = node.isDisabled() || (!isView && !isMerging && insideDisabledMergingCompose)
        add(
          TextTraversalNode(
            node = node,
            clip = clip,
            insideMergingCompose = insideMergingCompose,
            isEffectivelyDisabled = isEffectivelyDisabled,
            enclosingTextBounds = enclosingTextBounds,
            insideTextFieldRoot = insideTextFieldRoot,
          )
        )
        val children = node.children ?: continue
        val childClip = node.childViewportClip(clip, bottomBars, screenHeightPx)
        val childInsideMerging = !isView && (insideMergingCompose || isMerging)
        val childInsideDisabledMerging =
          when {
            isView -> false
            isMerging -> node.isDisabled()
            else -> insideDisabledMergingCompose
          }
        val childEnclosingTextBounds =
          when {
            isView -> null
            !isEffectivelyDisabled &&
              !node.isHiddenComposeNode() &&
              node.isTextComponent() &&
              !node.semantics?.get("text").isNullOrBlank() -> node.bounds
            else -> enclosingTextBounds?.takeIf { it == node.bounds }
          }
        // Propagate through non-merging, non-text TextField wrappers (including outer testTag/padding) down to the field's own semantic
        // Box, then stop so nested label or trailing-button subtrees do not inherit text-field root status.
        val childInsideTextFieldRoot =
          !isView && (node.isTextFieldComponent() || insideTextFieldRoot) && !node.isTextFieldSemanticBoundary()
        for (i in children.indices.reversed()) {
          pending.addLast(
            TextWorkItem(
              node = children[i],
              clip = childClip,
              insideMergingCompose = childInsideMerging,
              insideDisabledMergingCompose = childInsideDisabledMerging,
              enclosingTextBounds = childEnclosingTextBounds,
              insideTextFieldRoot = childInsideTextFieldRoot,
            )
          )
        }
      }
    }
  }

  /**
   * Returns true when this node's own semantics text should be checked: for classic `View`s (`isViewNode()`), any non-`Switch` `TextView`
   * subclass with non-blank text (matching ATF's `TextView` check and `Switch` exclusion when character locations are absent); for Compose
   * nodes, a non-image/non-picker [isTextComponent], an editable or read-only text-field node, or a container with non-blank
   * `semantics["text"]` and no enabled visible descendant text node within [clip].
   *
   * Known divergence on Compose <= 1.7: earlier Compose releases let `Text` override `Role.Image` on leaf nodes.
   */
  private fun ComponentTreeNode.isTextContrastCandidate(
    insideMergingCompose: Boolean,
    insideTextFieldRoot: Boolean,
    clip: ComponentBounds,
    bottomBars: List<ComponentBounds>,
    screenHeightPx: Int,
  ): Boolean {
    if (semantics?.get("text").isNullOrBlank()) return false
    if (isViewNode()) return isViewTextOrButton() && !isViewSwitch()
    if (isComposeNonTextRole(insideMergingCompose)) return false
    val isEditableOrTextField =
      semantics?.get("editable") == "true" || isTextFieldComponent() || (insideTextFieldRoot && !isButtonComponent())
    val childInsideMerging = insideMergingCompose || isMergingSemantics()
    val childClip = childViewportClip(clip, bottomBars, screenHeightPx)
    return isTextComponent() ||
      isEditableOrTextField ||
      !hasVisibleTextDescendant(bounds, childClip, bottomBars, screenHeightPx, childInsideMerging)
  }

  /** Returns true when this Compose node carries text or merging semantics, ending text-field root wrapper propagation. */
  private fun ComponentTreeNode.isTextFieldSemanticBoundary(): Boolean = !semantics?.get("text").isNullOrBlank() || isMergingSemantics()

  /**
   * Returns true if this Compose node maps to a non-text Android accessibility class (`ImageView` via [isComposeExposedImage], or
   * `Spinner`/`NumberPicker` via leaf `DropdownList`/`Picker` with empty `replacedChildren`) that ATF's `TextContrastCheck` skips. Callers
   * must ensure `!isViewNode()`.
   */
  private fun ComponentTreeNode.isComposeNonTextRole(insideMergingCompose: Boolean): Boolean =
    isComposeExposedImage(insideMergingCompose) || (!hasSemanticChild() && semantics?.get("role") in COMPOSE_NON_TEXT_ROLES)

  /**
   * Returns true if this classic `View` node is a `Switch`, `SwitchCompat`, `SwitchMaterial`, or `MaterialSwitch`, which ATF skips when
   * `textCharacterLocations` is unavailable because its bounds span both label and thumb/track graphics.
   */
  private fun ComponentTreeNode.isViewSwitch(): Boolean =
    semantics?.get("accessibilityClassName") == VIEW_SWITCH_ACCESSIBILITY_CLASS_NAME || simpleComponentName() in VIEW_SWITCH_NAMES

  /**
   * Returns true when this node has an enabled, visible, in-viewport descendant [isTextComponent] that is eligible for text contrast,
   * stopping at classic `View` interop children, hidden Compose subtrees, disabled merging Compose containers, and distinct-bounds
   * clickable or merging Compose subtrees. Needed beyond ATF because Compose merges child `Text` semantics into a merging parent's
   * `AccessibilityNodeInfo`, while the component tree keeps both nodes.
   */
  private fun ComponentTreeNode.hasVisibleTextDescendant(
    rootBounds: ComponentBounds,
    clip: ComponentBounds,
    bottomBars: List<ComponentBounds>,
    screenHeightPx: Int,
    insideMergingCompose: Boolean,
  ): Boolean =
    children?.any { child ->
      child.isVisible() &&
        child.bounds.intersects(clip) &&
        !child.isViewNode() &&
        !child.hidesComposeSubtree() &&
        !(child.isDisabled() && child.isMergingSemantics()) &&
        !(child.bounds != rootBounds && (child.isClickable() || child.isMergingSemantics())) &&
        ((!child.isDisabled() &&
          !child.isHiddenComposeNode() &&
          child.isTextComponent() &&
          !child.isComposeNonTextRole(insideMergingCompose) &&
          !child.semantics?.get("text").isNullOrBlank()) ||
          child.hasVisibleTextDescendant(
            rootBounds,
            child.childViewportClip(clip, bottomBars, screenHeightPx),
            bottomBars,
            screenHeightPx,
            insideMergingCompose || child.isMergingSemantics(),
          ))
    } == true

  /**
   * Returns whether explicit Compose `fontSize` scaled by [fontScale] meets WCAG 1.4.3 large text (`>= 18dp`, or `>= 14dp` bold), or `null`
   * when `fontSize` is absent or not in `sp`.
   *
   * Matches upstream ATF's `TextContrastCheck.calculateTextSizeInDp`, which divides `textSizePx` (`sp * density * fontScale`) by
   * `DisplayInfo.Metrics.getDensity()` (`density`), yielding `sp * fontScale`.
   */
  private fun ComponentTreeNode.isLargeText(fontScale: Float): Boolean? {
    val explicitSp = composeFontSizeSp() ?: return null
    val effectiveDp = explicitSp * fontScale
    return effectiveDp >= LARGE_FONT_SIZE_DP || (isComposeBoldFont() && effectiveDp >= BOLD_LARGE_FONT_SIZE_DP)
  }

  /** Returns the positive Compose `fontSize` parameter in `sp` (a `TextUnit` such as `"16.0.sp"`), or null if absent or not in `sp`. */
  private fun ComponentTreeNode.composeFontSizeSp(): Float? =
    parameters?.get("fontSize")?.takeIf { it.endsWith(".sp") }?.removeSuffix(".sp")?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f }

  /** Returns true if this Compose node's `fontWeight` parameter is bold (`FontWeight(700)` or heavier). */
  private fun ComponentTreeNode.isComposeBoldFont(): Boolean {
    val weight = parameters?.get("fontWeight")?.let { FONT_WEIGHT_REGEX.matchEntire(it) }?.groupValues?.get(1)?.toIntOrNull()
    return weight != null && weight >= BOLD_FONT_WEIGHT
  }

  /** Creates a text contrast finding for [node] with explicit contrast metrics. */
  private fun createIssueData(
    node: ComponentTreeNode,
    context: CheckContext,
    swatch: ContrastSwatch,
    isLargeText: Boolean?,
    requiredRatio: Double,
  ): UiCheckIssue {
    val requirement =
      when (isLargeText) {
        true -> "greater than ${ContrastSwatch.formatRatio(requiredRatio)} for large text."
        false -> "greater than ${ContrastSwatch.formatRatio(requiredRatio)} for small text."
        null ->
          "greater than ${ContrastSwatch.formatRatio(NORMAL_TEXT_CONTRAST_THRESHOLD)} for small text, " +
            "or ${ContrastSwatch.formatRatio(LARGE_TEXT_CONTRAST_THRESHOLD)} for large text."
      }
    return buildIssueData(
      node = node,
      context = context,
      errorType = VisualLintErrorType.ATF,
      message = "Insufficient text color contrast ratio",
      description =
        learnMore(
          "The item's text contrast ratio is ${swatch.formattedRatio}. This ratio is based on an " +
            "estimated foreground color of ${swatch.foregroundHex} and an estimated background " +
            "color of ${swatch.backgroundHex}. Consider using a contrast ratio $requirement",
          HELP_URL,
        ),
    )
  }
}
