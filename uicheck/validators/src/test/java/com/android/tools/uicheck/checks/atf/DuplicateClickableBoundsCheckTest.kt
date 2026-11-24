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
import com.android.tools.uicheck.ComponentSourceLocation
import com.android.tools.uicheck.ComponentTreeNode
import com.android.tools.uicheck.checks.bounds
import com.android.tools.uicheck.checks.context
import com.android.tools.uicheck.checks.node
import com.android.tools.uicheck.snapshot.UiCheckBounds
import com.android.tools.visuallint.VisualLintErrorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateClickableBoundsCheckTest {

  /** Builds a clickable test `Button` node with [label] and [bounds]. */
  private fun button(label: String, bounds: ComponentBounds) =
    node("Button", bounds, semantics = mapOf("text" to label, "actions" to "OnClick"))

  /** Verifies that nested clickable items sharing identical bounds are reported once on the outer item, even three levels deep. */
  @Test
  fun reportsClickableItemsWithSameBoundsOncePerLocation() {
    val shared = bounds(100, 100, 500, 250)
    val twoNested = node("Box", shared, semantics = mapOf("actions" to "OnClick"), children = listOf(button("Inner", shared)))
    val issue = DuplicateClickableBoundsCheck.check(context(twoNested)).single()

    assertEquals(VisualLintErrorType.ATF, issue.errorType)
    assertEquals("Duplicated clickable Views", issue.message)
    assertEquals("Box", issue.viewClassName)
    assertTrue(issue.description!!, issue.description!!.contains("same on-screen location"))

    val threeNested =
      node(
        "Card",
        shared,
        semantics = mapOf("actions" to "OnClick"),
        children = listOf(twoNested),
      )
    val threeIssue = DuplicateClickableBoundsCheck.check(context(threeNested)).single()
    assertEquals("Card", threeIssue.viewClassName)
  }

  /**
   * Verifies that Compose siblings sharing the same touch bounds do not collide: Compose drops an earlier node fully covered by a later
   * sibling from its `AccessibilityNodeInfo` tree, so ATF only sees ancestor/descendant collisions on Compose.
   */
  @Test
  fun ignoresComposeSiblingsWithSameBounds() {
    val shared = bounds(100, 100, 500, 250)
    val tapSiblings = node("Box", bounds(0, 0, 1080, 400), children = listOf(button("First", shared), button("Second", shared)))
    val longSiblings =
      node(
        "Box",
        bounds(0, 0, 1080, 400),
        children =
          listOf(
            node("Box", shared, semantics = mapOf("actions" to "OnLongClick")),
            node("Box", shared, semantics = mapOf("actions" to "OnLongClick")),
          ),
      )

    assertTrue(DuplicateClickableBoundsCheck.check(context(tapSiblings)).isEmpty())
    assertTrue(DuplicateClickableBoundsCheck.check(context(longSiblings)).isEmpty())
  }

  /** Verifies that clickable items with distinct bounds are not reported. */
  @Test
  fun ignoresClickableItemsWithDifferentBounds() {
    val col =
      node(
        "Column",
        bounds(0, 0, 1080, 600),
        children = listOf(button("First", bounds(100, 100, 500, 250)), button("Second", bounds(100, 300, 500, 450))),
      )

    assertTrue(DuplicateClickableBoundsCheck.check(context(col)).isEmpty())
  }

  /**
   * Verifies that Material controls do not self-report: the component tree puts `OnClick` only on the node that owns the clickable
   * `LayoutNode` (the inner `Surface` or `Box`), not on the outer call groups that share its bounds.
   */
  @Test
  fun ignoresMaterialControlsWithOneClickableNode() {
    val btnBounds = bounds(100, 50, 500, 180)
    val materialButton =
      node(
        "Button",
        btnBounds,
        children =
          listOf(
            node(
              "Surface",
              btnBounds,
              children = listOf(node("Box", btnBounds, semantics = mapOf("role" to "Button", "actions" to "OnClick"))),
            )
          ),
      )

    val outlinedBounds = bounds(100, 200, 500, 330)
    val outlinedButton =
      node(
        "OutlinedButton",
        outlinedBounds,
        children =
          listOf(
            node("Button", outlinedBounds, children = listOf(node("Surface", outlinedBounds, semantics = mapOf("actions" to "OnClick"))))
          ),
      )

    val fabBounds = bounds(100, 350, 205, 455)
    val smallFab =
      node(
        "SmallFloatingActionButton",
        fabBounds,
        children =
          listOf(
            node(
              "FloatingActionButton",
              fabBounds,
              children =
                listOf(
                  node(
                    "Surface",
                    fabBounds,
                    children = listOf(node("Box", fabBounds, semantics = mapOf("role" to "Button", "actions" to "OnClick"))),
                  )
                ),
            )
          ),
      )

    val cardBounds = bounds(100, 480, 500, 680)
    val elevatedClickableCard =
      node(
        "ElevatedCard",
        cardBounds,
        children =
          listOf(node("Card", cardBounds, children = listOf(node("Surface", cardBounds, semantics = mapOf("actions" to "OnClick"))))),
      )

    val col = node("Column", bounds(0, 0, 1080, 800), children = listOf(materialButton, outlinedButton, smallFab, elevatedClickableCard))

    assertTrue(DuplicateClickableBoundsCheck.check(context(col)).isEmpty())
  }

  /** Verifies that a generic clickable `Box` wrapping a `Button` with identical bounds IS reported, on the outer `Box` like ATF. */
  @Test
  fun reportsGenericClickableBoxWrappingButtonWithSameBounds() {
    val rect = bounds(100, 100, 500, 250)
    val outerClickableBox =
      node(
        "Box",
        rect,
        semantics = mapOf("actions" to "OnClick"),
        children = listOf(button("Action", rect)),
      )

    assertEquals("Box", DuplicateClickableBoundsCheck.check(context(outerClickableBox)).single().viewClassName)
  }

  /** Wraps a `Tab` with [tabActions] and [selected] state in a clickable `Box` with the same bounds. */
  private fun clickableBoxAroundTab(tabActions: String, selected: String): ComponentTreeNode {
    val rect = bounds(100, 100, 500, 250)
    val tab = node("Tab", rect, semantics = mapOf("role" to "Tab", "selected" to selected, "actions" to tabActions))
    return node("Box", rect, semantics = mapOf("actions" to "OnClick"), children = listOf(tab))
  }

  /**
   * Verifies that a selected `Tab` is not tap-clickable, since the Compose accessibility delegate reports it as not clickable, so it does
   * not collide with a clickable wrapper even when it is long-clickable.
   */
  @Test
  fun ignoresSelectedTabAsTapClickable() {
    assertTrue(DuplicateClickableBoundsCheck.check(context(clickableBoxAroundTab("OnClick", selected = "true"))).isEmpty())
    assertTrue(DuplicateClickableBoundsCheck.check(context(clickableBoxAroundTab("OnClick,OnLongClick", selected = "true"))).isEmpty())
    assertEquals(1, DuplicateClickableBoundsCheck.check(context(clickableBoxAroundTab("OnClick", selected = "false"))).size)
  }

  /** Verifies that a disabled control still counts, since ATF does not check `isEnabled`. */
  @Test
  fun reportsDisabledDuplicateLikeAtf() {
    val rect = bounds(100, 100, 500, 250)
    val disabled = node("Button", rect, semantics = mapOf("text" to "Disabled", "actions" to "OnClick", "disabled" to "true"))
    val wrapper = node("Box", rect, semantics = mapOf("actions" to "OnClick"), children = listOf(disabled))

    assertEquals(1, DuplicateClickableBoundsCheck.check(context(wrapper)).size)
  }

  /** Verifies that two items only collide when both are clickable or both are long-clickable, as ATF groups them. */
  @Test
  fun groupsByBoundsAndActionType() {
    val rect = bounds(100, 100, 500, 250)
    val longClickChild = node("Button", rect, semantics = mapOf("text" to "Hold", "actions" to "OnLongClick"))
    val mixed = node("Box", rect, semantics = mapOf("actions" to "OnClick"), children = listOf(longClickChild))
    assertTrue(DuplicateClickableBoundsCheck.check(context(mixed)).isEmpty())

    val bothLong = node("Box", rect, semantics = mapOf("actions" to "OnLongClick"), children = listOf(longClickChild))
    assertEquals(1, DuplicateClickableBoundsCheck.check(context(bothLong)).size)
  }

  /** Verifies that `importantForAccessibility="no"` / `"noHideDescendants"` views are ignored. */
  @Test
  fun ignoresUnimportantForAccessibilityViews() {
    val rect2 = bounds(100, 300, 500, 450)
    val unimportantScrim =
      node(
        "android.view.View",
        rect2,
        semantics = mapOf("accessibilityClassName" to "android.view.View", "clickable" to "true", "importantForAccessibility" to "no"),
        children = emptyList(),
      )
    val xmlButton =
      node(
        "android.widget.Button",
        rect2,
        semantics = mapOf("accessibilityClassName" to "android.widget.Button", "text" to "OK", "clickable" to "true"),
        children = emptyList(),
      )
    val hiddenSubtree =
      node(
        "android.widget.FrameLayout",
        rect2,
        semantics = mapOf("importantForAccessibility" to "noHideDescendants"),
        children = listOf(node("android.widget.Button", rect2, semantics = mapOf("clickable" to "true"), children = emptyList())),
      )
    val frame =
      node(
        "android.widget.FrameLayout",
        bounds(0, 0, 1080, 600),
        children = listOf(unimportantScrim, xmlButton, hiddenSubtree),
      )

    assertTrue(DuplicateClickableBoundsCheck.check(context(frame)).isEmpty())
  }

  /** Verifies that a Material `TextField` wrapping an inner `BasicTextField` does not self-report. */
  @Test
  fun ignoresTextFieldWrappingInnerBasicTextField() {
    val rect = bounds(100, 100, 800, 240)
    val textField =
      node(
        "OutlinedTextField",
        rect,
        children = listOf(node("BasicTextField", rect, semantics = mapOf("actions" to "SetText,OnClick"))),
      )

    assertTrue(DuplicateClickableBoundsCheck.check(context(textField)).isEmpty())
  }

  /** Verifies that a compact control is compared by its exported touch area, so an enclosing 48dp clickable with that area is caught. */
  @Test
  fun comparesComposeTouchBounds() {
    // 84px (32dp at 420dpi) tall Button whose touch area Compose grows to 126px (48dp: y = 79..205).
    val compactButton =
      node("Button", bounds(100, 100, 400, 184), semantics = mapOf("actions" to "OnClick"), touchBounds = bounds(100, 79, 400, 205))
    val enclosing48dpBox =
      node("Box", bounds(100, 79, 400, 205), semantics = mapOf("actions" to "OnClick"), children = listOf(compactButton))
    val sameVisualBounds =
      node("Box", bounds(100, 100, 400, 184), semantics = mapOf("actions" to "OnClick"), children = listOf(compactButton))

    assertEquals(UiCheckBounds(100, 79, 400, 205), DuplicateClickableBoundsCheck.check(context(enclosing48dpBox)).single().viewBounds)
    assertTrue(DuplicateClickableBoundsCheck.check(context(sameVisualBounds)).isEmpty())
  }

  /** Verifies that duplicates scrolled completely outside a scroll container's viewport are ignored. */
  @Test
  fun ignoresDuplicatesClippedOutsideScrollContainerViewport() {
    val offscreen = bounds(100, 900, 500, 1026)
    val offscreenPair = node("Box", offscreen, semantics = mapOf("actions" to "OnClick"), children = listOf(button("Hidden", offscreen)))
    val lazyCol =
      node(
        "LazyColumn",
        bounds(0, 0, 1080, 600),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(offscreenPair),
      )

    assertTrue(DuplicateClickableBoundsCheck.check(context(lazyCol)).isEmpty())
  }

  /** Verifies that partially visible items are compared by their part inside the scroll viewport. */
  @Test
  fun comparesPartiallyVisibleItemsByVisibleArea() {
    val tallPair =
      node(
        "Box",
        bounds(100, 500, 500, 900),
        semantics = mapOf("actions" to "OnClick"),
        children = listOf(button("Taller", bounds(100, 500, 500, 1000))),
      )
    val lazyCol =
      node(
        "LazyColumn",
        bounds(0, 0, 1080, 600),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(tallPair),
      )

    assertEquals(UiCheckBounds(100, 500, 500, 600), DuplicateClickableBoundsCheck.check(context(lazyCol)).single().viewBounds)
  }

  /** Verifies classic XML `CheckBox` and clickable `TextView` sharing bounds are reported. */
  @Test
  fun reportsDuplicateClassicXmlCheckBoxAndClickableTextView() {
    val rect = bounds(100, 100, 500, 226)
    val xmlCheckBox =
      node(
        "android.widget.CheckBox",
        rect,
        semantics = mapOf("accessibilityClassName" to "android.widget.CheckBox", "text" to "Agree", "clickable" to "true"),
        children = emptyList(),
      )
    val clickableTextView =
      node(
        "android.widget.TextView",
        rect,
        semantics = mapOf("accessibilityClassName" to "android.widget.TextView", "text" to "Agree", "clickable" to "true"),
        children = emptyList(),
      )
    val frame = node("android.widget.FrameLayout", bounds(0, 0, 1080, 400), children = listOf(xmlCheckBox, clickableTextView))

    assertEquals(1, DuplicateClickableBoundsCheck.check(context(frame)).size)
  }

  /** Verifies that a passive Compose toggle (`onCheckedChange = null`) inside a toggleable row is not a second clickable. */
  @Test
  fun ignoresPassiveComposeToggleInsideToggleableRow() {
    val rowBounds = bounds(100, 300, 500, 426)
    val toggleableRowWithPassiveCheckbox =
      node(
        "Row",
        rowBounds,
        semantics = mapOf("role" to "Checkbox", "actions" to "OnClick", "toggleableState" to "On"),
        children = listOf(node("Checkbox", rowBounds, semantics = mapOf("toggleableState" to "On"))),
      )
    val col =
      node(
        "Column",
        bounds(0, 0, 1080, 600),
        children = listOf(toggleableRowWithPassiveCheckbox),
      )

    assertTrue(DuplicateClickableBoundsCheck.check(context(col)).isEmpty())
  }

  /**
   * Verifies that a full-bleed `Button` inside a clickable `Card` and duplicate custom clickable `Row`s nested inside a clickable `Card`
   * are reported.
   */
  @Test
  fun reportsFullBleedButtonAndDuplicateClickableRowsInsideClickableCard() {
    val cardBounds = bounds(100, 100, 600, 300)
    val fullBleedButtonInClickableCard =
      node(
        "Card",
        cardBounds,
        children =
          listOf(
            node(
              "Surface",
              cardBounds,
              semantics = mapOf("actions" to "OnClick"),
              children = listOf(button("FullBleed", cardBounds)),
            )
          ),
      )

    val rowBounds = bounds(120, 420, 580, 550)
    val duplicateRowsInClickableCard =
      node(
        "Card",
        bounds(100, 400, 600, 600),
        semantics = mapOf("actions" to "OnClick"),
        children =
          listOf(
            node(
              "Row",
              rowBounds,
              semantics = mapOf("actions" to "OnClick"),
              children =
                listOf(
                  node("Row", rowBounds, semantics = mapOf("actions" to "OnClick"), sourceLocation = ComponentSourceLocation("App.kt", 20))
                ),
            )
          ),
      )
    val col =
      node(
        "Column",
        bounds(0, 0, 1080, 800),
        children = listOf(fullBleedButtonInClickableCard, duplicateRowsInClickableCard),
      )

    assertEquals(2, DuplicateClickableBoundsCheck.check(context(col)).size)
  }

  /**
   * Verifies that a selectable `Row` exported twice (the `Row` call and its inner layout, with identical bounds, touch area and semantics)
   * counts as one clickable item, while a real duplicate next to it is still reported. Shape taken from a real `RadioButton` row export.
   */
  @Test
  fun ignoresExportedEchoOfSelectableRow() {
    val rowBounds = bounds(42, 273, 217, 336)
    val rowTouch = bounds(0, 242, 259, 368)
    val radioSemantics = mapOf("role" to "RadioButton", "selected" to "false", "actions" to "OnClick", "mergingSemantics" to "true")
    val echo = node("Row", rowBounds, semantics = radioSemantics, touchBounds = rowTouch, children = listOf(node("RadioButton", rowBounds)))
    val row = node("Row", rowBounds, semantics = radioSemantics, touchBounds = rowTouch, children = listOf(echo))
    val column = node("Column", bounds(0, 0, 1080, 800), children = listOf(row))

    assertTrue(DuplicateClickableBoundsCheck.check(context(column)).isEmpty())

    val withRealDuplicate =
      node(
        "Column",
        bounds(0, 0, 1080, 800),
        children = listOf(row.copy(children = listOf(echo, button("Other", rowTouch)))),
      )
    assertEquals(1, DuplicateClickableBoundsCheck.check(context(withRealDuplicate)).size)
  }

  /** Verifies that an invisible clickable child (`alpha="0"`) does not collide with a visible clickable parent at the same bounds. */
  @Test
  fun ignoresInvisibleClickableChild() {
    val rect = bounds(100, 100, 500, 250)
    val invisibleChild =
      node("Button", rect, semantics = mapOf("text" to "Hidden", "actions" to "OnClick"), modifiers = mapOf("alpha" to "0"))
    val parent = node("Box", rect, semantics = mapOf("actions" to "OnClick"), children = listOf(invisibleChild))

    assertTrue(DuplicateClickableBoundsCheck.check(context(parent)).isEmpty())
  }

  /** Wraps [child] in a clickable `RadioButton` row with the given bounds, touch area and semantics, inside a screen-sized `Column`. */
  private fun radioRowWith(
    child: ComponentTreeNode,
    rowBounds: ComponentBounds,
    rowTouch: ComponentBounds,
    semantics: Map<String, String>,
  ): ComponentTreeNode =
    node(
      "Column",
      bounds(0, 0, 1080, 800),
      children = listOf(node("Row", rowBounds, semantics = semantics, touchBounds = rowTouch, children = listOf(child))),
    )

  /**
   * Verifies that a child sharing the touch area is still a duplicate when it differs from an exported echo: other semantics, other bounds,
   * an app source location of its own, or a grandchild instead of a direct child.
   */
  @Test
  fun reportsNestedClickableThatIsNotAnExactEcho() {
    val rowBounds = bounds(42, 273, 217, 336)
    val rowTouch = bounds(0, 242, 259, 368)
    val semantics = mapOf("role" to "RadioButton", "selected" to "false", "actions" to "OnClick")
    val otherSemantics = node("Row", rowBounds, semantics = semantics + ("contentDescription" to "Other"), touchBounds = rowTouch)
    val otherBounds = node("Row", bounds(50, 280, 210, 330), semantics = semantics, touchBounds = rowTouch)
    val ownSource =
      node("Row", rowBounds, sourceLocation = ComponentSourceLocation("App.kt", 12), semantics = semantics, touchBounds = rowTouch)
    val grandchild = node("Box", rowBounds, children = listOf(node("Row", rowBounds, semantics = semantics, touchBounds = rowTouch)))

    assertEquals(1, DuplicateClickableBoundsCheck.check(context(radioRowWith(otherSemantics, rowBounds, rowTouch, semantics))).size)
    assertEquals(1, DuplicateClickableBoundsCheck.check(context(radioRowWith(otherBounds, rowBounds, rowTouch, semantics))).size)
    assertEquals(1, DuplicateClickableBoundsCheck.check(context(radioRowWith(ownSource, rowBounds, rowTouch, semantics))).size)
    assertEquals(1, DuplicateClickableBoundsCheck.check(context(radioRowWith(grandchild, rowBounds, rowTouch, semantics))).size)
  }

  /** Verifies that nested clickable Views with the same bounds and semantics are reported: Views never carry a source location. */
  @Test
  fun reportsNestedClickableViewsWithSameSemantics() {
    val frameBounds = bounds(100, 100, 500, 300)
    val semantics = mapOf("clickable" to "true", "accessibilityClassName" to "android.widget.FrameLayout")
    val inner = node("android.widget.FrameLayout", frameBounds, semantics = semantics)
    val outer = node("android.widget.FrameLayout", frameBounds, semantics = semantics, children = listOf(inner))
    val root = node("android.widget.LinearLayout", bounds(0, 0, 1080, 600), children = listOf(outer))

    assertEquals(1, DuplicateClickableBoundsCheck.check(context(root)).size)
  }
}
