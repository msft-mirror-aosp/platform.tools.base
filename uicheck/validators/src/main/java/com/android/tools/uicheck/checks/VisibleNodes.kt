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

import com.android.tools.uicheck.ComponentBounds
import com.android.tools.uicheck.ComponentTreeNode
import kotlin.math.max
import kotlin.math.min

/** Returns true if this [ComponentBounds] and [other] both have positive dimensions and intersect with non-zero overlapping area. */
internal fun ComponentBounds.intersects(other: ComponentBounds): Boolean =
  width > 0 &&
    height > 0 &&
    other.width > 0 &&
    other.height > 0 &&
    left < other.right &&
    right > other.left &&
    top < other.bottom &&
    bottom > other.top

/** Computes the rectangular intersection between this [ComponentBounds] and [other]. */
internal fun ComponentBounds.intersection(other: ComponentBounds): ComponentBounds {
  val l = max(left, other.left)
  val t = max(top, other.top)
  val r = max(l, min(right, other.right))
  val b = max(t, min(bottom, other.bottom))
  return ComponentBounds(l, t, r, b)
}

/**
 * Returns every visible node in pre-order whose bounds intersect the screen and any enclosing scrollable container's viewport. Nodes
 * matching [skipSubtree] and their descendants are skipped, and when [stopAt] returns true for a node, that node is yielded and its
 * descendants are skipped.
 */
internal fun CheckContext.visibleNodes(
  skipSubtree: (ComponentTreeNode) -> Boolean = { false },
  stopAt: (ComponentTreeNode) -> Boolean = { false },
): Sequence<ComponentTreeNode> = visibleNodesWithClip(skipSubtree, stopAt).map { it.first }

/**
 * Calls [action] on every visible node in pre-order (with its active viewport [ComponentBounds] clip) whose bounds intersect the screen and
 * any enclosing scrollable container's viewport. Nodes matching [skipSubtree] and their descendants are skipped, and when [stopAt] returns
 * true for a node, [action] runs on that node and its descendants are skipped.
 */
internal fun CheckContext.forEachVisibleNodeWithClip(
  skipSubtree: (ComponentTreeNode) -> Boolean = { false },
  stopAt: (ComponentTreeNode) -> Boolean = { false },
  action: (ComponentTreeNode, ComponentBounds) -> Unit,
) = visibleNodesWithClip(skipSubtree, stopAt).forEach { (node, clip) -> action(node, clip) }

/** Shared traversal behind [visibleNodes] and [forEachVisibleNodeWithClip]: yields each visible node with the clip active at it. */
private fun CheckContext.visibleNodesWithClip(
  skipSubtree: (ComponentTreeNode) -> Boolean,
  stopAt: (ComponentTreeNode) -> Boolean,
): Sequence<Pair<ComponentTreeNode, ComponentBounds>> = sequence {
  val screenClip = ComponentBounds(0, 0, screenWidthPx.coerceAtLeast(0), screenHeightPx.coerceAtLeast(0))
  val bottomBars = findBottomBars()
  roots.forEach { yieldVisibleNode(it, screenClip, bottomBars, screenHeightPx, skipSubtree, stopAt) }
}

/**
 * Recursively yields [node] with [clip] and its non-skipped visible descendants that intersect [clip], stopping recursion into children
 * when [stopAt] matches.
 */
private suspend fun SequenceScope<Pair<ComponentTreeNode, ComponentBounds>>.yieldVisibleNode(
  node: ComponentTreeNode,
  clip: ComponentBounds,
  bottomBars: List<ComponentBounds>,
  screenHeightPx: Int,
  skipSubtree: (ComponentTreeNode) -> Boolean,
  stopAt: (ComponentTreeNode) -> Boolean,
) {
  if (!node.isVisible() || !node.bounds.intersects(clip) || skipSubtree(node)) return
  yield(node to clip)
  if (stopAt(node)) return
  val childClip = node.childViewportClip(clip, bottomBars, screenHeightPx)
  node.children?.forEach { yieldVisibleNode(it, childClip, bottomBars, screenHeightPx, skipSubtree, stopAt) }
}

/**
 * Computes the visible viewport clip for children of this node, clipping scrollable containers to their own bounds and, for Compose, above
 * any horizontally overlapping external bottom bar in [bottomBars] (unless a visible bottom-half bar resides inside this container's
 * subtree).
 *
 * The bar clip mirrors Studio's Compose hierarchy: `AccessibilityViewInfoParser` reads `AccessibilityNodeInfo` children, and Compose only
 * lists nodes that are not covered by another node. Studio's View hierarchy has no such filter, so classic Views are not clipped by bars.
 */
internal fun ComponentTreeNode.childViewportClip(
  clip: ComponentBounds,
  bottomBars: List<ComponentBounds>,
  screenHeightPx: Int,
): ComponentBounds {
  if (!isScrollableContainer()) return clip
  val maxBottom = if (isViewNode()) bounds.bottom else coveringBarTop(clip, bottomBars, screenHeightPx) ?: bounds.bottom
  return clip.intersection(ComponentBounds(bounds.left, bounds.top, bounds.right, maxBottom))
}

/**
 * Returns the top of the highest outer bottom bar in [bottomBars] that covers the lower part of this container, or null if no bar clips it.
 * A container that holds its own bottom bar is never clipped by outer bars.
 */
private fun ComponentTreeNode.coveringBarTop(clip: ComponentBounds, bottomBars: List<ComponentBounds>, screenHeightPx: Int): Int? {
  // Only the part of this container that its ancestors leave on screen can sit under a bar.
  val visible = clip.intersection(bounds)
  val barTop = bottomBars.filter { it.coversBottomOf(visible) }.minOfOrNull { it.top } ?: return null
  if (barTop >= bounds.bottom) return null
  // Checked last because it walks the whole subtree.
  return if (containsBottomBar(clip, screenHeightPx)) null else barTop
}

/** Returns true if this bar overlaps [area] horizontally and starts below the top of [area]. */
private fun ComponentBounds.coversBottomOf(area: ComponentBounds): Boolean = left < area.right && right > area.left && top > area.top

/** Collects the bounds of visible bottom bar components intersecting the active viewport in the bottom half of the screen. */
internal fun CheckContext.findBottomBars(): List<ComponentBounds> {
  if (screenWidthPx <= 0 || screenHeightPx <= 0) return emptyList()
  val screenClip = ComponentBounds(0, 0, screenWidthPx, screenHeightPx)
  val bars = mutableListOf<ComponentBounds>()
  for (root in roots) {
    scanBottomBars(root, screenClip, screenHeightPx, bars)
  }
  return bars
}

/** Recursively scans [node] within [clip] to collect visible bottom bar bounds into [out]. */
private fun scanBottomBars(
  node: ComponentTreeNode,
  clip: ComponentBounds,
  screenHeightPx: Int,
  out: MutableList<ComponentBounds>,
) {
  if (!node.isVisible() || !node.bounds.intersects(clip)) return
  // Records only the on-screen part, so a bar on a half-visible pager page does not cover the next page.
  val visibleBar = node.bounds.intersection(clip)
  if (node.name in BOTTOM_BAR_NAMES && visibleBar.top >= screenHeightPx / 2) {
    out.add(visibleBar)
  }
  val childClip = if (node.isScrollableContainer()) clip.intersection(node.bounds) else clip
  for (child in node.children.orEmpty()) {
    scanBottomBars(child, childClip, screenHeightPx, out)
  }
}

/** Returns true if this visible node or any visible descendant intersecting [clip] is a bottom-half bottom bar component. */
private fun ComponentTreeNode.containsBottomBar(clip: ComponentBounds, screenHeightPx: Int): Boolean {
  if (!isVisible() || !bounds.intersects(clip)) return false
  if (name in BOTTOM_BAR_NAMES && bounds.intersection(clip).top >= screenHeightPx / 2) return true
  val nextClip = if (isScrollableContainer()) clip.intersection(bounds) else clip
  return children?.any { it.containsBottomBar(nextClip, screenHeightPx) } == true
}

/** Returns true if this node is non-zero in size and not hidden by visibility or alpha modifiers. */
internal fun ComponentTreeNode.isVisible(): Boolean {
  if (bounds.width <= 0 || bounds.height <= 0) return false
  val vis = semantics?.get("visibility") ?: parameters?.get("visibility")
  if (vis == "INVISIBLE" || vis == "GONE") return false
  val alpha = (modifiers?.get("alpha") ?: semantics?.get("alpha"))?.toFloatOrNull()
  if (alpha != null && alpha <= 0f) return false
  return true
}

/** Returns true if this node exposes an accessibility action matching [actionName]. */
internal fun ComponentTreeNode.hasAction(actionName: String): Boolean =
  semantics?.get("actions")?.split(',')?.any {
    it.trim().equals(actionName, ignoreCase = true)
  } == true

/** Returns true if this node represents a vertically or horizontally scrollable viewport. */
internal fun ComponentTreeNode.isScrollableContainer(): Boolean = semantics?.get("scrollAxis") != null || modifiers?.get("scroll") == "true"
