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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComponentTreeNodesTest {

  /** Verifies button, text field, view node classification, and ID-suffixed display names. */
  @Test
  fun classifiesButtonsTextFieldsAndViewNodes() {
    assertTrue(node("Button", bounds(0, 0, 100, 48)).isButtonComponent())
    assertTrue(node("IconButton", bounds(0, 0, 48, 48)).isButtonComponent())
    assertTrue(node("android.widget.CheckBox", bounds(0, 0, 100, 48)).isButtonComponent())
    assertTrue(node("CustomButton", bounds(0, 0, 100, 48), semantics = mapOf("role" to "Button")).isButtonComponent())
    assertFalse(node("Row", bounds(0, 0, 100, 48), semantics = mapOf("role" to "Button")).isButtonComponent())
    assertFalse(node("Box", bounds(0, 0, 100, 48)).isButtonComponent())

    assertTrue(node("TextField", bounds(0, 0, 200, 56)).isTextFieldComponent())
    assertTrue(node("com.google.android.material.textfield.MaterialAutoCompleteTextView", bounds(0, 0, 200, 56)).isTextFieldComponent())
    assertTrue(node("CustomInput", bounds(0, 0, 200, 56), semantics = mapOf("actions" to "SetText")).isTextFieldComponent())

    assertTrue(node("android.widget.Button", bounds(0, 0, 100, 48)).isViewNode())
    assertFalse(node("Button", bounds(0, 0, 100, 48)).isViewNode())

    assertEquals("Text", node("Text", bounds(0, 0, 100, 20)).nameWithId())
    assertEquals("Text (label)", node("Text", bounds(0, 0, 100, 20), semantics = mapOf("id" to "label")).nameWithId())
    assertEquals("Button (submit_btn)", node("Button", bounds(0, 0, 100, 48), parameters = mapOf("id" to "submit_btn")).nameWithId())
  }

  /** Verifies text component classification across Compose, classic Views, and semantic text leaves. */
  @Test
  fun classifiesTextComponents() {
    assertTrue(node("Text", bounds(0, 0, 100, 20)).isTextComponent())
    assertTrue(node("android.widget.TextView", bounds(0, 0, 100, 20)).isTextComponent())
    assertTrue(node("CustomText", bounds(0, 0, 100, 20), semantics = mapOf("text" to "Hello")).isTextComponent())
    assertFalse(node("Button", bounds(0, 0, 100, 20), semantics = mapOf("text" to "Click")).isTextComponent())
    assertFalse(
      node(
          "Card",
          bounds(0, 0, 100, 40),
          semantics = mapOf("text" to "Hello"),
          children = listOf(node("Text", bounds(0, 0, 100, 20))),
        )
        .isTextComponent()
    )
    assertFalse(node("TextField", bounds(0, 0, 200, 56), semantics = mapOf("text" to "Input")).isTextComponent())
    assertFalse(node("android.widget.EditText", bounds(0, 0, 200, 56), semantics = mapOf("text" to "Input")).isTextComponent())
  }

  /** Verifies classic View `TextView`/`Button` subclass matching via `accessibilityClassName`. */
  @Test
  fun classifiesViewTextOrButtonNodes() {
    assertTrue(viewNode("com.google.android.material.button.MaterialButton", "android.widget.Button").isViewTextOrButton())
    assertTrue(viewNode("androidx.appcompat.widget.AppCompatEditText", "android.widget.EditText").isViewTextOrButton())
    assertTrue(
      node("com.example.CustomBadge", bounds(0, 0, 80, 32), semantics = mapOf("accessibilityClassName" to "android.widget.TextView"))
        .isViewTextOrButton()
    )
    assertTrue(
      node(
          "com.google.android.material.textfield.MaterialAutoCompleteTextView",
          bounds(0, 0, 200, 56),
          semantics = mapOf("accessibilityClassName" to "android.widget.AutoCompleteTextView"),
        )
        .isViewTextOrButton()
    )
    assertFalse(
      node(
          "com.google.android.material.floatingactionbutton.FloatingActionButton",
          bounds(0, 0, 56, 56),
          semantics = mapOf("accessibilityClassName" to "android.widget.ImageButton"),
        )
        .isViewTextOrButton()
    )
    assertFalse(
      node(
          "com.google.android.material.chip.Chip",
          bounds(0, 0, 80, 32),
          semantics = mapOf("accessibilityClassName" to "android.view.View"),
        )
        .isViewTextOrButton()
    )
    // Compose nodes are never matched, even when they carry a View-like class name in semantics.
    assertFalse(
      node("Button", bounds(0, 0, 100, 48), semantics = mapOf("accessibilityClassName" to "android.widget.Button")).isViewTextOrButton()
    )
  }

  /** Verifies image and icon classification across Compose, classic Views, and the Compose `Image` role. */
  @Test
  fun classifiesImageAndIconComponents() {
    assertTrue(node("Image", bounds(0, 0, 50, 50)).isImageOrIconComponent())
    assertTrue(node("Icon", bounds(0, 0, 24, 24)).isImageOrIconComponent())
    assertTrue(node("CustomAsset", bounds(0, 0, 50, 50), semantics = mapOf("role" to "Image")).isImageOrIconComponent())
    assertTrue(viewNode("com.google.android.material.imageview.ShapeableImageView", "android.widget.ImageView").isImageOrIconComponent())
    assertTrue(viewNode("androidx.appcompat.widget.AppCompatImageButton", "android.widget.ImageButton").isImageOrIconComponent())
    val fabClass = "com.google.android.material.floatingactionbutton.FloatingActionButton"
    assertTrue(viewNode(fabClass, fabClass).isImageOrIconComponent())
    assertFalse(node("Text", bounds(0, 0, 50, 50)).isImageOrIconComponent())
    assertFalse(viewNode("android.widget.TextView", "android.widget.TextView").isImageOrIconComponent())
    // View nodes without an exported `accessibilityClassName` are not matched by name.
    assertFalse(node("android.widget.ImageView", bounds(0, 0, 50, 50)).isImageOrIconComponent())
  }

  /** Verifies that only Compose layout wrappers count as generic wrappers. */
  @Test
  fun classifiesGenericWrappers() {
    assertTrue(node("Box", bounds(0, 0, 100, 100)).isGenericWrapper())
    assertTrue(node("Column", bounds(0, 0, 100, 100)).isGenericWrapper())
    // A View whose simple name is in the Compose wrapper list is still not a Compose wrapper.
    assertFalse(node("androidx.constraintlayout.widget.ConstraintLayout", bounds(0, 0, 100, 100)).isGenericWrapper())
    // The Box with role=Image inside every real Icon is the icon, not a wrapper.
    assertFalse(node("Box", bounds(0, 0, 24, 24), semantics = mapOf("role" to "Image", "contentDescription" to "Close")).isGenericWrapper())
    assertFalse(node("Button", bounds(0, 0, 100, 100)).isGenericWrapper())
  }

  /** Builds a 50x50 classic View node named [name] that reports [accessibilityClassName]. */
  private fun viewNode(name: String, accessibilityClassName: String) =
    node(name, bounds(0, 0, 50, 50), semantics = mapOf("accessibilityClassName" to accessibilityClassName))
}
