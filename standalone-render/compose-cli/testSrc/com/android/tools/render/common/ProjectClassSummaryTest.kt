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
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.Handle
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.TypeReference

class ProjectClassSummaryTest {
  @get:Rule val tempFolder = TemporaryFolder()

  private val classesDir by lazy { tempFolder.newFolder("classes") }

  private fun summaryOf(testClass: TestClass): ClassSummary = ClassSummary.read(testClass.toBytes())

  @Test
  fun parsesTheClassesOfTheFileSectionOfAKotlinSmap() {
    val smap =
      """
      SMAP
      Card.kt
      Kotlin
      *S Kotlin
      *F
      + 1 Card.kt
      com/example/Card
      + 2 Tokens.kt
      com/example/TokensKt
      *L
      1#1,10:1
      5#2:11
      *E
      """
        .trimIndent()

    val classes = LinkedHashSet<String>()
    parseSmapInlinedClasses(smap, classes)

    assertThat(classes).containsExactly("com/example/Card", "com/example/TokensKt").inOrder()
  }

  @Test
  fun ignoresLinesOutsideTheFileSectionAndFilesWithoutAClass() {
    val smap =
      listOf("*S Kotlin", "+ 1 Outside.kt", "com/example/OutsideKt", "*F", "+ 1 Card.kt", "*L", "+ 2 Lines.kt", "com/example/LinesKt", "*E")
        .joinToString("\n")

    val classes = LinkedHashSet<String>()
    parseSmapInlinedClasses(smap, classes)

    assertThat(classes).isEmpty()
  }

  @Test
  fun summarizesTheTypesAndCallsOfAClass() {
    // BrandPalette.kt (an SMAP lists the inline functions of Tokens.kt inlined in it):
    //   @Themed class BrandPalette : BasePalette(), Palette {
    //     override fun accent() { Swatch(); tint(); SPACING }
    //   }
    val summary =
      summaryOf(
        TestClass("com/example/BrandPalette")
          .apply {
            superName = "com/example/BasePalette"
            interfaces.add("com/example/Palette")
            annotations.add("com/example/Themed")
            sourceDebug = "SMAP\nBrandPalette.kt\nKotlin\n*S Kotlin\n*F\n+ 1 Tokens.kt\ncom/example/TokensKt\n*L\n1#1,2:1\n*E"
          }
          .method("accent", static = false) {
            newInstance("com/example/Swatch")
            callStatic("com/example/ColorsKt", "tint")
            callStatic("com/example/ColorsKt", "tint")
            callVirtual("com/example/BasePalette", "render")
            getStatic("com/example/TokensKt", "SPACING")
          }
          .method("abstractAccent", static = false, visibility = Opcodes.ACC_PROTECTED)
          .method("privateHelper", static = false, visibility = Opcodes.ACC_PRIVATE)
      )

    assertThat(summary.superName).isEqualTo("com/example/BasePalette")
    assertThat(summary.interfaces).containsExactly("com/example/Palette")
    assertThat(summary.superTypes).containsExactly("com/example/BasePalette", "com/example/Palette").inOrder()
    assertThat(summary.annotationTypes).containsExactly("com/example/Themed")
    assertThat(summary.inlinedClasses).containsExactly("com/example/TokensKt")
    assertThat(summary.isLambda).isFalse()

    val accent = summary.methods.getValue("accent()V")
    assertThat(accent.hasCode).isTrue()
    assertThat(accent.isStatic).isFalse()
    assertThat(accent.isPrivate).isFalse()
    assertThat(accent.instantiated).containsExactly("com/example/Swatch")
    assertThat(accent.types)
      .containsExactly("com/example/Swatch", "com/example/ColorsKt", "com/example/BasePalette", "com/example/TokensKt")
    val initCall = ClassSummary.MethodRef(Opcodes.INVOKESPECIAL, "com/example/Swatch", "<init>", "()V")
    val tintCall = ClassSummary.MethodRef(Opcodes.INVOKESTATIC, "com/example/ColorsKt", "tint", "()V")
    val renderCall = ClassSummary.MethodRef(Opcodes.INVOKEVIRTUAL, "com/example/BasePalette", "render", "()V")
    assertThat(accent.calls).containsExactly(initCall, tintCall, renderCall).inOrder()
    assertThat(initCall.isStatic).isFalse()
    assertThat(initCall.isVirtual).isFalse()
    assertThat(tintCall.isStatic).isTrue()
    assertThat(tintCall.isVirtual).isFalse()
    assertThat(renderCall.isStatic).isFalse()
    assertThat(renderCall.isVirtual).isTrue()
    assertThat(summary.methods.getValue("abstractAccent()V").isPackagePrivate).isFalse()
    assertThat(summary.methods.getValue("privateHelper()V").isPrivate).isTrue()
  }

  @Test
  fun summarizesLambdasAndTheMethodsAndClassesTheyRefer() {
    // Home.kt:
    //   val content = { ... }             (an invokedynamic lambda, implemented by content$lambda$0)
    //   val palette = lazy(::BrandPalette)
    val home =
      summaryOf(
        TestClass("com/example/HomeKt").clinit {
          indyLambda("com/example/HomeKt", "content\$lambda\$0")
          constructorReference("com/example/BrandPalette")
        }
      )

    val clinit = home.methods.getValue("<clinit>()V")
    assertThat(clinit.isStatic).isTrue()
    assertThat(clinit.calls)
      .containsExactly(
        ClassSummary.MethodRef(Opcodes.H_INVOKESTATIC, "com/example/HomeKt", "content\$lambda\$0", "()Ljava/lang/Object;"),
        ClassSummary.MethodRef(Opcodes.H_NEWINVOKESPECIAL, "com/example/BrandPalette", "<init>", "()V"),
      )
      .inOrder()
    assertThat(clinit.instantiated).containsExactly("com/example/BrandPalette")
    for (type in listOf("java/lang/invoke/LambdaMetafactory", "kotlin/jvm/functions/Function0", "com/example/HomeKt")) {
      assertThat(clinit.types).contains(type)
    }

    // Kotlin 1 lambdas extend Lambda; property references extend (Mutable)PropertyReference* with no direct interfaces;
    // function references, Java lambdas, and SAM-adapted callable references implement Function* or FunctionAdapter.
    assertThat(summaryOf(TestClass("com/example/HomeKt\$content\$1").apply { superName = "kotlin/jvm/internal/Lambda" }).isLambda).isTrue()
    assertThat(summaryOf(TestClass("com/example/Ref").apply { interfaces.add("kotlin/jvm/functions/Function1") }).isLambda).isTrue()
    assertThat(summaryOf(TestClass("com/example/PropRef").apply { superName = "kotlin/jvm/internal/PropertyReference0Impl" }).isLambda)
      .isTrue()
    assertThat(
        summaryOf(TestClass("com/example/MemberPropRef").apply { superName = "kotlin/jvm/internal/PropertyReference1Impl" }).isLambda
      )
      .isTrue()
    assertThat(
        summaryOf(TestClass("com/example/MutPropRef").apply { superName = "kotlin/jvm/internal/MutablePropertyReference0Impl" }).isLambda
      )
      .isTrue()
    assertThat(
        summaryOf(
            TestClass("com/example/SamRef").apply {
              interfaces.add("com/example/MySam")
              interfaces.add("kotlin/jvm/internal/FunctionAdapter")
            }
          )
          .isLambda
      )
      .isTrue()
    assertThat(summaryOf(TestClass("com/example/PlainSam").apply { interfaces.add("com/example/MySam") }).isLambda).isFalse()
  }

  @Test
  fun summarizesTheClassesTheAnnotationsOfMethodsAndAnnotationClassesReferTo() {
    // Previews.kt:  @ThemedPreview @Composable fun UserPreview(@PreviewParameter(UserProvider::class) user: User) {}
    val previews =
      summaryOf(
        TestClass("com/example/PreviewsKt")
          .method(
            "UserPreview",
            descriptor = "(Lcom/example/User;)V",
            annotations = listOf("com/example/ThemedPreview"),
            parameterAnnotations = listOf(ParameterAnnotation("com/example/PreviewParameter", classValue = "com/example/UserProvider")),
          )
      )
    assertThat(previews.methods.getValue("UserPreview(Lcom/example/User;)V").annotationTypes)
      .containsExactly("com/example/ThemedPreview", "com/example/PreviewParameter", "com/example/UserProvider")

    // ThemedPreview.kt:  annotation class ThemedPreview(val theme: KClass<*> = DarkTheme::class)
    val annotationClass =
      summaryOf(TestClass("com/example/ThemedPreview").method("theme", static = false, defaultClassValue = "com/example/DarkTheme"))
    assertThat(annotationClass.annotationTypes).containsExactly("com/example/DarkTheme")

    val richAnnotations = ClassSummary.read(fieldEnumNestedAndArrayAnnotationsBytes())
    assertThat(richAnnotations.annotationTypes).containsExactly("com/example/FieldTag", "com/example/FieldTypeTag")
    assertThat(richAnnotations.methods.getValue("CardPreview()V").annotationTypes)
      .containsExactly(
        "com/example/PreviewContainer",
        "com/example/Mode",
        "com/example/NestedTheme",
        "com/example/LightTheme",
        "com/example/HighContrastTheme",
      )
  }

  @Test
  fun classSummaryCacheReusesSummariesByDigestAndSkipsClassesThatCannotBeParsed() {
    TestClass("com/example/HomeKt").writeTo(classesDir)
    File(classesDir, "com/example/BrokenKt.class").writeBytes(byteArrayOf(1, 2, 3))
    val cache = ClassSummaryCache()

    ProjectClassFiles(listOf(classesDir.absolutePath), FileDigestCache()).use { files ->
      val home = files.resolve("com/example/HomeKt")!!
      val summary = cache.summaryOf(home)
      assertThat(summary).isNotNull()
      // A class file with the same digest is not read again.
      assertThat(cache.summaryOf(ProjectClassFiles.ResolvedClass(home.digest, home.lastModified) { null })).isEqualTo(summary)

      assertThat(cache.summaryOf(files.resolve("com/example/BrokenKt")!!)).isNull()

      cache.clear()
      assertThat(cache.summaryOf(ProjectClassFiles.ResolvedClass(home.digest, home.lastModified) { null })).isNull()
    }

    // The bytes of a class file modified after it was resolved no longer match its digest, so they are not summarized under it.
    ProjectClassFiles(listOf(classesDir.absolutePath), FileDigestCache()).use { files ->
      val home = files.resolve("com/example/HomeKt")!!
      TestClass("com/example/HomeKt").apply { revision = "modified" }.writeTo(classesDir)
      assertThat(ClassSummaryCache().summaryOf(home)).isNull()
    }
  }

  @Test
  fun summarizesTheOuterClassFromEnclosingMethodOrOwnInnerClassesEntryOnly() {
    assertThat(ClassSummary.read(lambdaInFunctionBytes()).outerClass).isEqualTo("com/example/HomeKt")
    assertThat(ClassSummary.read(nestedClassBytes()).outerClass).isEqualTo("com/example/Card")
  }

  @Test
  fun doesNotRecordPrimitiveTypesFieldHandlesOrArrayMethodsAsClassesOrCalls() {
    // Tokens.kt:  @Spacing(Int::class) object Tokens { fun read() { ::SPACING; Array<Card>::clone } }
    val summary = ClassSummary.read(primitiveAnnotationValueAndHandlesBytes())

    assertThat(summary.annotationTypes).containsExactly("com/example/Spacing")
    val read = summary.methods.getValue("read()V")
    assertThat(read.types).containsExactly("com/example/TokensKt", "com/example/Card")
    assertThat(read.calls).isEmpty()
  }

  @Test
  fun summarizesDynamicConstantsAbstractAndPackagePrivateMethods() {
    val summary = ClassSummary.read(dynamicConstantAndAbstractMethodsBytes())

    val read = summary.methods.getValue("read()V")
    assertThat(read.types)
      .containsExactly(
        "com/example/Card",
        "com/example/BootstrapsKt",
        "com/example/Theme",
        "java/lang/Object",
        "java/lang/invoke/ConstantBootstraps",
      )
    assertThat(read.calls)
      .containsExactly(ClassSummary.MethodRef(Opcodes.H_INVOKESTATIC, "com/example/BootstrapsKt", "card", CONDY_BOOTSTRAP_DESCRIPTOR))
    val accent = summary.methods.getValue("accent()V")
    assertThat(accent.hasCode).isFalse()
    assertThat(accent.isPackagePrivate).isFalse()
    assertThat(summary.methods.getValue("tint()V").isPackagePrivate).isTrue()
  }

  @Test
  fun summarizesProjectBootstrapMethodsOfInvokeDynamic() {
    val summary = ClassSummary.read(projectBootstrapInvokeDynamicBytes())

    val call = summary.methods.getValue("call()V")
    assertThat(call.types).containsExactly("com/example/BootstrapsKt", "com/example/Card", "com/example/Theme")
    assertThat(call.calls)
      .containsExactly(ClassSummary.MethodRef(Opcodes.H_INVOKESTATIC, "com/example/BootstrapsKt", "callSite", INDY_BOOTSTRAP_DESCRIPTOR))
  }

  @Test
  fun distinguishesInternalNamesFromDescriptors() {
    fun classesOfDescriptor(descriptor: String) = mutableListOf<String>().also { ClassSummary.classesOfDescriptor(descriptor, it) }
    fun classesOfInternalName(name: String) = mutableListOf<String>().also { ClassSummary.classesOfInternalName(name, it) }

    // Primitive field descriptors, like the descriptor of an `int` dynamic constant, refer to no class.
    for (primitive in listOf("I", "Z", "J", "V")) assertThat(classesOfDescriptor(primitive)).isEmpty()
    for (malformed in listOf("[", "(")) assertThat(classesOfDescriptor(malformed)).isEmpty()
    assertThat(classesOfDescriptor("[I")).isEmpty()
    assertThat(classesOfDescriptor("Lcom/example/Card;")).containsExactly("com/example/Card")
    assertThat(classesOfDescriptor("[[Lcom/example/Card;")).containsExactly("com/example/Card")
    assertThat(classesOfDescriptor("(ILcom/example/Card;)Lcom/example/Theme;")).containsExactly("com/example/Card", "com/example/Theme")
    // A class in the default package may have a one-letter internal name, like a primitive descriptor.
    assertThat(classesOfInternalName("I")).containsExactly("I")
    assertThat(classesOfInternalName("com/example/Card")).containsExactly("com/example/Card")
    assertThat(classesOfInternalName("[Lcom/example/Card;")).containsExactly("com/example/Card")
    assertThat(classesOfInternalName("[J")).isEmpty()
  }

  @Test
  fun summarizesTheExceptionClassesMethodsCatch() {
    // Loader.kt:  fun load() { try { ... } catch (e: MissingTokenException) { } }
    val summary = ClassSummary.read(catchingMethodBytes())

    assertThat(summary.methods.getValue("load()V").types).containsExactly("com/example/MissingTokenException")
  }

  @Test
  fun classSummaryCacheEvictsTheLeastRecentlyUsedSummaries() {
    writeClasses(classesDir, TestClass("com/example/AKt"), TestClass("com/example/BKt"), TestClass("com/example/CKt"))
    val cache = ClassSummaryCache(maxEntries = 2)

    ProjectClassFiles(listOf(classesDir.absolutePath), FileDigestCache()).use { files ->
      val (a, b, c) = listOf("AKt", "BKt", "CKt").map { files.resolve("com/example/$it")!! }
      fun cached(resolved: ProjectClassFiles.ResolvedClass) =
        cache.summaryOf(ProjectClassFiles.ResolvedClass(resolved.digest, resolved.lastModified) { null })
      cache.summaryOf(a)
      cache.summaryOf(b)
      cached(a)
      // Evicts b, the least recently used summary.
      cache.summaryOf(c)

      assertThat(cached(a)).isNotNull()
      assertThat(cached(b)).isNull()
      assertThat(cached(c)).isNotNull()
    }
  }

  /**
   * Generates bytecode equivalent to the lambda class `kotlinc` emits for `fun content() = { ... }` in `Home.kt`, whose `EnclosingMethod`
   * attribute names the function it is declared in:
   * ```kotlin
   * package com.example
   * fun content() = { }   // compiles to class HomeKt$content$1, enclosed in HomeKt.content()
   * ```
   */
  private fun lambdaInFunctionBytes(): ByteArray {
    val cw = ClassWriter(0)
    cw.visit(
      Opcodes.V1_8,
      Opcodes.ACC_FINAL or Opcodes.ACC_SUPER,
      "com/example/HomeKt\$content\$1",
      null,
      "kotlin/jvm/internal/Lambda",
      null,
    )
    cw.visitOuterClass("com/example/HomeKt", "content", "()Lkotlin/jvm/functions/Function0;")
    cw.visitInnerClass("com/example/HomeKt\$content\$1", null, null, Opcodes.ACC_FINAL)
    cw.visitEnd()
    return cw.toByteArray()
  }

  /**
   * Generates bytecode equivalent to a nested class with a nested class of its own, whose `InnerClasses` attribute lists both:
   * ```kotlin
   * package com.example
   * class Card { class Header { class Title } }   // compiles Card$Header, declared in Card
   * ```
   */
  private fun nestedClassBytes(): ByteArray {
    val cw = ClassWriter(0)
    cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, "com/example/Card\$Header", null, "java/lang/Object", null)
    // The entry of Card$Header$Title declares it in Card$Header: only the entry of the class itself tells where it is declared.
    cw.visitInnerClass("com/example/Card\$Header\$Title", "com/example/Card\$Header", "Title", Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC)
    cw.visitInnerClass("com/example/Card\$Header", "com/example/Card", "Header", Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC)
    cw.visitEnd()
    return cw.toByteArray()
  }

  /**
   * Generates bytecode equivalent to:
   * ```kotlin
   * package com.example
   * @Spacing(Int::class)            // an annotation with a primitive class literal
   * class TokensKt {
   *   fun read() {
   *     ::SPACING                  // a field handle (H_GETSTATIC), like a property reference of a @JvmField
   *     Array<Card>::clone         // a method handle on an array class
   *     arrayOf<Card>().clone()    // an INVOKEVIRTUAL call on an array class
   *   }
   * }
   * ```
   */
  private fun primitiveAnnotationValueAndHandlesBytes(): ByteArray {
    val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
    cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, "com/example/TokensKt", null, "java/lang/Object", null)
    cw.visitAnnotation("Lcom/example/Spacing;", false).apply {
      visit("value", Type.INT_TYPE)
      visitEnd()
    }
    val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "read", "()V", null, null)
    mv.visitCode()
    mv.visitLdcInsn(Handle(Opcodes.H_GETSTATIC, "com/example/TokensKt", "SPACING", "I", false))
    mv.visitInsn(Opcodes.POP)
    mv.visitLdcInsn(Handle(Opcodes.H_INVOKEVIRTUAL, "[Lcom/example/Card;", "clone", "()Ljava/lang/Object;", false))
    mv.visitInsn(Opcodes.POP)
    mv.visitInsn(Opcodes.ACONST_NULL)
    mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "[Lcom/example/Card;", "clone", "()Ljava/lang/Object;", false)
    mv.visitInsn(Opcodes.POP)
    mv.visitInsn(Opcodes.RETURN)
    mv.visitMaxs(0, 0)
    mv.visitEnd()
    cw.visitEnd()
    return cw.toByteArray()
  }

  /**
   * Generates bytecode equivalent to:
   * ```kotlin
   * package com.example
   * class LoaderKt {
   *   fun load() {
   *     try { } catch (e: MissingTokenException) { }   // the exception class only appears in the exception table
   *   }
   * }
   * ```
   */
  private fun catchingMethodBytes(): ByteArray {
    val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
    cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, "com/example/LoaderKt", null, "java/lang/Object", null)
    val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "load", "()V", null, null)
    val start = Label()
    val end = Label()
    val handler = Label()
    val done = Label()
    mv.visitCode()
    mv.visitTryCatchBlock(start, end, handler, "com/example/MissingTokenException")
    mv.visitLabel(start)
    mv.visitInsn(Opcodes.NOP)
    mv.visitLabel(end)
    mv.visitJumpInsn(Opcodes.GOTO, done)
    mv.visitLabel(handler)
    mv.visitInsn(Opcodes.POP)
    mv.visitLabel(done)
    mv.visitInsn(Opcodes.RETURN)
    mv.visitMaxs(0, 0)
    mv.visitEnd()
    cw.visitEnd()
    return cw.toByteArray()
  }

  /**
   * Generates bytecode equivalent to the following, with a dynamic constant (`CONSTANT_Dynamic`), which another JVM compiler may emit:
   * ```kotlin
   * package com.example
   * abstract class CardsKt {
   *   fun read() { val card: Card = <constant computed by BootstrapsKt.card(lookup, name, type, Theme::class)> }
   *   abstract fun accent()   // no code
   *   internal fun tint() {}  // package-private in bytecode, like a Java method without a modifier
   * }
   * ```
   */
  private fun dynamicConstantAndAbstractMethodsBytes(): ByteArray {
    val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
    cw.visit(
      Opcodes.V11,
      Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER or Opcodes.ACC_ABSTRACT,
      "com/example/CardsKt",
      null,
      "java/lang/Object",
      null,
    )
    val read = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "read", "()V", null, null)
    read.visitCode()
    val bootstrap = Handle(Opcodes.H_INVOKESTATIC, "com/example/BootstrapsKt", "card", CONDY_BOOTSTRAP_DESCRIPTOR, false)
    read.visitLdcInsn(ConstantDynamic("card", "Lcom/example/Card;", bootstrap, Type.getObjectType("com/example/Theme")))
    read.visitInsn(Opcodes.POP)
    val jdkBootstrap =
      Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/ConstantBootstraps", "nullConstant", JDK_CONDY_BOOTSTRAP_DESCRIPTOR, false)
    read.visitLdcInsn(ConstantDynamic("empty", "Ljava/lang/Object;", jdkBootstrap))
    read.visitInsn(Opcodes.POP)
    read.visitInsn(Opcodes.RETURN)
    read.visitMaxs(0, 0)
    read.visitEnd()
    cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "accent", "()V", null, null).visitEnd()
    val tint = cw.visitMethod(0, "tint", "()V", null, null)
    tint.visitCode()
    tint.visitInsn(Opcodes.RETURN)
    tint.visitMaxs(0, 0)
    tint.visitEnd()
    cw.visitEnd()
    return cw.toByteArray()
  }

  /**
   * Generates bytecode equivalent to an `invokedynamic` instruction whose bootstrap method lives in a project class rather than
   * `java.lang.invoke.*` (as another JVM compiler or bytecode plugin may emit):
   * ```kotlin
   * package com.example
   * class DynamicKt {
   *   fun call() { val card: Card = <invokedynamic BootstrapsKt.callSite(lookup, name, type, Theme::class)>() }
   * }
   * ```
   */
  private fun projectBootstrapInvokeDynamicBytes(): ByteArray {
    val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
    cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, "com/example/DynamicKt", null, "java/lang/Object", null)
    val call = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "call", "()V", null, null)
    call.visitCode()
    val bootstrap = Handle(Opcodes.H_INVOKESTATIC, "com/example/BootstrapsKt", "callSite", INDY_BOOTSTRAP_DESCRIPTOR, false)
    call.visitInvokeDynamicInsn("card", "()Lcom/example/Card;", bootstrap, Type.getObjectType("com/example/Theme"))
    call.visitInsn(Opcodes.POP)
    call.visitInsn(Opcodes.RETURN)
    call.visitMaxs(0, 0)
    call.visitEnd()
    cw.visitEnd()
    return cw.toByteArray()
  }

  /**
   * Generates bytecode equivalent to:
   * ```kotlin
   * package com.example
   * class AnnotatedKt {
   *   @FieldTag val token: @FieldTypeTag String = ""
   *   @PreviewContainer(mode = Mode.DARK, nested = NestedTheme(), themes = [LightTheme::class, HighContrastTheme::class])
   *   fun CardPreview() {}
   * }
   * ```
   */
  private fun fieldEnumNestedAndArrayAnnotationsBytes(): ByteArray {
    val cw = ClassWriter(0)
    cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, "com/example/AnnotatedKt", null, "java/lang/Object", null)
    cw.visitField(Opcodes.ACC_PRIVATE, "token", "Ljava/lang/String;", null, null).apply {
      visitAnnotation("Lcom/example/FieldTag;", true).visitEnd()
      visitTypeAnnotation(TypeReference.FIELD shl 24, null, "Lcom/example/FieldTypeTag;", true).visitEnd()
      visitEnd()
    }
    cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "CardPreview", "()V", null, null).apply {
      visitAnnotation("Lcom/example/PreviewContainer;", true).apply {
        visitEnum("mode", "Lcom/example/Mode;", "DARK")
        visitAnnotation("nested", "Lcom/example/NestedTheme;").visitEnd()
        visitArray("themes").apply {
          visit(null, Type.getObjectType("com/example/LightTheme"))
          visit(null, Type.getObjectType("com/example/HighContrastTheme"))
          visitEnd()
        }
        visitEnd()
      }
      visitEnd()
    }
    cw.visitEnd()
    return cw.toByteArray()
  }

  private companion object {
    const val CONDY_BOOTSTRAP_DESCRIPTOR =
      "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/Class;)Lcom/example/Card;"
    const val JDK_CONDY_BOOTSTRAP_DESCRIPTOR =
      "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Object;"
    const val INDY_BOOTSTRAP_DESCRIPTOR =
      "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/Class;)Ljava/lang/invoke/CallSite;"
  }
}
