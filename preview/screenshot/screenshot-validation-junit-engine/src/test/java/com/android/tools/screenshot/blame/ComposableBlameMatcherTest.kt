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

package com.android.tools.screenshot.blame

import com.android.tools.render.common.ComponentBounds
import com.android.tools.render.common.ComponentSourceLocation
import com.android.tools.render.common.ComponentTreeNode
import com.android.tools.render.common.PreviewComponentTree
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ComposableBlameMatcherTest {

  @get:Rule val tempDir = TemporaryFolder()

  private val appPackage = "com.example.app"
  private val appHash = ClasspathPackageIndex.packageNameHash(appPackage)
  private val siblingPackage = "com.example.designsystem"
  private val siblingHash = ClasspathPackageIndex.packageNameHash(siblingPackage)
  private val materialHash = ClasspathPackageIndex.packageNameHash("androidx.compose.material3")

  private fun resolver(): UserSourceLocationResolver =
    UserSourceLocationResolver(
      packageIndex = ClasspathPackageIndex(projectPackageHashes = setOf(appHash), nonFrameworkPackageHashes = setOf(siblingHash)),
      previewMethodFqn = "$appPackage.PreviewsKt.MyPreview",
    )

  @Test
  fun match_specificInnerComposableBeatsOuterScaffoldAndDeepMaterialWrapperOnLargerSibling() {
    // Deep framework child inside large Card must NOT outrank tighter UnreadBadge.
    val deepCardRipple =
      ComponentTreeNode(
        name = "RippleBox",
        bounds = ComponentBounds(0, 0, 400, 200),
        sourceLocation = ComponentSourceLocation("Ripple.kt", 10, materialHash),
      )
    val cardWrapper =
      ComponentTreeNode(
        name = "Surface",
        bounds = ComponentBounds(0, 0, 400, 200),
        sourceLocation = ComponentSourceLocation("Surface.kt", 20, materialHash),
        children = listOf(deepCardRipple),
      )
    val badgeText =
      ComponentTreeNode(
        name = "BasicText",
        bounds = ComponentBounds(350, 10, 380, 40),
        sourceLocation = ComponentSourceLocation("BasicText.kt", 142, materialHash),
      )
    val unreadBadge =
      ComponentTreeNode(
        name = "UnreadBadge",
        bounds = ComponentBounds(350, 10, 380, 40),
        sourceLocation = ComponentSourceLocation("FeedCard.kt", 84, appHash),
        children = listOf(badgeText),
      )
    val feedCard =
      ComponentTreeNode(
        name = "FeedCard",
        bounds = ComponentBounds(0, 0, 400, 200),
        sourceLocation = ComponentSourceLocation("FeedCard.kt", 20, appHash),
        children = listOf(cardWrapper, unreadBadge),
      )
    val scaffold =
      ComponentTreeNode(
        name = "HomeScreen",
        bounds = ComponentBounds(0, 0, 400, 800),
        sourceLocation = ComponentSourceLocation("HomeScreen.kt", 12, appHash),
        children = listOf(feedCard),
      )

    val mask = BooleanArray(400 * 800)
    fillRect(mask, 400, 355, 15, 375, 35) // 400 px inside UnreadBadge
    val diffRegions = DiffRegionExtractor.extract(mask, 400, 800)

    val culprits = ComposableBlameMatcher.match(tree(400, 800, listOf(scaffold)), diffRegions, resolver(), mask)

    assertThat(culprits.map { it.label }).containsExactly("UnreadBadge (FeedCard.kt:84)")
    assertThat(culprits.single().changedPixels).isEqualTo(400)
  }

  @Test
  fun match_hollowBorderDiffOnCard_excludesUntouchedInnerIcon() {
    // Card [0..200, 0..200] changes only its 2px outer border; untouched Icon sits inside at [50..80, 50..80].
    val icon =
      ComponentTreeNode(
        name = "AvatarIcon",
        bounds = ComponentBounds(50, 50, 80, 80),
        sourceLocation = ComponentSourceLocation("Card.kt", 55, appHash),
      )
    val card =
      ComponentTreeNode(
        name = "ProfileCard",
        bounds = ComponentBounds(0, 0, 200, 200),
        sourceLocation = ComponentSourceLocation("Card.kt", 12, appHash),
        children = listOf(icon),
      )

    val mask = BooleanArray(200 * 200)
    // 1px border around [0..200, 0..200] -> forms 1 single connected region whose bounding box covers AvatarIcon!
    for (x in 0 until 200) {
      mask[0 * 200 + x] = true
      mask[199 * 200 + x] = true
    }
    for (y in 0 until 200) {
      mask[y * 200 + 0] = true
      mask[y * 200 + 199] = true
    }
    val diffRegions = DiffRegionExtractor.extract(mask, 200, 200)

    val culprits = ComposableBlameMatcher.match(tree(200, 200, listOf(card)), diffRegions, resolver(), mask)

    assertThat(culprits.map { it.label }).containsExactly("ProfileCard (Card.kt:12)")
  }

  @Test
  fun match_equalBoundsWrapper_prefersGreatestDepthThenProjectTier() {
    val innerSibling =
      ComponentTreeNode(
        name = "InnerCard",
        bounds = ComponentBounds(0, 0, 100, 100),
        sourceLocation = ComponentSourceLocation("InnerCard.kt", 30, siblingHash),
      )
    val outerApp =
      ComponentTreeNode(
        name = "OuterPreview",
        bounds = ComponentBounds(0, 0, 100, 100),
        sourceLocation = ComponentSourceLocation("Preview.kt", 10, appHash),
        children = listOf(innerSibling),
      )

    val mask = BooleanArray(100 * 100)
    fillRect(mask, 100, 10, 10, 90, 90)
    val diffRegions = DiffRegionExtractor.extract(mask, 100, 100)

    val culprits = ComposableBlameMatcher.match(tree(100, 100, listOf(outerApp)), diffRegions, resolver(), mask)
    assertThat(culprits.map { it.label }).containsExactly("InnerCard (InnerCard.kt:30)")

    // Same depth and same bounds: Tier 1 (USER_PROJECT) breaks tie over Tier 2 (NON_FRAMEWORK).
    val appPeer =
      ComponentTreeNode(
        name = "AppOverlay",
        bounds = ComponentBounds(0, 0, 100, 100),
        sourceLocation = ComponentSourceLocation("Overlay.kt", 15, appHash),
      )
    val siblingPeer =
      ComponentTreeNode(
        name = "SiblingOverlay",
        bounds = ComponentBounds(0, 0, 100, 100),
        sourceLocation = ComponentSourceLocation("SiblingOverlay.kt", 25, siblingHash),
      )
    val peerCulprits = ComposableBlameMatcher.match(tree(100, 100, listOf(siblingPeer, appPeer)), diffRegions, resolver(), mask)
    assertThat(peerCulprits.map { it.label }).containsExactly("AppOverlay (Overlay.kt:15)")
  }

  @Test
  fun match_ignoresZeroSizeBoundsAndDeduplicatesMultipleRegionsSortedByChangedPixels() {
    val zeroBounds =
      ComponentTreeNode(
        name = "ZeroNode",
        bounds = ComponentBounds(10, 10, 10, 10),
        sourceLocation = ComponentSourceLocation("Zero.kt", 1, appHash),
      )
    val badgeA =
      ComponentTreeNode(
        name = "BadgeA",
        bounds = ComponentBounds(0, 0, 100, 40),
        sourceLocation = ComponentSourceLocation("Badges.kt", 10, appHash),
      )
    val badgeB =
      ComponentTreeNode(
        name = "BadgeB",
        bounds = ComponentBounds(0, 60, 100, 100),
        sourceLocation = ComponentSourceLocation("Badges.kt", 20, appHash),
      )

    val mask = BooleanArray(100 * 100)
    // Two disjoint regions inside BadgeA: 10 px + 15 px = 25 px total.
    fillRect(mask, 100, 5, 5, 10, 7) // 10 px
    fillRect(mask, 100, 50, 5, 55, 8) // 15 px
    // One region inside BadgeB: 40 px total.
    fillRect(mask, 100, 10, 70, 20, 74) // 40 px
    val diffRegions = DiffRegionExtractor.extract(mask, 100, 100)

    val culprits = ComposableBlameMatcher.match(tree(100, 100, listOf(zeroBounds, badgeA, badgeB)), diffRegions, resolver(), mask)

    assertThat(culprits.map { it.label }).containsExactly("BadgeB (Badges.kt:20)", "BadgeA (Badges.kt:10)").inOrder()
    assertThat(culprits[0].changedPixels).isEqualTo(40)
    assertThat(culprits[1].changedPixels).isEqualTo(25)
    assertThat(culprits[1].matchedRegionCount).isEqualTo(2)
    assertThat(ComposableBlameMatcher.formatCulprits(culprits)).isEqualTo("BadgeB (Badges.kt:20); BadgeA (Badges.kt:10)")
  }

  @Test
  fun match_scalesComponentBoundsUniformlyWhenDownscaledAndNeverUpscales() {
    // 1. Uniform downscale when expanded tree exceeds rendered image bounds (non-square ratios use min scale).
    // Tree is 2000x1000, rendered image is 1000x1000 -> uniform scale = min(1.0, 0.5, 1.0) = 0.5.
    val target =
      ComponentTreeNode(
        name = "ScaledFooter",
        bounds = ComponentBounds(1000, 600, 1200, 800),
        sourceLocation = ComponentSourceLocation("Footer.kt", 42, appHash),
      )
    val mask = BooleanArray(1000 * 1000)
    // Under uniform scale 0.5, target maps to [500..600, 300..400].
    // (Under distorted per-axis scaleY=1.0 it would have been at y=[600..800] and missed!)
    fillRect(mask, 1000, 510, 310, 540, 340)
    val diffRegions = DiffRegionExtractor.extract(mask, 1000, 1000)

    val culprits = ComposableBlameMatcher.match(tree(2000, 1000, listOf(target)), diffRegions, resolver(), mask)
    assertThat(culprits.map { it.label }).containsExactly("ScaledFooter (Footer.kt:42)")

    // 2. When rendered image is larger than tree (e.g. showSystemUi or padding), bounds must NOT be upscaled.
    val unscaledButton =
      ComponentTreeNode(
        name = "PrimaryButton",
        bounds = ComponentBounds(10, 10, 50, 50),
        sourceLocation = ComponentSourceLocation("Buttons.kt", 12, appHash),
      )
    val largerImageMask = BooleanArray(400 * 400)
    // Diff sits at [20..30, 20..30] (inside unscaled [10..50]). If upscaled 2x -> [20..100], still overlaps,
    // so place diff at [12..18, 12..18] which ONLY overlaps unscaled [10..50] and would be missed by 2x upscale [20..100]!
    fillRect(largerImageMask, 400, 12, 12, 18, 18)
    val unscaledRegions = DiffRegionExtractor.extract(largerImageMask, 400, 400)

    val unscaledCulprits =
      ComposableBlameMatcher.match(tree(200, 200, listOf(unscaledButton)), unscaledRegions, resolver(), largerImageMask)
    assertThat(unscaledCulprits.map { it.label }).containsExactly("PrimaryButton (Buttons.kt:12)")
  }

  @Test
  fun match_partialCoverageDiff_prefersPrimaryOverlappingComposableOverTinyBystander() {
    // Diff region covers [0..20, 0..10) = 200 px, extending outside layout bounds so neither composable covers >= 50%.
    // SummaryCard [0..9, 0..100) owns 90 changed pixels (45%), while a tiny 10x10 TinyIcon [19..29, 9..19) grazes 1 px (0.5%).
    val card =
      ComponentTreeNode(
        name = "SummaryCard",
        bounds = ComponentBounds(0, 0, 9, 100),
        sourceLocation = ComponentSourceLocation("SummaryCard.kt", 18, appHash),
      )
    val bystanderIcon =
      ComponentTreeNode(
        name = "TinyIcon",
        bounds = ComponentBounds(19, 9, 29, 19),
        sourceLocation = ComponentSourceLocation("SummaryCard.kt", 62, appHash),
      )

    val mask = BooleanArray(200 * 200)
    fillRect(mask, 200, 0, 0, 20, 10)
    val diffRegions = DiffRegionExtractor.extract(mask, 200, 200)

    val culprits = ComposableBlameMatcher.match(tree(200, 200, listOf(card, bystanderIcon)), diffRegions, resolver(), mask)

    assertThat(culprits.map { it.label }).containsExactly("SummaryCard (SummaryCard.kt:18)")
  }

  @Test
  fun match_partialCoverageTiedChangedPixels_prefersSpecificInnerChildOverLargerOuterContainer() {
    // One merged diff region [30..52, 10..16) with 80 changed pixels:
    // - 20 changed pixels inside InnerChip [30..40, 10..12) and OuterContainer [0..40, 0..40).
    // - 60 changed pixels in [42..52, 10..16) outside OuterContainer (2px gap -> merged into 1 region).
    // Both hit the exact same 20 changed pixels (25% < 50% majority), while OuterContainer has larger geometric
    // overlapArea (60 vs 20) over unchanged pixels. InnerChip must still win by specificity.
    val innerChip =
      ComponentTreeNode(
        name = "InnerChip",
        bounds = ComponentBounds(30, 10, 40, 12),
        sourceLocation = ComponentSourceLocation("Chip.kt", 42, appHash),
      )
    val outerContainer =
      ComponentTreeNode(
        name = "OuterContainer",
        bounds = ComponentBounds(0, 0, 40, 40),
        sourceLocation = ComponentSourceLocation("Container.kt", 10, appHash),
        children = listOf(innerChip),
      )

    val mask = BooleanArray(100 * 100)
    fillRect(mask, 100, 30, 10, 40, 12) // 20 changed px inside both InnerChip and OuterContainer
    fillRect(mask, 100, 42, 10, 52, 16) // 60 changed px outside OuterContainer (gap = 2px -> merges into 1 region)
    val diffRegions = DiffRegionExtractor.extract(mask, 100, 100)
    assertThat(diffRegions.regions).hasSize(1)
    assertThat(diffRegions.regions.single().pixelCount).isEqualTo(80)

    val culprits = ComposableBlameMatcher.match(tree(100, 100, listOf(outerContainer)), diffRegions, resolver(), mask)

    assertThat(culprits.map { it.label }).containsExactly("InnerChip (Chip.kt:42)")
  }

  @Test
  fun match_overflowingImageDimensionsOrOutOfBoundsRegion_fallsBackWithoutThrowing() {
    val button =
      ComponentTreeNode(
        name = "SubmitButton",
        bounds = ComponentBounds(10, 10, 60, 40),
        sourceLocation = ComponentSourceLocation("Form.kt", 25, appHash),
      )

    // 1. 50,000 x 50,000 overflows Int (2.5B -> negative Int) with a tiny mask; must not treat mask as valid.
    val overflowDiffRegions =
      DiffRegionsResult(
        regions = listOf(DiffRegion(12, 12, 30, 30, pixelCount = 324)),
        omittedRegionCount = 0,
        imageWidth = 50_000,
        imageHeight = 50_000,
        changedPixelCount = 324,
      )
    val overflowCulprits =
      ComposableBlameMatcher.match(
        tree = tree(50_000, 50_000, listOf(button)),
        diffRegions = overflowDiffRegions,
        resolver = resolver(),
        changedMask = BooleanArray(16),
      )
    assertThat(overflowCulprits.map { it.label }).containsExactly("SubmitButton (Form.kt:25)")

    // 2. Region extending outside [0..imageWidth, 0..imageHeight] with a valid mask; must fall back without IndexOutOfBoundsException.
    val outOfBoundsDiffRegions =
      DiffRegionsResult(
        regions = listOf(DiffRegion(10, 10, 120, 40, pixelCount = 100)),
        omittedRegionCount = 0,
        imageWidth = 100,
        imageHeight = 100,
        changedPixelCount = 100,
      )
    val outOfBoundsCulprits =
      ComposableBlameMatcher.match(
        tree = tree(100, 100, listOf(button)),
        diffRegions = outOfBoundsDiffRegions,
        resolver = resolver(),
        changedMask = BooleanArray(100 * 100),
      )
    assertThat(outOfBoundsCulprits.map { it.label }).containsExactly("SubmitButton (Form.kt:25)")
  }

  @Test
  fun match_externalThirdPartyCacheJarBlamesUserCallSiteAndSlotWhilePreservingLocalSiblingModule() {
    val appClassesDir = File(tempDir.root, "app/build/classes/kotlin/main")
    File(appClassesDir, "com/example/app/FeedCardKt.class").apply {
      parentFile.mkdirs()
      createNewFile()
    }
    val coilCacheJar =
      createJarAt(
        "custom-gradle-home/caches/8.14/transforms/abcd1234/transformed/coil-compose-runtime.jar",
        listOf("coil/compose/AsyncImageKt.class"),
      )
    val designSystemJar =
      createJarAt(
        "designsystem/build/intermediates/runtime_library_classes_jar/debug/classes.jar",
        listOf("com/example/designsystem/DesignCardKt.class"),
      )

    val index =
      ClasspathPackageIndex.fromClasspath(
        projectEntries = listOf(appClassesDir),
        allEntries = listOf(appClassesDir, coilCacheJar, designSystemJar),
      )
    val classpathResolver = UserSourceLocationResolver(index, previewMethodFqn = "com.example.app.PreviewsKt.FeedPreview")
    val coilHash = ClasspathPackageIndex.packageNameHash("coil.compose")

    // 1. User AsyncImage (FeedCard.kt:42) wraps a deeper & smaller third-party Coil Content (AsyncImage.kt:187) node:
    //    Coil internals come from Gradle's transform cache so blame must stay on AsyncImage (FeedCard.kt:42).
    val coilContent =
      ComponentTreeNode(
        name = "Content",
        bounds = ComponentBounds(20, 20, 120, 120),
        sourceLocation = ComponentSourceLocation("AsyncImage.kt", 187, coilHash),
      )
    val userAsyncImage =
      ComponentTreeNode(
        name = "AsyncImage",
        bounds = ComponentBounds(10, 10, 210, 210),
        sourceLocation = ComponentSourceLocation("FeedCard.kt", 42, appHash),
        children = listOf(coilContent),
      )
    val coilMask = BooleanArray(300 * 300)
    fillRect(coilMask, 300, 30, 30, 80, 80)
    val coilRegions = DiffRegionExtractor.extract(coilMask, 300, 300)
    val coilCulprits = ComposableBlameMatcher.match(tree(300, 300, listOf(userAsyncImage)), coilRegions, classpathResolver, coilMask)
    assertThat(coilCulprits.map { it.label }).containsExactly("AsyncImage (FeedCard.kt:42)")

    // 2. A user slot lambda passed into Coil's AsyncImage still blames the user slot composable.
    val slotBasicText =
      ComponentTreeNode(
        name = "BasicText",
        bounds = ComponentBounds(45, 45, 95, 95),
        sourceLocation = ComponentSourceLocation("BasicText.kt", 142, materialHash),
      )
    val userSlot =
      ComponentTreeNode(
        name = "ErrorPlaceholder",
        bounds = ComponentBounds(40, 40, 100, 100),
        sourceLocation = ComponentSourceLocation("FeedCard.kt", 48, appHash),
        children = listOf(slotBasicText),
      )
    val coilWithSlot =
      ComponentTreeNode(
        name = "AsyncImage",
        bounds = ComponentBounds(10, 10, 210, 210),
        sourceLocation = ComponentSourceLocation("FeedCard.kt", 42, appHash),
        children =
          listOf(
            ComponentTreeNode(
              name = "Content",
              bounds = ComponentBounds(20, 20, 180, 180),
              sourceLocation = ComponentSourceLocation("AsyncImage.kt", 187, coilHash),
              children = listOf(userSlot),
            )
          ),
      )
    val slotMask = BooleanArray(300 * 300)
    fillRect(slotMask, 300, 50, 50, 80, 80)
    val slotRegions = DiffRegionExtractor.extract(slotMask, 300, 300)
    val slotCulprits = ComposableBlameMatcher.match(tree(300, 300, listOf(coilWithSlot)), slotRegions, classpathResolver, slotMask)
    assertThat(slotCulprits.map { it.label }).containsExactly("ErrorPlaceholder (FeedCard.kt:48)")

    // 3. A local sibling :designsystem composable (DesignBadge) under :app's DesignCard still blames DesignBadge (DesignCard.kt:84).
    val badgeText =
      ComponentTreeNode(
        name = "BasicText",
        bounds = ComponentBounds(155, 15, 185, 35),
        sourceLocation = ComponentSourceLocation("BasicText.kt", 142, materialHash),
      )
    val designBadge =
      ComponentTreeNode(
        name = "DesignBadge",
        bounds = ComponentBounds(150, 10, 190, 40),
        sourceLocation = ComponentSourceLocation("DesignCard.kt", 84, siblingHash),
        children = listOf(badgeText),
      )
    val designCard =
      ComponentTreeNode(
        name = "DesignCard",
        bounds = ComponentBounds(0, 0, 200, 100),
        sourceLocation = ComponentSourceLocation("FeedCard.kt", 60, appHash),
        children = listOf(designBadge),
      )
    val siblingMask = BooleanArray(200 * 100)
    fillRect(siblingMask, 200, 160, 18, 180, 32)
    val siblingRegions = DiffRegionExtractor.extract(siblingMask, 200, 100)
    val siblingCulprits = ComposableBlameMatcher.match(tree(200, 100, listOf(designCard)), siblingRegions, classpathResolver, siblingMask)
    assertThat(siblingCulprits.map { it.label }).containsExactly("DesignBadge (DesignCard.kt:84)")
  }

  private fun createJarAt(relativePath: String, entryNames: List<String>): File {
    val jar = File(tempDir.root, relativePath)
    jar.parentFile.mkdirs()
    ZipOutputStream(jar.outputStream()).use { zos ->
      for (entry in entryNames) {
        zos.putNextEntry(ZipEntry(entry))
        zos.closeEntry()
      }
    }
    return jar
  }

  private fun tree(width: Int, height: Int, components: List<ComponentTreeNode>): PreviewComponentTree =
    PreviewComponentTree(
      previewId = "testPreview",
      methodFQN = "$appPackage.PreviewsKt.MyPreview",
      width = width,
      height = height,
      components = components,
    )

  private fun fillRect(mask: BooleanArray, width: Int, x0: Int, y0: Int, x1: Int, y1: Int) {
    for (y in y0 until y1) {
      for (x in x0 until x1) {
        mask[y * width + x] = true
      }
    }
  }
}
