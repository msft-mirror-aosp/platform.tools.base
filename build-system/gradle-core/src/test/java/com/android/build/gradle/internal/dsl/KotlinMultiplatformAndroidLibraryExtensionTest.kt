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

package com.android.build.gradle.internal.dsl

import com.android.build.api.dsl.Lint
import com.android.build.gradle.internal.dsl.decorator.androidPluginDslDecorator
import com.android.build.gradle.internal.fixtures.FakeObjectFactory
import com.android.build.gradle.internal.services.createDslServices
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Assert.assertThrows
import org.junit.Test

class KotlinMultiplatformAndroidLibraryExtensionTest {

  private val dslServices = createDslServices()

  private fun createExtension(lintProvider: () -> Lint?): KotlinMultiplatformAndroidLibraryExtensionImpl {
    val decoratedClass = androidPluginDslDecorator.decorate(KotlinMultiplatformAndroidLibraryExtensionImpl::class.java)
    return dslServices.newInstance(
      decoratedClass,
      dslServices,
      FakeObjectFactory.factory,
      { _: KotlinMultiplatformAndroidCompilationBuilderImpl -> },
      lintProvider,
    )
  }

  @Test
  fun `deprecated lint wires through KmpForwardingLint and tracks access`() {
    val topLevelLint = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    val topLevelConfig = File("buildSrc/lint/lint.xml")
    topLevelLint.abortOnError = false
    topLevelLint.disable += "TopLevelIssue"
    topLevelLint.lintConfig = topLevelConfig
    val extension = createExtension { topLevelLint }

    assertThat(extension.deprecatedLintAccessed).isFalse()
    assertThat(extension.lint.lintConfig).isNull()
    assertThat(extension.deprecatedLintAccessed).isTrue()

    extension.lint {
      disable += "NewApi"
      targetSdk = 31
    }
    extension.lint.enable += "ByteOrderMark"
    extension.lint.lintConfig = topLevelConfig

    assertThat(extension.lint.lintConfig).isEqualTo(topLevelConfig)
    assertThat(topLevelLint.disable).containsExactly("TopLevelIssue", "NewApi")
    assertThat(topLevelLint.enable).containsExactly("ByteOrderMark")
    assertThat(topLevelLint.targetSdk).isEqualTo(31)
    assertThat(topLevelLint.abortOnError).isFalse()
    assertThat(topLevelLint.lintConfig).isEqualTo(topLevelConfig)
  }

  @Test
  fun `deprecated lint replays queued mutations via applyPendingLintActions`() {
    var topLevelLint: Lint? = null
    val extension = createExtension { topLevelLint }

    extension.lint {
      disable += "NewApi"
      targetSdk { version = release(31) }
    }
    extension.lint.enable += "ByteOrderMark"
    extension.lint.warningsAsErrors = true
    extension.lint.disable.remove("NewApi")
    extension.lint.disable += "MissingPermission"

    assertThat(extension.deprecatedLintAccessed).isTrue()

    val createdLint = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    createdLint.abortOnError = false
    topLevelLint = createdLint
    extension.applyPendingLintActions(createdLint)

    assertThat(createdLint.disable).containsExactly("MissingPermission")
    assertThat(createdLint.enable).containsExactly("ByteOrderMark")
    assertThat(createdLint.targetSdk).isEqualTo(31)
    assertThat(createdLint.warningsAsErrors).isTrue()
    assertThat(createdLint.abortOnError).isFalse()

    // Calling applyPendingLintActions again should be a no-op
    createdLint.disable.clear()
    extension.applyPendingLintActions(createdLint)
    assertThat(createdLint.disable).isEmpty()

    // Subsequent mutations write through immediately
    extension.lint.disable += "ObsoleteSdkInt"
    assertThat(createdLint.disable).containsExactly("ObsoleteSdkInt")
  }

  @Test
  fun `lockLint prevents post-lock mutations even if lint was not previously accessed`() {
    val topLevelLint = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    val extension = createExtension { topLevelLint }

    extension.lockLint()
    val exception = assertThrows(AgpDslLockedException::class.java) { extension.lint.abortOnError = false }
    assertThat(exception)
      .hasMessageThat()
      .isEqualTo(
        "It is too late to set abortOnError\n" +
          "It has already been read to configure this project.\n" +
          "Consider either moving this call to be during evaluation,\n" +
          "or using the variant API."
      )
    assertThat(topLevelLint.abortOnError).isTrue()
  }
}
