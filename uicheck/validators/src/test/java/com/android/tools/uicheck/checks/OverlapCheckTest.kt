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
import com.android.tools.visuallint.VisualLintErrorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlapCheckTest {

  private val label = node("Text", bounds(0, 0, 200, 40), semantics = mapOf("text" to "Label"))

  /** Baseline (`OverlapAnalyzer`): verifies that text covered by at least 50% (inclusive) of a later sibling is reported. */
  @Test
  fun reportsTextCoveredBySiblingDrawnOnTop() {
    val exactHalfBox = node("Box", bounds(0, 0, 400, 100), children = listOf(label, node("Card", bounds(0, 0, 100, 40))))
    val issue = OverlapCheck.check(context(exactHalfBox)).single()

    assertEquals(VisualLintErrorType.OVERLAP, issue.errorType)
    assertEquals("Text is covered by Card", issue.message)

    val underHalfBox = node("Box", bounds(0, 0, 400, 100), children = listOf(label, node("Card", bounds(0, 0, 99, 40))))
    assertTrue(OverlapCheck.check(context(underHalfBox)).isEmpty())

    // Multi-root trees compare top-level roots in draw order too.
    assertEquals(
      listOf("Text is covered by Card"),
      OverlapCheck.check(context(label, node("Card", bounds(0, 0, 100, 40)))).map { it.message },
    )
  }

  /** Baseline (`OverlapAnalyzer`): verifies that a sibling placed earlier (drawn underneath) does not trigger an overlap finding. */
  @Test
  fun ignoresSiblingDrawnUnderneath() {
    val box = node("Box", bounds(0, 0, 400, 100), children = listOf(node("Card", bounds(0, 0, 200, 40)), label))

    assertTrue(OverlapCheck.check(context(box)).isEmpty())
  }

  /** Baseline (`OverlapAnalyzer`): verifies that `Modifier.shadow` on an earlier Compose sibling does not reorder Compose draw order. */
  @Test
  fun ignoresComposeShadowElevationForSiblingOrder() {
    val shadowedCard = node("Card", bounds(0, 0, 200, 40), modifiers = mapOf("shadow" to "elevation=8.0.dp"))
    val textAfterShadowedCard = node("Box", bounds(0, 0, 400, 100), children = listOf(shadowedCard, label))

    assertTrue(OverlapCheck.check(context(textAfterShadowedCard)).isEmpty())
  }

  /**
   * Baseline (`OverlapAnalyzer`): verifies that Compose `Modifier.zIndex()` reorders siblings (including `Card` -> `Surface` -> `Box`
   * wrapper delegates, negative `zIndex`, and flattened wrapper `zIndex`) without leaking a child's `zIndex` outside its parent layout or
   * container.
   */
  @Test
  fun respectsComposeZIndexForSiblingOrder() {
    // Real Material Card(Modifier.size(...).zIndex(1f)) shape: Card -> Surface -> Box carries background, clip, and zIndex.
    val elevatedCardBox =
      node(
        "Box",
        bounds(0, 0, 200, 40),
        modifiers = mapOf("background" to "#FFE1E2ED", "clip" to "true", "zIndex" to "1.0"),
      )
    val elevatedCard =
      node("Card", bounds(0, 0, 200, 40), children = listOf(node("Surface", bounds(0, 0, 200, 40), children = listOf(elevatedCardBox))))
    assertEquals(
      listOf("Text is covered by Card"),
      OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(elevatedCard, label)))).map { it.message },
    )

    val elevatedText = node("Text", bounds(0, 0, 200, 40), semantics = mapOf("text" to "Top"), modifiers = mapOf("zIndex" to "1.0"))
    val card = node("Card", bounds(0, 0, 200, 40))
    assertTrue(OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(elevatedText, card)))).isEmpty())

    val loweredCard = node("Card", bounds(0, 0, 200, 40), modifiers = mapOf("zIndex" to "-1.0"))
    assertTrue(OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, loweredCard)))).isEmpty())

    // Wrapper zIndex lifts flattened children above later siblings, whereas child zIndex stays scoped to its parent (even when same-sized).
    val badge = node("Image", bounds(0, 0, 200, 40), semantics = mapOf("contentDescription" to "Badge"))
    val elevatedRow = node("Row", bounds(0, 0, 400, 100), modifiers = mapOf("zIndex" to "1.0"), children = listOf(badge))
    assertEquals(
      listOf("Text is covered by Image"),
      OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(elevatedRow, label)))).map { it.message },
    )

    val elevatedBadge =
      node("Image", bounds(0, 0, 200, 40), modifiers = mapOf("zIndex" to "1.0"), semantics = mapOf("contentDescription" to "Badge"))
    val shrinkWrappedRow = node("Row", bounds(0, 0, 200, 40), children = listOf(elevatedBadge))
    assertTrue(OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(shrinkWrappedRow, label)))).isEmpty())

    // A Card without zIndex (or a semantics/multi-child/different-bounds container) never inherits a child's zIndex.
    val unElevatedCardBox =
      node("Box", bounds(0, 0, 200, 40), modifiers = mapOf("background" to "#FFE1E2ED", "clip" to "true"), children = listOf(elevatedBadge))
    val cardAroundElevatedChild =
      node("Card", bounds(0, 0, 200, 40), children = listOf(node("Surface", bounds(0, 0, 200, 40), children = listOf(unElevatedCardBox))))
    val semanticsContainer =
      node("ListItem", bounds(0, 0, 200, 40), semantics = mapOf("mergingSemantics" to "true"), children = listOf(elevatedBadge))
    val modifierContainer =
      node("ListItem", bounds(0, 0, 200, 40), modifiers = mapOf("background" to "#FFE1E2ED"), children = listOf(elevatedBadge))
    val twoChildWrapper = node("ListItem", bounds(0, 0, 200, 40), children = listOf(elevatedBadge, badge))
    val smallerElevatedBadge =
      node("Image", bounds(0, 0, 100, 40), modifiers = mapOf("zIndex" to "1.0"), semantics = mapOf("contentDescription" to "Small"))
    val largerWrapper = node("ListItem", bounds(0, 0, 200, 40), children = listOf(smallerElevatedBadge))
    assertTrue(
      OverlapCheck.check(
          context(
            node(
              "Box",
              bounds(0, 0, 400, 100),
              children = listOf(cardAroundElevatedChild, semanticsContainer, modifierContainer, twoChildWrapper, largerWrapper, label),
            )
          )
        )
        .isEmpty()
    )

    val nanZCard = node("Card", bounds(0, 0, 200, 40), modifiers = mapOf("zIndex" to "NaN"))
    assertTrue(OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(nanZCard, label)))).isEmpty())
  }

  /** Baseline (`OverlapAnalyzer`): verifies that only Compose `Button`-role siblings covering text are ignored, not other controls. */
  @Test
  fun ignoresOnlyButtonRoleDrawnOnTopOfText() {
    val button = node("Button", bounds(0, 0, 200, 40), semantics = mapOf("role" to "Button"))
    val checkbox = node("Checkbox", bounds(0, 0, 200, 40), semantics = mapOf("role" to "Checkbox"))

    assertTrue(OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, button)))).isEmpty())
    assertEquals(
      listOf("Text is covered by Checkbox"),
      OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, checkbox)))).map { it.message },
    )
  }

  /**
   * Verifies that a Material `Button` whose `Button` role sits on an inner same-bounds `Surface`/`Box` is skipped, while a painted
   * container wrapping a full-size `Button` is still reported as an occluder.
   */
  @Test
  fun ignoresMaterialButtonWithRoleOnInnerChild() {
    val inner =
      node(
        "Box",
        bounds(0, 0, 200, 40),
        modifiers = mapOf("background" to "#FF4B5D8B"),
        semantics = mapOf("role" to "Button", "actions" to "OnClick"),
      )
    val button = node("Button", bounds(0, 0, 200, 40), children = listOf(node("Surface", bounds(0, 0, 200, 40), children = listOf(inner))))

    assertTrue(OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, button)))).isEmpty())

    val paintedBoxWithButton = node("Box", bounds(0, 0, 200, 40), modifiers = mapOf("background" to "#FFFF0000"), children = listOf(button))
    assertEquals(
      listOf("Text is covered by Box"),
      OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, paintedBoxWithButton)))).map { it.message },
    )

    val cardBox = node("Box", bounds(0, 0, 200, 40), modifiers = mapOf("background" to "#FFE1E2ED"), children = listOf(button))
    val cardWithButton =
      node("Card", bounds(0, 0, 200, 40), children = listOf(node("Surface", bounds(0, 0, 200, 40), children = listOf(cardBox))))
    assertEquals(
      listOf("Text is covered by Card"),
      OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, cardWithButton)))).map { it.message },
    )

    val smallButton = node("Button", bounds(150, 0, 200, 40), semantics = mapOf("role" to "Button"))
    val listItemWithSmallButton = node("ListItem", bounds(0, 0, 200, 40), children = listOf(smallButton))
    assertEquals(
      listOf("Text is covered by ListItem"),
      OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, listItemWithSmallButton)))).map {
        it.message
      },
    )

    val hiddenButton = node("Button", bounds(0, 0, 200, 40), modifiers = mapOf("alpha" to "0.0"), semantics = mapOf("role" to "Button"))
    val listItemWithHiddenButton = node("ListItem", bounds(0, 0, 200, 40), children = listOf(hiddenButton))
    assertEquals(
      listOf("Text is covered by ListItem"),
      OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, listItemWithHiddenButton)))).map {
        it.message
      },
    )
  }

  /**
   * Verifies that nodes inside transparent layout containers are compared as siblings, like Compose's accessibility tree, on both the
   * occluder side and the text side.
   */
  @Test
  fun comparesNodesInsideTransparentLayoutsAsSiblings() {
    val badge = node("Image", bounds(0, 0, 200, 40), semantics = mapOf("contentDescription" to "Badge"))
    val occluderInRow =
      node("Box", bounds(0, 0, 400, 100), children = listOf(label, node("Row", bounds(0, 0, 400, 100), children = listOf(badge))))
    assertEquals(listOf("Text is covered by Image"), OverlapCheck.check(context(occluderInRow)).map { it.message })

    val occluderInBoxWithConstraints =
      node(
        "Box",
        bounds(0, 0, 400, 100),
        children = listOf(label, node("BoxWithConstraints", bounds(0, 0, 400, 100), children = listOf(badge))),
      )
    assertEquals(listOf("Text is covered by Image"), OverlapCheck.check(context(occluderInBoxWithConstraints)).map { it.message })

    val textInColumn = node("Column", bounds(0, 0, 400, 100), children = listOf(label))
    val cover = node("Image", bounds(0, 0, 400, 100), semantics = mapOf("contentDescription" to "Cover"))
    val textSide = node("Box", bounds(0, 0, 400, 100), children = listOf(textInColumn, cover))
    assertEquals(listOf("Text is covered by Image"), OverlapCheck.check(context(textSide)).map { it.message })

    // A layout container with semantics (such as a clickable Row) stays in the accessibility tree, so its child is not lifted.
    val textInClickableRow = node("Row", bounds(0, 0, 400, 100), semantics = mapOf("actions" to "OnClick"), children = listOf(label))
    assertTrue(OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(textInClickableRow, cover)))).isEmpty())
  }

  /**
   * Verifies the real exported `LazyColumn` shape, where the outer node has no metadata and the scroll semantics sit on an inner
   * `LazySaveableStateHolderProvider`: the list is not flattened, so neither it nor its inner nodes cover an earlier sibling `Text`, its
   * items are not compared with the list's siblings, and overlapping items inside the list are still reported.
   */
  @Test
  fun keepsRealLazyColumnShapeAsTransparentScrollNode() {
    val listArea = bounds(0, 0, 400, 400)
    assertTrue(OverlapCheck.check(context(node("Box", listArea, children = listOf(label, realLazyColumn(listArea))))).isEmpty())

    val cover = node("Image", listArea, semantics = mapOf("contentDescription" to "Cover"))
    val labelInList = realLazyColumn(listArea, listOf(label))
    assertTrue(OverlapCheck.check(context(node("Box", listArea, children = listOf(labelInList, cover)))).isEmpty())

    val item = node("Text", bounds(0, 200, 200, 240), semantics = mapOf("text" to "Item"))
    val itemCover = node("Card", bounds(0, 200, 200, 240))
    assertEquals(
      listOf("Text is covered by Card"),
      OverlapCheck.check(context(node("Box", listArea, children = listOf(realLazyColumn(listArea, listOf(item, itemCover)))))).map {
        it.message
      },
    )

    // When Modifier.background(...) is set on a real LazyColumn, it sits on the inner LazySaveableStateHolderProvider.
    val paintedLazyColumn = realLazyColumn(listArea, extraModifiers = mapOf("background" to "#FFFFFFFF"))
    assertEquals(
      listOf("Text is covered by LazyColumn"),
      OverlapCheck.check(context(node("Box", listArea, children = listOf(label, paintedLazyColumn)))).map { it.message },
    )
  }

  /**
   * Builds a `LazyColumn` at [area] holding [items], with the node chain `standalone-render` exports for a real Compose list: no metadata
   * on the outer nodes, and the scroll semantics on two nested `LazySaveableStateHolderProvider` nodes.
   */
  private fun realLazyColumn(
    area: ComponentBounds,
    items: List<ComponentTreeNode> = emptyList(),
    extraModifiers: Map<String, String> = emptyMap(),
  ): ComponentTreeNode {
    val scrollSemantics = mapOf("actions" to "ScrollToIndex, ScrollBy")
    val scrollModifiers = mapOf("clip" to "true", "scroll" to "true") + extraModifiers
    val innerHolder =
      node("LazySaveableStateHolderProvider", area, semantics = scrollSemantics, modifiers = scrollModifiers, children = items)
    val outerHolder =
      node(
        "LazySaveableStateHolderProvider",
        area,
        semantics = scrollSemantics,
        modifiers = scrollModifiers,
        children = listOf(innerHolder),
      )
    val lazyLayout = node("LazyLayout", area, children = listOf(outerHolder))
    return node("LazyColumn", area, children = listOf(node("LazyList", area, children = listOf(lazyLayout))))
  }

  /** Verifies that both component names are HTML-escaped once in the description, while the plain-text message keeps them as is. */
  @Test
  fun escapesNamesInDescription() {
    val text = node("Text", bounds(0, 0, 200, 40), semantics = mapOf("text" to "Label", "id" to "<i>&t"))
    val card = node("Card", bounds(0, 0, 200, 40), semantics = mapOf("id" to "<b>&id"))
    val issue = OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(text, card)))).single()

    val description = issue.description.orEmpty()
    assertTrue(description, description.contains("&lt;i>&amp;t"))
    assertTrue(description, description.contains("&lt;b>&amp;id"))
    assertFalse(description, description.contains("<i>") || description.contains("<b>"))
    assertTrue(issue.message, issue.message.contains("<i>&t") && issue.message.contains("<b>&id"))
  }

  /** Verifies that pairs behind or straddling an outer bottom bar compare only the visible portion above the bar. */
  @Test
  fun skipsSiblingsHiddenBehindBottomBar() {
    // The NavigationBar starts at y = 880, so a pair at y = 900 is drawn behind it and only the bottom bar clip hides it.
    assertTrue(OverlapCheck.check(context(listAboveBottomBar(pairTop = 900), screenWidthPx = 400, screenHeightPx = 1000)).isEmpty())
    assertEquals(
      listOf("Text is covered by Card"),
      OverlapCheck.check(context(listAboveBottomBar(pairTop = 800), screenWidthPx = 400, screenHeightPx = 1000)).map { it.message },
    )

    // Text (840..940) has y = 840..880 (40px) visible above the bar: Card at 875..940 covers 5px (12.5% < 50%), while Card at 840..880
    // covers all 40px (100% >= 50%) even though unclipped 40/100 would be 40%.
    val straddlingText = node("Text", bounds(0, 840, 200, 940), semantics = mapOf("text" to "Straddling"))
    val underHalfStraddle =
      node(
        "Box",
        bounds(0, 0, 400, 1000),
        children =
          listOf(
            realLazyColumn(bounds(0, 0, 400, 1000), listOf(straddlingText, node("Card", bounds(0, 875, 200, 940)))),
            node("NavigationBar", bounds(0, 880, 400, 1000)),
          ),
      )
    assertTrue(OverlapCheck.check(context(underHalfStraddle, screenWidthPx = 400, screenHeightPx = 1000)).isEmpty())

    val fullVisibleStraddle =
      node(
        "Box",
        bounds(0, 0, 400, 1000),
        children =
          listOf(
            realLazyColumn(bounds(0, 0, 400, 1000), listOf(straddlingText, node("Card", bounds(0, 840, 200, 880)))),
            node("NavigationBar", bounds(0, 880, 400, 1000)),
          ),
      )
    assertEquals(
      listOf("Text is covered by Card"),
      OverlapCheck.check(context(fullVisibleStraddle, screenWidthPx = 400, screenHeightPx = 1000)).map { it.message },
    )
  }

  /** Builds a full-screen `LazyColumn` holding a covered `Text`/`Card` pair at [pairTop], with a `NavigationBar` drawn over y >= 880. */
  private fun listAboveBottomBar(pairTop: Int): ComponentTreeNode {
    val pair =
      node(
        "Box",
        bounds(0, pairTop, 400, pairTop + 40),
        children =
          listOf(
            node("Text", bounds(0, pairTop, 200, pairTop + 40), semantics = mapOf("text" to "Item")),
            node("Card", bounds(0, pairTop, 200, pairTop + 40)),
          ),
      )
    val list = realLazyColumn(bounds(0, 0, 400, 1000), listOf(pair))
    return node("Box", bounds(0, 0, 400, 1000), children = listOf(list, node("NavigationBar", bounds(0, 880, 400, 1000))))
  }

  /** Baseline (`OverlapAnalyzer`): verifies classic View `EditText`/`Button` (`TextView` subclasses) and `View.getElevation()` ordering. */
  @Test
  fun reportsXmlEditTextAndButtonCoveredByViewAndRespectsViewElevation() {
    val editText =
      node(
        "androidx.appcompat.widget.AppCompatEditText",
        bounds(21, 21, 1059, 139),
        semantics = mapOf("accessibilityClassName" to "android.widget.EditText"),
      )
    val button =
      node(
        "com.google.android.material.button.MaterialButton",
        bounds(0, 0, 1080, 126),
        semantics = mapOf("accessibilityClassName" to "android.widget.Button"),
      )
    val layout = node("androidx.constraintlayout.widget.ConstraintLayout", bounds(0, 0, 1080, 2400), children = listOf(editText, button))
    assertEquals(listOf("AppCompatEditText is covered by MaterialButton"), OverlapCheck.check(context(layout)).map { it.message })

    val customTextView =
      node(
        "com.example.CustomBadgeView",
        bounds(0, 0, 300, 100),
        semantics = mapOf("accessibilityClassName" to "android.widget.TextView"),
      )
    val coveringImage =
      node("android.widget.ImageView", bounds(0, 0, 300, 100), semantics = mapOf("accessibilityClassName" to "android.widget.ImageView"))
    val customLayout = node("android.widget.FrameLayout", bounds(0, 0, 1080, 2400), children = listOf(customTextView, coveringImage))
    assertEquals(listOf("CustomBadgeView is covered by ImageView"), OverlapCheck.check(context(customLayout)).map { it.message })

    val elevatedImage =
      node(
        "android.widget.ImageView",
        bounds(0, 0, 200, 200),
        semantics = mapOf("elevation" to "20.0", "accessibilityClassName" to "android.widget.ImageView"),
      )
    val textView =
      node(
        "android.widget.TextView",
        bounds(0, 0, 200, 200),
        semantics = mapOf("text" to "Text", "accessibilityClassName" to "android.widget.TextView"),
      )
    val elevLayout = node("android.widget.AbsoluteLayout", bounds(0, 0, 1080, 2400), children = listOf(elevatedImage, textView))
    assertEquals(listOf("TextView is covered by ImageView"), OverlapCheck.check(context(elevLayout)).map { it.message })

    // ImageButton is an icon/image button rather than text-bearing, so covering it does not report text overlap.
    val imageButton =
      node(
        "android.widget.ImageButton",
        bounds(0, 0, 200, 200),
        semantics = mapOf("accessibilityClassName" to "android.widget.ImageButton"),
      )
    val imgBtnLayout = node("android.widget.FrameLayout", bounds(0, 0, 1080, 2400), children = listOf(imageButton, coveringImage))
    assertTrue(OverlapCheck.check(context(imgBtnLayout)).isEmpty())

    // Elevated TextView at i = 0 renders above un-elevated ImageView at i = 1, so TextView is not obscured.
    val elevatedText =
      node(
        "android.widget.TextView",
        bounds(0, 0, 200, 200),
        semantics = mapOf("text" to "Top", "elevation" to "20.0", "accessibilityClassName" to "android.widget.TextView"),
      )
    val unElevatedImage =
      node("android.widget.ImageView", bounds(0, 0, 200, 200), semantics = mapOf("accessibilityClassName" to "android.widget.ImageView"))
    val topTextLayout = node("android.widget.FrameLayout", bounds(0, 0, 1080, 2400), children = listOf(elevatedText, unElevatedImage))
    assertTrue(OverlapCheck.check(context(topTextLayout)).isEmpty())

    // Classic XML siblings straddling a ScrollView's bottom edge compare unclipped View bounds (75% overlap vs 37.5% clipped).
    val straddlingXmlRow =
      node(
        "android.widget.FrameLayout",
        bounds(0, 460, 400, 560),
        children =
          listOf(
            node(
              "android.widget.TextView",
              bounds(0, 460, 200, 560),
              semantics = mapOf("accessibilityClassName" to "android.widget.TextView"),
            ),
            node(
              "android.widget.ImageView",
              bounds(0, 485, 200, 560),
              semantics = mapOf("accessibilityClassName" to "android.widget.ImageView"),
            ),
          ),
      )
    val xmlScrollView =
      node(
        "android.widget.ScrollView",
        bounds(0, 0, 400, 500),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(straddlingXmlRow),
      )
    assertEquals(listOf("TextView is covered by ImageView"), OverlapCheck.check(context(xmlScrollView)).map { it.message })
  }

  /**
   * Verifies that a Compose `Text` with `Modifier.padding` (whose exported `ComposeViewInfo` bounds are already inset inside padding, as in
   * `DefaultPreview_0_0.json` at 420dpi) is checked directly without double-subtracting `modifiers["padding"]`.
   */
  @Test
  fun reportsCoveredPaddedComposeTextWithoutDoubleStrippingBounds() {
    val paddedText =
      node(
        "Text",
        bounds(63, 126, 244, 189),
        semantics = mapOf("text" to "AllIssues"),
        modifiers = mapOf("padding" to "16.0.dp"),
      )
    val coveringCard = node("Card", bounds(63, 126, 244, 189))
    val column = node("Column", bounds(21, 84, 1059, 231), children = listOf(paddedText, coveringCard))

    assertEquals(
      listOf("Text is covered by Card"),
      OverlapCheck.check(context(column, screenWidthPx = 1080, screenHeightPx = 2400, densityDpi = 420)).map { it.message },
    )
  }

  /**
   * Component-Tree Extension Test: verifies that transparent Compose layout siblings (`Row`/`Box`/`LazyColumn` without painted background)
   * do not trigger false-positive overlap findings, whereas painted backgrounds still do.
   */
  @Test
  fun extensionIgnoresTransparentComposeLayoutSiblings() {
    val transparentRow =
      node(
        "Row",
        bounds(0, 0, 400, 40),
        modifiers = mapOf("background" to "#00000000"),
        children = listOf(node("IconButton", bounds(350, 0, 400, 40))),
      )
    val zeroAlphaWhiteBox = node("Box", bounds(0, 0, 200, 40), modifiers = mapOf("background" to "#00FFFFFF, shape=RoundedCornerShape"))
    val clickableBox = node("Box", bounds(0, 0, 200, 40), semantics = mapOf("actions" to "OnClick"))
    val lazyColumnOverlay = realLazyColumn(bounds(0, 0, 400, 100))
    val rowSiblingBox =
      node("Box", bounds(0, 0, 400, 100), children = listOf(label, transparentRow, zeroAlphaWhiteBox, clickableBox, lazyColumnOverlay))
    assertTrue(OverlapCheck.check(context(rowSiblingBox, densityDpi = 160)).isEmpty())

    val paintedBox = node("Box", bounds(0, 0, 200, 40), modifiers = mapOf("background" to "#FFFF0000", "padding" to "20.0.dp"))
    val paintedSiblingBox = node("Box", bounds(0, 0, 400, 100), children = listOf(label, paintedBox))
    assertEquals(listOf("Text is covered by Box"), OverlapCheck.check(context(paintedSiblingBox, densityDpi = 160)).map { it.message })

    // A transparent pure-layout container with semantics still reports opaque descendants inside its clip, while skipping Buttons,
    // invisible/clipped children, and un-backgrounded lazy containers.
    val badge = node("Image", bounds(0, 0, 200, 40), semantics = mapOf("contentDescription" to "Badge"))
    val taggedRow = node("Row", bounds(0, 0, 400, 100), semantics = mapOf("testTag" to "actions"), children = listOf(badge))
    assertEquals(
      listOf("Text is covered by Image"),
      OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, taggedRow)))).map { it.message },
    )

    val nestedClickableBox =
      node("Box", bounds(0, 0, 400, 100), semantics = mapOf("actions" to "OnClick"), children = listOf(node("Card", bounds(0, 0, 200, 40))))
    val nestedTaggedRow =
      node("Row", bounds(0, 0, 400, 100), semantics = mapOf("testTag" to "outer"), children = listOf(nestedClickableBox))
    assertEquals(
      listOf("Text is covered by Card"),
      OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, nestedTaggedRow)))).map { it.message },
    )

    val skippedDescendantsRow =
      node(
        "Row",
        bounds(0, 0, 400, 100),
        semantics = mapOf("testTag" to "filtered"),
        children =
          listOf(
            node("Button", bounds(0, 0, 200, 40), semantics = mapOf("role" to "Button")),
            node("Card", bounds(0, 0, 200, 40), modifiers = mapOf("alpha" to "0.0")),
            realLazyColumn(bounds(0, 0, 400, 100), listOf(node("Card", bounds(0, 0, 200, 40)))),
          ),
      )
    assertTrue(OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, skippedDescendantsRow)))).isEmpty())

    // Scrolled-off or straddling child in a transparent scrollable Column uses its viewport-clipped bounds against outer siblings,
    // whether the Column carries semantics (expanded via opaqueOccludersFor) or has no semantics (flattened in visibleInDrawOrder).
    val outsideScrollableColumn =
      node(
        "Column",
        bounds(250, 0, 400, 100),
        semantics = mapOf("testTag" to "clipped", "scrollAxis" to "vertical"),
        children = listOf(node("Card", bounds(0, 0, 200, 40))),
      )
    assertTrue(
      OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, outsideScrollableColumn)))).isEmpty()
    )

    // Card (0..200) straddles Column (150..400): only x = 150..200 (25% of label) is visible, so it stays below the 50% threshold.
    val straddlingUnderHalfColumn =
      node(
        "Column",
        bounds(150, 0, 400, 100),
        semantics = mapOf("testTag" to "straddleUnderHalf", "scrollAxis" to "vertical"),
        children = listOf(node("Card", bounds(0, 0, 200, 40))),
      )
    val flattenedDisabledScrollColumn =
      node(
        "Column",
        bounds(150, 0, 400, 100),
        modifiers = mapOf("clip" to "true", "scroll" to "true"),
        children = listOf(node("Card", bounds(0, 0, 200, 40))),
      )
    assertTrue(
      OverlapCheck.check(
          context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, straddlingUnderHalfColumn, flattenedDisabledScrollColumn)))
        )
        .isEmpty()
    )

    // Card (0..200) straddles Column (100..400): x = 100..200 (50% of label) is visible, so it meets the 50% threshold.
    val straddlingAtHalfColumn =
      node(
        "Column",
        bounds(100, 0, 400, 100),
        semantics = mapOf("testTag" to "straddleAtHalf", "scrollAxis" to "vertical"),
        children = listOf(node("Card", bounds(0, 0, 200, 40))),
      )
    assertEquals(
      listOf("Text is covered by Card"),
      OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, straddlingAtHalfColumn)))).map { it.message },
    )

    // Expanding pure layouts before Button-role checks keeps an opaque Card inside a tagged Box that also holds a same-bounds Button.
    val mixedCardAndButtonBox =
      node(
        "Box",
        bounds(0, 0, 200, 40),
        semantics = mapOf("testTag" to "mixed"),
        children =
          listOf(node("Card", bounds(0, 0, 200, 40)), node("Button", bounds(0, 0, 200, 40), semantics = mapOf("role" to "Button"))),
      )
    assertEquals(
      listOf("Text is covered by Card"),
      OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, mixedCardAndButtonBox)))).map { it.message },
    )

    // A pure layout carrying a non-Button role (e.g. Role.Image with Modifier.paint) is not skipped as transparent.
    val imageRoleBox = node("Box", bounds(0, 0, 200, 40), semantics = mapOf("role" to "Image"))
    assertEquals(
      listOf("Text is covered by Box"),
      OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, imageRoleBox)))).map { it.message },
    )
  }

  /** Verifies that scrolled-off and invisible siblings are skipped and non-finite View elevation tokens are safely ignored. */
  @Test
  fun skipsScrolledOffAndInvisibleSiblingsAndGuardsNonFiniteElevation() {
    val scrolledOffOverlay =
      node(
        "Box",
        bounds(0, 700, 400, 760),
        children =
          listOf(node("Text", bounds(0, 700, 200, 740), semantics = mapOf("text" to "Hidden")), node("Card", bounds(0, 700, 200, 740))),
      )
    // The pair is on screen (y = 700 on a 1000px screen) but below the list's 600px viewport, so only the viewport clip hides it.
    val list = realLazyColumn(bounds(0, 0, 400, 600), listOf(scrolledOffOverlay))
    assertTrue(OverlapCheck.check(context(list, screenWidthPx = 400, screenHeightPx = 1000)).isEmpty())

    val zeroAlphaCard = node("Card", bounds(0, 0, 200, 40), modifiers = mapOf("alpha" to "0.0"))
    assertTrue(OverlapCheck.check(context(node("Box", bounds(0, 0, 400, 100), children = listOf(label, zeroAlphaCard)))).isEmpty())

    val goneXmlImage =
      node(
        "android.widget.ImageView",
        bounds(0, 0, 200, 40),
        semantics = mapOf("visibility" to "GONE", "accessibilityClassName" to "android.widget.ImageView"),
      )
    val infElevatedImage = node("android.widget.ImageView", bounds(0, 0, 200, 40), semantics = mapOf("elevation" to "Infinity"))
    val xmlText =
      node("android.widget.TextView", bounds(0, 0, 200, 40), semantics = mapOf("accessibilityClassName" to "android.widget.TextView"))
    assertTrue(
      OverlapCheck.check(
          context(node("android.widget.FrameLayout", bounds(0, 0, 400, 100), children = listOf(infElevatedImage, xmlText, goneXmlImage)))
        )
        .isEmpty()
    )
  }
}
