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
import com.android.tools.uicheck.checks.COMPOSE_BUTTON_NAMES
import com.android.tools.uicheck.checks.CheckContext
import com.android.tools.uicheck.checks.ComponentTreeCheck
import com.android.tools.uicheck.checks.VIEW_EDIT_TEXT_ACCESSIBILITY_CLASS_NAMES
import com.android.tools.uicheck.checks.childViewportClip
import com.android.tools.uicheck.checks.dpToPx
import com.android.tools.uicheck.checks.findBottomBars
import com.android.tools.uicheck.checks.hasAction
import com.android.tools.uicheck.checks.intersection
import com.android.tools.uicheck.checks.intersects
import com.android.tools.uicheck.checks.isScrollableContainer
import com.android.tools.uicheck.checks.isTextComponent
import com.android.tools.uicheck.checks.isTextFieldComponent
import com.android.tools.uicheck.checks.isViewNode
import com.android.tools.uicheck.checks.isVisible
import com.android.tools.uicheck.checks.simpleComponentName
import com.android.tools.uicheck.snapshot.UiCheckIssue
import com.android.tools.visuallint.VisualLintErrorType

/** Traversal frame carrying the active viewport clip, Compose scope, and enclosing touch/merging state. */
private data class SpeakableTargetFrame(
  val node: ComponentTreeNode,
  val clip: ComponentBounds,
  val composeScope: Int,
  val enclosingTouchTargetBounds: ComponentBounds?,
  val insideMergingNode: Boolean,
)

/** Candidate speakable target paired with its active viewport [clip] and [composeScope] (incremented across `View` boundaries). */
private data class SpeakableTarget(val node: ComponentTreeNode, val clip: ComponentBounds, val composeScope: Int)

/** Deduplication key scoping same-bounds Compose target matching to one Compose subtree. */
private data class ComposeBoundsKey(val composeScope: Int, val bounds: ComponentBounds)

/** Screen viewport metadata shared across target collection and subtree clipping. */
private data class ViewportContext(val bottomBars: List<ComponentBounds>, val screenHeightPx: Int)

/** Classification of visible, unclipped descendants under a clickable container for wrapper skipping. */
private enum class SubtreeTargets {
  NONE,
  TARGETS_ONLY,
  HAS_NON_TARGET,
}

/**
 * Ports ATF's `SpeakableTextPresentCheck`: flags touch targets and screen-reader-focusable Compose images with no speakable text, content
 * description, or state. Editable fields are treated as self-describing since `EditText.getHint()` is not serialized separately.
 */
internal object SpeakableTextPresentCheck : ComponentTreeCheck {
  private const val HELP_URL = "https://support.google.com/accessibility/android/answer/7158690"
  // TODO(b/592165181): Remove these padding/container constants and hasCollapsedMaterialButtonContent once
  // ComposeSemanticsExtractor preserves merged text semantics when a Button's inner Text collapses to 0x0.
  /** Horizontal padding of `ButtonDefaults.ContentPadding` (`24dp` start + `24dp` end). */
  private const val MIN_MATERIAL_BUTTON_HORIZONTAL_PADDING_DP = 48
  /** Vertical padding of `ButtonDefaults.ContentPadding` (`8dp` top + `8dp` bottom). */
  private const val MIN_MATERIAL_BUTTON_VERTICAL_PADDING_DP = 16
  private val COLLAPSIBLE_INNER_CONTAINERS = setOf("Box", "Row")

  /** Checks for interactive touch targets that lack speakable text labels. */
  override fun check(context: CheckContext): List<UiCheckIssue> {
    if (context.roots.isEmpty()) return emptyList()
    val viewport = ViewportContext(context.findBottomBars(), context.screenHeightPx)
    val collectedTargets = collectSpeakableTargets(context, viewport)
    val activeTargets = deduplicateComposeTargets(collectedTargets)
    val unlabeledTargets = activeTargets.filter { target -> target.needsSpeakableText(viewport) }
    return unlabeledTargets.map { target -> createIssueData(target.node, context) }
  }

  /** Returns true when this target has no speakable text and is not a pure wrapper around nested touch targets. */
  private fun SpeakableTarget.needsSpeakableText(viewport: ViewportContext): Boolean {
    val hasLabel = node.hasSpeakableTextInSubtree()
    if (hasLabel) return false
    val isPureWrapper = node.wrapsOnlyNestedTouchTargets(clip, viewport)
    return !isPureWrapper
  }

  /**
   * Keeps Compose targets not fully covered by a later same-bounds sibling in the same Compose scope while preserving all classic `View`
   * targets. A later target covers an earlier one only when its touch area contains the earlier target's touch area.
   */
  private fun deduplicateComposeTargets(targets: List<SpeakableTarget>): List<SpeakableTarget> {
    val keptTouchAreasByBounds = mutableMapOf<ComposeBoundsKey, MutableList<ComponentBounds>>()
    val topmostFirst =
      targets.asReversed().filter { target ->
        if (target.node.isViewNode()) return@filter true
        val key = ComposeBoundsKey(target.composeScope, target.node.bounds)
        val touchArea = target.node.touchBounds ?: target.node.bounds
        val coveringAreas = keptTouchAreasByBounds.getOrPut(key) { mutableListOf() }
        if (coveringAreas.any { laterArea -> laterArea.contains(touchArea) }) return@filter false
        coveringAreas.add(touchArea)
        true
      }
    return topmostFirst.asReversed()
  }

  /** Returns true if this rect fully contains [other]. */
  private fun ComponentBounds.contains(other: ComponentBounds): Boolean =
    left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

  /** Collects visible touch targets and standalone screen-reader-focusable Compose images in pre-order. */
  private fun collectSpeakableTargets(context: CheckContext, viewport: ViewportContext): List<SpeakableTarget> {
    val screenClip = ComponentBounds(0, 0, context.screenWidthPx.coerceAtLeast(0), context.screenHeightPx.coerceAtLeast(0))
    val stack = ArrayDeque<SpeakableTargetFrame>(context.roots.size)
    for (i in context.roots.lastIndex downTo 0) {
      stack.addLast(
        SpeakableTargetFrame(
          node = context.roots[i],
          clip = screenClip,
          composeScope = 0,
          enclosingTouchTargetBounds = null,
          insideMergingNode = false,
        )
      )
    }

    var nextComposeScope = 0
    return buildList {
      while (stack.isNotEmpty()) {
        val entry = stack.removeLast()
        val node = entry.node
        if (isSkipped(entry, context.densityDpi)) continue

        val isTouchTarget = node.isTouchTarget()
        val isDistinctTouchTarget = isTouchTarget && (node.isViewNode() || node.bounds != entry.enclosingTouchTargetBounds)
        // Intentionally skips non-clickable mergingSemantics containers wrapping only an unlabeled role=Image to avoid false-positives on
        // unexported state.
        val isStandaloneComposeImage =
          !isTouchTarget &&
            entry.enclosingTouchTargetBounds == null &&
            !entry.insideMergingNode &&
            node.isScreenReaderFocusableComposeImage()

        if (isDistinctTouchTarget || isStandaloneComposeImage) {
          add(SpeakableTarget(node, entry.clip, entry.composeScope))
        }

        val nextEnclosingBounds = if (isTouchTarget) node.bounds else entry.enclosingTouchTargetBounds
        val childComposeScope = if (node.isViewNode()) ++nextComposeScope else entry.composeScope
        pushChildren(stack, entry, nextEnclosingBounds, childComposeScope, viewport)
      }
    }
  }

  /**
   * Pushes [entry]'s children onto [stack] in pre-order, updating viewport clip and resetting Compose state at `View` boundaries.
   *
   * @param stack DFS worklist holding pending traversal frames.
   * @param entry current traversal frame whose children are being pushed.
   * @param nextEnclosingBounds bounds of the nearest enclosing touch target (or null if none) for Compose descendants.
   * @param childComposeScope Compose subtree scope ID propagated to children (incremented across `View` boundaries).
   * @param viewport screen viewport metadata (bottom bars and height) used to clip nested scrollable containers.
   */
  private fun pushChildren(
    stack: ArrayDeque<SpeakableTargetFrame>,
    entry: SpeakableTargetFrame,
    nextEnclosingBounds: ComponentBounds?,
    childComposeScope: Int,
    viewport: ViewportContext,
  ) {
    val node = entry.node
    val children = node.children
    if (children.isNullOrEmpty()) return

    val childClip = node.childViewportClip(entry.clip, viewport.bottomBars, viewport.screenHeightPx)
    // Classic Views never act as Compose Surface delegates or mergingSemantics ancestors.
    val isView = node.isViewNode()
    val childEnclosingBounds = if (isView) null else nextEnclosingBounds
    val childInsideMerging = if (isView) false else entry.insideMergingNode || node.semantics?.get("mergingSemantics") == "true"

    for (i in children.lastIndex downTo 0) {
      stack.addLast(SpeakableTargetFrame(children[i], childClip, childComposeScope, childEnclosingBounds, childInsideMerging))
    }
  }

  /** Returns true when [entry]'s subtree should be skipped (hidden, clipped, collapsed Material button, or non-clickable text). */
  private fun isSkipped(entry: SpeakableTargetFrame, densityDpi: Int): Boolean {
    val node = entry.node
    if (!node.isVisible() || !node.bounds.intersects(entry.clip) || node.hidesSubtreeFromAccessibility()) return true
    if (node.hasCollapsedMaterialButtonContent(densityDpi)) return true
    // Clickable link spans inside a non-clickable Text belong to its label, not separate touch targets.
    return node.isTextComponent() && !node.isClickable()
  }

  /**
   * Returns true if this node is an accessibility-important, clickable (or selectable `Tab`/`RadioButton`) control, excluding non-editable
   * scrollable containers.
   */
  private fun ComponentTreeNode.isTouchTarget(): Boolean {
    if (isNotImportantForAccessibility() || (isScrollableContainer() && !isEditable())) return false
    return isClickable() || isSelectableComposeControl()
  }

  /** Returns true for a Compose `Tab` or `RadioButton` with `OnClick`, including selected ones that `isClickable()` excludes. */
  private fun ComponentTreeNode.isSelectableComposeControl(): Boolean =
    !isViewNode() && semantics?.get("role") in SELECTABLE_ONCE_ROLES && hasAction("OnClick")

  /** Returns true if this node is an independent touch target relative to an enclosing target (Views are always independent). */
  private fun ComponentTreeNode.isDistinctTouchTarget(enclosingBounds: ComponentBounds?, enclosingIsView: Boolean): Boolean =
    isTouchTarget() && (isViewNode() || enclosingIsView || bounds != enclosingBounds)

  /**
   * Component-Tree extension: matches Compose `role=Image` nodes outside clickable/merging ancestors so `Image(contentDescription = "")`
   * (screen-reader focusable in Compose, blank description dropped by exporter) keeps Live View parity.
   */
  private fun ComponentTreeNode.isScreenReaderFocusableComposeImage(): Boolean =
    !isViewNode() && !isNotImportantForAccessibility() && semantics?.get("role") == "Image"

  /** Creates a missing speakable text finding for [node]. */
  private fun createIssueData(node: ComponentTreeNode, context: CheckContext): UiCheckIssue =
    buildIssueData(
      node = node,
      context = context,
      errorType = VisualLintErrorType.ATF,
      message = "No speakable text present",
      description = learnMore("This item may not have a label readable by screen readers.", HELP_URL),
    )

  /**
   * Returns true if this visible node or a non-focusable descendant exposes speakable text. Does not apply the outer viewport clip so
   * partially visible labeled controls still find their descendant text, clipping only to nested scrollable containers' bounds.
   */
  private fun ComponentTreeNode.hasSpeakableTextInSubtree(
    clip: ComponentBounds? = null,
    rootBounds: ComponentBounds = bounds,
    rootIsView: Boolean = isViewNode(),
    isRoot: Boolean = true,
  ): Boolean {
    if (!isVisible() || hidesSubtreeFromAccessibility()) return false
    if (clip != null && !bounds.intersects(clip)) return false
    if (!isRoot && isDistinctTouchTarget(rootBounds, rootIsView)) return false
    if (isAccessibilityImportant() && hasDirectSpeakableText()) return true

    val childClip = if (isScrollableContainer()) clip?.intersection(bounds) ?: bounds else clip
    val childRootIsView = rootIsView || isViewNode()
    return children?.any { child ->
      child.hasSpeakableTextInSubtree(childClip, rootBounds, childRootIsView, isRoot = false)
    } == true
  }

  /** Returns true if this node directly exposes text, content/state description, or self-describing control state. */
  private fun ComponentTreeNode.hasDirectSpeakableText(): Boolean {
    val hasText = !semantics?.get("text").isNullOrBlank()
    val hasContentDesc = !semantics?.get("contentDescription").isNullOrBlank()
    val hasStateDesc = !semantics?.get("stateDescription").isNullOrBlank()
    return hasText || hasContentDesc || hasStateDesc || isSelfDescribing()
  }

  /** Returns true if this node is an editable text field by component type, semantics, or View `accessibilityClassName`. */
  private fun ComponentTreeNode.isEditable(): Boolean =
    isTextFieldComponent() ||
      semantics?.get("editable") == "true" ||
      (isViewNode() && semantics?.get("accessibilityClassName") in VIEW_EDIT_TEXT_ACCESSIBILITY_CLASS_NAMES)

  /** Returns true if this node announces its own state: an editable field, checkable View, or Compose toggleable/selectable non-Tab. */
  private fun ComponentTreeNode.isSelfDescribing(): Boolean {
    if (isEditable()) return true

    if (isViewNode()) return semantics?.get("checkable") == "true"
    val isToggleable = !semantics?.get("toggleableState").isNullOrBlank()
    val isSelectableNonTab = !semantics?.get("selected").isNullOrBlank() && semantics?.get("role") != "Tab"
    return isToggleable || isSelectableNonTab
  }

  /**
   * Component-Tree extension: returns true when this unlabeled clickable container wraps only visible, unclipped nested touch targets and
   * no other accessibility-important content. Modeled on ATF's `shouldFocusView` container skip, additionally flagging containers with
   * unlabeled non-`"no"` Views or `role=Image` descendants.
   */
  private fun ComponentTreeNode.wrapsOnlyNestedTouchTargets(clip: ComponentBounds, viewport: ViewportContext): Boolean =
    classifyNestedTargets(clip, viewport, rootBounds = bounds, rootIsView = isViewNode()) == SubtreeTargets.TARGETS_ONLY

  /**
   * Single-pass subtree classifier for [wrapsOnlyNestedTouchTargets]: returns [SubtreeTargets.HAS_NON_TARGET] if any visible, unclipped
   * branch holds non-target accessibility-important content, [SubtreeTargets.TARGETS_ONLY] if at least one nested touch target is wrapped,
   * or [SubtreeTargets.NONE] otherwise.
   */
  private fun ComponentTreeNode.classifyNestedTargets(
    clip: ComponentBounds,
    viewport: ViewportContext,
    rootBounds: ComponentBounds,
    rootIsView: Boolean,
  ): SubtreeTargets {
    val children = children
    if (children.isNullOrEmpty()) return SubtreeTargets.NONE

    val childClip = childViewportClip(clip, viewport.bottomBars, viewport.screenHeightPx)
    val childRootIsView = rootIsView || isViewNode()
    var hasTargets = false
    for (child in children) {
      if (!child.isVisible() || !child.bounds.intersects(childClip) || child.hidesSubtreeFromAccessibility()) continue
      if (child.isDistinctTouchTarget(rootBounds, childRootIsView)) {
        hasTargets = true
        continue
      }
      when (child.classifyNestedTargets(childClip, viewport, rootBounds, childRootIsView)) {
        SubtreeTargets.HAS_NON_TARGET -> return SubtreeTargets.HAS_NON_TARGET
        SubtreeTargets.TARGETS_ONLY -> hasTargets = true
        SubtreeTargets.NONE -> if (child.isAccessibilityImportant()) return SubtreeTargets.HAS_NON_TARGET
      }
    }
    return if (hasTargets) SubtreeTargets.TARGETS_ONLY else SubtreeTargets.NONE
  }

  /**
   * Returns true if this node is exposed in the accessibility tree (Views unless marked `"no"` / `"noHideDescendants"`, Compose nodes with
   * non-`testTag` semantics).
   */
  private fun ComponentTreeNode.isAccessibilityImportant(): Boolean {
    if (isNotImportantForAccessibility()) return false
    if (isViewNode()) return true
    return semantics?.keys?.any { it != "testTag" } == true
  }

  // TODO(b/592165181): Delete this workaround and its collapsed-button exemption tests once ComposeSemanticsExtractor preserves merged
  // text semantics for zero-size children.
  /**
   * Component-Tree extension: returns true for a Compose Material `Button` squeezed below `ButtonDefaults.ContentPadding` whose inner
   * `Surface` label collapsed to zero size (pruned by `ComponentTreeExtractor` even though `AccessibilityNodeInfo` retains the text).
   */
  private fun ComponentTreeNode.hasCollapsedMaterialButtonContent(densityDpi: Int): Boolean {
    if (isViewNode() || simpleComponentName() !in COMPOSE_BUTTON_NAMES) return false
    val surface = children?.firstOrNull { it.simpleComponentName() == "Surface" } ?: return false

    val isWidthCollapsed = bounds.width <= MIN_MATERIAL_BUTTON_HORIZONTAL_PADDING_DP.dpToPx(densityDpi)
    val isHeightCollapsed = bounds.height <= MIN_MATERIAL_BUTTON_VERTICAL_PADDING_DP.dpToPx(densityDpi)
    if (!isWidthCollapsed && !isHeightCollapsed) return false

    val surfaceChildren = surface.children
    if (surfaceChildren.hasEmptyOrZeroSizeChild()) return true

    val innerContainer =
      surfaceChildren?.singleOrNull()?.takeIf { it.simpleComponentName() in COLLAPSIBLE_INNER_CONTAINERS } ?: return false
    return innerContainer.children.hasEmptyOrZeroSizeChild()
  }

  /** Returns true if this child list is null/empty or contains any child collapsed to zero width or height. */
  private fun List<ComponentTreeNode>?.hasEmptyOrZeroSizeChild(): Boolean =
    isNullOrEmpty() || any { it.bounds.width <= 0 || it.bounds.height <= 0 }
}
