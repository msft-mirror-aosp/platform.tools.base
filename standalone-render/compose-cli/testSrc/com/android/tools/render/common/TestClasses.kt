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

import java.io.File
import java.util.concurrent.atomic.AtomicLong
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type

/**
 * Builds the bytecode of a class for tests with ASM, so that tests can write the classes `kotlinc` would emit for small Kotlin files. The
 * classes are only read by ASM, never loaded, so they have no stack map frames and their methods only need to contain the instructions a
 * test looks at. Each method describes the Kotlin it stands for.
 */
internal class TestClass(val name: String) {
  var superName: String = "java/lang/Object"
  val interfaces = mutableListOf<String>()
  /** Internal names of the annotation classes of the class (`CLASS` retention, like Compose's `@Preview`). */
  val annotations = mutableListOf<String>()
  /** The `SourceDebugExtension` of the class, for example a Kotlin SMAP. */
  var sourceDebug: String? = null
  /** A constant that changes the bytes of the class without changing what it refers to, like an edit of a string or of a line number. */
  var revision: String = "1"
  private val methods = mutableListOf<Method>()

  private class Method(
    val name: String,
    val descriptor: String,
    val access: Int,
    val abstract: Boolean,
    val annotations: List<String>,
    val parameterAnnotations: List<ParameterAnnotation>,
    val defaultClassValue: String?,
    val body: Body.() -> Unit,
  )

  /** An annotation of a method parameter, with a class value, like `@PreviewParameter(provider = UserProvider::class)`. */
  data class ParameterAnnotation(val annotation: String, val classValue: String? = null)

  /** Instructions of a method body. */
  class Body(private val mv: MethodVisitor) {
    /** Calls the static method [owner].[name], like a call to a top-level Kotlin function. */
    fun callStatic(owner: String, name: String, descriptor: String = "()V") {
      mv.visitMethodInsn(Opcodes.INVOKESTATIC, owner, name, descriptor, false)
    }

    /** Calls the virtual method [owner].[name] on `null`, like a call to a method of a Kotlin class. */
    fun callVirtual(owner: String, name: String, descriptor: String = "()V") {
      mv.visitInsn(Opcodes.ACONST_NULL)
      mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, owner, name, descriptor, false)
    }

    /** Calls the interface method [owner].[name] on `null`, like a call to a method of a Kotlin interface. */
    fun callInterface(owner: String, name: String, descriptor: String = "()V") {
      mv.visitInsn(Opcodes.ACONST_NULL)
      mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, owner, name, descriptor, true)
    }

    /** Reads the static field [owner].[field], like a read of a top-level Kotlin `val`. */
    fun getStatic(owner: String, field: String, descriptor: String = "Ljava/lang/Object;") {
      mv.visitFieldInsn(Opcodes.GETSTATIC, owner, field, descriptor)
      mv.visitInsn(Opcodes.POP)
    }

    /** Creates an instance of [type] with its no-argument constructor, like `Type()`. */
    fun newInstance(type: String) {
      mv.visitTypeInsn(Opcodes.NEW, type)
      mv.visitInsn(Opcodes.DUP)
      mv.visitMethodInsn(Opcodes.INVOKESPECIAL, type, "<init>", "()V", false)
      mv.visitInsn(Opcodes.POP)
    }

    /**
     * Creates a lambda of the functional interface [interfaceType] implemented by the static method [owner].[name] with `invokedynamic`,
     * like `{ ... }` in Kotlin 2.
     */
    fun indyLambda(owner: String, name: String, interfaceType: String = "kotlin/jvm/functions/Function0") {
      lambda(interfaceType, Handle(Opcodes.H_INVOKESTATIC, owner, name, "()Ljava/lang/Object;", false))
    }

    /** Creates a `Function0` that calls the no-argument constructor of [type] with `invokedynamic`, like `::Type` in Kotlin 2. */
    fun constructorReference(type: String) {
      lambda("kotlin/jvm/functions/Function0", Handle(Opcodes.H_NEWINVOKESPECIAL, type, "<init>", "()V", false))
    }

    private fun lambda(interfaceType: String, implementation: Handle) {
      val metafactory =
        Handle(
          Opcodes.H_INVOKESTATIC,
          "java/lang/invoke/LambdaMetafactory",
          "metafactory",
          "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;" +
            "Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;",
          false,
        )
      mv.visitInvokeDynamicInsn(
        "invoke",
        "()L$interfaceType;",
        metafactory,
        Type.getType("()Ljava/lang/Object;"),
        implementation,
        Type.getType("()Ljava/lang/Object;"),
      )
      mv.visitInsn(Opcodes.POP)
    }

    /** Loads the constant [value], like a `String` or an inlined `const val`. */
    fun ldc(value: Any) {
      mv.visitLdcInsn(value)
      mv.visitInsn(Opcodes.POP)
    }
  }

  /**
   * Adds a method; static by default, like the top-level functions of a Kotlin file. [abstract] omits the method body (requiring `static =
   * false`). [defaultClassValue] is the default value of a method of an annotation class, like `val theme: KClass<*> = DarkTheme::class`.
   */
  fun method(
    name: String,
    descriptor: String = "()V",
    static: Boolean = true,
    visibility: Int = Opcodes.ACC_PUBLIC,
    abstract: Boolean = false,
    annotations: List<String> = emptyList(),
    parameterAnnotations: List<ParameterAnnotation> = emptyList(),
    defaultClassValue: String? = null,
    body: Body.() -> Unit = {},
  ): TestClass {
    require(!abstract || !static) { "An abstract method cannot be static" }
    val access = visibility or (if (static) Opcodes.ACC_STATIC else 0) or (if (abstract) Opcodes.ACC_ABSTRACT else 0)
    methods.add(Method(name, descriptor, access, abstract, annotations, parameterAnnotations, defaultClassValue, body))
    return this
  }

  /** Adds the static initializer, which initializes the top-level properties of a Kotlin file, or the instance of an `object`. */
  fun clinit(body: Body.() -> Unit): TestClass = method("<clinit>", body = body)

  fun toBytes(): ByteArray {
    val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
    cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, name, null, superName, interfaces.toTypedArray())
    cw.visitSource(name.substringAfterLast('/').substringBefore('$').removeSuffix("Kt") + ".kt", sourceDebug)
    for (annotation in annotations) cw.visitAnnotation("L$annotation;", false).visitEnd()
    cw.visitField(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC, "revision", "Ljava/lang/String;", null, revision).visitEnd()
    for (method in methods) {
      val mv = cw.visitMethod(method.access, method.name, method.descriptor, null, null)
      for (annotation in method.annotations) mv.visitAnnotation("L$annotation;", false).visitEnd()
      for ((index, parameterAnnotation) in method.parameterAnnotations.withIndex()) {
        val av = mv.visitParameterAnnotation(index, "L${parameterAnnotation.annotation};", false)
        parameterAnnotation.classValue?.let { av.visit("provider", Type.getObjectType(it)) }
        av.visitEnd()
      }
      method.defaultClassValue?.let { value ->
        mv.visitAnnotationDefault().apply {
          visit(null, Type.getObjectType(value))
          visitEnd()
        }
      }
      if (!method.abstract) {
        mv.visitCode()
        Body(mv).apply(method.body)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(0, 0)
      }
      mv.visitEnd()
    }
    cw.visitEnd()
    return cw.toByteArray()
  }

  /**
   * Writes the class file under the class directory [root], with a modification time later than the one of the previously written class
   * files but earlier than now, so that each write changes the modification time whatever the precision of the clock of the file system.
   */
  fun writeTo(root: File): File =
    File(root, "$name.class").apply {
      parentFile.mkdirs()
      writeBytes(toBytes())
      setLastModified(nextModificationTime.getAndAdd(1_000))
    }

  private companion object {
    val nextModificationTime = AtomicLong(System.currentTimeMillis() - 3_600_000)
  }
}

/** Writes the class files of [classes] under the class directory [root]. */
internal fun writeClasses(root: File, vararg classes: TestClass) {
  classes.forEach { it.writeTo(root) }
}
