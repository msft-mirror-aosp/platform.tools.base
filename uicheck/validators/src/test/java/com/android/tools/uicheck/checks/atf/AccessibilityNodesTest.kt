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

import com.android.tools.uicheck.checks.bounds
import com.android.tools.uicheck.checks.context
import com.android.tools.uicheck.checks.node
import com.android.tools.uicheck.checks.sourceLoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityNodesTest {
  private val viewBounds = bounds(0, 0, 100, 100)

  /** Verifies that the description appends a help link. */
  @Test
  fun learnMoreAppendsHelpLink() {
    assertEquals(
      """Too small<br><br>Learn more at <a href="https://example.com">https://example.com</a>""",
      learnMore("Too small", "https://example.com"),
    )
  }

  /**
   * Verifies that user text in the message is HTML-escaped once, so it can't inject markup into the description. Text that already looks
   * escaped is escaped again, since it is plain text that is shown as written.
   */
  @Test
  fun learnMoreEscapesMessage() {
    assertEquals(
      """Label "&lt;b>Tom &amp; Jerry&lt;/b>"<br><br>Learn more at <a href="https://example.com">https://example.com</a>""",
      learnMore("""Label "<b>Tom & Jerry</b>"""", "https://example.com"),
    )
    assertEquals(
      """Tom &amp;amp; Jerry<br><br>Learn more at <a href="https://example.com">https://example.com</a>""",
      learnMore("Tom &amp; Jerry", "https://example.com"),
    )
  }

  /** Verifies that a View is clickable only when its accessibility node info says so, regardless of widget type. */
  @Test
  fun viewClickableComesFromSemantics() {
    assertTrue(node("com.example.CustomView", viewBounds, semantics = mapOf("clickable" to "true")).isClickable())
    assertFalse(
      node("android.widget.Button", viewBounds, semantics = mapOf("accessibilityClassName" to "android.widget.Button")).isClickable()
    )
    assertFalse(node("android.widget.Button", viewBounds).isClickable())
    // Views do not read Compose actions.
    assertFalse(node("android.widget.TextView", viewBounds, semantics = mapOf("actions" to "OnClick")).isClickable())
  }

  /** Verifies that a Compose node is clickable only with an `OnClick` or `OnLongClick` action, not from its name or role. */
  @Test
  fun composeClickableComesFromActions() {
    assertTrue(node("Box", viewBounds, semantics = mapOf("actions" to "OnClick")).isClickable())
    assertTrue(node("Box", viewBounds, semantics = mapOf("actions" to "RequestFocus, OnLongClick")).isClickable())
    assertFalse(node("Box", viewBounds, semantics = mapOf("actions" to "SetText")).isClickable())
    assertFalse(node("Button", viewBounds, semantics = mapOf("role" to "Button")).isClickable())
    assertFalse(node("Checkbox", viewBounds).isClickable())
    // Compose nodes do not read the View clickable flag.
    assertFalse(node("Box", viewBounds, semantics = mapOf("clickable" to "true")).isClickable())
  }

  /** Verifies that a selected Compose `Tab` or `RadioButton` is not clickable, matching the Compose accessibility delegate. */
  @Test
  fun selectedTabAndRadioButtonAreNotClickable() {
    assertFalse(selectable("Tab", "true").isClickable())
    assertFalse(selectable("RadioButton", "true").isClickable())
    assertTrue(selectable("Tab", "false").isClickable())
    assertTrue(selectable("Checkbox", "true").isClickable())
    assertTrue(selectable("Tab", "true", actions = "OnClick, OnLongClick").isClickable())
  }

  /** Verifies the disabled flag that each extractor exports. */
  @Test
  fun disabledComesFromExportedFlags() {
    assertTrue(node("android.widget.Button", viewBounds, semantics = mapOf("enabled" to "false")).isDisabled())
    assertFalse(node("android.widget.Button", viewBounds, semantics = mapOf("disabled" to "true")).isDisabled())
    assertFalse(node("android.widget.Button", viewBounds).isDisabled())

    assertTrue(node("Box", viewBounds, semantics = mapOf("disabled" to "true")).isDisabled())
    assertFalse(node("Box", viewBounds, semantics = mapOf("enabled" to "false")).isDisabled())
    assertFalse(node("Box", viewBounds, modifiers = mapOf("clickable" to "enabled=false")).isDisabled())
  }

  /** Verifies that `noHideDescendants`, or a hidden merging Compose node, hides a subtree. */
  @Test
  fun hidesSubtreeForNoHideDescendantsOrHiddenMergingNode() {
    assertTrue(
      node("android.view.View", viewBounds, semantics = mapOf("importantForAccessibility" to "noHideDescendants"))
        .hidesSubtreeFromAccessibility()
    )
    assertFalse(
      node("android.view.View", viewBounds, semantics = mapOf("importantForAccessibility" to "no")).hidesSubtreeFromAccessibility()
    )
    assertFalse(
      node("android.view.View", viewBounds, semantics = mapOf("importantForAccessibility" to "yes")).hidesSubtreeFromAccessibility()
    )
    assertFalse(node("android.view.View", viewBounds).hidesSubtreeFromAccessibility())
    // A hidden Compose node hides its subtree only when it merges its descendants.
    val hidden = mapOf("importantForAccessibility" to "no")
    assertTrue(node("Button", viewBounds, semantics = hidden + ("mergingSemantics" to "true")).hidesSubtreeFromAccessibility())
    assertFalse(node("Box", viewBounds, semantics = hidden).hidesSubtreeFromAccessibility())
    assertFalse(node("android.view.View", viewBounds, semantics = hidden + ("mergingSemantics" to "true")).hidesSubtreeFromAccessibility())
  }

  /** Verifies that `no` and `noHideDescendants` mark a node not important, and `yes` or a missing value do not. */
  @Test
  fun notImportantForNoAndNoHideDescendants() {
    assertTrue(node("Box", viewBounds, semantics = mapOf("importantForAccessibility" to "no")).isNotImportantForAccessibility())
    assertTrue(
      node("android.view.View", viewBounds, semantics = mapOf("importantForAccessibility" to "noHideDescendants"))
        .isNotImportantForAccessibility()
    )
    assertFalse(
      node("android.view.View", viewBounds, semantics = mapOf("importantForAccessibility" to "yes")).isNotImportantForAccessibility()
    )
    assertFalse(node("android.view.View", viewBounds).isNotImportantForAccessibility())
    // The value is only read from semantics.
    assertFalse(
      node("android.view.View", viewBounds, parameters = mapOf("importantForAccessibility" to "no")).isNotImportantForAccessibility()
    )
  }

  /** Verifies that `visibleAccessibleNodes` propagates merging/disabled state and skips GONE, hidden, and off-viewport subtrees. */
  @Test
  fun tracksComposeMergingAndDisabledState() {
    val unmergedChild = node("Text", viewBounds, semantics = mapOf("text" to "Label"))
    val unmergedRow = node("Row", viewBounds, children = listOf(unmergedChild))
    val nestedText = node("NestedText", viewBounds, semantics = mapOf("text" to "Nested"))
    val nestedMerging =
      node("Button", viewBounds, semantics = mapOf("mergingSemantics" to "true", "text" to "Nested"), children = listOf(nestedText))
    val nestedCompose = node("Icon", viewBounds, semantics = mapOf("role" to "Image"))
    val enabledInNonMerging = node("EnabledInNonMerging", viewBounds, semantics = mapOf("text" to "Child"))
    val disabledNonMerging = node("Column", viewBounds, semantics = mapOf("disabled" to "true"), children = listOf(enabledInNonMerging))
    val viewChild = node("android.widget.FrameLayout", viewBounds, children = listOf(nestedCompose, disabledNonMerging))
    val goneChild = node("GoneText", viewBounds, semantics = mapOf("visibility" to "GONE"))
    val hiddenSubtree =
      node(
        "HiddenContainer",
        viewBounds,
        semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true"),
        children = listOf(node("HiddenChild", viewBounds)),
      )
    val scrollable =
      node(
        "LazyColumn",
        bounds(0, 0, 100, 100),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(node("OffViewport", bounds(0, 120, 100, 160))),
      )
    val disabledMerging =
      node(
        "Box",
        viewBounds,
        semantics = mapOf("disabled" to "true", "mergingSemantics" to "true"),
        children = listOf(unmergedRow, nestedMerging, viewChild, goneChild, hiddenSubtree, scrollable),
      )

    val byName = context(disabledMerging).visibleAccessibleNodes().associateBy { it.node.name }

    assertTrue(byName.getValue("Box").isEffectivelyDisabled)
    assertTrue(byName.getValue("Text").isEffectivelyDisabled)
    assertTrue(byName.getValue("Text").insideMergingCompose)
    assertFalse(byName.getValue("Button").isEffectivelyDisabled)
    assertTrue(byName.getValue("Button").insideMergingCompose)
    assertFalse(byName.getValue("NestedText").isEffectivelyDisabled)
    assertFalse(byName.getValue("android.widget.FrameLayout").isEffectivelyDisabled)
    assertFalse(byName.getValue("Icon").isEffectivelyDisabled)
    assertFalse(byName.getValue("Icon").insideMergingCompose)
    assertTrue(byName.getValue("Column").isEffectivelyDisabled)
    assertFalse(byName.getValue("EnabledInNonMerging").isEffectivelyDisabled)
    assertFalse("GoneText" in byName)
    assertFalse("HiddenContainer" in byName)
    assertFalse("HiddenChild" in byName)
    assertFalse("OffViewport" in byName)
  }

  /**
   * Verifies that `isComposeExposedImage` matches Compose's `replacedChildren.isEmpty()` gate: rejects hidden nodes, plain, hidden, or
   * invisible semantic Compose children, and `View` children (even `GONE`), while ignoring non-semantic wrappers.
   */
  @Test
  fun exposesComposeImageOnlyWithoutSemanticChildren() {
    val hiddenSemanticChild = node("Text", viewBounds, semantics = mapOf("text" to "Hidden", "importantForAccessibility" to "no"))
    val visibleSemanticChild = node("Text", viewBounds, semantics = mapOf("text" to "Caption"))
    val visibleMergingChild = node("Button", viewBounds, semantics = mapOf("mergingSemantics" to "true", "text" to "Action"))
    val hiddenMergingSubtree =
      node(
        "Box",
        viewBounds,
        semantics = mapOf("mergingSemantics" to "true", "importantForAccessibility" to "no"),
        children = listOf(visibleSemanticChild),
      )
    val invisibleChild = node("Text", viewBounds, semantics = mapOf("text" to "Faded"), modifiers = mapOf("alpha" to "0.0"))
    val zeroSizeChild = node("Text", bounds(0, 0, 0, 0), semantics = mapOf("text" to "Collapsed"))
    val visibleViewChild = node("android.widget.TextView", viewBounds)
    val goneViewChild = node("android.widget.TextView", viewBounds, semantics = mapOf("visibility" to "GONE"))
    val plainWrapper = node("Box", viewBounds)

    val unmergedLeaf = node("Box", viewBounds, semantics = mapOf("role" to "Image"), children = listOf(plainWrapper))
    val mergingLeaf =
      node("Box", viewBounds, semantics = mapOf("role" to "Image", "mergingSemantics" to "true"), children = listOf(plainWrapper))
    val unmergedWithHidden = node("Box", viewBounds, semantics = mapOf("role" to "Image"), children = listOf(hiddenSemanticChild))
    val unmergedWithInvisible = node("Box", viewBounds, semantics = mapOf("role" to "Image"), children = listOf(invisibleChild))
    val unmergedWithZeroSize = node("Box", viewBounds, semantics = mapOf("role" to "Image"), children = listOf(zeroSizeChild))
    val unmergedWithView = node("Box", viewBounds, semantics = mapOf("role" to "Image"), children = listOf(visibleViewChild))
    val unmergedWithGoneView = node("Box", viewBounds, semantics = mapOf("role" to "Image"), children = listOf(goneViewChild))
    val unmergedWithNestedSemantic =
      node(
        "Box",
        viewBounds,
        semantics = mapOf("role" to "Image"),
        children = listOf(node("Box", viewBounds, children = listOf(visibleSemanticChild))),
      )
    val mergingWithPlainText =
      node("Box", viewBounds, semantics = mapOf("role" to "Image", "mergingSemantics" to "true"), children = listOf(visibleSemanticChild))
    val mergingWithHidden =
      node("Box", viewBounds, semantics = mapOf("role" to "Image", "mergingSemantics" to "true"), children = listOf(hiddenMergingSubtree))
    val mergingWithView =
      node("Box", viewBounds, semantics = mapOf("role" to "Image", "mergingSemantics" to "true"), children = listOf(visibleViewChild))
    val mergingWithNestedMerging =
      node(
        "Box",
        viewBounds,
        semantics = mapOf("role" to "Image", "mergingSemantics" to "true"),
        children = listOf(node("Box", viewBounds, children = listOf(visibleMergingChild))),
      )
    val hiddenImage = node("Icon", viewBounds, semantics = mapOf("role" to "Image", "importantForAccessibility" to "no"))
    val nonImage = node("Box", viewBounds, semantics = mapOf("role" to "Button"))

    assertTrue(unmergedLeaf.isComposeExposedImage(insideMergingCompose = false))
    assertFalse(unmergedLeaf.isComposeExposedImage(insideMergingCompose = true))
    assertTrue(mergingLeaf.isComposeExposedImage(insideMergingCompose = true))
    assertFalse(unmergedWithHidden.isComposeExposedImage(insideMergingCompose = false))
    assertFalse(unmergedWithInvisible.isComposeExposedImage(insideMergingCompose = false))
    assertFalse(unmergedWithZeroSize.isComposeExposedImage(insideMergingCompose = false))
    assertFalse(unmergedWithView.isComposeExposedImage(insideMergingCompose = false))
    assertFalse(unmergedWithGoneView.isComposeExposedImage(insideMergingCompose = false))
    assertFalse(unmergedWithNestedSemantic.isComposeExposedImage(insideMergingCompose = false))
    assertFalse(mergingWithPlainText.isComposeExposedImage(insideMergingCompose = false))
    assertFalse(mergingWithHidden.isComposeExposedImage(insideMergingCompose = true))
    assertFalse(mergingWithView.isComposeExposedImage(insideMergingCompose = false))
    assertFalse(mergingWithNestedMerging.isComposeExposedImage(insideMergingCompose = false))
    assertFalse(hiddenImage.isComposeExposedImage(insideMergingCompose = false))
    assertFalse(nonImage.isComposeExposedImage(insideMergingCompose = false))
  }

  /**
   * Verifies that an exporter echo child (no source location, same bounds and semantics) does not stop the real `Role.Image` node from
   * being exposed, while semantics below the echo still count.
   */
  @Test
  fun exposesComposeImageIgnoringExporterEcho() {
    val imageSemantics = mapOf("role" to "Image", "mergingSemantics" to "true", "contentDescription" to "Logo")
    val source = sourceLoc("Logo.kt", 12)
    val echo = node("Image", viewBounds, semantics = imageSemantics)
    val other = node("Box", bounds(0, 0, 50, 50))
    val image = node("Image", viewBounds, source, children = listOf(echo, other), semantics = imageSemantics)
    val unmergedSemantics = mapOf("role" to "Image")
    val unmergedImage =
      node(
        "Image",
        viewBounds,
        source,
        children = listOf(node("Image", viewBounds, semantics = unmergedSemantics), other),
        unmergedSemantics,
      )

    assertTrue(image.isComposeExposedImage(insideMergingCompose = false))
    assertTrue(unmergedImage.isComposeExposedImage(insideMergingCompose = false))
    // An echo with its own source location, other bounds, or other semantics is a real child.
    assertFalse(image.copy(children = listOf(echo.copy(sourceLocation = source))).isComposeExposedImage(insideMergingCompose = false))
    assertFalse(image.copy(children = listOf(echo.copy(bounds = bounds(0, 0, 50, 50)))).isComposeExposedImage(insideMergingCompose = false))
    assertFalse(
      image
        .copy(children = listOf(echo.copy(semantics = imageSemantics + ("text" to "x"))))
        .isComposeExposedImage(insideMergingCompose = false)
    )
    // A merging node below the echo still counts.
    val nestedMerging = node("Button", bounds(0, 0, 50, 50), semantics = mapOf("mergingSemantics" to "true"))
    assertFalse(
      image.copy(children = listOf(echo.copy(children = listOf(nestedMerging)))).isComposeExposedImage(insideMergingCompose = false)
    )
    val nestedText = node("Text", bounds(0, 0, 50, 50), semantics = mapOf("text" to "Caption"))
    assertFalse(
      unmergedImage
        .copy(children = listOf(node("Image", viewBounds, semantics = unmergedSemantics, children = listOf(nestedText))))
        .isComposeExposedImage(insideMergingCompose = false)
    )
  }

  /** Verifies that `visibleAccessibleNodes` visits every root in pre-order and keeps `noHideDescendants` Views and their children. */
  @Test
  fun visitsRootsInPreOrder() {
    val hiddenView =
      node(
        "android.widget.FrameLayout",
        viewBounds,
        semantics = mapOf("importantForAccessibility" to "noHideDescendants"),
        children = listOf(node("android.widget.TextView", viewBounds)),
      )
    val first =
      node("Column", viewBounds, children = listOf(node("A", viewBounds, children = listOf(node("A1", viewBounds))), node("B", viewBounds)))
    val second = node("android.widget.LinearLayout", viewBounds, children = listOf(hiddenView))

    assertEquals(
      listOf("Column", "A", "A1", "B", "android.widget.LinearLayout", "android.widget.FrameLayout", "android.widget.TextView"),
      context(first, second).visibleAccessibleNodes().map { it.node.name },
    )
  }

  /** Verifies that children straddling a scroll container or bottom bar get clipped to the visible viewport and hidden ones are dropped. */
  @Test
  fun clipsStraddlingChildToScrollViewport() {
    val straddling = node("Straddling", bounds(0, 80, 100, 140))
    val list = node("LazyColumn", viewBounds, semantics = mapOf("scrollAxis" to "vertical"), children = listOf(straddling))
    assertEquals(viewBounds, context(list).visibleAccessibleNodes().associateBy { it.node.name }.getValue("Straddling").clip)

    val navBar = node("NavigationBar", bounds(0, 140, 100, 200))
    val straddlingBar = node("StraddlingBar", bounds(0, 120, 100, 160))
    val behindBar = node("BehindBar", bounds(0, 150, 100, 190))
    val scrolledList =
      node("LazyColumn", bounds(0, 0, 100, 200), semantics = mapOf("scrollAxis" to "vertical"), children = listOf(straddlingBar, behindBar))
    val root = node("Scaffold", bounds(0, 0, 100, 200), children = listOf(scrolledList, navBar))
    val byName = context(root, screenWidthPx = 100, screenHeightPx = 200).visibleAccessibleNodes().associateBy { it.node.name }

    assertEquals(bounds(0, 0, 100, 140), byName.getValue("StraddlingBar").clip)
    assertFalse("BehindBar" in byName)
  }

  /** Builds a Compose node with [role], the `selected` flag [selected], and [actions]. */
  private fun selectable(role: String, selected: String, actions: String = "OnClick") =
    node("Box", viewBounds, semantics = mapOf("role" to role, "selected" to selected, "actions" to actions))
}
