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
import com.android.tools.uicheck.checks.bounds
import com.android.tools.uicheck.checks.context
import com.android.tools.uicheck.checks.node
import com.android.tools.visuallint.VisualLintErrorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageContrastCheckTest {

  private val faintGray = 0xFFEEEEEE.toInt()
  private val iconBounds = bounds(50, 50, 100, 100)

  // Real exported Material3 Icon shape: outer Icon wrapper with inner leaf Box carrying role=Image.
  private val icon =
    node(
      "Icon",
      iconBounds,
      children = listOf(node("Box", iconBounds, semantics = mapOf("role" to "Image", "contentDescription" to "Favorite"))),
    )

  /** Runs [ImageContrastCheck] on [target] painted with a central 30x30 [argb] glyph on white. */
  private fun checkTarget(target: ComponentTreeNode, argb: Int = faintGray) =
    ImageContrastCheck.check(
      context(
        target,
        screenWidthPx = 200,
        screenHeightPx = 200,
        densityDpi = 160,
        renderedImage = solidImage(200, 200).fill(60, 60, 90, 90, argb),
      )
    )

  /** Builds a classic `ImageView` node as the component tree exports it, with [extraSemantics]. */
  private fun xmlImageView(extraSemantics: Map<String, String> = emptyMap()) =
    node("android.widget.ImageView", iconBounds, semantics = mapOf("accessibilityClassName" to "android.widget.ImageView") + extraSemantics)

  /** Verifies that a non-decorative Compose `Icon -> Box(role=Image)` with contrast below 3.0:1 is reported. */
  @Test
  fun reportsLowContrastIcon() {
    val issue = checkTarget(icon).single()

    assertEquals(VisualLintErrorType.ATF, issue.errorType)
    assertEquals("Insufficient image color contrast ratio", issue.message)
    assertTrue(issue.description!!, issue.description!!.contains("Consider using a contrast ratio greater than 3.00."))
  }

  /** Verifies that a high-contrast non-decorative `Icon` passes. */
  @Test
  fun acceptsHighContrastIcon() {
    assertTrue(checkTarget(icon, BLACK).isEmpty())
  }

  /** Verifies that `check` returns empty when `renderedImage` is null or screen dimensions are non-positive. */
  @Test
  fun needsRenderedImage() {
    assertTrue(ImageContrastCheck.check(context(icon, screenWidthPx = 200, screenHeightPx = 200, densityDpi = 160)).isEmpty())
    assertTrue(
      ImageContrastCheck.check(context(icon, screenWidthPx = 0, screenHeightPx = 200, densityDpi = 160, renderedImage = solidImage(10, 10)))
        .isEmpty()
    )
  }

  /** Verifies that classic Views are picked by `accessibilityClassName`, including Views marked not important for accessibility. */
  @Test
  fun checksClassicImageViews() {
    val fab =
      node(
        "com.google.android.material.floatingactionbutton.FloatingActionButton",
        iconBounds,
        semantics = mapOf("accessibilityClassName" to "android.widget.ImageButton", "clickable" to "true"),
      )
    val hiddenParent =
      node(
        "android.widget.FrameLayout",
        bounds(40, 40, 110, 110),
        semantics = mapOf("accessibilityClassName" to "android.widget.FrameLayout", "importantForAccessibility" to "noHideDescendants"),
        children = listOf(xmlImageView()),
      )
    val nonImageView = node("android.widget.View", iconBounds, semantics = mapOf("accessibilityClassName" to "android.view.View"))
    // ExtendedFloatingActionButton is a MaterialButton (TextView), so it is skipped even with an image accessibilityClassName.
    val extendedFab =
      node(
        "com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton",
        iconBounds,
        semantics = mapOf("accessibilityClassName" to "com.google.android.material.floatingactionbutton.FloatingActionButton"),
      )

    assertEquals(1, checkTarget(xmlImageView()).size)
    assertEquals(1, checkTarget(fab).size)
    assertTrue(checkTarget(extendedFab).isEmpty())
    assertEquals(1, checkTarget(xmlImageView(mapOf("importantForAccessibility" to "no"))).size)
    assertEquals(1, checkTarget(hiddenParent).size)
    assertTrue(checkTarget(nonImageView).isEmpty())
  }

  /** Verifies that invisible (`GONE`) or accessibility-hidden Compose icons and containers are skipped. */
  @Test
  fun skipsHiddenComposeIcons() {
    val goneLeaf = node("Box", iconBounds, semantics = mapOf("role" to "Image", "contentDescription" to "Gone", "visibility" to "GONE"))
    val goneParent = node("Box", bounds(40, 40, 110, 110), semantics = mapOf("visibility" to "GONE"), children = listOf(icon))
    val hiddenLeaf =
      node("Box", iconBounds, semantics = mapOf("role" to "Image", "contentDescription" to "Favorite", "importantForAccessibility" to "no"))
    val hiddenMergingParent =
      node(
        "Box",
        bounds(40, 40, 110, 110),
        semantics = mapOf("importantForAccessibility" to "no", "mergingSemantics" to "true"),
        children = listOf(icon),
      )

    assertTrue(checkTarget(goneLeaf).isEmpty())
    assertTrue(checkTarget(goneParent).isEmpty())
    assertTrue(checkTarget(hiddenLeaf).isEmpty())
    assertTrue(checkTarget(hiddenMergingParent).isEmpty())
  }

  /** Verifies that decorative Compose icons (no `role=Image`), non-image roles, and non-leaf image containers are skipped. */
  @Test
  fun skipsDecorativeAndNonLeafNodes() {
    val skipped =
      listOf(
        node("Icon", iconBounds, semantics = null, modifiers = mapOf("size" to "24.dp")),
        node("Icon", iconBounds, semantics = null, modifiers = null),
        node("Box", iconBounds, semantics = mapOf("role" to "Button", "contentDescription" to "Action")),
        node(
          "Image",
          bounds(40, 40, 110, 110),
          semantics = mapOf("role" to "Image", "contentDescription" to "Banner"),
          children = listOf(node("Text", bounds(50, 50, 60, 60), semantics = mapOf("text" to "Banner"))),
        ),
        node(
          "Box",
          bounds(40, 40, 110, 110),
          semantics = mapOf("role" to "Image", "contentDescription" to "Banner"),
          children =
            listOf(
              node(
                "Row",
                bounds(45, 45, 105, 105),
                children = listOf(node("Text", bounds(50, 50, 60, 60), semantics = mapOf("text" to "Banner"))),
              )
            ),
        ),
      )
    for (candidate in skipped) {
      assertTrue("${candidate.name}", checkTarget(candidate).isEmpty())
    }
  }

  /**
   * Verifies `Role.Image` merging parity: merging containers and non-merging leaves with no semantic Compose or `View` children are
   * checked, while images with semantic/View descendants or leaf images merged into a parent control are skipped (resetting across `View`
   * boundaries).
   */
  @Test
  fun handlesMergingRoleImageAndMergedLeafImages() {
    val mergingImageContainer =
      node(
        "Box",
        iconBounds,
        semantics = mapOf("role" to "Image", "contentDescription" to "Avatar", "mergingSemantics" to "true"),
        children = listOf(node("Canvas", iconBounds)),
      )
    assertEquals(1, checkTarget(mergingImageContainer).size)

    val mergingWithSemanticChild =
      node(
        "Box",
        iconBounds,
        semantics = mapOf("role" to "Image", "contentDescription" to "Avatar", "mergingSemantics" to "true"),
        children = listOf(node("Text", bounds(60, 60, 90, 90), semantics = mapOf("text" to "A"))),
      )
    assertTrue(checkTarget(mergingWithSemanticChild).isEmpty())

    val mergingContainerWithNestedMerging =
      node(
        "Box",
        iconBounds,
        semantics = mapOf("role" to "Image", "contentDescription" to "Avatar", "mergingSemantics" to "true"),
        children = listOf(node("Button", bounds(55, 55, 75, 75), semantics = mapOf("mergingSemantics" to "true", "actions" to "OnClick"))),
      )
    assertTrue(checkTarget(mergingContainerWithNestedMerging).isEmpty())

    val nonMergingWithSpacer =
      node(
        "Image",
        iconBounds,
        semantics = mapOf("role" to "Image", "contentDescription" to "Logo"),
        children = listOf(node("Spacer", bounds(55, 55, 65, 65))),
      )
    assertEquals(1, checkTarget(nonMergingWithSpacer).size)

    val nonMergingWithGoneSemanticChild =
      node(
        "Image",
        iconBounds,
        semantics = mapOf("role" to "Image", "contentDescription" to "Logo"),
        children = listOf(node("Text", bounds(55, 55, 65, 65), semantics = mapOf("text" to "Hidden", "visibility" to "GONE"))),
      )
    assertTrue(checkTarget(nonMergingWithGoneSemanticChild).isEmpty())

    val iconInsideMergingButton =
      node(
        "IconButton",
        bounds(40, 40, 110, 110),
        semantics = mapOf("role" to "Button", "actions" to "OnClick", "mergingSemantics" to "true"),
        children = listOf(icon),
      )
    assertTrue(checkTarget(iconInsideMergingButton).isEmpty())

    val nestedMergingRoleImage =
      node(
        "Card",
        bounds(40, 40, 110, 110),
        semantics = mapOf("mergingSemantics" to "true"),
        children =
          listOf(
            node("Box", iconBounds, semantics = mapOf("role" to "Image", "contentDescription" to "Badge", "mergingSemantics" to "true"))
          ),
      )
    assertEquals("Box", checkTarget(nestedMergingRoleImage).single().viewClassName)

    val nonMergingWithViewChild =
      node(
        "Box",
        iconBounds,
        semantics = mapOf("role" to "Image", "contentDescription" to "Host"),
        children =
          listOf(
            node(
              "android.widget.TextView",
              bounds(55, 55, 75, 75),
              semantics = mapOf("accessibilityClassName" to "android.widget.TextView", "text" to "Label"),
            )
          ),
      )
    assertTrue(checkTarget(nonMergingWithViewChild).isEmpty())

    val viewBoundaryReset =
      node(
        "Card",
        bounds(40, 40, 110, 110),
        semantics = mapOf("mergingSemantics" to "true"),
        children =
          listOf(
            node(
              "android.widget.FrameLayout",
              bounds(40, 40, 110, 110),
              semantics = mapOf("accessibilityClassName" to "android.widget.FrameLayout"),
              children = listOf(icon),
            )
          ),
      )
    assertEquals("Box", checkTarget(viewBoundaryReset).single().viewClassName)
  }

  /**
   * Verifies that disabled Compose images and XML views are skipped, unmerged/nested enabled icons run, and same-bounds duplicates dedup.
   */
  @Test
  fun skipsDisabledAndDedupsSameBounds() {
    val disabledUnmergedIcon =
      node("Box", iconBounds, semantics = mapOf("role" to "Image", "contentDescription" to "Favorite", "disabled" to "true"))
    val disabledMergingImage =
      node(
        "Box",
        iconBounds,
        semantics = mapOf("role" to "Image", "contentDescription" to "Badge", "mergingSemantics" to "true", "disabled" to "true"),
      )
    val disabledNonMergingBox = node("Box", bounds(40, 40, 110, 110), semantics = mapOf("disabled" to "true"), children = listOf(icon))
    val disabledCardWithEnabledMergingImage =
      node(
        "Card",
        bounds(40, 40, 110, 110),
        semantics = mapOf("disabled" to "true", "mergingSemantics" to "true"),
        children =
          listOf(
            node("Box", iconBounds, semantics = mapOf("role" to "Image", "contentDescription" to "Badge", "mergingSemantics" to "true"))
          ),
      )
    val sameBoundsDuplicates =
      node(
        "Box",
        bounds(40, 40, 110, 110),
        children =
          listOf(
            node("Box", iconBounds, semantics = mapOf("role" to "Image", "contentDescription" to "A")),
            node("Box", iconBounds, semantics = mapOf("role" to "Image", "contentDescription" to "B")),
          ),
      )

    val disabledViewGroupWithEnabledImage =
      node(
        "android.widget.LinearLayout",
        bounds(40, 40, 110, 110),
        semantics = mapOf("accessibilityClassName" to "android.widget.LinearLayout", "enabled" to "false"),
        children = listOf(xmlImageView()),
      )

    val stackedImageViews =
      node(
        "android.widget.FrameLayout",
        bounds(40, 40, 110, 110),
        semantics = mapOf("accessibilityClassName" to "android.widget.FrameLayout"),
        children =
          listOf(
            xmlImageView(),
            node(
              "android.widget.QuickContactBadge",
              iconBounds,
              semantics = mapOf("accessibilityClassName" to "android.widget.QuickContactBadge"),
            ),
          ),
      )

    assertTrue(checkTarget(disabledUnmergedIcon).isEmpty())
    assertTrue(checkTarget(disabledMergingImage).isEmpty())
    assertEquals(1, checkTarget(disabledNonMergingBox).size)
    assertEquals(1, checkTarget(disabledCardWithEnabledMergingImage).size)
    assertTrue(checkTarget(xmlImageView(mapOf("enabled" to "false"))).isEmpty())
    assertEquals(1, checkTarget(disabledViewGroupWithEnabledImage).size)
    assertEquals(1, checkTarget(sameBoundsDuplicates).size)
    assertEquals(listOf("ImageView", "QuickContactBadge"), checkTarget(stackedImageViews).map { it.viewClassName })
  }

  /** Verifies ATF's `0.01` tolerance: `#969595` (`2.99:1`) passes while `#969696` (`2.96:1`) is flagged. */
  @Test
  fun appliesContrastTolerance() {
    assertTrue(checkTarget(icon, 0xFF969595.toInt()).isEmpty())
    assertEquals(1, checkTarget(icon, 0xFF969696.toInt()).size)
  }

  /** Verifies that an icon straddling a scrollable viewport clips sampled pixels to the viewport rather than sampling outside it. */
  @Test
  fun clipsSampledBoundsToViewport() {
    val straddlingIcon =
      node(
        "LazyColumn",
        bounds(0, 0, 200, 100),
        semantics = mapOf("scrollAxis" to "vertical"),
        children = listOf(node("Box", bounds(50, 75, 100, 125), semantics = mapOf("role" to "Image", "contentDescription" to "Status"))),
      )
    // Low-contrast gray inside viewport (y=80..95), high-contrast black footer below viewport (y=100..125).
    val image = solidImage(200, 200).fill(60, 80, 90, 95, faintGray).fill(0, 100, 200, 200, BLACK)
    val issues =
      ImageContrastCheck.check(context(straddlingIcon, screenWidthPx = 200, screenHeightPx = 200, densityDpi = 160, renderedImage = image))

    assertEquals(1, issues.size)
  }
}
