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
import com.android.tools.uicheck.checks.hasAction
import com.android.tools.uicheck.checks.isViewNode
import com.android.utils.XmlUtils

// Helpers shared by the accessibility checks, which port Accessibility Test Framework (ATF) checks
// to the component tree.

private const val IMPORTANT_FOR_ACCESSIBILITY = "importantForAccessibility"
private const val NOT_IMPORTANT = "no"
private const val NO_HIDE_DESCENDANTS = "noHideDescendants"

/** Compose roles whose selected nodes the accessibility delegate reports as not clickable. */
internal val SELECTABLE_ONCE_ROLES = setOf("Tab", "RadioButton")

/**
 * Formats an ATF-style issue description with a link to the accessibility help page.
 *
 * @param message plain-text issue message. It is HTML-escaped here, like Studio's `HtmlBuilder.add`, so callers pass user text as is.
 * @param helpUrl constant documentation URL, inserted without escaping.
 * @return the HTML description.
 */
internal fun learnMore(message: String, helpUrl: String): String =
  """${XmlUtils.toXmlTextValue(message)}<br><br>Learn more at <a href="$helpUrl">$helpUrl</a>"""

/**
 * Returns true if accessibility services see this node as clickable.
 *
 * Views use `AccessibilityNodeInfo.isClickable`, exported as `semantics["clickable"]` (long-clickable is not exported). Compose nodes use
 * the `OnClick` and `OnLongClick` actions, which the Compose accessibility delegate maps to clickable and long-clickable, except that it
 * reports a selected `Tab` or `RadioButton` as not clickable (Compose 1.7+; 1.5 and 1.6 report every selected node as not clickable).
 */
internal fun ComponentTreeNode.isClickable(): Boolean = isTapClickable() || isLongClickable()

/**
 * Returns true if accessibility services see this node as clickable by tap (`AccessibilityNodeInfo.isClickable`): a View exporting
 * `semantics["clickable"]`, or a Compose node with the `OnClick` action that is not a selected `Tab` or `RadioButton`.
 */
internal fun ComponentTreeNode.isTapClickable(): Boolean {
  if (isViewNode()) return semantics?.get("clickable") == "true"
  val selectedOnce = semantics?.get("selected") == "true" && semantics?.get("role") in SELECTABLE_ONCE_ROLES
  return hasAction("OnClick") && !selectedOnce
}

/**
 * Returns true if accessibility services see this node as long-clickable: a Compose node with the `OnLongClick` action (Views do not export
 * this flag).
 */
internal fun ComponentTreeNode.isLongClickable(): Boolean = !isViewNode() && hasAction("OnLongClick")

/**
 * Returns true if this node is disabled: a View whose `isEnabled()` is false (exported as `semantics["enabled"] = "false"`), or a Compose
 * node with the `Disabled` semantics property (exported as `semantics["disabled"] = "true"`).
 */
internal fun ComponentTreeNode.isDisabled(): Boolean =
  if (isViewNode()) semantics?.get("enabled") == "false" else semantics?.get("disabled") == "true"

/**
 * Returns true if this node and all of its descendants are hidden from accessibility: a View with `noHideDescendants`, or a hidden Compose
 * node that merges its descendants (their semantics merge into the hidden node, so none of them is announced).
 */
internal fun ComponentTreeNode.hidesSubtreeFromAccessibility(): Boolean {
  val value = semantics?.get(IMPORTANT_FOR_ACCESSIBILITY)
  return value == NO_HIDE_DESCENDANTS || (!isViewNode() && value == NOT_IMPORTANT && semantics?.get("mergingSemantics") == "true")
}

/**
 * Returns true if this node itself is hidden from accessibility: `importantForAccessibility` is `"no"` (a View, or a Compose node marked
 * `invisibleToUser`) or `"noHideDescendants"`.
 */
internal fun ComponentTreeNode.isNotImportantForAccessibility(): Boolean {
  val value = semantics?.get(IMPORTANT_FOR_ACCESSIBILITY)
  return value == NOT_IMPORTANT || value == NO_HIDE_DESCENDANTS
}
