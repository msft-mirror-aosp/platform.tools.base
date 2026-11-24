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
import com.android.tools.uicheck.checks.bounds
import com.android.tools.uicheck.checks.context
import com.android.tools.uicheck.checks.node
import com.android.tools.uicheck.checks.sourceLoc
import com.android.tools.uicheck.snapshot.UiCheckBounds
import com.android.tools.visuallint.VisualLintErrorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Sizes assume the default 420dpi test context: 48dp = 126px, 32dp = 84px.
class TouchTargetSizeCheckTest {

  /** Builds a clickable Compose node with the given [bounds], optional [touchBounds], and extra [semantics]. */
  private fun clickable(
    bounds: ComponentBounds,
    touchBounds: ComponentBounds? = null,
    semantics: Map<String, String> = emptyMap(),
  ) = node("Box", bounds, semantics = mapOf("actions" to "OnClick") + semantics, touchBounds = touchBounds)

  /** Verifies that a touch target smaller than 48x48dp away from the screen edge is reported. */
  @Test
  fun reportsTouchTargetSmallerThan48dp() {
    // 79px at 420dpi is 30dp.
    val issue = TouchTargetSizeCheck.check(context(clickable(bounds(100, 100, 179, 179)))).single()

    assertEquals(VisualLintErrorType.ATF, issue.errorType)
    assertEquals("Touch target size too small", issue.message)
    assertTrue(issue.description!!, issue.description!!.startsWith("This item's size is 30dp x 30dp."))
  }

  /** Verifies that the Compose touch area is checked instead of the visual bounds when the tree exports it. */
  @Test
  fun usesComposeTouchBounds() {
    // A 24dp icon button whose touch area is 48dp, like Material's minimumInteractiveComponentSize.
    val iconButton = clickable(bounds(100, 100, 163, 163), touchBounds = bounds(68, 68, 195, 195))
    val iconWithoutTouchArea = clickable(bounds(100, 300, 163, 363))
    // A touch area that only grows to 40dp is still too small.
    val iconWithSmallTouchArea = clickable(bounds(100, 500, 163, 563), touchBounds = bounds(79, 479, 184, 584))
    val column = node("Column", bounds(0, 0, 1080, 800), children = listOf(iconButton, iconWithoutTouchArea, iconWithSmallTouchArea))

    val issues = TouchTargetSizeCheck.check(context(column))

    assertEquals(listOf(300, 479), issues.map { it.viewBounds!!.top })
  }

  /** Verifies that a shrink-wrapped Compose root composable does not clip its own expanded 48dp `touchBounds`. */
  @Test
  fun preservesExpandedTouchBoundsOnShrinkWrappedComposeRoot() {
    val iconButton = clickable(bounds(100, 100, 163, 163), touchBounds = bounds(68, 68, 195, 195))

    assertTrue(TouchTargetSizeCheck.check(context(iconButton)).isEmpty())
  }

  /** Verifies that a target cut off by the screen edge passes when at least 32dp remains visible on that axis. */
  @Test
  fun allowsSmallerTargetsCutOffByScreenEdge() {
    // left < 0 is cut off by the left edge; 95px visible is 36dp (>= 32dp).
    assertTrue(TouchTargetSizeCheck.check(context(clickable(bounds(-10, 100, 95, 226)))).isEmpty())
  }

  /** Verifies that, like ATF, a target touching the screen edge only needs 32dp along that axis, and still fails below 32dp. */
  @Test
  fun relaxesMinimumForTargetsTouchingScreenEdge() {
    // 95px (36dp) wide at left = 0, 48dp tall.
    val touchingEdge = clickable(bounds(0, 100, 95, 226))
    // 79px (30dp) wide at left = 0.
    val tooSmallAtEdge = clickable(bounds(0, 300, 79, 426))
    // 95px (36dp) tall at top = 0, 48dp wide.
    val touchingTopEdge = clickable(bounds(300, 0, 426, 95))
    val column = node("Column", bounds(0, 0, 1080, 600), children = listOf(touchingEdge, tooSmallAtEdge, touchingTopEdge))

    assertEquals(listOf(300), TouchTargetSizeCheck.check(context(column)).map { it.viewBounds!!.top })
  }

  /** Verifies that horizontal edge clipping does not relax the 48dp requirement on the unclipped vertical axis. */
  @Test
  fun relaxesEdgeClippedMinimumOnlyAlongClippedAxis() {
    // Cut off horizontally (36dp visible >= 32dp), but 95px = 36dp tall (< 48dp) and not cut off vertically.
    val issue = TouchTargetSizeCheck.check(context(clickable(bounds(-10, 100, 95, 195)))).single()

    assertTrue(
      issue.description!!,
      issue.description!!.startsWith("This item's height is 36dp. Consider making the height of this touch target 48dp or larger."),
    )
  }

  /** Verifies that a View is a touch target when its accessibility node info is clickable, whatever its class. */
  @Test
  fun readsViewClickableFromSemantics() {
    val clickableCustomView = node("com.example.Dot", bounds(100, 100, 179, 179), semantics = mapOf("clickable" to "true"))
    val nonClickableButton =
      node("android.widget.Button", bounds(100, 200, 179, 279), semantics = mapOf("accessibilityClassName" to "android.widget.Button"))
    val frame = node("android.widget.FrameLayout", bounds(0, 0, 1080, 400), children = listOf(clickableCustomView, nonClickableButton))

    val issues = TouchTargetSizeCheck.check(context(frame))

    assertEquals(listOf(100), issues.map { it.viewBounds!!.top })
  }

  /** Verifies that a clickable `Text` is checked as a touch target, while plain text is skipped. */
  @Test
  fun reportsSmallClickableTextOnly() {
    val clickableText = clickable(bounds(100, 100, 179, 160), semantics = mapOf("text" to "Tap me"))
    val plainText = node("Text", bounds(100, 200, 179, 260), semantics = mapOf("text" to "Plain"))
    val column = node("Column", bounds(0, 0, 1080, 400), children = listOf(clickableText, plainText))

    assertEquals(1, TouchTargetSizeCheck.check(context(column)).size)
  }

  /** Verifies that Compose toggles without an `OnClick` action (such as `onCheckedChange = null`) are not touch targets. */
  @Test
  fun skipsComposeNodesWithoutClickAction() {
    val passiveCheckbox = node("Checkbox", bounds(100, 100, 153, 153), semantics = mapOf("role" to "Checkbox", "toggleableState" to "On"))

    assertTrue(TouchTargetSizeCheck.check(context(passiveCheckbox)).isEmpty())
  }

  /** Verifies that, like ATF, targets against the bottom or right edge of a scroll container are skipped, whatever their size. */
  @Test
  fun skipsTargetsAgainstScrollContainerEdge() {
    val lazyColumn =
      node(
        "LazyColumn",
        bounds(0, 0, 1080, 2000),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(clickable(bounds(100, 1960, 179, 2040)), clickable(bounds(100, 100, 179, 179))),
      )
    val lazyRow =
      node(
        "LazyRow",
        bounds(0, 0, 1000, 400),
        semantics = mapOf("scrollAxis" to "horizontal"),
        children = listOf(clickable(bounds(960, 100, 1040, 179))),
      )

    assertEquals(listOf(100), TouchTargetSizeCheck.check(context(lazyColumn)).map { it.viewBounds!!.top })
    assertTrue(TouchTargetSizeCheck.check(context(lazyRow)).isEmpty())
  }

  /** Verifies that a scroll container is clipped to its root window, so a target cut off by the window bottom is against its edge. */
  @Test
  fun clipsScrollContainerToRootWindow() {
    // The window ends at 2276 (above the navigation bar); the scrollable content and the target continue below it.
    val target = clickable(bounds(42, 2216, 248, 2321), touchBounds = bounds(42, 2206, 248, 2276))
    val list = node("Column", bounds(42, 252, 1037, 2552), semantics = mapOf("scrollAxis" to "vertical"), children = listOf(target))
    val window = node("Box", bounds(0, 210, 1080, 2276), children = listOf(list))

    assertTrue(TouchTargetSizeCheck.check(context(window)).isEmpty())
  }

  /** Verifies that small targets inside a clickable scroll container are checked. */
  @Test
  fun checksTargetsInsideClickableScrollContainer() {
    val list =
      node(
        "LazyColumn",
        bounds(0, 0, 1080, 1000),
        semantics = mapOf("scrollAxis" to "vertical", "actions" to "OnClick"),
        children = listOf(clickable(bounds(100, 100, 179, 179))),
      )

    assertEquals(listOf(100), TouchTargetSizeCheck.check(context(list)).map { it.viewBounds!!.top })
  }

  /**
   * Builds a selectable radio row like `Row(Modifier.selectable(role = RadioButton))` from a real exported tree: the exporter duplicates
   * the row as a child "echo" node with the same bounds and semantics, and the 24dp row has a 48dp touch area.
   */
  private fun radioRow(top: Int, right: Int, touchRight: Int, label: String): ComponentTreeNode {
    val semantics = mapOf("role" to "RadioButton", "actions" to "OnClick", "mergingSemantics" to "true")
    val touchBounds = bounds(0, top - 31, touchRight, top + 95)
    val text = node("Text", bounds(105, top, right, top + 63), semantics = mapOf("text" to label))
    val echo = node("Row", bounds(42, top, right, top + 63), semantics = semantics, touchBounds = touchBounds, children = listOf(text))
    return node(
      "Row",
      bounds(42, top, right, top + 63),
      sourceLoc("Radios.kt", 76, "com.example"),
      semantics = semantics,
      touchBounds = touchBounds,
      children = listOf(echo),
    )
  }

  /**
   * Verifies that, like the accessibility bounds ATF reads, a touch area is trimmed by the touch areas of later siblings: the "Small" row's
   * 48dp touch area loses its lower half to the "Medium" row and is reported as 24dp, while the last row keeps its full area.
   */
  @Test
  fun trimsTouchAreaCoveredByLaterSiblings() {
    val rows =
      node(
        "Column",
        bounds(0, 273, 308, 462),
        children = listOf(radioRow(273, 217, 259, "Small"), radioRow(336, 266, 308, "Medium"), radioRow(399, 217, 259, "Large")),
      )
    val window = node("Box", bounds(0, 0, 1080, 2340), children = listOf(rows))

    val issues = TouchTargetSizeCheck.check(context(window))

    // Reported once: the exporter's copy of the row is the same accessibility node.
    assertEquals(listOf(listOf(0, 242, 259, 305)), issues.map { with(it.viewBounds!!) { listOf(left, top, right, bottom) } })
    assertTrue(issues.first().description!!, issues.first().description!!.startsWith("This item's height is 24dp."))
  }

  /**
   * Verifies that a child is only treated as the exporter's copy of its parent when it matches on every property: a child that differs in
   * source location, bounds, touch area or semantics is its own accessibility node and is checked too.
   */
  @Test
  fun checksChildThatDiffersFromItsParent() {
    val parent = clickable(bounds(100, 100, 179, 179))
    val children =
      listOf(
        parent.copy(sourceLocation = sourceLoc("Screen.kt", 10)),
        parent.copy(bounds = bounds(100, 100, 178, 179)),
        parent.copy(touchBounds = bounds(100, 100, 179, 179)),
        parent.copy(semantics = parent.semantics!! + ("contentDescription" to "Close")),
      )

    for (child in children) {
      val window = node("Box", bounds(0, 0, 1080, 2340), children = listOf(parent.copy(children = listOf(child))))
      assertEquals("$child", 2, TouchTargetSizeCheck.check(context(window)).size)
    }
  }

  /**
   * Verifies that a covered semantics node skips its subtree (since accessibility services omit it), while a covered layout-only container
   * without semantics still checks its protruding clickable child.
   */
  @Test
  fun skipsTouchAreaFullyCoveredByLaterSibling() {
    // The covered semantics node's child sticks out of the cover, but Compose skips the whole subtree of a fully covered semantics node.
    val coveredSemantics = clickable(bounds(100, 100, 179, 179)).copy(children = listOf(clickable(bounds(400, 100, 479, 179))))
    // A layout-only container has no semantics node of its own, so covering it must not skip its protruding clickable child.
    val coveredLayout = node("Box", bounds(100, 100, 179, 179), children = listOf(clickable(bounds(400, 200, 479, 279))))
    val cover = node("Box", bounds(50, 50, 300, 300), semantics = mapOf("contentDescription" to "Cover"))
    val window = node("Box", bounds(0, 0, 1080, 2340), children = listOf(coveredSemantics, coveredLayout, cover))

    assertEquals(listOf(200), TouchTargetSizeCheck.check(context(window)).map { it.viewBounds!!.top })
  }

  /**
   * Verifies that Compose nodes without semantics and Views don't trim earlier touch areas, since they are not accessibility nodes here.
   */
  @Test
  fun onlyComposeSemanticsNodesTrimTouchAreas() {
    val target = clickable(bounds(100, 100, 226, 226))
    val layoutOnly = node("Box", bounds(100, 160, 226, 300))
    val view = node("android.view.View", bounds(100, 160, 226, 300), semantics = mapOf("clickable" to "false"))
    val window = node("Box", bounds(0, 0, 1080, 2340), children = listOf(target, layoutOnly, view))

    assertTrue(TouchTargetSizeCheck.check(context(window)).isEmpty())
  }

  /**
   * Verifies that invisible, hidden-from-accessibility, and `testTag`-only Compose nodes don't trim earlier touch areas, matching Compose's
   * `SemanticsNode.isImportantForAccessibility`.
   */
  @Test
  fun hiddenInvisibleAndTestTagNodesDoNotTrimTouchAreas() {
    val target = clickable(bounds(100, 100, 226, 226))
    val overlays =
      listOf(
        node("Box", bounds(100, 160, 226, 300), semantics = mapOf("importantForAccessibility" to "no", "contentDescription" to "Hidden")),
        node(
          "Box",
          bounds(100, 160, 226, 300),
          semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true"),
          children = listOf(node("Text", bounds(100, 160, 226, 300), semantics = mapOf("text" to "Inside hidden"))),
        ),
        node(
          "Box",
          bounds(100, 160, 226, 300),
          semantics = mapOf("contentDescription" to "Transparent"),
          modifiers = mapOf("alpha" to "0.0"),
        ),
        node("Box", bounds(100, 160, 226, 300), semantics = mapOf("testTag" to "scrim")),
      )

    for (overlay in overlays) {
      val window = node("Box", bounds(0, 0, 1080, 2340), children = listOf(target, overlay))
      assertTrue("$overlay", TouchTargetSizeCheck.check(context(window)).isEmpty())
    }
  }

  /**
   * Verifies that Compose descendants outside a scrollable container's viewport (both partially overflowing and fully scrolled off with
   * expanded `touchBounds`) do not trim earlier siblings outside or inside the viewport.
   */
  @Test
  fun scrollViewportClipsAreaClaimedByDescendants() {
    // Partially covered (not fully hidden) if the overflowing / scrolled-off items are not clipped to the scroll viewport.
    val belowList = clickable(bounds(100, 1020, 226, 1146))
    val insideViewport = clickable(bounds(400, 860, 526, 986))
    val overflowingItem = node("Text", bounds(100, 950, 226, 1080), semantics = mapOf("text" to "Overflow"))
    val scrolledOffItem =
      node("Text", bounds(400, 1050, 526, 1150), semantics = mapOf("text" to "Off"), touchBounds = bounds(400, 920, 526, 1150))
    val list =
      node(
        "Column",
        bounds(0, 0, 1080, 1000),
        modifiers = mapOf("scroll" to "true"),
        children = listOf(overflowingItem, scrolledOffItem),
      )
    val window = node("Box", bounds(0, 0, 1080, 2340), children = listOf(belowList, insideViewport, list))

    assertTrue(TouchTargetSizeCheck.check(context(window)).isEmpty())
  }

  /**
   * Verifies that a partially visible scroll descendant whose expanded `touchBounds` overhang the scroll viewport does not claim area
   * outside the viewport, and is skipped if its in-viewport portion is fully covered by an overlay.
   */
  @Test
  fun overhangingTouchBoundsDoNotClaimOutsideScrollViewport() {
    val belowList = clickable(bounds(100, 1020, 226, 1146))
    val overhangingButton = clickable(bounds(100, 970, 163, 1033), touchBounds = bounds(100, 938, 226, 1065))
    // In-viewport portion (938..1000) is covered by stickyOverlay; only the 1000..1065 (25dp) overhang sticks out.
    val coveredOverhangButton = clickable(bounds(400, 970, 463, 1033), touchBounds = bounds(400, 938, 526, 1065))
    val stickyOverlay = node("Box", bounds(400, 900, 526, 1000), semantics = mapOf("contentDescription" to "Sticky"))
    val list =
      node(
        "Column",
        bounds(0, 0, 1080, 1000),
        modifiers = mapOf("scroll" to "true"),
        children = listOf(overhangingButton, coveredOverhangButton),
      )
    val window = node("Box", bounds(0, 0, 1080, 2340), children = listOf(belowList, list, stickyOverlay))

    assertTrue(TouchTargetSizeCheck.check(context(window)).isEmpty())
  }

  /**
   * Verifies that an overhanging scroll descendant's expanded `touchBounds` is still trimmed against later siblings outside the scroll
   * viewport (`viewportTouch != clippedTouch`), reporting an issue with the trimmed bounds when reduced below 48dp.
   */
  @Test
  fun trimsOverhangingTouchBoundsByLaterSiblingOutsideScrollViewport() {
    val overhangingButton = clickable(bounds(100, 960, 226, 990), touchBounds = bounds(100, 940, 226, 1066))
    val outsideBanner = node("Box", bounds(100, 1000, 226, 1066), semantics = mapOf("contentDescription" to "Banner"))
    val list =
      node(
        "Column",
        bounds(0, 0, 1080, 1000),
        modifiers = mapOf("scroll" to "true"),
        children = listOf(overhangingButton),
      )
    val window = node("Box", bounds(0, 0, 1080, 2340), children = listOf(list, outsideBanner))

    val issue = TouchTargetSizeCheck.check(context(window)).single()

    assertEquals(UiCheckBounds(100, 940, 226, 1000), issue.viewBounds)
  }

  /** Verifies that targets clipped by a non-forward-scrollable container (`scroll` modifier without `scrollAxis`) are measured clipped. */
  @Test
  fun clipsTargetInsideNonForwardScrollableContainer() {
    val composeTarget = clickable(bounds(100, 950, 226, 1076))
    val viewTarget = node("android.view.View", bounds(400, 950, 526, 1076), semantics = mapOf("clickable" to "true"))
    val list = node("Column", bounds(0, 0, 1080, 1000), modifiers = mapOf("scroll" to "true"), children = listOf(composeTarget, viewTarget))
    val window = node("Box", bounds(0, 0, 1080, 2340), children = listOf(list))

    val issues = TouchTargetSizeCheck.check(context(window))

    assertEquals(listOf(100, 400), issues.map { it.viewBounds!!.left })
    assertEquals(listOf(1000, 1000), issues.map { it.viewBounds!!.bottom })
  }

  /**
   * Verifies that exported Compose `touchBounds` (already clipped to the Compose root window) are not re-clipped to a padded scroll
   * container's bounds, matching Compose's `SemanticsNode.getTouchBoundsInRoot`.
   */
  @Test
  fun preservesExpandedTouchBoundsAcrossPaddedScrollContainer() {
    // Models a small button inside a 16dp-padded Column(verticalScroll) whose 48dp touchBounds expand into the padding.
    val button = clickable(bounds(42, 2246, 74, 2278), touchBounds = bounds(0, 2199, 121, 2325))
    val column = node("Column", bounds(42, 42, 1038, 2298), modifiers = mapOf("scroll" to "true"), children = listOf(button))
    val window = node("Box", bounds(0, 0, 1080, 2340), children = listOf(column))

    assertTrue(TouchTargetSizeCheck.check(context(window)).isEmpty())
  }

  /** Verifies that multiple top-level Compose roots share one unclaimed region, so a later root trims an overlapping earlier root. */
  @Test
  fun trimsTouchAreaAcrossMultipleComposeRoots() {
    val earlierRoot = clickable(bounds(100, 100, 226, 226))
    val laterRoot = node("Box", bounds(100, 160, 226, 300), semantics = mapOf("contentDescription" to "Overlay"))

    val issue = TouchTargetSizeCheck.check(context(earlierRoot, laterRoot)).single()

    assertEquals(160, issue.viewBounds!!.bottom)
  }

  /**
   * Verifies that Compose's `Modifier.zIndex` draw order is respected when trimming overlapping touch areas, including Material wrappers
   * (`Button` -> `Surface` -> `Box`) whose `zIndex` sits on the inner delegate, while breaking equal-`zIndex` ties last-to-first and not
   * inheriting `zIndex` from an inner child of a distinct container.
   */
  @Test
  fun respectsZIndexWhenTrimmingComposeTouchAreas() {
    val frontButton =
      node(
        "Button",
        bounds(100, 100, 226, 226),
        children =
          listOf(
            node(
              "Surface",
              bounds(100, 100, 226, 226),
              children = listOf(clickable(bounds(100, 100, 226, 226)).copy(modifiers = mapOf("zIndex" to "1.0"))),
            )
          ),
      )
    val back = clickable(bounds(100, 160, 226, 286))
    val earlierTied = clickable(bounds(400, 100, 526, 226))
    val laterTied = clickable(bounds(400, 160, 526, 286))
    // Inner child's zIndex must not leak to an outer wrapper with its own modifiers, semantics, larger bounds, or multiple children.
    val modifierContainer =
      node(
        "Surface",
        bounds(700, 100, 826, 226),
        modifiers = mapOf("clip" to "true"),
        children = listOf(clickable(bounds(700, 100, 826, 226)).copy(modifiers = mapOf("zIndex" to "2.0"))),
      )
    val modifierCover = clickable(bounds(700, 160, 826, 286))
    val semanticsContainer =
      node(
        "Surface",
        bounds(700, 400, 826, 526),
        semantics = mapOf("testTag" to "outer"),
        children = listOf(clickable(bounds(700, 400, 826, 526)).copy(modifiers = mapOf("zIndex" to "2.0"))),
      )
    val semanticsCover = clickable(bounds(700, 460, 826, 586))
    val largerContainer =
      node(
        "Surface",
        bounds(700, 700, 830, 826),
        children = listOf(clickable(bounds(700, 700, 826, 826)).copy(modifiers = mapOf("zIndex" to "2.0"))),
      )
    val largerCover = clickable(bounds(700, 760, 826, 886))
    val multiChildContainer =
      node(
        "Surface",
        bounds(700, 1000, 826, 1126),
        children =
          listOf(
            clickable(bounds(700, 1000, 826, 1126)).copy(modifiers = mapOf("zIndex" to "2.0")),
            node("Box", bounds(700, 1000, 720, 1020)),
          ),
      )
    val multiChildCover = clickable(bounds(700, 1060, 826, 1186))
    // Pure layout containers (Box/Row/Column) bound Modifier.zIndex in Compose, even with a single same-bounds child.
    val plainBoxContainer =
      node(
        "Box",
        bounds(700, 1300, 826, 1426),
        children = listOf(clickable(bounds(700, 1300, 826, 1426)).copy(modifiers = mapOf("zIndex" to "2.0"))),
      )
    val plainBoxCover = clickable(bounds(700, 1360, 826, 1486))
    val negativeGroup =
      node(
        "Box",
        bounds(400, 400, 526, 586),
        children =
          listOf(clickable(bounds(400, 400, 526, 526)), clickable(bounds(400, 460, 526, 586)).copy(modifiers = mapOf("zIndex" to "-1.0"))),
      )
    val window =
      node(
        "Box",
        bounds(0, 0, 1080, 2340),
        children =
          listOf(
            frontButton,
            back,
            earlierTied,
            laterTied,
            modifierContainer,
            modifierCover,
            semanticsContainer,
            semanticsCover,
            largerContainer,
            largerCover,
            multiChildContainer,
            multiChildCover,
            plainBoxContainer,
            plainBoxCover,
            negativeGroup,
          ),
      )

    val issues = TouchTargetSizeCheck.check(context(window))

    assertEquals(
      listOf(226 to 286, 100 to 160, 100 to 160, 400 to 460, 700 to 760, 1000 to 1060, 1300 to 1360, 526 to 586),
      issues.map { it.viewBounds!!.top to it.viewBounds!!.bottom },
    )
  }

  /**
   * Verifies that forward-scrollable Compose containers narrow their scroll viewport by their uncovered area, so items partially covered by
   * a full-width sticky footer or full-height right-edge overlay are treated as against the scrollable edge and skipped, while a
   * partial-width corner overlay (FAB) does not exempt a trimmed target.
   */
  @Test
  fun exemptsComposeTargetsClippedByStickyOverlayOverScrollContainer() {
    val footerTrimmedItem = clickable(bounds(100, 840, 226, 966))
    val smallNonEdgeItem = clickable(bounds(100, 200, 150, 250))
    val verticalList =
      node(
        "LazyColumn",
        bounds(0, 0, 1080, 1000),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(smallNonEdgeItem, footerTrimmedItem),
      )
    val stickyFooter = node("Surface", bounds(0, 900, 1080, 1000), semantics = mapOf("contentDescription" to "Sticky Footer"))

    val rightTrimmedItem = clickable(bounds(840, 1150, 966, 1276))
    val horizontalList =
      node(
        "LazyRow",
        bounds(0, 1100, 1000, 1400),
        semantics = mapOf("scrollAxis" to "horizontal"),
        children = listOf(rightTrimmedItem),
      )
    val rightOverlay = node("Surface", bounds(900, 1100, 1000, 1400), semantics = mapOf("contentDescription" to "Right Overlay"))

    val fabTrimmedItem = clickable(bounds(820, 1840, 946, 1966))
    val fabList =
      node(
        "LazyColumn",
        bounds(0, 1500, 1000, 2000),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(fabTrimmedItem),
      )
    val cornerFab = node("Surface", bounds(800, 1900, 1000, 2000), semantics = mapOf("contentDescription" to "FAB"))

    val window =
      node(
        "Box",
        bounds(0, 0, 1080, 2340),
        children = listOf(verticalList, stickyFooter, horizontalList, rightOverlay, fabList, cornerFab),
      )

    val issues = TouchTargetSizeCheck.check(context(window))

    assertEquals(listOf(200 to 250, 1840 to 1900), issues.map { it.viewBounds!!.top to it.viewBounds!!.bottom })
  }

  /**
   * Verifies that a forward-scrollable Compose container's viewport is clipped above a covering bottom bar, so an item partially behind the
   * bar is treated as against the scrollable edge and skipped.
   */
  @Test
  fun skipsScrollItemTrimmedByBottomBar() {
    val item = clickable(bounds(100, 2040, 226, 2166))
    val list = node("LazyColumn", bounds(0, 0, 1080, 2340), semantics = mapOf("scrollAxis" to "vertical"), children = listOf(item))
    val navBar = node("NavigationBar", bounds(0, 2100, 1080, 2340), semantics = mapOf("contentDescription" to "Nav"))
    val window = node("Box", bounds(0, 0, 1080, 2340), children = listOf(list, navBar))

    assertTrue(TouchTargetSizeCheck.check(context(window)).isEmpty())
  }

  /** Verifies that, like ATF, a small clickable inside a larger clickable is still reported. */
  @Test
  fun reportsNestedClickables() {
    val outer = clickable(bounds(100, 100, 400, 230)).copy(children = listOf(clickable(bounds(110, 110, 160, 160))))

    assertEquals(listOf(110), TouchTargetSizeCheck.check(context(outer)).map { it.viewBounds!!.top })
  }

  /**
   * Verifies that Compose nodes hidden from accessibility are skipped, while hidden Views are checked, since Studio builds ATF's View
   * hierarchy from the View tree.
   */
  @Test
  fun skipsOnlyComposeNodesHiddenFromAccessibility() {
    val hiddenCompose = clickable(bounds(100, 100, 179, 179), semantics = mapOf("importantForAccessibility" to "no"))
    val hiddenMergingCompose =
      clickable(bounds(300, 100, 600, 179), semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true"))
        .copy(children = listOf(clickable(bounds(310, 110, 389, 169))))
    val hidingView =
      node(
        "android.widget.FrameLayout",
        bounds(100, 200, 400, 300),
        semantics = mapOf("importantForAccessibility" to "noHideDescendants"),
        children = listOf(node("android.view.View", bounds(110, 210, 189, 289), semantics = mapOf("clickable" to "true"))),
      )
    val notImportantView =
      node(
        "android.widget.FrameLayout",
        bounds(100, 400, 400, 500),
        semantics = mapOf("clickable" to "true", "importantForAccessibility" to "no"),
        children = listOf(node("android.view.View", bounds(110, 410, 189, 489), semantics = mapOf("clickable" to "true"))),
      )
    val column =
      node("Column", bounds(0, 0, 1080, 600), children = listOf(hiddenCompose, hiddenMergingCompose, hidingView, notImportantView))

    assertEquals(listOf(210, 400, 410), TouchTargetSizeCheck.check(context(column)).map { it.viewBounds!!.top })
  }

  /** Verifies that targets outside a scroll container's viewport are skipped, even when they are still on screen. */
  @Test
  fun skipsTargetsOutsideScrollViewport() {
    // No scrollAxis, so the scroll-edge skip doesn't apply and only the viewport clip hides the target.
    val list =
      node(
        "Column",
        bounds(0, 0, 1080, 1000),
        modifiers = mapOf("scroll" to "true"),
        children = listOf(clickable(bounds(100, 1100, 179, 1179))),
      )

    val window = node("Box", bounds(0, 0, 1080, 2340), children = listOf(list))

    assertTrue(TouchTargetSizeCheck.check(context(window)).isEmpty())
  }

  /** Verifies that a scroll modifier whose content fits (no `scrollAxis`) cannot scroll forward, so targets at its edge are checked. */
  @Test
  fun checksTargetsAtEdgeOfContainerThatCannotScroll() {
    val column =
      node(
        "Column",
        bounds(0, 0, 1080, 1000),
        modifiers = mapOf("scroll" to "true"),
        children = listOf(clickable(bounds(100, 921, 179, 1000))),
      )

    assertEquals(listOf(921), TouchTargetSizeCheck.check(context(column)).map { it.viewBounds!!.top })
  }

  /** Verifies that a touch area is measured inside the app window, like accessibility bounds, not under the navigation bar. */
  @Test
  fun clipsTouchAreaToAppWindow() {
    // The window ends at 2276, above the navigation bar; the View continues to the screen bottom (2340).
    val view = node("android.view.View", bounds(100, 2200, 226, 2340), semantics = mapOf("clickable" to "true"))
    val window = node("android.widget.FrameLayout", bounds(0, 0, 1080, 2276), children = listOf(view))

    val issue = TouchTargetSizeCheck.check(context(window)).single()

    assertEquals(2276, issue.viewBounds!!.bottom)
  }

  /** Verifies that, like ATF, disabled controls are checked too. */
  @Test
  fun reportsDisabledControls() {
    val disabledCompose = clickable(bounds(100, 100, 179, 179), semantics = mapOf("disabled" to "true"))
    val disabledView =
      node("android.widget.Button", bounds(100, 200, 179, 279), semantics = mapOf("clickable" to "true", "enabled" to "false"))
    val column = node("Column", bounds(0, 0, 1080, 400), children = listOf(disabledCompose, disabledView))

    assertEquals(2, TouchTargetSizeCheck.check(context(column)).size)
  }

  /** Verifies that clickables that are off screen or not visible are skipped. */
  @Test
  fun skipsOffScreenAndInvisibleClickables() {
    val offScreen = clickable(bounds(100, 3000, 179, 3079))
    val transparent =
      node("Box", bounds(100, 100, 179, 179), semantics = mapOf("actions" to "OnClick"), modifiers = mapOf("alpha" to "0.0"))
    val gone = node("android.view.View", bounds(100, 200, 179, 279), semantics = mapOf("clickable" to "true", "visibility" to "GONE"))
    val column = node("Column", bounds(0, 0, 1080, 2340), children = listOf(offScreen, transparent, gone))

    assertTrue(TouchTargetSizeCheck.check(context(column)).isEmpty())
  }

  /** Verifies the 32dp edge minimum on the right and bottom screen edges, and that the message names the axis and its required size. */
  @Test
  fun relaxesMinimumOnRightAndBottomEdges() {
    // 95px (36dp) wide at the right edge, 95px (36dp) tall at the bottom edge.
    val rightEdge = clickable(bounds(985, 100, 1080, 226))
    val bottomEdge = clickable(bounds(100, 2245, 226, 2340))
    // 79px (30dp) wide at the right edge.
    val tooNarrowAtRightEdge = clickable(bounds(1001, 400, 1080, 526))
    val column = node("Column", bounds(0, 0, 1080, 2340), children = listOf(rightEdge, bottomEdge, tooNarrowAtRightEdge))

    val issue = TouchTargetSizeCheck.check(context(column)).single()

    assertEquals(400, issue.viewBounds!!.top)
    assertTrue(
      issue.description!!,
      issue.description!!.startsWith("This item's width is 30dp. Consider making the width of this touch target 32dp or larger."),
    )
  }
}
