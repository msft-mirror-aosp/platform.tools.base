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
import com.android.tools.uicheck.ProjectSourceFile
import com.android.tools.uicheck.checks.CheckContext
import com.android.tools.uicheck.checks.SourceLocations
import com.android.tools.uicheck.checks.UserCodeFilter
import com.android.tools.uicheck.checks.bounds
import com.android.tools.uicheck.checks.context
import com.android.tools.uicheck.checks.node
import com.android.tools.uicheck.checks.sourceLoc
import com.android.tools.visuallint.VisualLintErrorType
import com.android.tools.visuallint.colorblindmode.ColorBlindMode
import java.awt.image.BufferedImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorBlindContrastCheckTest {

  private val userCode = UserCodeFilter(listOf(ProjectSourceFile("Screen.kt", "com.example")))

  /** Builds a 200x200 [CheckContext] at 160dpi for [nodes] and [renderedImage]. */
  private fun contrastCtx(vararg nodes: ComponentTreeNode, renderedImage: BufferedImage? = null): CheckContext =
    context(
      *nodes,
      screenWidthPx = 200,
      screenHeightPx = 200,
      densityDpi = 160,
      renderedImage = renderedImage,
      sourceLocations = SourceLocations.resolve(nodes.toList(), userCode),
    )

  /** A `Text` node at [bounds] declared on [line] of `Screen.kt`. */
  private fun text(line: Int, left: Int, top: Int, right: Int, bottom: Int): ComponentTreeNode =
    node("Text", bounds(left, top, right, bottom), sourceLoc("Screen.kt", line, "com.example"), semantics = mapOf("text" to "Label $line"))

  /** A non-decorative `Icon` with its real exported `Box(role = Image)` child (declared in `Icon.kt`), used on [line] of `Screen.kt`. */
  private fun icon(line: Int, left: Int, top: Int, right: Int, bottom: Int): ComponentTreeNode =
    node(
      "Icon",
      bounds(left, top, right, bottom),
      sourceLoc("Screen.kt", line, "com.example"),
      children =
        listOf(
          node(
            "Box",
            bounds(left, top, right, bottom),
            sourceLoc("Icon.kt", 155, "androidx.compose.material3"),
            semantics = mapOf("role" to "Image", "contentDescription" to "Icon"),
          )
        ),
    )

  /** Returns the source lines of the `ATF_COLORBLIND` findings for [mode] on [ctx]. */
  private fun colorBlindLines(mode: ColorBlindMode, ctx: CheckContext): List<Int?> =
    ColorBlindContrastCheck(mode).check(ctx).map {
      assertEquals(VisualLintErrorType.ATF_COLORBLIND, it.errorType)
      it.sourceLocation?.lineNumber
    }

  /** Yellow (#FDE300) text on brown (#833901) passes base contrast (~6.3:1) but fails Tritanopes simulation. */
  private fun tritanImage(): BufferedImage = solidImage(200, 200, BROWN).fill(40, 44, 110, 56, YELLOW)

  /**
   * Verifies that text passing base WCAG 4.5:1 contrast but failing Tritanopes simulation is reported as `ATF_COLORBLIND` with Studio's
   * summary and description, while `ColorBlindMode.NONE` reports nothing.
   */
  @Test
  fun reportsColorBlindTextFailures() {
    val ctx = contrastCtx(text(14, 30, 40, 120, 60), renderedImage = tritanImage())

    assertTrue(TextContrastCheck.check(ctx).isEmpty())
    assertTrue(ColorBlindContrastCheck(ColorBlindMode.NONE).check(ctx).isEmpty())
    val issue = ColorBlindContrastCheck(ColorBlindMode.TRITANOPES).check(ctx).single()
    assertEquals(VisualLintErrorType.ATF_COLORBLIND, issue.errorType)
    assertEquals("Insufficient color contrast for color blind users", issue.message)
    assertEquals("Text", issue.viewClassName)
    assertEquals(14, issue.sourceLocation?.lineNumber)
    assertTrue(
      issue.description!!,
      issue.description!!.startsWith("Color contrast check fails for Tritanopes colorblind configuration.<br>"),
    )
  }

  /** Verifies that an `Icon` passing base 3.0:1 contrast but failing Protanopes simulation is reported on its `Box(role = Image)` node. */
  @Test
  fun reportsColorBlindIconFailures() {
    // Pure red (#FF0000) glyph on near-black (#101010) passes base 3.0:1 (~4.8:1) and collapses under Protanopes (<2.0:1).
    val ctx = contrastCtx(icon(20, 50, 50, 100, 100), renderedImage = solidImage(200, 200, 0xFF101010.toInt()).fill(60, 60, 90, 90, RED))

    assertTrue(ImageContrastCheck.check(ctx).isEmpty())
    val issue = ColorBlindContrastCheck(ColorBlindMode.PROTANOPES).check(ctx).single()
    assertEquals(VisualLintErrorType.ATF_COLORBLIND, issue.errorType)
    assertEquals("Box", issue.viewClassName)
    assertEquals(20, issue.sourceLocation?.lineNumber)
    assertTrue(issue.description!!, issue.description!!.contains("image's contrast ratio"))
  }

  /** Verifies that classic XML Views are checked like Compose nodes. */
  @Test
  fun checksClassicXmlViews() {
    val textView =
      node(
        "android.widget.TextView",
        bounds(30, 40, 120, 60),
        semantics = mapOf("accessibilityClassName" to "android.widget.TextView", "text" to "Alert"),
      )
    val issue = ColorBlindContrastCheck(ColorBlindMode.TRITANOPES).check(contrastCtx(textView, renderedImage = tritanImage())).single()
    assertEquals(VisualLintErrorType.ATF_COLORBLIND, issue.errorType)
    assertEquals("TextView", issue.viewClassName)
  }

  /** Verifies that `check` returns empty when `renderedImage` is null. */
  @Test
  fun returnsEmptyWhenRenderedImageIsNull() {
    assertTrue(ColorBlindContrastCheck(ColorBlindMode.DEUTERANOPES).check(contrastCtx(text(14, 30, 40, 120, 60))).isEmpty())
  }

  /**
   * Verifies that text and icons already failing base contrast are reported again in every color-blind mode, like Studio reports every ATF
   * contrast issue of a color-blind model, alongside failures caused only by the simulation.
   */
  @Test
  fun reportsBaseFailuresInEveryMode() {
    val image =
      solidImage(200, 200)
        .fill(40, 44, 110, 56, LIGHT_GRAY)
        .fill(130, 30, 180, 80, 0xFFEEEEEE.toInt())
        .fill(30, 100, 120, 120, BROWN)
        .fill(40, 104, 110, 116, YELLOW)
    val ctx = contrastCtx(text(10, 30, 40, 120, 60), icon(12, 120, 20, 190, 90), text(11, 30, 100, 120, 120), renderedImage = image)

    assertEquals(listOf(10), TextContrastCheck.check(ctx).map { it.sourceLocation?.lineNumber })
    assertEquals(1, ImageContrastCheck.check(ctx).size)
    assertEquals(listOf(10, 11, 12), colorBlindLines(ColorBlindMode.TRITANOPES, ctx))
    for (mode in ColorBlindMode.entries - ColorBlindMode.NONE) {
      assertTrue("$mode", colorBlindLines(mode, ctx).containsAll(listOf(10, 12)))
    }
  }

  /**
   * Verifies that anti-aliased `16..254` edge pixels on transparent `@Preview` backgrounds stay skipped after simulation, as they are on
   * the base image, instead of being blended onto white into a false border.
   */
  @Test
  fun skipsAntiAliasedEdgesOnTransparentCanvas() {
    // Dark monochrome shapes (40x40 opaque core, 50x50 AA border) inside 60x60 transparent boxes (>50% non-transparent pixels).
    val image =
      BufferedImage(200, 200, BufferedImage.TYPE_INT_ARGB)
        .fill(45, 45, 95, 95, 0xC0444444.toInt())
        .fill(50, 50, 90, 90, DARK_GRAY)
        .fill(45, 125, 95, 175, 0xC0444444.toInt())
        .fill(50, 130, 90, 170, DARK_GRAY)
    val ctx = contrastCtx(icon(20, 40, 40, 100, 100), text(14, 40, 120, 100, 180), renderedImage = image)

    assertTrue(ImageContrastCheck.check(ctx).isEmpty())
    assertTrue(TextContrastCheck.check(ctx).isEmpty())
    assertTrue(colorBlindLines(ColorBlindMode.PROTANOPES, ctx).isEmpty())
  }

  /** Verifies that `simulateColorBlindness` keeps every pixel's alpha, including transparent and translucent pixels. */
  @Test
  fun keepsAlphaWhenSimulating() {
    val alphas = listOf(0x00, 0x0F, 0x10, 0xC0, 0xFF)
    val image = BufferedImage(alphas.size, 1, BufferedImage.TYPE_INT_ARGB)
    alphas.forEachIndexed { x, alpha -> image.setRGB(x, 0, (alpha shl 24) or 0xB00020) }

    val simulated = ColorBlindContrastCheck.simulateColorBlindness(image, ColorBlindMode.TRITANOPES)!!

    assertEquals(alphas, alphas.indices.map { simulated.getRGB(it, 0) ushr 24 })
    assertNotEquals(image.getRGB(4, 0), simulated.getRGB(4, 0))
  }

  /**
   * Verifies that `simulateColorBlindness` returns a new `TYPE_INT_ARGB` image without modifying `TYPE_INT_ARGB`, `TYPE_INT_ARGB_PRE` or
   * sub-image (`getSubimage`) inputs, and returns null for `NONE` and `null`.
   */
  @Test
  fun preservesInputPixelsWhenSimulating() {
    assertNull(ColorBlindContrastCheck.simulateColorBlindness(solidImage(4, 4, RED), ColorBlindMode.NONE))
    assertNull(ColorBlindContrastCheck.simulateColorBlindness(null, ColorBlindMode.TRITANOPES))

    val argbPreParent = BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB_PRE).fill(2, 2, 6, 6, RED)
    val inputs =
      listOf(
        solidImage(4, 4, RED),
        BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB_PRE).fill(0, 0, 4, 4, RED),
        argbPreParent.getSubimage(2, 2, 4, 4),
      )
    for (input in inputs) {
      val simulated = ColorBlindContrastCheck.simulateColorBlindness(input, ColorBlindMode.DEUTERANOPES)!!
      assertNotSame(input, simulated)
      assertEquals(BufferedImage.TYPE_INT_ARGB, simulated.type)
      assertEquals(4, simulated.width)
      assertEquals(4, simulated.height)
      assertEquals(RED, input.getRGB(0, 0))
      assertNotEquals(RED, simulated.getRGB(0, 0))
    }
    assertEquals(RED, argbPreParent.getRGB(2, 2))

    // Reusing one opaque scratch buffer across modes matches the single-image overload and leaves sourcePixels intact.
    val sourcePixels = IntArray(16) { RED }
    val scratch = BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB_PRE)
    assertNull(ColorBlindContrastCheck.simulateColorBlindness(sourcePixels, 4, 4, ColorBlindMode.NONE, scratch))
    for (mode in listOf(ColorBlindMode.PROTANOPES, ColorBlindMode.TRITANOPES)) {
      val reused = ColorBlindContrastCheck.simulateColorBlindness(sourcePixels, 4, 4, mode, scratch)!!
      val single = ColorBlindContrastCheck.simulateColorBlindness(solidImage(4, 4, RED), mode)!!
      assertEquals(single.getRGB(0, 0), reused.getRGB(0, 0))
    }
    assertEquals(RED, sourcePixels[0])
  }

  /**
   * Verifies that a semi-transparent neutral scrim (`55%` black `0x8C000000`) with no transparent pixels is blended onto white once, as on
   * the base image, not twice.
   */
  @Test
  fun doesNotDoubleBlendNeutralScrimOverWhite() {
    val image = BufferedImage(200, 200, BufferedImage.TYPE_INT_ARGB).fill(30, 40, 120, 60, 0x8C000000.toInt()).fill(40, 44, 110, 56, WHITE)
    val ctx = contrastCtx(text(14, 30, 40, 120, 60), renderedImage = image)

    assertTrue(TextContrastCheck.check(ctx).isEmpty())
    assertTrue(colorBlindLines(ColorBlindMode.TRITANOPES, ctx).isEmpty())
    assertTrue(colorBlindLines(ColorBlindMode.PROTANOPES, ctx).isEmpty())
  }

  private companion object {
    const val BROWN = 0xFF833901.toInt()
    const val YELLOW = 0xFFFDE300.toInt()
    const val RED = 0xFFFF0000.toInt()
    const val DARK_GRAY = 0xFF444444.toInt()
  }
}
