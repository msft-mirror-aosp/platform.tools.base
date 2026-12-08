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

package com.android.build.gradle.integration.common.fixture.project.builder

import com.android.build.gradle.integration.common.fixture.project.plugins.PluginCallback
import com.android.build.gradle.internal.instrumentation.ASM_API_VERSION
import java.lang.reflect.Modifier
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor

private const val CALLBACK_REQUIREMENTS =
  "Plugin callbacks are instantiated and run inside the Gradle build of the test project, in a separate process, not in the test JVM. " +
    "They must be public top-level classes or nested (non-inner) classes with a public no-arg constructor, " +
    "and they cannot access the test class or share state with it."

/** Descriptors of the annotations that mark a class as a test class, which is not available in the Gradle build of the test project. */
private val TEST_ANNOTATION_DESCRIPTORS =
  setOf(
    "Lorg/junit/Test;",
    "Lorg/junit/Rule;",
    "Lorg/junit/ClassRule;",
    "Lorg/junit/jupiter/api/Test;",
    "Lorg/junit/jupiter/params/ParameterizedTest;",
    "Lorg/junit/jupiter/api/extension/RegisterExtension;",
  )

/**
 * Validates that [callbackClass] can be used as a [GradleProjectDefinition.pluginCallbacks] entry.
 *
 * The callback is copied to a jar that is added to the build classpath of the test project, and instantiated from there via its public
 * no-arg constructor (it is also instantiated by the fixture to query its properties). Therefore, it must be public, and it cannot be an
 * inner or anonymous class, or a Kotlin object. Local classes (e.g. declared in a test method) are rejected even when they don't capture
 * anything, as they make it easy to accidentally capture state from the test.
 */
internal fun validatePluginCallbackClass(callbackClass: Class<out PluginCallback>) {
  val problem =
    when {
      callbackClass.isInterface -> "it is an interface"
      Modifier.isAbstract(callbackClass.modifiers) -> "it is abstract"
      callbackClass.isAnonymousClass -> "it is an anonymous class"
      callbackClass.isLocalClass -> "it is a local class declared inside a function or a lambda (for instance a test method)"
      callbackClass.isTestClass() -> "it is a test class"
      callbackClass.isMemberClass && !Modifier.isStatic(callbackClass.modifiers) ->
        "it is an inner class that captures an instance of '${callbackClass.enclosingClass.name}'"
      !Modifier.isPublic(callbackClass.modifiers) -> "it is not public"
      callbackClass.constructors.none { it.parameterCount == 0 } ->
        if (callbackClass.isKotlinObject()) "it is a Kotlin object" else "it does not have a public no-arg constructor"
      else -> return
    }

  throw IllegalArgumentException("Invalid plugin callback '${callbackClass.name}': $problem. $CALLBACK_REQUIREMENTS")
}

/**
 * Validates that [referencedClass], referenced by the bytecode of [referencingClass] while gathering the classes needed by the plugin
 * callback [callbackClass], is not a test class.
 *
 * Test classes depend on the test framework, which is not available in the Gradle build of the test project. Also, the callback runs in a
 * separate process, so any state set by the test (for instance in a companion object) would not be visible to the callback.
 *
 * @param referencedClassBytes the bytecode of [referencedClass]. It is inspected with ASM rather than reflection, to avoid resolving the
 *   types used in the signatures of its members.
 */
internal fun validatePluginCallbackReference(
  callbackClass: Class<*>,
  referencingClass: Class<*>,
  referencedClass: Class<*>,
  referencedClassBytes: ByteArray?,
) {
  if (referencedClassBytes == null || !isTestClass(referencedClassBytes)) return

  throw IllegalArgumentException(
    "Invalid plugin callback '${callbackClass.name}': it references test class '${referencedClass.name}' " +
      "(from '${referencingClass.name}'), for instance by using one of its methods or companion object members. " +
      "$CALLBACK_REQUIREMENTS Move the shared code to a separate class or object, or into the callback itself."
  )
}

private fun Class<*>.isTestClass(): Boolean {
  val classBytes = classLoader?.getResource(name.replace('.', '/') + ".class")?.readBytes() ?: return false
  return isTestClass(classBytes)
}

private fun Class<*>.isKotlinObject(): Boolean {
  val instanceField = runCatching { getDeclaredField("INSTANCE") }.getOrNull() ?: return false
  return Modifier.isStatic(instanceField.modifiers) && instanceField.type == this
}

/**
 * Returns whether the class has test annotations on its methods or fields.
 *
 * Class annotations like `@RunWith` are not considered, as they are also used by test suites (e.g. `BazelIntegrationTestsSuite`) that are
 * referenced by the framework.
 */
private fun isTestClass(classBytes: ByteArray): Boolean {
  var isTestClass = false
  val annotationDetector =
    fun(descriptor: String?): AnnotationVisitor? {
      if (descriptor in TEST_ANNOTATION_DESCRIPTORS) isTestClass = true
      return null
    }

  ClassReader(classBytes)
    .accept(
      object : ClassVisitor(ASM_API_VERSION) {
        override fun visitMethod(
          access: Int,
          name: String?,
          descriptor: String?,
          signature: String?,
          exceptions: Array<out String>?,
        ): MethodVisitor =
          object : MethodVisitor(ASM_API_VERSION) {
            override fun visitAnnotation(descriptor: String?, visible: Boolean): AnnotationVisitor? = annotationDetector(descriptor)
          }

        override fun visitField(access: Int, name: String?, descriptor: String?, signature: String?, value: Any?): FieldVisitor =
          object : FieldVisitor(ASM_API_VERSION) {
            override fun visitAnnotation(descriptor: String?, visible: Boolean): AnnotationVisitor? = annotationDetector(descriptor)
          }
      },
      ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
    )

  return isTestClass
}
