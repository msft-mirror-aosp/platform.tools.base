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
import com.android.tools.uicheck.UiCheckErrorType
import com.android.tools.uicheck.checks.CheckContext
import com.android.tools.uicheck.checks.ComponentTreeCheck
import com.android.tools.uicheck.checks.childViewportClip
import com.android.tools.uicheck.checks.findBottomBars
import com.android.tools.uicheck.checks.intersects
import com.android.tools.uicheck.checks.isViewNode
import com.android.tools.uicheck.checks.isViewTextOrButton
import com.android.tools.uicheck.checks.isVisible
import com.android.tools.uicheck.snapshot.UiCheckIssue
import java.util.Locale

/** Worklist item for [LinkPurposeUnclearCheck] carrying the node's [parent] and active viewport [clip]. */
private data class LinkWorkItem(val node: ComponentTreeNode, val parent: ComponentTreeNode?, val clip: ComponentBounds)

/**
 * Finds inline links whose text consists only of generic English stopwords (such as `"link"`, `"here"`, or `"click here"`) or contains no
 * words at all, mirroring ATF's `LinkPurposeUnclearCheck`.
 *
 * Evaluates exported [ComponentTreeNode.linkSpans] on both Compose (`LinkAnnotation`/`UrlAnnotation`) and classic Android `TextView`
 * (`ClickableSpan`/`URLSpan`) nodes, emitting one issue per unclear link span.
 */
internal object LinkPurposeUnclearCheck : ComponentTreeCheck {
  private const val HELP_URL = "https://support.google.com/accessibility/android/answer/9663312"

  /** ATF 4.1.1 `LinkPurposeUnclearCheck.ENGLISH_STOPWORDS`. */
  private val ENGLISH_STOPWORDS = setOf("click", "tap", "go", "here", "learn", "more", "this", "page", "link", "about")

  // ATF 4.1.1 `LinkPurposeUnclearCheck.WORD_PATTERN`: ASCII-only `\w+`, so non-ASCII text never counts as a word.
  private val WORD_PATTERN = Regex("\\w+")

  /** Checks for inline links composed exclusively of generic English stopwords (or empty/punctuation-only text). */
  override fun check(context: CheckContext): List<UiCheckIssue> {
    if (context.locale.language != Locale.ENGLISH.language) return emptyList()
    return collectCandidateNodes(context).flatMap { node ->
      node.linkSpans.orEmpty().filter(::hasOnlyStopwords).map { linkText -> createIssueData(node, context, linkText) }
    }
  }

  /**
   * Collects candidate nodes carrying exported `linkSpans` in one pre-order traversal, dispatching per node so hybrid `ComposeView` and
   * `AndroidView` trees work. Compose nodes follow the visible, accessibility-important node rules (matching Compose's
   * `AccessibilityNodeInfo` tree), while classic `View` nodes only prune `INVISIBLE`/`GONE` subtrees and must be a `TextView`, without
   * viewport clipping or `importantForAccessibility` filtering (matching ATF's `WindowHierarchyElementAndroid` builder and
   * `LinkPurposeUnclearCheck`).
   */
  private fun collectCandidateNodes(context: CheckContext): List<ComponentTreeNode> {
    val screenClip = ComponentBounds(0, 0, context.screenWidthPx.coerceAtLeast(0), context.screenHeightPx.coerceAtLeast(0))
    val bottomBars = context.findBottomBars()
    val pending = ArrayDeque(context.roots.asReversed().map { LinkWorkItem(it, parent = null, screenClip) })
    return buildList {
      while (pending.isNotEmpty()) {
        val (node, parent, clip) = pending.removeLast()
        if (node.isViewNode()) {
          if (node.isHiddenByVisibility()) continue
          if (!node.linkSpans.isNullOrEmpty() && node.isViewTextOrButton()) add(node)
        } else {
          if (!node.isVisible() || !node.bounds.intersects(clip) || node.hidesSubtreeFromAccessibility()) continue
          if (node.isComposeLinkCandidate(parent)) add(node)
        }
        val childClip = node.childViewportClip(clip, bottomBars, context.screenHeightPx)
        node.children?.asReversed()?.forEach { pending.addLast(LinkWorkItem(it, node, childClip)) }
      }
    }
  }

  /**
   * Returns true if this visible Compose node is accessibility-important, has `linkSpans`, and is not an exporter echo of [parent].
   *
   * Intentionally skips re-implementing Compose's `className` overrides (such as `Role.Image`, `Role.DropdownList`, `Role.ValuePicker`,
   * `ProgressBarRangeInfo`, or scrollable ranges) that would exclude a node from ATF's `checkInstanceOf("android.widget.TextView")`, since
   * non-text roles rarely carry `linkSpans`.
   */
  private fun ComponentTreeNode.isComposeLinkCandidate(parent: ComponentTreeNode?): Boolean =
    !isNotImportantForAccessibility() && !linkSpans.isNullOrEmpty() && (parent == null || !isLinkEchoOf(parent))

  /**
   * Component Tree extension (not in ATF): returns true if this Compose node is an exporter echo of [parent] (see [isEchoOf]) with the same
   * `linkSpans`. A named wrapper and its inferred child can share one `LayoutNode`, while the accessibility tree ATF reads holds a single
   * node. Callers must ensure `!isViewNode()`.
   */
  private fun ComponentTreeNode.isLinkEchoOf(parent: ComponentTreeNode): Boolean = isEchoOf(parent) && linkSpans == parent.linkSpans

  /**
   * Returns true if every word in [text] is an English stopword, including empty or punctuation-only strings (matching ATF's
   * `LinkPurposeUnclearCheck.hasOnlyStopwords`).
   */
  private fun hasOnlyStopwords(text: String): Boolean =
    WORD_PATTERN.findAll(text).all { it.value.lowercase(Locale.US) in ENGLISH_STOPWORDS }

  /** Creates an unclear link purpose finding for [node] with [unclearLinkText]. */
  private fun createIssueData(node: ComponentTreeNode, context: CheckContext, unclearLinkText: String): UiCheckIssue =
    buildIssueData(
      node = node,
      context = context,
      errorType = UiCheckErrorType.ATF,
      message = "Unclear text in link",
      description = learnMore("""The link text "$unclearLinkText" may not independently convey the link's purpose.""", HELP_URL),
    )
}
