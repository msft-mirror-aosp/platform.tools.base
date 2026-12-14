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
import com.android.tools.uicheck.checks.childViewportClip
import com.android.tools.uicheck.checks.findBottomBars
import com.android.tools.uicheck.checks.hasAction
import com.android.tools.uicheck.checks.intersects
import com.android.tools.uicheck.checks.isViewNode
import com.android.tools.uicheck.checks.isVisible
import com.android.utils.XmlUtils

// Helpers shared by the accessibility checks, which port Accessibility Test Framework (ATF) checks
// to the component tree.

private const val IMPORTANT_FOR_ACCESSIBILITY = "importantForAccessibility"
private const val NOT_IMPORTANT = "no"
private const val NO_HIDE_DESCENDANTS = "noHideDescendants"

/** Compose roles whose selected nodes the accessibility delegate reports as not clickable. */
internal val SELECTABLE_ONCE_ROLES = setOf("Tab", "RadioButton")

/**
 * Formats an ATF-style issue description with a link to the accessibility help page.
 *
 * @param message plain-text issue message. It is HTML-escaped here, like Studio's `HtmlBuilder.add`, so callers pass user text as is.
 * @param helpUrl constant documentation URL, inserted without escaping.
 * @return the HTML description.
 */
internal fun learnMore(message: String, helpUrl: String): String =
  """${XmlUtils.toXmlTextValue(message)}<br><br>Learn more at <a href="$helpUrl">$helpUrl</a>"""

/**
 * Returns true if accessibility services see this node as clickable.
 *
 * Views use `AccessibilityNodeInfo.isClickable`, exported as `semantics["clickable"]` (long-clickable is not exported). Compose nodes use
 * the `OnClick` and `OnLongClick` actions, which the Compose accessibility delegate maps to clickable and long-clickable, except that it
 * reports a selected `Tab` or `RadioButton` as not clickable (Compose 1.7+; 1.5 and 1.6 report every selected node as not clickable).
 */
internal fun ComponentTreeNode.isClickable(): Boolean = isTapClickable() || isLongClickable()

/**
 * Returns true if accessibility services see this node as clickable by tap (`AccessibilityNodeInfo.isClickable`): a View exporting
 * `semantics["clickable"]`, or a Compose node with the `OnClick` action that is not a selected `Tab` or `RadioButton`.
 */
internal fun ComponentTreeNode.isTapClickable(): Boolean {
  if (isViewNode()) return semantics?.get("clickable") == "true"
  val selectedOnce = semantics?.get("selected") == "true" && semantics?.get("role") in SELECTABLE_ONCE_ROLES
  return hasAction("OnClick") && !selectedOnce
}

/**
 * Returns true if accessibility services see this node as long-clickable: a Compose node with the `OnLongClick` action (Views do not export
 * this flag).
 */
internal fun ComponentTreeNode.isLongClickable(): Boolean = !isViewNode() && hasAction("OnLongClick")

/**
 * Returns true if this node is disabled: a View whose `isEnabled()` is false (exported as `semantics["enabled"] = "false"`), or a Compose
 * node with the `Disabled` semantics property (exported as `semantics["disabled"] = "true"`).
 */
internal fun ComponentTreeNode.isDisabled(): Boolean =
  if (isViewNode()) semantics?.get("enabled") == "false" else semantics?.get("disabled") == "true"

/**
 * Returns true if this node and all of its descendants are hidden from accessibility: a View with `noHideDescendants`, or a hidden Compose
 * node that merges its descendants (their semantics merge into the hidden node, so none of them is announced).
 */
internal fun ComponentTreeNode.hidesSubtreeFromAccessibility(): Boolean {
  val value = semantics?.get(IMPORTANT_FOR_ACCESSIBILITY)
  return value == NO_HIDE_DESCENDANTS || (!isViewNode() && value == NOT_IMPORTANT && isMergingSemantics())
}

/**
 * Returns true if this node itself is hidden from accessibility: `importantForAccessibility` is `"no"` (a View, or a Compose node marked
 * `invisibleToUser`) or `"noHideDescendants"`.
 */
internal fun ComponentTreeNode.isNotImportantForAccessibility(): Boolean {
  val value = semantics?.get(IMPORTANT_FOR_ACCESSIBILITY)
  return value == NOT_IMPORTANT || value == NO_HIDE_DESCENDANTS
}

/**
 * Visible node produced by [visibleAccessibleNodes], carrying its active viewport [clip], whether an enclosing Compose ancestor merges
 * descendants ([insideMergingCompose]), and whether this node is disabled directly or via an enclosing disabled merging Compose ancestor
 * ([isEffectivelyDisabled]). [node]'s `bounds` remain unclipped, so callers sampling pixels or areas should intersect them with [clip].
 */
internal data class AccessibleTraversalNode(
  val node: ComponentTreeNode,
  val clip: ComponentBounds,
  val insideMergingCompose: Boolean,
  val isEffectivelyDisabled: Boolean,
)

/** Worklist item for [visibleAccessibleNodes] carrying ancestor Compose merging state. */
private data class AccessibleWorkItem(
  val node: ComponentTreeNode,
  val clip: ComponentBounds,
  val insideMergingCompose: Boolean,
  val insideDisabledMergingCompose: Boolean,
)

/** Returns true when this Compose node merges semantics of its descendants. */
internal fun ComponentTreeNode.isMergingSemantics(): Boolean = semantics?.get("mergingSemantics") == "true"

/**
 * Returns true if this Compose node and its subtree are hidden from accessibility. Studio builds ATF's Compose hierarchy from accessibility
 * nodes, which leave them out, whereas View hierarchies retain hidden Views.
 */
internal fun ComponentTreeNode.hidesComposeSubtree(): Boolean = !isViewNode() && hidesSubtreeFromAccessibility()

/**
 * Returns true for a Compose node hidden from accessibility (`importantForAccessibility` is `"no"` or `"noHideDescendants"`), which ATF
 * never sees.
 */
internal fun ComponentTreeNode.isHiddenComposeNode(): Boolean = !isViewNode() && isNotImportantForAccessibility()

/**
 * Collects visible nodes in pre-order along with viewport clipping and Compose merging/disabled ancestor state.
 *
 * Tracks [AccessibleTraversalNode.insideMergingCompose] (reset at classic `View` boundaries) to match Compose's
 * `SemanticsNode.isUnmergedLeafNode`. Intentional divergence from Studio/ATF (b/593036094): propagates `disabled` downward into unmerged
 * descendants of a disabled merging Compose container (reset at nested merging containers and classic `View` boundaries) so contrast checks
 * skip WCAG-exempt disabled Compose controls, whereas Compose's accessibility delegate only marks the container itself disabled.
 */
internal fun CheckContext.visibleAccessibleNodes(): List<AccessibleTraversalNode> {
  val screenClip = ComponentBounds(0, 0, screenWidthPx.coerceAtLeast(0), screenHeightPx.coerceAtLeast(0))
  val bottomBars = findBottomBars()
  val pending = ArrayDeque<AccessibleWorkItem>(roots.size)
  for (i in roots.indices.reversed()) {
    pending.addLast(AccessibleWorkItem(roots[i], screenClip, insideMergingCompose = false, insideDisabledMergingCompose = false))
  }
  return buildList {
    while (pending.isNotEmpty()) {
      val (node, clip, insideMergingCompose, insideDisabledMergingCompose) = pending.removeLast()
      if (!node.isVisible() || !node.bounds.intersects(clip) || node.hidesComposeSubtree()) continue
      val isView = node.isViewNode()
      val isMerging = node.isMergingSemantics()
      // TODO(b/593036094): align disabled Compose control contrast exemption between Live Studio and Headless UI Check.
      val isEffectivelyDisabled = node.isDisabled() || (!isView && !isMerging && insideDisabledMergingCompose)
      add(AccessibleTraversalNode(node, clip, insideMergingCompose, isEffectivelyDisabled))
      val children = node.children ?: continue
      val childClip = node.childViewportClip(clip, bottomBars, screenHeightPx)
      val childInsideMerging = !isView && (insideMergingCompose || isMerging)
      val childInsideDisabledMerging =
        when {
          isView -> false
          isMerging -> node.isDisabled()
          else -> insideDisabledMergingCompose
        }
      for (i in children.indices.reversed()) {
        pending.addLast(AccessibleWorkItem(children[i], childClip, childInsideMerging, childInsideDisabledMerging))
      }
    }
  }
}

/**
 * Returns true if this non-hidden Compose node maps to `android.widget.ImageView` in `AndroidComposeViewAccessibilityDelegateCompat`:
 * carries `role="Image"` with empty `replacedChildren` (no semantic Compose child or `View` child, visible or not), and is either a merging
 * container or an unmerged leaf outside any merging Compose ancestor. Callers must ensure `!isViewNode()`.
 *
 * TODO(b/591127529): Compose's `replacedChildren` is empty under `Modifier.clearAndSetSemantics`, but the exported tree has no clearing
 *   flag and keeps the children's own semantics, so a clearing `Role.Image` container with semantic children returns false here.
 */
internal fun ComponentTreeNode.isComposeExposedImage(insideMergingCompose: Boolean): Boolean {
  if (isHiddenComposeNode() || semantics?.get("role") != "Image") return false
  if (hasSemanticChild()) return false
  return isMergingSemantics() || !insideMergingCompose
}

/**
 * Returns true if any descendant corresponds to an entry in Compose's `replacedChildren`: a semantic Compose node (including invisible or
 * accessibility-hidden ones) or a classic `View` (including `GONE` ones, since `AndroidViewHolder` keeps `.semantics(true) {}`). Compose
 * does not filter `replacedChildren` by size, alpha, or visibility. An exporter echo of this node (see [isEchoOf]) does not count itself,
 * while its children are still checked.
 */
internal fun ComponentTreeNode.hasSemanticChild(): Boolean {
  val children = children ?: return false
  for (child in children) {
    if (child.isViewNode()) return true
    if (!child.semantics.isNullOrEmpty() && !child.isEchoOf(this)) return true
    if (child.hasSemanticChild()) return true
  }
  return false
}

/**
 * Component Tree extension (not in Compose): returns true if this Compose node is the exporter's copy of [parent], with no source location
 * and the same bounds and semantics. Compose has one accessibility node for both, like `DuplicateClickableBoundsCheck.isEchoedBy`. Callers
 * must ensure `!isViewNode()`.
 */
internal fun ComponentTreeNode.isEchoOf(parent: ComponentTreeNode): Boolean =
  sourceLocation == null && bounds == parent.bounds && semantics == parent.semantics

/** Returns true if this classic `View` has `INVISIBLE` or `GONE` visibility. */
internal fun ComponentTreeNode.isHiddenByVisibility(): Boolean {
  val visibility = semantics?.get("visibility")
  return visibility == "INVISIBLE" || visibility == "GONE"
}
