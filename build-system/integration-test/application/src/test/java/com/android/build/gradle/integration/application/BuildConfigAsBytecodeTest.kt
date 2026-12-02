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

package com.android.build.gradle.integration.application

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.BuildConfigField
import com.android.build.gradle.integration.common.fixture.project.AndroidApplicationProject
import com.android.build.gradle.integration.common.fixture.project.GradleBuild
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.plugins.ApplicationComponentCallback
import com.android.build.gradle.integration.common.fixture.project.plugins.LegacyApplicationCallback
import com.android.build.gradle.integration.common.utils.getDebugVariant
import com.android.build.gradle.internal.dsl.BaseAppModuleExtension
import com.android.build.gradle.internal.scope.InternalArtifactType
import com.android.build.gradle.internal.scope.InternalMultipleArtifactType
import com.android.build.gradle.options.BooleanOption
import com.android.builder.model.v2.ide.SyncIssue
import com.android.testutils.truth.PathSubject.assertThat
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Path
import kotlin.io.path.readText
import org.gradle.api.Project
import org.junit.Rule
import org.junit.Test

/** Tests for BuildConfig generated as bytecode, and for its fallback to Java source when fields are added with the Variant API. */
class BuildConfigAsBytecodeTest {

  @get:Rule
  val rule = GradleRule.from {
    androidApplication {
      android { buildFeatures { buildConfig = true } }
      files {
        add(
          "src/main/java/pkg/name/app/UsesDebug.java",
          // language=java
          """
          package pkg.name.app;

          public class UsesDebug {
              public static boolean debug() {
                  return BuildConfig.DEBUG;
              }
          }
          """
            .trimIndent(),
        )
      }
    }
    gradleProperties { add(BooleanOption.ENABLE_BUILD_CONFIG_AS_BYTECODE, true) }
  }

  @Test
  fun variantApiFieldFallsBackToJavaSource() {
    val build = rule.build {
      androidApplication {
        pluginCallbacks += AddFieldCallback::class.java
        files { add(USES_FOO_PATH, USES_FOO_SOURCE) }
      }
    }

    build.executor.run("assembleDebug")

    val app = build.androidApplication()
    assertThat(app.buildConfigJava()).contains("FOO")
    assertThat(app.buildConfigJar()).doesNotExist()
    val mainArtifact =
      build.modelBuilder
        .ignoreSyncIssues(SyncIssue.SEVERITY_WARNING)
        .fetchModels(variantName = "debug")
        .container
        .getProject()
        .androidProject!!
        .getDebugVariant()
        .mainArtifact
    assertThat(mainArtifact.generatedClassPaths).doesNotContainKey("buildConfigGeneratedClasses")
    assertThat(mainArtifact.classesFolders).doesNotContain(app.buildConfigJar().toFile())
    assertThat(mainArtifact.generatedSourceFolders).contains(app.resolve("build/generated/source/buildConfig/debug").toFile())
  }

  @Test
  fun oldVariantApiFieldFallsBackToJavaSource() {
    checkOldVariantApiFieldFallsBackToJavaSource(OldVariantApiAddFieldCallback::class.java)
  }

  @Test
  fun oldVariantApiFieldAfterGetGenerateBuildConfigFallsBackToJavaSource() {
    checkOldVariantApiFieldFallsBackToJavaSource(OldVariantApiGetGenerateBuildConfigAndAddFieldCallback::class.java)
  }

  private fun checkOldVariantApiFieldFallsBackToJavaSource(callback: Class<out LegacyApplicationCallback>) {
    val build = rule.build {
      androidApplication {
        pluginCallbacks += callback
        files { add(USES_FOO_PATH, USES_FOO_SOURCE) }
      }
      gradleProperties { add(BooleanOption.USE_NEW_DSL, false) }
    }

    build.executor.run("assembleDebug")

    val app = build.androidApplication()
    assertThat(app.buildConfigJava()).contains("FOO")
    assertThat(app.buildConfigJar()).doesNotExist()
  }

  @Test
  fun configurationCacheKeepsJarWiring() {
    val build = rule.build
    checkConfigurationCacheKeepsTheWiring(build, "src/main/java/pkg/name/app/UsesDebug.java")

    val app = build.androidApplication()
    assertThat(app.buildConfigJar()).exists()
    assertThat(app.buildConfigJava()).doesNotExist()
  }

  @Test
  fun configurationCacheKeepsJavaSourceWiring() {
    val build = rule.build {
      androidApplication {
        pluginCallbacks += AddFieldCallback::class.java
        files { add(USES_FOO_PATH, USES_FOO_SOURCE) }
      }
    }
    checkConfigurationCacheKeepsTheWiring(build, USES_FOO_PATH)

    val app = build.androidApplication()
    assertThat(app.buildConfigJava()).contains("FOO")
    assertThat(app.buildConfigJar()).doesNotExist()
  }

  /** Builds twice to reuse the configuration cache entry, then changes [source], which uses BuildConfig, and builds again. */
  private fun checkConfigurationCacheKeepsTheWiring(build: GradleBuild, source: String) {
    build.executor.run("assembleDebug").assertConfigurationCacheMiss()
    build.executor.run("assembleDebug").assertConfigurationCacheHit()

    build.androidApplication().files.update(source).searchAndReplace("public class", "public final class")
    build.executor.run("assembleDebug").run {
      assertConfigurationCacheHit()
      assertThat(didWorkTasks).contains(":app:compileDebugJavaWithJavac")
    }
  }

  @Test
  fun lintModelIncludesBuildConfigJar() {
    val build = rule.build

    build.executor.run(":app:generateDebugLintReportModel")

    val lintModel =
      build
        .androidApplication()
        .resolve(InternalMultipleArtifactType.LINT_REPORT_LINT_MODEL)
        .resolve("debug/generateDebugLintReportModel/debug.xml")
    val classOutputs = Regex("""classOutputs="([^"]*)"""").find(lintModel.readText())!!.groupValues[1].split(File.pathSeparator)
    assertThat(classOutputs.map { it.replace(File.separatorChar, '/') })
      .contains("build/intermediates/compile_build_config_jar/debug/generateDebugBuildConfig/BuildConfig.jar")
  }

  @Test
  fun lateReadKeepsJarWiring() {
    val build = rule.build { androidApplication { pluginCallbacks += LateReadCallback::class.java } }

    build.executor.run("assembleDebug", "readDebugBuildConfigFields")

    val app = build.androidApplication()
    assertThat(app.buildConfigJar()).exists()
    assertThat(app.buildConfigJava()).doesNotExist()
  }

  /** Adds a BuildConfig field with the Variant API. */
  class AddFieldCallback : ApplicationComponentCallback {
    override fun handleExtension(project: Project, androidComponents: ApplicationAndroidComponentsExtension) {
      androidComponents.onVariants { variant -> variant.buildConfigFields!!.put("FOO", BuildConfigField("String", "\"foo\"", null)) }
    }
  }

  /** Adds a BuildConfig field with the old Variant API. */
  class OldVariantApiAddFieldCallback : LegacyApplicationCallback {
    override fun handleExtension(project: Project, extension: BaseAppModuleExtension) {
      extension.applicationVariants.all { variant -> variant.buildConfigField("String", "FOO", "\"foo\"") }
    }
  }

  /** Adds a BuildConfig field with the old Variant API after getGenerateBuildConfig() has created the task. */
  class OldVariantApiGetGenerateBuildConfigAndAddFieldCallback : LegacyApplicationCallback {
    @Suppress("DEPRECATION")
    override fun handleExtension(project: Project, extension: BaseAppModuleExtension) {
      extension.applicationVariants.all { variant ->
        checkNotNull(variant.generateBuildConfig)
        variant.buildConfigField("String", "FOO", "\"foo\"")
      }
    }
  }

  /** Reads buildConfigFields when the task graph is computed, after the variant is finalized. */
  class LateReadCallback : ApplicationComponentCallback {
    override fun handleExtension(project: Project, androidComponents: ApplicationAndroidComponentsExtension) {
      androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
        project.tasks.register("readDebugBuildConfigFields") { task ->
          task.inputs.property("fieldNames", variant.buildConfigFields!!.keySet())
        }
      }
    }
  }

  private fun AndroidApplicationProject.buildConfigJava(): Path =
    resolve("build/generated/source/buildConfig/debug/pkg/name/app/BuildConfig.java")

  private fun AndroidApplicationProject.buildConfigJar(): Path =
    resolve(InternalArtifactType.COMPILE_BUILD_CONFIG_JAR).resolve("debug/generateDebugBuildConfig/BuildConfig.jar")

  companion object {
    private const val USES_FOO_PATH = "src/main/java/pkg/name/app/UsesFoo.java"

    // language=java
    private val USES_FOO_SOURCE =
      """
      package pkg.name.app;

      public class UsesFoo {
          public static String foo() {
              return BuildConfig.FOO;
          }
      }
      """
        .trimIndent()
  }
}
