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
import com.android.tools.visuallint.VisualLintErrorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditableContentDescCheckTest {
  private companion object {
    val EDITABLE = mapOf("editable" to "true")
  }

  /** Baseline (`EditableContentDescCheck`): verifies that an editable `TextField` with a `contentDescription` is reported. */
  @Test
  fun reportsTextFieldWithContentDescription() {
    val field =
      node(
        "OutlinedTextField",
        bounds(42, 210, 777, 357),
        children =
          listOf(
            node(
              "Box",
              bounds(42, 210, 777, 357),
              semantics =
                mapOf(
                  "contentDescription" to "Query field",
                  "actions" to "SetText, OnLongClick, OnClick",
                  "editable" to "true",
                  "mergingSemantics" to "true",
                ),
            )
          ),
      )
    val issue = EditableContentDescCheck.check(context(field)).single()

    assertEquals(VisualLintErrorType.ATF, issue.errorType)
    assertEquals("Editable text view with contentDescription", issue.message)
    assertTrue(issue.description!!, issue.description!!.contains("has a contentDescription (\"Query field\")"))
    assertTrue(issue.description!!, issue.description!!.contains("https://support.google.com/accessibility/android/answer/6378120"))
  }

  /**
   * Baseline (`EditableContentDescCheck`): verifies that an editable `TextField` without its own `contentDescription` passes, including
   * when empty or when child slot icons have `contentDescription` (Compose exports them on the child `Box` only).
   */
  @Test
  fun ignoresTextFieldWithoutOwnContentDescription() {
    val plainField = node("TextField", bounds(0, 0, 600, 150), semantics = EDITABLE)
    val emptyDescField = node("TextField", bounds(0, 160, 600, 310), semantics = mapOf("editable" to "true", "contentDescription" to ""))
    val outlinedWithIcons =
      node(
        "OutlinedTextField",
        bounds(42, 42, 777, 189),
        children =
          listOf(
            node(
              "Box",
              bounds(42, 42, 777, 189),
              semantics = mapOf("actions" to "SetText, OnLongClick, OnClick", "editable" to "true", "mergingSemantics" to "true"),
              children =
                listOf(
                  node(
                    "Icon",
                    bounds(74, 85, 137, 148),
                    children =
                      listOf(
                        node(
                          "Box",
                          bounds(74, 85, 137, 148),
                          semantics = mapOf("contentDescription" to "Search", "role" to "Image"),
                        )
                      ),
                  )
                ),
            )
          ),
      )

    assertTrue(EditableContentDescCheck.check(context(plainField)).isEmpty())
    assertTrue(EditableContentDescCheck.check(context(emptyDescField)).isEmpty())
    assertTrue(EditableContentDescCheck.check(context(outlinedWithIcons)).isEmpty())
  }

  /** Verifies that a whitespace-only `contentDescription` is reported, as ATF only skips empty descriptions (`TextUtils.isEmpty`). */
  @Test
  fun reportsWhitespaceOnlyContentDescription() {
    val field = node("TextField", bounds(0, 0, 600, 150), semantics = mapOf("editable" to "true", "contentDescription" to " "))

    assertEquals(1, EditableContentDescCheck.check(context(field)).size)
  }

  /** Verifies that `contentDescription` is HTML-escaped exactly once by `learnMore` (not double-escaped). */
  @Test
  fun escapesContentDescriptionOnceInDescription() {
    val field = node("TextField", bounds(0, 0, 600, 150), semantics = mapOf("editable" to "true", "contentDescription" to "a<b"))

    val description = EditableContentDescCheck.check(context(field)).single().description!!

    assertTrue(description, description.contains("(\"a&lt;b\")"))
    assertFalse(description, description.contains("&amp;lt;"))
  }

  /** Verifies that composable `parameters["contentDescription"]` is ignored when `semantics["contentDescription"]` is absent. */
  @Test
  fun ignoresParametersOnlyContentDescription() {
    val field =
      node(
        "TextField",
        bounds(0, 0, 600, 150),
        semantics = EDITABLE,
        parameters = mapOf("contentDescription" to "Email"),
      )

    assertTrue(EditableContentDescCheck.check(context(field)).isEmpty())
  }

  /** Verifies that a read-only `TextField` (not editable) with a `contentDescription` passes, as ATF only checks editable nodes. */
  @Test
  fun ignoresReadOnlyTextFieldWithContentDescription() {
    val readOnlyField =
      node(
        "TextField",
        bounds(42, 378, 777, 525),
        children =
          listOf(
            node(
              "Box",
              bounds(42, 378, 777, 525),
              semantics =
                mapOf(
                  "contentDescription" to "Read only field",
                  "text" to "Read only",
                  "actions" to "OnLongClick, OnClick",
                  "mergingSemantics" to "true",
                ),
            )
          ),
      )

    assertTrue(EditableContentDescCheck.check(context(readOnlyField)).isEmpty())
  }

  /**
   * Verifies that XML Views are reported when `editable` or their accessibility class is `EditText` / `AutoCompleteTextView` /
   * `MultiAutoCompleteTextView`, skipped when `importantForAccessibility` is `"no"` or `"noHideDescendants"`, and that Compose nodes do not
   * match the View class-name check.
   */
  @Test
  fun reportsClassicXmlEditTextsAndSkipsUnimportantViews() {
    val xmlEditText =
      node(
        "com.example.CustomField",
        bounds(0, 0, 600, 120),
        semantics = mapOf("accessibilityClassName" to "android.widget.EditText", "contentDescription" to "Password"),
      )
    val xmlAutoComplete =
      node(
        "android.widget.AutoCompleteTextView",
        bounds(0, 130, 600, 250),
        semantics = mapOf("accessibilityClassName" to "android.widget.AutoCompleteTextView", "contentDescription" to "City"),
      )
    val xmlMultiAutoComplete =
      node(
        "android.widget.MultiAutoCompleteTextView",
        bounds(0, 260, 600, 380),
        semantics = mapOf("accessibilityClassName" to "android.widget.MultiAutoCompleteTextView", "contentDescription" to "Tags"),
      )
    val editableXmlView =
      node(
        "com.example.CustomEditor",
        bounds(0, 390, 600, 510),
        semantics = mapOf("accessibilityClassName" to "android.view.View", "editable" to "true", "contentDescription" to "Notes"),
      )
    val nonEditableXmlTextView =
      node(
        "android.widget.TextView",
        bounds(0, 520, 600, 640),
        semantics = mapOf("accessibilityClassName" to "android.widget.TextView", "contentDescription" to "Label"),
      )
    val unimportantEditText =
      node(
        "android.widget.EditText",
        bounds(0, 650, 600, 770),
        semantics =
          mapOf(
            "accessibilityClassName" to "android.widget.EditText",
            "editable" to "true",
            "contentDescription" to "Hidden",
            "importantForAccessibility" to "no",
          ),
      )
    val hiddenContainer =
      node(
        "android.widget.FrameLayout",
        bounds(0, 780, 600, 920),
        semantics = mapOf("accessibilityClassName" to "android.widget.FrameLayout", "importantForAccessibility" to "noHideDescendants"),
        children =
          listOf(
            node(
              "android.widget.EditText",
              bounds(0, 790, 600, 910),
              semantics =
                mapOf("accessibilityClassName" to "android.widget.EditText", "editable" to "true", "contentDescription" to "Ignored"),
            )
          ),
      )
    val composeWithEditTextClassName =
      node(
        "Box",
        bounds(0, 930, 600, 1050),
        semantics = mapOf("accessibilityClassName" to "android.widget.EditText", "contentDescription" to "Compose non-editable"),
      )
    val layout =
      node(
        "android.widget.LinearLayout",
        bounds(0, 0, 600, 1100),
        children =
          listOf(
            xmlEditText,
            xmlAutoComplete,
            xmlMultiAutoComplete,
            editableXmlView,
            nonEditableXmlTextView,
            unimportantEditText,
            hiddenContainer,
            composeWithEditTextClassName,
          ),
      )

    val issues = EditableContentDescCheck.check(context(layout))

    assertEquals(listOf(0, 130, 260, 390), issues.map { it.viewBounds?.top })
  }

  /**
   * Component-Tree Extension Test: verifies that same-bounds Compose editable wrapper and inner `Box` nodes emit one issue, while two
   * classic XML `EditText` Views at identical bounds both emit issues (matching ATF).
   */
  @Test
  fun deduplicatesSameBoundsComposeNodesButKeepsOverlappingXmlEditTexts() {
    val duplicateSameBoundsField =
      node(
        "OutlinedTextField",
        bounds(0, 200, 600, 350),
        semantics = mapOf("editable" to "true", "contentDescription" to "Email"),
        children =
          listOf(
            node(
              "Box",
              bounds(0, 200, 600, 350),
              semantics = mapOf("editable" to "true", "contentDescription" to "Email"),
            )
          ),
      )
    val overlappingXmlEditTexts =
      node(
        "android.widget.FrameLayout",
        bounds(0, 0, 600, 120),
        children =
          listOf(
            node(
              "android.widget.EditText",
              bounds(0, 0, 600, 120),
              semantics =
                mapOf("accessibilityClassName" to "android.widget.EditText", "editable" to "true", "contentDescription" to "First"),
            ),
            node(
              "android.widget.EditText",
              bounds(0, 0, 600, 120),
              semantics =
                mapOf("accessibilityClassName" to "android.widget.EditText", "editable" to "true", "contentDescription" to "Second"),
            ),
          ),
      )

    val composeIssue = EditableContentDescCheck.check(context(duplicateSameBoundsField)).single()
    assertEquals("OutlinedTextField", composeIssue.viewClassName)
    assertEquals(2, EditableContentDescCheck.check(context(overlappingXmlEditTexts)).size)
  }

  /**
   * Verifies that classic `View.VISIBLE` `EditText` Views scrolled off-screen, zero-sized, or `alpha = 0f` are still reported (matching
   * ATF's `EditableContentDescCheck`, which does not check `isVisibleToUser`), while `INVISIBLE` and `GONE` subtrees are skipped.
   */
  @Test
  fun reportsOffScreenZeroSizeAndZeroAlphaXmlEditTextsButSkipsInvisibleAndGone() {
    val offScreenEditText =
      node(
        "android.widget.EditText",
        bounds(0, 3000, 600, 3120),
        semantics = mapOf("accessibilityClassName" to "android.widget.EditText", "editable" to "true", "contentDescription" to "Offscreen"),
      )
    val zeroSizeEditText =
      node(
        "android.widget.EditText",
        bounds(0, 100, 0, 100),
        semantics = mapOf("accessibilityClassName" to "android.widget.EditText", "editable" to "true", "contentDescription" to "Zero"),
      )
    val zeroAlphaEditText =
      node(
        "android.widget.EditText",
        bounds(0, 200, 600, 320),
        semantics =
          mapOf(
            "accessibilityClassName" to "android.widget.EditText",
            "editable" to "true",
            "alpha" to "0.0",
            "contentDescription" to "Transparent",
          ),
      )
    val invisibleEditText =
      node(
        "android.widget.EditText",
        bounds(0, 400, 600, 520),
        semantics =
          mapOf(
            "accessibilityClassName" to "android.widget.EditText",
            "editable" to "true",
            "visibility" to "INVISIBLE",
            "contentDescription" to "Invisible",
          ),
      )
    val goneContainer =
      node(
        "android.widget.FrameLayout",
        bounds(0, 600, 600, 720),
        semantics = mapOf("accessibilityClassName" to "android.widget.FrameLayout", "visibility" to "GONE"),
        children =
          listOf(
            node(
              "android.widget.EditText",
              bounds(0, 600, 600, 720),
              semantics =
                mapOf("accessibilityClassName" to "android.widget.EditText", "editable" to "true", "contentDescription" to "Gone"),
            )
          ),
      )
    val layout =
      node(
        "android.widget.LinearLayout",
        bounds(0, 0, 600, 3200),
        children = listOf(offScreenEditText, zeroSizeEditText, zeroAlphaEditText, invisibleEditText, goneContainer),
      )

    val issues = EditableContentDescCheck.check(context(layout))

    assertEquals(listOf(3000, 100, 200), issues.map { it.viewBounds?.top })
  }

  /**
   * Verifies that Compose editable fields inside a hidden merging subtree (`importantForAccessibility = "no"`, `mergingSemantics = "true"`)
   * or scrolled off-screen are skipped by `visibleNodes`.
   */
  @Test
  fun ignoresComposeTextFieldInHiddenMergingSubtreeOrOffScreen() {
    val hiddenMergingContainer =
      node(
        "Column",
        bounds(0, 0, 600, 200),
        semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true"),
        children =
          listOf(
            node(
              "Box",
              bounds(0, 0, 600, 150),
              semantics = mapOf("editable" to "true", "contentDescription" to "Hidden Compose field"),
            )
          ),
      )
    val offScreenComposeField =
      node(
        "Box",
        bounds(0, 3000, 600, 3150),
        semantics = mapOf("editable" to "true", "contentDescription" to "Offscreen Compose field"),
      )

    assertTrue(EditableContentDescCheck.check(context(hiddenMergingContainer, offScreenComposeField)).isEmpty())
  }

  /**
   * Verifies that Compose editable fields with `mergingSemantics = "true"` and semantic descendants are skipped (Compose exposes
   * `contentDescription` on a separate non-editable child node), while non-semantic children, non-merging Compose nodes, and Views still
   * report.
   */
  @Test
  fun skipsComposeMergingEditableWithSemanticDescendantsOnly() {
    val semanticIcon =
      node(
        "Icon",
        bounds(74, 85, 137, 148),
        children = listOf(node("Box", bounds(74, 85, 137, 148), semantics = mapOf("role" to "Image", "contentDescription" to "Search"))),
      )
    val mergingWithSemanticChild =
      node(
        "Box",
        bounds(0, 0, 600, 150),
        semantics = mapOf("editable" to "true", "contentDescription" to "Query field", "mergingSemantics" to "true"),
        children = listOf(semanticIcon),
      )
    val mergingWithNonSemanticChild =
      node(
        "Box",
        bounds(0, 160, 600, 310),
        semantics = mapOf("editable" to "true", "contentDescription" to "Plain child", "mergingSemantics" to "true"),
        children = listOf(node("Box", bounds(10, 170, 50, 210))),
      )
    val nonMergingWithSemanticChild =
      node(
        "Box",
        bounds(0, 320, 600, 470),
        semantics = mapOf("editable" to "true", "contentDescription" to "Non-merging"),
        children = listOf(semanticIcon),
      )
    val xmlViewWithSemanticChild =
      node(
        "android.widget.EditText",
        bounds(0, 480, 600, 630),
        semantics = mapOf("editable" to "true", "contentDescription" to "Xml field", "mergingSemantics" to "true"),
        children = listOf(semanticIcon),
      )

    val issues =
      EditableContentDescCheck.check(
        context(mergingWithSemanticChild, mergingWithNonSemanticChild, nonMergingWithSemanticChild, xmlViewWithSemanticChild)
      )

    assertEquals(listOf(160, 320, 480), issues.map { it.viewBounds?.top })
  }
}
