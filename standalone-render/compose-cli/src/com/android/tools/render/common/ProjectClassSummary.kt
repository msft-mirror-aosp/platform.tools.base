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

import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.TypePath

/**
 * What the code of a project class refers to, read from its bytecode with ASM: the parts that [ProjectClassClosure] follows.
 *
 * @property superName the superclass, if any.
 * @property interfaces the interfaces implemented or extended directly by this class.
 * @property outerClass the class this class is declared in, if any (for example the class of a lambda).
 * @property annotationTypes the classes of the annotations of the class and of its fields, including the classes they refer to (for example
 *   `@PreviewParameter(provider = MyProvider::class)`).
 * @property inlinedClasses the classes whose `inline` functions were inlined in this class (from the `*F` section of its Kotlin SMAP).
 * @property isLambda whether this class is a lambda, property reference, or `FunctionAdapter` SAM wrapper (a subclass of
 *   `kotlin.jvm.internal.Lambda`, `PropertyReference*`, or `MutablePropertyReference*`, or an implementation of a
 *   `kotlin.jvm.functions.Function*` or `kotlin.jvm.internal.FunctionAdapter` interface), whose code runs when it is invoked.
 * @property methods the methods, by `name + descriptor`.
 */
internal class ClassSummary(
  val superName: String?,
  val interfaces: List<String>,
  val outerClass: String?,
  val annotationTypes: Set<String>,
  val inlinedClasses: Set<String>,
  val isLambda: Boolean,
  val methods: Map<String, MethodSummary>,
) {
  /** The superclass and the interfaces. */
  val superTypes: List<String> = if (interfaces.isEmpty()) listOfNotNull(superName) else listOfNotNull(superName) + interfaces

  /**
   * What the code of a method refers to.
   *
   * @property hasCode whether the method has a body, which abstract methods do not.
   * @property annotationTypes the classes of the annotations of the method and of its parameters, and the classes they refer to.
   * @property types the classes the method uses: types it instantiates or casts to, owners of the fields it reads or writes, and owners of
   *   the methods it calls.
   * @property instantiated the classes the method instantiates.
   * @property calls the methods the method calls, including the implementations of the lambdas it creates with `invokedynamic`.
   */
  class MethodSummary(
    val access: Int,
    val name: String,
    val descriptor: String,
    val hasCode: Boolean,
    val annotationTypes: Set<String>,
    val types: Set<String>,
    val instantiated: Set<String>,
    val calls: Set<MethodRef>,
  ) {
    val isStatic: Boolean
      get() = (access and Opcodes.ACC_STATIC) != 0 || (name == "<clinit>" && descriptor == "()V")

    val isPrivate: Boolean
      get() = (access and Opcodes.ACC_PRIVATE) != 0

    val isPackagePrivate: Boolean
      get() = (access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED or Opcodes.ACC_PRIVATE)) == 0
  }

  /** A method called with [opcode] (an `INVOKE*` opcode, or [Opcodes.H_INVOKESTATIC] and friends for `invokedynamic` targets). */
  data class MethodRef(val opcode: Int, val owner: String, val name: String, val descriptor: String) {
    val isStatic: Boolean
      get() = opcode == Opcodes.INVOKESTATIC || opcode == Opcodes.H_INVOKESTATIC

    val isVirtual: Boolean
      get() =
        opcode == Opcodes.INVOKEVIRTUAL ||
          opcode == Opcodes.INVOKEINTERFACE ||
          opcode == Opcodes.H_INVOKEVIRTUAL ||
          opcode == Opcodes.H_INVOKEINTERFACE
  }

  companion object {
    /** Reads the summary of the class [bytes]. */
    fun read(bytes: ByteArray): ClassSummary {
      val visitor = SummaryClassVisitor()
      ClassReader(bytes).accept(visitor, ClassReader.SKIP_FRAMES)
      return visitor.toSummary()
    }

    /**
     * The internal names of the classes [internalName] refers to: itself for the internal name of a class, like an instruction owner, or
     * the element class of an array descriptor, like `[Lcom/example/Card;`.
     */
    internal fun classesOfInternalName(internalName: String, out: MutableCollection<String>) {
      if (internalName.startsWith("[")) classesOfDescriptor(internalName, out) else if (internalName.isNotEmpty()) out.add(internalName)
    }

    /** The internal names of the classes [descriptor] (a field or method descriptor) refers to: none for a primitive type, like `I`. */
    internal fun classesOfDescriptor(descriptor: String, out: MutableCollection<String>) {
      if (descriptor.isEmpty()) return
      try {
        val type = if (descriptor.startsWith("(")) Type.getMethodType(descriptor) else Type.getType(descriptor)
        classesOfType(type, out)
      } catch (_: RuntimeException) {
        return
      }
    }

    /** The internal names of the classes [type] refers to: none for a primitive type, like `Int::class` in an annotation. */
    internal fun classesOfType(type: Type, out: MutableCollection<String>) {
      when (type.sort) {
        Type.OBJECT -> out.add(type.internalName)
        Type.ARRAY -> classesOfType(type.elementType, out)
        Type.METHOD -> {
          type.argumentTypes.forEach { classesOfType(it, out) }
          classesOfType(type.returnType, out)
        }
      }
    }
  }
}

private class SummaryClassVisitor : ClassVisitor(Opcodes.ASM9) {
  private var superName: String? = null
  private val interfaces = mutableListOf<String>()
  private var outerClass: String? = null
  private val annotationTypes = LinkedHashSet<String>()
  private val inlinedClasses = LinkedHashSet<String>()
  private var isLambda = false
  private val methods = LinkedHashMap<String, ClassSummary.MethodSummary>()
  private var className: String = ""

  override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
    className = name
    this.superName = superName
    interfaces?.let { this.interfaces.addAll(it) }
    isLambda = isKotlinCallable(superName, interfaces)
  }

  override fun visitSource(source: String?, debug: String?) {
    if (debug != null) parseSmapInlinedClasses(debug, inlinedClasses)
  }

  override fun visitOuterClass(owner: String, name: String?, descriptor: String?) {
    outerClass = owner
  }

  override fun visitInnerClass(name: String, outerName: String?, innerName: String?, access: Int) {
    // Only the InnerClasses entry of this class itself tells where it is declared.
    if (name == className && outerName != null && outerClass == null) outerClass = outerName
  }

  override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor = collectAnnotation(descriptor, annotationTypes)

  override fun visitTypeAnnotation(typeRef: Int, typePath: TypePath?, descriptor: String, visible: Boolean): AnnotationVisitor =
    collectAnnotation(descriptor, annotationTypes)

  override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor =
    object : FieldVisitor(Opcodes.ASM9) {
      override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor = collectAnnotation(descriptor, annotationTypes)

      override fun visitTypeAnnotation(typeRef: Int, typePath: TypePath?, descriptor: String, visible: Boolean): AnnotationVisitor =
        collectAnnotation(descriptor, annotationTypes)
    }

  override fun visitMethod(
    access: Int,
    name: String,
    descriptor: String,
    signature: String?,
    exceptions: Array<out String>?,
  ): MethodVisitor {
    val methodAnnotationTypes = LinkedHashSet<String>()
    val types = LinkedHashSet<String>()
    val instantiated = LinkedHashSet<String>()
    val calls = LinkedHashSet<ClassSummary.MethodRef>()
    var hasCode = false
    return object : MethodVisitor(Opcodes.ASM9) {
      override fun visitCode() {
        hasCode = true
      }

      override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor =
        collectAnnotation(descriptor, methodAnnotationTypes)

      override fun visitParameterAnnotation(parameter: Int, descriptor: String, visible: Boolean): AnnotationVisitor =
        collectAnnotation(descriptor, methodAnnotationTypes)

      override fun visitTypeAnnotation(typeRef: Int, typePath: TypePath?, descriptor: String, visible: Boolean): AnnotationVisitor =
        collectAnnotation(descriptor, methodAnnotationTypes)

      // The default values of the methods of an annotation class are values of the annotation, like the values of its annotations.
      override fun visitAnnotationDefault(): AnnotationVisitor = AnnotationTypesVisitor(annotationTypes)

      override fun visitTypeInsn(opcode: Int, type: String) {
        ClassSummary.classesOfInternalName(type, types)
        if (opcode == Opcodes.NEW) instantiated.add(type)
      }

      override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
        ClassSummary.classesOfInternalName(owner, types)
      }

      override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
        ClassSummary.classesOfInternalName(owner, types)
        if (!owner.startsWith("[")) calls.add(ClassSummary.MethodRef(opcode, owner, name, descriptor))
      }

      override fun visitInvokeDynamicInsn(
        name: String,
        descriptor: String,
        bootstrapMethodHandle: Handle,
        vararg bootstrapMethodArguments: Any?,
      ) {
        visitBootstrapHandle(bootstrapMethodHandle)
        // The interface of a lambda, like a project `fun interface`.
        ClassSummary.classesOfDescriptor(descriptor, types)
        bootstrapMethodArguments.forEach(::visitConstant)
      }

      override fun visitLdcInsn(value: Any?) {
        visitConstant(value)
      }

      /** Records what a constant refers to: a class literal, a method handle, or a dynamic constant and its bootstrap method. */
      private fun visitConstant(value: Any?) {
        when (value) {
          is Type -> ClassSummary.classesOfType(value, types)
          is Handle -> visitHandle(value)
          is ConstantDynamic -> {
            ClassSummary.classesOfDescriptor(value.descriptor, types)
            visitBootstrapHandle(value.bootstrapMethod)
            for (i in 0 until value.bootstrapMethodArgumentCount) visitConstant(value.getBootstrapMethodArgument(i))
          }
        }
      }

      private fun visitBootstrapHandle(handle: Handle) {
        if (handle.owner.startsWith(JAVA_LANG_INVOKE_PREFIX)) {
          ClassSummary.classesOfInternalName(handle.owner, types)
        } else {
          visitHandle(handle)
        }
      }

      private fun visitHandle(handle: Handle) {
        ClassSummary.classesOfInternalName(handle.owner, types)
        // Field handles (`H_GETFIELD` to `H_PUTSTATIC`) and methods of arrays, like `clone`, are not calls of project methods.
        if (handle.tag >= Opcodes.H_INVOKEVIRTUAL && !handle.owner.startsWith("[")) {
          calls.add(ClassSummary.MethodRef(handle.tag, handle.owner, handle.name, handle.desc))
        }
        // A constructor reference, like `lazy(::BrandPalette)`, instantiates its class without a NEW instruction.
        if (handle.tag == Opcodes.H_NEWINVOKESPECIAL) instantiated.add(handle.owner)
      }

      override fun visitMultiANewArrayInsn(descriptor: String, numDimensions: Int) {
        ClassSummary.classesOfDescriptor(descriptor, types)
      }

      // The exception classes a method catches, which may only appear in its exception table. ASM passes their internal names.
      override fun visitTryCatchBlock(start: Label, end: Label, handler: Label, type: String?) {
        if (type != null) ClassSummary.classesOfInternalName(type, types)
      }

      override fun visitEnd() {
        // Most methods use no classes: share the empty collections across the summaries of all the cached classes.
        methods[name + descriptor] =
          ClassSummary.MethodSummary(
            access,
            name,
            descriptor,
            hasCode,
            methodAnnotationTypes.ifEmpty { emptySet() },
            types.ifEmpty { emptySet() },
            instantiated.ifEmpty { emptySet() },
            calls.ifEmpty { emptySet() },
          )
      }
    }
  }

  fun toSummary() =
    ClassSummary(
      superName,
      interfaces.ifEmpty { emptyList() },
      outerClass,
      annotationTypes.ifEmpty { emptySet() },
      inlinedClasses.ifEmpty { emptySet() },
      isLambda,
      methods.ifEmpty { emptyMap() },
    )

  private fun collectAnnotation(descriptor: String, out: MutableSet<String>): AnnotationVisitor {
    ClassSummary.classesOfDescriptor(descriptor, out)
    return AnnotationTypesVisitor(out)
  }

  companion object {
    private const val JAVA_LANG_INVOKE_PREFIX = "java/lang/invoke/"
    private const val KOTLIN_LAMBDA = "kotlin/jvm/internal/Lambda"
    private const val KOTLIN_PROPERTY_REFERENCE_PREFIX = "kotlin/jvm/internal/PropertyReference"
    private const val KOTLIN_MUTABLE_PROPERTY_REFERENCE_PREFIX = "kotlin/jvm/internal/MutablePropertyReference"
    private const val KOTLIN_FUNCTION_PREFIX = "kotlin/jvm/functions/Function"
    private const val KOTLIN_FUNCTION_ADAPTER = "kotlin/jvm/internal/FunctionAdapter"

    private fun isKotlinCallable(superName: String?, interfaces: Array<out String>?): Boolean =
      superName == KOTLIN_LAMBDA ||
        superName?.startsWith(KOTLIN_PROPERTY_REFERENCE_PREFIX) == true ||
        superName?.startsWith(KOTLIN_MUTABLE_PROPERTY_REFERENCE_PREFIX) == true ||
        interfaces.orEmpty().any { it.startsWith(KOTLIN_FUNCTION_PREFIX) || it == KOTLIN_FUNCTION_ADAPTER }
  }
}

/** Collects the classes the values of an annotation refer to: class literals, enum constants and nested annotations. */
private class AnnotationTypesVisitor(private val out: MutableSet<String>) : AnnotationVisitor(Opcodes.ASM9) {
  override fun visit(name: String?, value: Any?) {
    if (value is Type) ClassSummary.classesOfType(value, out)
  }

  override fun visitEnum(name: String?, descriptor: String, value: String?) {
    ClassSummary.classesOfDescriptor(descriptor, out)
  }

  override fun visitAnnotation(name: String?, descriptor: String): AnnotationVisitor {
    ClassSummary.classesOfDescriptor(descriptor, out)
    return this
  }

  override fun visitArray(name: String?): AnnotationVisitor = this
}

/**
 * Parses the `*F` section of the JSR-45 SMAP that `kotlinc` writes in the `SourceDebugExtension` of a class, which lists the files whose
 * `inline` functions were inlined in the class, each followed by the class that declares them:
 * ```text
 * *S Kotlin
 * *F
 * + 1 Card.kt
 * com/example/CardKt
 * + 2 Tokens.kt
 * com/example/TokensKt
 * *L
 * ```
 */
internal fun parseSmapInlinedClasses(smap: String, out: MutableSet<String>) {
  val lines = smap.lines()
  var inFileSection = false
  var i = 0
  while (i < lines.size) {
    val line = lines[i].trim()
    when {
      line == "*F" -> inFileSection = true
      inFileSection && line.startsWith("*") -> inFileSection = false
      inFileSection && line.startsWith("+ ") -> {
        val path = lines.getOrNull(i + 1)?.trim().orEmpty()
        if (path.isNotEmpty() && !path.startsWith("*") && !path.startsWith("+")) {
          out.add(path.replace('\\', '/').removeSuffix(".kt"))
          i++
        }
      }
    }
    i++
  }
}

/** Remembers the [ClassSummary] of class files by digest. Bounded to [maxEntries] entries. */
internal class ClassSummaryCache(private val maxEntries: Int = 20_000) {
  private val summaries =
    object : LinkedHashMap<String, ClassSummary>(16, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ClassSummary>?): Boolean = size > maxEntries
    }

  /** The summary of [classFile], or `null` if it cannot be read or parsed. */
  fun summaryOf(classFile: ProjectClassFiles.ResolvedClass): ClassSummary? {
    val digest = classFile.digest ?: return null
    synchronized(summaries) { summaries[digest] }
      ?.let {
        return it
      }
    val bytes = classFile.bytes ?: return null
    val summary =
      try {
        ClassSummary.read(bytes)
      } catch (_: RuntimeException) {
        return null
      }
    synchronized(summaries) { summaries[digest] = summary }
    return summary
  }

  fun clear() {
    synchronized(summaries) { summaries.clear() }
  }
}
