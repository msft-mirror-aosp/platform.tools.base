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
import com.android.tools.uicheck.checks.isScrollableContainer
import com.android.tools.uicheck.checks.isViewNode
import com.android.tools.uicheck.checks.isVisible
import com.android.tools.uicheck.checks.layoutDelegate
import com.android.tools.uicheck.checks.pxToDp
import com.android.tools.uicheck.checks.toRectData
import com.android.tools.uicheck.snapshot.UiCheckIssue
import com.android.tools.visuallint.VisualLintErrorType
import java.awt.Rectangle
import java.awt.geom.Area
import java.util.IdentityHashMap

/**
 * Ports ATF's `TouchTargetSizeCheck`: flags clickable controls whose touch target is smaller than 48x48dp (or smaller than 32dp along an
 * axis where it touches the screen edge).
 */
internal object TouchTargetSizeCheck : ComponentTreeCheck {
  private const val MIN_TOUCH_TARGET_DP = 48
  /**
   * Like ATF's `TOUCH_TARGET_MIN_HEIGHT_ON_EDGE` / `TOUCH_TARGET_MIN_WIDTH_ON_EDGE`, allow 32dp along an axis where the target touches the
   * screen edge.
   */
  private const val MIN_EDGE_CLIPPED_TOUCH_TARGET_DP = 32
  private const val HELP_URL = "https://support.google.com/accessibility/android/answer/7101858"

  /** A width and height in dp. */
  private data class TargetSize(val width: Int, val height: Int)

  /**
   * One node on the iterative DFS worklist, with the visible viewports of enclosing forward-scrollable containers, the active visibility
   * [clip], the active [touchClip] for raw bounds, and the root app [window] for exported Compose `touchBounds`.
   */
  private class TraversalNode(
    val node: ComponentTreeNode,
    val scrollViewports: List<ComponentBounds>,
    val clip: ComponentBounds,
    val touchClip: ComponentBounds,
    val window: ComponentBounds,
  )

  /**
   * Shared mutable state for the uncovered-touch-area pass: the remaining [unclaimed] screen region, recorded uncovered [areas] per Compose
   * node, and the screen's [bottomBars] and [screenHeightPx] for scroll-viewport clipping.
   */
  private class ClaimState(
    val unclaimed: Area,
    val areas: MutableMap<ComponentTreeNode, ComponentBounds>,
    val bottomBars: List<ComponentBounds>,
    val screenHeightPx: Int,
  )

  /**
   * Checks for touch targets smaller than 48x48dp, allowing 32dp along axes where they touch the screen edge. Evaluates every visible
   * clickable node that accessibility services see, including nested and disabled ones (matching ATF's filter).
   */
  override fun check(context: CheckContext): List<UiCheckIssue> {
    val screenClip = ComponentBounds(0, 0, context.screenWidthPx, context.screenHeightPx)
    val bottomBars = context.findBottomBars()
    val uncoveredTouchAreas = uncoveredComposeTouchAreas(context, screenClip, bottomBars)
    val stack = ArrayDeque<TraversalNode>(context.roots.size)
    // For Views, each root is the app window. For Compose, a preview root can be shrink-wrapped smaller than its touch area, while
    // ComposeTouchBounds already clips touchBounds to the Compose root window; keep rootClip for scroll containers.
    for (i in context.roots.lastIndex downTo 0) {
      val root = context.roots[i]
      val rootClip = screenClip.intersection(root.bounds)
      val window = if (root.isViewNode()) rootClip else screenClip
      stack.addLast(TraversalNode(root, emptyList(), rootClip, window, window))
    }
    return buildList {
      while (stack.isNotEmpty()) {
        val current = stack.removeLast()
        val node = current.node
        if (!node.isVisible() || !node.bounds.intersects(current.clip) || node.hidesComposeSubtree()) continue
        if (node.isClickable() && !node.isHiddenComposeNode()) {
          // A Compose node the uncovered-area pass skipped is not in the accessibility tree ATF checks.
          val touchArea = if (node.isViewNode()) node.bounds else uncoveredTouchAreas[node]
          if (touchArea != null) {
            val targetClip = if (node.touchBounds != null) current.window else current.touchClip
            createIssueIfTooSmall(node, touchArea, current.scrollViewports, targetClip, context)?.let(::add)
          }
        }
        val children = node.children?.takeIf { it.isNotEmpty() } ?: continue
        val childClip = node.childViewportClip(current.clip, bottomBars, context.screenHeightPx)
        val childViewports =
          if (node.canScrollForward()) {
            val uncovered = if (!node.isViewNode()) uncoveredTouchAreas[node] else null
            val scrollViewport = if (uncovered != null && childClip.intersects(uncovered)) childClip.intersection(uncovered) else childClip
            current.scrollViewports + scrollViewport
          } else {
            current.scrollViewports
          }
        val childTouchClip = if (node.isScrollableContainer()) childClip else current.touchClip
        for (i in children.lastIndex downTo 0) {
          stack.addLast(TraversalNode(children[i], childViewports, childClip, childTouchClip, current.window))
        }
      }
    }
  }

  /**
   * Returns true if this Compose node and its subtree are hidden from accessibility. Studio builds ATF's Compose hierarchy from
   * accessibility nodes, which leave them out, but builds its View hierarchy from the View tree, which keeps hidden Views.
   */
  private fun ComponentTreeNode.hidesComposeSubtree(): Boolean = !isViewNode() && hidesSubtreeFromAccessibility()

  /** Returns true if this Compose node itself is hidden from accessibility (see [hidesComposeSubtree] for why Views are kept). */
  private fun ComponentTreeNode.isHiddenComposeNode(): Boolean = !isViewNode() && isNotImportantForAccessibility()

  /**
   * Extension beyond ATF's own check: returns the touch area accessibility services report for each Compose node across all roots, which is
   * what ATF measures. Compose builds those bounds in `SemanticsOwner.getAllUncoveredSemanticsNodesToIntObjectMap`: it visits children in
   * reverse draw order (highest `zIndex` first, ties last-to-first), gives each node the bounding box of its viewport-clipped touch area
   * minus the area already claimed by the nodes visited before it, and claims the node's touch area once its subtree is done. Roots share
   * one unclaimed region because `ComponentTreeExtractor` unwraps preview wrappers, so multiple top-level composables share one
   * `SemanticsOwner`. A node gets its area before its children are visited, so the exporter's duplicated child node can't trim it.
   */
  private fun uncoveredComposeTouchAreas(
    context: CheckContext,
    screenClip: ComponentBounds,
    bottomBars: List<ComponentBounds>,
  ): Map<ComponentTreeNode, ComponentBounds> {
    val state = ClaimState(Area(screenClip.toRectangle()), IdentityHashMap(), bottomBars, context.screenHeightPx)
    context.roots.zSortedReversed().forEach { root ->
      val rootClip = screenClip.intersection(root.bounds)
      val window = if (root.isViewNode()) rootClip else screenClip
      claimTouchAreas(root, parent = null, rootClip, window, window, state)
    }
    return state.areas
  }

  /**
   * Records [node]'s touch area still left in [state]'s unclaimed region, visits its children in reverse draw order, then removes the
   * node's viewport-clipped touch area from the unclaimed region if it is important for accessibility. Like Compose's
   * `SemanticsOwner.findAllSemanticNodesRecursive`, both the uncovered check and subtraction use the viewport-clipped touch area
   * ([touchClip]) so overhanging `touchBounds` never cover siblings outside a scroll container, while the recorded touch area for exported
   * `touchBounds` keeps [window] clipping so 48dp expansion across padded scroll containers is preserved. Views are not part of this pass,
   * since ATF reads their bounds from the View tree. A node that duplicates its [parent] is left out, since it is the same accessibility
   * node.
   */
  private fun claimTouchAreas(
    node: ComponentTreeNode,
    parent: ComponentTreeNode?,
    clip: ComponentBounds,
    touchClip: ComponentBounds,
    window: ComponentBounds,
    state: ClaimState,
  ) {
    if (!node.isVisible() || !node.bounds.intersects(clip) || node.hidesComposeSubtree()) return
    val isComposeSemanticsNode = !node.isViewNode() && !node.semantics.isNullOrEmpty() && !node.duplicates(parent)
    var claimedArea: Area? = null
    if (isComposeSemanticsNode) {
      val clippedTouch = node.touchBounds?.intersection(window) ?: node.bounds.intersection(touchClip)
      val viewportTouch = clippedTouch.intersection(touchClip)
      if (viewportTouch.isEmpty()) return
      val viewportArea = Area(viewportTouch.toRectangle()).apply { intersect(state.unclaimed) }
      if (viewportArea.isEmpty) return
      val touchArea =
        if (viewportTouch == clippedTouch) viewportArea else Area(clippedTouch.toRectangle()).apply { intersect(state.unclaimed) }
      val uncovered = touchArea.bounds
      state.areas[node] = ComponentBounds(uncovered.x, uncovered.y, uncovered.x + uncovered.width, uncovered.y + uncovered.height)
      claimedArea = viewportArea
    }
    val children = node.children?.takeIf { it.isNotEmpty() }
    if (children != null) {
      val childClip = node.childViewportClip(clip, state.bottomBars, state.screenHeightPx)
      val childTouchClip = if (node.isScrollableContainer()) childClip else touchClip
      children.zSortedReversed().forEach { claimTouchAreas(it, node, childClip, childTouchClip, window, state) }
    }
    if (claimedArea != null && node.claimsTouchArea()) state.unclaimed.subtract(claimedArea)
  }

  /** Returns these nodes in reverse Compose draw order: highest `Modifier.zIndex` first, breaking ties last-to-first. */
  private fun List<ComponentTreeNode>.zSortedReversed(): List<ComponentTreeNode> {
    if (size <= 1) return this
    var zIndices: FloatArray? = null
    for (i in indices) {
      val z = this[i].zIndex()
      if (z != 0f) {
        if (zIndices == null) zIndices = FloatArray(size)
        zIndices[i] = z
      }
    }
    val zs = zIndices ?: return asReversed()
    return indices.sortedBy { zs[it] }.asReversed().map { this[it] }
  }

  /**
   * Returns this node's `Modifier.zIndex` (default `0f`), unwrapping single-child composable delegates via [layoutDelegate] without
   * crossing pure layout containers.
   */
  private fun ComponentTreeNode.zIndex(): Float =
    if (isViewNode()) 0f else layoutDelegate().modifiers?.get("zIndex")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f

  /**
   * Returns true if this Compose semantics node claims area in Compose's uncovered-semantics pass, like
   * `SemanticsNode.isImportantForAccessibility`: nodes hidden from accessibility or carrying only `testTag` do not cover earlier siblings.
   */
  private fun ComponentTreeNode.claimsTouchArea(): Boolean = !isHiddenComposeNode() && semantics?.keys?.any { it != "testTag" } == true

  /**
   * Returns true if this node is the exporter's copy of [parent]: a node without a source location that has the same bounds, touch area and
   * semantics, such as the inner layout of `Row(Modifier.selectable(...))`. Compose has a single accessibility node for both.
   */
  private fun ComponentTreeNode.duplicates(parent: ComponentTreeNode?): Boolean =
    parent != null &&
      sourceLocation == null &&
      bounds == parent.bounds &&
      touchBounds == parent.touchBounds &&
      semantics == parent.semantics

  /** Returns these bounds as an AWT rectangle for area operations. */
  private fun ComponentBounds.toRectangle(): Rectangle = Rectangle(left, top, width, height)

  /** Returns true if these bounds have no area. */
  private fun ComponentBounds.isEmpty(): Boolean = width <= 0 || height <= 0

  /**
   * Returns true if this container can scroll forward, like ATF's `canScrollForward`. The tree exports `scrollAxis` only when the content
   * overflows, while `modifiers["scroll"]` is also set on scroll modifiers whose content fits. Trade-off: a View exports `scrollAxis` when
   * it can scroll either way, so a View that can only scroll backward (rare at the initial position) is treated as scrolling forward.
   */
  private fun ComponentTreeNode.canScrollForward(): Boolean = semantics?.get("scrollAxis") != null

  /**
   * Returns an issue if [node]'s [touchArea] is too small, or null otherwise. [touchArea] is Compose's `touchBounds` when present (what ATF
   * reads), else the node's bounds, clipped to [clip] (the app window for exported Compose `touchBounds`, narrowed by enclosing scroll
   * viewports for raw `bounds`). Targets against the edge of a container in [scrollViewports] (which can scroll forward) are skipped, like
   * ATF.
   */
  private fun createIssueIfTooSmall(
    node: ComponentTreeNode,
    touchArea: ComponentBounds,
    scrollViewports: List<ComponentBounds>,
    clip: ComponentBounds,
    context: CheckContext,
  ): UiCheckIssue? {
    if (scrollViewports.any { touchArea.isAgainstScrollableEdge(it) }) return null
    val clipped = touchArea.intersection(clip)
    val size = TargetSize(clipped.width.pxToDp(context.densityDpi), clipped.height.pxToDp(context.densityDpi))
    val required =
      TargetSize(
        minSizeDp(isOnEdge = clipped.left == 0 || clipped.right == context.screenWidthPx),
        minSizeDp(isOnEdge = clipped.top == 0 || clipped.bottom == context.screenHeightPx),
      )
    if (size.width >= required.width && size.height >= required.height) return null
    return createIssueData(node, context, clipped, size, required)
  }

  /**
   * Returns true if this touch area reaches the bottom or right edge of a forward-scrollable container's visible [viewport], like ATF's
   * `isAgainstScrollableEdge` (whose result is NOT_RUN). ATF checks the top and left edges only when the container can scroll backward,
   * which a preview at its initial scroll position cannot, and checks both the bottom and right edges, whatever the scroll axis, when it
   * can scroll forward.
   */
  private fun ComponentBounds.isAgainstScrollableEdge(viewport: ComponentBounds): Boolean =
    bottom >= viewport.bottom || right >= viewport.right

  /**
   * Returns the minimum size in dp along an axis. Like ATF's `getMinimumAllowableSizeForView`, it is smaller when the on-screen touch area
   * touches the screen edge on that axis, since the target may continue off screen.
   */
  private fun minSizeDp(isOnEdge: Boolean): Int = if (isOnEdge) MIN_EDGE_CLIPPED_TOUCH_TARGET_DP else MIN_TOUCH_TARGET_DP

  /** Creates a touch target size finding for [node] with explicit [clipped] bounds, its [size] and the [required] size, in dp. */
  private fun createIssueData(
    node: ComponentTreeNode,
    context: CheckContext,
    clipped: ComponentBounds,
    size: TargetSize,
    required: TargetSize,
  ): UiCheckIssue =
    buildIssueData(
      node = node,
      context = context,
      errorType = VisualLintErrorType.ATF,
      message = "Touch target size too small",
      description = learnMore(describe(size, required), HELP_URL),
      bounds = clipped.toRectData(),
    )

  /** Returns ATF's message for a [size] below the [required] size: the axis that is too small, or both. */
  private fun describe(size: TargetSize, required: TargetSize): String =
    when {
      size.width >= required.width ->
        "This item's height is ${size.height}dp. Consider making the height of this touch target ${required.height}dp or larger."
      size.height >= required.height ->
        "This item's width is ${size.width}dp. Consider making the width of this touch target ${required.width}dp or larger."
      else ->
        "This item's size is ${size.width}dp x ${size.height}dp. Consider making this touch target ${required.width}dp wide and " +
          "${required.height}dp high or larger."
    }
}
