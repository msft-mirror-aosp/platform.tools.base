/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.build.gradle.integration.kotlin

import com.android.build.gradle.integration.common.fixture.project.ApkSelector
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.AndroidProjectDefinition.Companion.DEFAULT_LIB_PATH
import com.android.build.gradle.integration.common.fixture.project.builder.KgpTestLayer
import com.android.build.gradle.integration.common.fixture.project.builder.PluginType
import com.android.build.gradle.integration.common.fixture.project.prebuilts.HelloWorldAndroid
import com.android.build.gradle.options.BooleanOption
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.junit.Rule
import org.junit.Test

/** Tests built-in Kotlin when the user applies the `com.android.built-in-kotlin` plugin. */
class BuiltInKotlinPluginTest {

  @get:Rule
  val rule = GradleRule.from {
    androidApplication {
      @Suppress("DEPRECATION") applyPlugin(PluginType.ANDROID_BUILT_IN_KOTLIN)

      HelloWorldAndroid.setupKotlin(files)
    }
    gradleProperties {
      add(BooleanOption.BUILT_IN_KOTLIN, false)
      add(BooleanOption.USE_NEW_DSL, false)
    }
  }

  @Test
  fun `test compile Kotlin sources`() {
    val build = rule.configure().disableBrokenBuiltInKotlinOptOutChecks().disableBrokenNewDslOptOutChecks().build
    build.executor.run(":app:compileDebugKotlin").assertOutputDoesNotContain("com.android.experimental.built-in-kotlin")
  }

  @Test
  fun `fail when built-in Kotlin plugin is applied before kotlin-android plugin`() {
    val build = rule.build { androidApplication { @Suppress("DEPRECATION") applyPlugin(PluginType.KOTLIN_ANDROID) } }

    val result = build.executor.expectFailure().run(":app:compileDebugKotlin")

    // In KGP 2.2.10 (MINIMUM), KotlinBasePluginWrapper.apply() registers the 'kotlin' extension
    // synchronously before Gradle fires AGP's pluginManager.withPlugin("org.jetbrains.kotlin.android")
    // callback, so Gradle fails immediately with the duplicate 'kotlin' extension error.
    if (KgpTestLayer.fromSystemProperty() == KgpTestLayer.MINIMUM) {
      result.assertErrorContains("Cannot add extension with name 'kotlin', as there is an extension already registered with that name.")
    } else {
      result.assertErrorContains("The 'org.jetbrains.kotlin.android' plugin is no longer required for Kotlin support since AGP 9.0.")
    }
  }

  @Test
  fun `fail when built-in Kotlin plugin is applied after kotlin-android plugin`() {
    val build = rule.build { androidApplication { @Suppress("DEPRECATION") applyPlugin(PluginType.KOTLIN_ANDROID, applyFirst = true) } }

    val result = build.executor.expectFailure().run(":app:compileDebugKotlin")

    if (KgpTestLayer.fromSystemProperty() == KgpTestLayer.LATEST) {
      result.assertErrorContains(
        "The 'org.jetbrains.kotlin.android' plugin in project ':app' is no longer required for Kotlin support since AGP 9.0."
      )
    } else {
      result.assertErrorContains("The 'org.jetbrains.kotlin.android' plugin is no longer required for Kotlin support since AGP 9.0.")
    }
  }

  @Test
  fun testBuiltInKotlinSupportAndKagpUsedInDifferentModules() {
    val build = rule.build {
      androidLibrary {
        @Suppress("DEPRECATION") applyPlugin(PluginType.KOTLIN_ANDROID)
        kotlin { compilerOptions.jvmTarget.set(JvmTarget.JVM_11) }
        files.add(
          "src/main/java/LibFoo.kt",
          // language=kotlin
          """
          package com.foo.library
          class LibFoo
          """
            .trimIndent(),
        )
      }
      androidApplication {
        dependencies { api(project(DEFAULT_LIB_PATH)) }

        files.add(
          "src/main/kotlin/AppFoo.kt",
          // language=kotlin
          """
          package com.foo.application
          val l = com.foo.library.LibFoo()
          """
            .trimIndent(),
        )
      }
      gradleProperties {
        add(BooleanOption.BUILT_IN_KOTLIN, false)
        add(BooleanOption.USE_NEW_DSL, false)
      }
    }

    build.executor.run(":app:assembleDebug")
    build.androidApplication().assertApk(ApkSelector.DEBUG) {
      classes()
        .containsAtLeast(
          "com/foo/application/AppFooKt",
          "com/foo/library/LibFoo",
          "pkg/name/app/R",
          "pkg/name/lib/R",
          "kotlin/",
          "org/intellij/",
          "org/jetbrains/",
        )
    }
  }
}
