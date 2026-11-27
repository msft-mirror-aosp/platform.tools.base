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

class DuplicateSpeakableTextCheckTest {

  /** Creates bounds starting at ([x], [y]) with dimensions [w] x [h]. */
  private fun b(x: Int, y: Int = 0, w: Int = 200, h: Int = 200) = bounds(x, y, x + w, y + h)

  /** Wraps [children] in a full-width `Row`. */
  private fun row(vararg children: ComponentTreeNode) = node("Row", bounds(0, 0, 1080, 400), children = children.toList())

  /** Wraps [children] in a full-screen `Column`. */
  private fun col(vararg children: ComponentTreeNode) = node("Column", bounds(0, 0, 1080, 2340), children = children.toList())

  /** Builds a Compose `Text` node with [text], [bounds], and optional [extra] semantics. */
  private fun txt(text: String, bounds: ComponentBounds, extra: Map<String, String> = emptyMap()) =
    node("Text", bounds, semantics = mapOf("text" to text) + extra)

  /** Builds a clickable Compose `IconButton` with `contentDescription` [desc]. */
  private fun iconBtn(desc: String, bounds: ComponentBounds, extra: Map<String, String> = emptyMap()) =
    node("IconButton", bounds, semantics = mapOf("actions" to "OnClick", "contentDescription" to desc) + extra)

  /** Builds a clickable Compose toggleable `Box` with [role], [state], and `contentDescription` [desc]. */
  private fun toggle(role: String, state: String, desc: String, bounds: ComponentBounds, extra: Map<String, String> = emptyMap()) =
    node(
      "Box",
      bounds,
      semantics = mapOf("role" to role, "toggleableState" to state, "actions" to "OnClick", "contentDescription" to desc) + extra,
    )

  /** Builds a Material3-style Compose `Button -> Surface -> Row -> Text` sharing bounds with merged `"text"` on the outer `Button`. */
  private fun nestedButton(label: String, top: Int) =
    node(
      "Button",
      bounds(0, top, 300, top + 126),
      semantics = mapOf("actions" to "OnClick", "text" to label),
      children =
        listOf(
          node(
            "Surface",
            bounds(0, top, 300, top + 126),
            semantics = mapOf("actions" to "OnClick"),
            children =
              listOf(
                node(
                  "Row",
                  bounds(20, top + 20, 280, top + 106),
                  children = listOf(txt(label, bounds(40, top + 30, 260, top + 96))),
                )
              ),
          )
        ),
    )

  /** Asserts that checking [root] reports a single issue containing [expectedPhrase] and returns its `viewClassName`. */
  private fun assertDup(root: ComponentTreeNode, expectedPhrase: String): String {
    val issue = DuplicateSpeakableTextCheck.check(context(root)).single()
    val desc = issue.description!!
    assertTrue(desc, desc.contains(expectedPhrase))
    return issue.viewClassName!!
  }

  /** Verifies that sibling `IconButton` controls with identical speakable labels are reported and HTML-escaped once. */
  @Test
  fun reportsClickableItemsSharingSpeakableTextAndEscapesHtmlOnce() {
    val root = row(iconBtn("Save <all> & exit", b(0)), iconBtn("Save <all> & exit", b(300)))
    val issue = DuplicateSpeakableTextCheck.check(context(root)).single()

    assertEquals(VisualLintErrorType.ATF, issue.errorType)
    assertEquals("Duplicate speakable text present", issue.message)
    assertTrue(issue.description!!, issue.description!!.contains("\"Save &lt;all> &amp; exit\" is identical to that of 1 other item(s)."))
    assertFalse(issue.description!!, issue.description!!.contains("&amp;lt;"))

    val crossRoot = DuplicateSpeakableTextCheck.check(context(iconBtn("Close", b(0)), iconBtn("Close", b(300)))).single()
    assertTrue(crossRoot.description!!, crossRoot.description!!.contains("\"Close\" is identical to that of 1 other item(s)."))
  }

  /** Verifies that duplicate same-bounds non-clickable echoes count once and plural `otherCount` reports on clickable items. */
  @Test
  fun reportsPluralOtherCountAndDeduplicatesNonClickableEcho() {
    val echoOuter =
      node(
        "Icon",
        b(480),
        semantics = mapOf("contentDescription" to "Edit"),
        children = listOf(node("Box", b(480), semantics = mapOf("contentDescription" to "Edit"))),
      )
    val root = row(iconBtn("Edit", b(0)), iconBtn("Edit", b(240)), echoOuter)
    assertDup(root, "\"Edit\" is identical to that of 2 other item(s).")
  }

  /** Verifies exact-case `.trim()` grouping and that findings attach to the clickable item even when preceded by `Text`. */
  @Test
  fun groupsSpeakableTextByExactCaseAndTrim() {
    val mismatchedCase = col(txt("Settings", b(0, 0, 400, 100)), iconBtn("settings", b(0, 150)))
    val paddedWhitespace = col(txt("Settings", b(0, 0, 400, 100)), iconBtn(" Settings ", b(0, 150)))

    assertTrue(DuplicateSpeakableTextCheck.check(context(mismatchedCase)).isEmpty())
    assertEquals("IconButton", assertDup(paddedWhitespace, "\"Settings\" is identical to that of 1 other item(s)."))
  }

  /** Verifies that distinct labels and duplicate non-clickable `Text` nodes pass without errors. */
  @Test
  fun ignoresDistinctLabelsAndDuplicateNonClickableText() {
    assertTrue(DuplicateSpeakableTextCheck.check(context(row(iconBtn("Call", b(0)), iconBtn("Email", b(300))))).isEmpty())
    assertTrue(
      DuplicateSpeakableTextCheck.check(context(col(txt("Section", b(0, 0, 400, 100)), txt("Section", b(0, 150, 400, 100))))).isEmpty()
    )
  }

  /** Verifies `stateDescription`, hidden/unimportant/invisible/empty filtering, and scrollable-clickable exclusion. */
  @Test
  fun handlesStateDescriptionVisibilityScrollAndEmptyLabels() {
    val unimportantView =
      node(
        "android.widget.ImageButton",
        b(480),
        semantics =
          mapOf(
            "accessibilityClassName" to "android.widget.ImageButton",
            "clickable" to "true",
            "contentDescription" to "Expanded, Details",
            "importantForAccessibility" to "no",
          ),
      )
    val hiddenMerging =
      node(
        "Row",
        b(700),
        semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true", "actions" to "OnClick"),
        children = listOf(txt("Expanded, Details", b(700))),
      )
    val distinct =
      row(
        iconBtn("Details", b(0), mapOf("stateDescription" to "Expanded")),
        iconBtn("Details", b(240), mapOf("stateDescription" to "Collapsed")),
        unimportantView,
        hiddenMerging,
      )
    val matching =
      row(
        iconBtn("Details", b(0), mapOf("stateDescription" to "Expanded")),
        iconBtn("Details", b(240), mapOf("stateDescription" to "Expanded")),
      )

    val blankBtns = row(iconBtn(" ", b(0)), iconBtn("", b(240)))
    val goneBtn = node("Button", b(0, 240), semantics = mapOf("actions" to "OnClick", "visibility" to "GONE", "text" to "Alert"))
    val zeroAlphaText = txt("Alert", b(0, 480), mapOf("alpha" to "0.0"))
    val hiddenChildBtn =
      node(
        "Box",
        b(0, 720),
        semantics = mapOf("actions" to "OnClick"),
        children = listOf(txt("Alert", b(0, 720), mapOf("importantForAccessibility" to "no"))),
      )
    val goneChildBtn =
      node(
        "Box",
        b(0, 960),
        semantics = mapOf("actions" to "OnClick"),
        children = listOf(txt("Alert", b(0, 960), mapOf("visibility" to "GONE"))),
      )
    val hiddenSubtreeBtn =
      node(
        "Box",
        b(240, 960),
        semantics = mapOf("actions" to "OnClick"),
        children =
          listOf(
            node(
              "Column",
              b(240, 960),
              semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true"),
              children = listOf(txt("Alert", b(240, 960))),
            )
          ),
      )
    val clearedParamText =
      ComponentTreeNode(
        name = "Text",
        bounds = b(480, 960),
        parameters = mapOf("text" to "Alert", "contentDescription" to "Alert", "stateDescription" to "Alert"),
      )
    val scrollClick1 =
      node("LazyColumn", b(0, 1200), semantics = mapOf("actions" to "OnClick, ScrollBy", "scrollAxis" to "vertical", "text" to "Scroll"))
    val scrollClick2 =
      node("LazyColumn", b(240, 1200), semantics = mapOf("actions" to "OnClick, ScrollBy", "scrollAxis" to "vertical", "text" to "Scroll"))
    val realAlert = node("Button", b(0, 1440), semantics = mapOf("actions" to "OnClick", "text" to "Alert"))
    val stateOnlySlider = node("SliderImpl", b(0, 1680), semantics = mapOf("stateDescription" to "0.5"))
    val halfBtn = node("Button", b(240, 1680), semantics = mapOf("actions" to "OnClick", "text" to "0.5"))

    assertTrue(DuplicateSpeakableTextCheck.check(context(distinct)).isEmpty())
    assertTrue(DuplicateSpeakableTextCheck.check(context(blankBtns)).isEmpty())
    assertTrue(
      DuplicateSpeakableTextCheck.check(
          context(
            col(
              goneBtn,
              zeroAlphaText,
              hiddenChildBtn,
              goneChildBtn,
              hiddenSubtreeBtn,
              clearedParamText,
              scrollClick1,
              scrollClick2,
              realAlert,
            )
          )
        )
        .isEmpty()
    )
    assertDup(matching, "\"Expanded, Details\"")
    assertDup(col(stateOnlySlider, halfBtn), "\"0.5\" is identical to that of 1 other item(s).")
  }

  /** Verifies Compose `toggleableState` (`Switch`, `Checkbox`, `Indeterminate`) and non-`Tab` `selected` state fallbacks. */
  @Test
  fun usesComposeToggleableAndSelectedStateFallbacks() {
    val swOn = toggle("Switch", "On", "Alerts", b(0, 0))
    val swOff = toggle("Switch", "Off", "Alerts", b(0, 120))
    val swOffDup = toggle("Switch", "Off", "Alerts", b(480, 120))
    val swOnDup = toggle("Switch", "On", "Alerts", b(240, 0))
    val cbOn = toggle("Checkbox", "On", "Terms", b(0, 240))
    val cbOnDup = toggle("Checkbox", "On", "Terms", b(240, 240))
    val cbOff1 = toggle("Checkbox", "Off", "Terms", b(0, 360))
    val cbOff2 = toggle("Checkbox", "Off", "Terms", b(140, 360))
    val tri1 = toggle("Checkbox", "Indeterminate", "All", b(0, 480))
    val tri2 = toggle("Checkbox", "Indeterminate", "All", b(240, 480))
    val override = toggle("Switch", "On", "Alerts", b(240, 120), mapOf("stateDescription" to "Muted"))
    val radioSel = node("Spacer", b(0, 600), semantics = mapOf("role" to "RadioButton", "selected" to "true", "text" to "Opt"))
    val selOptBtn = node("Button", b(240, 600), semantics = mapOf("actions" to "OnClick", "text" to "Selected, Opt"))
    val radioUnsel1 =
      node("Spacer", b(0, 720), semantics = mapOf("role" to "RadioButton", "selected" to "false", "actions" to "OnClick", "text" to "Opt"))
    val radioUnsel2 =
      node(
        "Spacer",
        b(240, 720),
        semantics = mapOf("role" to "RadioButton", "selected" to "false", "actions" to "OnClick", "text" to "Opt"),
      )
    val tabSel = node("Tab", b(0, 840), semantics = mapOf("role" to "Tab", "selected" to "true", "actions" to "OnClick", "text" to "Home"))
    val selHomeBtn = node("Button", b(240, 840), semantics = mapOf("actions" to "OnClick", "text" to "Selected, Home"))

    assertTrue(
      DuplicateSpeakableTextCheck.check(context(col(swOn, swOff, cbOn, cbOff1, override, radioSel, radioUnsel1, tabSel, selHomeBtn)))
        .isEmpty()
    )
    assertDup(row(swOn, swOnDup), "\"On, Alerts\"")
    assertDup(row(swOff, swOffDup), "\"Off, Alerts\"")
    assertDup(row(cbOn, cbOnDup), "\"Checked, Terms\"")
    assertDup(col(cbOff1, cbOff2), "\"Not checked, Terms\"")
    assertDup(row(tri1, tri2), "\"Partially checked, All\"")
    assertDup(row(radioSel, selOptBtn), "\"Selected, Opt\"")
    assertDup(row(radioUnsel1, radioUnsel2), "\"Not selected, Opt\"")
  }

  /** Verifies `OnLongClick`-only nodes do not emit clickable warnings, matching ATF 4.1.1. */
  @Test
  fun treatsLongClickOnlyNodesAsNonClickableLikeAtf() {
    val long1 = node("Box", b(0, 0), semantics = mapOf("actions" to "OnLongClick", "text" to "Archive"))
    val long2 = node("Box", b(0, 220), semantics = mapOf("actions" to "OnLongClick", "text" to "Archive"))
    val tap = node("Button", b(0, 440), semantics = mapOf("actions" to "OnClick", "text" to "Archive"))

    assertTrue(DuplicateSpeakableTextCheck.check(context(col(long1, long2))).isEmpty())
    assertEquals("Button", assertDup(col(long1, tap), "\"Archive\" is identical to that of 1 other item(s)."))
  }

  /** Verifies that repeated child text inside a clickable container is preserved in order rather than deduplicated. */
  @Test
  fun preservesRepeatedChildStringsInSubtreeSpeakableText() {
    val row1 =
      node(
        "Row",
        b(0, 0, 300, 100),
        semantics = mapOf("actions" to "OnClick"),
        children = listOf(txt("0", b(0, 0, 100, 100)), txt("0", b(120, 0, 100, 100))),
      )
    val row2 =
      node(
        "Row",
        b(0, 120, 300, 100),
        semantics = mapOf("actions" to "OnClick"),
        children = listOf(txt("0", b(0, 120, 100, 100)), txt("0", b(120, 120, 100, 100))),
      )
    val singleZero =
      node("Button", b(0, 240, 300, 100), semantics = mapOf("actions" to "OnClick"), children = listOf(txt("0", b(20, 250, 100, 80))))

    assertTrue(DuplicateSpeakableTextCheck.check(context(col(row1, singleZero))).isEmpty())
    assertDup(col(row1, row2), "\"0, 0\" is identical to that of 1 other item(s).")
  }

  /** Verifies classic XML View duplicates, overlapping View siblings, View `checkable`/`checked` states, and ignoring `toggleableState`. */
  @Test
  fun handlesClassicViewDuplicatesOverlapsAndCheckableStates() {
    val imgBtn =
      node(
        "android.widget.ImageButton",
        b(0, 0, 150, 150),
        semantics =
          mapOf(
            "accessibilityClassName" to "android.widget.ImageButton",
            "clickable" to "true",
            "contentDescription" to "Delete",
            "toggleableState" to "On",
          ),
      )
    val textView =
      node(
        "android.widget.TextView",
        b(200, 0, 300, 150),
        semantics = mapOf("accessibilityClassName" to "android.widget.TextView", "text" to "Delete"),
      )
    val overlapBtn1 =
      node(
        "android.widget.Button",
        b(0, 200),
        semantics = mapOf("accessibilityClassName" to "android.widget.Button", "clickable" to "true", "text" to "Agree"),
      )
    val overlapBtn2 =
      node(
        "android.widget.Button",
        b(0, 200),
        semantics = mapOf("accessibilityClassName" to "android.widget.Button", "clickable" to "true", "text" to "Agree"),
      )
    val overlapTxt1 =
      node("android.widget.TextView", b(0, 420), semantics = mapOf("accessibilityClassName" to "android.widget.TextView", "text" to "Tag"))
    val overlapTxt2 =
      node("android.widget.TextView", b(0, 420), semantics = mapOf("accessibilityClassName" to "android.widget.TextView", "text" to "Tag"))
    val tagBtn =
      node(
        "android.widget.Button",
        b(240, 420),
        semantics = mapOf("accessibilityClassName" to "android.widget.Button", "clickable" to "true", "text" to "Tag"),
      )
    val cbChecked1 =
      node(
        "android.widget.CheckBox",
        b(0, 640),
        semantics =
          mapOf(
            "accessibilityClassName" to "android.widget.CheckBox",
            "clickable" to "true",
            "checkable" to "true",
            "checked" to "true",
            "text" to "Terms",
          ),
      )
    val cbChecked2 =
      node(
        "android.widget.CheckBox",
        b(240, 640),
        semantics =
          mapOf(
            "accessibilityClassName" to "android.widget.CheckBox",
            "clickable" to "true",
            "checkable" to "true",
            "checked" to "true",
            "text" to "Terms",
          ),
      )
    val cbUnchecked =
      node(
        "android.widget.CheckBox",
        b(480, 640),
        semantics =
          mapOf("accessibilityClassName" to "android.widget.CheckBox", "clickable" to "true", "checkable" to "true", "text" to "Terms"),
      )
    val cbUnchecked2 = cbUnchecked.copy(bounds = b(720, 640))
    val swOn1 =
      node(
        "android.widget.Switch",
        b(0, 860),
        semantics =
          mapOf(
            "accessibilityClassName" to "android.widget.Switch",
            "clickable" to "true",
            "checkable" to "true",
            "checked" to "true",
            "text" to "Wifi",
          ),
      )
    val swOn2 = swOn1.copy(bounds = b(240, 860))
    val swOff1 =
      node(
        "android.widget.Switch",
        b(480, 860),
        semantics =
          mapOf("accessibilityClassName" to "android.widget.Switch", "clickable" to "true", "checkable" to "true", "text" to "Wifi"),
      )
    val swOff2 = swOff1.copy(bounds = b(720, 860))
    val customSwitch1 =
      node(
        "com.example.CustomToggle",
        b(0, 1080),
        semantics =
          mapOf(
            "accessibilityClassName" to "android.widget.Switch",
            "clickable" to "true",
            "checkable" to "true",
            "checked" to "true",
            "text" to "Sync",
          ),
      )
    val customSwitch2 = customSwitch1.copy(bounds = b(240, 1080))
    val matSwitch1 =
      node(
        "com.google.android.material.materialswitch.MaterialSwitch",
        b(480, 1080),
        semantics =
          mapOf(
            "accessibilityClassName" to "android.widget.Switch",
            "clickable" to "true",
            "checkable" to "true",
            "checked" to "true",
            "text" to "Sync",
          ),
      )
    val matSwitch2 = matSwitch1.copy(bounds = b(720, 1080))

    assertDup(
      node("android.widget.LinearLayout", bounds(0, 0, 1080, 400), children = listOf(imgBtn, textView)),
      "\"Delete\" is identical to that of 1 other item(s).",
    )
    assertDup(
      node("android.widget.FrameLayout", bounds(0, 0, 1080, 400), children = listOf(overlapBtn1, overlapBtn2)),
      "\"Agree\" is identical to that of 1 other item(s).",
    )
    assertDup(
      node("android.widget.FrameLayout", bounds(0, 0, 1080, 700), children = listOf(overlapTxt1, overlapTxt2, tagBtn)),
      "\"Tag\" is identical to that of 2 other item(s).",
    )
    assertTrue(
      DuplicateSpeakableTextCheck.check(
          context(node("android.widget.LinearLayout", bounds(0, 0, 1080, 1100), children = listOf(cbChecked1, cbUnchecked, swOn1, swOff1)))
        )
        .isEmpty()
    )
    assertDup(
      node("android.widget.LinearLayout", bounds(0, 0, 1080, 900), children = listOf(cbChecked1, cbChecked2)),
      "\"Checked, Terms\" is identical to that of 1 other item(s).",
    )
    assertDup(
      node("android.widget.LinearLayout", bounds(0, 0, 1080, 900), children = listOf(cbUnchecked, cbUnchecked2)),
      "\"Not checked, Terms\" is identical to that of 1 other item(s).",
    )
    assertDup(
      node("android.widget.LinearLayout", bounds(0, 0, 1080, 1100), children = listOf(swOn1, swOn2)),
      "\"On, Wifi\" is identical to that of 1 other item(s).",
    )
    assertDup(
      node("android.widget.LinearLayout", bounds(0, 0, 1080, 1100), children = listOf(swOff1, swOff2)),
      "\"Off, Wifi\" is identical to that of 1 other item(s).",
    )
    assertDup(
      node("android.widget.LinearLayout", bounds(0, 0, 1080, 1300), children = listOf(customSwitch1, customSwitch2)),
      "\"On, Sync\" is identical to that of 1 other item(s).",
    )
    assertDup(
      node("android.widget.LinearLayout", bounds(0, 0, 1080, 1300), children = listOf(matSwitch1, matSwitch2)),
      "\"On, Sync\" is identical to that of 1 other item(s).",
    )
  }

  /** Verifies that disabled controls are still checked, matching ATF `DuplicateSpeakableTextCheck`. */
  @Test
  fun checksDisabledControlsLikeAtf() {
    val chip1 =
      node(
        "AssistChip",
        bounds(0, 0, 300, 126),
        semantics = mapOf("role" to "Button", "disabled" to "true", "actions" to "OnClick"),
        children = listOf(txt("Filter", bounds(24, 30, 276, 96))),
      )
    val chip2 =
      node(
        "AssistChip",
        bounds(320, 0, 620, 126),
        semantics = mapOf("role" to "Button", "disabled" to "true", "actions" to "OnClick"),
        children = listOf(txt("Filter", bounds(344, 30, 596, 96))),
      )

    assertDup(row(chip1, chip2), "\"Filter\" is identical to that of 1 other item(s).")
  }

  /** Verifies that items clipped outside scroll containers or behind a bottom navigation bar are excluded. */
  @Test
  fun ignoresItemsClippedOutsideScrollOrBehindBottomBar() {
    val offscreenScroll =
      node(
        "LazyColumn",
        bounds(0, 0, 1080, 500),
        semantics = mapOf("actions" to "ScrollBy", "scrollAxis" to "vertical"),
        children = listOf(iconBtn("Share", b(0, 50)), iconBtn("Share", b(0, 600))),
      )
    val behindBottomBar =
      col(
        node(
          "LazyColumn",
          bounds(0, 0, 1080, 2340),
          semantics = mapOf("actions" to "ScrollBy", "scrollAxis" to "vertical"),
          children = listOf(txt("Home", b(0, 2200, 400, 60))),
        ),
        node("NavigationBar", bounds(0, 2100, 1080, 2340), children = listOf(iconBtn("Home", b(0, 2150, 200, 150)))),
      )

    assertTrue(DuplicateSpeakableTextCheck.check(context(offscreenScroll)).isEmpty())
    assertTrue(DuplicateSpeakableTextCheck.check(context(behindBottomBar)).isEmpty())
  }

  /** Verifies that `contentDescription` replaces inner text and nested distinct touch targets do not suppress outer text. */
  @Test
  fun replacesInnerTextWithContentDescriptionAndIsolatesNestedTouchTargets() {
    val cdReplacement =
      row(
        node(
          "Button",
          b(0, 0, 400, 200),
          semantics = mapOf("actions" to "OnClick", "contentDescription" to "Search"),
          children = listOf(txt("Go", bounds(20, 50, 380, 150))),
        ),
        iconBtn("Search", b(600)),
      )
    val row1 =
      node(
        "Row",
        bounds(0, 0, 1080, 200),
        semantics = mapOf("actions" to "OnClick", "text" to "Inbox"),
        children =
          listOf(
            node(
              "Button",
              bounds(800, 37, 1026, 163),
              semantics = mapOf("actions" to "OnClick"),
              children = listOf(txt("Archive", bounds(820, 60, 1000, 140))),
            )
          ),
      )
    val row2 =
      node(
        "Row",
        bounds(0, 220, 1080, 420),
        semantics = mapOf("actions" to "OnClick", "text" to "Inbox"),
        children =
          listOf(
            node(
              "Button",
              bounds(800, 257, 1026, 383),
              semantics = mapOf("actions" to "OnClick"),
              children = listOf(txt("Snooze", bounds(820, 280, 1000, 360))),
            )
          ),
      )

    assertDup(cdReplacement, "\"Search\"")
    assertDup(col(row1, row2), "\"Inbox\" is identical to that of 1 other item(s).")
  }

  /**
   * Component-Tree Extension Test: verifies that multi-child clickable `Row` bounds are retained and a non-clickable `Card -> Column ->
   * Text` with merged `semantics["text"]` is not double-counted against another `"Summary"` control.
   */
  @Test
  fun extensionSkipsMergedGrandchildContainerTextAndPreservesSameBoundsDedup() {
    val row1 =
      node(
        "Row",
        bounds(0, 0, 600, 120),
        semantics = mapOf("actions" to "OnClick"),
        children = listOf(node("Icon", bounds(16, 36, 64, 84)), txt("Open details", bounds(80, 36, 300, 84))),
      )
    val row2 =
      node(
        "Row",
        bounds(0, 140, 600, 260),
        semantics = mapOf("actions" to "OnClick"),
        children = listOf(node("Icon", bounds(16, 176, 64, 224)), txt("Open details", bounds(80, 176, 300, 224))),
      )
    val mergedCard =
      node(
        "Card",
        bounds(0, 300, 600, 460),
        semantics = mapOf("text" to "Summary"),
        children = listOf(node("Column", bounds(16, 316, 584, 444), children = listOf(txt("Summary", bounds(16, 316, 300, 380))))),
      )
    val summaryBtn = node("Button", bounds(0, 480, 300, 600), semantics = mapOf("actions" to "OnClick", "text" to "Summary"))
    val unimportantChildCard =
      node(
        "Card",
        bounds(0, 620, 300, 740),
        semantics = mapOf("text" to "Summary"),
        children = listOf(txt("Summary", bounds(16, 636, 200, 700), mapOf("importantForAccessibility" to "no"))),
      )
    val blankChildCard =
      node(
        "Card",
        bounds(0, 760, 300, 880),
        semantics = mapOf("text" to "Summary"),
        children = listOf(txt(" ", bounds(16, 776, 200, 840))),
      )
    val cdOccludedChildCard =
      node(
        "Card",
        bounds(0, 900, 300, 1020),
        semantics = mapOf("text" to "Summary"),
        children =
          listOf(
            node(
              "Box",
              bounds(16, 916, 200, 980),
              semantics = mapOf("contentDescription" to "Badge"),
              children = listOf(txt("1", bounds(16, 916, 100, 980))),
            )
          ),
      )
    val goneChildCard =
      node(
        "Card",
        bounds(0, 1040, 300, 1160),
        semantics = mapOf("text" to "Summary"),
        children = listOf(txt("Summary", bounds(16, 1056, 200, 1120), mapOf("visibility" to "GONE"))),
      )
    val hiddenSubtreeCard =
      node(
        "Card",
        bounds(0, 1180, 300, 1300),
        semantics = mapOf("text" to "Summary"),
        children =
          listOf(
            node(
              "Column",
              bounds(16, 1196, 200, 1260),
              semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true"),
              children = listOf(txt("Summary", bounds(16, 1196, 200, 1260))),
            )
          ),
      )

    val rowIssue = DuplicateSpeakableTextCheck.check(context(col(row1, row2))).single()
    assertEquals(0, rowIssue.viewBounds?.left)
    assertEquals(600, rowIssue.viewBounds?.right)
    assertDup(col(mergedCard, summaryBtn), "\"Summary\" is identical to that of 1 other item(s).")
    assertDup(col(unimportantChildCard, summaryBtn), "\"Summary\" is identical to that of 1 other item(s).")
    assertDup(col(blankChildCard, summaryBtn), "\"Summary\" is identical to that of 1 other item(s).")
    assertDup(col(cdOccludedChildCard, summaryBtn), "\"Summary\" is identical to that of 1 other item(s).")
    assertDup(col(goneChildCard, summaryBtn), "\"Summary\" is identical to that of 1 other item(s).")
    assertDup(col(hiddenSubtreeCard, summaryBtn), "\"Summary\" is identical to that of 1 other item(s).")
    assertTrue(DuplicateSpeakableTextCheck.check(context(col(nestedButton("Save", 0)))).isEmpty())
    assertDup(col(nestedButton("Save", 0), nestedButton("Save", 200)), "\"Save\" is identical to that of 1 other item(s).")
  }

  /** Verifies Compose merging containers and selected `RadioButton` focus units merge subtree text without emitting clickable warnings. */
  @Test
  fun mergesNonClickableComposeFocusUnitsAndSelectedRadioButtons() {
    val mergedRow =
      node(
        "Row",
        bounds(0, 0, 600, 120),
        semantics = mapOf("mergingSemantics" to "true"),
        children = listOf(txt("Mail", bounds(0, 0, 200, 120)), txt("Inbox", bounds(220, 0, 500, 120))),
      )
    val mergedRow2 =
      node(
        "Row",
        bounds(0, 140, 600, 260),
        semantics = mapOf("mergingSemantics" to "true"),
        children = listOf(txt("Mail", bounds(0, 140, 200, 260)), txt("Inbox", bounds(220, 140, 500, 260))),
      )
    val mailBtn = node("Button", bounds(0, 280, 300, 400), semantics = mapOf("actions" to "OnClick", "text" to "Mail"))
    val fullBtn = node("Button", bounds(0, 420, 300, 540), semantics = mapOf("actions" to "OnClick", "text" to "Mail, Inbox"))
    val selectedRadio =
      node(
        "Row",
        bounds(0, 560, 400, 680),
        semantics = mapOf("actions" to "OnClick", "role" to "RadioButton", "selected" to "true"),
        children = listOf(txt("Opt", bounds(80, 560, 300, 680))),
      )
    val optBtn = node("Button", bounds(0, 700, 300, 820), semantics = mapOf("actions" to "OnClick", "text" to "Opt"))
    val selOptBtn = node("Button", bounds(0, 840, 300, 960), semantics = mapOf("actions" to "OnClick", "text" to "Selected, Opt"))

    assertTrue(DuplicateSpeakableTextCheck.check(context(col(mergedRow, mergedRow2, mailBtn))).isEmpty())
    assertDup(col(mergedRow, fullBtn), "\"Mail, Inbox\" is identical to that of 1 other item(s).")
    assertTrue(DuplicateSpeakableTextCheck.check(context(col(selectedRadio, optBtn))).isEmpty())
    assertDup(col(selectedRadio, selOptBtn), "\"Selected, Opt\" is identical to that of 1 other item(s).")
  }

  /** Verifies scrollable non-editable containers are ignored while scrollable editable fields and their `EditableText` are preserved. */
  @Test
  fun handlesScrollableEditableFieldsAndPreservesEnteredEditableText() {
    val scrollList =
      node("LazyColumn", b(0, 0), semantics = mapOf("actions" to "OnClick, ScrollBy", "scrollAxis" to "vertical", "text" to "Scroll"))
    val scrollBtn = node("Button", b(240, 0), semantics = mapOf("actions" to "OnClick", "text" to "Scroll"))
    val scrollField1 =
      node(
        "Box",
        b(0, 240),
        semantics = mapOf("actions" to "OnClick, ScrollBy", "scrollAxis" to "horizontal", "editable" to "true", "text" to "Email"),
      )
    val scrollField2 = scrollField1.copy(bounds = b(240, 240))
    val scrollEditView1 =
      node(
        "android.widget.EditText",
        b(0, 480),
        semantics =
          mapOf(
            "accessibilityClassName" to "android.widget.EditText",
            "clickable" to "true",
            "scrollAxis" to "horizontal",
            "text" to "Phone",
          ),
      )
    val scrollEditView2 = scrollEditView1.copy(bounds = b(240, 480))
    val aliceField =
      node(
        "OutlinedTextField",
        bounds(0, 720, 400, 860),
        semantics = mapOf("actions" to "OnClick, SetText", "editable" to "true", "text" to "Alice"),
        children = listOf(txt("Name", bounds(16, 736, 200, 790))),
      )
    val bobField =
      node(
        "OutlinedTextField",
        bounds(0, 880, 400, 1020),
        semantics = mapOf("actions" to "OnClick, SetText", "editable" to "true", "text" to "Bob"),
        children = listOf(txt("Name", bounds(16, 896, 200, 950))),
      )
    val aliceField2 = aliceField.copy(bounds = bounds(440, 720, 840, 860))

    assertTrue(DuplicateSpeakableTextCheck.check(context(col(scrollList, scrollBtn))).isEmpty())
    assertDup(col(scrollField1, scrollField2), "\"Email\" is identical to that of 1 other item(s).")
    assertDup(col(scrollEditView1, scrollEditView2), "\"Phone\" is identical to that of 1 other item(s).")
    assertTrue(DuplicateSpeakableTextCheck.check(context(col(aliceField, bobField))).isEmpty())
    assertDup(col(aliceField, aliceField2), "\"Alice, Name\" is identical to that of 1 other item(s).")
  }

  /** Verifies same-bounds empty/non-tap-clickable Compose wrappers do not suppress inner buttons and nested Views do not self-duplicate. */
  @Test
  fun upgradesSameBoundsComposeWrapperAndStopsAtNestedViewFocusUnits() {
    val emptyOverlay = node("Box", b(0, 0), semantics = mapOf("actions" to "OnClick", "contentDescription" to " "))
    val saveBtnUnderOverlay = node("Button", b(0, 0), semantics = mapOf("actions" to "OnClick", "text" to "Save"))
    val mergingOuterWithBtn =
      node(
        "Box",
        b(0, 240),
        semantics = mapOf("mergingSemantics" to "true"),
        children = listOf(node("Button", b(0, 240), semantics = mapOf("actions" to "OnClick", "text" to "Save"))),
      )
    val saveLabel = txt("Save", b(240, 240))

    val nestedViewBtn =
      node(
        "android.widget.FrameLayout",
        b(0, 480),
        semantics = mapOf("accessibilityClassName" to "android.widget.FrameLayout", "clickable" to "true"),
        children =
          listOf(
            node(
              "android.widget.Button",
              b(0, 480),
              semantics = mapOf("accessibilityClassName" to "android.widget.Button", "clickable" to "true", "text" to "Go"),
            )
          ),
      )
    val viewOuterWithSameBoundsBtn =
      node(
        "android.widget.FrameLayout",
        b(0, 720),
        semantics = mapOf("accessibilityClassName" to "android.widget.FrameLayout", "text" to "Outer"),
        children =
          listOf(
            node(
              "android.widget.TextView",
              b(0, 720),
              semantics = mapOf("accessibilityClassName" to "android.widget.TextView", "clickable" to "true", "text" to "Go"),
            )
          ),
      )
    val outerBtn =
      node(
        "android.widget.Button",
        b(240, 720),
        semantics = mapOf("accessibilityClassName" to "android.widget.Button", "clickable" to "true", "text" to "Outer"),
      )

    assertEquals(
      "Button",
      assertDup(col(emptyOverlay, saveBtnUnderOverlay, saveLabel), "\"Save\" is identical to that of 1 other item(s)."),
    )
    assertEquals("Button", assertDup(col(mergingOuterWithBtn, saveLabel), "\"Save\" is identical to that of 1 other item(s)."))
    assertTrue(DuplicateSpeakableTextCheck.check(context(nestedViewBtn)).isEmpty())
    assertDup(
      node("android.widget.LinearLayout", bounds(0, 0, 1080, 1000), children = listOf(viewOuterWithSameBoundsBtn, outerBtn)),
      "\"Outer\" is identical to that of 1 other item(s).",
    )

    val nonFocusOuterWithBtn =
      node(
        "Box",
        b(0, 960),
        semantics = mapOf("contentDescription" to "Confirm"),
        children = listOf(node("Button", b(0, 960), semantics = mapOf("actions" to "OnClick", "contentDescription" to "Confirm"))),
      )
    val echoedRadio =
      node(
        "Row",
        b(0, 1200),
        semantics = mapOf("actions" to "OnClick", "role" to "RadioButton", "selected" to "false"),
        children =
          listOf(
            node(
              "Row",
              b(0, 1200),
              semantics = mapOf("actions" to "OnClick", "role" to "RadioButton", "selected" to "false"),
              children = listOf(txt("Opt", bounds(40, 1220, 160, 1340))),
            )
          ),
      )
    val echoedEditable =
      node(
        "OutlinedTextField",
        b(0, 1440),
        semantics = mapOf("actions" to "OnClick, SetText", "editable" to "true", "text" to "Alice"),
        children =
          listOf(
            node(
              "Box",
              b(0, 1440),
              semantics = mapOf("actions" to "OnClick, SetText", "editable" to "true", "text" to "Alice"),
              children = listOf(txt("Name", bounds(40, 1460, 160, 1520))),
            )
          ),
      )

    assertTrue(DuplicateSpeakableTextCheck.check(context(col(nonFocusOuterWithBtn))).isEmpty())
    assertEquals(
      "Button",
      assertDup(col(nonFocusOuterWithBtn, txt("Confirm", b(240, 960))), "\"Confirm\" is identical to that of 1 other item(s)."),
    )
    assertTrue(DuplicateSpeakableTextCheck.check(context(col(echoedRadio, txt("Not selected, Not selected, Opt", b(240, 1200))))).isEmpty())
    assertDup(col(echoedRadio, txt("Not selected, Opt", b(240, 1200))), "\"Not selected, Opt\" is identical to that of 1 other item(s).")
    assertTrue(DuplicateSpeakableTextCheck.check(context(col(echoedEditable, txt("Alice, Alice, Name", b(240, 1440))))).isEmpty())
    assertDup(col(echoedEditable, txt("Alice, Name", b(240, 1440))), "\"Alice, Name\" is identical to that of 1 other item(s).")
  }
}
