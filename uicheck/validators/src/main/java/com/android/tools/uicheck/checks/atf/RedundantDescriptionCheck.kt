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
import com.android.tools.uicheck.checks.intersects
import com.android.tools.uicheck.checks.isGenericWrapper
import com.android.tools.uicheck.checks.isImageOrIconComponent
import com.android.tools.uicheck.checks.isViewNode
import com.android.tools.uicheck.checks.isVisible
import com.android.tools.uicheck.snapshot.UiCheckIssue
import com.android.tools.visuallint.VisualLintErrorType

/** Iterative pre-order traversal frame carrying the active viewport clip and enclosing clickable Compose control. */
private data class TraversalNode(
  val node: ComponentTreeNode,
  val clip: ComponentBounds,
  val enclosingClickable: ComponentTreeNode?,
)

/** Deduplication key for attributed Compose findings so nested wrappers with the same label report once. */
private data class ComposeIssueKey(
  val bounds: ComponentBounds,
  val contentDescription: String,
  val redundantWord: String,
)

/** One matched redundant keyword on [targetNode] before Compose deduplication. */
private data class RedundantMatch(
  val targetNode: ComponentTreeNode,
  val plainDescription: String,
  val composeKey: ComposeIssueKey?,
)

/** ATF 4.1.1 English keyword entry and its message template. */
private data class WordRule(
  val word: String,
  private val category: String,
  private val commaAfterDesc: Boolean,
) {
  // Matches ATF 4.1.1's `(?s).*\b(?i)<word>\b.*` whole-word check across multi-line descriptions.
  val pattern = Regex("(?s).*\\b(?i)$word\\b.*")

  /** Formats ATF's plain-text description for [contentDesc]. */
  fun formatDescription(contentDesc: String): String {
    val sep = if (commaAfterDesc) "," else ""
    return """This item's content description, "$contentDesc"$sep contains the $category "$word"."""
  }
}

/**
 * Ports ATF 4.1.1's `RedundantDescriptionCheck`: flags visible, important-for-accessibility items whose `contentDescription` contains a
 * redundant item type, state, or action keyword (such as `"button"`, `"checked"`, or `"tap"`).
 */
internal object RedundantDescriptionCheck : ComponentTreeCheck {
  private const val HELP_URL = "https://support.google.com/accessibility/android/answer/6378990"

  /** ATF 4.1.1 English item-type words (`ITEM_TYPE_WORD_KEYS`). */
  private val ITEM_TYPE_WORDS = listOf("button", "checkbox", "check box").map { WordRule(it, "item type", commaAfterDesc = false) }

  /** ATF 4.1.1 English state words (`STATE_WORD_KEYS`). */
  private val STATE_WORDS = listOf("checked", "unchecked", "selected", "unselected").map { WordRule(it, "state", commaAfterDesc = true) }

  /** ATF 4.1.1 English action words (`ACTION_WORD_KEYS`). */
  private val ACTION_WORDS = listOf("click", "swipe", "tap").map { WordRule(it, "action", commaAfterDesc = true) }

  private val WORD_RULES = ITEM_TYPE_WORDS + STATE_WORDS + ACTION_WORDS

  /** Checks for visible, important-for-accessibility items whose content description contains a redundant ATF keyword. */
  override fun check(context: CheckContext): List<UiCheckIssue> {
    val reportedComposeKeys = mutableSetOf<ComposeIssueKey>()
    return collectVisibleNodes(context)
      .flatMap(::findRedundantMatches)
      .filter { match -> match.composeKey == null || reportedComposeKeys.add(match.composeKey) }
      .map { match -> createIssueData(match.targetNode, context, match.plainDescription) }
  }

  /** Collects visible, unclipped, accessibility-reachable nodes in pre-order along with their enclosing clickable Compose control. */
  private fun collectVisibleNodes(context: CheckContext): List<TraversalNode> {
    if (context.roots.isEmpty()) return emptyList()
    val screenClip = ComponentBounds(0, 0, context.screenWidthPx.coerceAtLeast(0), context.screenHeightPx.coerceAtLeast(0))
    val bottomBars = context.findBottomBars()

    return buildList {
      val stack = ArrayDeque<TraversalNode>(context.roots.size)
      for (i in context.roots.lastIndex downTo 0) {
        stack.addLast(TraversalNode(context.roots[i], screenClip, enclosingClickable = null))
      }
      while (stack.isNotEmpty()) {
        val entry = stack.removeLast()
        if (isSkipped(entry)) continue
        add(entry)
        val children = entry.node.children
        if (!children.isNullOrEmpty()) {
          val nextClickable = nextEnclosingClickable(entry.node, entry.enclosingClickable)
          val childClip = entry.node.childViewportClip(entry.clip, bottomBars, context.screenHeightPx)
          for (i in children.lastIndex downTo 0) {
            stack.addLast(TraversalNode(children[i], childClip, nextClickable))
          }
        }
      }
    }
  }

  /** Returns true when [entry]'s node is invisible, outside its active viewport clip, or hidden from accessibility. */
  private fun isSkipped(entry: TraversalNode): Boolean =
    !entry.node.isVisible() || !entry.node.bounds.intersects(entry.clip) || entry.node.hidesSubtreeFromAccessibility()

  /** Matches [entry]'s `contentDescription` against all ATF keyword rules. */
  private fun findRedundantMatches(entry: TraversalNode): List<RedundantMatch> {
    val node = entry.node
    if (node.isNotImportantForAccessibility()) return emptyList()
    val contentDesc = node.semantics?.get("contentDescription")
    if (contentDesc.isNullOrBlank()) return emptyList()

    val targetNode = resolveComposeWrapperTargetExtension(node, entry.enclosingClickable)
    return WORD_RULES.mapNotNull { rule ->
      if (!rule.pattern.matches(contentDesc)) return@mapNotNull null
      val composeKey = if (node.isViewNode()) null else ComposeIssueKey(targetNode.bounds, contentDesc, rule.word)
      RedundantMatch(targetNode, rule.formatDescription(contentDesc), composeKey)
    }
  }

  /**
   * Tracks the nearest interactive Compose control down the tree, resetting at classic `View` boundaries and keeping [enclosingClickable]
   * when [node] is a same-bounds Compose wrapper inside it (`Button -> Surface -> Box`).
   */
  private fun nextEnclosingClickable(
    node: ComponentTreeNode,
    enclosingClickable: ComponentTreeNode?,
  ): ComponentTreeNode? {
    if (node.isViewNode()) return null
    if (node.isNotImportantForAccessibility() || !node.isClickable()) return enclosingClickable
    if (enclosingClickable != null && node.bounds == enclosingClickable.bounds && node.isGenericWrapper()) {
      return enclosingClickable
    }
    return node
  }

  /**
   * Component-Tree Extension (Compose Wrapper Target Attribution): Attributes findings on a Compose generic wrapper (`Box`, `Surface`) or
   * inner `Image`/`Icon` to [enclosingClickable], unless [node] is itself a nested clickable control with distinct bounds.
   *
   * Purpose: Ensures findings on inner Material wrappers or icons (`IconButton -> Icon -> Box`) report the user-facing clickable control's
   * bounds and call site, matching Compose's merged `AccessibilityNodeInfo`. Why needed beyond ATF: `PreviewComponentTree` retains unmerged
   * `Box`, `Surface`, and `Icon` nodes separately from their enclosing interactive composable.
   */
  private fun resolveComposeWrapperTargetExtension(
    node: ComponentTreeNode,
    enclosingClickable: ComponentTreeNode?,
  ): ComponentTreeNode {
    if (node.isViewNode() || enclosingClickable == null) return node
    if (!node.isGenericWrapper() && !node.isImageOrIconComponent()) return node
    if (node.isClickable() && node.bounds != enclosingClickable.bounds) return node
    return enclosingClickable
  }

  /** Creates a redundant description finding for [node] with [plainDescription]. */
  private fun createIssueData(
    node: ComponentTreeNode,
    context: CheckContext,
    plainDescription: String,
  ): UiCheckIssue =
    buildIssueData(
      node = node,
      context = context,
      errorType = VisualLintErrorType.ATF,
      message = "Item labelled with type or state",
      description = learnMore(plainDescription, HELP_URL),
    )
}
