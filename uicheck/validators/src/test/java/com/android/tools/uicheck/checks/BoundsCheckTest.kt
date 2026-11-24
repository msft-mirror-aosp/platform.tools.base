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

import com.android.tools.uicheck.ComponentTreeNode
import com.android.tools.uicheck.snapshot.UiCheckBounds
import com.android.tools.visuallint.VisualLintErrorType
import java.awt.image.BufferedImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Table row for testing containers and widgets that enforce their own bounds in [BoundsCheckTest]. */
private data class ContainerCase(
  val name: String,
  val childId: String,
  val modifiers: Map<String, String>? = null,
  val semantics: Map<String, String>? = null,
)

class BoundsCheckTest {

  /** Baseline (`BoundsAnalyzer`): verifies that a child extending past any edge of its non-scrollable parent is reported once per rect. */
  @Test
  fun reportsChildExtendingPastParent() {
    val parent =
      item(
        "Column",
        0,
        0,
        1080,
        2340,
        item("Text", 900, 100, 1200, 150),
        item("Text", -20, 200, 100, 250),
        item("Text", 100, -10, 200, 50),
        item("Text", 900, 300, 1200, 350),
        item("Text", 900, 300, 1200, 350),
      )
    val issues = BoundsCheck.check(context(parent))

    assertEquals(4, issues.size)
    assertEquals(VisualLintErrorType.BOUNDS, issues[0].errorType)
    assertEquals(msg("Text"), issues[0].message)
    assertEquals(UiCheckBounds(900, 100, 1200, 150), issues[0].viewBounds)
  }

  /** Baseline (`BoundsAnalyzer`): verifies that an off-screen child is reported without recursing into its descendants. */
  @Test
  fun skipsDescendantsOfOffScreenChild() {
    val row = item("Row", 0, 100, 1080, 150, item("Row", 1200, 100, 1400, 150, item("Text", 1200, 100, 1500, 150)))
    val issue = BoundsCheck.check(context(row)).single()

    assertEquals(msg("Row"), issue.message)
    assertEquals(UiCheckBounds(1200, 100, 1400, 150), issue.viewBounds)
  }

  /** Baseline (`BoundsAnalyzer`): verifies that roots extending past the screen are reported once per rect without recursing off-screen. */
  @Test
  fun reportsRootExtendingPastScreen() {
    val offScreen = item("Column", 1200, 0, 1500, 100, item("Text", 1200, 0, 1700, 100))

    assertEquals(listOf(msg("Column")), checkMessages(item("Column", 0, 0, 1200, 2340), item("Column", 0, 0, 1200, 2340)))
    assertEquals(listOf(msg("Column")), checkMessages(item("Column", 0, -20, 1080, 200)))
    assertEquals(listOf(msg("Column")), checkMessages(offScreen))
  }

  /** Baseline (`BoundsAnalyzer`): verifies that direct items of scrollable containers and XML scroll subtrees are skipped. */
  @Test
  fun ignoresScrollableContainerItems() {
    val roots =
      listOf(
        scrollable("LazyColumn", 0, 0, 1080, 2340, "vertical", item("Text", 0, 2000, 1080, 2600)),
        scrollable("LazyRow", 0, 0, 1080, 200, "horizontal", item("Card", 900, 0, 1300, 200)),
        scrollable(
          "android.widget.HorizontalScrollView",
          0,
          0,
          1080,
          200,
          "horizontal",
          item("android.widget.LinearLayout", 0, 0, 1800, 200, item("android.widget.TextView", 0, 0, 1800, 300)),
          xmlClass = "android.widget.HorizontalScrollView",
        ),
        item(
          "android.widget.FrameLayout",
          0,
          0,
          1080,
          2340,
          scrollable(
            "android.widget.ScrollView",
            0,
            0,
            1080,
            1000,
            "vertical",
            item("android.widget.LinearLayout", 0, 0, 1080, 2000, item("android.widget.TextView", 0, 0, 1200, 100)),
            xmlClass = "android.widget.ScrollView",
          ),
        ),
      )

    for (root in roots) assertTrue(checkMessages(root).isEmpty())
  }

  /** Baseline (`BoundsAnalyzer`): verifies that classic XML `ViewGroup`s report overflowing child `View`s. */
  @Test
  fun reportsXmlViewOverflowingParent() {
    val img = item("androidx.appcompat.widget.AppCompatImageView", 0, 262, 1080, 1312)
    val root = item("android.widget.AbsoluteLayout", 0, 0, 1080, 2340, item("android.widget.AbsoluteLayout", 0, 262, 1080, 1050, img))
    val issue = BoundsCheck.check(context(root)).single()

    assertEquals(VisualLintErrorType.BOUNDS, issue.errorType)
    assertEquals(msg("AppCompatImageView"), issue.message)
  }

  /**
   * Component-Tree Extension Test: verifies that a non-scrollable container (`Column`) overflowing a sized parent `Box` is still reported
   * even when the `Column` contains a `LazyColumn` child.
   */
  @Test
  fun reportsOverflowingColumnWithList() {
    val col = item("Column", 0, 0, 1080, 900, scrollable("LazyColumn", 0, 0, 1080, 600, "vertical"))
    val outer = item("Box", 0, 0, 1080, 500, col, modifiers = mapOf("size" to "500.dp"))

    assertEquals(listOf(msg("Column")), checkMessages(outer))
  }

  /**
   * Component-Tree Extension Test: verifies that `resolveComposeAppBarParentBounds` exempts compact buttons inside generic app-bar wrappers
   * while reporting overflowing wrappers, explicitly clipped slots, non-generic containers, and actions overflowing the app bar.
   */
  @Test
  fun exemptsCompactButtonsInAppBar() {
    val compactBtn = item("IconButton", 16, 4, 79, 67, item("Icon", 24, 12, 71, 59))
    val xmlSwitch = item("android.widget.Switch", 16, 4, 79, 67, id = "xml_switch")
    val actionRow = item("Row", 12, 8, 84, 63, compactBtn, xmlSwitch, item("Box", 12, 8, 120, 63, id = "wide_wrapper"))
    val clippedSlot = item("Box", 200, 20, 280, 80, item("IconButton", 200, 20, 310, 80, id = "clipped_btn"), modifiers = CLIP)
    val cardParent = item("Card", 320, 20, 380, 80, item("IconButton", 320, 20, 410, 80, id = "card_btn"))
    val topBar = item("TopAppBar", 0, 0, 1080, 168, actionRow, clippedSlot, cardParent, item("IconButton", 900, 10, 1000, 200))

    val issues = BoundsCheck.check(context(topBar))
    assertEquals(
      listOf(
        msg("IconButton"),
        msg("Switch (xml_switch)"),
        msg("Box (wide_wrapper)"),
        msg("IconButton (clipped_btn)"),
        msg("IconButton (card_btn)"),
      ),
      issues.map { it.message },
    )
    assertEquals(UiCheckBounds(900, 10, 1000, 200), issues[0].viewBounds)
  }

  /** Verifies that app-bar bounds clear inside non-generic containers and widgets, and narrow across explicitly clipped wrappers. */
  @Test
  fun clearsAppBarBoundsInCardAndClip() {
    val card = item("Card", 20, 20, 120, 80, item("Row", 20, 20, 120, 80, item("IconButton", 20, 20, 160, 80, id = "card_nested_btn")))
    val textField =
      item(
        "OutlinedTextField",
        720,
        20,
        820,
        80,
        item("Row", 720, 20, 820, 80, item("IconButton", 720, 20, 860, 80, id = "text_field_nested_btn")),
      )
    val clipped =
      item(
        "Box",
        200,
        20,
        300,
        80,
        item("Row", 200, 20, 300, 80, item("IconButton", 200, 20, 340, 80, id = "clipped_nested_btn")),
        modifiers = CLIP,
      )
    val shadowClipped =
      item(
        "Box",
        360,
        20,
        460,
        80,
        item("Row", 360, 20, 460, 80, item("IconButton", 360, 20, 500, 80, id = "shadow_clipped_btn")),
        modifiers = mapOf("shadow" to "elevation=4.0.dp, clip=true"),
      )
    val shadowUnclipped =
      item(
        "Box",
        520,
        20,
        592,
        75,
        item("Row", 520, 20, 592, 75, item("IconButton", 524, 16, 587, 79, id = "shadow_unclipped_btn")),
        modifiers = mapOf("shadow" to "elevation=4.0.dp, clip=false"),
      )
    val layout =
      item(
        "TopAppBarLayout",
        0,
        0,
        1080,
        168,
        item("Row", 640, 8, 712, 63, item("IconButton", 644, 4, 707, 67, id = "exempt_btn")),
        modifiers = CLIP,
      )

    assertEquals(
      listOf(
        msg("IconButton (card_nested_btn)"),
        msg("IconButton (text_field_nested_btn)"),
        msg("IconButton (clipped_nested_btn)"),
        msg("IconButton (shadow_clipped_btn)"),
      ),
      checkMessages(item("TopAppBar", 0, 0, 1080, 168, card, textField, clipped, shadowClipped, shadowUnclipped, layout)),
    )
  }

  /**
   * Component-Tree Extension Test: verifies that `isUnclippedComposeWrapper` propagates the enclosing `Card`'s bounds across unclipped
   * wrappers while containers, widgets, and modified/semantic nodes enforce their own boundaries.
   */
  @Test
  fun propagatesBoundsAcrossUnclippedWrappers() {
    val unclipped =
      item(
        "Card",
        0,
        0,
        300,
        100,
        item(
          "HeaderSection",
          0,
          0,
          200,
          50,
          item("Box", 0, 0, 200, 50, item("Text", 0, 0, 250, 50), modifiers = emptyMap(), semantics = emptyMap()),
        ),
      )
    assertTrue(checkMessages(unclipped).isEmpty())

    val cases =
      listOf(
        ContainerCase("ElevatedCard", "card_overflow"),
        ContainerCase("Box", "clipped_box_overflow", modifiers = CLIP),
        ContainerCase("MyClippedBanner", "custom_mod_overflow", modifiers = CLIP),
        ContainerCase("MySemanticBanner", "custom_sem_overflow", semantics = mapOf("mergingSemantics" to "true")),
      ) + listOf("Scaffold", "Image", "Button", "Text", "TextField").map { ContainerCase(it, "${it}_child") }

    val children = cases.mapIndexed { i, c ->
      val top = i * 100
      item(
        c.name,
        0,
        top,
        300,
        top + 50,
        item("Text", 0, top, 350, top + 50, id = c.childId),
        modifiers = c.modifiers,
        semantics = c.semantics,
      )
    }
    assertEquals(cases.map { msg("Text (${it.childId})") }, checkMessages(node("Column", bounds(0, 0, 1080, 2340), children = children)))
  }

  /**
   * Component-Tree Extension Test: verifies that directional `scrollAxis` detection catches cross-axis overflow inside nested `LazyRow`,
   * `LazyColumn`, and `Modifier.verticalScroll` / `Modifier.horizontalScroll` containers while ignoring scroll-axis overflow.
   */
  @Test
  fun reportsCrossAxisOverflowInScrollables() {
    val lazyRow =
      scrollable(
        "LazyRow",
        0,
        1800,
        1080,
        2100,
        "horizontal",
        item("Box", 900, 1800, 1400, 2100, item("Card", 900, 1800, 1400, 2100, id = "horizontal_ok")),
        item("Card", 100, 1800, 500, 2200, id = "vertical_overflow_in_lazy_row"),
        item("Card", 100, 1750, 500, 2000, id = "top_overflow_in_lazy_row"),
      )
    val lazyCol =
      scrollable(
        "LazyColumn",
        0,
        0,
        1080,
        2000,
        "vertical",
        lazyRow,
        item(
          "Box",
          0,
          1500,
          900,
          2100,
          item("Text", 0, 1600, 1250, 1850, id = "wide"),
          item("Text", 0, 1950, 900, 2100, id = "scroll_axis_ok"),
        ),
      )
    val vScroll =
      scrollable(
        "Column",
        0,
        2000,
        600,
        2200,
        "vertical",
        item("Text", 0, 2100, 600, 2500, id = "vscroll_ok"),
        item("Text", 0, 2050, 750, 2120, id = "vscroll_wide"),
        item("Text", -50, 2050, 500, 2120, id = "vscroll_left"),
        scrollMod = true,
      )
    val hScroll =
      scrollable(
        "Row",
        0,
        2200,
        1080,
        2340,
        "horizontal",
        item("Card", 900, 2200, 1400, 2340, id = "hscroll_ok"),
        item("Card", 100, 2200, 300, 2400, id = "hscroll_tall"),
        scrollMod = true,
      )

    assertEquals(
      listOf(
        msg("Card (vertical_overflow_in_lazy_row)"),
        msg("Card (top_overflow_in_lazy_row)"),
        msg("Text (wide)"),
        msg("Text (vscroll_wide)"),
        msg("Text (vscroll_left)"),
        msg("Card (hscroll_tall)"),
      ),
      checkMessages(item("Column", 0, 0, 1080, 2340, lazyCol, vScroll, hScroll)),
    )
  }

  /**
   * Component-Tree Extension Test: verifies that an unclipped `Scaffold` body `Box` wrapping a tall `LazyColumn` is not flagged, while XML
   * `BottomNavigationView` wrappers still enforce immediate `ViewGroup` bounds.
   */
  @Test
  fun ignoresScaffoldScrollSlotAndChecksXmlNav() {
    val tallList = lazyContainer("LazyColumn", 0, 0, 1080, 3200, "vertical", item("Text", 0, 0, 1080, 200))
    val scaffold = item("Scaffold", 0, 0, 1080, 2340, item("Box", 0, 0, 1080, 3200, tallList))
    val xmlNav =
      item(
        "com.google.android.material.bottomnavigation.BottomNavigationView",
        0,
        2100,
        1080,
        2340,
        item("android.widget.FrameLayout", 0, 2100, 300, 2340, item("android.widget.TextView", 0, 2100, 450, 2340)),
      )

    assertTrue(checkMessages(scaffold).isEmpty())
    assertEquals(listOf(msg("TextView")), checkMessages(xmlNav))
  }

  /** Verifies that an unclipped root Compose call-group wrapper propagates `screenBounds` to its children rather than its own tight box. */
  @Test
  fun usesScreenBoundsForUnclippedRoot() {
    val root = item("AppTheme", 0, 0, 200, 80, item("Text", 0, 0, 400, 80, semantics = mapOf("text" to "FitsOnScreen")))
    assertTrue(checkMessages(root, screenWidthPx = 1080, screenHeightPx = 2400).isEmpty())
  }

  /**
   * Baseline (`BoundsAnalyzer.isScrollingView`): verifies that a scroll-modifier container without `scrollAxis` and its children are
   * skipped.
   */
  @Test
  fun ignoresScrollModifierWithoutAxis() {
    val scrolling =
      item("SimpleLayout", 42, 200, 693, 400, item("Text", 42, 200, 1200, 800), modifiers = mapOf("clip" to "true", "scroll" to "true"))
    assertTrue(checkMessages(item("Column", 0, 189, 2339, 1016, scrolling), screenWidthPx = 2339, screenHeightPx = 1016).isEmpty())
  }

  /** Verifies that a container scrolling along both axes never flags its children, including through an unclipped Compose wrapper. */
  @Test
  fun ignoresTwoWayScrollContainer() {
    val canvas = scrollable("Box", 0, 0, 1080, 2340, "both", item("Box", -100, -100, 1500, 3000, item("Image", -100, -100, 1500, 3000)))
    assertTrue(checkMessages(canvas).isEmpty())
  }

  /** Verifies that invisible roots and children are not flagged and do not recurse into visible overflowing descendants. */
  @Test
  fun ignoresInvisibleNodesAndDescendants() {
    val gone = item("Column", 900, 100, 1200, 150, item("Text", 900, 100, 1300, 150), semantics = mapOf("visibility" to "GONE"))
    val invisible = item("Column", 0, 0, 1200, 2340, item("Text", 0, 0, 1400, 100), semantics = mapOf("visibility" to "INVISIBLE"))

    assertTrue(checkMessages(item("Column", 0, 0, 1080, 2340, gone)).isEmpty())
    assertTrue(checkMessages(invisible).isEmpty())
  }

  /** Verifies that scrollable containers clip child checks and traversal to their own viewport and above external bottom bars. */
  @Test
  fun clipsScrollViewportAndBottomBars() {
    val list =
      scrollable(
        "LazyColumn",
        0,
        0,
        1080,
        1600,
        "vertical",
        item("Card", 0, 0, 1080, 200, item("Text", 0, 0, 1200, 100), item("Text", 0, 150, 200, 250)),
        item("Text", 0, -100, 1200, -10),
        item("Text", 1200, 100, 1400, 200),
        item("Text", 0, 1350, 1200, 1450),
        item("Text", 0, 1420, 1200, 1500),
        item("Text", 0, 1700, 1200, 1800),
        item("Box", 0, 1700, 1200, 1800, item("Text", 0, 1700, 1200, 1800)),
        item("Card", 0, 1420, 1080, 1580, item("Text", 0, 1420, 1200, 1500)),
        item("Card", 0, 1700, 1080, 1900, item("Text", 0, 1700, 1200, 1800)),
      )
    val issues = BoundsCheck.check(context(item("Box", 0, 0, 1080, 2340, list, item("NavigationBar", 0, 1400, 1080, 1600))))

    assertEquals(
      listOf(
        UiCheckBounds(1200, 100, 1400, 200),
        UiCheckBounds(0, 1350, 1200, 1450),
        UiCheckBounds(0, 0, 1200, 100),
        UiCheckBounds(0, 150, 200, 250),
      ),
      issues.map { it.viewBounds },
    )

    val hList =
      scrollable(
        "LazyRow",
        0,
        0,
        1080,
        200,
        "horizontal",
        item("Text", -200, 0, -10, 300),
        item("Text", 1200, 0, 1400, 300),
        item("Text", 200, 0, 400, 300),
      )
    assertEquals(listOf(UiCheckBounds(200, 0, 400, 300)), BoundsCheck.check(context(hList)).map { it.viewBounds })
  }

  /** Verifies that a `Box` with modifiers (clip, shadow, click, sizing, fill, weight) or semantics enforces its own bounds. */
  @Test
  fun enforcesBoundsOnModifiedOrSemanticBox() {
    val specs =
      listOf(
        mapOf("clickable" to "enabled=true") to null,
        mapOf("wrapContent" to "Both") to null,
        mapOf("size" to "200.dp") to null,
        mapOf("width" to "200.dp") to null,
        mapOf("height" to "30.dp") to null,
        mapOf("fill" to "Horizontal (0.5)") to null,
        mapOf("weight" to "1.0") to null,
        null to mapOf("role" to "Button"),
        mapOf("shadow" to "elevation=4.0.dp, clip=true") to null,
      )
    val boxes = specs.mapIndexed { i, (m, s) ->
      item("Box", 0, i * 40, 200, i * 40 + 30, item("Text", 0, i * 40, 250, i * 40 + 30), modifiers = m, semantics = s)
    }

    assertEquals(specs.size, checkMessages(node("Card", bounds(0, 0, 300, 400), children = boxes)).size)
  }

  /** Verifies that non-positive screen width or height returns no issues without flagging valid components. */
  @Test
  fun skipsNonPositiveScreenDimensions() {
    val text = item("Text", 0, 0, 100, 40)
    assertTrue(checkMessages(text, screenWidthPx = 0, screenHeightPx = 100).isEmpty())
    assertTrue(checkMessages(text, screenWidthPx = 100, screenHeightPx = 0).isEmpty())
  }

  /** Verifies that `scrollAxis` propagates across nested unclipped Compose wrappers inside a scrollable container. */
  @Test
  fun propagatesScrollAxisThroughWrappers() {
    val inner = item("Box", 0, 0, 1080, 1250, item("Text", 0, 900, 1080, 1300), item("Text", 0, 100, 1200, 160))
    val list = scrollable("LazyColumn", 0, 0, 1080, 1000, "vertical", item("MyListItem", 0, 0, 1080, 1200, inner))

    assertEquals(listOf(UiCheckBounds(0, 100, 1200, 160)), BoundsCheck.check(context(list)).map { it.viewBounds })
  }

  /** Verifies that overflowing unclipped Compose wrappers with visible children attribute findings to the leaf visual component. */
  @Test
  fun attributesWrapperOverflowToLeaf() {
    val parent =
      item(
        "Column",
        0,
        0,
        200,
        200,
        item("MyCustomRow", 0, 0, 300, 50, item("Text", 0, 0, 300, 50, semantics = mapOf("text" to "Overflow"))),
      )
    val rootWrapper = item("AppTheme", 0, 0, 1200, 200, item("Text", 0, 0, 1200, 200))
    val offScreen = item("Column", 0, 0, 1080, 200, item("MyOffScreenRow", 1200, 0, 1500, 50, item("Text", 1200, 0, 1500, 50)))
    val goneOnly =
      item("Column", 0, 0, 200, 200, item("Box", 0, 0, 300, 50, item("Text", 0, 0, 300, 50, semantics = mapOf("visibility" to "GONE"))))

    assertEquals(listOf(msg("Text")), checkMessages(parent))
    assertEquals(listOf(msg("Text")), checkMessages(rootWrapper))
    assertEquals(listOf(msg("MyOffScreenRow")), checkMessages(offScreen))
    assertEquals(listOf(msg("Box")), checkMessages(goneOnly))
  }

  /** Verifies that inset system-UI roots are not falsely flagged when `renderedImage` is null or downscaled. */
  @Test
  fun offsetsInsetRootWithoutUnscaledImage() {
    val goneZeroTop = item("Box", 0, 0, 1079, 50, semantics = mapOf("visibility" to "GONE"))
    val insetRoot =
      item("VisualLintIssuesTheme", 0, 210, 1079, 2276, item("Button", 24, 2020, 400, 2125, semantics = mapOf("text" to "Action")))

    assertTrue(checkMessages(goneZeroTop, insetRoot, screenWidthPx = 1079, screenHeightPx = 2066).isEmpty())
    assertTrue(checkMessages(insetRoot, screenWidthPx = 1079, screenHeightPx = 2066, renderedImage = image(1078, 2066)).isEmpty())
    assertTrue(checkMessages(insetRoot, screenWidthPx = 1079, screenHeightPx = 2066, renderedImage = image(1079, 2065)).isEmpty())
    assertEquals(
      listOf(msg("Button")),
      checkMessages(insetRoot, screenWidthPx = 1079, screenHeightPx = 2066, renderedImage = image(1079, 2066)),
    )
  }

  /**
   * Verifies that 1D scrollable containers still report overflow along their non-scrolling cross axis, while XML scroll views are skipped.
   */
  @Test
  fun reportsOneWayScrollCrossAxisOverflow() {
    val container =
      item(
        "Column",
        0,
        0,
        1080,
        200,
        scrollable("LazyColumn", 0, 0, 1200, 3000, "vertical"),
        scrollable("LazyRow", 0, 0, 2000, 300, "horizontal"),
      )
    val xmlParent =
      item(
        "android.widget.FrameLayout",
        0,
        0,
        1080,
        2340,
        scrollable("android.widget.ScrollView", 0, 0, 1200, 3000, "vertical", xmlClass = "android.widget.ScrollView"),
      )
    val outerList =
      lazyContainer(
        "LazyColumn",
        0,
        0,
        1080,
        2340,
        "vertical",
        lazyContainer("LazyColumn", 0, 0, 1200, 3000, "vertical"),
        lazyContainer("LazyRow", 0, 100, 1400, 2600, "horizontal"),
      )
    val realLazyColumn = lazyContainer("LazyColumn", 0, 0, 1200, 200, "vertical")

    assertEquals(listOf(msg("LazyColumn"), msg("LazyRow")), checkMessages(container))
    assertTrue(checkMessages(xmlParent).isEmpty())
    assertEquals(listOf(msg("LazyColumn")), checkMessages(outerList))
    assertEquals(listOf(msg("LazyColumn")), checkMessages(item("Column", 0, 0, 1080, 200, realLazyColumn)))
  }

  /** Verifies that HTML characters in component names are escaped once in `description` while `message` stays plain text. */
  @Test
  fun escapesViewNameInDescription() {
    val child = item("My<Tag>&1", 900, 100, 1200, 150)
    val issue = BoundsCheck.check(context(item("Column", 0, 0, 1080, 2340, child))).single()

    val description = requireNotNull(issue.description)
    assertEquals("My<Tag>&1 is partially hidden in layout", issue.message)
    assertTrue(description.contains("My&lt;Tag>&amp;1"))
    assertFalse(description.contains("<Tag>"))
    assertFalse(description.contains("&amp;lt;"))
  }

  /** Builds a [ComponentTreeNode] with compact coordinates, optional `id`, modifiers, semantics, and children. */
  private fun item(
    name: String,
    l: Int,
    t: Int,
    r: Int,
    b: Int,
    vararg children: ComponentTreeNode,
    id: String? = null,
    modifiers: Map<String, String>? = null,
    semantics: Map<String, String>? = null,
  ): ComponentTreeNode =
    node(
      name,
      bounds(l, t, r, b),
      parameters = id?.let { mapOf("id" to it) },
      semantics = semantics,
      modifiers = modifiers,
      children = children.toList().takeIf { it.isNotEmpty() },
    )

  /** Builds a scrollable [ComponentTreeNode] with `scrollAxis` semantics and optional `scroll` modifier or XML class name. */
  private fun scrollable(
    name: String,
    l: Int,
    t: Int,
    r: Int,
    b: Int,
    axis: String,
    vararg children: ComponentTreeNode,
    scrollMod: Boolean = false,
    xmlClass: String? = null,
  ): ComponentTreeNode =
    item(
      name,
      l,
      t,
      r,
      b,
      *children,
      modifiers = if (scrollMod) mapOf("scroll" to "true") else null,
      semantics =
        buildMap {
          put("scrollAxis", axis)
          if (xmlClass != null) put("accessibilityClassName", xmlClass)
        },
    )

  /**
   * Builds a real exported Compose lazy list chain (`LazyColumn`/`LazyRow -> LazyList -> LazyLayout -> LazySaveableStateHolderProvider`).
   */
  private fun lazyContainer(
    name: String,
    l: Int,
    t: Int,
    r: Int,
    b: Int,
    axis: String,
    vararg children: ComponentTreeNode,
  ): ComponentTreeNode =
    item(
      name,
      l,
      t,
      r,
      b,
      item(
        "LazyList",
        l,
        t,
        r,
        b,
        item("LazyLayout", l, t, r, b, scrollable("LazySaveableStateHolderProvider", l, t, r, b, axis, *children, scrollMod = true)),
      ),
    )

  /** Runs [BoundsCheck] on [roots] and returns the reported issue messages. */
  private fun checkMessages(
    vararg roots: ComponentTreeNode,
    screenWidthPx: Int = 1080,
    screenHeightPx: Int = 2340,
    renderedImage: BufferedImage? = null,
  ): List<String> =
    BoundsCheck.check(context(*roots, screenWidthPx = screenWidthPx, screenHeightPx = screenHeightPx, renderedImage = renderedImage)).map {
      it.message
    }

  /** Formats the expected bounds issue message for [name]. */
  private fun msg(name: String): String = "$name is partially hidden in layout"

  /** Creates a blank ARGB image of size [width] by [height]. */
  private fun image(width: Int, height: Int): BufferedImage = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)

  private companion object {
    val CLIP = mapOf("clip" to "true")
  }
}
