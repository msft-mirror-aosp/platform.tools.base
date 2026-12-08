/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.build.gradle.integration.lint

import com.android.build.gradle.integration.common.fixture.DESUGAR_DEPENDENCY_VERSION
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.GradleBuildDefinition
import com.android.build.gradle.options.BooleanOption
import com.android.testutils.truth.PathSubject
import java.io.File
import org.gradle.api.JavaVersion
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Integration test for lint analyzing library desugaring from Gradle. */
@RunWith(Parameterized::class)
class LintDesugaringTest(private val lintReportAggregation: Boolean) {

  companion object {
    @Parameterized.Parameters(name = "lintReportAggregation={0}") @JvmStatic fun params() = listOf(true, false)
  }

  @get:Rule
  val rule =
    GradleRule.fromProject("lintDesugaring") {
      androidApplication(":app") {
        android {
          namespace = "com.example.android.lint.kotlin"
          compileSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }

          defaultConfig {
            minSdk { version = release(24) }
            targetSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }
          }

          lint {
            disable += "GradleDependency" // such that we don't flag newly available Kotlin versions etc
            xmlReport = true
            xmlOutput = File("lint-report.xml")
            textReport = true
            checkOnly += "NewApi"
          }

          compileOptions {
            isCoreLibraryDesugaringEnabled = true
            sourceCompatibility = JavaVersion.VERSION_11
            targetCompatibility = JavaVersion.VERSION_11
          }
        }

        dependencies {
          implementation(project(":library"))
          coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:$DESUGAR_DEPENDENCY_VERSION")
        }
      }

      androidLibrary(":library") {
        android {
          namespace = "com.example.android.lint.desugaring.library"
          compileSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }

          defaultConfig { minSdk { version = release(24) } }

          lint {
            disable += "GradleDependency" // such that we don't flag newly available Kotlin versions etc
            xmlReport = true
            xmlOutput = File("lint-report.xml")
            textReport = true
            checkOnly += "NewApi"
          }

          compileOptions {
            isCoreLibraryDesugaringEnabled = true
            sourceCompatibility = JavaVersion.VERSION_11
            targetCompatibility = JavaVersion.VERSION_11
          }
        }

        dependencies {
          api("androidx.appcompat:appcompat:1.6.1")
          api("androidx.activity:activity:1.9.3")
          coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:$DESUGAR_DEPENDENCY_VERSION")
        }
      }
    }

  @Test
  fun checkFindErrors() {
    val build = rule.build

    val tasks = mutableListOf(":app:clean", ":app:lintDebug", ":library:lintDebug")
    if (lintReportAggregation) {
      tasks.add(":app:lintAggregatedDebug")
    }
    build.executor
      .with(BooleanOption.LINT_REPORT_AGGREGATION, lintReportAggregation)
      .run(tasks)

    val reportName = if (lintReportAggregation) "local-lint-results-debug.txt" else "lint-results-debug.txt"

    val appReport = build.androidApplication(":app").buildDir.resolve("reports/$reportName")
    PathSubject.assertThat(appReport).contains("No issues found.")
    val libReport = build.androidLibrary(":library").buildDir.resolve("reports/$reportName")
    PathSubject.assertThat(libReport).contains("No issues found.")

    if (lintReportAggregation) {
      val aggregatedReport = build.androidApplication(":app").buildDir.resolve("reports/aggregated-lint-results-debug.txt")
      PathSubject.assertThat(aggregatedReport).contains("No issues found.")
    }
  }
}
