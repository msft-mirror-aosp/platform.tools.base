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
import com.android.tools.visuallint.VisualLintErrorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakableTextPresentCheckTest {

  /** Runs [SpeakableTextPresentCheck] on [roots] with an optional [screenHeightPx]. */
  private fun check(vararg roots: ComponentTreeNode, screenHeightPx: Int = 2340) =
    SpeakableTextPresentCheck.check(context(*roots, screenHeightPx = screenHeightPx))

  /** Builds a clickable Compose node with `OnClick` plus optional [extra] semantics. */
  private fun clickable(
    name: String,
    b: ComponentBounds,
    vararg extra: Pair<String, String>,
    children: List<ComponentTreeNode> = emptyList(),
  ) = node(name, b, semantics = mapOf("actions" to "OnClick") + extra, children = children)

  /** Builds a classic Android `View` node with `accessibilityClassName` plus optional [extra] semantics. */
  private fun viewNode(
    className: String,
    b: ComponentBounds,
    vararg extra: Pair<String, String>,
    children: List<ComponentTreeNode> = emptyList(),
  ) = node(className, b, semantics = mapOf("accessibilityClassName" to className) + extra, children = children)

  /** Builds a clickable Compose `Button` at [b] containing a child `Text` with [label]. */
  private fun labeledButton(b: ComponentBounds, label: String = "Save") =
    clickable(
      "Button",
      b,
      children = listOf(node("Text", bounds(b.left + 20, b.top + 20, b.right - 20, b.bottom - 20), semantics = mapOf("text" to label))),
    )

  /** Builds a Compose Material `Button` at [b] whose clickable `Surface` `Box` has no content. */
  private fun materialButtonWithEmptyClickableBox(b: ComponentBounds) =
    node(
      "Button",
      b,
      children = listOf(node("Surface", b, children = listOf(clickable("Box", b, "role" to "Button")))),
    )

  /** Verifies that an unlabeled Compose `IconButton` reports the exact ATF message and description. */
  @Test
  fun reportsClickableItemWithoutLabel() {
    val issue = check(clickable("IconButton", bounds(100, 100, 300, 300))).single()

    assertEquals(VisualLintErrorType.ATF, issue.errorType)
    assertEquals("No speakable text present", issue.message)
    assertEquals(
      "This item may not have a label readable by screen readers.<br><br>Learn more at " +
        "<a href=\"https://support.google.com/accessibility/android/answer/7158690\">" +
        "https://support.google.com/accessibility/android/answer/7158690</a>",
      issue.description,
    )
  }

  /** Verifies that a classic Android `ImageButton` emits ATF's exact `"This item..."` description. */
  @Test
  fun reportsClassicImageButtonWithoutLabel() {
    val imageButton = viewNode("android.widget.ImageButton", bounds(100, 100, 226, 226), "clickable" to "true")

    val issue = check(imageButton).single()

    assertEquals("No speakable text present", issue.message)
    assertTrue(issue.description!!, issue.description!!.startsWith("This item may not have a label readable by screen readers."))
  }

  /** Verifies that disabled unlabeled View and Compose touch targets are still reported, matching ATF 4.1.1. */
  @Test
  fun reportsDisabledUnlabeledTargets() {
    val disabledXml = viewNode("android.widget.Button", bounds(0, 0, 240, 120), "clickable" to "true", "enabled" to "false")
    val disabledCompose = clickable("IconButton", bounds(0, 140, 120, 260), "role" to "Button", "disabled" to "true")

    assertEquals(2, check(disabledXml, disabledCompose).size)
  }

  /**
   * Verifies `progress` alone is not speakable text, and only standalone unlabeled Compose `role=Image` nodes are reported outside touch
   * targets (never XML `ImageView`, labeled/hidden images, or images inside clickable/merging nodes).
   */
  @Test
  fun reportsUnlabeledComposeImagesOnly() {
    val unlabeledImage = node("Image", bounds(0, 0, 100, 100), semantics = mapOf("role" to "Image"))
    val labeledImage = node("Image", bounds(0, 500, 100, 600), semantics = mapOf("role" to "Image", "contentDescription" to "Logo"))
    val hiddenImage = node("Image", bounds(0, 620, 100, 720), semantics = mapOf("role" to "Image", "importantForAccessibility" to "no"))
    val imageInCard =
      clickable(
        "Card",
        bounds(0, 740, 400, 900),
        children =
          listOf(
            node("Box", bounds(16, 760, 80, 824), semantics = mapOf("role" to "Image")),
            node("Text", bounds(96, 760, 300, 824), semantics = mapOf("text" to "Rate app")),
          ),
      )
    val imageInMergingRow =
      node(
        "Row",
        bounds(0, 920, 400, 1020),
        semantics = mapOf("mergingSemantics" to "true"),
        children =
          listOf(
            node(
              "Column",
              bounds(0, 920, 100, 1020),
              children = listOf(node("Image", bounds(0, 920, 100, 1020), semantics = mapOf("role" to "Image"))),
            ),
            node("Text", bounds(120, 920, 300, 1020), semantics = mapOf("text" to "Jane")),
          ),
      )
    val xmlImageView = viewNode("android.widget.ImageView", bounds(0, 120, 100, 220), "importantForAccessibility" to "yes")
    val progressOnly = clickable("Box", bounds(0, 240, 300, 360), "progress" to "current=0.5, range=0.0..1.0")

    val issues = check(unlabeledImage, labeledImage, hiddenImage, imageInCard, imageInMergingRow, xmlImageView, progressOnly)

    assertEquals(listOf(0, 240), issues.map { it.viewBounds?.top })
    assertEquals("Image", issues.first().viewClassName)
  }

  /** Verifies that hidden (`GONE`, zero-alpha, or merging `importantForAccessibility="no"`) child labels do not satisfy a touch target. */
  @Test
  fun reportsTargetWithHiddenChildLabels() {
    val goneText = viewNode("android.widget.TextView", bounds(120, 120, 320, 180), "text" to "Hidden", "visibility" to "GONE")
    val transparentText =
      node("Text", bounds(120, 120, 320, 180), semantics = mapOf("text" to "Invisible"), modifiers = mapOf("alpha" to "0.0"))
    val hiddenMerging =
      node(
        "Row",
        bounds(120, 120, 320, 180),
        semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true"),
        children = listOf(node("Text", bounds(120, 120, 320, 180), semantics = mapOf("text" to "Merged hidden"))),
      )
    val button = clickable("Button", bounds(100, 100, 400, 220), children = listOf(goneText, transparentText, hiddenMerging))

    assertEquals(1, check(button).size)
  }

  /** Verifies invisible, off-screen, scroll-clipped, non-clickable text-link, and scrollable-container nodes are skipped. */
  @Test
  fun ignoresInvisibleClippedAndScrollNodes() {
    val goneButton = viewNode("android.widget.Button", bounds(0, 500, 200, 600), "clickable" to "true", "visibility" to "GONE")
    val zeroAlphaIcon =
      node("IconButton", bounds(0, 620, 120, 740), semantics = mapOf("actions" to "OnClick"), modifiers = mapOf("alpha" to "0.0"))
    val offscreen = clickable("IconButton", bounds(0, 2400, 120, 2520))
    val scrollableClickable = clickable("Column", bounds(0, 0, 400, 200), "scrollAxis" to "vertical")
    val clippedInScroll =
      clickable(
        "Column",
        bounds(0, 0, 400, 200),
        "scrollAxis" to "vertical",
        children = listOf(clickable("IconButton", bounds(0, 220, 120, 340))),
      )
    val textWithLink =
      node(
        "Text",
        bounds(0, 400, 400, 460),
        semantics = mapOf("text" to "Read more"),
        children = listOf(clickable("Box", bounds(100, 400, 200, 460))),
      )
    val navBar = node("NavigationBar", bounds(0, 2100, 1080, 2340))
    val behindBottomBar =
      node(
        "Column",
        bounds(0, 0, 1080, 2340),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(clickable("IconButton", bounds(40, 2150, 160, 2270))),
      )

    assertTrue(check(goneButton, zeroAlphaIcon, offscreen, scrollableClickable, clippedInScroll, textWithLink).isEmpty())
    assertTrue(check(behindBottomBar, navBar, screenHeightPx = 2340).isEmpty())
  }

  /** Verifies same-bounds clickable delegates and overlapping same-bounds Compose siblings are reported at most once. */
  @Test
  fun deduplicatesSameBoundsComposeTargets() {
    val surface = clickable("Surface", bounds(100, 100, 132, 132), children = listOf(node("Icon", bounds(104, 104, 128, 128))))
    val button = clickable("Button", bounds(100, 100, 132, 132), children = listOf(surface))
    val labeledOuter =
      clickable(
        "Box",
        bounds(0, 200, 300, 300),
        children =
          listOf(clickable("Box", bounds(0, 200, 300, 300)), node("Text", bounds(20, 220, 200, 260), semantics = mapOf("text" to "Save"))),
      )
    val siblingA = clickable("Box", bounds(0, 400, 200, 500))
    val siblingB = clickable("Box", bounds(0, 400, 200, 500))

    assertEquals("Button", check(button).single().viewClassName)
    assertTrue(check(labeledOuter).isEmpty())
    assertEquals(1, check(siblingA, siblingB).size)
  }

  /** Verifies padding-collapsed Compose Material `Button` exemptions (width-only, height-only, empty `Surface`, `Box`, and `Row`). */
  @Test
  fun acceptsCollapsedMaterialButtons() {
    val directButton =
      clickable(
        "Button",
        bounds(42, 2121, 74, 2153),
        children =
          listOf(
            node("Surface", bounds(42, 2121, 74, 2153), children = listOf(node("Box", bounds(42, 2121, 74, 2153), children = emptyList())))
          ),
      )
    val rowZeroChild =
      clickable(
        "Button",
        bounds(0, 0, 120, 300),
        children =
          listOf(
            node(
              "Surface",
              bounds(0, 0, 120, 300),
              children = listOf(node("Row", bounds(0, 0, 120, 300), children = listOf(node("Text", bounds(0, 0, 0, 20))))),
            )
          ),
      )
    val emptySurface =
      node("Button", bounds(0, 0, 32, 32), children = listOf(clickable("Surface", bounds(0, 0, 32, 32), "role" to "Button")))
    val exactWidthBoundary = clickable("Button", bounds(0, 0, 126, 300), children = listOf(node("Surface", bounds(0, 0, 126, 300))))
    val exactHeightZeroChild =
      clickable(
        "Button",
        bounds(0, 0, 200, 42),
        children = listOf(node("Surface", bounds(0, 0, 200, 42), children = listOf(node("Text", bounds(20, 20, 100, 20))))),
      )

    val collapsedCases =
      listOf(
        directButton,
        emptySurface,
        exactWidthBoundary,
        exactHeightZeroChild,
        materialButtonWithEmptyClickableBox(bounds(0, 1554, 32, 1586)),
        materialButtonWithEmptyClickableBox(bounds(0, 0, 120, 300)),
        materialButtonWithEmptyClickableBox(bounds(0, 0, 600, 40)),
        rowZeroChild,
      )
    for (case in collapsedCases) {
      assertTrue(check(case).isEmpty())
    }
  }

  /** Verifies normal-sized `Button`s, `Button`s without `Surface`, small `IconButton`s, and small XML `Button`s are still reported. */
  @Test
  fun reportsNonCollapsedOrNonMaterialButtons() {
    val normalWithEmptyBox = materialButtonWithEmptyClickableBox(bounds(100, 100, 400, 240))
    val normalWithZeroText =
      clickable(
        "Button",
        bounds(100, 260, 400, 400),
        children = listOf(node("Surface", bounds(100, 260, 400, 400), children = listOf(node("Text", bounds(150, 280, 150, 320))))),
      )
    val buttonNoSurface = clickable("Button", bounds(0, 420, 32, 452))
    val smallIconButton =
      clickable(
        "IconButton",
        bounds(0, 470, 32, 502),
        children =
          listOf(node("Surface", bounds(0, 470, 32, 502), children = listOf(node("Box", bounds(0, 470, 32, 502), children = emptyList())))),
      )
    val smallXmlButton =
      viewNode(
        "android.widget.Button",
        bounds(0, 520, 32, 552),
        "clickable" to "true",
        children = listOf(node("com.example.Surface", bounds(0, 520, 32, 552))),
      )

    assertEquals(5, check(normalWithEmptyBox, normalWithZeroText, buttonNoSurface, smallIconButton, smallXmlButton).size)
  }

  /** Verifies speakable text, contentDescription, stateDescription, and self-describing control exclusions. */
  @Test
  fun acceptsLabeledAndSelfDescribingTargets() {
    val targets =
      listOf(
        labeledButton(bounds(0, 0, 300, 100), "Continue"),
        clickable("IconButton", bounds(0, 0, 126, 126), "contentDescription" to "Back"),
        clickable("IconButton", bounds(0, 0, 126, 126), "stateDescription" to "Expanded"),
        clickable("Box", bounds(0, 0, 126, 126), "toggleableState" to "On"),
        clickable("Box", bounds(0, 0, 126, 126), "selected" to "false"),
        node("OutlinedTextField", bounds(0, 0, 600, 140), semantics = mapOf("actions" to "OnClick, SetText")),
        viewNode("com.example.CustomEdit", bounds(0, 0, 600, 140), "clickable" to "true", "editable" to "true"),
        node(
          "com.example.CustomInput",
          bounds(0, 0, 600, 140),
          semantics = mapOf("accessibilityClassName" to "android.widget.EditText", "clickable" to "true"),
        ),
        node(
          "com.example.CustomToggle",
          bounds(0, 0, 240, 126),
          semantics = mapOf("accessibilityClassName" to "android.widget.ToggleButton", "clickable" to "true", "checkable" to "true"),
        ),
      )

    for (target in targets) {
      assertTrue(check(target).isEmpty())
    }
  }

  /** Verifies an uncheckable XML `Button` without text or contentDescription is reported. */
  @Test
  fun reportsUncheckableViewWithoutLabel() {
    val button = viewNode("android.widget.Button", bounds(0, 0, 240, 126), "clickable" to "true")

    assertEquals(1, check(button).size)
  }

  /** Verifies `importantForAccessibility="no"` / `"noHideDescendants"` skipping while descending through non-hiding containers. */
  @Test
  fun ignoresNotImportantAccessibilityNodes() {
    val unimportantButton =
      viewNode("android.widget.ImageButton", bounds(0, 0, 126, 126), "clickable" to "true", "importantForAccessibility" to "no")
    val hiddenSubtree =
      viewNode(
        "android.widget.FrameLayout",
        bounds(0, 140, 300, 280),
        "importantForAccessibility" to "noHideDescendants",
        children = listOf(viewNode("android.widget.ImageButton", bounds(16, 156, 142, 264), "clickable" to "true")),
      )
    val nonHidingParent =
      node(
        "Box",
        bounds(0, 300, 300, 420),
        semantics = mapOf("importantForAccessibility" to "no"),
        children = listOf(clickable("IconButton", bounds(16, 316, 142, 404))),
      )
    val hiddenComposeMerging =
      node(
        "Row",
        bounds(0, 440, 300, 560),
        semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true"),
        children = listOf(clickable("IconButton", bounds(10, 450, 110, 550))),
      )

    assertTrue(check(unimportantButton, hiddenSubtree, hiddenComposeMerging).isEmpty())
    assertEquals(1, check(nonHidingParent).size)
  }

  /** Verifies nested touch targets do not lend labels to unlabeled outer clickable containers and are checked independently. */
  @Test
  fun checksNestedTouchTargetsIndependently() {
    val accessibleImage = node("Icon", bounds(16, 24, 64, 72), semantics = mapOf("role" to "Image"))
    val labeledNested = clickable("IconButton", bounds(300, 16, 384, 80), "contentDescription" to "Delete")
    val unlabeledRow = clickable("Row", bounds(0, 0, 400, 96), children = listOf(accessibleImage, labeledNested))

    val unlabeledNested = clickable("IconButton", bounds(300, 136, 384, 200))
    val labeledCard =
      clickable(
        "Card",
        bounds(0, 120, 400, 220),
        children = listOf(node("Text", bounds(16, 140, 200, 190), semantics = mapOf("text" to "Item title")), unlabeledNested),
      )

    val rowIssue = check(unlabeledRow).single()
    assertEquals(0, rowIssue.viewBounds?.left)
    assertEquals(400, rowIssue.viewBounds?.right)

    val cardIssue = check(labeledCard).single()
    assertEquals(300, cardIssue.viewBounds?.left)
    assertEquals(384, cardIssue.viewBounds?.right)
  }

  /** Verifies clickable wrappers around labeled touch targets (including Material `Button`s) are skipped. */
  @Test
  fun skipsWrapperAroundNestedTouchTargets() {
    val wrapperAroundButton =
      clickable("Box", bounds(0, 0, 400, 128), "role" to "Button", children = listOf(labeledButton(bounds(20, 16, 380, 112))))
    val materialButtonWrapper =
      clickable(
        "Box",
        bounds(0, 1628, 454, 1754),
        "role" to "Button",
        children =
          listOf(
            node(
              "Button",
              bounds(0, 1639, 454, 1744),
              children =
                listOf(
                  node(
                    "Surface",
                    bounds(0, 1639, 454, 1744),
                    children =
                      listOf(
                        clickable(
                          "Box",
                          bounds(0, 1639, 454, 1744),
                          "role" to "Button",
                          children = listOf(node("Text", bounds(63, 1665, 391, 1718), semantics = mapOf("text" to "Duplicated clickable"))),
                        )
                      ),
                  )
                ),
            )
          ),
      )
    val wrapperAroundUnlabeled =
      clickable("Box", bounds(0, 144, 400, 302), children = listOf(clickable("IconButton", bounds(20, 160, 146, 286))))

    assertTrue(check(wrapperAroundButton, materialButtonWrapper).isEmpty())
    val innerIssue = check(wrapperAroundUnlabeled).single()
    assertEquals("IconButton", innerIssue.viewClassName)
    assertEquals(20, innerIssue.viewBounds?.left)
  }

  /** Verifies classic Views are evaluated independently even with same-bounds nested or overlapping touch targets, matching ATF 4.1.1. */
  @Test
  fun reportsSameBoundsClassicViewsSeparately() {
    val shared = bounds(0, 0, 200, 100)
    val nestedSameBounds =
      viewNode(
        "android.widget.FrameLayout",
        shared,
        "clickable" to "true",
        children =
          listOf(
            viewNode("android.widget.TextView", bounds(0, 0, 100, 100), "text" to "Title"),
            viewNode("android.widget.ImageButton", shared, "clickable" to "true"),
          ),
      )
    val overlapA = viewNode("android.widget.ImageButton", bounds(0, 120, 126, 246), "clickable" to "true")
    val overlapB = viewNode("android.widget.ImageButton", bounds(0, 120, 126, 246), "clickable" to "true")

    assertEquals("ImageButton", check(nestedSameBounds).single().viewClassName)
    assertEquals(2, check(overlapA, overlapB).size)
  }

  /** Verifies clickable wrappers ignore non-hiding unimportant containers, spacers, dividers, and unimportant decorative siblings. */
  @Test
  fun wrapperSkipsUnimportantAndSpacerNodes() {
    val unimportantContainer =
      clickable(
        "Box",
        bounds(0, 0, 400, 128),
        children =
          listOf(
            node(
              "Box",
              bounds(10, 10, 390, 118),
              semantics = mapOf("importantForAccessibility" to "no"),
              children = listOf(labeledButton(bounds(20, 16, 380, 112))),
            )
          ),
      )
    val importantInsideUnimportant =
      clickable(
        "Box",
        bounds(0, 140, 400, 268),
        children =
          listOf(
            labeledButton(bounds(20, 156, 200, 252)),
            node(
              "Box",
              bounds(220, 156, 380, 252),
              semantics = mapOf("importantForAccessibility" to "no"),
              children = listOf(node("Icon", bounds(240, 180, 300, 240), semantics = mapOf("role" to "Image"))),
            ),
          ),
      )
    val spacersAndDivider =
      clickable(
        "Box",
        bounds(0, 280, 400, 408),
        children =
          listOf(
            node("Spacer", bounds(0, 280, 16, 408)),
            node("HorizontalDivider", bounds(16, 280, 20, 408), semantics = mapOf("testTag" to "divider")),
            labeledButton(bounds(24, 296, 380, 392)),
          ),
      )
    val unimportantDecorative =
      clickable(
        "Box",
        bounds(0, 420, 400, 548),
        children =
          listOf(
            node("Icon", bounds(16, 440, 64, 488), semantics = mapOf("role" to "Image", "importantForAccessibility" to "no")),
            labeledButton(bounds(80, 436, 380, 532)),
          ),
      )
    val hiddenAndClippedSiblings =
      clickable(
        "Box",
        bounds(0, 560, 400, 688),
        children =
          listOf(
            viewNode("android.widget.TextView", bounds(10, 570, 100, 610), "text" to "Gone", "visibility" to "GONE"),
            node("Icon", bounds(10, 620, 58, 668), semantics = mapOf("role" to "Image"), modifiers = mapOf("alpha" to "0.0")),
            viewNode(
              "android.widget.FrameLayout",
              bounds(110, 570, 190, 670),
              "importantForAccessibility" to "noHideDescendants",
              children = listOf(viewNode("android.widget.ImageView", bounds(115, 575, 165, 625))),
            ),
            node(
              "Box",
              bounds(200, 570, 260, 670),
              semantics = mapOf("importantForAccessibility" to "no"),
              children =
                listOf(
                  node(
                    "Column",
                    bounds(200, 570, 260, 620),
                    modifiers = mapOf("scroll" to "true"),
                    children = listOf(node("Icon", bounds(200, 630, 248, 678), semantics = mapOf("role" to "Image"))),
                  )
                ),
            ),
            labeledButton(bounds(270, 576, 390, 672)),
          ),
      )
    val sameBoundsViewWrapper =
      clickable(
        "Box",
        bounds(0, 700, 400, 820),
        children =
          listOf(
            viewNode("android.widget.FrameLayout", bounds(0, 700, 400, 820), children = listOf(labeledButton(bounds(0, 700, 400, 820))))
          ),
      )

    assertTrue(check(unimportantContainer).isEmpty())
    assertTrue(check(spacersAndDivider).isEmpty())
    assertTrue(check(unimportantDecorative).isEmpty())
    assertTrue(check(hiddenAndClippedSiblings).isEmpty())
    assertTrue(check(sameBoundsViewWrapper).isEmpty())
    assertEquals(1, check(importantInsideUnimportant).size)
  }

  /**
   * Verifies clickable empty `Text`, unimportant child labels, and collapsed Material buttons with non-zero vs zero-size `Surface`
   * children.
   */
  @Test
  fun reportsClickableEmptyTextAndCollapsedIcon() {
    val clickableEmptyText = clickable("Text", bounds(0, 0, 200, 80))
    val unimportantChildLabel =
      clickable(
        "IconButton",
        bounds(0, 100, 140, 240),
        children =
          listOf(node("Text", bounds(10, 110, 130, 230), semantics = mapOf("text" to "Close", "importantForAccessibility" to "no"))),
      )
    val collapsedWithIcon =
      node(
        "Button",
        bounds(0, 260, 120, 340),
        children =
          listOf(
            clickable("Surface", bounds(0, 260, 120, 340), "role" to "Button", children = listOf(node("Icon", bounds(36, 276, 84, 324))))
          ),
      )
    val collapsedZeroSurfaceChild =
      node(
        "Button",
        bounds(0, 360, 120, 440),
        children =
          listOf(
            clickable("Surface", bounds(0, 360, 120, 440), "role" to "Button", children = listOf(node("Text", bounds(60, 400, 60, 400))))
          ),
      )

    assertEquals(1, check(clickableEmptyText).size)
    assertEquals(1, check(unimportantChildLabel).size)
    assertEquals(1, check(collapsedWithIcon).size)
    assertTrue(check(collapsedZeroSurfaceChild).isEmpty())
  }

  /** Verifies covered unlabeled siblings, `parameters`-only nodes, and unlabeled `Role.Tab` (selected and unselected). */
  @Test
  fun handlesCoveredSiblingParamsAndTabs() {
    val coveredUnlabeled = clickable("Box", bounds(0, 0, 200, 100))
    val topLabeled = clickable("Button", bounds(0, 0, 200, 100), "text" to "Submit")
    val paramButton =
      node("Button", bounds(0, 120, 300, 220), semantics = mapOf("actions" to "OnClick"), parameters = mapOf("text" to "OK"))
    val paramIcon =
      node(
        "IconButton",
        bounds(0, 240, 126, 366),
        semantics = mapOf("actions" to "OnClick"),
        parameters = mapOf("contentDescription" to "X"),
      )
    val unselectedTab = clickable("Tab", bounds(0, 380, 200, 480), "role" to "Tab", "selected" to "false")
    val selectedTab = clickable("Tab", bounds(220, 380, 420, 480), "role" to "Tab", "selected" to "true", "mergingSemantics" to "true")
    val passiveTab = node("Tab", bounds(440, 380, 640, 480), semantics = mapOf("role" to "Tab", "selected" to "true"))
    val rowWithPassiveRadio =
      clickable(
        "Row",
        bounds(660, 380, 960, 480),
        children =
          listOf(
            node(
              "RadioButton",
              bounds(670, 390, 750, 470),
              semantics = mapOf("role" to "RadioButton", "selected" to "true"),
              children = listOf(node("Text", bounds(760, 400, 920, 460), semantics = mapOf("text" to "Small"))),
            )
          ),
      )

    assertTrue(check(coveredUnlabeled, topLabeled).isEmpty())
    assertTrue(check(passiveTab, rowWithPassiveRadio).isEmpty())
    assertEquals(4, check(paramButton, paramIcon, unselectedTab, selectedTab).size)
  }

  /** Verifies enclosing touch-target and merging state resets across classic `View` boundaries hosting Compose nodes. */
  @Test
  fun resetsComposeStateAcrossViewBoundaries() {
    val viewHostingImage =
      viewNode(
        "android.widget.FrameLayout",
        bounds(0, 0, 300, 200),
        "clickable" to "true",
        "contentDescription" to "Host",
        children = listOf(node("Image", bounds(10, 10, 110, 110), semantics = mapOf("role" to "Image"))),
      )
    val viewHostingUnlabeledButton =
      viewNode(
        "android.widget.FrameLayout",
        bounds(0, 220, 300, 320),
        "clickable" to "true",
        "contentDescription" to "Host",
        children = listOf(clickable("Button", bounds(0, 220, 300, 320))),
      )
    val viewHostingIconAndButton =
      viewNode(
        "android.widget.FrameLayout",
        bounds(0, 340, 300, 440),
        "clickable" to "true",
        children =
          listOf(
            viewNode("android.widget.ImageView", bounds(10, 350, 50, 390)),
            clickable("Button", bounds(0, 340, 300, 440), "text" to "Save"),
          ),
      )
    val mergingRowWithViewImage =
      node(
        "Row",
        bounds(0, 460, 300, 560),
        semantics = mapOf("mergingSemantics" to "true"),
        children =
          listOf(
            viewNode(
              "android.widget.FrameLayout",
              bounds(0, 460, 300, 560),
              children = listOf(node("Image", bounds(10, 470, 110, 550), semantics = mapOf("role" to "Image"))),
            )
          ),
      )
    val boxHostingIconAndViewButton =
      clickable(
        "Box",
        bounds(0, 580, 300, 680),
        children =
          listOf(
            node("Icon", bounds(10, 590, 50, 630), semantics = mapOf("role" to "Image")),
            viewNode("android.widget.Button", bounds(0, 580, 300, 680), "clickable" to "true", "text" to "Save"),
          ),
      )
    val boxHostingSameBoundsViewImageButton =
      clickable(
        "Box",
        bounds(0, 700, 300, 800),
        "contentDescription" to "Host",
        children = listOf(viewNode("android.widget.ImageButton", bounds(0, 700, 300, 800), "clickable" to "true")),
      )

    assertEquals("Image", check(viewHostingImage).single().viewClassName)
    assertEquals("Button", check(viewHostingUnlabeledButton).single().viewClassName)
    assertEquals("FrameLayout", check(viewHostingIconAndButton).single().viewClassName)
    assertEquals("Image", check(mergingRowWithViewImage).single().viewClassName)
    assertEquals("Box", check(boxHostingIconAndViewButton).single().viewClassName)
    assertEquals("ImageButton", check(boxHostingSameBoundsViewImageButton).single().viewClassName)
  }

  /** Verifies nested scrollable containers clip off-screen labels and nested touch targets inside a visible clickable container. */
  @Test
  fun ignoresScrollClippedLabelsAndTargets() {
    val clippedLabel =
      clickable(
        "Box",
        bounds(0, 0, 300, 200),
        children =
          listOf(
            node(
              "Column",
              bounds(0, 0, 300, 100),
              semantics = mapOf("scrollAxis" to "vertical"),
              children = listOf(node("Text", bounds(0, 150, 200, 190), semantics = mapOf("text" to "Hidden"))),
            )
          ),
      )
    val clippedNestedButton =
      clickable(
        "Box",
        bounds(0, 220, 300, 420),
        children =
          listOf(
            node(
              "Column",
              bounds(0, 220, 300, 320),
              semantics = mapOf("scrollAxis" to "vertical"),
              children = listOf(clickable("Button", bounds(0, 360, 200, 410), "text" to "Clipped")),
            )
          ),
      )

    val nestedScrollClippedLabel =
      clickable(
        "Box",
        bounds(0, 440, 300, 740),
        children =
          listOf(
            node(
              "Column",
              bounds(0, 440, 300, 540),
              semantics = mapOf("scrollAxis" to "vertical"),
              children =
                listOf(
                  node(
                    "Row",
                    bounds(0, 490, 300, 690),
                    semantics = mapOf("scrollAxis" to "horizontal"),
                    children =
                      listOf(
                        node(
                          "Box",
                          bounds(0, 490, 300, 690),
                          children = listOf(node("Text", bounds(20, 580, 200, 630), semantics = mapOf("text" to "Scrolled off"))),
                        )
                      ),
                  )
                ),
            )
          ),
      )

    assertEquals(1, check(clippedLabel).size)
    assertEquals(1, check(clippedNestedButton).size)
    assertEquals("Box", check(nestedScrollClippedLabel).single().viewClassName)
  }

  /**
   * Verifies partially visible labeled containers whose child `Text` sits past the outer screen edge or a bottom bar (even inside a nested
   * scrollable container) still find their label.
   */
  @Test
  fun acceptsPeekingLabeledControl() {
    val peekingButton =
      clickable(
        "Button",
        bounds(40, 2325, 400, 2430),
        children = listOf(node("Text", bounds(80, 2346, 360, 2399), semantics = mapOf("text" to "Continue"))),
      )
    val navBar = node("NavigationBar", bounds(0, 2100, 1080, 2340))
    val peekingCardWithNestedScroll =
      clickable(
        "Card",
        bounds(0, 2050, 1080, 2250),
        children =
          listOf(
            node(
              "Row",
              bounds(0, 2080, 1080, 2220),
              semantics = mapOf("scrollAxis" to "horizontal"),
              children = listOf(node("Text", bounds(40, 2120, 400, 2200), semantics = mapOf("text" to "Details"))),
            )
          ),
      )
    val outerScroll =
      node(
        "Column",
        bounds(0, 0, 1080, 2340),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(peekingCardWithNestedScroll),
      )

    assertTrue(check(peekingButton, screenHeightPx = 2340).isEmpty())
    assertTrue(check(outerScroll, navBar, screenHeightPx = 2340).isEmpty())
  }

  /** Verifies expanded `touchBounds` containment, `Compose -> View -> Compose` scope isolation, and selected `RadioButton` boundaries. */
  @Test
  fun keepsExpandedTouchBoundsAndRadioBounds() {
    val targetRect = bounds(10, 10, 34, 34)
    val coveringImage = node("Image", targetRect, semantics = mapOf("role" to "Image"))
    val singleEdgeProtrusions = listOf(bounds(0, 10, 34, 34), bounds(10, 0, 34, 34), bounds(10, 10, 48, 34), bounds(10, 10, 34, 48))

    val composeViewCompose =
      clickable(
        "Box",
        bounds(0, 100, 200, 200),
        children =
          listOf(
            node("Icon", bounds(10, 110, 50, 150), semantics = mapOf("role" to "Image")),
            viewNode(
              "android.widget.FrameLayout",
              bounds(0, 100, 200, 200),
              children = listOf(clickable("Button", bounds(0, 100, 200, 200), "text" to "Save")),
            ),
          ),
      )

    val rowWithSelectedRadio =
      clickable(
        "Row",
        bounds(0, 220, 400, 320),
        children =
          listOf(
            node("Icon", bounds(16, 240, 64, 288), semantics = mapOf("role" to "Image")),
            clickable("RadioButton", bounds(300, 236, 384, 304), "role" to "RadioButton", "selected" to "true"),
          ),
      )

    for (touch in singleEdgeProtrusions) {
      val expanded = clickable("IconButton", targetRect).copy(touchBounds = touch)
      assertEquals(2, check(expanded, coveringImage).size)
    }
    assertEquals("Box", check(composeViewCompose).single().viewClassName)
    assertEquals("Row", check(rowWithSelectedRadio).single().viewClassName)
  }

  /**
   * Verifies scrollable editable fields keep touch-target status so unlabeled outer containers cannot borrow their self-describing text.
   */
  @Test
  fun reportsScrollableEditableInContainer() {
    val scrollEditView = viewNode("android.widget.EditText", bounds(96, 16, 384, 184), "clickable" to "true", "scrollAxis" to "vertical")
    val viewContainer =
      viewNode(
        "android.widget.LinearLayout",
        bounds(0, 0, 400, 200),
        "clickable" to "true",
        children = listOf(viewNode("android.widget.ImageView", bounds(16, 16, 80, 80)), scrollEditView),
      )

    val scrollComposeField =
      node(
        "OutlinedTextField",
        bounds(96, 236, 384, 404),
        children =
          listOf(
            node(
              "Box",
              bounds(96, 236, 384, 404),
              semantics = mapOf("actions" to "OnClick, SetText", "editable" to "true"),
              modifiers = mapOf("scroll" to "true"),
            )
          ),
      )
    val composeContainer =
      clickable(
        "Row",
        bounds(0, 220, 400, 420),
        children = listOf(node("Icon", bounds(16, 236, 80, 300), semantics = mapOf("role" to "Image")), scrollComposeField),
      )

    val standaloneScrollBox = clickable("Box", bounds(0, 440, 400, 560), "scrollAxis" to "vertical", "editable" to "true")
    val wrapperAroundScrollEditable =
      clickable(
        "Box",
        bounds(0, 580, 400, 780),
        children =
          listOf(
            node(
              "OutlinedTextField",
              bounds(16, 596, 384, 764),
              children =
                listOf(
                  node(
                    "Box",
                    bounds(16, 596, 384, 764),
                    semantics = mapOf("actions" to "OnClick, SetText", "editable" to "true"),
                    modifiers = mapOf("scroll" to "true"),
                  )
                ),
            )
          ),
      )

    val viewIssue = check(viewContainer).single()
    assertEquals("LinearLayout", viewIssue.viewClassName)
    assertEquals(0, viewIssue.viewBounds?.top)

    val composeIssue = check(composeContainer).single()
    assertEquals("Row", composeIssue.viewClassName)
    assertEquals(220, composeIssue.viewBounds?.top)

    assertTrue(check(scrollEditView, scrollComposeField, standaloneScrollBox, wrapperAroundScrollEditable).isEmpty())
  }
}
