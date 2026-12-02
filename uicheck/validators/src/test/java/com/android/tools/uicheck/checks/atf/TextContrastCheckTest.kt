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

import com.android.tools.uicheck.ComponentTreeNode
import com.android.tools.uicheck.checks.bounds
import com.android.tools.uicheck.checks.context
import com.android.tools.uicheck.checks.node
import com.android.tools.visuallint.VisualLintErrorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private data class FontSizeCase(
  val label: String,
  val parameters: Map<String, String>? = null,
  val fontScale: Float = 1.0f,
  val expectIssue: Boolean,
)

private data class ViewCandidateCase(
  val label: String,
  val name: String,
  val accessibilityClassName: String? = null,
  val expectIssue: Boolean,
)

class TextContrastCheckTest {

  /** Medium gray (`#888888` on `#FFFFFF`) has contrast `3.54:1` (passes 3.0 large text, fails 4.5 small text). */
  private val mediumGray = 0xFF888888.toInt()
  private val label = node("Text", bounds(30, 40, 120, 60), semantics = mapOf("text" to "Faint label"))

  /** Runs [TextContrastCheck] on [target] painting an inner glyph bar with [argb]. */
  private fun checkGlyphs(target: ComponentTreeNode, argb: Int, fontScale: Float = 1.0f) =
    TextContrastCheck.check(
      context(
        target,
        screenWidthPx = 200,
        screenHeightPx = 200,
        densityDpi = 160,
        fontScale = fontScale,
        renderedImage =
          solidImage(200, 200).fill(target.bounds.left + 10, target.bounds.top + 4, target.bounds.right - 10, target.bounds.top + 16, argb),
      )
    )

  /** Verifies that small text below 4.5:1 contrast is reported with WCAG details. */
  @Test
  fun reportsLowContrastText() {
    val issue = checkGlyphs(label, LIGHT_GRAY).single()

    assertEquals(VisualLintErrorType.ATF, issue.errorType)
    assertEquals("Insufficient text color contrast ratio", issue.message)
    val description = issue.description!!
    assertTrue(description, description.startsWith("The item's text contrast ratio is 1.61."))
    assertTrue(description, description.contains("estimated foreground color of #CCCCCC and an estimated background color of #FFFFFF"))
    assertTrue(description, description.contains("greater than 4.50 for small text, or 3.00 for large text."))
  }

  /** Verifies that high-contrast small text passes. */
  @Test
  fun acceptsHighContrastText() {
    assertTrue(checkGlyphs(label, BLACK).isEmpty())
  }

  /** Verifies that `check` returns empty when `renderedImage` is null. */
  @Test
  fun needsRenderedImage() {
    assertTrue(TextContrastCheck.check(context(label, screenWidthPx = 200, screenHeightPx = 200, densityDpi = 160)).isEmpty())
  }

  /** Verifies WCAG large-text thresholds (`>= 18sp`, or `>= 14sp` bold) and rejection of invalid or non-`sp` sizes. */
  @Test
  fun appliesLargeTextFontSizeRules() {
    val cases =
      listOf(
        FontSizeCase("no fontSize defaults to 4.5:1", expectIssue = true),
        FontSizeCase("18sp uses 3.0:1", parameters = mapOf("fontSize" to "18.0.sp"), expectIssue = false),
        FontSizeCase(
          "20sp at 0.85 fontScale drops to 17dp (4.5:1)",
          parameters = mapOf("fontSize" to "20.0.sp"),
          fontScale = 0.85f,
          expectIssue = true,
        ),
        FontSizeCase(
          "12sp at 2.0 fontScale scales to 24dp (3.0:1)",
          parameters = mapOf("fontSize" to "12.0.sp"),
          fontScale = 2.0f,
          expectIssue = false,
        ),
        FontSizeCase(
          "14sp bold uses 3.0:1",
          parameters = mapOf("fontSize" to "14.0.sp", "fontWeight" to "FontWeight(700)"),
          expectIssue = false,
        ),
        FontSizeCase(
          "14sp semibold keeps 4.5:1",
          parameters = mapOf("fontSize" to "14.0.sp", "fontWeight" to "FontWeight(600)"),
          expectIssue = true,
        ),
        FontSizeCase(
          "13sp bold keeps 4.5:1",
          parameters = mapOf("fontSize" to "13.0.sp", "fontWeight" to "FontWeight(700)"),
          expectIssue = true,
        ),
        FontSizeCase("0.sp ignored", parameters = mapOf("fontSize" to "0.sp"), expectIssue = true),
        FontSizeCase("Infinity.sp ignored", parameters = mapOf("fontSize" to "Infinity.sp"), expectIssue = true),
        FontSizeCase("unitless fontSize ignored", parameters = mapOf("fontSize" to "24.0"), expectIssue = true),
      )

    for (case in cases) {
      val textNode = node("Text", bounds(20, 40, 180, 72), semantics = mapOf("text" to "Sample"), parameters = case.parameters)
      val issues = checkGlyphs(textNode, mediumGray, fontScale = case.fontScale)
      assertEquals(case.label, if (case.expectIssue) 1 else 0, issues.size)
      if (case.label.endsWith("ignored")) {
        assertTrue(case.label, issues.single().description!!.contains("or 3.00 for large text."))
      }
    }

    // Explicit small and large text report their respective single-threshold descriptions.
    val smallNode = node("Text", bounds(20, 40, 180, 72), semantics = mapOf("text" to "Body"), parameters = mapOf("fontSize" to "12.0.sp"))
    val smallDesc = checkGlyphs(smallNode, LIGHT_GRAY).single().description!!
    assertTrue(smallDesc, smallDesc.contains("greater than 4.50 for small text."))
    assertFalse(smallDesc, smallDesc.contains("3.00"))

    val largeNode = node("Text", bounds(20, 40, 180, 72), semantics = mapOf("text" to "Hero"), parameters = mapOf("fontSize" to "24.0.sp"))
    val largeIssue = checkGlyphs(largeNode, LIGHT_GRAY).single()
    assertTrue(largeIssue.description!!, largeIssue.description!!.contains("greater than 3.00 for large text."))
  }

  /** Verifies ATF's `0.01` tolerance: `#767777` (`4.49:1`) passes while `#777777` (`4.48:1`) is flagged. */
  @Test
  fun appliesContrastTolerance() {
    assertTrue(checkGlyphs(label, 0xFF767777.toInt()).isEmpty())
    assertEquals(1, checkGlyphs(label, 0xFF777777.toInt()).size)
  }

  /** Verifies that classic XML `TextView` and `Button` widgets are checked at 4.5:1 with ATF's absent-`textSize` wording. */
  @Test
  fun checksClassicXmlViews() {
    val xmlButton =
      node(
        "android.widget.Button",
        bounds(20, 40, 180, 88),
        semantics = mapOf("text" to "Continue", "accessibilityClassName" to "android.widget.Button", "clickable" to "true"),
      )
    val xmlTextView =
      node(
        "android.widget.TextView",
        bounds(20, 100, 180, 120),
        semantics = mapOf("text" to "Caption", "accessibilityClassName" to "android.widget.TextView"),
      )

    val buttonIssue = checkGlyphs(xmlButton, mediumGray).single()
    assertTrue(buttonIssue.description!!, buttonIssue.description!!.contains("greater than 4.50 for small text, or 3.00 for large text."))
    assertEquals(1, checkGlyphs(xmlTextView, mediumGray).size)
  }

  /** Verifies that classic View candidates include `TextView` subclasses while skipping `Switch` widgets and non-`TextView` Views. */
  @Test
  fun filtersClassicViewCandidates() {
    val cases =
      listOf(
        ViewCandidateCase("EditText", "android.widget.EditText", "android.widget.EditText", expectIssue = true),
        ViewCandidateCase("CheckBox", "android.widget.CheckBox", "android.widget.CheckBox", expectIssue = true),
        ViewCandidateCase("Switch", "android.widget.Switch", "android.widget.Switch", expectIssue = false),
        ViewCandidateCase("SwitchCompat", "androidx.appcompat.widget.SwitchCompat", "android.widget.Switch", expectIssue = false),
        ViewCandidateCase(
          "SwitchCompat fallback",
          "androidx.appcompat.widget.SwitchCompat",
          "android.widget.CompoundButton",
          expectIssue = false,
        ),
        ViewCandidateCase(
          "SwitchMaterial fallback",
          "com.google.android.material.switchmaterial.SwitchMaterial",
          "android.widget.CompoundButton",
          expectIssue = false,
        ),
        ViewCandidateCase(
          "MaterialSwitch fallback",
          "com.google.android.material.materialswitch.MaterialSwitch",
          "android.widget.CompoundButton",
          expectIssue = false,
        ),
        ViewCandidateCase(
          "MaterialSwitch",
          "com.google.android.material.materialswitch.MaterialSwitch",
          "android.widget.Switch",
          expectIssue = false,
        ),
        ViewCandidateCase("CustomSwitch", "com.example.MySwitch", "android.widget.Switch", expectIssue = false),
        ViewCandidateCase("Non-TextView View", "com.example.CustomView", "android.view.View", expectIssue = false),
        ViewCandidateCase("Missing className", "com.example.CustomView", accessibilityClassName = null, expectIssue = false),
      )
    for (case in cases) {
      val semantics = buildMap {
        put("text", "Label")
        case.accessibilityClassName?.let { put("accessibilityClassName", it) }
      }
      val viewNode = node(case.name, bounds(20, 40, 180, 88), semantics = semantics)
      assertEquals(case.label, if (case.expectIssue) 1 else 0, checkGlyphs(viewNode, mediumGray).size)
    }
  }

  /** Verifies that Compose text hidden directly or via a merging ancestor is skipped, while unimportant Views are still checked. */
  @Test
  fun skipsHiddenComposeText() {
    val hiddenLeaf = node("Text", bounds(30, 40, 120, 60), semantics = mapOf("text" to "Hidden", "importantForAccessibility" to "no"))
    val hiddenMergingParent =
      node(
        "Box",
        bounds(20, 30, 140, 70),
        semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true"),
        children = listOf(label),
      )
    val unimportantXmlText =
      node(
        "android.widget.TextView",
        bounds(30, 40, 120, 60),
        semantics = mapOf("text" to "Shown", "accessibilityClassName" to "android.widget.TextView", "importantForAccessibility" to "no"),
      )
    val xmlHiddenParent =
      node(
        "android.widget.FrameLayout",
        bounds(20, 30, 140, 70),
        semantics = mapOf("accessibilityClassName" to "android.widget.FrameLayout", "importantForAccessibility" to "noHideDescendants"),
        children = listOf(unimportantXmlText),
      )

    val goneLeaf = node("Text", bounds(30, 40, 120, 60), semantics = mapOf("text" to "Gone", "visibility" to "GONE"))
    val goneParent = node("Box", bounds(20, 30, 140, 70), semantics = mapOf("visibility" to "GONE"), children = listOf(label))

    assertTrue(checkGlyphs(hiddenLeaf, LIGHT_GRAY).isEmpty())
    assertTrue(checkGlyphs(hiddenMergingParent, LIGHT_GRAY).isEmpty())
    assertTrue(checkGlyphs(goneLeaf, LIGHT_GRAY).isEmpty())
    assertTrue(checkGlyphs(goneParent, LIGHT_GRAY).isEmpty())
    assertEquals(1, checkGlyphs(unimportantXmlText, LIGHT_GRAY).size)
    assertEquals(1, checkGlyphs(xmlHiddenParent, LIGHT_GRAY).size)
  }

  /** Verifies that disabled merging Compose controls and disabled XML views are skipped, while unmerged or nested enabled controls run. */
  @Test
  fun skipsDisabledControls() {
    val disabledButton =
      node(
        "Button",
        bounds(20, 30, 180, 78),
        semantics = mapOf("disabled" to "true", "actions" to "OnClick", "mergingSemantics" to "true"),
        children = listOf(node("Row", bounds(20, 30, 180, 78), children = listOf(label))),
      )
    val disabledNonMergingBox = node("Box", bounds(20, 30, 180, 78), semantics = mapOf("disabled" to "true"), children = listOf(label))
    val disabledCardWithEnabledButton =
      node(
        "Card",
        bounds(20, 30, 180, 78),
        semantics = mapOf("disabled" to "true", "mergingSemantics" to "true"),
        children =
          listOf(
            node(
              "Column",
              bounds(20, 30, 180, 78),
              children =
                listOf(
                  node(
                    "Button",
                    bounds(20, 30, 180, 78),
                    semantics = mapOf("actions" to "OnClick", "mergingSemantics" to "true"),
                    children = listOf(label),
                  )
                ),
            )
          ),
      )
    val disabledCardWithViewInterop =
      node(
        "Card",
        bounds(20, 30, 180, 78),
        semantics = mapOf("disabled" to "true", "mergingSemantics" to "true"),
        children =
          listOf(
            node(
              "android.widget.FrameLayout",
              bounds(20, 30, 180, 78),
              semantics = mapOf("accessibilityClassName" to "android.widget.FrameLayout"),
              children = listOf(label),
            )
          ),
      )
    val disabledXmlText =
      node(
        "android.widget.TextView",
        bounds(30, 40, 120, 60),
        semantics = mapOf("text" to "Disabled", "accessibilityClassName" to "android.widget.TextView", "enabled" to "false"),
      )

    val enabledXmlText =
      node(
        "android.widget.TextView",
        bounds(30, 40, 120, 60),
        semantics = mapOf("text" to "Enabled", "accessibilityClassName" to "android.widget.TextView"),
      )
    val disabledViewGroupWithEnabledText =
      node(
        "android.widget.LinearLayout",
        bounds(20, 30, 140, 70),
        semantics = mapOf("accessibilityClassName" to "android.widget.LinearLayout", "enabled" to "false"),
        children = listOf(enabledXmlText),
      )

    val disabledCardWithEnabledMergingText =
      node(
        "Card",
        bounds(20, 30, 180, 78),
        semantics = mapOf("disabled" to "true", "mergingSemantics" to "true"),
        children =
          listOf(
            node(
              "Button",
              bounds(30, 40, 120, 60),
              semantics = mapOf("text" to "Submit", "mergingSemantics" to "true"),
            )
          ),
      )
    val disabledCardWithDirectXmlText =
      node(
        "Card",
        bounds(20, 30, 180, 78),
        semantics = mapOf("disabled" to "true", "mergingSemantics" to "true"),
        children = listOf(enabledXmlText),
      )

    assertTrue(checkGlyphs(disabledButton, LIGHT_GRAY).isEmpty())
    assertEquals(1, checkGlyphs(disabledNonMergingBox, LIGHT_GRAY).size)
    assertEquals(1, checkGlyphs(disabledCardWithEnabledButton, LIGHT_GRAY).size)
    assertEquals(1, checkGlyphs(disabledCardWithEnabledMergingText, LIGHT_GRAY).size)
    assertEquals(1, checkGlyphs(disabledCardWithViewInterop, LIGHT_GRAY).size)
    assertEquals(1, checkGlyphs(disabledCardWithDirectXmlText, LIGHT_GRAY).size)
    assertTrue(checkGlyphs(disabledXmlText, LIGHT_GRAY).isEmpty())
    assertEquals(1, checkGlyphs(disabledViewGroupWithEnabledText, LIGHT_GRAY).size)
  }

  /**
   * Verifies that merged button containers defer to their inner `Text`, same-bounds text wrappers dedup to one issue, and invisible,
   * disabled, or distinct-bounds clickable descendants do not suppress an ancestor's own semantics text.
   */
  @Test
  fun dedupsMergedAndSameBoundsText() {
    val mergedButton =
      node(
        "Button",
        bounds(10, 20, 190, 80),
        semantics = mapOf("actions" to "OnClick", "text" to "Faint label", "mergingSemantics" to "true"),
        children =
          listOf(
            node(
              "Box",
              bounds(10, 20, 190, 80),
              semantics = mapOf("actions" to "OnClick"),
              children = listOf(node("Row", bounds(20, 30, 180, 70), children = listOf(label))),
            )
          ),
      )
    val mergedImage = solidImage(200, 200).fill(20, 22, 180, 28, LIGHT_GRAY).fill(40, 44, 110, 56, LIGHT_GRAY)
    val mergedIssue =
      TextContrastCheck.check(
          context(mergedButton, screenWidthPx = 200, screenHeightPx = 200, densityDpi = 160, renderedImage = mergedImage)
        )
        .single()
    assertEquals(label.bounds.left, mergedIssue.viewBounds?.left)
    assertEquals(label.bounds.right, mergedIssue.viewBounds?.right)

    // Same-bounds Text + BasicText wrapper emits one issue on the outer Text node.
    val sameBounds =
      node(
        "Text",
        label.bounds,
        semantics = mapOf("text" to "Faint label"),
        children = listOf(node("BasicText", label.bounds, semantics = mapOf("text" to "Faint label"))),
      )
    assertEquals("Text", checkGlyphs(sameBounds, LIGHT_GRAY).single().viewClassName)

    // Same-bounds Text(18.sp) -> BasicText(no fontSize) skips the inner wrapper so it does not false-flag with 4.5:1.
    val largeWrapped =
      node(
        "Text",
        label.bounds,
        semantics = mapOf("text" to "Large label"),
        parameters = mapOf("fontSize" to "18.0.sp"),
        children = listOf(node("BasicText", label.bounds, semantics = mapOf("text" to "Large label"))),
      )
    assertTrue(checkGlyphs(largeWrapped, mediumGray).isEmpty())

    // Skipped outer Text nodes (disabled, hidden, or blank) do not suppress an enabled same-bounds BasicText child.
    val skippedOuterSemantics =
      listOf(
        "disabled" to mapOf("text" to "Disabled outer", "disabled" to "true"),
        "hidden" to mapOf("text" to "Hidden outer", "importantForAccessibility" to "no"),
        "blank" to mapOf("text" to "   "),
      )
    for ((reason, outerSemantics) in skippedOuterSemantics) {
      val skippedOuter =
        node(
          "Text",
          label.bounds,
          semantics = outerSemantics,
          children = listOf(node("BasicText", label.bounds, semantics = mapOf("text" to "Enabled inner"))),
        )
      assertEquals(reason, "BasicText", checkGlyphs(skippedOuter, LIGHT_GRAY).single().viewClassName)
    }

    // Overlapping sibling Compose Text nodes with the same bounds and WCAG threshold deduplicate to one issue.
    val sameBoundsSiblings =
      node(
        "Box",
        label.bounds,
        children =
          listOf(
            node("Text", label.bounds, semantics = mapOf("text" to "First")),
            node("Text", label.bounds, semantics = mapOf("text" to "Second")),
          ),
      )
    assertEquals(1, checkGlyphs(sameBoundsSiblings, LIGHT_GRAY).size)

    // Overlapping sibling Compose Text nodes with different WCAG thresholds are not deduplicated against each other.
    val mixedSizeSiblings =
      node(
        "Box",
        label.bounds,
        children =
          listOf(
            node("Text", label.bounds, semantics = mapOf("text" to "Large"), parameters = mapOf("fontSize" to "18.0.sp")),
            node("Text", label.bounds, semantics = mapOf("text" to "Small"), parameters = mapOf("fontSize" to "12.0.sp")),
          ),
      )
    assertEquals(1, checkGlyphs(mixedSizeSiblings, mediumGray).size)

    // Overlapping classic Views with identical bounds are not deduplicated.
    val stackedViews =
      node(
        "android.widget.FrameLayout",
        label.bounds,
        semantics = mapOf("accessibilityClassName" to "android.widget.FrameLayout"),
        children =
          listOf(
            node(
              "android.widget.TextView",
              label.bounds,
              semantics = mapOf("text" to "Back", "accessibilityClassName" to "android.widget.TextView"),
            ),
            node(
              "android.widget.Button",
              label.bounds,
              semantics = mapOf("text" to "Front", "accessibilityClassName" to "android.widget.Button"),
            ),
          ),
      )
    assertEquals(listOf("TextView", "Button"), checkGlyphs(stackedViews, LIGHT_GRAY).map { it.viewClassName })

    // A non-merging disabled wrapper around an enabled Text still suppresses its ancestor container's duplicate text.
    val outerWithDisabledWrapper =
      node(
        "Card",
        bounds(20, 30, 180, 78),
        semantics = mapOf("text" to "Faint label"),
        children = listOf(node("Box", bounds(25, 35, 175, 75), semantics = mapOf("disabled" to "true"), children = listOf(label))),
      )
    val wrapperIssue = checkGlyphs(outerWithDisabledWrapper, LIGHT_GRAY).single()
    assertEquals(label.bounds.left, wrapperIssue.viewBounds?.left)

    // An outer node with semantics["text"] whose child Texts are invisible, disabled, hidden, blank, inside a nested clickable/merging
    // subtree, or inside a View interop child is still checked.
    val outerWithNonSuppressingChildren =
      node(
        "CustomHeader",
        bounds(10, 10, 190, 90),
        semantics = mapOf("text" to "Header"),
        children =
          listOf(
            node(
              "Button",
              bounds(120, 20, 180, 60),
              semantics = mapOf("actions" to "OnClick", "text" to "Edit"),
              children = listOf(node("Text", bounds(130, 30, 170, 50), semantics = mapOf("text" to "Edit"))),
            ),
            node(
              "Row",
              bounds(120, 65, 180, 85),
              semantics = mapOf("mergingSemantics" to "true"),
              children = listOf(node("Text", bounds(125, 68, 175, 82), semantics = mapOf("text" to "MergedRow"))),
            ),
            node(
              "android.widget.FrameLayout",
              bounds(120, 65, 180, 85),
              semantics = mapOf("accessibilityClassName" to "android.widget.FrameLayout"),
              children = listOf(node("Text", bounds(125, 68, 175, 82), semantics = mapOf("text" to "Interop"))),
            ),
            node("Text", bounds(20, 65, 100, 85), semantics = mapOf("text" to "Disabled", "disabled" to "true")),
            node(
              "Box",
              bounds(10, 10, 190, 90),
              semantics = mapOf("disabled" to "true", "mergingSemantics" to "true"),
              children = listOf(node("Text", bounds(20, 65, 100, 85), semantics = mapOf("text" to "DisabledMerged"))),
            ),
            node("Text", bounds(20, 40, 100, 60), semantics = mapOf("text" to "Gone", "visibility" to "GONE")),
            node("Text", bounds(20, 40, 100, 60), semantics = mapOf("text" to "Hidden", "importantForAccessibility" to "no")),
            node(
              "Box",
              bounds(10, 10, 190, 90),
              semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true"),
              children = listOf(node("Text", bounds(20, 40, 100, 60), semantics = mapOf("text" to "HiddenSubtree"))),
            ),
            node("Text", bounds(20, 40, 100, 60), semantics = mapOf("text" to "   ")),
          ),
      )
    val nestedImage =
      solidImage(200, 200).fill(20, 18, 90, 32, LIGHT_GRAY).fill(135, 34, 165, 46, LIGHT_GRAY).fill(30, 69, 90, 81, LIGHT_GRAY)
    val nestedIssues =
      TextContrastCheck.check(
        context(outerWithNonSuppressingChildren, screenWidthPx = 200, screenHeightPx = 200, densityDpi = 160, renderedImage = nestedImage)
      )
    assertEquals(listOf(10 to 190, 130 to 170), nestedIssues.map { it.viewBounds?.left to it.viewBounds?.right })
  }

  /** Verifies that editable, direct, and inset read-only Compose text fields check input text even with label or button children. */
  @Test
  fun checksEditableFieldWithLabelChild() {
    // Standalone editable Box (outside a named TextField) still checks its input text when a label Text child exists.
    val field =
      node(
        "Box",
        bounds(22, 22, 178, 88),
        semantics = mapOf("text" to "user@example.com", "editable" to "true"),
        children = listOf(node("Text", bounds(30, 25, 90, 45), semantics = mapOf("text" to "Email"))),
      )
    // High-contrast label (y=28..38) and larger low-contrast input text (#999999 = 2.85:1, y=50..85).
    val image = solidImage(200, 200).fill(35, 28, 75, 38, BLACK).fill(30, 50, 170, 85, 0xFF999999.toInt())
    val issue =
      TextContrastCheck.check(context(field, screenWidthPx = 200, screenHeightPx = 200, densityDpi = 160, renderedImage = image)).single()

    assertEquals("Box", issue.viewClassName)

    // Direct TextField node carrying its own text without "editable" or an enclosing TextField.
    val directField =
      node(
        "TextField",
        bounds(20, 20, 180, 90),
        semantics = mapOf("text" to "direct@example.com"),
        children = listOf(node("Text", bounds(30, 25, 90, 45), semantics = mapOf("text" to "Email"))),
      )
    val directIssue =
      TextContrastCheck.check(context(directField, screenWidthPx = 200, screenHeightPx = 200, densityDpi = 160, renderedImage = image))
        .single()
    assertEquals("TextField", directIssue.viewClassName)

    // Read-only OutlinedTextField with outer non-text semantics (testTag) and inset inner Box still checks the Box, while a nested Card
    // inside Box and a sibling Button directly under OutlinedTextField still defer to their inner Text.
    val readOnlyField =
      node(
        "OutlinedTextField",
        bounds(20, 20, 180, 90),
        semantics = mapOf("testTag" to "email_field"),
        children =
          listOf(
            node(
              "CoreTextFieldRootBox",
              bounds(22, 26, 178, 88),
              children =
                listOf(
                  node(
                    "Box",
                    bounds(22, 26, 178, 88),
                    semantics = mapOf("text" to "readonly@example.com"),
                    children =
                      listOf(
                        node("Text", bounds(30, 28, 90, 45), semantics = mapOf("text" to "Email")),
                        node(
                          "Card",
                          bounds(140, 50, 178, 85),
                          semantics = mapOf("text" to "Copy"),
                          children = listOf(node("Text", bounds(145, 55, 175, 80), semantics = mapOf("text" to "Copy"))),
                        ),
                      ),
                  )
                ),
            ),
            node(
              "Button",
              bounds(140, 50, 178, 85),
              semantics = mapOf("text" to "Help", "actions" to "OnClick", "mergingSemantics" to "true"),
              children = listOf(node("Text", bounds(145, 55, 175, 80), semantics = mapOf("text" to "Help"))),
            ),
          ),
      )
    val readOnlyIssues =
      TextContrastCheck.check(context(readOnlyField, screenWidthPx = 200, screenHeightPx = 200, densityDpi = 160, renderedImage = image))
    assertEquals(listOf("Box", "Text"), readOnlyIssues.map { it.viewClassName })

    // A merging field Box with no input text still ends text-field root propagation so nested containers defer to their child Text.
    val emptyReadOnlyField =
      node(
        "OutlinedTextField",
        bounds(20, 20, 180, 90),
        children =
          listOf(
            node(
              "Box",
              bounds(22, 26, 178, 88),
              semantics = mapOf("mergingSemantics" to "true"),
              children =
                listOf(
                  node(
                    "Card",
                    bounds(140, 50, 178, 85),
                    semantics = mapOf("text" to "Helper"),
                    children = listOf(node("Text", bounds(145, 55, 175, 80), semantics = mapOf("text" to "Helper"))),
                  )
                ),
            )
          ),
      )
    val emptyFieldIssues =
      TextContrastCheck.check(
        context(emptyReadOnlyField, screenWidthPx = 200, screenHeightPx = 200, densityDpi = 160, renderedImage = image)
      )
    assertEquals(listOf("Text"), emptyFieldIssues.map { it.viewClassName })
  }

  /** Verifies that text straddling a scrollable viewport clips sampled pixels and ignores off-viewport text descendants. */
  @Test
  fun clipsSampledBoundsToViewport() {
    val straddlingText =
      node(
        "LazyColumn",
        bounds(0, 0, 200, 100),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(node("Text", bounds(20, 75, 180, 125), semantics = mapOf("text" to "Clipped"))),
      )
    // Low-contrast gray inside viewport (y=80..95), high-contrast black footer below viewport (y=100..125).
    val image = solidImage(200, 200).fill(30, 80, 170, 95, LIGHT_GRAY).fill(0, 100, 200, 200, BLACK)
    val issues =
      TextContrastCheck.check(context(straddlingText, screenWidthPx = 200, screenHeightPx = 200, densityDpi = 160, renderedImage = image))

    assertEquals(1, issues.size)

    // A straddling container whose child Text lies completely below the viewport still checks its visible slice.
    val containerWithClippedChild =
      node(
        "LazyColumn",
        bounds(0, 0, 200, 100),
        semantics = mapOf("scrollAxis" to "vertical"),
        children =
          listOf(
            node(
              "Card",
              bounds(20, 75, 180, 140),
              semantics = mapOf("text" to "Header"),
              children = listOf(node("Text", bounds(20, 110, 180, 135), semantics = mapOf("text" to "OffViewport"))),
            )
          ),
      )
    assertEquals(
      "Card",
      TextContrastCheck.check(
          context(containerWithClippedChild, screenWidthPx = 200, screenHeightPx = 200, densityDpi = 160, renderedImage = image)
        )
        .single()
        .viewClassName,
    )
  }

  /** Verifies that non-text Compose roles (`Image`, `DropdownList`, `Picker`) are skipped and do not suppress ancestor text. */
  @Test
  fun skipsComposeNonTextRoles() {
    for (role in listOf("Image", "DropdownList", "Picker")) {
      val leaf = node("Box", label.bounds, semantics = mapOf("role" to role, "text" to "Badge"))
      assertTrue(role, checkGlyphs(leaf, LIGHT_GRAY).isEmpty())

      val wrapper = node("Card", label.bounds, semantics = mapOf("text" to "Outer"), children = listOf(leaf))
      assertEquals(role, "Card", checkGlyphs(wrapper, LIGHT_GRAY).single().viewClassName)
    }

    // DropdownList and Picker with semantic children keep TextView in Compose (non-empty replacedChildren), so they are checked.
    for (role in listOf("DropdownList", "Picker")) {
      val withSemanticChild =
        node(
          "Box",
          label.bounds,
          semantics = mapOf("role" to role, "text" to "Country"),
          children = listOf(node("Icon", bounds(100, 42, 116, 58), semantics = mapOf("contentDescription" to "Expand"))),
        )
      assertEquals(role, "Box", checkGlyphs(withSemanticChild, LIGHT_GRAY).single().viewClassName)
    }

    // Unmerged Role.Image inside a merging parent keeps TextView in Compose 1.8+, so TextContrastCheck still checks it.
    val leafImageWithText = node("Box", label.bounds, semantics = mapOf("role" to "Image", "text" to "Badge"))
    val mergedCardWithImageText =
      node(
        "Card",
        bounds(20, 30, 180, 78),
        semantics = mapOf("mergingSemantics" to "true"),
        children = listOf(leafImageWithText),
      )
    assertEquals(1, checkGlyphs(mergedCardWithImageText, LIGHT_GRAY).size)

    // Crossing a classic View resets Compose merging state so an inner Role.Image leaf is exposed as ImageView and skipped.
    val viewBoundaryReset =
      node(
        "Card",
        bounds(20, 30, 180, 78),
        semantics = mapOf("mergingSemantics" to "true"),
        children =
          listOf(
            node(
              "android.widget.FrameLayout",
              bounds(20, 30, 180, 78),
              semantics = mapOf("accessibilityClassName" to "android.widget.FrameLayout"),
              children = listOf(leafImageWithText),
            )
          ),
      )
    assertTrue(checkGlyphs(viewBoundaryReset, LIGHT_GRAY).isEmpty())
  }

  /** Verifies that text nodes with missing or whitespace-only `semantics["text"]` are skipped even over low-contrast pixels. */
  @Test
  fun skipsMissingOrBlankText() {
    val noSemantics = node("Text", label.bounds, semantics = null)
    val blankText = node("Text", label.bounds, semantics = mapOf("text" to "   "))
    assertTrue(checkGlyphs(noSemantics, LIGHT_GRAY).isEmpty())
    assertTrue(checkGlyphs(blankText, LIGHT_GRAY).isEmpty())
  }
}
