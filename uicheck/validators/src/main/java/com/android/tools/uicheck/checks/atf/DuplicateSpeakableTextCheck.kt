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
import com.android.tools.uicheck.checks.CheckContext
import com.android.tools.uicheck.checks.ComponentTreeCheck
import com.android.tools.uicheck.checks.childViewportClip
import com.android.tools.uicheck.checks.findBottomBars
import com.android.tools.uicheck.checks.hasAction
import com.android.tools.uicheck.checks.intersects
import com.android.tools.uicheck.checks.isScrollableContainer
import com.android.tools.uicheck.checks.isTextComponent
import com.android.tools.uicheck.checks.isTextFieldComponent
import com.android.tools.uicheck.checks.isViewNode
import com.android.tools.uicheck.checks.isVisible
import com.android.tools.uicheck.checks.toRectData
import com.android.tools.uicheck.snapshot.UiCheckBounds
import com.android.tools.uicheck.snapshot.UiCheckIssue
import com.android.tools.visuallint.VisualLintErrorType

/**
 * Finds clickable items whose speakable text duplicates another visible item on the screen, mirroring ATF's `DuplicateSpeakableTextCheck`.
 */
internal object DuplicateSpeakableTextCheck : ComponentTreeCheck {
  private const val HELP_URL = "https://support.google.com/accessibility/android/answer/7102513"
  // Matches ATF ViewHierarchyElementUtils.ruleSwitch (checkInstanceOf Switch / ToggleButton).
  private val VIEW_SWITCH_ACCESSIBILITY_CLASS_NAMES = setOf("android.widget.Switch", "android.widget.ToggleButton")

  /** Checks for clickable elements whose speakable text labels duplicate other on-screen items. */
  override fun check(context: CheckContext): List<UiCheckIssue> {
    val screenClip = ComponentBounds(0, 0, context.screenWidthPx.coerceAtLeast(0), context.screenHeightPx.coerceAtLeast(0))
    val rawItems = collectSpeakableItems(context.roots, screenClip, context.findBottomBars(), context.screenHeightPx)
    return deduplicateComposeItems(rawItems)
      .groupBy { it.text }
      .values
      .mapNotNull { group ->
        if (group.size < 2) return@mapNotNull null
        val clickable = group.firstOrNull { it.isClickable } ?: return@mapNotNull null
        createIssueData(clickable.node, context, clickable.text, group.size - 1)
      }
  }

  /** Iteratively visits [roots] in pre-order to collect visible clickable and non-clickable speakable items. */
  private fun collectSpeakableItems(
    roots: List<ComponentTreeNode>,
    screenClip: ComponentBounds,
    bottomBars: List<ComponentBounds>,
    screenHeightPx: Int,
  ): List<SpeakableItem> = buildList {
    val stack = ArrayDeque<SpeakableTraversalNode>(roots.size)
    for (i in roots.lastIndex downTo 0) {
      stack.addLast(SpeakableTraversalNode(roots[i], screenClip, insideFocusUnit = false))
    }

    while (stack.isNotEmpty()) {
      val (node, clip, insideFocusUnit) = stack.removeLast()
      if (!node.isVisibleInClip(clip)) continue

      val isFocusUnit = node.isSpeakableFocusUnit()
      val item = if (isFocusUnit) node.toFocusUnitItem() else node.toNonClickableItem(insideFocusUnit)
      if (item != null) add(item)

      val children = node.children ?: continue
      val childClip = node.childViewportClip(clip, bottomBars, screenHeightPx)
      val nextInsideFocusUnit = insideFocusUnit || isFocusUnit
      for (i in children.lastIndex downTo 0) {
        stack.addLast(SpeakableTraversalNode(children[i], childClip, nextInsideFocusUnit))
      }
    }
  }

  /**
   * Deduplicates same-bounds Compose layout echoes on `(bounds, text)` while preserving all classic `View` items. When a tap-clickable
   * Compose node shares `(bounds, text)` with an earlier non-clickable entry, upgrades the entry to the tap-clickable item.
   */
  private fun deduplicateComposeItems(items: List<SpeakableItem>): List<SpeakableItem> = buildList {
    val seen = mutableMapOf<ItemKey, Int>()
    for (item in items) {
      if (item.node.isViewNode()) {
        // View hierarchies preserve overlapping siblings in ATF.
        add(item)
        continue
      }
      val key = ItemKey(item.node.bounds.toRectData(), item.text)
      val existingIndex = seen[key]
      if (existingIndex == null) {
        seen[key] = size
        add(item)
      } else if (!this[existingIndex].isClickable && item.isClickable) {
        this[existingIndex] = item
      }
    }
  }

  /** Returns true if this node is visible, intersects [clip], and does not hide its accessibility subtree. */
  private fun ComponentTreeNode.isVisibleInClip(clip: ComponentBounds): Boolean =
    isVisible() && bounds.intersects(clip) && !hidesSubtreeFromAccessibility()

  /** Resolves a focus unit's trimmed subtree announcement into a [SpeakableItem], or null if blank. */
  private fun ComponentTreeNode.toFocusUnitItem(): SpeakableItem? {
    val text = speakableTextOfSubtree().trim()
    if (text.isEmpty()) return null
    // ATF's DuplicateSpeakableTextCheck only warns on tap-clickable nodes; long-click-only and merging items stay non-clickable.
    return SpeakableItem(node = this, text = text, isClickable = isTapClickable())
  }

  /** Resolves a standalone non-clickable node's own speakable label into a [SpeakableItem], or null if ineligible or blank. */
  private fun ComponentTreeNode.toNonClickableItem(insideFocusUnit: Boolean): SpeakableItem? {
    if (insideFocusUnit || isNotImportantForAccessibility() || isExcludedScrollable()) return null
    val label = ownSpeakableLabel() ?: return null
    return SpeakableItem(node = this, text = label, isClickable = false)
  }

  /**
   * Returns true if [child] starts a separate focus-unit boundary inside this node: unconditionally for classic Views (matching ATF
   * `getSpeakableTextFromElementSubtree`), or when [child] has distinct bounds from [rootBounds] in Compose.
   */
  private fun ComponentTreeNode.isNestedFocusUnitBoundary(child: ComponentTreeNode, rootBounds: ComponentBounds): Boolean =
    child.isSpeakableFocusUnit() && (isViewNode() || child.isViewNode() || child.bounds != rootBounds)

  /**
   * Component-Tree Extension (Recursive Merged-Text Descendant Detection): Returns true when any visible descendant within the same
   * accessibility focus unit as [rootBounds] is a text component.
   *
   * Purpose: Prevents merged Compose containers (`Button -> Surface -> Row -> Text` or `Card -> Column -> Text`) whose `LayoutNode`
   * collapsed `semantics["text"]` mirrors descendant `Text` nodes from double-counting container text alongside leaf `Text` nodes, while
   * stopping at nested focus-unit boundaries so outer text is not suppressed by an inner button's label. Why needed beyond ATF:
   * `ComposeSemanticsExtractor` populates `semantics["text"]` on merged ancestor containers as well as leaf `Text` nodes.
   */
  private fun ComponentTreeNode.hasVisibleTextDescendantExtension(rootBounds: ComponentBounds = bounds): Boolean =
    children?.any { child ->
      child.isVisible() &&
        !child.hidesSubtreeFromAccessibility() &&
        !isNestedFocusUnitBoundary(child, rootBounds) &&
        if (!child.isNotImportantForAccessibility() && child.contentDescriptionText() != null) {
          false
        } else {
          (!child.isNotImportantForAccessibility() && child.isTextComponent() && child.directText() != null) ||
            child.hasVisibleTextDescendantExtension(rootBounds)
        }
    } == true

  /** Returns true if this node is an editable text field by semantics or component type. */
  private fun ComponentTreeNode.isEditableField(): Boolean = semantics?.get("editable") == "true" || isTextFieldComponent()

  /** Returns true if this node is a non-editable scrollable container excluded from speakable focus units. */
  private fun ComponentTreeNode.isExcludedScrollable(): Boolean = isScrollableContainer() && !isEditableField()

  /** Returns true if this node is an important, non-excluded focus unit (clickable or Compose merging/clickable semantics). */
  private fun ComponentTreeNode.isSpeakableFocusUnit(): Boolean =
    !isNotImportantForAccessibility() &&
      !isExcludedScrollable() &&
      (isClickable() || (!isViewNode() && (semantics?.get("mergingSemantics") == "true" || hasAction("OnClick"))))

  /**
   * Returns this node's trimmed `stateDescription` from semantics, falling back to View `checkable`/`checked` flags or Compose
   * `toggleableState` / non-`Tab` `selected` states, matching ATF and Compose's accessibility delegate.
   */
  private fun ComponentTreeNode.stateDescriptionText(): String? {
    val explicit = semantics?.get("stateDescription")?.trim()?.takeIf { it.isNotEmpty() }
    if (explicit != null) return explicit
    if (isViewNode()) {
      if (semantics?.get("checkable") != "true") return null
      val isSwitch = semantics?.get("accessibilityClassName") in VIEW_SWITCH_ACCESSIBILITY_CLASS_NAMES
      return if (semantics?.get("checked") == "true") {
        if (isSwitch) "On" else "Checked"
      } else {
        if (isSwitch) "Off" else "Not checked"
      }
    }
    val toggleState = semantics?.get("toggleableState")?.trim()?.takeIf { it.isNotEmpty() }
    if (toggleState != null) {
      val isSwitch = semantics?.get("role") == "Switch"
      return when (toggleState) {
        "On" -> if (isSwitch) "On" else "Checked"
        "Off" -> if (isSwitch) "Off" else "Not checked"
        "Indeterminate" -> "Partially checked"
        else -> toggleState
      }
    }
    if (semantics?.get("role") == "Tab") return null
    return when (semantics?.get("selected")) {
      "true" -> "Selected"
      "false" -> "Not selected"
      else -> null
    }
  }

  /** Returns this node's trimmed `contentDescription` from semantics, or null if blank. */
  private fun ComponentTreeNode.contentDescriptionText(): String? = semantics?.get("contentDescription")?.trim()?.takeIf { it.isNotEmpty() }

  /** Returns this node's trimmed `text` from semantics, or null if blank. */
  private fun ComponentTreeNode.directText(): String? = semantics?.get("text")?.trim()?.takeIf { it.isNotEmpty() }

  /**
   * Whether this node exposes its own speakable text within [rootBounds]: a text component, an editable field, or a node with text and no
   * visible text descendants ([hasVisibleTextDescendantExtension]).
   */
  private fun ComponentTreeNode.hasOwnSpeakableText(rootBounds: ComponentBounds = bounds): Boolean {
    val hasDirectText = directText() != null
    return hasDirectText && (isTextComponent() || isEditableField() || !hasVisibleTextDescendantExtension(rootBounds))
  }

  /** Returns this node's own speakable state, `contentDescription`, or text label, or null if none. */
  private fun ComponentTreeNode.ownSpeakableLabel(): String? {
    val primaryLabel = contentDescriptionText() ?: if (hasOwnSpeakableText()) directText() else null
    val stateDesc = stateDescriptionText()
    if (stateDesc == null) return primaryLabel
    return if (primaryLabel == null) stateDesc else "$stateDesc, $primaryLabel"
  }

  /**
   * Collects the merged speakable text announced for a focus unit and its subtree in pre-order, stopping at nested focus-unit boundaries
   * ([isNestedFocusUnitBoundary]) and at nodes with a `contentDescription`, which replaces the text inside them.
   */
  private fun ComponentTreeNode.speakableTextOfSubtree(): String {
    val rootBounds = bounds
    val seenSameBoundsStates = mutableSetOf<String>()
    val seenSameBoundsEditableTexts = mutableSetOf<String>()
    val parts = buildList {
      val stack = ArrayDeque<ComponentTreeNode>()
      stack.addLast(this@speakableTextOfSubtree)
      while (stack.isNotEmpty()) {
        val node = stack.removeLast()
        if (!node.isVisible() || node.hidesSubtreeFromAccessibility()) continue
        if (node !== this@speakableTextOfSubtree && isNestedFocusUnitBoundary(node, rootBounds)) continue
        if (!node.isNotImportantForAccessibility()) {
          val isSameBoundsCompose = !node.isViewNode() && node.bounds == rootBounds
          node.stateDescriptionText()?.let { stateDesc ->
            if (!isSameBoundsCompose || seenSameBoundsStates.add(stateDesc)) add(stateDesc)
          }
          // Like TalkBack and ATF, a contentDescription replaces the text of the node and everything inside it.
          val contentDescription = node.contentDescriptionText()
          if (contentDescription != null) {
            add(contentDescription)
            continue
          }
          if (node.hasOwnSpeakableText(rootBounds)) {
            node.directText()?.let { text ->
              if (!isSameBoundsCompose || !node.isEditableField() || seenSameBoundsEditableTexts.add(text)) add(text)
            }
          }
        }
        val children = node.children ?: continue
        for (i in children.lastIndex downTo 0) {
          stack.addLast(children[i])
        }
      }
    }
    return parts.joinToString(", ")
  }

  /** Creates a duplicate speakable text finding for [node] with explicit [text] and duplicate [otherCount]. */
  private fun createIssueData(
    node: ComponentTreeNode,
    context: CheckContext,
    text: String,
    otherCount: Int,
  ): UiCheckIssue =
    buildIssueData(
      node = node,
      context = context,
      errorType = VisualLintErrorType.ATF,
      message = "Duplicate speakable text present",
      description =
        learnMore(
          """This clickable item's speakable text: "$text" is identical to that of $otherCount other item(s).""",
          HELP_URL,
        ),
    )
}

/** Represents a single visible accessibility item and its resolved speakable announcement. */
private data class SpeakableItem(
  val node: ComponentTreeNode,
  val text: String,
  val isClickable: Boolean,
)

/** Deduplication key for same-bounds Compose layout echoes sharing [bounds] and resolved [text]. */
private data class ItemKey(
  val bounds: UiCheckBounds,
  val text: String,
)

/** One node on the iterative DFS worklist, carrying its active visibility [clip] and whether it is inside a focus unit. */
private data class SpeakableTraversalNode(
  val node: ComponentTreeNode,
  val clip: ComponentBounds,
  val insideFocusUnit: Boolean,
)
