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
import com.android.tools.uicheck.ProjectSourceFile
import com.android.tools.uicheck.UiCheckErrorType
import com.android.tools.uicheck.checks.SourceLocations
import com.android.tools.uicheck.checks.UserCodeFilter
import com.android.tools.uicheck.checks.bounds
import com.android.tools.uicheck.checks.context
import com.android.tools.uicheck.checks.node
import com.android.tools.uicheck.checks.sourceLoc
import com.android.tools.uicheck.snapshot.UiCheckSourceLocation
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test

class LinkPurposeUnclearCheckTest {

  private val userCode = UserCodeFilter(listOf(ProjectSourceFile(USER_FILE, USER_PACKAGE)))

  /**
   * Builds a Compose `Text` -> `LayoutWithLinksAndInlineContent` hierarchy matching real exported component trees, where
   * `semantics["text"]` and `linkSpans` live on the inner `BasicText.kt` `LayoutWithLinksAndInlineContent` node.
   */
  private fun composeLinkedText(
    textBounds: ComponentBounds,
    text: String,
    linkSpans: List<String>,
    lineNumber: Int = 42,
    semantics: Map<String, String> = emptyMap(),
  ): ComponentTreeNode =
    node(
      "Text",
      textBounds,
      sourceLocation = sourceLoc(USER_FILE, lineNumber, USER_PACKAGE),
      children =
        listOf(
          node(
            "LayoutWithLinksAndInlineContent",
            textBounds,
            sourceLocation = sourceLoc("BasicText.kt", 256, "androidx.compose.foundation.text"),
            semantics = mapOf("text" to text) + semantics,
            linkSpans = linkSpans,
          )
        ),
    )

  /** Builds a classic XML `TextView` (or subclass) node with exported [linkSpans]. */
  private fun viewLinkedText(
    className: String = "android.widget.TextView",
    a11yClassName: String = "android.widget.TextView",
    textBounds: ComponentBounds = bounds(0, 0, 400, 60),
    linkSpans: List<String>,
    extraSemantics: Map<String, String> = emptyMap(),
  ): ComponentTreeNode =
    node(
      className,
      textBounds,
      semantics = mapOf("accessibilityClassName" to a11yClassName) + extraSemantics,
      linkSpans = linkSpans,
    )

  /** Builds a named Compose wrapper sharing [child]'s `LayoutNode`, as the exporter does for an inferred `Text` child. */
  private fun linkWrapper(child: ComponentTreeNode): ComponentTreeNode =
    node(
      "MyLink",
      ECHO_BOUNDS,
      sourceLocation = sourceLoc(USER_FILE, 30, USER_PACKAGE),
      semantics = ECHO_SEMANTICS,
      linkSpans = listOf("here"),
      children = listOf(child),
    )

  /** Verifies that a Compose `LinkAnnotation` with stopword-only text reports the issue and resolves user source location. */
  @Test
  fun reportsStopwordLinkInCompose() {
    val textNode = composeLinkedText(bounds(0, 100, 600, 160), "This text contains a link.", listOf("link"), lineNumber = 199)
    val locations = SourceLocations.resolve(listOf(textNode), userCode)

    val issue = LinkPurposeUnclearCheck.check(context(textNode, sourceLocations = locations)).single()

    assertThat(issue.errorType).isEqualTo(UiCheckErrorType.ATF)
    assertThat(issue.message).isEqualTo("Unclear text in link")
    assertThat(issue.viewClassName).isEqualTo("LayoutWithLinksAndInlineContent")
    assertThat(issue.sourceLocation).isEqualTo(UiCheckSourceLocation(USER_FILE, 199, "Text"))
    assertThat(issue.description).contains("""The link text "link" may not independently convey the link's purpose.""")
    assertThat(issue.description).contains("https://support.google.com/accessibility/android/answer/9663312")
  }

  /** Verifies that descriptive and mixed-word links pass, including accented words that ATF splits into non-stopword pieces. */
  @Test
  fun acceptsDescriptiveLinks() {
    val textNode = composeLinkedText(bounds(0, 0, 600, 120), "Links", listOf("read more", "privacy policy", "clíck here"))

    assertThat(LinkPurposeUnclearCheck.check(context(textNode))).isEmpty()
  }

  /** Verifies that non-ASCII text does not count as a word, matching ATF's ASCII `\w+` pattern. */
  @Test
  fun ignoresNonAsciiWords() {
    val textNode = composeLinkedText(bounds(0, 0, 600, 120), "Links", listOf("日本語", "link 日本語", "this 페이지"))

    val descriptions = LinkPurposeUnclearCheck.check(context(textNode)).map { it.description }

    assertThat(descriptions).hasSize(3)
    assertThat(descriptions[0]).contains("\"日本語\"")
    assertThat(descriptions[1]).contains("\"link 日本語\"")
    assertThat(descriptions[2]).contains("\"this 페이지\"")
  }

  /** Verifies that empty, whitespace-only, and punctuation-only link spans are flagged, matching ATF. */
  @Test
  fun reportsEmptyAndPunctuationOnlyLinks() {
    val textNode = composeLinkedText(bounds(0, 0, 400, 60), "See ... or >", listOf("", "   ", "...", "Learn more >"))

    val descriptions = LinkPurposeUnclearCheck.check(context(textNode)).map { it.description }

    assertThat(descriptions).hasSize(4)
    assertThat(descriptions[0]).contains("""The link text "" may not independently convey""")
    assertThat(descriptions[1]).contains("""The link text "   " may not independently convey""")
    assertThat(descriptions[2]).contains("""The link text "..." may not independently convey""")
    assertThat(descriptions[3]).contains("""The link text "Learn more >" may not independently convey""")
  }

  /** Verifies that HTML special characters in link text are escaped once via `learnMore` (not double-escaped). */
  @Test
  fun escapesHtmlCharactersOnce() {
    val textNode = composeLinkedText(bounds(0, 0, 400, 60), "<click & here>", listOf("<click & here>"))

    val description = LinkPurposeUnclearCheck.check(context(textNode)).single().description!!

    assertThat(description).contains("&lt;click &amp; here>")
    assertThat(description).doesNotContain("&amp;lt;")
    assertThat(description).doesNotContain("&amp;amp;")
  }

  /** Verifies that non-English locales skip the check while English regional locales still run it. */
  @Test
  fun skipsNonEnglishLocales() {
    val textNode = composeLinkedText(bounds(0, 0, 400, 60), "Click here", listOf("Click here"))

    assertThat(LinkPurposeUnclearCheck.check(context(textNode, locale = Locale.FRENCH))).isEmpty()
    assertThat(LinkPurposeUnclearCheck.check(context(textNode, locale = Locale.forLanguageTag("es-MX")))).isEmpty()
    assertThat(LinkPurposeUnclearCheck.check(context(textNode, locale = Locale.UK))).hasSize(1)
  }

  /** Verifies that multiple unclear links on one node and overlapping nodes at identical bounds are all reported without deduplication. */
  @Test
  fun reportsEveryLinkWithoutDedup() {
    val sameBounds = bounds(0, 100, 500, 160)
    val first = composeLinkedText(sameBounds, "Tap here or link", listOf("here", "link"), lineNumber = 10)
    val second = composeLinkedText(sameBounds, "Click more", listOf("more"), lineNumber = 20)
    val col = node("Column", bounds(0, 0, 500, 200), children = listOf(first, second))

    val issues = LinkPurposeUnclearCheck.check(context(col))

    assertThat(issues).hasSize(3)
    assertThat(issues[0].description).contains("\"here\"")
    assertThat(issues[1].description).contains("\"link\"")
    assertThat(issues[2].description).contains("\"more\"")
  }

  /** Verifies that accessibility-hidden Compose nodes are skipped, including children of a hidden merging container. */
  @Test
  fun skipsHiddenComposeNodes() {
    val hiddenLeaf =
      composeLinkedText(bounds(0, 0, 400, 60), "Click here", listOf("Click here"), semantics = mapOf("importantForAccessibility" to "no"))
    val hiddenMergedSubtree =
      node(
        "Box",
        bounds(0, 80, 400, 140),
        semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true"),
        children = listOf(composeLinkedText(bounds(0, 80, 400, 140), "Tap here", listOf("Tap here"))),
      )
    val col = node("Column", bounds(0, 0, 400, 200), children = listOf(hiddenLeaf, hiddenMergedSubtree))

    assertThat(LinkPurposeUnclearCheck.check(context(col))).isEmpty()
  }

  /**
   * Verifies that zero-alpha, off-screen, and scrolled-out Compose links are skipped, while links inside or straddling the scroll viewport
   * are reported.
   */
  @Test
  fun skipsInvisibleComposeLinks() {
    val transparent = composeLinkedText(bounds(0, 0, 400, 60), "Tap here", listOf("tap")).copy(modifiers = mapOf("alpha" to "0.0"))
    val offscreen = composeLinkedText(bounds(0, 3000, 400, 3060), "Learn more", listOf("learn"))
    val inViewport = composeLinkedText(bounds(0, 450, 400, 510), "Click here", listOf("here"))
    val straddling = composeLinkedText(bounds(0, 580, 400, 640), "Tap this", listOf("this"))
    val scrolledOut = composeLinkedText(bounds(0, 700, 400, 760), "Go link", listOf("link"))
    val list =
      node(
        "LazyColumn",
        bounds(0, 400, 400, 600),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(inViewport, straddling, scrolledOut),
      )
    val root = node("Column", bounds(0, 0, 400, 2340), children = listOf(transparent, offscreen, list))

    val issues = LinkPurposeUnclearCheck.check(context(root))

    assertThat(issues).hasSize(2)
    assertThat(issues[0].description).contains("\"here\"")
    assertThat(issues[1].description).contains("\"this\"")
  }

  /** Verifies XML `TextView` (and `Button`) `ClickableSpan` parity, including off-screen, zero-size, zero-alpha, and unimportant Views. */
  @Test
  fun reportsXmlTextViewLinks() {
    val textView = viewLinkedText(linkSpans = listOf("click here", "account settings", "here"))
    val buttonView =
      viewLinkedText(
        className = "com.google.android.material.button.MaterialButton",
        a11yClassName = "android.widget.Button",
        textBounds = bounds(0, 80, 400, 140),
        linkSpans = listOf("learn more"),
      )
    // ATF's LinkPurposeUnclearCheck checks TextViews regardless of importantForAccessibility, size, alpha, or viewport bounds.
    val offscreenUnimportant =
      viewLinkedText(
        textBounds = bounds(0, 3000, 400, 3060),
        linkSpans = listOf("link"),
        extraSemantics = mapOf("importantForAccessibility" to "no", "alpha" to "0.0"),
      )
    val zeroSizeView = viewLinkedText(textBounds = bounds(0, 0, 0, 0), linkSpans = listOf("tap"))
    val noHideDescendantsContainer =
      node(
        "android.widget.FrameLayout",
        bounds(0, 260, 400, 300),
        semantics = mapOf("accessibilityClassName" to "android.widget.FrameLayout", "importantForAccessibility" to "noHideDescendants"),
        children = listOf(viewLinkedText(textBounds = bounds(0, 260, 400, 300), linkSpans = listOf("more"))),
      )
    val nonTextView =
      node(
        "android.widget.ImageView",
        bounds(0, 160, 100, 260),
        semantics = mapOf("accessibilityClassName" to "android.widget.ImageView"),
        linkSpans = listOf("here"),
      )
    val root =
      node(
        "android.widget.LinearLayout",
        bounds(0, 0, 400, 300),
        children = listOf(textView, buttonView, offscreenUnimportant, zeroSizeView, noHideDescendantsContainer, nonTextView),
      )

    val issues = LinkPurposeUnclearCheck.check(context(root))

    assertThat(issues.map { it.viewClassName })
      .containsExactly("TextView", "TextView", "MaterialButton", "TextView", "TextView", "TextView")
      .inOrder()
    assertThat(issues[0].description).contains("\"click here\"")
    assertThat(issues[1].description).contains("\"here\"")
    assertThat(issues[2].description).contains("\"learn more\"")
    assertThat(issues[3].description).contains("\"link\"")
    assertThat(issues[4].description).contains("\"tap\"")
    assertThat(issues[5].description).contains("\"more\"")
  }

  /** Verifies that `INVISIBLE` and `GONE` XML Views and their subtrees are skipped, matching ATF's View hierarchy builder. */
  @Test
  fun skipsInvisibleAndGoneXmlViews() {
    val invisibleText = viewLinkedText(linkSpans = listOf("here"), extraSemantics = mapOf("visibility" to "INVISIBLE"))
    val goneText = viewLinkedText(linkSpans = listOf("link"), extraSemantics = mapOf("visibility" to "GONE"))
    val goneContainer =
      node(
        "android.widget.LinearLayout",
        bounds(0, 0, 400, 200),
        semantics = mapOf("visibility" to "GONE"),
        children = listOf(viewLinkedText(linkSpans = listOf("click here"))),
      )
    val root = node("android.widget.LinearLayout", bounds(0, 0, 400, 300), children = listOf(invisibleText, goneText, goneContainer))

    assertThat(LinkPurposeUnclearCheck.check(context(root))).isEmpty()
  }

  /** Verifies that mixed Compose and classic View roots are both checked in one pass. */
  @Test
  fun checksMultipleComposeAndViewRoots() {
    val composeRoot = composeLinkedText(bounds(0, 0, 400, 60), "Click here", listOf("here"))
    val viewRoot = viewLinkedText(textBounds = bounds(0, 100, 400, 160), linkSpans = listOf("link"))

    val issues = LinkPurposeUnclearCheck.check(context(composeRoot, viewRoot))

    assertThat(issues.map { it.viewClassName }).containsExactly("LayoutWithLinksAndInlineContent", "TextView").inOrder()
  }

  /**
   * Verifies that a Compose exporter echo (a child with no source location repeating its parent's bounds, semantics, and `linkSpans`) is
   * not reported twice, while a child differing in any one of those fields is still reported.
   */
  @Test
  fun skipsComposeExporterEcho() {
    val echo = node("Text", ECHO_BOUNDS, semantics = ECHO_SEMANTICS, linkSpans = listOf("here"))
    val notEchoes =
      listOf(
        echo.copy(sourceLocation = sourceLoc(USER_FILE, 31, USER_PACKAGE)),
        echo.copy(bounds = bounds(0, 0, 400, 50)),
        echo.copy(semantics = mapOf("text" to "Tap here", "role" to "Button")),
        echo.copy(linkSpans = listOf("Tap here")),
      )

    assertThat(LinkPurposeUnclearCheck.check(context(linkWrapper(echo))).map { it.viewClassName }).containsExactly("MyLink")
    for (child in notEchoes) {
      assertThat(LinkPurposeUnclearCheck.check(context(linkWrapper(child))).map { it.viewClassName })
        .containsExactly("MyLink", "Text")
        .inOrder()
    }
  }

  /** Verifies that Compose links nested under a classic `ComposeView` root are checked with Compose rules. */
  @Test
  fun checksComposeLinksUnderViewRoot() {
    val composeText = composeLinkedText(bounds(0, 0, 400, 60), "Click here", listOf("here"))
    val hiddenComposeText =
      composeLinkedText(bounds(0, 80, 400, 140), "Tap here", listOf("Tap here"), semantics = mapOf("importantForAccessibility" to "no"))
    val composeView =
      node("androidx.compose.ui.platform.ComposeView", bounds(0, 0, 400, 200), children = listOf(composeText, hiddenComposeText))
    val root = node("android.widget.FrameLayout", bounds(0, 0, 400, 300), children = listOf(composeView))

    val issues = LinkPurposeUnclearCheck.check(context(root))

    assertThat(issues.map { it.viewClassName }).containsExactly("LayoutWithLinksAndInlineContent")
  }

  /** Verifies that `AndroidView` Views under a Compose root keep View rules and tree pre-order with Compose siblings. */
  @Test
  fun checksViewLinksUnderComposeRootInPreOrder() {
    val offscreenUnimportantView =
      viewLinkedText(
        textBounds = bounds(0, 3000, 400, 3060),
        linkSpans = listOf("link"),
        extraSemantics = mapOf("importantForAccessibility" to "no"),
      )
    val nonTextView =
      node(
        "android.widget.ImageView",
        bounds(0, 0, 100, 100),
        semantics = mapOf("accessibilityClassName" to "android.widget.ImageView"),
        linkSpans = listOf("here"),
      )
    val androidView = node("AndroidView", bounds(0, 0, 400, 100), children = listOf(offscreenUnimportantView, nonTextView))
    val composeText = composeLinkedText(bounds(0, 100, 400, 160), "Click here", listOf("here"))
    val root = node("Column", bounds(0, 0, 400, 300), children = listOf(androidView, composeText))

    val issues = LinkPurposeUnclearCheck.check(context(root))

    assertThat(issues.map { it.viewClassName }).containsExactly("TextView", "LayoutWithLinksAndInlineContent").inOrder()
  }

  private companion object {
    const val USER_FILE = "LinksScreen.kt"
    const val USER_PACKAGE = "com.example.app"
    val ECHO_BOUNDS = bounds(0, 0, 400, 60)
    val ECHO_SEMANTICS = mapOf("text" to "Tap here")
  }
}
