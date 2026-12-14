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

import com.android.tools.uicheck.ComponentTreeNode

/** Framework `AccessibilityNodeInfo.className` values emitted by `android.widget.EditText` and its subclasses. */
internal val VIEW_EDIT_TEXT_ACCESSIBILITY_CLASS_NAMES =
  setOf(
    "android.widget.EditText",
    "android.widget.AutoCompleteTextView",
    "android.widget.MultiAutoCompleteTextView",
  )

/** Framework `AccessibilityNodeInfo.className` values emitted by `android.widget.TextView` and its subclasses. */
private val VIEW_TEXT_ACCESSIBILITY_CLASS_NAMES =
  VIEW_EDIT_TEXT_ACCESSIBILITY_CLASS_NAMES +
    setOf(
      "android.widget.TextView",
      "android.widget.Button",
      "android.widget.CompoundButton",
      "android.widget.CheckBox",
      "android.widget.RadioButton",
      "android.widget.Switch",
      "android.widget.ToggleButton",
      "android.widget.CheckedTextView",
      "android.widget.Chronometer",
      "android.widget.DigitalClock",
    )

/**
 * `AccessibilityNodeInfo.className` values of `ImageView`, `ImageButton`, and subclasses that keep the framework class name, plus Material
 * `FloatingActionButton`, which reports its own class name in newer Material versions.
 */
private val VIEW_IMAGE_ACCESSIBILITY_CLASS_NAMES =
  setOf(
    "android.widget.ImageView",
    "android.widget.ImageButton",
    "com.google.android.material.floatingactionbutton.FloatingActionButton",
  )

/**
 * Returns true if this classic Android `View` node is a `TextView` or `TextView` subclass (including `Button`, `CompoundButton`, and
 * `EditText`), matching `StudioUiCheckAnalyzer.checkIsClass(view, TextView::class.java)` via the exported `accessibilityClassName`.
 *
 * Known divergences: non-clickable/non-checkable Material `Chip`s report `android.view.View`, and custom `TextView` subclasses that
 * override `getAccessibilityClassName()` to a non-framework class name are not matched.
 */
internal fun ComponentTreeNode.isViewTextOrButton(): Boolean =
  isViewNode() && semantics?.get("accessibilityClassName") in VIEW_TEXT_ACCESSIBILITY_CLASS_NAMES

/**
 * Returns true if this node originates from a classic Android `View` (which uses a fully qualified class name) rather than a Composable.
 */
internal fun ComponentTreeNode.isViewNode(): Boolean = name.contains('.')

/** Returns the simple component name optionally suffixed with its semantic or resource ID. */
internal fun ComponentTreeNode.nameWithId(): String {
  val simple = simpleComponentName()
  val id = semantics?.get("id") ?: parameters?.get("id")
  return if (!id.isNullOrBlank()) "$simple ($id)" else simple
}

/** Returns true if this node is a button component in either a classic Android `View` (XML) or Compose hierarchy. */
internal fun ComponentTreeNode.isButtonComponent(): Boolean = if (isViewNode()) isViewButton() else isComposeButton()

/**
 * Returns true if this classic Android `View` node is a button or compound button.
 *
 * Note: Matching uses known framework and Material simple class names (custom XML `Button` subclasses with arbitrary class names are not
 * matched unless `PreviewComponentTree` records the `View` superclass hierarchy or `Button` role).
 */
private fun ComponentTreeNode.isViewButton(): Boolean {
  val simple = simpleComponentName()
  return simple in VIEW_BUTTON_NAMES ||
    simple in VIEW_COMPOUND_BUTTON_NAMES ||
    simple in IMAGE_VIEW_BUTTON_NAMES ||
    semantics?.get("role") == "Button"
}

/** Returns true if this Composable node is a button component or a non-container node with a `Button` semantic role. */
private fun ComponentTreeNode.isComposeButton(): Boolean {
  val simple = simpleComponentName()
  return simple in COMPOSE_BUTTON_NAMES ||
    simple in COMPOSE_NON_WIDE_BUTTON_NAMES ||
    (semantics?.get("role") == "Button" && simple !in COMPOSE_CONTAINER_NAMES)
}

/** Returns true if this node represents an editable text field in either a classic Android `View` (XML) or Compose hierarchy. */
internal fun ComponentTreeNode.isTextFieldComponent(): Boolean = if (isViewNode()) isViewTextField() else isComposeTextField()

/**
 * Returns true if this classic Android `View` node represents an `EditText` or editable text field.
 *
 * Note: Matching uses known framework and Material simple class names (custom XML `EditText` subclasses with arbitrary class names are not
 * matched unless `PreviewComponentTree` records the `View` superclass hierarchy or `SetText` action).
 */
private fun ComponentTreeNode.isViewTextField(): Boolean = simpleComponentName() in VIEW_TEXT_FIELD_NAMES || hasAction("SetText")

/** Returns true if this Composable node represents a text field or exposes a `SetText` semantic action. */
private fun ComponentTreeNode.isComposeTextField(): Boolean = simpleComponentName() in COMPOSE_TEXT_FIELD_NAMES || hasAction("SetText")

/** Returns true if this node is a text component in either a classic Android `View` (XML) or Compose hierarchy. */
internal fun ComponentTreeNode.isTextComponent(): Boolean = if (isViewNode()) isViewText() else isComposeText()

/**
 * Returns true if this classic Android `View` node is a `TextView` or a leaf view displaying non-empty text (excluding buttons and text
 * fields).
 */
private fun ComponentTreeNode.isViewText(): Boolean =
  simpleComponentName() in VIEW_TEXT_NAMES ||
    (children.isNullOrEmpty() && !semantics?.get("text").isNullOrEmpty() && !isTextFieldComponent() && !isButtonComponent())

/**
 * Returns true if this Composable node is an explicit `Text` widget or a leaf node displaying non-empty text (excluding buttons, text
 * fields, and merged parent containers such as `Card` or `ListItem` whose `semantics["text"]` comes from child text nodes).
 */
private fun ComponentTreeNode.isComposeText(): Boolean =
  simpleComponentName() in COMPOSE_TEXT_NAMES ||
    (children.isNullOrEmpty() && !semantics?.get("text").isNullOrEmpty() && !isTextFieldComponent() && !isButtonComponent())

/**
 * Returns true if this Composable is a plain layout wrapper (such as `Box`, `Row`, or `Column`). Compose exports no semantics that mark a
 * layout wrapper, so this matches by name, skipping nodes with a role (such as the `Box` with `role=Image` inside every `Icon`).
 */
internal fun ComponentTreeNode.isGenericWrapper(): Boolean =
  !isViewNode() && simpleComponentName() in COMPOSE_GENERIC_WRAPPER_NAMES && semantics?.get("role") == null

/** Returns true if this node displays an image or icon in either a classic Android `View` (XML) or Compose hierarchy. */
internal fun ComponentTreeNode.isImageOrIconComponent(): Boolean = if (isViewNode()) isViewImageOrIcon() else isComposeImageOrIcon()

/** Returns true if this classic Android `View` node is an `ImageView` or subclass, read from the exported `accessibilityClassName`. */
private fun ComponentTreeNode.isViewImageOrIcon(): Boolean =
  semantics?.get("accessibilityClassName") in VIEW_IMAGE_ACCESSIBILITY_CLASS_NAMES

/**
 * Returns true if this Composable node is an `Image` or `Icon`, or has the `Image` semantic role. Names are still needed because `Image`
 * and `Icon` only set the role when they have a content description.
 */
private fun ComponentTreeNode.isComposeImageOrIcon(): Boolean =
  simpleComponentName() in COMPOSE_IMAGE_OR_ICON_NAMES || semantics?.get("role") == "Image"

/**
 * Unwraps single-child, same-bounds composable call wrappers on a non-`View` node (such as `Button` -> `Surface` -> `Box` or `LazyColumn`
 * -> `LazyList` -> `LazyLayout` -> `LazySaveableStateHolderProvider`) that carry no modifiers or semantics of their own, stopping at pure
 * layout containers ([COMPOSE_PURE_LAYOUT_NAMES]). Callers must ensure `!isViewNode()`.
 */
internal fun ComponentTreeNode.layoutDelegate(): ComponentTreeNode {
  var current = this
  while (
    current.modifiers.isNullOrEmpty() && current.semantics.isNullOrEmpty() && current.simpleComponentName() !in COMPOSE_PURE_LAYOUT_NAMES
  ) {
    val child = current.children?.singleOrNull() ?: break
    if (child.bounds != current.bounds) break
    current = child
  }
  return current
}
