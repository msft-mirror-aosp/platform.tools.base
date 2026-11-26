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
import com.android.tools.uicheck.checks.node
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

  /** Builds a Compose node with [role], the `selected` flag [selected], and [actions]. */
  private fun selectable(role: String, selected: String, actions: String = "OnClick") =
    node("Box", viewBounds, semantics = mapOf("role" to role, "selected" to selected, "actions" to actions))
}
