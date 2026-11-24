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
import com.android.tools.uicheck.ProjectSourceFile
import com.android.tools.uicheck.snapshot.UiCheckBounds
import com.android.tools.uicheck.snapshot.UiCheckSourceLocation
import com.android.tools.visuallint.VisualLintErrorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemUiCheckTest {

  /** Builds a 1920x1200px tablet context at 240dpi (24dp status and navigation bars are 36px tall). */
  private fun tablet(vararg nodes: ComponentTreeNode) =
    context(*nodes, screenWidthPx = 1920, screenHeightPx = 1200, densityDpi = 240, showSystemUi = true)

  /** Builds a 1080x2340px phone context at 420dpi (24dp status and navigation bars are 63px tall). */
  private fun phone(vararg nodes: ComponentTreeNode) = context(*nodes, showSystemUi = true)

  /**
   * Baseline (`SystemUiAnalyzer`): verifies that `SystemUiCheck.check` returns empty when `showSystemUi` is false or screen height is below
   * `statusBarHeightPx + 2 * navBarHeightPx`, and runs at the exact minimum height.
   */
  @Test
  fun ignoresSystemBarsWhenDisabledOrScreenTooShort() {
    val button = node("Button", bounds(0, 4, 600, 40))
    val disabledCtx = context(button, screenWidthPx = 1920, screenHeightPx = 1200, densityDpi = 240, showSystemUi = false)
    assertTrue(SystemUiCheck.check(disabledCtx).isEmpty())

    // At 240dpi, statusBar (36px) + 2 * navBar (72px) = 108px: 107px is skipped, 108px is checked.
    assertTrue(
      SystemUiCheck.check(context(button, screenWidthPx = 400, screenHeightPx = 107, densityDpi = 240, showSystemUi = true)).isEmpty()
    )
    assertEquals(
      listOf("Button is covered by System UI"),
      SystemUiCheck.check(context(button, screenWidthPx = 400, screenHeightPx = 108, densityDpi = 240, showSystemUi = true)).map {
        it.message
      },
    )
  }

  /**
   * Baseline (`SystemUiAnalyzer`): verifies that a visible button overlapping the top status bar is reported once with its source location,
   * bounds, and class name while `GONE` and same-bounds duplicates are skipped.
   */
  @Test
  fun reportsButtonUnderStatusBar() {
    val goneButton = node("Button", bounds(0, 4, 300, 80), semantics = mapOf("visibility" to "GONE"))
    val duplicateButtonA = node("Button", bounds(320, 4, 600, 80), sourceLocation = sourceLoc("Screen.kt", 12, "com.example"))
    val duplicateButtonB = node("Button", bounds(320, 4, 600, 80))
    val root = node("Box", bounds(0, 0, 1920, 1200), children = listOf(goneButton, duplicateButtonA, duplicateButtonB))
    val userCode = UserCodeFilter(listOf(ProjectSourceFile("Screen.kt", "com.example")))
    val ctx =
      context(
        root,
        screenWidthPx = 1920,
        screenHeightPx = 1200,
        densityDpi = 240,
        showSystemUi = true,
        sourceLocations = SourceLocations.resolve(listOf(root), userCode),
      )
    val issue = SystemUiCheck.check(ctx).single()

    assertEquals(VisualLintErrorType.SYSTEM_UI, issue.errorType)
    assertEquals("Button is covered by System UI", issue.message)
    assertEquals(UiCheckBounds(320, 4, 600, 80), issue.viewBounds)
    assertEquals("Button", issue.viewClassName)
    assertEquals(UiCheckSourceLocation("Screen.kt", 12, "Button"), issue.sourceLocation)
  }

  /** Baseline (`SystemUiAnalyzer`): verifies that text overlapping the 24dp (36px at 240dpi) bottom gesture navigation bar is reported. */
  @Test
  fun reportsTextUnderNavigationBar() {
    val text = node("Text", bounds(0, 1170, 400, 1195), semantics = mapOf("text" to "Footer"))

    assertEquals(listOf("Text is covered by System UI"), SystemUiCheck.check(tablet(text)).map { it.message })
  }

  /**
   * Baseline (`SystemUiAnalyzer`): verifies float-to-int truncation of 24dp system bar heights (`Layout$Builder.getDimension`) at
   * fractional densities such as `213dpi` (`24 * 213 / 160 = 31.95` -> `31px`, vs `32px` if rounded).
   */
  @Test
  fun truncatesFractionalSystemBarHeightsAtTvDpi() {
    // On a 400x1000 screen at 213dpi, status bar is 0..31px and nav bar is 969..1000px.
    val cleanRoot =
      node(
        "Box",
        bounds(0, 0, 400, 1000),
        children = listOf(node("Text", bounds(0, 31, 200, 969), semantics = mapOf("text" to "Exact"))),
      )
    assertTrue(
      SystemUiCheck.check(context(cleanRoot, screenWidthPx = 400, screenHeightPx = 1000, densityDpi = 213, showSystemUi = true)).isEmpty()
    )

    val overlapRoot =
      node(
        "Box",
        bounds(0, 0, 400, 1000),
        children =
          listOf(
            node("Text", bounds(0, 30, 200, 80), semantics = mapOf("text" to "Top")),
            node("Button", bounds(0, 920, 200, 970)),
          ),
      )
    assertEquals(
      listOf("Text is covered by System UI", "Button is covered by System UI"),
      SystemUiCheck.check(context(overlapRoot, screenWidthPx = 400, screenHeightPx = 1000, densityDpi = 213, showSystemUi = true)).map {
        it.message
      },
    )
  }

  /**
   * Baseline (`SystemUiAnalyzer`): verifies classic View `TextView` subclasses (including inside a `ViewGroup` named `Button`) and Compose
   * `Role.Button` controls (`ElevatedAssistChip`, custom `PrimaryCta`, clickable `Row` with `Role.Button`, and a trailing `IconButton`
   * inside `OutlinedTextField`) are checked, while `ImageButton`, Compose `TextField` inner `Text` labels, clickable layout containers
   * without `Role.Button`, and non-`Role.Button` controls (`RadioButton`, `IconToggleButton`, `NavigationBarItem`) are excluded.
   */
  @Test
  fun reportsXmlCheckBoxAndEditTextUnderSystemBarsAndIgnoresImageButton() {
    val checkBox =
      node("android.widget.CheckBox", bounds(16, 4, 240, 60), semantics = mapOf("accessibilityClassName" to "android.widget.CheckBox"))
    val editText =
      node("android.widget.EditText", bounds(16, 1170, 500, 1198), semantics = mapOf("accessibilityClassName" to "android.widget.EditText"))
    val customText =
      node("com.example.CustomLabel", bounds(300, 4, 500, 60), semantics = mapOf("accessibilityClassName" to "android.widget.TextView"))
    val viewGroupNamedButton =
      node(
        "com.example.Button",
        bounds(510, 4, 590, 60),
        semantics = mapOf("isViewGroup" to "true", "accessibilityClassName" to "android.widget.FrameLayout"),
        children =
          listOf(
            node(
              "android.widget.TextView",
              bounds(514, 4, 586, 56),
              semantics = mapOf("accessibilityClassName" to "android.widget.TextView"),
            )
          ),
      )
    val imageButton =
      node(
        "android.widget.ImageButton",
        bounds(600, 4, 660, 60),
        semantics = mapOf("accessibilityClassName" to "android.widget.ImageButton"),
      )
    val composeTextField =
      node(
        "OutlinedTextField",
        bounds(700, 4, 950, 60),
        children =
          listOf(
            node(
              "Box",
              bounds(716, 12, 860, 48),
              children = listOf(node("Text", bounds(716, 12, 860, 48), semantics = mapOf("text" to "Label"))),
            ),
            realIconButton(bounds(880, 4, 944, 60)),
          ),
      )
    val composeRadio = realRadioButton(bounds(960, 4, 1013, 57))
    val iconToggleButton = realIconToggleButton(bounds(1020, 4, 1080, 60))
    val elevatedChip = realElevatedAssistChip(bounds(1100, 20, 1300, 84), textTop = 40, textBottom = 68)
    val customRoleButton =
      node(
        "PrimaryCta",
        bounds(1320, 4, 1480, 60),
        semantics = mapOf("role" to "Button", "actions" to "OnClick"),
        children = listOf(node("Spacer", bounds(1324, 8, 1476, 56))),
      )
    val clickableRoleButtonRow =
      node(
        "Row",
        bounds(1500, 4, 1650, 100),
        semantics = mapOf("role" to "Button", "actions" to "OnClick", "mergingSemantics" to "true"),
        children = listOf(node("Text", bounds(1510, 10, 1640, 50), semantics = mapOf("text" to "Action"))),
      )
    val nonMergingRoleButtonColumn =
      node(
        "Column",
        bounds(1660, 4, 1780, 100),
        semantics = mapOf("role" to "Button"),
        children =
          listOf(
            node(
              "Box",
              bounds(1670, 10, 1770, 90),
              children =
                listOf(
                  node("BasicText", bounds(1670, 10, 1770, 30), semantics = mapOf("text" to "Under bar")),
                  node("Text", bounds(1670, 50, 1770, 90), semantics = mapOf("text" to "Clear")),
                ),
            )
          ),
      )
    val clickableBoxWithoutRole =
      node(
        "Box",
        bounds(1790, 4, 1900, 100),
        semantics = mapOf("actions" to "OnClick"),
        children = listOf(node("Text", bounds(1800, 50, 1890, 90), semantics = mapOf("text" to "Safe"))),
      )
    // NavigationBarItem container touches the 1164..1200px nav bar, while item 1's Text (1120..1150) clears it and item 2's Text overlaps.
    val clearNavItem = realNavigationBarItem(left = 0, itemBottom = 1200, textTop = 1120, textBottom = 1150, label = "Home")
    val overlapNavItem = realNavigationBarItem(left = 400, itemBottom = 1200, textTop = 1150, textBottom = 1180, label = "Settings")
    val root =
      node(
        "android.widget.FrameLayout",
        bounds(0, 0, 1920, 1200),
        children =
          listOf(
            checkBox,
            editText,
            customText,
            viewGroupNamedButton,
            imageButton,
            composeTextField,
            composeRadio,
            iconToggleButton,
            elevatedChip,
            customRoleButton,
            clickableRoleButtonRow,
            nonMergingRoleButtonColumn,
            clickableBoxWithoutRole,
            clearNavItem,
            overlapNavItem,
          ),
      )

    assertEquals(
      listOf(
        "CheckBox is covered by System UI",
        "EditText is covered by System UI",
        "CustomLabel is covered by System UI",
        "TextView is covered by System UI",
        "IconButton is covered by System UI",
        "ElevatedAssistChip is covered by System UI",
        "PrimaryCta is covered by System UI",
        "Row is covered by System UI",
        "BasicText is covered by System UI",
        "Text is covered by System UI",
      ),
      SystemUiCheck.check(tablet(root)).map { it.message },
    )
  }

  /**
   * Baseline (`SystemUiAnalyzer`): verifies exact 0px-touching system bar edges (`36..1164` at 240dpi) and horizontally off-screen pager
   * items pass, while 1px overlaps (`top = 35` or `bottom = 1165`) are reported.
   */
  @Test
  fun ignoresContentBetweenSystemBarsAndOffScreenPages() {
    val exactSafeButton = node("Button", bounds(0, 36, 600, 1164))
    val offScreenPageText = node("Text", bounds(1920, 4, 2200, 60), semantics = mapOf("text" to "Next page"))
    val cleanRoot = node("Box", bounds(0, 0, 1920, 1200), children = listOf(exactSafeButton, offScreenPageText))
    assertTrue(SystemUiCheck.check(tablet(cleanRoot)).isEmpty())

    val onePxTop = node("Button", bounds(0, 35, 600, 100))
    val onePxBottom = node("Text", bounds(0, 1100, 400, 1165), semantics = mapOf("text" to "Edge"))
    val edgeRoot = node("Box", bounds(0, 0, 1920, 1200), children = listOf(onePxTop, onePxBottom))
    assertEquals(
      listOf("Button is covered by System UI", "Text is covered by System UI"),
      SystemUiCheck.check(tablet(edgeRoot)).map { it.message },
    )
  }

  /**
   * Component-Tree Extension Test: verifies that scrolled-off items in a real exported `LazyColumn` hierarchy (bounded directly or clipped
   * above an external `NavigationBar`) are clipped before checking System UI overlap, while unclipped list items are reported.
   */
  @Test
  fun extensionClipsScrollableChildrenToViewportBeforeCheckingSystemBars() {
    // Bounded LazyColumn ends at y = 1150 (above the 1164..1200px nav bar); item extends to y = 1250.
    val partiallyScrolledItem = node("Text", bounds(0, 1080, 400, 1250), semantics = mapOf("text" to "Item"))
    val boundedRoot =
      node("Box", bounds(0, 0, 1920, 1200), children = listOf(realLazyColumn(bounds(0, 100, 600, 1150), listOf(partiallyScrolledItem))))
    assertTrue(SystemUiCheck.check(tablet(boundedRoot)).isEmpty())

    // Positive control: when the LazyColumn extends to y = 1200 without a bottom bar, the item is reported with viewport-clipped bounds.
    val unclippedRoot =
      node("Box", bounds(0, 0, 1920, 1200), children = listOf(realLazyColumn(bounds(0, 100, 600, 1200), listOf(partiallyScrolledItem))))
    val unclippedIssue = SystemUiCheck.check(tablet(unclippedRoot)).single()
    assertEquals("Text is covered by System UI", unclippedIssue.message)
    assertEquals(UiCheckBounds(0, 1080, 400, 1200), unclippedIssue.viewBounds)

    // When an external NavigationBar sits at y = 1080..1200, VisibleNodes clips the full-screen LazyColumn above y = 1080.
    val itemBehindNavBar = node("Text", bounds(0, 1170, 400, 1195), semantics = mapOf("text" to "Behind bar"))
    val withNavBarRoot =
      node(
        "Box",
        bounds(0, 0, 1920, 1200),
        children =
          listOf(realLazyColumn(bounds(0, 100, 600, 1200), listOf(itemBehindNavBar)), node("NavigationBar", bounds(0, 1080, 1920, 1200))),
      )
    assertTrue(SystemUiCheck.check(tablet(withNavBarRoot)).isEmpty())
  }

  /**
   * Component-Tree Extension Test: verifies `isInsetBySystemDecorationsExtension` at exact `63..2277` boundaries (ignoring invisible or
   * zero-sized sibling roots), while checking roots at `top = 62` or `bottom = 2278`.
   */
  @Test
  fun extensionSkipsWhenContentRootIsInsetBySystemDecorations() {
    // Exact boundary 63..2277 at 420dpi on 1080x2340 (with safe top=63, GONE top=4, off-screen horizontal/above children, and a scrolled
    // LazyColumn whose viewport-clipped item has raw top=20) is still treated as DecorView-inset alongside 0x0 ViewStub and GONE roots.
    val overflowChild = node("Button", bounds(24, 2290, 600, 2360))
    val safeTopChild = node("Text", bounds(24, 63, 200, 120), semantics = mapOf("text" to "Header"))
    val goneTopChild = node("Button", bounds(24, 4, 200, 50), semantics = mapOf("visibility" to "GONE"))
    val offScreenRightChild = node("Text", bounds(1080, 4, 1400, 50), semantics = mapOf("text" to "Next page"))
    val aboveScreenChild = node("Text", bounds(24, -40, 200, 0), semantics = mapOf("text" to "Above"))
    val scrolledList =
      realLazyColumn(bounds(0, 210, 1080, 2277), listOf(node("Text", bounds(0, 20, 400, 250), semantics = mapOf("text" to "Scrolled"))))
    val exactInsetRoot =
      node(
        "Column",
        bounds(0, 63, 1080, 2277),
        modifiers = mapOf("padding" to "16.0.dp"),
        children = listOf(safeTopChild, goneTopChild, offScreenRightChild, aboveScreenChild, scrolledList, overflowChild),
      )
    val scrollableInsetRoot =
      node(
        "Column",
        bounds(0, 63, 1080, 2277),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(node("Text", bounds(24, 4, 400, 50), semantics = mapOf("text" to "Scrolled off")), overflowChild),
      )
    val viewStubRoot = node("android.view.ViewStub", bounds(0, 0, 0, 0))
    val goneRoot = node("Box", bounds(0, 0, 1080, 2340), semantics = mapOf("visibility" to "GONE"))
    assertTrue(SystemUiCheck.check(phone(exactInsetRoot, scrollableInsetRoot, viewStubRoot, goneRoot)).isEmpty())

    // 1px past either boundary (`top = 62` or `bottom = 2278`) is no longer treated as DecorView-inset.
    val onePxAboveStatus = node("Column", bounds(0, 62, 1080, 2277), children = listOf(node("Button", bounds(24, 4, 600, 50))))
    assertEquals(listOf("Button is covered by System UI"), SystemUiCheck.check(phone(onePxAboveStatus)).map { it.message })

    val onePxIntoNav = node("Column", bounds(0, 63, 1080, 2278), children = listOf(node("Button", bounds(24, 2290, 600, 2335))))
    assertEquals(listOf("Button is covered by System UI"), SystemUiCheck.check(phone(onePxIntoNav)).map { it.message })

    // A non-scrollable root carrying a nested negative-offset child intersecting the top status bar band is not skipped.
    val nestedTopOverflow = node("Row", bounds(0, 63, 1080, 200), children = listOf(node("Button", bounds(24, 4, 600, 50))))
    val topOverflowRoot = node("Box", bounds(0, 63, 1080, 2277), children = listOf(nestedTopOverflow))
    assertEquals(listOf("Button is covered by System UI"), SystemUiCheck.check(phone(topOverflowRoot)).map { it.message })
  }

  /**
   * Component-Tree Extension Test: verifies that standalone leaf targets, mixed inset/full-screen root pairs, and real Material 3 `Button`
   * subtrees (`stopAt`) behave accurately under `isInsetBySystemDecorationsExtension` and traversal.
   */
  @Test
  fun extensionDoesNotTreatOffsetLeavesOrSubStatusBarFramesAsDecorationsInset() {
    // Both roots sit inside 63..2277px, but `safeRootText` is a target leaf rather than a `DecorView` content frame, so `overflowColumn`'s
    // unclipped child is still checked.
    val safeRootText = node("Text", bounds(0, 63, 300, 2277), semantics = mapOf("text" to "Safe"))
    val overflowColumn =
      node(
        "Column",
        bounds(300, 63, 1080, 2277),
        children = listOf(node("Text", bounds(316, 2290, 600, 2330), semantics = mapOf("text" to "Overflow"))),
      )
    assertEquals(listOf("Text is covered by System UI"), SystemUiCheck.check(phone(safeRootText, overflowColumn)).map { it.message })

    // Real exported Material 3 Button (`Button -> Surface -> Box(role=Button) -> Row -> Text`) reports once without double-reporting Text.
    val materialButtonText = node("Text", bounds(63, 2300, 283, 2330), semantics = mapOf("text" to "Label"))
    val materialButtonBox =
      node(
        "Box",
        bounds(0, 2235, 346, 2335),
        semantics = mapOf("role" to "Button", "actions" to "OnClick", "mergingSemantics" to "true"),
        children = listOf(node("Row", bounds(63, 2300, 283, 2330), children = listOf(materialButtonText))),
      )
    val materialButton =
      node(
        "Button",
        bounds(0, 2235, 346, 2335),
        children = listOf(node("Surface", bounds(0, 2235, 346, 2335), children = listOf(materialButtonBox))),
      )
    assertEquals(listOf("Button is covered by System UI"), SystemUiCheck.check(phone(materialButton)).map { it.message })

    val edgeToEdgeCard =
      node("Card", bounds(0, 11, 1080, 500), children = listOf(node("Text", bounds(16, 16, 400, 50), semantics = mapOf("text" to "Title"))))
    assertEquals(listOf("Text is covered by System UI"), SystemUiCheck.check(phone(edgeToEdgeCard)).map { it.message })

    // When one container root is inset and another is full-screen, `roots.all` must not skip the preview.
    val insetContainer = node("Column", bounds(0, 63, 1080, 2277))
    val fullScreenContainer =
      node("Column", bounds(0, 0, 1080, 2340), children = listOf(node("Text", bounds(16, 4, 300, 50), semantics = mapOf("text" to "Top"))))
    assertEquals(listOf("Text is covered by System UI"), SystemUiCheck.check(phone(insetContainer, fullScreenContainer)).map { it.message })
  }

  /**
   * Verifies real exported Material 3 `TopAppBar` and `BottomAppBar` trees: properly inset bars keep their children out of the 24dp (63px
   * at 420dpi) system bar bands, whereas un-inset bars (such as `WindowInsets(0)` or classic XML app bars) report overlapping children.
   */
  @Test
  fun reportsUninsetAppBarChildrenAndIgnoresProperlyInsetAppBars() {
    val insetTopBar =
      realTopAppBar(
        layoutTop = 63,
        layoutBottom = 231,
        titleTop = 110,
        titleBottom = 184,
        actionTop = 116,
        actionBottom = 179,
      )
    val insetBottomBar = realBottomAppBar(iconTop = 2186, iconBottom = 2291)
    val cleanScaffold = node("Box", bounds(0, 0, 1080, 2400), children = listOf(insetTopBar, insetBottomBar))
    val cleanContext = context(cleanScaffold, screenWidthPx = 1080, screenHeightPx = 2400, densityDpi = 420, showSystemUi = true)
    assertTrue(SystemUiCheck.check(cleanContext).isEmpty())

    // With WindowInsets(0), TopAppBarLayout starts at y = 0 (title at y = 47 < 63px) and BottomAppBar action shifts into y = 2249..2354.
    val uninsetTopBar =
      realTopAppBar(
        layoutTop = 0,
        layoutBottom = 168,
        titleTop = 47,
        titleBottom = 121,
        actionTop = 53,
        actionBottom = 116,
      )
    val uninsetBottomBar = realBottomAppBar(iconTop = 2249, iconBottom = 2354)
    val overlappingScaffold = node("Box", bounds(0, 0, 1080, 2400), children = listOf(uninsetTopBar, uninsetBottomBar))
    val overlapContext = context(overlappingScaffold, screenWidthPx = 1080, screenHeightPx = 2400, densityDpi = 420, showSystemUi = true)
    assertEquals(
      listOf("Text is covered by System UI", "IconButton is covered by System UI", "IconButton is covered by System UI"),
      SystemUiCheck.check(overlapContext).map { it.message },
    )

    val xmlBottomAppBar =
      node(
        "com.google.android.material.bottomappbar.BottomAppBar",
        bounds(0, 1120, 1920, 1200),
        children =
          listOf(
            node(
              "android.widget.Button",
              bounds(24, 1170, 240, 1198),
              semantics = mapOf("id" to "xml_action", "accessibilityClassName" to "android.widget.Button"),
            )
          ),
      )
    val xmlRoot = node("android.widget.FrameLayout", bounds(0, 0, 1920, 1200), children = listOf(xmlBottomAppBar))
    assertEquals(listOf("Button (xml_action) is covered by System UI"), SystemUiCheck.check(tablet(xmlRoot)).map { it.message })
  }

  /**
   * Verifies real exported Compose `Modifier.padding` bounds: `standalone-render` exports `LayoutNode.coordinates`, which already excludes
   * `Modifier.padding`, so a node padded by 24dp clears the 63px status bar while a node padded by 16dp (`y = 42`) is still reported
   * without double-subtracting padding.
   */
  @Test
  fun usesAlreadyInsetComposePaddingBounds() {
    val clearedText =
      node(
        "Text",
        bounds(0, 63, 400, 126),
        semantics = mapOf("text" to "Cleared"),
        modifiers = mapOf("padding" to "start=0.0.dp, top=24.0.dp, end=0.0.dp, bottom=0.0.dp"),
      )
    val cleanRoot = node("Box", bounds(0, 0, 1080, 2400), children = listOf(clearedText))
    val cleanContext = context(cleanRoot, screenWidthPx = 1080, screenHeightPx = 2400, densityDpi = 420, showSystemUi = true)
    assertTrue(SystemUiCheck.check(cleanContext).isEmpty())

    // At 420dpi, 16.0.dp is 42px: Compose already insets bounds to top = 42 (still < 63px status bar).
    val partiallyPaddedText =
      node(
        "Text",
        bounds(0, 42, 400, 105),
        semantics = mapOf("text" to "Under status bar"),
        modifiers = mapOf("padding" to "start=0.0.dp, top=16.0.dp, end=0.0.dp, bottom=0.0.dp"),
      )
    val uniformPaddedText =
      node(
        "Text",
        bounds(420, 42, 622, 105),
        semantics = mapOf("text" to "Uniform"),
        modifiers = mapOf("padding" to "16.0.dp"),
      )
    val overlapRoot = node("Box", bounds(0, 0, 1080, 2400), children = listOf(partiallyPaddedText, uniformPaddedText))
    val overlapContext = context(overlapRoot, screenWidthPx = 1080, screenHeightPx = 2400, densityDpi = 420, showSystemUi = true)
    assertEquals(
      listOf("Text is covered by System UI", "Text is covered by System UI"),
      SystemUiCheck.check(overlapContext).map { it.message },
    )
  }

  /** Verifies that component names with markup characters are HTML-escaped in the description while the message stays plain text. */
  @Test
  fun escapesViewNameInDescription() {
    val button = node("Button", bounds(0, 4, 300, 80), semantics = mapOf("id" to "<b>cta&1"))
    val issue = SystemUiCheck.check(tablet(button)).single()

    val description = issue.description.orEmpty()
    assertTrue(description, description.contains("&lt;b>cta&amp;1"))
    assertFalse(description, description.contains("<b>"))
    assertEquals("Button (<b>cta&1) is covered by System UI", issue.message)
  }

  /**
   * Builds a `TopAppBar` subtree matching the node structure `standalone-render` exports for Material 3 `TopAppBar` on a 1080x2400 preview.
   */
  private fun realTopAppBar(
    layoutTop: Int,
    layoutBottom: Int,
    titleTop: Int,
    titleBottom: Int,
    actionTop: Int,
    actionBottom: Int,
  ): ComponentTreeNode {
    val title =
      node(
        "Box",
        bounds(43, titleTop, 318, titleBottom),
        modifiers = mapOf("padding" to "start=4.0.dp, top=0.0.dp, end=4.0.dp, bottom=0.0.dp"),
        children =
          listOf(
            node(
              "ProvideContentColorTextStyle",
              bounds(43, titleTop, 318, titleBottom),
              children = listOf(node("Text", bounds(43, titleTop, 318, titleBottom), semantics = mapOf("text" to "Dashboard"))),
            )
          ),
      )
    val action =
      node(
        "Box",
        bounds(1006, actionTop, 1069, actionBottom),
        children =
          listOf(
            node(
              "Row",
              bounds(1006, actionTop, 1069, actionBottom),
              children = listOf(realIconButton(bounds(1007, actionTop, 1070, actionBottom))),
            )
          ),
      )
    val layout =
      node(
        "TopAppBarLayout",
        bounds(0, layoutTop, 1080, layoutBottom),
        modifiers = mapOf("clip" to "true"),
        children =
          listOf(
            node(
              "TopAppBarLayout",
              bounds(0, layoutTop, 1080, layoutBottom),
              modifiers = mapOf("clip" to "true"),
              children = listOf(title, action),
            )
          ),
      )
    return node(
      "TopAppBar",
      bounds(0, 0, 1080, layoutBottom),
      children =
        listOf(
          node(
            "SingleRowTopAppBar",
            bounds(0, 0, 1080, layoutBottom),
            children = listOf(node("Box", bounds(0, 0, 1080, layoutBottom), children = listOf(layout))),
          )
        ),
    )
  }

  /** Builds a `BottomAppBar` subtree matching the node structure `standalone-render` exports for Material 3 `BottomAppBar` on 1080x2400. */
  private fun realBottomAppBar(iconTop: Int, iconBottom: Int): ComponentTreeNode {
    val iconButton = realIconButton(bounds(65, iconTop, 170, iconBottom))
    val row =
      node(
        "Row",
        bounds(11, iconTop - 48, 1069, iconBottom + 46),
        children = listOf(node("Row", bounds(11, iconTop - 11, 1069, iconBottom + 10), children = listOf(iconButton))),
      )
    val paintedBox =
      node("Box", bounds(0, 2127, 1080, 2400), modifiers = mapOf("background" to "#FFF3EDF7", "clip" to "true"), children = listOf(row))
    val surface = node("Surface", bounds(0, 2127, 1080, 2400), children = listOf(paintedBox))
    return node(
      "BottomAppBar",
      bounds(0, 2127, 1080, 2400),
      children = listOf(node("BottomAppBarLayout", bounds(0, 2127, 1080, 2400), children = listOf(surface))),
    )
  }

  /** Builds a Material 3 `IconButton` subtree (`IconButton -> IconButtonImpl -> Box(Role.Button)`) matching `standalone-render` exports. */
  private fun realIconButton(area: ComponentBounds): ComponentTreeNode {
    val buttonBox = node("Box", area, semantics = mapOf("role" to "Button", "actions" to "OnClick", "mergingSemantics" to "true"))
    return node("IconButton", area, children = listOf(node("IconButtonImpl", area, children = listOf(buttonBox))))
  }

  /**
   * Builds a `LazyColumn` at [area] holding [items], matching the node chain `standalone-render` exports for a real Compose list: no
   * metadata on the outer nodes, and scroll metadata on nested `LazySaveableStateHolderProvider` nodes.
   */
  private fun realLazyColumn(area: ComponentBounds, items: List<ComponentTreeNode>): ComponentTreeNode {
    val scrollSemantics = mapOf("actions" to "ScrollToIndex, ScrollBy", "scrollAxis" to "vertical")
    val scrollModifiers = mapOf("clip" to "true", "scroll" to "true")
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

  /** Builds a Material 3 `NavigationBarItem` subtree matching `standalone-render` exports (`Role.Tab` on inner `Box`, nested `Text`). */
  private fun realNavigationBarItem(left: Int, itemBottom: Int, textTop: Int, textBottom: Int, label: String): ComponentTreeNode {
    val text = node("Text", bounds(left + 128, textTop, left + 217, textBottom), semantics = mapOf("text" to label))
    val layout = node("NavigationBarItemLayout", bounds(left, itemBottom - 160, left + 346, itemBottom), children = listOf(text))
    val tabBox =
      node(
        "Box",
        bounds(left, itemBottom - 160, left + 346, itemBottom),
        semantics = mapOf("role" to "Tab", "selected" to "true", "actions" to "OnClick", "mergingSemantics" to "true"),
        children = listOf(layout),
      )
    return node("NavigationBarItem", bounds(left, itemBottom - 160, left + 346, itemBottom), children = listOf(tabBox))
  }

  /** Builds a Material 3 `RadioButton` subtree (`RadioButton -> Canvas -> Spacer(Role.RadioButton)`) matching `standalone-render`. */
  private fun realRadioButton(area: ComponentBounds): ComponentTreeNode {
    val spacer =
      node(
        "Spacer",
        area,
        semantics = mapOf("role" to "RadioButton", "selected" to "true", "actions" to "OnClick", "mergingSemantics" to "true"),
      )
    return node("RadioButton", area, children = listOf(node("Canvas", area, children = listOf(spacer))))
  }

  /** Builds a Material 3 `IconToggleButton` subtree (`IconToggleButton -> IconToggleButtonImpl -> Box(Role.Checkbox)`). */
  private fun realIconToggleButton(area: ComponentBounds): ComponentTreeNode {
    val box =
      node(
        "Box",
        area,
        semantics = mapOf("role" to "Checkbox", "toggleableState" to "On", "actions" to "OnClick", "mergingSemantics" to "true"),
      )
    return node("IconToggleButton", area, children = listOf(node("IconToggleButtonImpl", area, children = listOf(box))))
  }

  /** Builds a Material 3 `ElevatedAssistChip` subtree (`ElevatedAssistChip -> Surface -> Box(Role.Button) -> Text`). */
  private fun realElevatedAssistChip(area: ComponentBounds, textTop: Int, textBottom: Int): ComponentTreeNode {
    val text = node("Text", bounds(area.left + 24, textTop, area.right - 24, textBottom), semantics = mapOf("text" to "Chip"))
    val box =
      node(
        "Box",
        area,
        semantics = mapOf("role" to "Button", "actions" to "OnClick", "mergingSemantics" to "true"),
        children = listOf(text),
      )
    return node("ElevatedAssistChip", area, children = listOf(node("Surface", area, children = listOf(box))))
  }
}
