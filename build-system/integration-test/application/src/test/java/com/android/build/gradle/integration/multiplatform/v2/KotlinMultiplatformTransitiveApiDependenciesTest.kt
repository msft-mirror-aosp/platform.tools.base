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

package com.android.build.gradle.integration.multiplatform.v2

import com.android.build.gradle.integration.common.fixture.BaseGradleExecutor
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.GradleBuildDefinition.Companion.DEFAULT_COMPILE_SDK_VERSION
import com.android.build.gradle.integration.common.fixture.project.plugins.GenericCallback
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import kotlin.io.path.readLines
import kotlin.io.path.readText
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.ExternalKotlinTargetApi
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.ide.IdeMultiplatformImport
import org.junit.Rule
import org.junit.Test

/**
 * Regression test verifying that transitive `api` dependencies spanning multiple KMP modules (`:common` -> `:models` -> `:network`) with
 * both Android and JVM targets are preserved in `kotlin-project-structure-metadata.json` and resolved by [IdeMultiplatformImport] for
 * `commonMain` as well as `commonTest`.
 */
class KotlinMultiplatformTransitiveApiDependenciesTest {

  @get:Rule
  val rule = GradleRule.from {
    androidKotlinMultiplatformLibrary(":common", createMinimumProject = false) {
      android {
        namespace = "com.example.common"
        compileSdk = DEFAULT_COMPILE_SDK_VERSION
        minSdk = 24
      }
      kotlin { jvm() }
      dependencies { add("commonMainApi", "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0") }
      files {
        add(
          "src/commonMain/kotlin/com/example/common/CommonApi.kt",
          // language=kotlin
          """
          package com.example.common

          class CommonApi {
            fun greet(): String = "hello"
          }
          """
            .trimIndent(),
        )
      }
    }

    androidKotlinMultiplatformLibrary(":models", createMinimumProject = false) {
      android {
        namespace = "com.example.models"
        compileSdk = DEFAULT_COMPILE_SDK_VERSION
        minSdk = 24
      }
      kotlin { jvm() }
      dependencies { add("commonMainApi", project(":common")) }
      files {
        add(
          "src/commonMain/kotlin/com/example/models/ModelApi.kt",
          // language=kotlin
          """
          package com.example.models

          import com.example.common.CommonApi

          class ModelApi(val common: CommonApi)
          """
            .trimIndent(),
        )
      }
    }

    androidKotlinMultiplatformLibrary(":network", createMinimumProject = false) {
      android {
        namespace = "com.example.network"
        compileSdk = DEFAULT_COMPILE_SDK_VERSION
        minSdk = 24
        withHostTest {}
      }
      kotlin { jvm() }
      dependencies { add("commonMainImplementation", project(":models")) }
      pluginCallbacks += DumpIdeDependenciesCallback::class.java
      files {
        add(
          "src/commonMain/kotlin/com/example/network/TransitiveBug.kt",
          // language=kotlin
          """
          package com.example.network

          import com.example.common.CommonApi
          import com.example.models.ModelApi
          import kotlinx.coroutines.CoroutineScope
          import kotlinx.coroutines.Dispatchers

          class TransitiveBug {
            val model = ModelApi(CommonApi())
            val common = CommonApi()
            val scope = CoroutineScope(Dispatchers.Default)
          }
          """
            .trimIndent(),
        )
        add(
          "src/commonTest/kotlin/com/example/network/TransitiveBugTest.kt",
          // language=kotlin
          """
          package com.example.network

          import com.example.common.CommonApi
          import kotlinx.coroutines.CoroutineScope
          import kotlinx.coroutines.Dispatchers

          class TransitiveBugTest {
            val common = CommonApi()
            val scope = CoroutineScope(Dispatchers.Default)
          }
          """
            .trimIndent(),
        )
      }
    }
  }

  class DumpIdeDependenciesCallback : GenericCallback {
    @OptIn(ExternalKotlinTargetApi::class)
    override fun handleProject(project: Project) {
      project.tasks.register("dumpIdeDependencies") { task ->
        task.doLast {
          val importService = IdeMultiplatformImport.instance(project)
          val kotlinExt = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
          val outDir = project.layout.buildDirectory.dir("ide-deps").get().asFile
          outDir.mkdirs()
          for (sourceSetName in listOf("commonMain", "commonTest")) {
            val sourceSet = kotlinExt.sourceSets.getByName(sourceSetName)
            val lines = importService.resolveDependencies(sourceSet).map { dep -> "${dep::class.simpleName}:${dep.coordinates}" }.sorted()
            outDir.resolve("$sourceSetName.txt").writeText(lines.joinToString("\n"))
          }
        }
      }
    }
  }

  @Test
  fun testTransitiveApiDependenciesResolvedInCommonMain() {
    val build = rule.build

    build.executor
      .withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.OFF)
      .run(
        "prepareKotlinIdeaImport",
        ":models:generateProjectStructureMetadata",
        ":network:dumpIdeDependencies",
        ":network:compileAndroidMain",
        ":network:compileAndroidHostTest",
        ":network:compileKotlinJvm",
        ":network:compileTestKotlinJvm",
      )

    val modelsPsmFile =
      build.kotlinMultiplatformLibrary(":models").buildDir.resolve("kotlinProjectStructureMetadata/kotlin-project-structure-metadata.json")
    val psmRoot = JsonParser.parseString(modelsPsmFile.readText()).asJsonObject
    val commonMainModuleDeps =
      psmRoot
        .getAsJsonObject("projectStructure")
        .getAsJsonArray("sourceSets")
        .map { it.asJsonObject }
        .single { it.get("name").asString == "commonMain" }
        .getAsJsonArray("moduleDependency")
        .map { it.asString }
    assertThat(commonMainModuleDeps).contains("${build.directory.fileName}:common")

    val networkBuildDir = build.kotlinMultiplatformLibrary(":network").buildDir
    val commonMainDeps = networkBuildDir.resolve("ide-deps/commonMain.txt").readLines()
    assertThat(commonMainDeps)
      .containsAtLeast(
        "IdeaKotlinSourceDependency::models::models/commonMain",
        "IdeaKotlinSourceDependency::common::common/commonMain",
        "IdeaKotlinResolvedBinaryDependency:org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.9.0",
      )

    val commonTestDeps = networkBuildDir.resolve("ide-deps/commonTest.txt").readLines()
    assertThat(commonTestDeps)
      .containsAtLeast(
        "IdeaKotlinSourceDependency::models::models/commonMain",
        "IdeaKotlinSourceDependency::common::common/commonMain",
        "IdeaKotlinResolvedBinaryDependency:org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.9.0",
      )
  }
}
