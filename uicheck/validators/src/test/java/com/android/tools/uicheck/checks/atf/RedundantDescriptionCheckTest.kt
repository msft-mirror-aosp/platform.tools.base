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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedundantDescriptionCheckTest {

  /** Builds a real-shape Compose `Button -> Surface -> Box` subtree with [contentDescription]. */
  private fun composeButton(contentDescription: String, b: ComponentBounds = bounds(42, 2006, 248, 2111)) =
    node(
      "Button",
      b,
      children =
        listOf(
          node(
            "Surface",
            b,
            children =
              listOf(
                node(
                  "Box",
                  b,
                  semantics =
                    mapOf(
                      "role" to "Button",
                      "contentDescription" to contentDescription,
                      "actions" to "OnClick",
                      "mergingSemantics" to "true",
                    ),
                )
              ),
          )
        ),
    )

  /** Builds a classic `android.view.View` test node with [semantics]. */
  private fun viewNode(
    className: String,
    b: ComponentBounds,
    semantics: Map<String, String>,
    children: List<ComponentTreeNode>? = null,
  ) = node(className, b, children = children, semantics = semantics)

  /** Verifies ATF's item-type, state, and action templates, single HTML escaping, whole-word matching, and multi-keyword output. */
  @Test
  fun reportsAllAtfKeywordCategoriesWithExactTemplatesAndWholeWordMatching() {
    val typeIssue = RedundantDescriptionCheck.check(context(composeButton("Save & Export button"))).single()
    assertEquals(VisualLintErrorType.ATF, typeIssue.errorType)
    assertEquals("Item labelled with type or state", typeIssue.message)
    assertTrue(
      typeIssue.description!!,
      typeIssue.description!!.startsWith(
        """This item's content description, "Save &amp; Export button" contains the item type "button"."""
      ),
    )
    assertFalse(typeIssue.description!!.contains("&amp;amp;"))
    assertTrue(typeIssue.description!!, typeIssue.description!!.contains("6378990"))

    val stateIssue =
      RedundantDescriptionCheck.check(
          context(node("Text", bounds(0, 0, 200, 80), semantics = mapOf("contentDescription" to "Item\nSELECTED")))
        )
        .single()
    assertTrue(
      stateIssue.description!!,
      stateIssue.description!!.contains("This item's content description, \"Item\nSELECTED\", contains the state \"selected\"."),
    )

    val actionIssue =
      RedundantDescriptionCheck.check(
          context(node("Image", bounds(0, 0, 63, 63), semantics = mapOf("role" to "Image", "contentDescription" to "Tap to open")))
        )
        .single()
    assertTrue(
      actionIssue.description!!,
      actionIssue.description!!.contains("""This item's content description, "Tap to open", contains the action "tap"."""),
    )

    val allWords =
      listOf(
          "Save button",
          "Accept checkbox",
          "Accept check box",
          "Box checked",
          "Box unchecked",
          "Row selected",
          "Row unselected",
          "Click here",
          "Swipe left",
          "Tap now",
        )
        .mapIndexed { i, cd ->
          node("Box", bounds(0, i * 60, 200, i * 60 + 50), semantics = mapOf("contentDescription" to cd))
        }
    val allRoot = node("Column", bounds(0, 0, 300, 700), children = allWords)
    assertEquals(10, RedundantDescriptionCheck.check(context(allRoot)).size)

    val multiMatch = RedundantDescriptionCheck.check(context(composeButton("Click save button")))
    assertEquals(2, multiMatch.size)

    val allowed =
      listOf("Submit", "Unbutton", "Dark mode switch", "Clickable item", "Buttoned coat", "Tapped").mapIndexed { i, cd ->
        composeButton(cd, bounds(0, i * 100, 200, i * 100 + 80))
      }
    assertTrue(RedundantDescriptionCheck.check(context(node("Column", bounds(0, 0, 300, 700), children = allowed))).isEmpty())
  }

  /** Verifies that text fields and non-clickable images are checked just like ATF 4.1.1 without role gating. */
  @Test
  fun checksTextFieldsAndUnrelatedNodesWithoutRoleGating() {
    val textField =
      node(
        "TextField",
        bounds(0, 0, 600, 150),
        children =
          listOf(
            node(
              "BasicTextField",
              bounds(0, 0, 600, 150),
              children =
                listOf(
                  node(
                    "CoreTextField",
                    bounds(0, 0, 600, 150),
                    children =
                      listOf(
                        node(
                          "Box",
                          bounds(0, 0, 600, 150),
                          semantics =
                            mapOf(
                              "actions" to "OnLongClick, OnClick, SetText",
                              "editable" to "true",
                              "mergingSemantics" to "true",
                              "contentDescription" to "Search button",
                            ),
                        )
                      ),
                  )
                ),
            )
          ),
      )
    val image = node("Image", bounds(0, 200, 63, 263), semantics = mapOf("role" to "Image", "contentDescription" to "Doorbell button"))
    val col = node("Column", bounds(0, 0, 600, 400), children = listOf(textField, image))

    assertEquals(2, RedundantDescriptionCheck.check(context(col)).size)
  }

  /** Verifies visibility, viewport clipping, and `importantForAccessibility` / `noHideDescendants` guards. */
  @Test
  fun skipsInvisibleClippedAndNotImportantNodesWhileCheckingVisibleChildren() {
    val hiddenView =
      viewNode(
        "android.widget.Button",
        bounds(0, 0, 200, 80),
        semantics = mapOf("visibility" to "GONE", "contentDescription" to "Submit button"),
      )
    val noHideViewTree =
      viewNode(
        "android.widget.LinearLayout",
        bounds(0, 100, 300, 200),
        semantics = mapOf("importantForAccessibility" to "noHideDescendants"),
        children =
          listOf(viewNode("android.widget.Button", bounds(0, 100, 200, 180), semantics = mapOf("contentDescription" to "Hidden button"))),
      )
    val hiddenComposeMergeTree =
      node(
        "Row",
        bounds(0, 220, 400, 320),
        semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true", "actions" to "OnClick"),
        children =
          listOf(
            node(
              "Icon",
              bounds(20, 240, 80, 300),
              children =
                listOf(
                  node(
                    "Box",
                    bounds(20, 240, 80, 300),
                    semantics = mapOf("role" to "Image", "contentDescription" to "Merged button"),
                  )
                ),
            )
          ),
      )
    val unimportantParentWithImportantChild =
      viewNode(
        "android.widget.LinearLayout",
        bounds(0, 340, 300, 440),
        semantics = mapOf("importantForAccessibility" to "no", "contentDescription" to "Ignored button"),
        children =
          listOf(viewNode("android.widget.Button", bounds(0, 340, 200, 420), semantics = mapOf("contentDescription" to "Kept button"))),
      )
    val clippedScroller =
      node(
        "LazyColumn",
        bounds(0, 460, 400, 600),
        semantics = mapOf("scrollAxis" to "vertical"),
        children =
          listOf(
            composeButton("Partial button", bounds(0, 480, 200, 540)),
            composeButton("Offscreen button", bounds(0, 620, 200, 700)),
            composeButton("Behind bar button", bounds(0, 520, 200, 590)),
          ),
      )
    val bottomBar = node("NavigationBar", bounds(0, 500, 400, 700))
    val root =
      node(
        "Column",
        bounds(0, 0, 400, 800),
        children =
          listOf(hiddenView, noHideViewTree, hiddenComposeMergeTree, unimportantParentWithImportantChild, clippedScroller, bottomBar),
      )

    val issues = RedundantDescriptionCheck.check(context(root, screenWidthPx = 400, screenHeightPx = 800))
    assertEquals(2, issues.size)
    assertTrue(issues.any { it.description.orEmpty().contains("Kept button") })
    assertTrue(issues.any { it.description.orEmpty().contains("Partial button") })
  }

  /**
   * Component-Tree Extension Test: verifies real `IconButton -> IconButtonImpl -> Box(OnClick) -> Icon -> Box` attribution, same-bounds
   * wrapper deduplication, distinct nested clickable buttons inside a clickable card, and independent classic Views.
   */
  @Test
  fun extensionAttributesComposeWrappersWithoutAffectingNestedButtonsOrXmlViews() {
    val iconButton =
      node(
        "IconButton",
        bounds(488, 100, 593, 205),
        children =
          listOf(
            node(
              "IconButtonImpl",
              bounds(488, 100, 593, 205),
              children =
                listOf(
                  node(
                    "Box",
                    bounds(488, 100, 593, 205),
                    semantics = mapOf("role" to "Button", "actions" to "OnClick", "mergingSemantics" to "true"),
                    children =
                      listOf(
                        node(
                          "Icon",
                          bounds(509, 121, 572, 184),
                          children =
                            listOf(
                              node(
                                "Box",
                                bounds(509, 121, 572, 184),
                                semantics = mapOf("role" to "Image", "contentDescription" to "Delete button!"),
                              )
                            ),
                        )
                      ),
                  )
                ),
            )
          ),
      )
    val sameBoundsClickableBoxInButton =
      node(
        "Button",
        bounds(0, 220, 320, 346),
        semantics = mapOf("actions" to "OnClick"),
        children =
          listOf(
            node(
              "Surface",
              bounds(0, 220, 320, 346),
              children =
                listOf(
                  node(
                    "Box",
                    bounds(0, 220, 320, 346),
                    semantics = mapOf("actions" to "OnClick"),
                    children =
                      listOf(
                        node(
                          "Box",
                          bounds(16, 236, 100, 320),
                          semantics = mapOf("contentDescription" to "Continue button"),
                        )
                      ),
                  )
                ),
            )
          ),
      )
    val sameBoundsClickableBoxWithDesc =
      node(
        "Button",
        bounds(0, 350, 320, 450),
        semantics = mapOf("actions" to "OnClick"),
        children =
          listOf(
            node(
              "Box",
              bounds(0, 350, 320, 450),
              semantics = mapOf("actions" to "OnClick", "contentDescription" to "Retry button"),
            )
          ),
      )
    val duplicateSameBoundsWrapper =
      node(
        "Button",
        bounds(0, 350, 320, 450),
        semantics = mapOf("actions" to "OnClick", "contentDescription" to "Retry button"),
        children =
          listOf(
            node(
              "Box",
              bounds(0, 350, 320, 450),
              semantics = mapOf("actions" to "OnClick", "contentDescription" to "Retry button"),
            )
          ),
      )
    val cardWithDistinctNestedButton =
      node(
        "Card",
        bounds(0, 360, 600, 560),
        semantics = mapOf("actions" to "OnClick"),
        children =
          listOf(
            node(
              "Box",
              bounds(40, 400, 240, 500),
              semantics = mapOf("actions" to "OnClick", "contentDescription" to "Card button"),
              children =
                listOf(
                  node(
                    "Box",
                    bounds(50, 410, 100, 460),
                    semantics = mapOf("role" to "Image", "contentDescription" to "Nested tap"),
                  )
                ),
            )
          ),
      )
    val cardWithNonWrapperChild =
      node(
        "Card",
        bounds(0, 360, 600, 560),
        semantics = mapOf("actions" to "OnClick"),
        children = listOf(node("Text", bounds(300, 400, 500, 480), semantics = mapOf("contentDescription" to "Info button"))),
      )
    val unimportantClickableWithIcon =
      node(
        "Box",
        bounds(0, 720, 400, 920),
        semantics = mapOf("importantForAccessibility" to "no", "actions" to "OnClick"),
        children =
          listOf(
            node(
              "Icon",
              bounds(20, 740, 80, 800),
              children =
                listOf(node("Box", bounds(20, 740, 80, 800), semantics = mapOf("role" to "Image", "contentDescription" to "Keep button"))),
            )
          ),
      )
    val xmlViewInClickableLayout =
      viewNode(
        "android.widget.LinearLayout",
        bounds(0, 580, 320, 700),
        semantics = mapOf("accessibilityClassName" to "android.widget.LinearLayout", "clickable" to "true"),
        children =
          listOf(
            viewNode(
              "android.widget.ImageView",
              bounds(16, 596, 100, 680),
              semantics = mapOf("accessibilityClassName" to "android.widget.ImageView", "contentDescription" to "Power button"),
            ),
            viewNode(
              "android.widget.Button",
              bounds(16, 596, 100, 680),
              semantics = mapOf("accessibilityClassName" to "android.widget.Button", "contentDescription" to "Power button"),
            ),
          ),
      )
    val cardWithTwoDistinctIcons =
      node(
        "Card",
        bounds(0, 740, 400, 860),
        semantics = mapOf("actions" to "OnClick"),
        children =
          listOf(
            node("Box", bounds(16, 760, 80, 824), semantics = mapOf("role" to "Image", "contentDescription" to "Edit button")),
            node("Box", bounds(96, 760, 160, 824), semantics = mapOf("role" to "Image", "contentDescription" to "Delete button")),
          ),
      )
    val composeIconInsideClickableViewGroup =
      viewNode(
        "android.widget.LinearLayout",
        bounds(0, 880, 400, 1000),
        semantics = mapOf("accessibilityClassName" to "android.widget.LinearLayout", "clickable" to "true"),
        children =
          listOf(
            node(
              "Icon",
              bounds(20, 900, 80, 960),
              children =
                listOf(node("Box", bounds(20, 900, 80, 960), semantics = mapOf("role" to "Image", "contentDescription" to "Save button"))),
            )
          ),
      )
    val sameBoundsNonWrapperButtonInCard =
      node(
        "Card",
        bounds(0, 1020, 320, 1120),
        semantics = mapOf("actions" to "OnClick"),
        children =
          listOf(
            node(
              "Button",
              bounds(0, 1020, 320, 1120),
              semantics = mapOf("role" to "Button", "actions" to "OnClick"),
              children =
                listOf(
                  node("Box", bounds(20, 1040, 80, 1100), semantics = mapOf("role" to "Image", "contentDescription" to "Save button"))
                ),
            )
          ),
      )

    val iconIssue = RedundantDescriptionCheck.check(context(iconButton)).single()
    assertEquals(488, iconIssue.viewBounds?.left)
    assertEquals(593, iconIssue.viewBounds?.right)

    val buttonIssue = RedundantDescriptionCheck.check(context(sameBoundsClickableBoxInButton)).single()
    assertEquals("Button", buttonIssue.viewClassName)

    val sameBoundsIssue = RedundantDescriptionCheck.check(context(sameBoundsClickableBoxWithDesc)).single()
    assertEquals("Button", sameBoundsIssue.viewClassName)

    val dedupIssue = RedundantDescriptionCheck.check(context(duplicateSameBoundsWrapper)).single()
    assertEquals("Button", dedupIssue.viewClassName)

    val cardIssues = RedundantDescriptionCheck.check(context(cardWithDistinctNestedButton))
    assertEquals(2, cardIssues.size)
    cardIssues.forEach { issue ->
      assertEquals(40, issue.viewBounds?.left)
      assertEquals(240, issue.viewBounds?.right)
    }

    val textInCardIssue = RedundantDescriptionCheck.check(context(cardWithNonWrapperChild)).single()
    assertEquals("Text", textInCardIssue.viewClassName)
    assertEquals(300, textInCardIssue.viewBounds?.left)

    val unimportantClickableIssue = RedundantDescriptionCheck.check(context(unimportantClickableWithIcon)).single()
    assertEquals(20, unimportantClickableIssue.viewBounds?.left)
    assertEquals(80, unimportantClickableIssue.viewBounds?.right)

    val viewIssues = RedundantDescriptionCheck.check(context(xmlViewInClickableLayout))
    assertEquals(listOf("ImageView", "Button"), viewIssues.map { it.viewClassName })

    val twoIconIssues = RedundantDescriptionCheck.check(context(cardWithTwoDistinctIcons))
    assertEquals(2, twoIconIssues.size)
    assertTrue(twoIconIssues.any { it.description.orEmpty().contains("\"Edit button\"") })
    assertTrue(twoIconIssues.any { it.description.orEmpty().contains("\"Delete button\"") })

    val hybridIssue = RedundantDescriptionCheck.check(context(composeIconInsideClickableViewGroup)).single()
    assertEquals("Box", hybridIssue.viewClassName)
    assertEquals(20, hybridIssue.viewBounds?.left)

    val nonWrapperButtonIssue = RedundantDescriptionCheck.check(context(sameBoundsNonWrapperButtonInCard)).single()
    assertEquals("Button", nonWrapperButtonIssue.viewClassName)

    val distinctBoundsSameDesc =
      RedundantDescriptionCheck.check(
        context(
          composeButton("Save button", bounds(0, 0, 200, 100)),
          composeButton("Save button", bounds(0, 120, 200, 220)),
        )
      )
    assertEquals(2, distinctBoundsSameDesc.size)

    val viewBoundaryInsideComposeCard =
      node(
        "Card",
        bounds(0, 1140, 400, 1340),
        semantics = mapOf("actions" to "OnClick"),
        children =
          listOf(
            viewNode(
              "android.widget.ImageView",
              bounds(16, 1156, 100, 1240),
              semantics = mapOf("accessibilityClassName" to "android.widget.ImageView", "contentDescription" to "Power button"),
            ),
            viewNode(
              "android.widget.LinearLayout",
              bounds(120, 1156, 380, 1300),
              semantics = mapOf("accessibilityClassName" to "android.widget.LinearLayout"),
              children =
                listOf(
                  node(
                    "Icon",
                    bounds(140, 1176, 200, 1236),
                    children =
                      listOf(
                        node(
                          "Box",
                          bounds(140, 1176, 200, 1236),
                          semantics = mapOf("role" to "Image", "contentDescription" to "Save button"),
                        )
                      ),
                  )
                ),
            ),
          ),
      )
    val boundaryIssues = RedundantDescriptionCheck.check(context(viewBoundaryInsideComposeCard))
    assertEquals(listOf("ImageView", "Box"), boundaryIssues.map { it.viewClassName })
    assertEquals(140, boundaryIssues[1].viewBounds?.left)
  }
}
