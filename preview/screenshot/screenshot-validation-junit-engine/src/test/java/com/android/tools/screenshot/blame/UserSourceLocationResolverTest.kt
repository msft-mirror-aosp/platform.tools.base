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
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UserSourceLocationResolverTest {

  @get:Rule val tempDir = TemporaryFolder()

  @Test
  fun previewPackageName_handlesStandardNestedDefaultAndInvalidFqns() {
    assertThat(ClasspathPackageIndex.previewPackageName("com.example.ui.FeedCardKt.FeedPreview")).isEqualTo("com.example.ui")
    assertThat(ClasspathPackageIndex.previewPackageName("com.example.ui.Outer\$Inner.FeedPreview")).isEqualTo("com.example.ui")
    assertThat(ClasspathPackageIndex.previewPackageName("RootPreviewsKt.MyPreview")).isNull()
    assertThat(ClasspathPackageIndex.previewPackageName("NoDotMethod")).isNull()
    assertThat(ClasspathPackageIndex.previewPackageName(null)).isNull()
  }

  @Test
  fun classify_tier1ProjectPackageAndMaterialButtonCollisionRejectedByPackageHash() {
    val projectDir = tempDir.newFolder("project-classes")
    File(projectDir, "com/example/app/ButtonKt.class").apply {
      parentFile.mkdirs()
      createNewFile()
    }
    val materialJar =
      createJar(
        "material3.jar",
        listOf(
          "androidx/compose/material3/ButtonKt.class",
          "com/google/android/material/button/MaterialButton.class",
          "META-INF/versions/9/com/fake/Hidden.class",
          "module-info.class",
          "RootStrayClass.class",
        ),
      )

    val index = ClasspathPackageIndex.fromClasspath(listOf(projectDir), listOf(projectDir, materialJar))
    val resolver = UserSourceLocationResolver(index, previewMethodFqn = "com.example.preview.PreviewsKt.ButtonPreview")

    // User's own Button.kt in com.example.app -> Tier 1.
    val userButton = ComponentSourceLocation("Button.kt", 42, ClasspathPackageIndex.packageNameHash("com.example.app"))
    assertThat(resolver.classify(userButton)).isEqualTo(AttributionTier.USER_PROJECT)

    // Preview's own package -> Tier 1 even if absent from classpath dirs.
    val previewLoc = ComponentSourceLocation("Previews.kt", 10, ClasspathPackageIndex.packageNameHash("com.example.preview"))
    assertThat(resolver.classify(previewLoc)).isEqualTo(AttributionTier.USER_PROJECT)

    // Material 3's Button.kt has the same file name, different package hash -> rejected as framework!
    val materialButton = ComponentSourceLocation("Button.kt", 120, ClasspathPackageIndex.packageNameHash("androidx.compose.material3"))
    assertThat(resolver.classify(materialButton)).isEqualTo(AttributionTier.FRAMEWORK_OR_UNKNOWN)

    // META-INF/versions/9 and default-package stray classes in dependency JARs must not pollute Tier 2.
    val metaInfLoc = ComponentSourceLocation("Hidden.kt", 1, ClasspathPackageIndex.packageNameHash("com.fake"))
    assertThat(resolver.classify(metaInfLoc)).isEqualTo(AttributionTier.FRAMEWORK_OR_UNKNOWN)
    val strayRootLoc = ComponentSourceLocation("RootStrayClass.kt", 1, ClasspathPackageIndex.packageNameHash(""))
    assertThat(resolver.classify(strayRootLoc)).isEqualTo(AttributionTier.FRAMEWORK_OR_UNKNOWN)
  }

  @Test
  fun classify_tier2SiblingModuleJarAndCorruptJarIgnored() {
    val designSystemJar =
      createJar(
        "core-designsystem.jar",
        listOf(
          "com/example/designsystem/NewsCardKt.class",
          "androidx/compose/foundation/text/BasicTextKt.class",
          "org/jetbrains/compose/resources/PainterKt.class",
          "kotlin/Unit.class",
        ),
      )
    val corruptJar = tempDir.newFile("corrupt.jar").apply { writeText("not a valid zip") }
    val missingDir = File(tempDir.root, "does-not-exist")

    val index =
      ClasspathPackageIndex.fromClasspath(
        projectEntries = listOf(missingDir),
        allEntries = listOf(designSystemJar, corruptJar, missingDir),
      )
    val resolver = UserSourceLocationResolver(index, previewMethodFqn = "com.example.app.FeedPreviewKt.Preview")

    val siblingLoc = ComponentSourceLocation("NewsCard.kt", 84, ClasspathPackageIndex.packageNameHash("com.example.designsystem"))
    assertThat(resolver.classify(siblingLoc)).isEqualTo(AttributionTier.NON_FRAMEWORK)

    val basicTextLoc =
      ComponentSourceLocation("BasicText.kt", 142, ClasspathPackageIndex.packageNameHash("androidx.compose.foundation.text"))
    assertThat(resolver.classify(basicTextLoc)).isEqualTo(AttributionTier.FRAMEWORK_OR_UNKNOWN)

    val jbComposeLoc = ComponentSourceLocation("Painter.kt", 12, ClasspathPackageIndex.packageNameHash("org.jetbrains.compose.resources"))
    assertThat(resolver.classify(jbComposeLoc)).isEqualTo(AttributionTier.FRAMEWORK_OR_UNKNOWN)
  }

  @Test
  fun annotateTree_propagatesNearestNonFrameworkAncestorToFrameworkLeafNodes() {
    val designSystemJar = createJar("designsystem.jar", listOf("com/example/ds/BadgeKt.class"))
    val index = ClasspathPackageIndex.fromClasspath(emptyList(), listOf(designSystemJar))
    val resolver = UserSourceLocationResolver(index, previewMethodFqn = "com.example.app.FeedPreviewKt.FeedPreview")

    val appHash = ClasspathPackageIndex.packageNameHash("com.example.app")
    val dsHash = ClasspathPackageIndex.packageNameHash("com.example.ds")
    val materialHash = ClasspathPackageIndex.packageNameHash("androidx.compose.material3")

    val basicText =
      ComponentTreeNode(
        name = "BasicText",
        bounds = ComponentBounds(988, 378, 993, 383),
        sourceLocation = ComponentSourceLocation("BasicText.kt", 142, materialHash),
      )
    val surface =
      ComponentTreeNode(
        name = "Surface",
        bounds = ComponentBounds(985, 375, 996, 386),
        sourceLocation = ComponentSourceLocation("Surface.kt", 99, materialHash),
        children = listOf(basicText),
      )
    val unreadBadge =
      ComponentTreeNode(
        name = "UnreadBadge",
        bounds = ComponentBounds(985, 375, 996, 386),
        sourceLocation = ComponentSourceLocation("Badge.kt", 84, dsHash),
        children = listOf(surface),
      )
    val previewRoot =
      ComponentTreeNode(
        name = "FeedPreview",
        bounds = ComponentBounds(0, 0, 1080, 1920),
        sourceLocation = ComponentSourceLocation("FeedPreview.kt", 12, appHash),
        children = listOf(unreadBadge),
      )
    val tree =
      PreviewComponentTree(
        previewId = "id",
        methodFQN = "com.example.app.FeedPreviewKt.FeedPreview",
        width = 1080,
        height = 1920,
        components = listOf(previewRoot),
      )

    val annotated = resolver.annotateTree(tree).associateBy { it.node.name }

    // Material leaf BasicText inherits sibling module UnreadBadge (depth 1, bounds of UnreadBadge), NOT FeedPreview!
    val basicTextCulprit = annotated.getValue("BasicText").culprit
    assertThat(basicTextCulprit.formatLabel()).isEqualTo("UnreadBadge (Badge.kt:84)")
    assertThat(basicTextCulprit.tier).isEqualTo(AttributionTier.NON_FRAMEWORK)
    assertThat(basicTextCulprit.depth).isEqualTo(1)
    assertThat(basicTextCulprit.bounds).isEqualTo(unreadBadge.bounds)
  }

  @Test
  fun annotateTree_nullSourceLocationAndZeroLineNumberHandledCleanly() {
    val resolver = UserSourceLocationResolver(ClasspathPackageIndex.EMPTY, previewMethodFqn = "com.example.AppKt.Preview")
    val appHash = ClasspathPackageIndex.packageNameHash("com.example")

    val zeroLineNode =
      ComponentTreeNode(
        name = "Header",
        bounds = ComponentBounds(0, 0, 100, 40),
        sourceLocation = ComponentSourceLocation("Header.kt", 0, appHash),
      )
    val noLocNode =
      ComponentTreeNode(
        name = "AnonymousBox",
        bounds = ComponentBounds(0, 40, 100, 100),
        sourceLocation = null,
      )
    val tree =
      PreviewComponentTree(
        previewId = "id",
        methodFQN = "com.example.AppKt.Preview",
        width = 100,
        height = 100,
        components = listOf(zeroLineNode, noLocNode),
      )

    val annotated = resolver.annotateTree(tree).associateBy { it.node.name }
    assertThat(annotated.getValue("Header").culprit.formatLabel()).isEqualTo("Header (Header.kt)")
    assertThat(annotated.getValue("AnonymousBox").culprit.formatLabel()).isEqualTo("AnonymousBox")
    assertThat(annotated.getValue("AnonymousBox").culprit.tier).isEqualTo(AttributionTier.FRAMEWORK_OR_UNKNOWN)
  }

  @Test
  fun fromClasspath_ignoresGeneratedResourceClassesInProjectRJar() {
    val projectClassesDir = tempDir.newFolder("app-classes")
    File(projectClassesDir, "com/example/app/MainActivity.class").apply {
      parentFile.mkdirs()
      writeBytes(byteArrayOf())
    }
    File(projectClassesDir, "com/example/app/R.class").writeBytes(byteArrayOf())
    File(projectClassesDir, "com/example/app/BuildConfig.class").writeBytes(byteArrayOf())
    // Directory packages containing ONLY generated R / BuildConfig classes must not be indexed.
    File(projectClassesDir, "androidx/core/R.class").apply {
      parentFile.mkdirs()
      writeBytes(byteArrayOf())
    }
    File(projectClassesDir, "androidx/core/R\$id.class").writeBytes(byteArrayOf())
    File(projectClassesDir, "com/example/generated/BuildConfig.class").apply {
      parentFile.mkdirs()
      writeBytes(byteArrayOf())
    }
    // AGP puts R.jar (which bundles R.class for every transitive AAR) into MAIN_CLASSES.
    val rJar =
      createJar(
        "R.jar",
        listOf(
          "com/example/app/R.class",
          "com/example/app/R\$drawable.class",
          "androidx/compose/material3/R.class",
          "androidx/compose/material3/R\$string.class",
          "com/google/android/material/R\$attr.class",
        ),
      )

    val index = ClasspathPackageIndex.fromClasspath(projectEntries = listOf(projectClassesDir, rJar), allEntries = emptyList())
    val resolver = UserSourceLocationResolver(index, previewMethodFqn = "com.example.app.ScreenTest.preview")

    assertThat(resolver.classify(ComponentSourceLocation("MainActivity.kt", 42, ClasspathPackageIndex.packageNameHash("com.example.app"))))
      .isEqualTo(AttributionTier.USER_PROJECT)
    assertThat(
        resolver.classify(ComponentSourceLocation("Button.kt", 140, ClasspathPackageIndex.packageNameHash("androidx.compose.material3")))
      )
      .isEqualTo(AttributionTier.FRAMEWORK_OR_UNKNOWN)
    assertThat(
        resolver.classify(ComponentSourceLocation("Material.kt", 12, ClasspathPackageIndex.packageNameHash("com.google.android.material")))
      )
      .isEqualTo(AttributionTier.FRAMEWORK_OR_UNKNOWN)
    assertThat(resolver.classify(ComponentSourceLocation("Core.kt", 8, ClasspathPackageIndex.packageNameHash("androidx.core"))))
      .isEqualTo(AttributionTier.FRAMEWORK_OR_UNKNOWN)
    assertThat(resolver.classify(ComponentSourceLocation("Gen.kt", 3, ClasspathPackageIndex.packageNameHash("com.example.generated"))))
      .isEqualTo(AttributionTier.FRAMEWORK_OR_UNKNOWN)
  }

  @Test
  fun fromClasspath_ignoresDefaultPackageClassesAndInvalidPaths() {
    val projectDir = tempDir.newFolder("resilient-classes")
    // Default-package class in projectDir must not add hash 0.
    File(projectDir, "RootDefault.class").writeBytes(byteArrayOf())
    val pkgDir = File(projectDir, "com/example/valid").apply { mkdirs() }
    File(pkgDir, "ValidScreen.class").writeBytes(byteArrayOf())

    // Malformed path with NUL byte throws InvalidPathException from File.toPath() and must not abort scanning valid entries.
    val invalidPathEntry = File("bad\u0000classpath-entry")
    val siblingJar = createJar("sibling-valid.jar", listOf("com/example/sibling/CardKt.class"))

    val index =
      ClasspathPackageIndex.fromClasspath(
        projectEntries = listOf(invalidPathEntry, projectDir),
        allEntries = listOf(invalidPathEntry, siblingJar),
      )

    assertThat(index.projectPackageHashes).doesNotContain(0)
    assertThat(index.projectPackageHashes).contains(ClasspathPackageIndex.packageNameHash("com.example.valid"))
    assertThat(index.nonFrameworkPackageHashes).contains(ClasspathPackageIndex.packageNameHash("com.example.sibling"))
  }

  @Test
  fun fromClasspath_handlesCyclicSymlinksWithoutOom() {
    val projectDir = tempDir.newFolder("cyclic-classes")
    val pkgDir = File(projectDir, "com/example/cyclic").apply { mkdirs() }
    File(pkgDir, "ValidScreen.class").writeBytes(byteArrayOf())
    try {
      Files.createSymbolicLink(File(pkgDir, "loop").toPath(), projectDir.toPath())
    } catch (e: FileSystemException) {
      Assume.assumeNoException("Symbolic links are unsupported in this test environment", e)
    } catch (e: UnsupportedOperationException) {
      Assume.assumeNoException("Symbolic links are unsupported in this test environment", e)
    }

    val index = ClasspathPackageIndex.fromClasspath(projectEntries = listOf(projectDir), allEntries = emptyList())

    assertThat(index.projectPackageHashes).contains(ClasspathPackageIndex.packageNameHash("com.example.cyclic"))
  }

  @Test
  fun isExternalDependencyCache_matchesGradleMavenIvyCachesAndPreservesLocalSiblingBuilds() {
    assertThat(
        ClasspathPackageIndex.isExternalDependencyCache(
          File("/home/dev/.gradle/caches/modules-2/files-2.1/io.coil-kt/coil-compose/2.6.0/hash/coil-compose.jar")
        )
      )
      .isTrue()
    assertThat(
        ClasspathPackageIndex.isExternalDependencyCache(
          File("/ci/GRADLE_USER_HOME/caches/8.14/transforms/abcdef/transformed/coil-compose-runtime.jar")
        )
      )
      .isTrue()
    assertThat(
        ClasspathPackageIndex.isExternalDependencyCache(
          File("/ci/GRADLE_USER_HOME/caches/transforms-3/abcdef/transformed/lottie-compose.jar")
        )
      )
      .isTrue()
    assertThat(
        ClasspathPackageIndex.isExternalDependencyCache(
          File("/home/dev/.m2/repository/com/airbnb/android/lottie-compose/6.0.0/lottie-compose-6.0.0.jar")
        )
      )
      .isTrue()
    assertThat(
        ClasspathPackageIndex.isExternalDependencyCache(File("/home/dev/.ivy2/cache/com.example.thirdparty/widget/jars/widget-1.0.jar"))
      )
      .isTrue()
    // Windows separators and mixed case are matched OS-independently.
    assertThat(
        ClasspathPackageIndex.isExternalDependencyCache(File("C:\\Users\\Dev\\.GRADLE\\Caches\\Transforms-4\\abc\\transformed\\coil.jar"))
      )
      .isTrue()

    // Local sibling modules and mutable subproject transforms must NOT be treated as external caches.
    assertThat(
        ClasspathPackageIndex.isExternalDependencyCache(
          File("/work/app/designsystem/build/intermediates/runtime_library_classes_jar/debug/classes.jar")
        )
      )
      .isFalse()
    assertThat(
        ClasspathPackageIndex.isExternalDependencyCache(File("/work/app/designsystem/build/.transforms/abc123/transformed/out/classes.jar"))
      )
      .isFalse()
    assertThat(ClasspathPackageIndex.isExternalDependencyCache(File("/work/app/caches/transforms-custom/classes.jar"))).isFalse()
    assertThat(ClasspathPackageIndex.isExternalDependencyCache(File("/work/app/caches/nonversion/transforms/classes.jar"))).isFalse()
  }

  @Test
  fun fromClasspath_excludesExternalCacheDependenciesWhilePreservingSiblingModulesAndProjectEntries() {
    val modules2Jar =
      createJarAt(
        ".gradle/caches/modules-2/files-2.1/io.coil-kt/coil-compose/2.6.0/abc/coil-compose-2.6.0.jar",
        listOf("coil/compose/AsyncImageKt.class"),
      )
    val gradle814TransformJar =
      createJarAt(
        "custom-gradle-home/caches/8.14/transforms/deadbeef/transformed/coil-compose-runtime.jar",
        listOf("coil/compose/sub/SubcomposeAsyncImageKt.class"),
      )
    val gradleTransforms3Jar =
      createJarAt(
        "custom-gradle-home/caches/transforms-3/cafebabe/transformed/lottie-compose-runtime.jar",
        listOf("com/airbnb/lottie/compose/LottieAnimationKt.class"),
      )
    val mavenLocalJar =
      createJarAt(
        ".m2/repository/com/google/maps/android/maps-compose/4.0.0/maps-compose-4.0.0.jar",
        listOf("com/google/maps/android/compose/GoogleMapKt.class"),
      )
    val ivyCacheJar =
      createJarAt(
        ".ivy2/cache/com.example.thirdparty/ivy-ui/jars/ivy-ui-1.0.jar",
        listOf("com/example/thirdparty/IvyWidgetKt.class"),
      )
    val siblingRuntimeClassesJar =
      createJarAt(
        "designsystem/build/intermediates/runtime_library_classes_jar/debug/classes.jar",
        listOf("com/example/designsystem/DesignBadgeKt.class"),
      )
    val siblingMutableTransformJar =
      createJarAt(
        "designsystem/build/.transforms/1234abcd/transformed/out/classes.jar",
        listOf("com/example/designsystem/transformed/TransformedChipKt.class"),
      )
    // Project entries must NEVER be filtered even if placed under a path containing cache segments.
    val projectJar =
      createJarAt(
        ".gradle/caches/project-override/classes.jar",
        listOf("com/example/app/FeedCardKt.class"),
      )

    val index =
      ClasspathPackageIndex.fromClasspath(
        projectEntries = listOf(projectJar),
        allEntries =
          listOf(
            projectJar,
            modules2Jar,
            gradle814TransformJar,
            gradleTransforms3Jar,
            mavenLocalJar,
            ivyCacheJar,
            siblingRuntimeClassesJar,
            siblingMutableTransformJar,
          ),
      )
    val resolver = UserSourceLocationResolver(index, previewMethodFqn = "com.example.preview.PreviewsKt.FeedPreview")

    for (externalPkg in
      listOf(
        "coil.compose",
        "coil.compose.sub",
        "com.airbnb.lottie.compose",
        "com.google.maps.android.compose",
        "com.example.thirdparty",
      )) {
      val hash = ClasspathPackageIndex.packageNameHash(externalPkg)
      assertThat(index.nonFrameworkPackageHashes).doesNotContain(hash)
      assertThat(resolver.classify(ComponentSourceLocation("External.kt", 10, hash))).isEqualTo(AttributionTier.FRAMEWORK_OR_UNKNOWN)
    }

    for (siblingPkg in listOf("com.example.designsystem", "com.example.designsystem.transformed")) {
      val hash = ClasspathPackageIndex.packageNameHash(siblingPkg)
      assertThat(index.nonFrameworkPackageHashes).contains(hash)
      assertThat(resolver.classify(ComponentSourceLocation("Design.kt", 20, hash))).isEqualTo(AttributionTier.NON_FRAMEWORK)
    }

    val projectHash = ClasspathPackageIndex.packageNameHash("com.example.app")
    assertThat(index.projectPackageHashes).contains(projectHash)
    assertThat(resolver.classify(ComponentSourceLocation("FeedCard.kt", 42, projectHash))).isEqualTo(AttributionTier.USER_PROJECT)
  }

  private fun createJar(name: String, entryNames: List<String>): File = createJarAt(name, entryNames)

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
}
