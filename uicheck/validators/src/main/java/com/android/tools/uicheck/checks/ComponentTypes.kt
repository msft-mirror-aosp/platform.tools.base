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

/** Compose and Material View class names of bottom app bars. */
internal val BOTTOM_APP_BAR_NAMES =
  setOf(
    "BottomAppBar",
    "com.google.android.material.bottomappbar.BottomAppBar",
  )

/** Compose and Material View class names of bottom navigation bars. */
internal val BOTTOM_NAV_NAMES =
  setOf(
    "NavigationBar",
    "BottomNavigation",
    "com.google.android.material.bottomnavigation.BottomNavigationView",
  )

/** Every bottom bar that can cover the content behind it. */
internal val BOTTOM_BAR_NAMES = BOTTOM_APP_BAR_NAMES + BOTTOM_NAV_NAMES

/** Compose top app bar names. */
private val TOP_APP_BAR_NAMES =
  setOf(
    "TopAppBar",
    "SmallTopAppBar",
    "CenterAlignedTopAppBar",
    "MediumTopAppBar",
    "LargeTopAppBar",
  )

/** Compose app bar names. Check `!isViewNode()` first: Material `BottomAppBar` and LayoutLib `NavigationBar` Views share these names. */
internal val APP_BAR_COMPONENT_NAMES = TOP_APP_BAR_NAMES + BOTTOM_BAR_NAMES

internal val COMPOSE_BUTTON_NAMES =
  setOf(
    "Button",
    "ElevatedButton",
    "FilledTonalButton",
    "OutlinedButton",
    "TextButton",
    "ExtendedFloatingActionButton",
  )

internal val VIEW_BUTTON_NAMES =
  setOf(
    "Button",
    "AppCompatButton",
    "MaterialButton",
    "ExtendedFloatingActionButton",
  )

internal val COMPOSE_CONTAINER_NAMES =
  setOf(
    "Box",
    "Row",
    "Column",
    "Surface",
    "Card",
    "ElevatedCard",
    "OutlinedCard",
    "ListItem",
    "FlowRow",
    "FlowColumn",
    "ConstraintLayout",
  )

/** Classic `View` switch class names (extending `CompoundButton` / `TextView`). */
internal val VIEW_SWITCH_NAMES =
  setOf(
    "Switch",
    "SwitchCompat",
    "SwitchMaterial",
    "MaterialSwitch",
  )

internal val VIEW_COMPOUND_BUTTON_NAMES =
  VIEW_SWITCH_NAMES +
    setOf(
      "CheckBox",
      "AppCompatCheckBox",
      "MaterialCheckBox",
      "RadioButton",
      "AppCompatRadioButton",
      "MaterialRadioButton",
      "ToggleButton",
      "AppCompatToggleButton",
      "Chip",
    )

internal val ICON_BUTTON_COMPONENT_NAMES =
  setOf(
    "IconButton",
    "FilledIconButton",
    "FilledTonalIconButton",
    "OutlinedIconButton",
    "IconToggleButton",
  )

/** Classic `View` button types backed by `ImageView` rather than `TextView` (`android.widget.Button`). */
internal val IMAGE_VIEW_BUTTON_NAMES =
  setOf(
    "ImageButton",
    "AppCompatImageButton",
    "FloatingActionButton",
  )

/** Button-like components that are expected to be compact in Compose, so they are excluded from Compose maximum button width checks. */
internal val COMPOSE_NON_WIDE_BUTTON_NAMES =
  ICON_BUTTON_COMPONENT_NAMES +
    setOf(
      "FloatingActionButton",
      "SmallFloatingActionButton",
      "LargeFloatingActionButton",
      "Checkbox",
      "RadioButton",
      "Switch",
      "FilterChip",
      "InputChip",
      "AssistChip",
      "SuggestionChip",
      "NavigationBarItem",
      "NavigationRailItem",
      "Tab",
      "LeadingIconTab",
    )

internal val COMPOSE_TEXT_NAMES =
  setOf(
    "Text",
    "BasicText",
  )

internal val VIEW_TEXT_NAMES =
  setOf(
    "TextView",
    "AppCompatTextView",
    "MaterialTextView",
  )

internal val COMPOSE_TEXT_FIELD_NAMES =
  setOf(
    "TextField",
    "OutlinedTextField",
    "BasicTextField",
    "CoreTextField",
    "BasicSecureTextField",
    "SecureTextField",
  )

internal val VIEW_TEXT_FIELD_NAMES =
  setOf(
    "EditText",
    "AppCompatEditText",
    "TextInputEditText",
    "AutoCompleteTextView",
    "AppCompatAutoCompleteTextView",
    "MaterialAutoCompleteTextView",
    "MultiAutoCompleteTextView",
    "AppCompatMultiAutoCompleteTextView",
    "ExtractEditText",
  )

internal val COMPOSE_GENERIC_WRAPPER_NAMES =
  setOf(
    "Composable",
    "Box",
    "Surface",
    "Row",
    "Column",
    "Layout",
    "ConstraintLayout",
  )

internal val COMPOSE_IMAGE_OR_ICON_NAMES =
  setOf(
    "Image",
    "Icon",
  )

/**
 * Non-painting Compose layout containers that Compose's accessibility tree leaves out when they have no semantics and that bound
 * `Modifier.zIndex` sibling ordering. Check `!isViewNode()` first before comparing `simpleComponentName()` against this set.
 */
internal val COMPOSE_PURE_LAYOUT_NAMES =
  setOf(
    "Box",
    "BoxWithConstraints",
    "Row",
    "Column",
    "FlowRow",
    "FlowColumn",
    "ConstraintLayout",
    "Spacer",
  )

/**
 * Non-painting Compose lazy list and pager containers whose outer node has no semantics or modifiers because Compose puts scroll metadata
 * on an inner node (`LazySaveableStateHolderProvider`). Check `!isViewNode()` first before comparing `simpleComponentName()`.
 */
internal val COMPOSE_LAZY_CONTAINER_NAMES =
  setOf(
    "LazyColumn",
    "LazyRow",
    "LazyVerticalGrid",
    "LazyHorizontalGrid",
    "LazyVerticalStaggeredGrid",
    "LazyHorizontalStaggeredGrid",
    "HorizontalPager",
    "VerticalPager",
    "ScalingLazyColumn",
    "TransformingLazyColumn",
  )
