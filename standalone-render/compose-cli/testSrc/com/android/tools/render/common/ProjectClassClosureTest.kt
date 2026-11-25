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

package com.android.tools.render.common

import com.android.tools.render.common.TestClass.ParameterAnnotation
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

class ProjectClassClosureTest {
  @get:Rule val tempFolder = TemporaryFolder()

  private val classesDir by lazy { tempFolder.newFolder("classes") }

  private fun closureOf(
    roots: Collection<String>,
    previewClass: String? = null,
    previewMethod: String? = null,
    projectClassPath: List<String> = listOf(classesDir.absolutePath),
  ): Set<String>? =
    ProjectClassFiles(projectClassPath, FileDigestCache()).use { files ->
      ProjectClassClosure(files, ClassSummaryCache()).compute(roots, previewClass, previewMethod)
    }

  @Test
  fun previewsOfTheSameFileDoNotDependOnEachOther() {
    // MultiPreviews.kt:
    //   @Preview @Composable fun ScreenAPreview() = ScreenA()
    //   @Preview @Composable fun ScreenBPreview() = ScreenB()
    // with ComposableSingletons$MultiPreviewsKt holding composable lambdas of ScreenBPreview / ScreenCPreview:
    // { ScreenB() } (-Xlambdas=class) and { ScreenC() } (invokedynamic).
    writeClasses(
      classesDir,
      TestClass("com/example/MultiPreviewsKt")
        .method("ScreenAPreview") { callStatic("com/example/ScreenAKt", "ScreenA") }
        .method("ScreenBPreview") { callStatic("com/example/ScreenBKt", "ScreenB") },
      TestClass("com/example/ComposableSingletons\$MultiPreviewsKt")
        .clinit {
          newInstance("com/example/ComposableSingletons\$MultiPreviewsKt\$lambda-1\$1")
          indyLambda("com/example/ComposableSingletons\$MultiPreviewsKt", "lambda-2\$0")
        }
        .method("lambda-2\$0", "()Ljava/lang/Object;") { callStatic("com/example/ScreenCKt", "ScreenC") },
      TestClass("com/example/ComposableSingletons\$MultiPreviewsKt\$lambda-1\$1")
        .apply { superName = "kotlin/jvm/internal/Lambda" }
        .method("<init>", static = false)
        .method("invoke", static = false) { callStatic("com/example/ScreenBKt", "ScreenB") },
      TestClass("com/example/ScreenAKt").method("ScreenA"),
      TestClass("com/example/ScreenBKt").method("ScreenB"),
      TestClass("com/example/ScreenCKt").method("ScreenC"),
    )

    val closure =
      closureOf(
        roots = listOf("com/example/MultiPreviewsKt", "com/example/ComposableSingletons\$MultiPreviewsKt", "com/example/ScreenAKt"),
        previewClass = "com/example/MultiPreviewsKt",
        previewMethod = "ScreenAPreview",
      )

    assertThat(closure).contains("com/example/ScreenAKt")
    assertThat(closure).contains("com/example/ComposableSingletons\$MultiPreviewsKt\$lambda-1\$1")
    assertThat(closure).doesNotContain("com/example/ScreenBKt")
    assertThat(closure).doesNotContain("com/example/ScreenCKt")
  }

  @Test
  fun followsCodeRunByStaticInitializers() {
    // Theme.kt:   val primary = computePrimary()        (the first preview initializes it, the next ones only read it)
    // Helper.kt:  fun computePrimary() = mix()
    // Colors.kt:  fun mix() = ...
    writeClasses(
      classesDir,
      TestClass("com/example/ThemeKt").clinit { callStatic("com/example/HelperKt", "computePrimary") },
      TestClass("com/example/HelperKt").method("computePrimary") { callStatic("com/example/ColorsKt", "mix") },
      TestClass("com/example/ColorsKt").method("mix"),
      TestClass("com/example/UnusedKt").method("unused"),
    )

    val closure = closureOf(listOf("com/example/ThemeKt"))

    assertThat(closure).containsExactly("com/example/ThemeKt", "com/example/HelperKt", "com/example/ColorsKt")
  }

  @Test
  fun dispatchesVirtualCallsOfStaticInitializersToInstantiatedClasses() {
    // Theme.kt:  val colors: Palette = BrandPalette(); val accent = colors.accent()
    // BrandPalette.kt: class BrandPalette : Palette { override fun accent() = tint() }
    writeClasses(
      classesDir,
      TestClass("com/example/ThemeKt").clinit {
        newInstance("com/example/BrandPalette")
        callInterface("com/example/Palette", "accent")
      },
      TestClass("com/example/Palette"),
      TestClass("com/example/BrandPalette")
        .apply { interfaces.add("com/example/Palette") }
        .method("<init>", static = false)
        .method("accent", static = false) { callStatic("com/example/TintKt", "tint") },
      TestClass("com/example/TintKt").method("tint"),
    )

    assertThat(closureOf(listOf("com/example/ThemeKt"))).contains("com/example/TintKt")
  }

  @Test
  fun dispatchesVirtualCallsToClassesInstantiatedLater() {
    // Theme.kt:   val accent = defaultPalette().accent()
    // Palettes.kt: fun defaultPalette(): Palette = BrandPalette()
    // BrandPalette.kt: class BrandPalette : Palette { override fun accent() = tint() }
    writeClasses(
      classesDir,
      TestClass("com/example/ThemeKt").clinit {
        callStatic("com/example/PalettesKt", "defaultPalette")
        callInterface("com/example/Palette", "accent")
      },
      TestClass("com/example/PalettesKt").method("defaultPalette") { newInstance("com/example/BrandPalette") },
      TestClass("com/example/Palette"),
      TestClass("com/example/BrandPalette")
        .apply { interfaces.add("com/example/Palette") }
        .method("<init>", static = false)
        .method("accent", static = false) { callStatic("com/example/TintKt", "tint") },
      TestClass("com/example/TintKt").method("tint"),
    )

    assertThat(closureOf(listOf("com/example/ThemeKt"))).contains("com/example/TintKt")
  }

  @Test
  fun dispatchesCallsOfLibraryMethodsToProjectClasses() {
    // Theme.kt:  val accent = (Loader() as Runnable).run()
    // Loader.kt: class Loader : Runnable { override fun run() { tint() } }
    writeClasses(
      classesDir,
      TestClass("com/example/ThemeKt").clinit {
        newInstance("com/example/Loader")
        callInterface("java/lang/Runnable", "run")
      },
      TestClass("com/example/Loader")
        .apply { interfaces.add("java/lang/Runnable") }
        .method("<init>", static = false)
        .method("run", static = false) { callStatic("com/example/TintKt", "tint") },
      TestClass("com/example/TintKt").method("tint"),
    )

    assertThat(closureOf(listOf("com/example/ThemeKt"))).contains("com/example/TintKt")
  }

  @Test
  fun dispatchesCallsOfObjectMethodsToProjectClassesWithLibrarySuperclasses() {
    // Mode.kt:  enum class Mode { DARK { override fun toString() = label() } }
    // Theme.kt: val mode = Mode.DARK.toString()        (a call of Object.toString)
    writeClasses(
      classesDir,
      TestClass("com/example/ThemeKt").clinit {
        newInstance("com/example/Mode\$DARK")
        callVirtual("java/lang/Object", "toString", "()Ljava/lang/String;")
      },
      TestClass("com/example/Mode").apply { superName = "java/lang/Enum" },
      TestClass("com/example/Mode\$DARK")
        .apply { superName = "com/example/Mode" }
        .method("<init>", static = false)
        .method("toString", "()Ljava/lang/String;", static = false) { callStatic("com/example/LabelKt", "label") },
      TestClass("com/example/LabelKt").method("label"),
    )

    assertThat(closureOf(listOf("com/example/ThemeKt"))).contains("com/example/LabelKt")
  }

  @Test
  fun doesNotDispatchCallsToTheLambdasOfComposableSingletons() {
    // MultiPreviews.kt, compiled with -Xlambdas=class: ComposableSingletons$MultiPreviewsKt holds lambda-1, the composable lambda
    // { ScreenB() } of ScreenBPreview.
    // Theme.kt: val theme = themeContent.invoke(composer, 0)        (a call of Function2.invoke)
    val lambda = "com/example/ComposableSingletons\$MultiPreviewsKt\$lambda-1\$1"
    writeClasses(
      classesDir,
      TestClass("com/example/ThemeKt").clinit {
        callInterface("kotlin/jvm/functions/Function2", "invoke", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;")
      },
      TestClass("com/example/ComposableSingletons\$MultiPreviewsKt").clinit { newInstance(lambda) },
      TestClass(lambda)
        .apply {
          superName = "kotlin/jvm/internal/Lambda"
          interfaces.add("kotlin/jvm/functions/Function2")
        }
        .method("<init>", static = false)
        .method("invoke", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", static = false) {
          callStatic("com/example/ScreenBKt", "ScreenB")
        },
      TestClass("com/example/ScreenBKt").method("ScreenB"),
    )

    assertThat(closureOf(listOf("com/example/ThemeKt", "com/example/ComposableSingletons\$MultiPreviewsKt")))
      .doesNotContain("com/example/ScreenBKt")
  }

  @Test
  fun dispatchesCallsToClassesInstantiatedByConstructorReferences() {
    // Theme.kt:   val accent = lazy(::BrandPalette).value.accent()
    // BrandPalette.kt: class BrandPalette : Palette { override fun accent() = tint() }
    writeClasses(
      classesDir,
      TestClass("com/example/ThemeKt").clinit {
        constructorReference("com/example/BrandPalette")
        callInterface("com/example/Palette", "accent")
      },
      TestClass("com/example/Palette"),
      TestClass("com/example/BrandPalette")
        .apply { interfaces.add("com/example/Palette") }
        .method("<init>", static = false)
        .method("accent", static = false) { callStatic("com/example/TintKt", "tint") },
      TestClass("com/example/TintKt").method("tint"),
    )

    assertThat(closureOf(listOf("com/example/ThemeKt"))).contains("com/example/TintKt")
  }

  @Test
  fun followsTheInterfacesOfLambdas() {
    // Format.kt: fun interface Formatter { fun format(): Any }
    //            val formatter = Formatter { ... }
    writeClasses(
      classesDir,
      TestClass("com/example/FormatKt").clinit { indyLambda("com/example/FormatKt", "formatter\$lambda", "com/example/Formatter") },
      TestClass("com/example/Formatter"),
    )

    assertThat(closureOf(listOf("com/example/FormatKt"))).contains("com/example/Formatter")
  }

  @Test
  fun followsTheDefaultValuesOfAnnotationClasses() {
    // ThemedPreview.kt: annotation class ThemedPreview(val theme: KClass<*> = DarkTheme::class)
    // Home.kt:          @ThemedPreview @Composable fun HomePreview() {}
    writeClasses(
      classesDir,
      TestClass("com/example/HomeKt").method("HomePreview", annotations = listOf("com/example/ThemedPreview")),
      TestClass("com/example/ThemedPreview")
        .method("theme", "()Ljava/lang/Class;", static = false, defaultClassValue = "com/example/DarkTheme"),
      TestClass("com/example/DarkTheme"),
    )

    assertThat(closureOf(listOf("com/example/HomeKt"), "com/example/HomeKt", "HomePreview")).contains("com/example/DarkTheme")
  }

  @Test
  fun followsDefaultMethodsOfInterfaces() {
    // Theme.kt:   val accent = BrandPalette().accent()
    // Palette.kt: interface Palette { fun accent() = tint() }   (a default method, with Kotlin's -jvm-default=enable)
    // BrandPalette.kt: class BrandPalette : Palette
    writeClasses(
      classesDir,
      TestClass("com/example/ThemeKt").clinit {
        newInstance("com/example/BrandPalette")
        callVirtual("com/example/BrandPalette", "accent")
      },
      TestClass("com/example/Palette").method("accent", static = false) { callStatic("com/example/TintKt", "tint") },
      TestClass("com/example/BrandPalette").apply { interfaces.add("com/example/Palette") }.method("<init>", static = false),
      TestClass("com/example/TintKt").method("tint"),
    )

    assertThat(closureOf(listOf("com/example/ThemeKt"))).contains("com/example/TintKt")
  }

  @Test
  fun prefersInheritedSuperclassMethodsOverInterfaceDefaultMethods() {
    // GrandParentPalette.kt: open class GrandParentPalette { open fun accent() = classTint() }
    // ParentPalette.kt:      open class ParentPalette : GrandParentPalette()
    // Palette.kt:            interface Palette { fun accent() = defaultTint() }
    // BrandPalette.kt:       class BrandPalette : ParentPalette(), Palette
    // Theme.kt:              val accent = BrandPalette().accent()
    writeClasses(
      classesDir,
      TestClass("com/example/ThemeKt").clinit {
        newInstance("com/example/BrandPalette")
        callVirtual("com/example/BrandPalette", "accent")
      },
      TestClass("com/example/GrandParentPalette").method("accent", static = false) { callStatic("com/example/ClassTintKt", "classTint") },
      TestClass("com/example/ParentPalette").apply { superName = "com/example/GrandParentPalette" },
      TestClass("com/example/Palette").method("accent", static = false) { callStatic("com/example/DefaultTintKt", "defaultTint") },
      TestClass("com/example/BrandPalette")
        .apply {
          superName = "com/example/ParentPalette"
          interfaces.add("com/example/Palette")
        }
        .method("<init>", static = false),
      TestClass("com/example/ClassTintKt").method("classTint"),
      TestClass("com/example/DefaultTintKt").method("defaultTint"),
    )

    val closure = closureOf(listOf("com/example/ThemeKt"))
    assertThat(closure).contains("com/example/ClassTintKt")
    assertThat(closure).doesNotContain("com/example/DefaultTintKt")
  }

  @Test
  fun prefersSubInterfaceDefaultMethodsOverSuperInterfaceDefaultMethods() {
    // BasePalette.kt:  interface BasePalette { fun accent() = baseTint() }
    // SubPalette.kt:   interface SubPalette : BasePalette { override fun accent() = subTint() }
    // BrandPalette.kt: class BrandPalette : BasePalette, SubPalette
    // Theme.kt:        val accent = BrandPalette().accent()
    writeClasses(
      classesDir,
      TestClass("com/example/ThemeKt").clinit {
        newInstance("com/example/BrandPalette")
        callVirtual("com/example/BrandPalette", "accent")
      },
      TestClass("com/example/BasePalette").method("accent", static = false) { callStatic("com/example/BaseTintKt", "baseTint") },
      TestClass("com/example/SubPalette")
        .apply { interfaces.add("com/example/BasePalette") }
        .method("accent", static = false) { callStatic("com/example/SubTintKt", "subTint") },
      TestClass("com/example/BrandPalette")
        .apply {
          interfaces.add("com/example/BasePalette")
          interfaces.add("com/example/SubPalette")
        }
        .method("<init>", static = false),
      TestClass("com/example/BaseTintKt").method("baseTint"),
      TestClass("com/example/SubTintKt").method("subTint"),
    )

    val closure = closureOf(listOf("com/example/ThemeKt"))
    assertThat(closure).contains("com/example/SubTintKt")
    assertThat(closure).doesNotContain("com/example/BaseTintKt")
  }

  @Test
  fun doesNotShadowInterfaceDefaultWithPrivateOrPackagePrivateOrStaticMethods() {
    // BasePalette.kt:  open class BasePalette { private fun accent() = privateTint(); companion/@JvmStatic fun primary() = staticTint() }
    // OtherBase.java:  package com.other; public class OtherBase { void secondary() { packageTint(); } }
    // Palette.kt:      interface Palette { fun accent() = defaultAccent(); fun primary() = defaultPrimary(); fun secondary() =
    // defaultSecondary() }
    // SubPalette.kt:   interface SubPalette : Palette { private fun accent() = subPrivateTint() }
    // BrandPalette.kt: class BrandPalette : BasePalette(), SubPalette
    // OtherBrand.kt:   class OtherBrand : com.other.OtherBase(), Palette
    writeClasses(
      classesDir,
      TestClass("com/example/ThemeKt").clinit {
        newInstance("com/example/BrandPalette")
        callVirtual("com/example/BrandPalette", "accent")
        callVirtual("com/example/BrandPalette", "primary")
        newInstance("com/example/OtherBrand")
        callVirtual("com/example/OtherBrand", "secondary")
      },
      TestClass("com/example/BasePalette")
        .method("accent", static = false, visibility = Opcodes.ACC_PRIVATE) {
          callStatic("com/example/PrivateTintKt", "privateTint")
        }
        .method("primary", static = true) { callStatic("com/example/StaticTintKt", "staticTint") },
      TestClass("com/other/OtherBase").method("secondary", static = false, visibility = 0) {
        callStatic("com/other/PackageTintKt", "packageTint")
      },
      TestClass("com/example/Palette")
        .method("accent", static = false) { callStatic("com/example/DefaultAccentKt", "defaultAccent") }
        .method("primary", static = false) { callStatic("com/example/DefaultPrimaryKt", "defaultPrimary") }
        .method("secondary", static = false) { callStatic("com/example/DefaultSecondaryKt", "defaultSecondary") },
      TestClass("com/example/SubPalette")
        .apply { interfaces.add("com/example/Palette") }
        .method("accent", static = false, visibility = Opcodes.ACC_PRIVATE) {
          callStatic("com/example/SubPrivateTintKt", "subPrivateTint")
        },
      TestClass("com/example/BrandPalette")
        .apply {
          superName = "com/example/BasePalette"
          interfaces.add("com/example/SubPalette")
        }
        .method("<init>", static = false),
      TestClass("com/example/OtherBrand")
        .apply {
          superName = "com/other/OtherBase"
          interfaces.add("com/example/Palette")
        }
        .method("<init>", static = false),
      TestClass("com/example/PrivateTintKt").method("privateTint"),
      TestClass("com/example/StaticTintKt").method("staticTint"),
      TestClass("com/other/PackageTintKt").method("packageTint"),
      TestClass("com/example/SubPrivateTintKt").method("subPrivateTint"),
      TestClass("com/example/DefaultAccentKt").method("defaultAccent"),
      TestClass("com/example/DefaultPrimaryKt").method("defaultPrimary"),
      TestClass("com/example/DefaultSecondaryKt").method("defaultSecondary"),
    )

    val closure = closureOf(listOf("com/example/ThemeKt"))
    assertThat(closure).contains("com/example/DefaultAccentKt")
    assertThat(closure).contains("com/example/DefaultPrimaryKt")
    assertThat(closure).contains("com/example/DefaultSecondaryKt")
    assertThat(closure).doesNotContain("com/example/PrivateTintKt")
    assertThat(closure).doesNotContain("com/example/StaticTintKt")
    assertThat(closure).doesNotContain("com/example/SubPrivateTintKt")
    // OtherBase.secondary is package-private in another package, so OtherBrand does not inherit it.
    assertThat(closure).doesNotContain("com/other/PackageTintKt")
  }

  @Test
  fun dispatchesVirtualCallsPastPrivateMethodsOfSubclasses() {
    // Theme.kt:        val accent = palette().accent()   (an interface call, on a BrandPalette)
    // BasePalette.kt:  open class BasePalette : Palette { override fun accent() = tint() }
    // BrandPalette:    class BrandPalette : BasePalette(), with a private method of the same signature, like `private void accent()` in
    //                  bytecode that another compiler emitted, which does not implement Palette.accent.
    writeClasses(
      classesDir,
      TestClass("com/example/ThemeKt").clinit {
        newInstance("com/example/BrandPalette")
        callInterface("com/example/Palette", "accent")
      },
      TestClass("com/example/Palette"),
      TestClass("com/example/BasePalette")
        .apply { interfaces.add("com/example/Palette") }
        .method("<init>", static = false)
        .method("accent", static = false) { callStatic("com/example/TintKt", "tint") },
      TestClass("com/example/BrandPalette")
        .apply { superName = "com/example/BasePalette" }
        .method("<init>", static = false)
        .method("accent", static = false, visibility = Opcodes.ACC_PRIVATE) {
          callStatic("com/example/PrivateTintKt", "privateTint")
        },
      TestClass("com/example/TintKt").method("tint"),
      TestClass("com/example/PrivateTintKt").method("privateTint"),
    )

    val closure = closureOf(listOf("com/example/ThemeKt"))
    assertThat(closure).contains("com/example/TintKt")
    assertThat(closure).doesNotContain("com/example/PrivateTintKt")
  }

  @Test
  fun dispatchesPackagePrivateVirtualCallsAgainstBaseMethodPackage() {
    // com.api.BasePalette:     open class BasePalette { fun accent() = computeAccent(); open package-private fun computeAccent() {} }
    // com.api.ApiPalette:      open class ApiPalette : BasePalette() { override package-private fun computeAccent() = Colors.tint() }
    // com.impl.InheritedBrand: class InheritedBrand : ApiPalette()  (inherits ApiPalette.computeAccent across packages)
    // com.impl.BrandPalette:   class BrandPalette : ApiPalette() { unrelated package-private fun computeAccent() = Unrelated.unused() }
    // com.api.OpenPalette:     open class OpenPalette : BasePalette() { protected override fun computeAccent() {} }
    // com.impl.PublicBrand:    class PublicBrand : OpenPalette() { override fun computeAccent() = BrandColors.tint() }
    writeClasses(
      classesDir,
      TestClass("com/example/InheritedThemeKt").clinit {
        newInstance("com/impl/InheritedBrand")
        callVirtual("com/api/BasePalette", "accent")
      },
      TestClass("com/example/ThemeKt").clinit {
        newInstance("com/impl/BrandPalette")
        callVirtual("com/api/BasePalette", "accent")
        newInstance("com/impl/PublicBrand")
        callVirtual("com/api/BasePalette", "accent")
      },
      TestClass("com/api/BasePalette")
        .method("accent", static = false) { callVirtual("com/api/BasePalette", "computeAccent") }
        .method("computeAccent", static = false, visibility = 0),
      TestClass("com/api/ApiPalette")
        .apply { superName = "com/api/BasePalette" }
        .method("computeAccent", static = false, visibility = 0) { callStatic("com/api/Colors", "tint") },
      TestClass("com/impl/InheritedBrand").apply { superName = "com/api/ApiPalette" }.method("<init>", static = false),
      TestClass("com/impl/BrandPalette")
        .apply { superName = "com/api/ApiPalette" }
        .method("<init>", static = false)
        .method("computeAccent", static = false, visibility = 0) { callStatic("com/impl/Unrelated", "unused") },
      TestClass("com/api/OpenPalette")
        .apply { superName = "com/api/BasePalette" }
        .method("computeAccent", static = false, visibility = Opcodes.ACC_PROTECTED),
      TestClass("com/impl/PublicBrand")
        .apply { superName = "com/api/OpenPalette" }
        .method("<init>", static = false)
        .method("computeAccent", static = false) { callStatic("com/impl/BrandColors", "tint") },
      TestClass("com/api/Colors").method("tint"),
      TestClass("com/impl/Unrelated").method("unused"),
      TestClass("com/impl/BrandColors").method("tint"),
    )

    assertThat(closureOf(listOf("com/example/InheritedThemeKt"))).contains("com/api/Colors")
    val closure = closureOf(listOf("com/example/ThemeKt"))
    assertThat(closure).contains("com/api/Colors")
    assertThat(closure).contains("com/impl/BrandColors")
    assertThat(closure).doesNotContain("com/impl/Unrelated")
  }

  @Test
  fun doesNotDispatchPrivateMethodsOrShadowInterfaceWithSamePackagePackagePrivateMethod() {
    // com.example.Base:     open class Base { fun run() = secret(); private fun secret() {} }
    // com.example.Palette:  interface Palette { fun accent() = DefaultTint.tint() }
    // com.example.Sub:      class Sub : Base(), Palette { fun secret() = SubSecret.unused(); package-private fun accent() =
    // PackageTint.unused() }
    writeClasses(
      classesDir,
      TestClass("com/example/ThemeKt").clinit {
        newInstance("com/example/Sub")
        callVirtual("com/example/Base", "run")
        callInterface("com/example/Palette", "accent")
      },
      TestClass("com/example/Base")
        .method("run", static = false) { callVirtual("com/example/Base", "secret") }
        .method("secret", static = false, visibility = Opcodes.ACC_PRIVATE),
      TestClass("com/example/Palette").method("accent", static = false) { callStatic("com/example/DefaultTint", "tint") },
      TestClass("com/example/Sub")
        .apply {
          superName = "com/example/Base"
          interfaces.add("com/example/Palette")
        }
        .method("<init>", static = false)
        .method("secret", static = false) { callStatic("com/example/SubSecret", "unused") }
        .method("accent", static = false, visibility = 0) { callStatic("com/example/PackageTint", "unused") },
      TestClass("com/example/DefaultTint").method("tint"),
      TestClass("com/example/SubSecret").method("unused"),
      TestClass("com/example/PackageTint").method("unused"),
    )

    val closure = closureOf(listOf("com/example/ThemeKt"))
    assertThat(closure).contains("com/example/DefaultTint")
    assertThat(closure).doesNotContain("com/example/SubSecret")
    assertThat(closure).doesNotContain("com/example/PackageTint")
  }

  @Test
  fun followsPrivateMethodsCalledOnTheirOwnClass() {
    // Theme.java (javac 11+, which calls the private methods of a class with invokevirtual):
    //   class Theme { static final Object ACCENT = new Theme().tint(); private Object tint() { return Colors.primary(); } }
    writeClasses(
      classesDir,
      TestClass("com/example/Theme")
        .clinit {
          newInstance("com/example/Theme")
          callVirtual("com/example/Theme", "tint")
        }
        .method("<init>", static = false)
        .method("tint", static = false, visibility = Opcodes.ACC_PRIVATE) {
          callStatic("com/example/Colors", "primary")
        },
      TestClass("com/example/Colors").method("primary"),
    )

    assertThat(closureOf(listOf("com/example/Theme"))).contains("com/example/Colors")
  }

  @Test
  fun dispatchesPackagePrivateOverridesOfSamePackageLibrarySuperclasses() {
    // com.lib.LibraryBase (library superclass, not in project): package-private fun compute()
    // Direct dispatch (startIndex < 0):
    //   com.lib.DirectSub : LibraryBase() { override package-private fun compute() = DirectColors.tint() }
    //   com.other.CrossPackageSub : LibraryBase() { unrelated package-private fun compute() = CrossUnused.unused() }
    // Through an intermediate project base (topLibrarySuper in same package as dispatchedFrom):
    //   com.lib.ProjectBase : LibraryBase() (no compute declaration)
    //   com.lib.IndirectSub : ProjectBase() { override package-private fun compute() = IndirectColors.tint() }
    //   com.other.IndirectCrossSub : ProjectBase() { unrelated package-private fun compute() = IndirectCrossUnused.unused() }
    // Different-package library superclass (topLibrarySuper package != dispatchedFrom package):
    //   com.other.OtherLibraryBase (library superclass)
    //   com.lib.CrossLibraryProjectBase : OtherLibraryBase() (no compute declaration)
    //   com.lib.CrossLibrarySub : CrossLibraryProjectBase() { unrelated package-private fun compute() = CrossLibraryUnused.unused() }
    writeClasses(
      classesDir,
      TestClass("com/lib/DirectThemeKt").clinit {
        newInstance("com/lib/DirectSub")
        newInstance("com/other/CrossPackageSub")
        callVirtual("com/lib/LibraryBase", "compute")
      },
      TestClass("com/lib/IndirectThemeKt").clinit {
        newInstance("com/lib/IndirectSub")
        newInstance("com/other/IndirectCrossSub")
        callVirtual("com/lib/ProjectBase", "compute")
      },
      TestClass("com/lib/CrossLibraryThemeKt").clinit {
        newInstance("com/lib/CrossLibrarySub")
        callVirtual("com/lib/CrossLibraryProjectBase", "compute")
      },
      TestClass("com/lib/DirectSub")
        .apply { superName = "com/lib/LibraryBase" }
        .method("<init>", static = false)
        .method("compute", static = false, visibility = 0) { callStatic("com/lib/DirectColors", "tint") },
      TestClass("com/other/CrossPackageSub")
        .apply { superName = "com/lib/LibraryBase" }
        .method("<init>", static = false)
        .method("compute", static = false, visibility = 0) { callStatic("com/other/CrossUnused", "unused") },
      TestClass("com/lib/ProjectBase").apply { superName = "com/lib/LibraryBase" },
      TestClass("com/lib/IndirectSub")
        .apply { superName = "com/lib/ProjectBase" }
        .method("<init>", static = false)
        .method("compute", static = false, visibility = 0) { callStatic("com/lib/IndirectColors", "tint") },
      TestClass("com/other/IndirectCrossSub")
        .apply { superName = "com/lib/ProjectBase" }
        .method("<init>", static = false)
        .method("compute", static = false, visibility = 0) { callStatic("com/other/IndirectCrossUnused", "unused") },
      TestClass("com/lib/CrossLibraryProjectBase").apply { superName = "com/other/OtherLibraryBase" },
      TestClass("com/lib/CrossLibrarySub")
        .apply { superName = "com/lib/CrossLibraryProjectBase" }
        .method("<init>", static = false)
        .method("compute", static = false, visibility = 0) { callStatic("com/lib/CrossLibraryUnused", "unused") },
      TestClass("com/lib/DirectColors").method("tint"),
      TestClass("com/other/CrossUnused").method("unused"),
      TestClass("com/lib/IndirectColors").method("tint"),
      TestClass("com/other/IndirectCrossUnused").method("unused"),
      TestClass("com/lib/CrossLibraryUnused").method("unused"),
    )

    val directClosure = closureOf(listOf("com/lib/DirectThemeKt"))
    assertThat(directClosure).contains("com/lib/DirectColors")
    assertThat(directClosure).doesNotContain("com/other/CrossUnused")

    val indirectClosure = closureOf(listOf("com/lib/IndirectThemeKt"))
    assertThat(indirectClosure).contains("com/lib/IndirectColors")
    assertThat(indirectClosure).doesNotContain("com/other/IndirectCrossUnused")

    val crossLibraryClosure = closureOf(listOf("com/lib/CrossLibraryThemeKt"))
    assertThat(crossLibraryClosure).doesNotContain("com/lib/CrossLibraryUnused")
  }

  @Test
  fun handlesAbstractBaseAndReabstractedInterfaceMethods() {
    // Palette.kt:           interface Palette { fun accent() = DefaultColors.tint() }
    // BasePalette.kt:       abstract class BasePalette { fun run() = computeAccent(); abstract fun computeAccent() }
    // BrandPalette.kt:      class BrandPalette : BasePalette() { override fun computeAccent() = BrandColors.tint() }
    // AbstractPalette.kt:   abstract class AbstractPalette : Palette { abstract override fun accent() }
    // ConcretePalette.kt:   class ConcretePalette : AbstractPalette() { override fun accent() = ConcreteColors.tint() }
    // IncompleteSub.kt:     class IncompleteSub : AbstractPalette()  (does not override re-abstracted accent)
    // SubPalette.kt:        interface SubPalette : Palette { abstract override fun accent() }
    // SubInterfaceImpl.kt:  class SubInterfaceImpl : SubPalette  (does not override re-abstracted accent)
    writeClasses(
      classesDir,
      TestClass("com/example/BaseThemeKt").clinit {
        newInstance("com/example/BrandPalette")
        callVirtual("com/example/BasePalette", "run")
      },
      TestClass("com/example/AbstractClassThemeKt").clinit {
        newInstance("com/example/ConcretePalette")
        callVirtual("com/example/AbstractPalette", "accent")
      },
      TestClass("com/example/ReabstractedThemeKt").clinit {
        newInstance("com/example/IncompleteSub")
        callVirtual("com/example/AbstractPalette", "accent")
        newInstance("com/example/SubInterfaceImpl")
        callInterface("com/example/SubPalette", "accent")
      },
      TestClass("com/example/Palette").method("accent", static = false) { callStatic("com/example/DefaultColors", "tint") },
      TestClass("com/example/BasePalette")
        .method("run", static = false) { callVirtual("com/example/BasePalette", "computeAccent") }
        .method("computeAccent", static = false, abstract = true),
      TestClass("com/example/BrandPalette")
        .apply { superName = "com/example/BasePalette" }
        .method("<init>", static = false)
        .method("computeAccent", static = false) { callStatic("com/example/BrandColors", "tint") },
      TestClass("com/example/AbstractPalette")
        .apply { interfaces.add("com/example/Palette") }
        .method("accent", static = false, abstract = true),
      TestClass("com/example/ConcretePalette")
        .apply { superName = "com/example/AbstractPalette" }
        .method("<init>", static = false)
        .method("accent", static = false) { callStatic("com/example/ConcreteColors", "tint") },
      TestClass("com/example/IncompleteSub").apply { superName = "com/example/AbstractPalette" }.method("<init>", static = false),
      TestClass("com/example/SubPalette").apply { interfaces.add("com/example/Palette") }.method("accent", static = false, abstract = true),
      TestClass("com/example/SubInterfaceImpl").apply { interfaces.add("com/example/SubPalette") }.method("<init>", static = false),
      TestClass("com/example/DefaultColors").method("tint"),
      TestClass("com/example/BrandColors").method("tint"),
      TestClass("com/example/ConcreteColors").method("tint"),
    )

    assertThat(closureOf(listOf("com/example/BaseThemeKt"))).contains("com/example/BrandColors")

    val abstractClassClosure = closureOf(listOf("com/example/AbstractClassThemeKt"))
    assertThat(abstractClassClosure).contains("com/example/ConcreteColors")
    assertThat(abstractClassClosure).doesNotContain("com/example/DefaultColors")

    val reabstractedClosure = closureOf(listOf("com/example/ReabstractedThemeKt"))
    assertThat(reabstractedClosure).doesNotContain("com/example/DefaultColors")
  }

  @Test
  fun followsLambdasCreatedByStaticInitializers() {
    // Config.kt:  val config by lazy { load() }          (a lambda class, like kotlinc emits with -Xlambdas=class)
    // Settings.kt: val settings by lazy { read() }       (an invokedynamic lambda, like kotlinc emits by default)
    writeClasses(
      classesDir,
      TestClass("com/example/ConfigKt").clinit { newInstance("com/example/ConfigKt\$config\$2") },
      TestClass("com/example/ConfigKt\$config\$2")
        .apply { superName = "kotlin/jvm/internal/Lambda" }
        .method("<init>", static = false)
        .method("invoke", "()Ljava/lang/Object;", static = false) { callStatic("com/example/LoaderKt", "load") },
      TestClass("com/example/LoaderKt").method("load"),
      TestClass("com/example/SettingsKt")
        .clinit { indyLambda("com/example/SettingsKt", "settings_delegate\$lambda\$0") }
        .method("settings_delegate\$lambda\$0", "()Ljava/lang/Object;") { callStatic("com/example/ReaderKt", "read") },
      TestClass("com/example/ReaderKt").method("read"),
    )

    assertThat(closureOf(listOf("com/example/ConfigKt"))).contains("com/example/LoaderKt")
    assertThat(closureOf(listOf("com/example/SettingsKt"))).contains("com/example/ReaderKt")
  }

  @Test
  fun followsSingletonLambdasReadByStaticInitializers() {
    // Config.kt: val config by lazy { load() }, with -Xlambdas=class: the lambda does not capture anything, so its class creates its
    // singleton instance, which the static initializer of ConfigKt reads.
    writeClasses(
      classesDir,
      TestClass("com/example/ConfigKt").clinit { getStatic("com/example/ConfigKt\$config\$2", "INSTANCE") },
      TestClass("com/example/ConfigKt\$config\$2")
        .apply { superName = "kotlin/jvm/internal/Lambda" }
        .clinit { newInstance("com/example/ConfigKt\$config\$2") }
        .method("<init>", static = false)
        .method("invoke", "()Ljava/lang/Object;", static = false) { callStatic("com/example/LoaderKt", "load") },
      TestClass("com/example/LoaderKt").method("load"),
    )

    assertThat(closureOf(listOf("com/example/ConfigKt"))).contains("com/example/LoaderKt")
  }

  @Test
  fun followsAnnotationsOfThePreviewMethodOnly() {
    // Previews.kt:
    //   @ThemePreviews @Composable fun UserPreview(@PreviewParameter(UserProvider::class) user: User) = ...
    //   @UnrelatedPreviews @Composable fun OtherPreview() = ...
    // ThemePreviews.kt: @DevicePreviews annotation class ThemePreviews
    writeClasses(
      classesDir,
      TestClass("com/example/PreviewsKt")
        .method(
          "UserPreview",
          "(Ljava/lang/Object;)V",
          annotations = listOf("com/example/ThemePreviews"),
          parameterAnnotations =
            listOf(ParameterAnnotation("androidx/compose/ui/tooling/preview/PreviewParameter", "com/example/UserProvider")),
        )
        .method("OtherPreview", annotations = listOf("com/example/UnrelatedPreviews")),
      TestClass("com/example/ThemePreviews").apply { annotations.add("com/example/DevicePreviews") },
      TestClass("com/example/DevicePreviews"),
      TestClass("com/example/UnrelatedPreviews"),
      TestClass("com/example/UserProvider"),
    )

    val closure = closureOf(listOf("com/example/PreviewsKt"), "com/example/PreviewsKt", "UserPreview")

    assertThat(closure)
      .containsExactly("com/example/PreviewsKt", "com/example/ThemePreviews", "com/example/DevicePreviews", "com/example/UserProvider")
  }

  @Test
  fun followsClassesOfInlinedFunctionsAndSupertypes() {
    // Card.kt: class Card : BaseCard() { ... spacing() ... }, where Tokens.kt declares `inline fun spacing()`, inlined in Card.
    writeClasses(
      classesDir,
      TestClass("com/example/Card").apply {
        superName = "com/example/BaseCard"
        sourceDebug =
          "SMAP\nCard.kt\nKotlin\n*S Kotlin\n*F\n+ 1 Card.kt\ncom/example/Card\n+ 2 Tokens.kt\ncom/example/TokensKt\n*L\n1#1,10:1\n*E\n"
      },
      TestClass("com/example/BaseCard"),
      TestClass("com/example/TokensKt").method("spacing"),
    )

    assertThat(closureOf(listOf("com/example/Card"))).containsExactly("com/example/Card", "com/example/BaseCard", "com/example/TokensKt")
  }

  @Test
  fun ignoresClassesOutsideTheProjectAndRepackagedNames() {
    writeClasses(
      classesDir,
      TestClass("com/example/HomeKt")
        .apply {
          interfaces.add("com/missing/BaseScreen")
          sourceDebug = "SMAP\nHome.kt\nKotlin\n*S Kotlin\n*F\n+ 1 Tokens.kt\ncom/tokens/TokensKt\n*L\n1#1,2:1\n*E"
        }
        .clinit { callStatic("androidx/compose/runtime/ComposerKt", "sourceInformation") }
        .method("HomePreview", annotations = listOf("com/annotations/DevicePreview")),
    )

    ProjectClassFiles(listOf(classesDir.absolutePath), FileDigestCache()).use { files ->
      val finder = ProjectClassClosure(files, ClassSummaryCache())
      val closure =
        finder.compute(
          listOf("_layoutlib_/_internal_/kotlin/Unit", "com.example.HomeKt", "android/view/View"),
          "com/example/HomeKt",
          "HomePreview",
        )
      assertThat(closure).containsExactly("com/example/HomeKt")
      assertThat(finder.missingClasses)
        .containsExactly(
          "kotlin/Unit",
          "android/view/View",
          "com/annotations/DevicePreview",
          "java/lang/Object",
          "com/missing/BaseScreen",
          "com/tokens/TokensKt",
          "androidx/compose/runtime/ComposerKt",
        )
    }
  }

  @Test
  fun returnsNullWhenTheClosureIsTooLarge() {
    writeClasses(classesDir, TestClass("com/example/AKt"), TestClass("com/example/BKt"))

    val closure =
      ProjectClassFiles(listOf(classesDir.absolutePath), FileDigestCache()).use { files ->
        ProjectClassClosure(files, ClassSummaryCache(), maxClasses = 1).compute(listOf("com/example/AKt", "com/example/BKt"), null, null)
      }

    assertThat(closure).isNull()
  }

  @Test
  fun returnsNullWhenAClassCannotBeRead() {
    writeClasses(classesDir, TestClass("com/example/AKt").clinit { callStatic("com/example/CorruptKt", "broken") })
    File(classesDir, "com/example/CorruptKt.class").apply {
      parentFile.mkdirs()
      writeBytes(byteArrayOf(1, 2, 3))
    }

    assertThat(closureOf(listOf("com/example/AKt"))).isNull()
    assertThat(closureOf(emptyList(), "com/example/CorruptKt", "Preview")).isNull()
  }

  @Test
  fun followsEnclosingAndOuterClasses() {
    writeClasses(
      classesDir,
      TestClass("com/example/HomeKt").clinit { callStatic("com/example/HomeInitKt", "initHome") },
      TestClass("com/example/HomeInitKt").method("initHome"),
      TestClass("com/example/Card").clinit { callStatic("com/example/CardInitKt", "initCard") },
      TestClass("com/example/CardInitKt").method("initCard"),
    )
    File(classesDir, "com/example/HomeKt\$content\$1.class").writeBytes(enclosingMethodLambdaBytes())
    File(classesDir, "com/example/Card\$Header.class").writeBytes(innerNestedClassBytes())

    assertThat(closureOf(listOf("com/example/HomeKt\$content\$1")))
      .containsExactly("com/example/HomeKt\$content\$1", "com/example/HomeKt", "com/example/HomeInitKt")
    assertThat(closureOf(listOf("com/example/Card\$Header")))
      .containsExactly("com/example/Card\$Header", "com/example/Card", "com/example/CardInitKt")
  }

  @Test
  fun expandsAComputedClosureWithAdditionalRootsAndVirtualDispatch() {
    // Base.run() is virtually called in BaseKt's <clinit>; Impl is only added later via expand(),
    // so expanding must still dispatch Base.run() to Impl and keep the initial closure snapshot unchanged.
    writeClasses(
      classesDir,
      TestClass("com/example/Base").method("run", "()V", static = false),
      TestClass("com/example/BaseKt").clinit { callVirtual("com/example/Base", "run", "()V") },
      TestClass("com/example/Impl")
        .apply { superName = "com/example/Base" }
        .method("run", "()V", static = false) {
          callStatic("com/example/ImplDepKt", "init")
        },
      TestClass("com/example/ImplDepKt").method("init"),
      TestClass("com/example/ExtraKt").clinit { newInstance("com/example/Impl") },
    )

    ProjectClassFiles(listOf(classesDir.absolutePath), FileDigestCache()).use { files ->
      val finder = ProjectClassClosure(files, ClassSummaryCache())
      val initial = finder.compute(listOf("com/example/BaseKt"), null, null)!!
      assertThat(initial).containsExactly("com/example/BaseKt", "com/example/Base")

      val expanded = finder.expand(listOf("com/example/ExtraKt"))!!
      assertThat(initial).containsExactly("com/example/BaseKt", "com/example/Base")
      assertThat(expanded)
        .containsExactly("com/example/BaseKt", "com/example/Base", "com/example/ExtraKt", "com/example/Impl", "com/example/ImplDepKt")
    }
  }

  /**
   * Generates bytecode equivalent to `fun content() = { }` in `Home.kt` (`EnclosingMethod` / `visitOuterClass` pointing to `HomeKt`):
   * ```kotlin
   * package com.example
   * fun content() = { } // compiles to class HomeKt$content$1 enclosed in HomeKt.content()
   * ```
   */
  private fun enclosingMethodLambdaBytes(): ByteArray {
    val cw = ClassWriter(0)
    cw.visit(Opcodes.V1_8, Opcodes.ACC_FINAL or Opcodes.ACC_SUPER, "com/example/HomeKt\$content\$1", null, "java/lang/Object", null)
    cw.visitOuterClass("com/example/HomeKt", "content", "()Lkotlin/jvm/functions/Function0;")
    cw.visitEnd()
    return cw.toByteArray()
  }

  /**
   * Generates bytecode equivalent to `class Card { class Header }` (`InnerClasses` / `visitInnerClass` pointing to `Card`):
   * ```kotlin
   * package com.example
   * class Card { class Header } // compiles to class Card$Header with outerName = Card
   * ```
   */
  private fun innerNestedClassBytes(): ByteArray {
    val cw = ClassWriter(0)
    cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, "com/example/Card\$Header", null, "java/lang/Object", null)
    cw.visitInnerClass("com/example/Card\$Header", "com/example/Card", "Header", Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC)
    cw.visitEnd()
    return cw.toByteArray()
  }
}
