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
 * Finds text and buttons under the 24dp status bar or 24dp gesture navigation bar, mirroring Android Studio's `SystemUiAnalyzer`. Only
 * evaluated when the preview is rendered with system UI (`showSystemUi = true`).
 *
 * Unlike `SystemUiAnalyzer`, which inspects live LayoutLib `systemRootViews` (`StatusBar`, `NavigationBar`, and `DisplayCutout`),
 * `PreviewComponentTree` omits system bar views, so this check approximates system bars with fixed top and bottom 24dp insets (omitting
 * `DisplayCutout` and side-docked landscape 3-button navigation bars) and clips nodes to enclosing scrollable viewports.
 */
object SystemUiCheck : ComponentTreeCheck {
  private const val STATUS_BAR_HEIGHT_DP = 24
  private const val NAVIGATION_BAR_HEIGHT_DP = 24
  private const val EDGE_TO_EDGE_URL = "https://developer.android.com/design/ui/mobile/guides/layout-and-content/edge-to-edge"

  /** Compose component names whose `Role.Button` maps to `android.widget.Button` in `SemanticsUtils_androidKt.toLegacyClassName`. */
  private val COMPOSE_ROLE_BUTTON_NAMES =
    COMPOSE_BUTTON_NAMES +
      (ICON_BUTTON_COMPONENT_NAMES - "IconToggleButton") +
      setOf(
        "FloatingActionButton",
        "SmallFloatingActionButton",
        "LargeFloatingActionButton",
        "AssistChip",
        "ElevatedAssistChip",
        "SuggestionChip",
        "ElevatedSuggestionChip",
        "Chip",
      )

  /** Checks for text and button components covered by the status bar or navigation bar insets. */
  override fun check(context: CheckContext): List<UiCheckIssue> {
    if (!context.showSystemUi) return emptyList()
    val screenWidthPx = context.screenWidthPx
    val screenHeightPx = context.screenHeightPx
    val dpi = context.densityDpi.coerceAtLeast(1)
    // Match LayoutLib's `Layout$Builder.getDimension` float-to-int truncation for system bar heights.
    val statusBarHeightPx = STATUS_BAR_HEIGHT_DP * dpi / MDPI_DENSITY_DPI
    val navBarHeightPx = NAVIGATION_BAR_HEIGHT_DP * dpi / MDPI_DENSITY_DPI
    // Skip degenerate short previews where status and navigation bars leave less than one bar height of content space.
    if (screenHeightPx < statusBarHeightPx + navBarHeightPx * 2) return emptyList()
    if (context.isInsetBySystemDecorationsExtension(statusBarHeightPx, navBarHeightPx)) {
      return emptyList()
    }

    val systemUiRegions =
      listOf(
        UiCheckBounds(0, 0, screenWidthPx, statusBarHeightPx),
        UiCheckBounds(0, screenHeightPx - navBarHeightPx, screenWidthPx, screenHeightPx),
      )

    val screenClip = ComponentBounds(0, 0, screenWidthPx, screenHeightPx)
    val bottomBars = context.findBottomBars()
    val issues = mutableListOf<UiCheckIssue>()
    val reportedBounds = mutableSetOf<UiCheckBounds>()

    context.roots.forEach {
      visitNode(it, screenClip, bottomBars, context, systemUiRegions, inComposeTextField = false, reportedBounds, issues)
    }
    return issues
  }

  /**
   * Walks visible nodes in pre-order within [clip], reporting system UI overlaps while tracking [inComposeTextField] so inner `Text` labels
   * inside Compose text fields are skipped without skipping leading or trailing `Role.Button` controls.
   */
  private fun visitNode(
    node: ComponentTreeNode,
    clip: ComponentBounds,
    bottomBars: List<ComponentBounds>,
    context: CheckContext,
    systemUiRegions: List<UiCheckBounds>,
    inComposeTextField: Boolean,
    reportedBounds: MutableSet<UiCheckBounds>,
    issues: MutableList<UiCheckIssue>,
  ) {
    if (!node.isVisible() || !node.bounds.intersects(clip)) return
    val isComposeButton = node.isComposeRoleButton()
    if (node.isSystemUiTarget(inComposeTextField, isComposeButton)) {
      val clippedRect = node.bounds.intersection(clip).toRectData()
      if (systemUiRegions.any { clippedRect.intersects(it) } && reportedBounds.add(clippedRect)) {
        issues.add(createIssueData(node, context, clippedRect))
      }
    }
    if (isComposeButton) return
    val childClip = node.childViewportClip(clip, bottomBars, context.screenHeightPx)
    val childInComposeTextField = inComposeTextField || (!node.isViewNode() && node.isTextFieldComponent())
    node.children?.forEach {
      visitNode(it, childClip, bottomBars, context, systemUiRegions, childInComposeTextField, reportedBounds, issues)
    }
  }

  /**
   * Returns true if this node is subject to system UI inset overlap checks in either XML (`View`) or Compose.
   *
   * Note: In `SystemUiAnalyzer`, `VisualLintAnalyzer.checkIsClass` checks `TextView.isInstance(viewObject)` on Views (matching `EditText`
   * and `CompoundButton` subclasses) but checks exact `className` equality (`"android.widget.TextView"` or `"android.widget.Button"`) on
   * Compose `AccessibilityNodeInfo`s, which matches `Text` and `Role.Button` controls while omitting `TextField`, `Tab`, `Checkbox`,
   * `RadioButton`, and `Switch`.
   *
   * @param inComposeTextField true when this node sits inside a Compose text field subtree, where inner `Text` labels are skipped while
   *   `Role.Button` children (such as leading or trailing `IconButton`s) are still checked.
   * @param isComposeButton precomputed [isComposeRoleButton] result to avoid re-walking descendants on non-merging `Role.Button` nodes.
   */
  private fun ComponentTreeNode.isSystemUiTarget(
    inComposeTextField: Boolean = false,
    isComposeButton: Boolean = isComposeRoleButton(),
  ): Boolean = if (isViewNode()) isViewTextOrButton() else isComposeButton || (!inComposeTextField && isTextComponent())

  /**
   * Returns true if this Composable node maps to `android.widget.Button` via `Role.Button` (a known button component, a merging
   * `Role.Button` container such as `Modifier.clickable(role = Role.Button)`, or a leaf `Role.Button` node with no semantic descendants).
   */
  private fun ComponentTreeNode.isComposeRoleButton(): Boolean {
    if (isViewNode()) return false
    if (simpleComponentName() in COMPOSE_ROLE_BUTTON_NAMES) return true
    return semantics?.get("role") == "Button" && (semantics?.get("mergingSemantics") == "true" || !hasSemanticDescendant())
  }

  /** Returns true if any descendant carries exported semantics metadata. */
  private fun ComponentTreeNode.hasSemanticDescendant(): Boolean =
    children?.any { !it.semantics.isNullOrEmpty() || it.hasSemanticDescendant() } == true

  /**
   * Component-Tree Extension (`DecorView` Content-Frame Inset Detection): Returns true when LayoutLib's `DecorView` has already inset and
   * clipped every visible root (`ComposeViewAdapter` or `fitsSystemWindows` container) between the status/action bar and navigation bar
   * (`root.bounds.top >= statusBarHeightPx && root.bounds.bottom <= screenHeightPx - navBarHeightPx`), with no non-scrolled visible
   * descendant intersecting the top status bar band.
   *
   * Purpose: Prevents false-positive system UI findings on non-edge-to-edge `showSystemUi = true` previews where `DecorView` places and
   * clips the app canvas strictly between the status/action bar and navigation bar (even when unscrollable Compose children extend past the
   * bottom of `ComposeViewAdapter`). Why needed beyond `SystemUiAnalyzer`: `PreviewComponentTree` omits LayoutLib's `systemRootViews`
   * (`StatusBar`/`NavigationBar`) and explicit `DecorView` inset bounds; an edge-to-edge padded root whose children overflow only at the
   * bottom remains indistinguishable without explicit `DecorView` metadata.
   */
  private fun CheckContext.isInsetBySystemDecorationsExtension(statusBarHeightPx: Int, navBarHeightPx: Int): Boolean {
    val visibleRoots = roots.filter { it.isVisible() }
    val topBand = ComponentBounds(0, 0, screenWidthPx, statusBarHeightPx)
    return visibleRoots.all { root ->
      !root.isSystemUiTarget() &&
        root.bounds.top >= statusBarHeightPx &&
        root.bounds.bottom <= screenHeightPx - navBarHeightPx &&
        (root.isScrollableContainer() || !root.hasVisibleDescendantIntersecting(topBand))
    }
  }

  /** Returns true if any non-scroll-clipped visible descendant of this node intersects [band]. */
  private fun ComponentTreeNode.hasVisibleDescendantIntersecting(band: ComponentBounds): Boolean =
    children?.any {
      it.isVisible() && (it.bounds.intersects(band) || (!it.isScrollableContainer() && it.hasVisibleDescendantIntersecting(band)))
    } == true

  /** Creates a system UI issue finding for [node] using its viewport-clipped [bounds]. */
  private fun createIssueData(
    node: ComponentTreeNode,
    context: CheckContext,
    bounds: UiCheckBounds,
  ): UiCheckIssue {
    val viewName = node.nameWithId()
    val viewHtml = XmlUtils.toXmlTextValue(viewName)
    return buildIssueData(
      node = node,
      context = context,
      errorType = VisualLintErrorType.SYSTEM_UI,
      message = "$viewName is covered by System UI",
      description =
        "Content of $viewHtml is partially covered by System UI in a preview configuration.<br/>" +
          "This may affect interactivity and readability. See " +
          """<a href="$EDGE_TO_EDGE_URL">edge-to-edge design</a> recommendations.""",
      bounds = bounds,
    )
  }
}
