/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.build.gradle.integration.application

import com.android.build.gradle.integration.common.fixture.GradleTestProject
import com.android.build.gradle.integration.common.truth.TruthHelper.assertThatApk
import com.android.build.gradle.internal.scope.InternalArtifactType
import com.android.build.gradle.options.BooleanOption
import com.android.testutils.TestUtils
import com.android.testutils.truth.PathSubject.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

// Regression test for b/363031540
@RunWith(Parameterized::class)
class BuildConfigBytecodeCompilationTest(private val enableBuildConfigAsBytecode: Boolean) {

  companion object {
    @JvmStatic @Parameterized.Parameters(name = "enableBuildConfigAsBytecode={0}") fun data() = listOf(true, false)
  }

  @get:Rule
  val project =
    GradleTestProject.builder()
      .fromTestProject("buildConfigBytecode")
      .addGradleProperties("org.gradle.java.installations.auto-detect=false")
      .addGradleProperties("org.gradle.java.installations.paths=${TestUtils.getJava21Jdk().toString().replace("\\", "/")}")
      .create()

  @Test
  fun testBuildConfigCompilation() {
    executor()
      .run(
        ":app:compileDebugUnitTestJavaWithJavac",
        ":app:compileDebugUnitTestKotlin",
        ":app:compileDebugAndroidTestJavaWithJavac",
        ":app:compileDebugAndroidTestKotlin",
      )
  }

  @Test
  fun testBuildConfigCompilationWithVariantApiField() {
    val app = project.getSubproject("app")
    app.buildFile.appendText(
      "\n" +
        """
        androidComponents {
            onVariants(selector().all()) { variant ->
                variant.buildConfigFields.put("FOO", new com.android.build.api.variant.BuildConfigField("String", "\"foo\"", null))
            }
        }
        """
          .trimIndent()
    )

    executor()
      .run(
        ":app:compileDebugUnitTestJavaWithJavac",
        ":app:compileDebugUnitTestKotlin",
        ":app:compileDebugAndroidTestJavaWithJavac",
        ":app:compileDebugAndroidTestKotlin",
      )

    // The field makes the main BuildConfig fall back to Java source.
    assertThat(app.file("build/generated/source/buildConfig/debug/com/example/app/BuildConfig.java")).contains("FOO")
    assertThat(
        app.getIntermediateFile(
          InternalArtifactType.COMPILE_BUILD_CONFIG_JAR.getFolderName(),
          "debug/generateDebugBuildConfig/BuildConfig.jar",
        )
      )
      .doesNotExist()
  }

  @Test
  fun testBuildConfigIsPackaged() {
    executor().run(":app:assembleDebug", ":app:assembleDebugAndroidTest")

    val app = project.getSubproject("app")
    if (enableBuildConfigAsBytecode) {
      // The bytecode BuildConfig is only added to the compile classpath, so it is not packaged.
      assertThatApk(app.getApk(GradleTestProject.ApkType.DEBUG)).doesNotContainClass("Lcom/example/app/BuildConfig;")
      assertThatApk(app.getApk(GradleTestProject.ApkType.ANDROIDTEST_DEBUG)).doesNotContainClass("Lcom/example/app/test/BuildConfig;")
    } else {
      assertThatApk(app.getApk(GradleTestProject.ApkType.DEBUG)).containsClass("Lcom/example/app/BuildConfig;")
      assertThatApk(app.getApk(GradleTestProject.ApkType.ANDROIDTEST_DEBUG)).containsClass("Lcom/example/app/test/BuildConfig;")
    }
  }

  private fun executor() = project.executor().with(BooleanOption.ENABLE_BUILD_CONFIG_AS_BYTECODE, enableBuildConfigAsBytecode)
}
