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

import com.android.build.gradle.integration.common.fixture.project.plugins.GenericCallback
import com.android.build.gradle.integration.common.fixture.project.plugins.PluginCallback
import com.google.common.truth.Truth.assertThat
import java.util.zip.ZipFile
import org.gradle.api.Project
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginCallbackValidationTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  @Test
  fun topLevelCallbackIsAccepted() {
    val entries = addCallback(TopLevelValidationTestCallback::class.java)

    assertThat(entries).contains("com/android/build/gradle/integration/common/fixture/project/builder/TopLevelValidationTestCallback.class")
  }

  @Test
  fun nestedCallbackIsAccepted() {
    val entries = addCallback(NestedCallback::class.java)

    assertThat(entries)
      .contains("com/android/build/gradle/integration/common/fixture/project/builder/PluginCallbackValidationTest\$NestedCallback.class")
    // the test class itself must not be copied to the build logic jar
    assertThat(entries)
      .doesNotContain("com/android/build/gradle/integration/common/fixture/project/builder/PluginCallbackValidationTest.class")
  }

  @Test
  fun callbackUsingNonTestHelperIsAccepted() {
    val entries = addCallback(CallbackUsingHelper::class.java)

    assertThat(entries).contains("com/android/build/gradle/integration/common/fixture/project/builder/ValidationTestCallbackHelper.class")
  }

  @Test
  fun innerCallbackIsRejected() {
    assertInvalid(
      InnerCallback::class.java,
      "it is an inner class that captures an instance of '${PluginCallbackValidationTest::class.java.name}'",
    )
  }

  @Test
  fun callbackDeclaredInTestMethodIsRejected() {
    class LocalCallback : GenericCallback {
      override fun handleProject(project: Project) {}
    }

    assertInvalid(LocalCallback::class.java, "it is a local class declared inside a function or a lambda (for instance a test method)")
  }

  @Test
  fun anonymousCallbackIsRejected() {
    val callback =
      object : GenericCallback {
        override fun handleProject(project: Project) {}
      }

    assertInvalid(callback.javaClass, "it is an anonymous class")
  }

  @Test
  fun objectCallbackIsRejected() {
    assertInvalid(ObjectCallback::class.java, "it is a Kotlin object")
  }

  @Test
  fun callbackWithConstructorParameterIsRejected() {
    assertInvalid(CallbackWithParameter::class.java, "it does not have a public no-arg constructor")
  }

  @Test
  fun privateCallbackIsRejected() {
    assertInvalid(PrivateCallback::class.java, "it is not public")
  }

  @Test
  fun testClassCallbackIsRejected() {
    assertInvalid(CallbackWithRule::class.java, "it is a test class")
  }

  @Test
  fun interfaceCallbackIsRejected() {
    assertInvalid(GenericCallback::class.java, "it is an interface")
  }

  @Test
  fun abstractCallbackIsRejected() {
    assertInvalid(AbstractCallback::class.java, "it is abstract")
  }

  @Test
  fun callbackReferencingTestClassIsRejected() {
    val exception = assertThrows(IllegalArgumentException::class.java) { addCallback(CallbackUsingTestCompanion::class.java) }

    assertThat(exception)
      .hasMessageThat()
      .startsWith(
        "Invalid plugin callback '${CallbackUsingTestCompanion::class.java.name}': " +
          "it references test class '${PluginCallbackValidationTest::class.java.name}'"
      )
  }

  @Test
  fun callbackReferencingTestClassIndirectlyIsRejected() {
    val exception = assertThrows(IllegalArgumentException::class.java) { addCallback(CallbackUsingHelperUsingTestClass::class.java) }

    assertThat(exception)
      .hasMessageThat()
      .startsWith(
        "Invalid plugin callback '${CallbackUsingHelperUsingTestClass::class.java.name}': " +
          "it references test class '${PluginCallbackValidationTest::class.java.name}'"
      )
  }

  private fun addCallback(callbackClass: Class<out PluginCallback>): List<String> {
    val jar = temporaryFolder.root.toPath().resolve("build-logic.jar")
    CustomBuildLogicHandler(jar).use { it.addCallback(callbackClass) }
    return ZipFile(jar.toFile()).use { zip -> zip.entries().toList().map { it.name } }
  }

  private fun assertInvalid(callbackClass: Class<out PluginCallback>, expectedProblem: String) {
    val exception = assertThrows(IllegalArgumentException::class.java) { addCallback(callbackClass) }

    assertThat(exception).hasMessageThat().startsWith("Invalid plugin callback '${callbackClass.name}': $expectedProblem.")
  }

  class NestedCallback : GenericCallback {
    override fun handleProject(project: Project) {}
  }

  class CallbackUsingHelper : GenericCallback {
    override fun handleProject(project: Project) {
      ValidationTestCallbackHelper.configure(project)
    }
  }

  inner class InnerCallback : GenericCallback {
    override fun handleProject(project: Project) {}
  }

  object ObjectCallback : GenericCallback {
    override fun handleProject(project: Project) {}
  }

  class CallbackWithParameter(private val name: String) : GenericCallback {
    override fun handleProject(project: Project) {
      project.logger.lifecycle(name)
    }
  }

  private class PrivateCallback : GenericCallback {
    override fun handleProject(project: Project) {}
  }

  abstract class AbstractCallback : GenericCallback

  /** A callback that is also a test class, as it has a JUnit rule. */
  class CallbackWithRule : GenericCallback {
    @get:Rule val temporaryFolder = TemporaryFolder()

    override fun handleProject(project: Project) {}
  }

  class CallbackUsingTestCompanion : GenericCallback {
    override fun handleProject(project: Project) {
      project.logger.lifecycle(sharedState)
    }
  }

  class CallbackUsingHelperUsingTestClass : GenericCallback {
    override fun handleProject(project: Project) {
      ValidationTestHelperUsingTestClass.configure(project)
    }
  }

  companion object {
    var sharedState = "set by the test"
  }
}

class TopLevelValidationTestCallback : GenericCallback {
  override fun handleProject(project: Project) {}
}

private object ValidationTestCallbackHelper {
  fun configure(project: Project) {
    project.logger.lifecycle("configured")
  }
}

private object ValidationTestHelperUsingTestClass {
  fun configure(project: Project) {
    project.logger.lifecycle(PluginCallbackValidationTest.sharedState)
  }
}
