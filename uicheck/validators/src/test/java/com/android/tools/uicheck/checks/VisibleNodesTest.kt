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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisibleNodesTest {

  /** Verifies visibility filtering across zero-area bounds, visibility flags, and zero alpha modifiers. */
  @Test
  fun filtersInvisibleAndZeroSizedNodes() {
    val visible = node("Box", bounds(0, 0, 100, 100))
    val zeroWidth = node("Box", bounds(10, 10, 10, 100))
    val gone = node("Box", bounds(0, 0, 100, 100), semantics = mapOf("visibility" to "GONE"))
    val zeroAlpha = node("Box", bounds(0, 0, 100, 100), modifiers = mapOf("alpha" to "0.0"))

    assertTrue(visible.isVisible())
    assertFalse(zeroWidth.isVisible())
    assertFalse(gone.isVisible())
    assertFalse(zeroAlpha.isVisible())
  }

  /** Verifies that [visibleNodes] clips scrolled-off items and content occluded beneath a sibling bottom navigation bar. */
  @Test
  fun clipsScrollableChildrenAgainstViewportAndSiblingBottomBar() {
    val visibleItem = node("Text", bounds(0, 100, 400, 200), semantics = mapOf("text" to "Item 1"))
    val behindBottomBarItem = node("Text", bounds(0, 920, 400, 980), semantics = mapOf("text" to "Behind Nav"))
    val scrolledOffItem = node("Text", bounds(0, 1200, 400, 1300), semantics = mapOf("text" to "Offscreen"))
    val lazyColumn =
      node(
        "LazyColumn",
        bounds(0, 0, 400, 1000),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(visibleItem, behindBottomBarItem, scrolledOffItem),
      )
    val navBar = node("NavigationBar", bounds(0, 900, 400, 1000))
    val root = node("Box", bounds(0, 0, 400, 1000), children = listOf(lazyColumn, navBar))

    val visited =
      context(root, screenWidthPx = 400, screenHeightPx = 1000).visibleNodes().map { it.semantics?.get("text") ?: it.name }.toList()

    assertEquals(listOf("Box", "LazyColumn", "Item 1", "NavigationBar"), visited)
  }

  /** Verifies that a bottom bar nested inside a scrollable pager or list is never clipped out by its own top coordinate. */
  @Test
  fun preservesBottomBarNestedInsideHorizontalPager() {
    val visibleItem = node("Text", bounds(0, 100, 400, 200), semantics = mapOf("text" to "Item 1"))
    val behindBottomBarItem = node("Text", bounds(0, 920, 400, 980), semantics = mapOf("text" to "Behind Nav"))
    val lazyColumn =
      node(
        "LazyColumn",
        bounds(0, 0, 400, 1000),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(visibleItem, behindBottomBarItem),
      )
    val navBar = node("NavigationBar", bounds(0, 900, 400, 1000))
    val scaffold = node("Scaffold", bounds(0, 0, 400, 1000), children = listOf(lazyColumn, navBar))
    val pager =
      node("HorizontalPager", bounds(0, 0, 400, 1000), semantics = mapOf("scrollAxis" to "horizontal"), children = listOf(scaffold))

    val visited =
      context(pager, screenWidthPx = 400, screenHeightPx = 1000).visibleNodes().map { it.semantics?.get("text") ?: it.name }.toList()

    assertEquals(listOf("HorizontalPager", "Scaffold", "LazyColumn", "Item 1", "NavigationBar"), visited)
  }

  /**
   * Verifies that a top-half demo `BottomAppBar` inside a list does not disable clipping against an external bottom-half `NavigationBar`.
   */
  @Test
  fun topHalfBottomBarInsideListDoesNotDisableExternalBottomBarClipping() {
    val topHalfDemoBar = node("BottomAppBar", bounds(0, 100, 400, 180))
    val behindBottomBarItem = node("Text", bounds(0, 920, 400, 980), semantics = mapOf("text" to "Behind Nav"))
    val list =
      node(
        "LazyColumn",
        bounds(0, 0, 400, 1000),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(topHalfDemoBar, behindBottomBarItem),
      )
    val navBar = node("NavigationBar", bounds(0, 900, 400, 1000))
    val root = node("Box", bounds(0, 0, 400, 1000), children = listOf(list, navBar))

    val visited =
      context(root, screenWidthPx = 400, screenHeightPx = 1000).visibleNodes().map { it.semantics?.get("text") ?: it.name }.toList()

    assertEquals(listOf("Box", "LazyColumn", "BottomAppBar", "NavigationBar"), visited)
  }

  /** Verifies that [visibleNodes] skips nodes matching `skipSubtree` along with their entire descendant subtrees. */
  @Test
  fun skipsSubtreesMatchingPredicate() {
    val skippedChild = node("Text", bounds(0, 10, 200, 50), semantics = mapOf("text" to "Skipped"))
    val skippedGroup = node("TopAppBar", bounds(0, 0, 400, 60), children = listOf(skippedChild))
    val keptText = node("Text", bounds(0, 100, 200, 140), semantics = mapOf("text" to "Kept"))
    val root = node("Box", bounds(0, 0, 400, 1000), children = listOf(skippedGroup, keptText))

    val visited =
      context(root, screenWidthPx = 400, screenHeightPx = 1000)
        .visibleNodes(skipSubtree = { it.name == "TopAppBar" })
        .map { it.semantics?.get("text") ?: it.name }
        .toList()

    assertEquals(listOf("Box", "Kept"), visited)
  }

  /**
   * Verifies that a bottom bar scrolled outside a scrollable container or placed in a non-overlapping side-by-side pane does not clamp a
   * visible scrollable container's viewport.
   */
  @Test
  fun ignoresOffScreenPagerPageBottomBarWhenClippingVisibleScrollContainer() {
    val visibleBottomItem = node("Text", bounds(0, 920, 400, 980), semantics = mapOf("text" to "VisibleBottom"))
    val visibleList =
      node("LazyColumn", bounds(0, 0, 400, 1000), semantics = mapOf("scrollAxis" to "vertical"), children = listOf(visibleBottomItem))
    val scrolledOutNavBar = node("NavigationBar", bounds(0, 900, 400, 1000))
    val boundedScrollBox =
      node(
        "Column",
        bounds(0, 0, 400, 850),
        modifiers = mapOf("scroll" to "true"),
        children = listOf(scrolledOutNavBar),
      )
    val rightPaneNavBar = node("NavigationBar", bounds(400, 900, 800, 1000))
    val root = node("Row", bounds(0, 0, 800, 1000), children = listOf(visibleList, boundedScrollBox, rightPaneNavBar))

    val visited =
      context(root, screenWidthPx = 800, screenHeightPx = 1000).visibleNodes().map { it.semantics?.get("text") ?: it.name }.toList()

    assertEquals(listOf("Row", "LazyColumn", "VisibleBottom", "Column", "NavigationBar"), visited)
  }

  /** Verifies that [forEachVisibleNodeWithClip] passes the scroll viewport clip to children and stops below `stopAt` nodes. */
  @Test
  fun forEachVisibleNodeWithClipPassesViewportClipAndStopsAtMatches() {
    val item = node("Text", bounds(0, 100, 400, 200), semantics = mapOf("text" to "Item"))
    val hiddenBelowStop = node("Text", bounds(0, 10, 200, 50), semantics = mapOf("text" to "Inside app bar"))
    val appBar = node("TopAppBar", bounds(0, 0, 400, 60), children = listOf(hiddenBelowStop))
    val list = node("LazyColumn", bounds(0, 60, 400, 500), semantics = mapOf("scrollAxis" to "vertical"), children = listOf(item))
    val root = node("Box", bounds(0, 0, 400, 1000), children = listOf(appBar, list))

    val visited = mutableMapOf<String, ComponentBounds>()
    context(root, screenWidthPx = 400, screenHeightPx = 1000).forEachVisibleNodeWithClip(stopAt = { it.name == "TopAppBar" }) { node, clip
      ->
      visited[node.semantics?.get("text") ?: node.name] = clip
    }

    assertEquals(listOf("Box", "TopAppBar", "LazyColumn", "Item"), visited.keys.toList())
    assertEquals(bounds(0, 60, 400, 500), visited.getValue("Item"))
  }

  /** Verifies that a bar beside the on-screen part of a wider list does not clip it. */
  @Test
  fun ignoresBarOutsideVisiblePartOfScrollContainer() {
    val item = node("Text", bounds(0, 920, 400, 980), semantics = mapOf("text" to "Item"))
    val list = node("LazyColumn", bounds(0, 0, 800, 1000), semantics = mapOf("scrollAxis" to "vertical"), children = listOf(item))
    val pager = node("HorizontalPager", bounds(0, 0, 400, 1000), semantics = mapOf("scrollAxis" to "horizontal"), children = listOf(list))
    val navBar = node("NavigationBar", bounds(500, 900, 800, 1000))
    val root = node("Row", bounds(0, 0, 800, 1000), children = listOf(pager, navBar))

    val visited =
      context(root, screenWidthPx = 800, screenHeightPx = 1000).visibleNodes().map { it.semantics?.get("text") ?: it.name }.toList()

    assertTrue("Item" in visited)
  }

  /** Verifies that only the on-screen part of a bar on a half-visible pager page clips a neighboring list. */
  @Test
  fun clipsWithOnlyVisiblePartOfBarOnHalfVisiblePage() {
    val pageBar = node("NavigationBar", bounds(200, 900, 600, 1000))
    val page = node("Column", bounds(200, 0, 600, 1000), children = listOf(pageBar))
    val pager = node("HorizontalPager", bounds(0, 0, 400, 1000), semantics = mapOf("scrollAxis" to "horizontal"), children = listOf(page))
    val item = node("Text", bounds(400, 920, 800, 980), semantics = mapOf("text" to "Item"))
    val list = node("LazyColumn", bounds(400, 0, 800, 1000), semantics = mapOf("scrollAxis" to "vertical"), children = listOf(item))
    val root = node("Row", bounds(0, 0, 800, 1000), children = listOf(pager, list))

    val visited =
      context(root, screenWidthPx = 800, screenHeightPx = 1000).visibleNodes().map { it.semantics?.get("text") ?: it.name }.toList()

    assertTrue("Item" in visited)
  }

  /** Verifies the real exported list shape: the scroll actions and modifier sit on an inner child, and items behind a bar are clipped. */
  @Test
  fun clipsRealLazyColumnShapeAboveBottomBar() {
    val behindBar = node("Text", bounds(0, 920, 400, 980), semantics = mapOf("text" to "Behind"))
    val holder =
      node(
        "LazySaveableStateHolderProvider",
        bounds(0, 0, 400, 1000),
        semantics = mapOf("actions" to "ScrollToIndex, ScrollBy"),
        modifiers = mapOf("scroll" to "true"),
        children = listOf(behindBar),
      )
    val root =
      node(
        "Box",
        bounds(0, 0, 400, 1000),
        children =
          listOf(node("LazyColumn", bounds(0, 0, 400, 1000), children = listOf(holder)), node("NavigationBar", bounds(0, 900, 400, 1000))),
      )

    assertFalse("Behind" in visitedTexts(root))
  }

  /** Verifies that classic Views are not clipped by bottom bars, matching Studio's View hierarchy. */
  @Test
  fun doesNotClipClassicViewsAboveBottomBar() {
    val button = node("android.widget.Button", bounds(0, 920, 400, 980), semantics = mapOf("text" to "Save"))
    val scroll =
      node("android.widget.ScrollView", bounds(0, 0, 400, 1000), semantics = mapOf("scrollAxis" to "vertical"), children = listOf(button))
    val bar = node("com.google.android.material.bottomnavigation.BottomNavigationView", bounds(0, 900, 400, 1000))
    val root = node("android.widget.FrameLayout", bounds(0, 0, 400, 1000), children = listOf(scroll, bar))

    assertTrue("Save" in visitedTexts(root))
  }

  /** Verifies that a list placed inside the bar area is not clipped by that bar. */
  @Test
  fun doesNotClipListThatStartsInsideBarArea() {
    val item = node("Text", bounds(0, 940, 400, 980), semantics = mapOf("text" to "Item"))
    val list = node("LazyColumn", bounds(0, 920, 400, 1000), semantics = mapOf("scrollAxis" to "vertical"), children = listOf(item))
    val root = node("Box", bounds(0, 0, 400, 1000), children = listOf(list, node("NavigationBar", bounds(0, 900, 400, 1000))))

    assertTrue("Item" in visitedTexts(root))
  }

  /** Verifies that a bar below the end of a list does not widen the list's own viewport clip. */
  @Test
  fun barBelowListDoesNotExtendListViewport() {
    val overflow = node("Text", bounds(0, 600, 400, 700), semantics = mapOf("text" to "Overflow"))
    val list = node("LazyColumn", bounds(0, 0, 400, 500), semantics = mapOf("scrollAxis" to "vertical"), children = listOf(overflow))
    val root = node("Box", bounds(0, 0, 400, 1000), children = listOf(list, node("NavigationBar", bounds(0, 900, 400, 1000))))

    assertFalse("Overflow" in visitedTexts(root))
  }

  /** Returns the text (or name) of every node [visibleNodes] visits under [root] on a 400x1000 screen. */
  private fun visitedTexts(root: ComponentTreeNode): List<String> =
    context(root, screenWidthPx = 400, screenHeightPx = 1000).visibleNodes().map { it.semantics?.get("text") ?: it.name }.toList()
}
