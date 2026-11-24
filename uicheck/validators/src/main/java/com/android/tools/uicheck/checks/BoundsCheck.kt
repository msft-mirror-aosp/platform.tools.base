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

/** Scrollable axis(es) along which a container intentionally allows content to extend beyond its viewport. */
private enum class ScrollAxis {
  NONE,
  VERTICAL,
  HORIZONTAL,
  BOTH,
}

/** Traversal state for one visible container node in [BoundsCheck]. */
private data class TraversalNode(
  val node: ComponentTreeNode,
  val parentBounds: ComponentBounds,
  val viewportClip: ComponentBounds,
  val appBarBounds: ComponentBounds?,
  val scrollAxis: ScrollAxis = ScrollAxis.NONE,
)

/**
 * Finds components that extend past their parent or the screen so part of them is hidden, mirroring Android Studio's `BoundsAnalyzer` while
 * adapting parent-clipping rules to serialized Compose `ViewInfo` trees via dedicated extension helpers.
 */
object BoundsCheck : ComponentTreeCheck {
  /** Checks for components that extend past their parent container or screen bounds. */
  override fun check(context: CheckContext): List<UiCheckIssue> {
    if (context.screenWidthPx <= 0 || context.screenHeightPx <= 0) return emptyList()
    val screenBounds = screenBoundsFor(context)
    val bottomBars = context.findBottomBars()
    return collectIssues(context, screenBounds, bottomBars)
  }

  /**
   * Computes screen bounds for [context]. When `renderedImage` is absent or downscaled, `screenHeightPx` falls back to the inset content
   * height (`componentTree.height`) while node bounds remain in screen coordinates, so offset by the minimum visible root top.
   */
  private fun screenBoundsFor(context: CheckContext): ComponentBounds {
    val image = context.renderedImage
    val hasUnscaledImage = image != null && image.width >= context.screenWidthPx && image.height >= context.screenHeightPx
    val topInset =
      if (hasUnscaledImage) {
        0
      } else {
        context.roots.filter { it.isVisible() }.minOfOrNull { it.bounds.top }?.coerceAtLeast(0) ?: 0
      }
    return ComponentBounds(0, topInset, context.screenWidthPx, topInset + context.screenHeightPx)
  }

  /** Iteratively traverses visible containers and returns findings for components extending past their parent or screen. */
  private fun collectIssues(
    context: CheckContext,
    screenBounds: ComponentBounds,
    bottomBars: List<ComponentBounds>,
  ): List<UiCheckIssue> = buildList {
    val reportedBounds = mutableSetOf<UiCheckBounds>()
    val pending = ArrayDeque<TraversalNode>()

    for (root in context.roots) {
      if (root.isVisible() && !isTransparentComposeWrapper(root, screenBounds) && isOutsideParent(root, screenBounds)) {
        val rect = root.bounds.toRectData()
        if (reportedBounds.add(rect)) add(createIssueData(root, context, rect))
      }
    }
    rootTraversalNodes(context.roots, screenBounds).asReversed().forEach(pending::addLast)

    while (pending.isNotEmpty()) {
      val (node, parentBounds, viewportClip, appBarBounds, inheritedScrollAxis) = pending.removeLast()
      // BoundsAnalyzer skips ScrollView, ScrollingView, and NestedScrollingParent along with their entire subtrees.
      if (node.isViewNode() && node.isScrollableContainer()) continue
      val currentAppBarBounds =
        if (!node.isViewNode() && node.simpleComponentName() in APP_BAR_COMPONENT_NAMES) node.bounds else appBarBounds
      val scrollAxis = node.scrollAxis().takeIf { it != ScrollAxis.NONE } ?: inheritedScrollAxis
      val childClip = node.childViewportClip(viewportClip, bottomBars, context.screenHeightPx)

      for (child in overflowingChildren(node, parentBounds, childClip, scrollAxis, currentAppBarBounds)) {
        val rect = child.bounds.toRectData()
        if (reportedBounds.add(rect)) add(createIssueData(child, context, rect))
      }
      childTraversalNodes(node, parentBounds, childClip, scrollAxis, currentAppBarBounds).asReversed().forEach(pending::addLast)
    }
  }

  /** Builds initial traversal frames for visible [roots] that intersect [screenBounds]. */
  private fun rootTraversalNodes(roots: List<ComponentTreeNode>, screenBounds: ComponentBounds): List<TraversalNode> =
    roots
      .filter { it.isVisible() && it.bounds.intersects(screenBounds) }
      .map { root ->
        TraversalNode(
          node = root,
          parentBounds = if (!isUnclippedComposeWrapper(root)) root.bounds else screenBounds,
          viewportClip = screenBounds,
          appBarBounds = null,
        )
      }

  /** Returns visible direct children of [node] that extend past their effective parent bounds along non-scrolling edges. */
  private fun overflowingChildren(
    node: ComponentTreeNode,
    parentBounds: ComponentBounds,
    childClip: ComponentBounds,
    scrollAxis: ScrollAxis,
    appBarBounds: ComponentBounds?,
  ): List<ComponentTreeNode> {
    if (scrollAxis == ScrollAxis.BOTH) return emptyList()
    return node.children.orEmpty().filter { child ->
      child.isVisible() &&
        child.bounds.intersectsAlongScrollAxis(childClip, scrollAxis) &&
        !isTransparentComposeWrapper(child, childClip) &&
        isOutsideParent(child, resolveComposeAppBarParentBounds(node, child, parentBounds, appBarBounds), scrollAxis)
    }
  }

  /**
   * Returns true if these bounds overlap [clip] along [scrollAxis], skipping children scrolled completely out of the visible band while
   * keeping children that are on-screen along the scroll axis and pushed off-screen on the cross axis.
   */
  private fun ComponentBounds.intersectsAlongScrollAxis(clip: ComponentBounds, scrollAxis: ScrollAxis): Boolean =
    when (scrollAxis) {
      ScrollAxis.NONE -> true
      ScrollAxis.VERTICAL -> top < clip.bottom && bottom > clip.top
      ScrollAxis.HORIZONTAL -> left < clip.right && right > clip.left
      ScrollAxis.BOTH -> false
    }

  /**
   * Returns true if [node] is an unclipped Compose wrapper whose visible descendants will be traversed within [clip], so findings attach to
   * the underlying visual component rather than the grouping wrapper.
   */
  private fun isTransparentComposeWrapper(node: ComponentTreeNode, clip: ComponentBounds): Boolean =
    isUnclippedComposeWrapper(node) && node.children.orEmpty().any { it.isVisible() } && node.bounds.intersects(clip)

  /** Builds traversal frames for visible children of [node] that intersect [childClip]. */
  private fun childTraversalNodes(
    node: ComponentTreeNode,
    parentBounds: ComponentBounds,
    childClip: ComponentBounds,
    scrollAxis: ScrollAxis,
    appBarBounds: ComponentBounds?,
  ): List<TraversalNode> =
    node.children.orEmpty().mapNotNull { child ->
      if (!child.isVisible() || !child.bounds.intersects(childClip)) return@mapNotNull null
      val isUnclippedWrapper = isUnclippedComposeWrapper(child)
      val nextParentBounds = if (isUnclippedWrapper) parentBounds else child.bounds
      val nextScrollAxis = if (isUnclippedWrapper) scrollAxis else ScrollAxis.NONE
      val nextAppBarBounds =
        if (appBarBounds != null && child.isAppBarPassthrough()) {
          if (child.isClipped()) appBarBounds.intersection(child.bounds) else appBarBounds
        } else {
          null
        }
      TraversalNode(child, nextParentBounds, childClip, nextAppBarBounds, nextScrollAxis)
    }

  /**
   * Baseline (`BoundsAnalyzer.isOutOfBounds`): returns true if [node]'s layout bounds extend outside [parentBounds] on any non-scrollable
   * edge permitted by [scrollAxis] or [node]'s own scroll axis.
   */
  private fun isOutsideParent(
    node: ComponentTreeNode,
    parentBounds: ComponentBounds,
    scrollAxis: ScrollAxis = ScrollAxis.NONE,
  ): Boolean {
    if (node.isViewNode() && node.isScrollableContainer()) return false
    val effectiveAxis = mergeScrollAxes(scrollAxis, node.scrollAxis())
    return node.bounds.extendsPast(parentBounds, effectiveAxis)
  }

  /** Returns true if these bounds extend outside [parentBounds] on any edge that does not scroll along [scrollAxis]. */
  private fun ComponentBounds.extendsPast(parentBounds: ComponentBounds, scrollAxis: ScrollAxis): Boolean =
    when (scrollAxis) {
      ScrollAxis.NONE -> left < parentBounds.left || right > parentBounds.right || top < parentBounds.top || bottom > parentBounds.bottom
      ScrollAxis.VERTICAL -> left < parentBounds.left || right > parentBounds.right
      ScrollAxis.HORIZONTAL -> top < parentBounds.top || bottom > parentBounds.bottom
      ScrollAxis.BOTH -> false
    }

  /** Combines two [ScrollAxis] values into the union of their scrollable directions. */
  private fun mergeScrollAxes(first: ScrollAxis, second: ScrollAxis): ScrollAxis =
    when {
      first == ScrollAxis.NONE -> second
      second == ScrollAxis.NONE -> first
      first == second -> first
      else -> ScrollAxis.BOTH
    }

  /**
   * Component-Tree Extension (Unclipped Compose Call-Group / `Box` Propagation): Returns true if [node] is an unclipped, unsized Compose
   * grouping node (`@Composable` call group or plain `Box`) that does not establish an independent layout clipping boundary over its
   * parent.
   *
   * Purpose: Prevents false positives when a child extends past an unsized intermediate `@Composable` call group or plain `Box` while still
   * fitting inside its enclosing `Card`, `Row`, `Column`, scrollable container, or screen bounds. Why needed beyond `BoundsAnalyzer`:
   * `PreviewComponentTree` includes Compose call-group nodes from `ui-tooling` `ViewInfo` that do not exist in `BoundsAnalyzer`'s
   * `View`/`AccessibilityNodeInfo` hierarchy.
   */
  private fun isUnclippedComposeWrapper(node: ComponentTreeNode): Boolean {
    if (node.isViewNode() || !node.semantics.isNullOrEmpty() || !node.modifiers.isNullOrEmpty()) return false
    val simple = node.simpleComponentName()
    if (simple == "Box") return true
    return simple !in COMPOSE_CONTAINER_NAMES && simple !in APP_BAR_COMPONENT_NAMES && !node.isComposeWidgetOrScaffold()
  }

  /** Returns true if this Compose node is internal app-bar chrome or a generic wrapper that should propagate `appBarBounds`. */
  private fun ComponentTreeNode.isAppBarPassthrough(): Boolean =
    !isViewNode() && (simpleComponentName() !in COMPOSE_CONTAINER_NAMES || isGenericWrapper()) && !isComposeWidgetOrScaffold()

  /** Returns true if this Compose node is a widget, lazy container, or `Scaffold` rather than an intermediate layout wrapper. */
  private fun ComponentTreeNode.isComposeWidgetOrScaffold(): Boolean {
    val simple = simpleComponentName()
    return simple in COMPOSE_LAZY_CONTAINER_NAMES ||
      simple == "Scaffold" ||
      simple in COMPOSE_IMAGE_OR_ICON_NAMES ||
      isButtonComponent() ||
      isTextComponent() ||
      isTextFieldComponent()
  }

  /**
   * Component-Tree Extension (Compose App-Bar Slot Bounds): Resolves the effective parent bounds inside a Material `TopAppBar`,
   * `BottomAppBar`, or `NavigationBar` for compact buttons (`COMPOSE_NON_WIDE_BUTTON_NAMES`) inside generic wrappers (`Row`, `Box`),
   * checking overflow against [appBarBounds] (which clipped wrappers already narrowed during traversal).
   *
   * Purpose: Avoids 1px rounding false positives on action `IconButton`s inside Material3 app-bar padded `Box`/`Row` slots while still
   * catching actions or other children that overflow their clipped slot or the app bar itself. Why needed beyond `BoundsAnalyzer`:
   * `PreviewComponentTree` exposes internal app-bar `Box`/`Row` subtrees that `AccessibilityNodeInfo` flattens in Live View UI Check.
   */
  private fun resolveComposeAppBarParentBounds(
    parent: ComponentTreeNode,
    child: ComponentTreeNode,
    parentBounds: ComponentBounds,
    appBarBounds: ComponentBounds?,
  ): ComponentBounds =
    if (
      appBarBounds != null &&
        parent.isGenericWrapper() &&
        !child.isViewNode() &&
        child.simpleComponentName() in COMPOSE_NON_WIDE_BUTTON_NAMES
    ) {
      appBarBounds
    } else {
      parentBounds
    }

  /** Returns true if this node clips its children via `Modifier.clip` / `graphicsLayer(clip = true)` or `Modifier.shadow(clip = true)`. */
  private fun ComponentTreeNode.isClipped(): Boolean =
    modifiers?.get("clip") == "true" || modifiers?.get("shadow")?.contains("clip=true") == true

  /** Creates a bounds issue finding for [node] with [rect]. */
  private fun createIssueData(node: ComponentTreeNode, context: CheckContext, rect: UiCheckBounds): UiCheckIssue {
    val escapedViewName = XmlUtils.toXmlTextValue(node.simpleComponentName())
    return buildIssueData(
      node = node,
      context = context,
      errorType = VisualLintErrorType.BOUNDS,
      message = "${node.nameWithId()} is partially hidden in layout",
      description =
        "$escapedViewName is partially hidden in layout because it is not contained within the bounds of its parent in a preview configuration.<br/>" +
          "Fix this issue by adjusting the size or position of $escapedViewName.",
      bounds = rect,
    )
  }

  /**
   * Component-Tree Extension (Directional Scroll Axis Detection): Reads the scrollable axis(es) of this node from `semantics["scrollAxis"]`
   * (`vertical`, `horizontal`, or `both`) so cross-axis overflow inside a 1D list is still caught, falling back to [ScrollAxis.BOTH] when
   * `modifiers["scroll"] == "true"` is set without an exported `scrollAxis`.
   */
  private fun ComponentTreeNode.scrollAxis(): ScrollAxis {
    val target = if (!isViewNode() && simpleComponentName() in COMPOSE_LAZY_CONTAINER_NAMES) layoutDelegate() else this
    return when (target.semantics?.get("scrollAxis")) {
      "vertical" -> ScrollAxis.VERTICAL
      "horizontal" -> ScrollAxis.HORIZONTAL
      "both" -> ScrollAxis.BOTH
      else -> if (target.modifiers?.get("scroll") == "true") ScrollAxis.BOTH else ScrollAxis.NONE
    }
  }
}
