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
import com.android.tools.uicheck.snapshot.UiCheckBounds
import com.android.tools.uicheck.snapshot.UiCheckIssue
import com.android.tools.visuallint.VisualLintErrorType
import com.android.utils.XmlUtils

/**
 * Finds text that is at least half covered by a sibling drawn on top of it, mirroring Android Studio's `OverlapAnalyzer`. Compose buttons
 * on top of sibling text are allowed.
 */
object OverlapCheck : ComponentTreeCheck {
  private const val OVERLAP_RATIO_THRESHOLD = 0.5
  private const val HEX_ARGB_COLOR_LENGTH = 9
  private const val ZERO_ALPHA_COLOR_PREFIX = "#00"

  /** Non-painting Compose layout containers that Compose's accessibility tree leaves out when they have no semantics. */
  private val COMPOSE_PURE_LAYOUT_NAMES =
    setOf(
      "Box",
      "BoxWithConstraints",
      "Row",
      "Column",
      "FlowRow",
      "FlowColumn",
      "ConstraintLayout",
      "Spacer",
    )

  /**
   * Non-painting Compose lazy list and pager containers. Their exported node has no semantics, but Compose puts the scroll semantics on an
   * inner node (`LazySaveableStateHolderProvider`), so the accessibility tree always keeps a scroll node and never lifts their items.
   */
  private val COMPOSE_LAZY_CONTAINER_NAMES =
    setOf(
      "LazyColumn",
      "LazyRow",
      "LazyVerticalGrid",
      "LazyHorizontalGrid",
      "LazyVerticalStaggeredGrid",
      "LazyHorizontalStaggeredGrid",
      "HorizontalPager",
      "VerticalPager",
      "ScalingLazyColumn",
      "TransformingLazyColumn",
    )

  /** Checks for text components obscured by overlapping sibling views or Composables. */
  override fun check(context: CheckContext): List<UiCheckIssue> {
    if (context.screenWidthPx <= 0 || context.screenHeightPx <= 0) return emptyList()
    val screenClip = ComponentBounds(0, 0, context.screenWidthPx, context.screenHeightPx)
    return analyzeTree(context.roots, screenClip, context.findBottomBars(), context)
  }

  // --- Traversal & overlap check ---

  /**
   * Iteratively traverses visible sibling groups in draw order to return overlap issues, matching
   * `OverlapAnalyzer.findOverlapOfTextViewIssues`.
   *
   * @param bottomBars visible bottom-half bottom bars used to clip scrollable Compose viewports.
   */
  private fun analyzeTree(
    roots: List<ComponentTreeNode>,
    screenClip: ComponentBounds,
    bottomBars: List<ComponentBounds>,
    context: CheckContext,
  ): List<UiCheckIssue> = buildList {
    val pending = ArrayDeque<Pair<List<ComponentTreeNode>, ComponentBounds>>()
    pending.addLast(roots to screenClip)

    while (pending.isNotEmpty()) {
      val (siblings, clip) = pending.removeLast()

      // 1. Collect visible siblings in back-to-front draw order, lifting semantics-free Compose layout containers.
      val ordered = visibleInDrawOrder(siblings, clip, bottomBars, context)

      // 2. Precompute the opaque occluders each sibling contributes once so subtrees are never re-walked per text node.
      val occludersPerSibling = ordered.map { (node, nodeClip) -> opaqueOccludersFor(node, nodeClip, bottomBars, context) }

      // 3. Compare each text target only against siblings drawn on top of it (j > i).
      for (i in ordered.indices) {
        val (target, targetClip) = ordered[i]
        if (!target.isOverlapTarget()) continue
        val targetBounds = target.effectiveOverlapBounds(targetClip)
        if (targetBounds.area <= 0) continue

        for (j in (i + 1) until ordered.size) {
          for ((occluder, occluderBounds) in occludersPerSibling[j]) {
            coveringIssue(target, targetBounds, occluder, occluderBounds, context)?.let(::add)
          }
        }
      }

      // 4. Push non-empty children in reverse draw order so LIFO pops visit sibling subtrees in draw order.
      for ((child, childParentClip) in ordered.asReversed()) {
        val children = child.children?.takeIf { it.isNotEmpty() } ?: continue
        val childClip = child.childViewportClip(childParentClip, bottomBars, context.screenHeightPx)
        pending.addLast(children to childClip)
      }
    }
  }

  /**
   * Returns an overlap issue if [occluderBounds] covers at least [OVERLAP_RATIO_THRESHOLD] of [targetBounds], or null otherwise. Callers
   * must ensure `targetBounds.area > 0`.
   */
  private fun coveringIssue(
    target: ComponentTreeNode,
    targetBounds: UiCheckBounds,
    occluder: ComponentTreeNode,
    occluderBounds: UiCheckBounds,
    context: CheckContext,
  ): UiCheckIssue? {
    val intersection = targetBounds.intersectionArea(occluderBounds)
    return if (intersection.toDouble() / targetBounds.area >= OVERLAP_RATIO_THRESHOLD) {
      createIssueData(target, occluder, context)
    } else {
      null
    }
  }

  /** Creates an overlap finding reporting that [first] is obscured by [second]. */
  private fun createIssueData(
    first: ComponentTreeNode,
    second: ComponentTreeNode,
    context: CheckContext,
  ): UiCheckIssue {
    val firstName = first.nameWithId()
    val secondName = second.nameWithId()
    val firstHtml = XmlUtils.toXmlTextValue(firstName)
    val secondHtml = XmlUtils.toXmlTextValue(secondName)
    return buildIssueData(
      node = first,
      context = context,
      errorType = VisualLintErrorType.OVERLAP,
      message = "$firstName is covered by $secondName",
      description =
        "Content of $firstHtml is partially covered by $secondHtml in a preview configuration.<br/>" +
          "This may affect text readability. Fix this issue by adjusting widget positioning.",
    )
  }

  // --- Draw order & occluder resolution ---

  /**
   * Returns visible [siblings] intersecting [clip], each paired with its active clip, stable-sorted back-to-front by [drawZOrder] before
   * lifting transparent semantics-free Compose layout containers.
   *
   * This mirrors Studio's draw order: classic `View`s sort by `View.getElevation()` then index, while Compose orders each level by
   * `LayoutNode.zSortedChildrenList` (`Modifier.zIndex()` ascending, then placement order) and omits semantics-free layout nodes.
   */
  private fun visibleInDrawOrder(
    siblings: List<ComponentTreeNode>,
    clip: ComponentBounds,
    bottomBars: List<ComponentBounds>,
    context: CheckContext,
  ): List<Pair<ComponentTreeNode, ComponentBounds>> =
    siblings
      .filter { it.isVisible() && it.bounds.intersects(clip) }
      .sortedBy { it.drawZOrder() }
      .flatMap { node ->
        if (node.isFlattenedInAccessibilityTree()) {
          val childClip = node.childViewportClip(clip, bottomBars, context.screenHeightPx)
          visibleInDrawOrder(node.children.orEmpty(), childClip, bottomBars, context)
        } else {
          listOf(node to clip)
        }
      }

  /**
   * Returns the visible non-transparent, non-`Button`-role occluders contributed by [node] within [parentClip], paired with their
   * [effectiveOverlapBounds]. Transparent [COMPOSE_PURE_LAYOUT_NAMES] containers descend into their clipped visible children, while
   * un-backgrounded [COMPOSE_LAZY_CONTAINER_NAMES] stay unexpanded.
   */
  private fun opaqueOccludersFor(
    node: ComponentTreeNode,
    parentClip: ComponentBounds,
    bottomBars: List<ComponentBounds>,
    context: CheckContext,
  ): List<Pair<ComponentTreeNode, UiCheckBounds>> =
    when {
      node.isTransparentComposeLayoutExtension() && node.simpleComponentName() in COMPOSE_PURE_LAYOUT_NAMES -> {
        val childClip = node.childViewportClip(parentClip, bottomBars, context.screenHeightPx)
        node.children
          .orEmpty()
          .filter { it.isVisible() && it.bounds.intersects(childClip) }
          .flatMap { opaqueOccludersFor(it, childClip, bottomBars, context) }
      }
      node.isComposeButtonRole() || node.isTransparentComposeLayoutExtension() -> emptyList()
      else -> listOf(node to node.effectiveOverlapBounds(parentClip))
    }

  /**
   * Returns the bounds used for overlap math under [clip]: classic `View`s compare unclipped `View` bounds like `OverlapAnalyzer`, whereas
   * Compose nodes intersect with [clip] to match `AccessibilityNodeInfo.boundsInScreen` viewport and bottom-bar clipping.
   */
  private fun ComponentTreeNode.effectiveOverlapBounds(clip: ComponentBounds): UiCheckBounds =
    (if (isViewNode()) bounds else bounds.intersection(clip)).toRectData()

  /**
   * Returns this node's sibling draw z-order (`0f` when unset or non-finite): `View.getElevation()` for classic Android `View`s and
   * `Modifier.zIndex()` (unwrapping composable delegates via [layoutDelegate]) for Compose nodes.
   */
  private fun ComponentTreeNode.drawZOrder(): Float {
    val raw = if (isViewNode()) semantics?.get("elevation") else layoutDelegate().modifiers?.get("zIndex")
    return raw?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
  }

  // --- Compose & View predicates ---

  /** Returns true if this node is subject to text overlap checks in either XML (`View`) or Compose. */
  private fun ComponentTreeNode.isOverlapTarget(): Boolean = if (isViewNode()) isViewTextOrButton() else isTextComponent()

  /**
   * Returns true if Compose's accessibility tree leaves this node out: a transparent layout container with no semantics. Containers with
   * semantics (such as a clickable `Row`) and lazy lists or pagers (which always have an inner scroll node) stay in that tree, so their
   * children are not lifted.
   */
  private fun ComponentTreeNode.isFlattenedInAccessibilityTree(): Boolean =
    isTransparentComposeLayoutExtension() && simpleComponentName() in COMPOSE_PURE_LAYOUT_NAMES && semantics.isNullOrEmpty()

  /**
   * Unwraps single-child, same-bounds composable call wrappers on a non-`View` node (such as `Card` -> `Surface` -> `Box` or `LazyColumn`
   * -> `LazyList` -> `LazyLayout` -> `LazySaveableStateHolderProvider`) that carry no modifiers or semantics of their own, stopping at pure
   * layout containers. Callers must ensure `!isViewNode()`.
   */
  private fun ComponentTreeNode.layoutDelegate(): ComponentTreeNode {
    var current = this
    while (
      current.modifiers.isNullOrEmpty() && current.semantics.isNullOrEmpty() && current.simpleComponentName() !in COMPOSE_PURE_LAYOUT_NAMES
    ) {
      val child = current.children?.singleOrNull() ?: break
      if (child.bounds != current.bounds) break
      current = child
    }
    return current
  }

  /**
   * Returns true if this Composable has the `Button` role. `OverlapAnalyzer` skips `android.widget.Button` (reported in Compose for leaf
   * `Role.Button` nodes and a button's inner fake role node), and `OverlapCheck` extends that exemption to Compose `Button`-role siblings
   * (excluding checkboxes, switches, radio buttons, and tabs).
   */
  private fun ComponentTreeNode.isComposeButtonRole(): Boolean = !isViewNode() && hasButtonRoleAtSameBounds(bounds)

  /**
   * Returns true if this node, or a visible un-backgrounded descendant chain with the same [outerBounds], has the `Button` role. Material
   * `Button` puts the role on an inner `Surface`/`Box`, while stopping at painted backgrounds avoids misclassifying a painted container
   * wrapping a full-size `Button`.
   */
  private fun ComponentTreeNode.hasButtonRoleAtSameBounds(outerBounds: ComponentBounds): Boolean =
    semantics?.get("role") == "Button" ||
      (!hasPaintedBackground() &&
        children.orEmpty().any { it.isVisible() && it.bounds == outerBounds && it.hasButtonRoleAtSameBounds(outerBounds) })

  /** Returns true if this Composable node carries a non-transparent `Modifier.background`. */
  private fun ComponentTreeNode.hasPaintedBackground(): Boolean {
    val colorToken = modifiers?.get("background")?.substringBefore(',')?.trim() ?: return false
    return !(colorToken.length == HEX_ARGB_COLOR_LENGTH && colorToken.startsWith(ZERO_ALPHA_COLOR_PREFIX, ignoreCase = true))
  }

  /**
   * Component-Tree Extension (Transparent Compose Layout Exclusion): Returns true when this Composable node is an un-backgrounded layout or
   * scroll container (`Box`, `Row`, `Column`, `Spacer`, `LazyColumn`, etc.) with no explicit semantics role that draws nothing itself.
   *
   * Purpose: Prevents false-positive overlap findings when a transparent layout sibling spans over sibling text. Why needed beyond
   * `OverlapAnalyzer`: `OverlapAnalyzer` only evaluates Compose nodes with `AccessibilityNodeInfo`, omitting pure layout containers.
   */
  private fun ComponentTreeNode.isTransparentComposeLayoutExtension(): Boolean =
    !isViewNode() &&
      semantics?.get("role") == null &&
      !layoutDelegate().hasPaintedBackground() &&
      simpleComponentName().let { it in COMPOSE_PURE_LAYOUT_NAMES || it in COMPOSE_LAZY_CONTAINER_NAMES }
}
