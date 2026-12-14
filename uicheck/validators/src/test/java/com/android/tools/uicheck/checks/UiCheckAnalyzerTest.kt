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

import com.android.tools.uicheck.PreviewComponentTree
import com.android.tools.uicheck.ProjectSourceFile
import com.android.tools.uicheck.UiCheckErrorType
import com.android.tools.uicheck.checks.atf.fill
import com.android.tools.uicheck.checks.atf.solidImage
import com.android.tools.uicheck.colorblindmode.ColorBlindMode
import com.android.tools.uicheck.snapshot.UiCheckSnapshot.Companion.DEFAULT_DENSITY_DPI
import com.android.tools.uicheck.snapshot.UiCheckSnapshot.Companion.DEFAULT_FONT_SCALE
import com.android.tools.uicheck.snapshot.UiCheckSourceLocation
import java.awt.image.BufferedImage
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiCheckAnalyzerTest {
  private val userCode = UserCodeFilter(listOf(ProjectSourceFile(DASHBOARD_FILE, PACKAGE)))

  /** A 1280x800dp tablet (1920x1200px at 240dpi) with one problem for each check. */
  private val dashboard =
    tree(
      methodFqn = DASHBOARD_PREVIEW,
      width = 1920,
      height = 1200,
      densityDpi = 240,
      components =
        listOf(
          node(
            "Column",
            bounds(0, 0, 1920, 1200),
            sourceLoc(DASHBOARD_FILE, 20, PACKAGE),
            children =
              listOf(
                // Text extending past the 1920px parent edge.
                node("Text", bounds(1700, 400, 2100, 440), sourceLoc(DASHBOARD_FILE, 48, PACKAGE), semantics = mapOf("text" to "Clipped")),
                // 400dp wide button (> 320dp).
                node("Button", bounds(0, 4, 600, 80), sourceLoc(DASHBOARD_FILE, 25, PACKAGE), semantics = mapOf("text" to "Continue")),
                // 600dp wide text field (> 488dp).
                node("OutlinedTextField", bounds(20, 100, 920, 184), sourceLoc(DASHBOARD_FILE, 30, PACKAGE)),
                // 145 characters on one line.
                node(
                  "Text",
                  bounds(20, 200, 1800, 230),
                  sourceLoc(DASHBOARD_FILE, 35, PACKAGE),
                  semantics = mapOf("text" to "A".repeat(145)),
                ),
                // Text covered by a later sibling card.
                node(
                  "Box",
                  bounds(20, 300, 420, 380),
                  children =
                    listOf(
                      node("Text", bounds(20, 300, 220, 340), sourceLoc(DASHBOARD_FILE, 42, PACKAGE), semantics = mapOf("text" to "Label")),
                      node("Card", bounds(20, 300, 220, 340)),
                    ),
                ),
                // 24x24dp clickable icon (< 48x48dp touch target).
                node(
                  "IconButton",
                  bounds(20, 500, 56, 536),
                  sourceLoc(DASHBOARD_FILE, 52, PACKAGE),
                  semantics = mapOf("actions" to "OnClick", "contentDescription" to "Close"),
                ),
                // A clickable container wrapping a button with identical bounds.
                node(
                  "Box",
                  bounds(20, 600, 320, 700),
                  sourceLoc(DASHBOARD_FILE, 53, PACKAGE),
                  semantics = mapOf("actions" to "OnClick"),
                  children =
                    listOf(
                      node(
                        "Button",
                        bounds(20, 600, 320, 700),
                        sourceLoc(DASHBOARD_FILE, 54, PACKAGE),
                        semantics = mapOf("text" to "A", "actions" to "OnClick"),
                      )
                    ),
                ),
                node("NavigationBar", bounds(0, 1000, 1920, 1120), sourceLoc(DASHBOARD_FILE, 55, PACKAGE)),
                node("BottomAppBar", bounds(0, 1120, 1920, 1200), sourceLoc(DASHBOARD_FILE, 60, PACKAGE)),
              ),
          )
        ),
    )

  /** Verifies that each check reports its problem, pointing at the user's call site. */
  @Test
  fun runsAllChecks() {
    val snapshot =
      UiCheckAnalyzer.analyze(
          DASHBOARD_PREVIEW,
          "Medium Tablet (fontScale=1.0)",
          dashboard.copy(showSystemUi = true),
          renderedImage = BufferedImage(1920, 1200, BufferedImage.TYPE_INT_ARGB),
          userCode = userCode,
        )
        .snapshot
    val errorTypes = snapshot.issues.map { it.errorType }

    assertTrue("$errorTypes", UiCheckErrorType.BUTTON_SIZE in errorTypes)
    assertTrue("$errorTypes", UiCheckErrorType.TEXT_FIELD_SIZE in errorTypes)
    assertTrue("$errorTypes", UiCheckErrorType.BOTTOM_NAV in errorTypes)
    assertTrue("$errorTypes", UiCheckErrorType.BOTTOM_APP_BAR in errorTypes)
    assertTrue("$errorTypes", UiCheckErrorType.LONG_TEXT in errorTypes)
    assertTrue("$errorTypes", UiCheckErrorType.OVERLAP in errorTypes)
    assertTrue(snapshot.issues.any { it.errorType == UiCheckErrorType.ATF && it.message == "Duplicated clickable Views" })
    assertTrue("$errorTypes", UiCheckErrorType.SYSTEM_UI in errorTypes)
    assertTrue(snapshot.issues.any { it.errorType == UiCheckErrorType.ATF && it.message == "Touch target size too small" })
    assertTrue(snapshot.issues.any { it.errorType == UiCheckErrorType.BOUNDS && it.message == "Text is partially hidden in layout" })
    assertEquals(
      UiCheckSourceLocation(DASHBOARD_FILE, 25, "Button"),
      snapshot.issues.first { it.errorType == UiCheckErrorType.BUTTON_SIZE }.sourceLocation,
    )
  }

  /**
   * Verifies that `SystemUiCheck` is skipped when `componentTree.showSystemUi` is false, when `renderedImage` is null, or when
   * `renderedImage` is downscaled below `componentTree`'s unscaled dimensions (e.g., `RenderTask` `MAX_IMAGE_SIZE` auto-scale).
   */
  @Test
  fun skipsSystemUiCheckWithoutSystemUi() {
    val image = BufferedImage(1920, 1200, BufferedImage.TYPE_INT_ARGB)
    val withoutFlag = UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Tablet (fontScale=1.0)", dashboard, image, userCode).snapshot
    assertFalse(withoutFlag.issues.any { it.errorType == UiCheckErrorType.SYSTEM_UI })

    // Real exported DecorView-inset phone shape: tree height is 2066px while screen-space root spans 210..2276px on a 2339px screen.
    val insetPhone =
      tree(
          methodFqn = DASHBOARD_PREVIEW,
          width = 1079,
          height = 2066,
          densityDpi = 420,
          components =
            listOf(
              node(
                "VisualLintIssuesTheme",
                bounds(0, 210, 1079, 2276),
                children = listOf(node("Button", bounds(24, 2020, 400, 2125), semantics = mapOf("text" to "Action"))),
              )
            ),
        )
        .copy(showSystemUi = true)
    val withoutImage =
      UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Phone", insetPhone, renderedImage = null, userCode = userCode).snapshot
    assertFalse("${withoutImage.issues}", withoutImage.issues.any { it.errorType == UiCheckErrorType.SYSTEM_UI })
    assertFalse("${withoutImage.issues}", withoutImage.issues.any { it.errorType == UiCheckErrorType.BOUNDS })

    val downscaledWidth =
      UiCheckAnalyzer.analyze(
          DASHBOARD_PREVIEW,
          "Medium Tablet",
          dashboard.copy(showSystemUi = true),
          renderedImage = BufferedImage(1919, 1200, BufferedImage.TYPE_INT_ARGB),
          userCode = userCode,
        )
        .snapshot
    assertFalse("${downscaledWidth.issues}", downscaledWidth.issues.any { it.errorType == UiCheckErrorType.SYSTEM_UI })
    assertEquals(1920, downscaledWidth.screenWidthPx)

    val downscaledHeight =
      UiCheckAnalyzer.analyze(
          DASHBOARD_PREVIEW,
          "Medium Tablet",
          dashboard.copy(showSystemUi = true),
          renderedImage = BufferedImage(1920, 1199, BufferedImage.TYPE_INT_ARGB),
          userCode = userCode,
        )
        .snapshot
    assertFalse("${downscaledHeight.issues}", downscaledHeight.issues.any { it.errorType == UiCheckErrorType.SYSTEM_UI })
    assertEquals(1200, downscaledHeight.screenHeightPx)
  }

  /**
   * Verifies that a phone/tablet preview with a `[Wear Preview]` display name still runs the adaptive checks when `isWearDevice` is false.
   */
  @Test
  fun ignoresWearInDisplayName() {
    val snapshot =
      UiCheckAnalyzer.analyze(
          DASHBOARD_PREVIEW,
          "Medium Tablet [Wear Preview]",
          dashboard.copy(deviceId = "Custom"),
          renderedImage = null,
          userCode = userCode,
        )
        .snapshot

    assertTrue(snapshot.issues.any { it.errorType == UiCheckErrorType.BUTTON_SIZE })
  }

  /** Verifies that a finding on a library component points at the closest enclosing user call site. */
  @Test
  fun pointsLibraryComponentsAtEnclosingUserCallSite() {
    val libraryButton =
      tree(
        methodFqn = DASHBOARD_PREVIEW,
        width = 1920,
        height = 1200,
        densityDpi = 240,
        components =
          listOf(
            node(
              "Row",
              bounds(0, 0, 1920, 200),
              sourceLoc(DASHBOARD_FILE, 40, PACKAGE),
              children =
                listOf(
                  // A Material 3 button whose own call site is inside the library.
                  node("Button", bounds(0, 4, 600, 80), sourceLoc("Button.kt", 120, MATERIAL3_PACKAGE), semantics = mapOf("text" to "Go"))
                ),
            )
          ),
      )

    val snapshot =
      UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Tablet", libraryButton, renderedImage = null, userCode = userCode).snapshot

    assertEquals(UiCheckSourceLocation(DASHBOARD_FILE, 40, "Row"), snapshot.issues.single().sourceLocation)
  }

  /** Verifies that controls and bars sized for a compact phone report no findings. */
  @Test
  fun reportsNothingOnCompactPhone() {
    val phone =
      tree(
        methodFqn = DASHBOARD_PREVIEW,
        width = 1080,
        height = 2340,
        densityDpi = 420,
        components =
          listOf(
            node(
              "Column",
              bounds(0, 0, 1080, 2340),
              sourceLoc(DASHBOARD_FILE, 20, PACKAGE),
              children =
                listOf(
                  node("Button", bounds(0, 4, 600, 130), sourceLoc(DASHBOARD_FILE, 25, PACKAGE), semantics = mapOf("text" to "Continue")),
                  node("OutlinedTextField", bounds(20, 200, 1060, 350), sourceLoc(DASHBOARD_FILE, 30, PACKAGE)),
                  node("NavigationBar", bounds(0, 2000, 1080, 2200), sourceLoc(DASHBOARD_FILE, 55, PACKAGE)),
                  node("BottomAppBar", bounds(0, 2200, 1080, 2340), sourceLoc(DASHBOARD_FILE, 60, PACKAGE)),
                ),
            )
          ),
      )

    val snapshot =
      UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Phone (fontScale=1.0)", phone, renderedImage = null, userCode = userCode).snapshot

    assertTrue("${snapshot.issues}", snapshot.issues.isEmpty())
  }

  /**
   * Verifies that the screen size grows to the rendered image, which includes the system bars that the component tree's own size leaves
   * out, but does not shrink when `RenderTask.MAX_IMAGE_SIZE` downscales the image.
   */
  @Test
  fun usesRenderedImageSizeForScreen() {
    // The tree reports the 1920x1032 content area of a 1920x1200 tablet with system UI; 1032px at 240dpi is only 688dp tall.
    val withSystemUi = dashboard.copy(height = 1032)
    val image = BufferedImage(1920, 1200, BufferedImage.TYPE_INT_ARGB)

    val snapshot =
      UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Tablet", withSystemUi, renderedImage = image, userCode = userCode).snapshot

    assertEquals(1920, snapshot.screenWidthPx)
    assertEquals(1200, snapshot.screenHeightPx)
    assertEquals(
      1032,
      UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Tablet", withSystemUi, renderedImage = null, userCode = userCode)
        .snapshot
        .screenHeightPx,
    )

    // A 0.5x downscaled 960x600 image keeps the 1920x1200 (1280x800dp) tablet above the 600dp adaptive cutoff.
    val downscaled = BufferedImage(960, 600, BufferedImage.TYPE_INT_ARGB)
    val downscaledSnapshot =
      UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Tablet", dashboard, renderedImage = downscaled, userCode = userCode).snapshot
    assertEquals(1920, downscaledSnapshot.screenWidthPx)
    assertEquals(1200, downscaledSnapshot.screenHeightPx)
    assertTrue(downscaledSnapshot.issues.any { it.errorType == UiCheckErrorType.BUTTON_SIZE })
  }

  /** Verifies that the snapshot carries the preview name, configuration, preview ID, and rendering metadata. */
  @Test
  fun fillsSnapshotFromComponentTree() {
    val snapshot =
      UiCheckAnalyzer.analyze(
          DASHBOARD_PREVIEW,
          "Medium Tablet (fontScale=2.0)",
          dashboard.copy(fontScale = 2.0f),
          renderedImage = null,
          userCode = userCode,
        )
        .snapshot

    assertEquals(DASHBOARD_PREVIEW, snapshot.name)
    assertEquals("Medium Tablet (fontScale=2.0)", snapshot.configurationDescription)
    assertEquals("${DASHBOARD_PREVIEW}_0", snapshot.previewId)
    assertEquals(1920, snapshot.screenWidthPx)
    assertEquals(1200, snapshot.screenHeightPx)
    assertEquals(240, snapshot.densityDpi)
    assertEquals(2.0f, snapshot.fontScale)
  }

  /** Verifies that a missing, non-positive, or non-finite density and font scale fall back to the defaults. */
  @Test
  fun fallsBackToDefaultDensityAndFontScale() {
    val trees =
      listOf(
        dashboard.copy(densityDpi = null, fontScale = null),
        dashboard.copy(densityDpi = -1, fontScale = 0f),
        dashboard.copy(densityDpi = 0, fontScale = Float.NaN),
        dashboard.copy(densityDpi = null, fontScale = Float.POSITIVE_INFINITY),
      )

    for (tree in trees) {
      val snapshot = UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Tablet", tree, renderedImage = null, userCode = userCode).snapshot

      assertEquals("${tree.densityDpi}", DEFAULT_DENSITY_DPI, snapshot.densityDpi)
      assertEquals("${tree.fontScale}", DEFAULT_FONT_SCALE, snapshot.fontScale)
    }
  }

  /** Verifies that Wear OS devices suppress phone/tablet adaptive checks even when a button exceeds 320dp, but still run basic checks. */
  @Test
  fun skipsPhoneAndTabletAdaptiveChecksOnWear() {
    val wideButtonComponents =
      listOf(
        node(
          "Box",
          bounds(0, 0, 400, 400),
          children =
            listOf(
              node(
                "Button",
                bounds(0, 4, 400, 34),
                semantics = mapOf("text" to "A 400dp wide button"),
              ),
              // A clickable item wrapping another with the same bounds, for the basic checks that also run on Wear OS.
              node(
                "Box",
                bounds(100, 200, 300, 260),
                semantics = mapOf("actions" to "OnClick"),
                children = listOf(node("Button", bounds(100, 200, 300, 260), semantics = mapOf("text" to "OK", "actions" to "OnClick"))),
              ),
              // 20x20dp clickable in the middle of the screen (< 48x48dp touch target).
              node("Box", bounds(190, 140, 210, 160), semantics = mapOf("actions" to "OnClick")),
            ),
        )
      )
    val nonWearTree =
      tree(
        methodFqn = "com.example.AppKt.PhonePreview",
        width = 400,
        height = 400,
        densityDpi = 160,
        deviceId = "phone",
        components = wideButtonComponents,
      )
    val wearTree =
      nonWearTree.copy(
        methodFqn = "com.example.WearAppKt.WatchPreview",
        deviceId = "wearos_small_round",
        isWearDevice = true,
        showSystemUi = true,
      )
    val customWearTree = nonWearTree.copy(methodFqn = "com.example.WearAppKt.WatchPreview", deviceId = "Custom", isWearDevice = true)

    val nonWearTypes =
      UiCheckAnalyzer.analyze("com.example.AppKt.PhonePreview", "Medium Phone", nonWearTree, renderedImage = null, userCode = userCode)
        .snapshot
        .issues
        .map { it.errorType }
    assertTrue("$nonWearTypes", UiCheckErrorType.BUTTON_SIZE in nonWearTypes)
    assertFalse("$nonWearTypes", UiCheckErrorType.WEAR_MARGIN in nonWearTypes)
    val wearImage = BufferedImage(400, 400, BufferedImage.TYPE_INT_ARGB)
    val wearIssues =
      UiCheckAnalyzer.analyze(
          "com.example.WearAppKt.WatchPreview",
          "Wear OS Small Round",
          wearTree,
          renderedImage = wearImage,
          userCode = userCode,
        )
        .snapshot
        .issues
    val wearTypes = wearIssues.map { it.errorType }
    assertFalse("$wearTypes", UiCheckErrorType.BUTTON_SIZE in wearTypes)
    assertFalse("$wearTypes", UiCheckErrorType.SYSTEM_UI in wearTypes)
    assertTrue("$wearTypes", UiCheckErrorType.WEAR_MARGIN in wearTypes)
    assertTrue("$wearTypes", UiCheckErrorType.ATF in wearTypes)
    assertTrue("$wearIssues", wearIssues.any { it.errorType == UiCheckErrorType.ATF && it.message == "Touch target size too small" })

    val customWearIssues =
      UiCheckAnalyzer.analyze(
          "com.example.WearAppKt.WatchPreview",
          "Font scale 124%",
          customWearTree,
          renderedImage = null,
          userCode = userCode,
        )
        .snapshot
        .issues
    val customWearTypes = customWearIssues.map { it.errorType }
    assertFalse("$customWearTypes", UiCheckErrorType.BUTTON_SIZE in customWearTypes)
    assertTrue("$customWearTypes", UiCheckErrorType.WEAR_MARGIN in customWearTypes)
    assertTrue("$customWearTypes", UiCheckErrorType.ATF in customWearTypes)
    assertTrue(
      "$customWearIssues",
      customWearIssues.any { it.errorType == UiCheckErrorType.ATF && it.message == "Touch target size too small" },
    )
  }

  /** Verifies that `isWearDevice` and `isScreenRound` select the 5.2% round vs 2.5% rectangular Wear OS margin thresholds. */
  @Test
  fun distinguishesRoundAndSquareWearMargins() {
    val watchTree =
      tree(
        methodFqn = "com.example.WearAppKt.WatchPreview",
        width = 227,
        height = 227,
        densityDpi = 160,
        deviceId = "Custom",
        components =
          listOf(
            node(
              "Box",
              bounds(0, 0, 227, 227),
              children =
                listOf(
                  // left=8 is >= 5.7px (2.5% square margin) and < 11.8px (5.2% round margin).
                  node("Button", bounds(8, 4, 219, 52), semantics = mapOf("text" to "Watch CTA"))
                ),
            )
          ),
      )

    val roundTypes =
      UiCheckAnalyzer.analyze(
          "com.example.WearAppKt.WatchPreview",
          "Font scale 124%",
          watchTree.copy(isWearDevice = true, isScreenRound = true),
          renderedImage = null,
          userCode = userCode,
        )
        .snapshot
        .issues
        .map { it.errorType }
    assertTrue("$roundTypes", UiCheckErrorType.WEAR_MARGIN in roundTypes)

    val squareTypes =
      UiCheckAnalyzer.analyze(
          "com.example.WearAppKt.WatchPreview",
          "Font scale 124%",
          watchTree.copy(isWearDevice = true, isScreenRound = false),
          renderedImage = null,
          userCode = userCode,
        )
        .snapshot
        .issues
        .map { it.errorType }
    assertFalse("$squareTypes", UiCheckErrorType.WEAR_MARGIN in squareTypes)
  }

  /** Verifies that checks for every device, such as `OverlapCheck`, also run on Wear OS while the adaptive checks are skipped. */
  @Test
  fun runsBasicChecksOnWear() {
    val errorTypes =
      UiCheckAnalyzer.analyze(
          DASHBOARD_PREVIEW,
          "Wear OS Large Round",
          dashboard.copy(isWearDevice = true),
          renderedImage = null,
          userCode = userCode,
        )
        .snapshot
        .issues
        .map { it.errorType }

    assertTrue("$errorTypes", UiCheckErrorType.BOUNDS in errorTypes)
    assertTrue("$errorTypes", UiCheckErrorType.OVERLAP in errorTypes)
    assertFalse("$errorTypes", UiCheckErrorType.BUTTON_SIZE in errorTypes)
  }

  /** Verifies that `EditableContentDescCheck` reports editable fields setting `contentDescription` via `UiCheckAnalyzer`. */
  @Test
  fun reportsEditableTextWithContentDescription() {
    val editableTree =
      tree(
        methodFqn = DASHBOARD_PREVIEW,
        width = 1080,
        height = 2340,
        densityDpi = 420,
        components =
          listOf(node("TextField", bounds(20, 300, 600, 440), semantics = mapOf("editable" to "true", "contentDescription" to "Email"))),
      )

    val snapshot =
      UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Phone", editableTree, renderedImage = null, userCode = userCode).snapshot
    val wearSnapshot =
      UiCheckAnalyzer.analyze(
          DASHBOARD_PREVIEW,
          "Wear OS",
          editableTree.copy(isWearDevice = true),
          renderedImage = null,
          userCode = userCode,
        )
        .snapshot

    assertTrue(snapshot.issues.any { it.errorType == UiCheckErrorType.ATF && it.message == "Editable text view with contentDescription" })
    assertTrue(
      wearSnapshot.issues.any { it.errorType == UiCheckErrorType.ATF && it.message == "Editable text view with contentDescription" }
    )
  }

  /** Verifies that `RedundantDescriptionCheck` reports redundant keywords on both phone and Wear OS via `UiCheckAnalyzer`. */
  @Test
  fun reportsRedundantDescription() {
    val redundantTree =
      tree(
        methodFqn = DASHBOARD_PREVIEW,
        width = 1080,
        height = 2340,
        densityDpi = 420,
        components =
          listOf(
            node(
              "Button",
              bounds(20, 500, 400, 660),
              semantics = mapOf("role" to "Button", "actions" to "OnClick", "contentDescription" to "Submit button"),
            )
          ),
      )

    val snapshot =
      UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Phone", redundantTree, renderedImage = null, userCode = userCode).snapshot
    val wearSnapshot =
      UiCheckAnalyzer.analyze(
          DASHBOARD_PREVIEW,
          "Wear OS",
          redundantTree.copy(isWearDevice = true),
          renderedImage = null,
          userCode = userCode,
        )
        .snapshot

    assertTrue(snapshot.issues.any { it.errorType == UiCheckErrorType.ATF && it.message == "Item labelled with type or state" })
    assertTrue(wearSnapshot.issues.any { it.errorType == UiCheckErrorType.ATF && it.message == "Item labelled with type or state" })
  }

  /** Verifies that `DuplicateSpeakableTextCheck` reports duplicate speakable labels via `UiCheckAnalyzer`. */
  @Test
  fun reportsDuplicateSpeakableText() {
    val saveButton = { top: Int ->
      node("Button", bounds(20, top, 320, top + 160), semantics = mapOf("role" to "Button", "actions" to "OnClick", "text" to "Save"))
    }
    val dupSpeakableTree =
      tree(
        methodFqn = DASHBOARD_PREVIEW,
        width = 1080,
        height = 2340,
        densityDpi = 420,
        components = listOf(node("Column", bounds(0, 0, 1080, 2340), children = listOf(saveButton(100), saveButton(300)))),
      )

    val snapshot =
      UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Phone", dupSpeakableTree, renderedImage = null, userCode = userCode).snapshot
    val wearSnapshot =
      UiCheckAnalyzer.analyze(
          DASHBOARD_PREVIEW,
          "Wear OS Small Round",
          dupSpeakableTree.copy(isWearDevice = true),
          renderedImage = null,
          userCode = userCode,
        )
        .snapshot

    assertTrue(snapshot.issues.any { it.errorType == UiCheckErrorType.ATF && it.message == "Duplicate speakable text present" })
    assertTrue(wearSnapshot.issues.any { it.errorType == UiCheckErrorType.ATF && it.message == "Duplicate speakable text present" })
  }

  /** Verifies that `SpeakableTextPresentCheck` reports unlabeled touch targets on both phone and Wear OS via `UiCheckAnalyzer`. */
  @Test
  fun reportsMissingSpeakableText() {
    val unlabeledTree =
      tree(
        methodFqn = DASHBOARD_PREVIEW,
        width = 1080,
        height = 2340,
        densityDpi = 420,
        components = listOf(node("IconButton", bounds(20, 100, 220, 300), semantics = mapOf("actions" to "OnClick"))),
      )

    val snapshot =
      UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Phone", unlabeledTree, renderedImage = null, userCode = userCode).snapshot
    val wearSnapshot =
      UiCheckAnalyzer.analyze(
          DASHBOARD_PREVIEW,
          "Wear OS",
          unlabeledTree.copy(isWearDevice = true),
          renderedImage = null,
          userCode = userCode,
        )
        .snapshot

    assertTrue(snapshot.issues.any { it.errorType == UiCheckErrorType.ATF && it.message == "No speakable text present" })
    assertTrue(wearSnapshot.issues.any { it.errorType == UiCheckErrorType.ATF && it.message == "No speakable text present" })
  }

  /** Verifies that `LinkPurposeUnclearCheck` runs on phone and Wear OS for English, blank, and null locales and skips non-English ones. */
  @Test
  fun reportsUnclearLinkPurpose() {
    val linkTree =
      tree(
        methodFqn = DASHBOARD_PREVIEW,
        width = 1080,
        height = 2340,
        densityDpi = 420,
        locale = "en-US",
        components =
          listOf(
            node(
              "Text",
              bounds(20, 100, 600, 160),
              sourceLoc(DASHBOARD_FILE, 70, PACKAGE),
              children =
                listOf(
                  node(
                    "LayoutWithLinksAndInlineContent",
                    bounds(20, 100, 600, 160),
                    semantics = mapOf("text" to "Visit link"),
                    linkSpans = listOf("link"),
                  )
                ),
            )
          ),
      )

    val phoneSnapshot =
      UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Phone", linkTree, renderedImage = null, userCode = userCode).snapshot
    val wearSnapshot =
      UiCheckAnalyzer.analyze(
          DASHBOARD_PREVIEW,
          "Wear OS",
          linkTree.copy(isWearDevice = true),
          renderedImage = null,
          userCode = userCode,
        )
        .snapshot
    val spanishSnapshot =
      UiCheckAnalyzer.analyze(
          DASHBOARD_PREVIEW,
          "Medium Phone",
          linkTree.copy(locale = "es"),
          renderedImage = null,
          userCode = userCode,
        )
        .snapshot
    assertTrue(phoneSnapshot.issues.any { it.errorType == UiCheckErrorType.ATF && it.message == "Unclear text in link" })
    assertTrue(wearSnapshot.issues.any { it.errorType == UiCheckErrorType.ATF && it.message == "Unclear text in link" })
    assertFalse(spanishSnapshot.issues.any { it.message == "Unclear text in link" })

    val previousLocale = Locale.getDefault()
    Locale.setDefault(Locale.FRENCH)
    try {
      val blankLocaleSnapshot =
        UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Phone", linkTree.copy(locale = "   "), renderedImage = null, userCode = userCode)
          .snapshot
      val nullLocaleSnapshot =
        UiCheckAnalyzer.analyze(DASHBOARD_PREVIEW, "Medium Phone", linkTree.copy(locale = null), renderedImage = null, userCode = userCode)
          .snapshot
      assertTrue(blankLocaleSnapshot.issues.any { it.message == "Unclear text in link" })
      assertTrue(nullLocaleSnapshot.issues.any { it.message == "Unclear text in link" })
    } finally {
      Locale.setDefault(previousLocale)
    }
  }

  /** A 200x200 preview with faint text and a low-contrast non-decorative icon. */
  private val contrastScreen =
    tree(
      methodFqn = "com.example.AppKt.ContrastPreview",
      width = 200,
      height = 200,
      densityDpi = 160,
      components =
        listOf(
          node(
            "Box",
            bounds(0, 0, 200, 200),
            sourceLoc("ContrastScreen.kt", 10, PACKAGE),
            children =
              listOf(
                node(
                  "Text",
                  bounds(30, 40, 120, 60),
                  sourceLoc("ContrastScreen.kt", 14, PACKAGE),
                  semantics = mapOf("text" to "Faint Label"),
                ),
                node(
                  "Icon",
                  bounds(130, 40, 170, 80),
                  sourceLoc("ContrastScreen.kt", 20, PACKAGE),
                  children =
                    listOf(node("Box", bounds(130, 40, 170, 80), semantics = mapOf("role" to "Image", "contentDescription" to "Status"))),
                ),
              ),
          )
        ),
    )

  private val contrastUserCode = UserCodeFilter(listOf(ProjectSourceFile("ContrastScreen.kt", PACKAGE)))

  /** Builds a white [size]x[size] image with light gray (`#CCCCCC`) text and icon glyphs, scaled from the 200x200 layout. */
  private fun contrastImage(size: Int): BufferedImage {
    val scale = size / 200.0
    return BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB).apply {
      for (y in 0 until size) for (x in 0 until size) setRGB(x, y, 0xFFFFFFFF.toInt())
      for (y in (44 * scale).toInt() until (56 * scale).toInt()) for (x in (40 * scale).toInt() until (110 * scale).toInt()) {
        setRGB(x, y, 0xFFCCCCCC.toInt())
      }
      for (y in (50 * scale).toInt() until (70 * scale).toInt()) for (x in (140 * scale).toInt() until (160 * scale).toInt()) {
        setRGB(x, y, 0xFFCCCCCC.toInt())
      }
    }
  }

  /** Runs `UiCheckAnalyzer.analyze` on [tree] with [image] for the requested [modes] and [configDescription]. */
  private fun analyzeColorBlind(
    image: BufferedImage?,
    modes: List<ColorBlindMode>,
    configDescription: String = "Medium Phone",
    tree: PreviewComponentTree = contrastScreen,
  ): UiCheckAnalysisResult =
    UiCheckAnalyzer.analyze("com.example.AppKt.ContrastPreview", configDescription, tree, image, contrastUserCode, modes)

  /** Verifies that text and image contrast checks run on full-scale, downscaled, and Wear OS renders. */
  @Test
  fun runsContrastChecks() {
    val expected = mapOf("Insufficient text color contrast ratio" to 14, "Insufficient image color contrast ratio" to 20)
    for ((size, isWear) in listOf(200 to false, 100 to false, 200 to true)) {
      val snapshot =
        UiCheckAnalyzer.analyze(
            "com.example.AppKt.ContrastPreview",
            if (isWear) "Wear OS" else "Medium Phone",
            contrastScreen.copy(isWearDevice = isWear),
            renderedImage = contrastImage(size),
            userCode = contrastUserCode,
          )
          .snapshot

      assertEquals(200, snapshot.screenWidthPx)
      val lineByMessage =
        snapshot.issues.filter { it.errorType == UiCheckErrorType.ATF }.associate { it.message to it.sourceLocation?.lineNumber }
      assertEquals("size=$size isWear=$isWear", expected, lineByMessage)
    }
  }

  /**
   * Verifies that `showSystemUi = true` runs pixel contrast checks at full scale (even for nodes below `componentTree.height` inside the
   * bar-padded root), and skips pixel contrast checks when `RenderTask.MAX_IMAGE_SIZE` downscales `renderedImage`.
   */
  @Test
  fun skipsContrastOnDownscaledSystemUi() {
    val systemUiTree =
      tree(
          methodFqn = "com.example.AppKt.ContrastPreview",
          width = 200,
          height = 160,
          densityDpi = 160,
          components =
            listOf(
              node(
                "VisualLintIssuesTheme",
                bounds(0, 30, 200, 190),
                sourceLoc("ContrastScreen.kt", 10, PACKAGE),
                children =
                  listOf(
                    node(
                      "Text",
                      bounds(30, 40, 120, 60),
                      sourceLoc("ContrastScreen.kt", 14, PACKAGE),
                      semantics = mapOf("text" to "Faint Top"),
                    ),
                    node(
                      "Text",
                      bounds(30, 162, 120, 188),
                      sourceLoc("ContrastScreen.kt", 18, PACKAGE),
                      semantics = mapOf("text" to "Faint Bottom"),
                    ),
                    node(
                      "Icon",
                      bounds(130, 162, 170, 188),
                      sourceLoc("ContrastScreen.kt", 20, PACKAGE),
                      children =
                        listOf(
                          node("Box", bounds(130, 162, 170, 188), semantics = mapOf("role" to "Image", "contentDescription" to "Status"))
                        ),
                    ),
                  ),
              )
            ),
        )
        .copy(showSystemUi = true)

    val fullImage =
      BufferedImage(200, 200, BufferedImage.TYPE_INT_ARGB).apply {
        for (y in 0 until 200) for (x in 0 until 200) setRGB(x, y, 0xFFFFFFFF.toInt())
        for (y in 44 until 56) for (x in 40 until 110) setRGB(x, y, 0xFFCCCCCC.toInt())
        for (y in 168 until 182) for (x in 40 until 110) setRGB(x, y, 0xFFCCCCCC.toInt())
        for (y in 168 until 182) for (x in 140 until 160) setRGB(x, y, 0xFFCCCCCC.toInt())
      }
    val fullSnapshot =
      UiCheckAnalyzer.analyze(
          "com.example.AppKt.ContrastPreview",
          "Phone",
          systemUiTree,
          renderedImage = fullImage,
          userCode = contrastUserCode,
        )
        .snapshot
    assertEquals(200, fullSnapshot.screenHeightPx)
    assertEquals(
      listOf(
        "Insufficient text color contrast ratio" to 14,
        "Insufficient text color contrast ratio" to 18,
        "Insufficient image color contrast ratio" to 20,
      ),
      fullSnapshot.issues
        .filter { it.errorType == UiCheckErrorType.ATF }
        .map { it.message to it.sourceLocation?.lineNumber }
        .sortedBy { it.second },
    )

    val downscaledImage = contrastImage(100)
    val downscaledResult = analyzeColorBlind(downscaledImage, listOf(ColorBlindMode.TRITANOPES), "Phone", systemUiTree)
    assertEquals(160, downscaledResult.snapshot.screenHeightPx)
    assertTrue("${downscaledResult.snapshot.issues}", downscaledResult.snapshot.issues.none { it.message.contains("color contrast ratio") })
    assertTrue(downscaledResult.colorBlindSnapshots.isEmpty())
  }

  /**
   * Verifies that `analyze` evaluates requested `colorBlindModes`, skips passing modes, `NONE`, duplicates, and `renderedImage = null`,
   * formats `configurationDescription` like Studio's `UiCheckModeFilter`, suffixes `previewId` with the mode, and returns each failing
   * mode's simulated image.
   */
  @Test
  fun analyzesColorBlindModes() {
    val tritanopes = listOf(ColorBlindMode.TRITANOPES)
    assertTrue(analyzeColorBlind(contrastImage(200), emptyList()).colorBlindSnapshots.isEmpty())
    assertTrue(analyzeColorBlind(contrastImage(200), listOf(ColorBlindMode.NONE)).colorBlindSnapshots.isEmpty())
    assertTrue(analyzeColorBlind(null, tritanopes).colorBlindSnapshots.isEmpty())

    // Neutral light gray on white fails base text and image contrast, so it also fails in every color-blind mode.
    val neutralResult =
      analyzeColorBlind(
        contrastImage(200),
        listOf(ColorBlindMode.NONE, ColorBlindMode.PROTANOPES, ColorBlindMode.TRITANOPES, ColorBlindMode.TRITANOPES),
      )
    assertEquals(listOf(ColorBlindMode.PROTANOPES, ColorBlindMode.TRITANOPES), neutralResult.colorBlindSnapshots.map { it.mode })
    assertEquals(
      listOf("Protanopes - Medium Phone", "Tritanopes - Medium Phone"),
      neutralResult.colorBlindSnapshots.map { it.snapshot.configurationDescription },
    )
    assertEquals(
      listOf("com.example.AppKt.ContrastPreview_0_protanopes", "com.example.AppKt.ContrastPreview_0_tritanopes"),
      neutralResult.colorBlindSnapshots.map { it.snapshot.previewId },
    )
    assertTrue(neutralResult.colorBlindSnapshots[0].simulatedImage !== neutralResult.colorBlindSnapshots[1].simulatedImage)
    val neutralTritan = neutralResult.colorBlindSnapshots[1]
    assertEquals(setOf(UiCheckErrorType.ATF_COLORBLIND), neutralTritan.snapshot.issues.map { it.errorType }.toSet())
    assertEquals(listOf(14, 20), neutralTritan.snapshot.issues.map { it.sourceLocation?.lineNumber })

    // Yellow (#FDE300) on brown (#833901) passes base and Protanopes contrast, failing only Tritanopes simulation.
    val tritanImage = solidImage(200, 200, 0xFF833901.toInt()).fill(40, 44, 110, 56, 0xFFFDE300.toInt())
    val tritanResult = analyzeColorBlind(tritanImage, listOf(ColorBlindMode.PROTANOPES, ColorBlindMode.TRITANOPES))
    assertTrue(tritanResult.snapshot.issues.isEmpty())
    val colorBlind = tritanResult.colorBlindSnapshots.single()
    assertEquals(ColorBlindMode.TRITANOPES, colorBlind.mode)
    assertEquals("com.example.AppKt.ContrastPreview_0_tritanopes", colorBlind.snapshot.previewId)
    assertEquals("com.example.AppKt.ContrastPreview", colorBlind.snapshot.name)
    assertEquals("Tritanopes - Medium Phone", colorBlind.snapshot.configurationDescription)
    assertEquals(160, colorBlind.snapshot.densityDpi)
    assertEquals(DEFAULT_FONT_SCALE, colorBlind.snapshot.fontScale, 0f)
    assertEquals(200, colorBlind.snapshot.screenWidthPx)
    assertEquals(200, colorBlind.snapshot.screenHeightPx)
    val issue = colorBlind.snapshot.issues.single()
    assertEquals(UiCheckErrorType.ATF_COLORBLIND, issue.errorType)
    assertEquals(14, issue.sourceLocation?.lineNumber)
    assertEquals(200, colorBlind.simulatedImage.width)

    // Blank base configDescription formats as just the mode display name without a leading separator.
    val blankDesc = analyzeColorBlind(tritanImage, tritanopes, configDescription = "").colorBlindSnapshots.single()
    assertEquals("Tritanopes", blankDesc.snapshot.configurationDescription)
  }

  private companion object {
    const val PACKAGE = "com.example"
    const val MATERIAL3_PACKAGE = "androidx.compose.material3"
    const val DASHBOARD_FILE = "Dashboard.kt"
    const val DASHBOARD_PREVIEW = "com.example.AppKt.DashboardPreview"
  }
}
