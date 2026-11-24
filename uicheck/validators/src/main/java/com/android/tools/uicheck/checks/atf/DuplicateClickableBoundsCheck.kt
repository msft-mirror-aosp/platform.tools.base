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
import com.android.tools.uicheck.checks.childViewportClip
import com.android.tools.uicheck.checks.findBottomBars
import com.android.tools.uicheck.checks.intersection
import com.android.tools.uicheck.checks.intersects
import com.android.tools.uicheck.checks.isViewNode
import com.android.tools.uicheck.checks.isVisible
import com.android.tools.uicheck.checks.toRectData
import com.android.tools.uicheck.snapshot.UiCheckBounds
import com.android.tools.uicheck.snapshot.UiCheckIssue
import com.android.tools.visuallint.VisualLintErrorType

/**
 * Ports ATF's `DuplicateClickableBoundsCheck`: flags clickable items that share exact on-screen bounds with another distinct clickable
 * item, which breaks Switch Access and screen-reader touch exploration.
 */
internal object DuplicateClickableBoundsCheck : ComponentTreeCheck {
  private const val HELP_URL = "https://support.google.com/accessibility/android/answer/6378943"

  /**
   * Traversal state for [check]. Classic Views are compared tree-wide because Android's View accessibility hierarchy keeps covered
   * siblings; Compose nodes are compared only against active ancestors because Compose drops any node fully covered by a later sibling from
   * its `AccessibilityNodeInfo` tree.
   */
  private class WalkState(
    val context: CheckContext,
    val bottomBars: List<ComponentBounds>,
    val firstTapByBounds: MutableMap<UiCheckBounds, ComponentTreeNode> = mutableMapOf(),
    val firstLongClickByBounds: MutableMap<UiCheckBounds, ComponentTreeNode> = mutableMapOf(),
    val reportedBounds: MutableSet<UiCheckBounds> = mutableSetOf(),
    val issues: MutableList<UiCheckIssue> = mutableListOf(),
  )

  /**
   * Checks for distinct visible clickable items sharing identical visible touch bounds. Like ATF, two items only collide when both are
   * clickable or both are long-clickable, and each location is reported once, on the first item in tree order.
   */
  override fun check(context: CheckContext): List<UiCheckIssue> {
    val screenClip = ComponentBounds(0, 0, context.screenWidthPx.coerceAtLeast(0), context.screenHeightPx.coerceAtLeast(0))
    val state = WalkState(context, context.findBottomBars())
    context.roots.forEach { visit(it, screenClip, state) }
    return state.issues
  }

  /**
   * Visits [node] within [clip] using the same visibility and scroll-viewport clipping as `forEachVisibleNodeWithClip`, keeping Compose
   * ancestor bounds scoped to the active root-to-node path.
   */
  private fun visit(node: ComponentTreeNode, clip: ComponentBounds, state: WalkState) {
    if (!node.isVisible() || !node.bounds.intersects(clip) || node.hidesSubtreeFromAccessibility()) return
    var addedTapRect: UiCheckBounds? = null
    var addedLongClickRect: UiCheckBounds? = null
    if (!node.isNotImportantForAccessibility()) {
      val tapClickable = node.isTapClickable()
      val longClickable = node.isLongClickable()
      if (tapClickable || longClickable) {
        val rect = touchArea(node).intersection(clip).toRectData()
        val tapFirst =
          if (tapClickable) {
            state.firstTapByBounds.putIfAbsent(rect, node).also { if (it == null && !node.isViewNode()) addedTapRect = rect }
          } else {
            null
          }
        val longFirst =
          if (longClickable) {
            state.firstLongClickByBounds.putIfAbsent(rect, node).also { if (it == null) addedLongClickRect = rect }
          } else {
            null
          }
        val first = tapFirst?.takeUnless { it.isEchoedBy(node) } ?: longFirst?.takeUnless { it.isEchoedBy(node) }
        if (first != null && state.reportedBounds.add(rect)) {
          state.issues.add(createIssueData(first, state.context, rect))
        }
      }
    }
    val childClip = node.childViewportClip(clip, state.bottomBars, state.context.screenHeightPx)
    node.children?.forEach { visit(it, childClip, state) }
    addedTapRect?.let(state.firstTapByBounds::remove)
    addedLongClickRect?.let(state.firstLongClickByBounds::remove)
  }

  /**
   * Component Tree extension (not in ATF): returns true if [child] is a direct Compose child with no source location of its own that
   * repeats this node's bounds and semantics. The caller has already matched their touch areas. The Compose exporter can emit one semantics
   * node twice (for example a selectable `Row` and its inner layout), while the accessibility tree ATF reads on device holds a single node,
   * so the echo is not a second clickable item. A nested Compose clickable written in app code has its own source location, and View nodes
   * never have one, so both are still reported.
   */
  private fun ComponentTreeNode.isEchoedBy(child: ComponentTreeNode): Boolean =
    !child.isViewNode() &&
      child.sourceLocation == null &&
      children.orEmpty().any { it === child } &&
      child.bounds == bounds &&
      child.semantics == semantics

  /** Returns the area that responds to taps on [node]: Compose's exported touch area when present, else the node bounds. */
  private fun touchArea(node: ComponentTreeNode): ComponentBounds = node.touchBounds ?: node.bounds

  /** Creates a duplicate clickable bounds finding for [node] with explicit bounding box [rect]. */
  private fun createIssueData(
    node: ComponentTreeNode,
    context: CheckContext,
    rect: UiCheckBounds,
  ): UiCheckIssue =
    buildIssueData(
      node = node,
      context = context,
      errorType = VisualLintErrorType.ATF,
      message = "Duplicated clickable Views",
      description = learnMore("Multiple clickable items share the same on-screen location.", HELP_URL),
      bounds = rect,
    )
}
