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
import com.android.tools.uicheck.checks.CheckContext
import com.android.tools.uicheck.checks.ComponentTreeCheck
import com.android.tools.uicheck.checks.VIEW_EDIT_TEXT_ACCESSIBILITY_CLASS_NAMES
import com.android.tools.uicheck.checks.isViewNode
import com.android.tools.uicheck.checks.visibleNodes
import com.android.tools.uicheck.snapshot.UiCheckIssue
import com.android.tools.visuallint.VisualLintErrorType

/**
 * Finds editable text fields with a `contentDescription`, which screen readers announce instead of the entered text, mirroring ATF's
 * `EditableContentDescCheck`.
 */
internal object EditableContentDescCheck : ComponentTreeCheck {
  private const val HELP_URL = "https://support.google.com/accessibility/android/answer/6378120"

  /** Checks for editable text fields with content descriptions that obscure typed text. */
  override fun check(context: CheckContext): List<UiCheckIssue> =
    context
      .candidateNodes()
      .filter { node ->
        !node.isNotImportantForAccessibility() &&
          node.isEditableText() &&
          !node.contentDescription().isNullOrEmpty() &&
          !node.isComposeMergingWithSemanticDescendants()
      }
      .deduplicateComposeEditableNodes()
      .map { createIssueData(it, context) }

  /**
   * Returns candidate nodes in pre-order: Compose roots use [visibleNodes] (matching Compose's `AccessibilityNodeInfo` tree), while classic
   * View roots traverse all non-`INVISIBLE`/`GONE` subtrees without viewport clipping, zero-size, or alpha filtering (matching ATF's
   * `EditableContentDescCheck`, which only checks `isImportantForAccessibility`).
   */
  private fun CheckContext.candidateNodes(): List<ComponentTreeNode> {
    val (viewRoots, composeRoots) = roots.partition { it.isViewNode() }
    val composeNodes =
      if (composeRoots.isNotEmpty()) {
        copy(roots = composeRoots).visibleNodes(skipSubtree = { it.hidesSubtreeFromAccessibility() }).toList()
      } else {
        emptyList()
      }
    val viewNodes = collectViewNodes(viewRoots)
    return when {
      composeNodes.isEmpty() -> viewNodes
      viewNodes.isEmpty() -> composeNodes
      else -> composeNodes + viewNodes
    }
  }

  /** Returns classic `View` nodes from [roots] in pre-order, pruning `INVISIBLE`/`GONE` and `noHideDescendants` subtrees. */
  private fun collectViewNodes(roots: List<ComponentTreeNode>): List<ComponentTreeNode> {
    if (roots.isEmpty()) return emptyList()
    return buildList {
      val stack = ArrayDeque(roots.asReversed())
      while (stack.isNotEmpty()) {
        val node = stack.removeLast()
        if (node.isHiddenByVisibility() || node.hidesSubtreeFromAccessibility()) continue
        add(node)
        node.children?.asReversed()?.forEach { stack.addLast(it) }
      }
    }
  }

  /**
   * Returns true if this is a Compose merging node with at least one semantic descendant. In that case Compose omits
   * `AccessibilityNodeInfo.contentDescription` on the editable node itself and exposes it on a separate non-editable child node so it does
   * not obscure typed text.
   */
  private fun ComponentTreeNode.isComposeMergingWithSemanticDescendants(): Boolean =
    !isViewNode() && semantics?.get("mergingSemantics") == "true" && hasSemanticDescendant()

  /** Returns true if any descendant carries non-empty semantics. */
  private fun ComponentTreeNode.hasSemanticDescendant(): Boolean =
    children.orEmpty().any { !it.semantics.isNullOrEmpty() || it.hasSemanticDescendant() }

  /** Returns true if this classic `View` has `INVISIBLE` or `GONE` visibility. */
  private fun ComponentTreeNode.isHiddenByVisibility(): Boolean {
    val visibility = semantics?.get("visibility")
    return visibility == "INVISIBLE" || visibility == "GONE"
  }

  /**
   * Component Tree extension (not in ATF): keeps at most one Compose editable node per bounds rect while preserving every classic `View`.
   *
   * Purpose: prevents duplicate issues when a Compose text-field wrapper and its inner `CoreTextField` `Box` both carry `editable` and
   * `contentDescription` at identical bounds. Why needed beyond ATF: Compose's accessibility tree merges those nodes into one
   * `AccessibilityNodeInfo`, whereas classic Android View hierarchies keep distinct overlapping `EditText` Views separate.
   */
  private fun List<ComponentTreeNode>.deduplicateComposeEditableNodes(): List<ComponentTreeNode> = distinctBy {
    if (it.isViewNode()) Any() else it.bounds
  }

  /**
   * Returns true if accessibility services see this node as editable text, matching ATF's `isEditable()` or `EditText` check. Views export
   * `semantics["editable"]` and `semantics["accessibilityClassName"]`; Compose exports `semantics["editable"]`.
   */
  private fun ComponentTreeNode.isEditableText(): Boolean =
    semantics?.get("editable") == "true" ||
      (isViewNode() && semantics?.get("accessibilityClassName") in VIEW_EDIT_TEXT_ACCESSIBILITY_CLASS_NAMES)

  /** Returns the `contentDescription` of this node, or null if it has none. Not trimmed: ATF reports whitespace-only descriptions too. */
  private fun ComponentTreeNode.contentDescription(): String? = semantics?.get("contentDescription")

  /** Creates an editable text content description finding for [node]. */
  private fun createIssueData(node: ComponentTreeNode, context: CheckContext): UiCheckIssue {
    val contentDesc = node.contentDescription().orEmpty()
    return buildIssueData(
      node = node,
      context = context,
      errorType = VisualLintErrorType.ATF,
      message = "Editable text view with contentDescription",
      description =
        learnMore(
          "This editable text field has a contentDescription (\"$contentDesc\"), " +
            "which can obscure the user's entered text for screen readers.",
          HELP_URL,
        ),
    )
  }
}
