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

package com.android.build.gradle.integration.testing.suites

import com.android.Version
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.gradle.integration.common.fixture.BaseGradleExecutor
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.AndroidProjectDefinition.Companion.DEFAULT_LIB_PATH
import com.android.build.gradle.integration.common.fixture.project.plugins.ApplicationComponentCallback
import com.android.build.gradle.integration.common.truth.TruthHelper.assertThat
import com.android.build.gradle.internal.publishing.AndroidArtifacts
import com.android.build.gradle.internal.publishing.TEST_SUITE_ATTRIBUTE
import com.android.build.gradle.internal.publishing.registerTestSuiteAttributeRules
import com.android.build.gradle.internal.tasks.factory.GlobalTaskCreationAction
import com.android.build.gradle.internal.tasks.factory.TaskFactoryImpl
import com.android.build.gradle.internal.test.tasks.TestReportTask
import com.android.build.gradle.options.BooleanOption
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Verifies the generalized [TestReportTask] (replacing `TestResultsCollectionTask`):
 * - JaCoCo version bucketing across modules with different JaCoCo versions (`0.8.16` vs `0.8.14`);
 * - A separate suite-filtered `CreationAction` pruning unselected test suites across dependencies;
 * - Warning and skipping only the affected `(module, variant)` on incompatible JaCoCo versions (preserving healthy modules), while
 *   succeeding with full coverage when filtered to a single suite;
 * - Strict Configuration Cache + Isolated Projects compatibility.
 */
class GeneralizedTestReportTaskTest {

  @get:Rule val buildCacheDir = TemporaryFolder()

  @get:Rule
  val rule =
    GradleRule.configure()
      .withMavenRepository {
        jar("org.junit.platform:junit-platform-engine:1.13.3")
        jar("org.junit.platform:junit-platform-launcher:1.13.3")
        jar("org.jetbrains.kotlin:kotlin-stdlib:2.1.20")
        jar("com.test:toy-junit-engine:1.0")
          .addClasses(ToyJunitEngineForTesting::class.java, ToyTestDescriptor::class.java, TestEngineLogger::class.java)
          .addTextFile("META-INF/services/org.junit.platform.engine.TestEngine", ToyJunitEngineForTesting::class.java.name)
      }
      .from {
        gradleProperties {
          add(BooleanOption.TEST_SUITE_SUPPORT, true)
          add(BooleanOption.REPORT_AGGREGATION_SUPPORT, true)
        }
        androidLibrary {
          android {
            // Library uses JaCoCo 0.8.14 while app uses 0.8.16 to exercise version bucketing.
            testCoverage.jacocoVersion = "0.8.14"
            buildTypes { named("debug") { it.enableUnitTestCoverage = true } }
            testOptions.customSuites.create("hostSuite") {
              it.codeCoverage = true
              it.useJunitEngine.apply {
                includeEngines.add("[engine:toy-junit-engine-for-tests]")
                enginesDependencies.add("com.android.tools.build:gradle-api:${Version.ANDROID_GRADLE_PLUGIN_VERSION}")
                enginesDependencies.add("org.junit.platform:junit-platform-launcher")
                enginesDependencies.add("com.test:toy-junit-engine:1.0")
                enginesDependencies.add("org.junit.platform:junit-platform-engine:1.13.3")
              }
              it.hostJar {}
              it.targetVariants.add("debug")
              it.targets.create("t1") {}
            }
          }
          dependencies { testImplementation("junit:junit:4.13.2") }
          files {
            add(
              "src/main/java/com/example/lib/LibMath.java",
              """
              package com.example.lib;

              public class LibMath {
                  public static int triple(int x) {
                      return x * 3;
                  }
              }
              """
                .trimIndent(),
            )
            add(
              "src/test/java/com/example/lib/LibMathTest.java",
              """
              package com.example.lib;

              import org.junit.Assert;
              import org.junit.Test;

              public class LibMathTest {
                  @Test
                  public void tripleWorks() {
                      Assert.assertEquals(12, LibMath.triple(4));
                  }
              }
              """
                .trimIndent(),
            )
            add("src/hostSuite/java/com/example/lib/LibHostSuiteTest.java", "package com.example.lib; public class LibHostSuiteTest {}")
          }
        }
        androidApplication {
          pluginCallbacks += SuiteFilteredReportCallback::class.java
          android {
            testCoverage.jacocoVersion = "0.8.16"
            buildTypes { named("debug") { it.enableUnitTestCoverage = true } }
            testOptions.customSuites.create("hostSuite") {
              it.codeCoverage = true
              it.useJunitEngine.apply {
                includeEngines.add("[engine:toy-junit-engine-for-tests]")
                enginesDependencies.add("com.android.tools.build:gradle-api:${Version.ANDROID_GRADLE_PLUGIN_VERSION}")
                enginesDependencies.add("org.junit.platform:junit-platform-launcher")
                enginesDependencies.add("com.test:toy-junit-engine:1.0")
                enginesDependencies.add("org.junit.platform:junit-platform-engine:1.13.3")
              }
              it.hostJar {}
              it.targetVariants.add("debug")
              it.targets.create("t1") {}
            }
          }
          dependencies {
            implementation(project(DEFAULT_LIB_PATH))
            testImplementation("junit:junit:4.13.2")
          }
          files {
            add(
              "src/main/java/com/example/app/AppCalc.java",
              """
              package com.example.app;

              import com.example.lib.LibMath;

              public class AppCalc {
                  public static int compute(int x) {
                      return LibMath.triple(x) + 1;
                  }
              }
              """
                .trimIndent(),
            )
            add(
              "src/test/java/com/example/app/AppCalcTest.java",
              """
              package com.example.app;

              import org.junit.Assert;
              import org.junit.Test;

              public class AppCalcTest {
                  @Test
                  public void computeWorks() {
                      Assert.assertEquals(13, AppCalc.compute(4));
                  }
              }
              """
                .trimIndent(),
            )
            add("src/hostSuite/java/com/example/app/AppHostSuiteTest.java", "package com.example.app; public class AppHostSuiteTest {}")
          }
        }
      }

  @Test
  fun multiModuleHeterogeneousJacocoVersions_bucketsAndPassesStrictCCAndIP() {
    val build = rule.build
    val executor = build.executor.withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.PROJECT_ISOLATION)

    val result = executor.run(":app:testAllSuitesWithDependencies")

    // No TestResultsCollectionTask anywhere in the graph.
    assertThat(result.tasks.filter { it.contains("TestResultsCollection", ignoreCase = true) }).isEmpty()
    // Non-coverage release variants do not run coverage class bundling or metadata tasks.
    assertThat(result.tasks.filter { it.contains("ReleaseCoverageClasses") || it.contains("ReleaseCoverageMetadata") }).isEmpty()
    // Both JaCoCo version classpaths are staged and consumed.
    assertThat(result.didWorkTasks)
      .containsAtLeast(
        ":app:collectJacocoAntClasspath0_8_16",
        ":lib:collectJacocoAntClasspath0_8_14",
        ":app:bundleDebugCoverageClasses",
        ":app:writeDebugCoverageMetadata",
        ":lib:bundleDebugCoverageClasses",
        ":lib:writeDebugCoverageMetadata",
        ":app:testAllSuitesWithDependencies",
      )

    val coverageReport =
      parseJsJson(
        build.androidApplication().buildDir.resolve("reports/testAllSuitesWithDependencies/coverage-report/data/report-data.js").toFile()
      )
    val modulesByName =
      coverageReport.getAsJsonArray("modules").associate {
        val obj = it.asJsonObject
        obj.get("name").asString to obj
      }
    assertThat(modulesByName.keys).containsExactly(":app", ":lib")

    // Both :app (0.8.16) and :lib (0.8.14) have non-zero covered instructions for UnitTest and Aggregated.
    for (moduleName in listOf(":app", ":lib")) {
      val suites =
        modulesByName.getValue(moduleName).getAsJsonArray("testSuiteCoverages").associate {
          val obj = it.asJsonObject
          obj.get("name").asString to obj
        }
      assertThat(suites.keys).containsAtLeast("UnitTest", "hostSuite", "Aggregated")
      val unitTestCovered =
        suites
          .getValue("UnitTest")
          .getAsJsonArray("variantCoverages")
          .first()
          .asJsonObject
          .getAsJsonObject("instruction")
          .get("covered")
          .asInt
      assertThat(unitTestCovered).isGreaterThan(0)
      val aggregatedCovered =
        suites
          .getValue("Aggregated")
          .getAsJsonArray("variantCoverages")
          .first()
          .asJsonObject
          .getAsJsonObject("instruction")
          .get("covered")
          .asInt
      assertThat(aggregatedCovered).isEqualTo(unitTestCovered)
    }

    // Second run hits Configuration Cache and is completely UP-TO-DATE.
    val secondRun = executor.run(":app:testAllSuitesWithDependencies")
    secondRun.assertConfigurationCacheHit()
    assertThat(secondRun.upToDateTasks).contains(":app:testAllSuitesWithDependencies")
  }

  @Test
  fun separateSuiteFilteredCreationAction_prunesUnselectedSuitesAcrossDependencies() {
    val build = rule.build
    fun isolatedExecutor() = build.executor.withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.PROJECT_ISOLATION)

    val unitResult = isolatedExecutor().withArgument("-PfilterSuite=UnitTest").run(":app:customFilteredTestReport")

    assertThat(unitResult.didWorkTasks).containsAtLeast(":lib:testDebugUnitTest", ":app:customFilteredTestReport")
    assertThat(unitResult.tasks.filter { it.contains("HostSuite") }).isEmpty()

    val unitCoverage =
      parseJsJson(
        build.androidApplication().buildDir.resolve("reports/customFilteredTestReport/coverage-report/data/report-data.js").toFile()
      )
    val unitSuites =
      unitCoverage
        .getAsJsonArray("modules")
        .single { it.asJsonObject.get("name").asString == ":lib" }
        .asJsonObject
        .getAsJsonArray("testSuiteCoverages")
        .map { it.asJsonObject.get("name").asString }
    assertThat(unitSuites).containsExactly("UnitTest", "Aggregated")

    // Case-insensitive filtering on custom suite prunes UnitTest in :lib.
    val hostResult = isolatedExecutor().withArgument("-PfilterSuite=hostsuite").run(":app:customFilteredTestReport")

    assertThat(hostResult.didWorkTasks).containsAtLeast(":lib:testDebugHostSuiteT1TestSuite", ":app:customFilteredTestReport")
    assertThat(hostResult.tasks.filter { it.contains("UnitTest") }).isEmpty()
  }

  @Test
  fun sameVariantVersionMismatch_warnsAndSkipsOnlyMismatchedVariant_succeedsOnFilteredSuite() {
    val build = rule.build
    fun isolatedExecutor() = build.executor.withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.PROJECT_ISOLATION)

    // Run both suites in :lib to generate valid 0.8.14 coverage outputs.
    isolatedExecutor().run(":lib:testAllSuites")

    // Simulate hostSuite having been collected with JaCoCo 0.8.16 while UnitTest used 0.8.14 on the
    // same (:lib, debug) variant, excluding hostSuite task so Gradle reads the modified metadata.
    val hostSuiteCovDir =
      build
        .androidLibrary()
        .intermediatesDir
        .resolve("test_suite_code_coverage/debug/testDebugHostSuiteT1TestSuite/testSuiteName/hostSuite/testTarget/t1")
        .toFile()
    val metaFile = File(hostSuiteCovDir, "metadata.txt")
    metaFile.writeText(metaFile.readText().replace("jacocoVersion=0.8.14", "jacocoVersion=0.8.16"))

    // Running all suites with dependencies warns and skips only (:lib, debug), while still generating HTML coverage for healthy :app.
    val warnResult =
      isolatedExecutor().withArguments(listOf("-x", ":lib:testDebugHostSuiteT1TestSuite")).run(":app:testAllSuitesWithDependencies")
    warnResult.assertOutputContains(
      "Cannot generate coverage report for :lib (variant 'debug'). Please ensure a single Jacoco version is configured."
    )

    val aggregatedCoverage =
      parseJsJson(
        build.androidApplication().buildDir.resolve("reports/testAllSuitesWithDependencies/coverage-report/data/report-data.js").toFile()
      )
    assertThat(aggregatedCoverage.getAsJsonArray("modules").map { it.asJsonObject.get("name").asString }).containsExactly(":app")

    // Filtering to ONLY UnitTest via a separate CreationAction succeeds without mismatch warnings and includes :lib coverage.
    val filteredResult = isolatedExecutor().withArgument("-PfilterSuite=UnitTest").run(":app:customFilteredTestReport")
    assertThat(filteredResult.tasks).contains(":app:customFilteredTestReport")
    filteredResult.assertOutputDoesNotContain("Cannot generate coverage report")
    val filteredCoverage =
      parseJsJson(
        build.androidApplication().buildDir.resolve("reports/customFilteredTestReport/coverage-report/data/report-data.js").toFile()
      )
    assertThat(filteredCoverage.getAsJsonArray("modules").map { it.asJsonObject.get("name").asString }).containsExactly(":lib")
  }

  @Test
  fun commentOnlySourceEdit_invalidatesCachedTestReportTaskAcrossLocalAndDependencyModules() {
    val build = rule.build { settings { enableLocalCache(buildCacheDir.root.toPath()) } }
    val app = build.androidApplication()
    val lib = build.androidLibrary()
    val executor =
      build.executor.withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.PROJECT_ISOLATION).withArgument("--build-cache")

    val appSourceReport =
      app.buildDir
        .resolve("reports/testAllSuitesWithDependencies/coverage-report/sourcefiles/app/src/main/java/com.example.app/AppCalc.java.json.js")
        .toFile()
    val libSourceReport =
      app.buildDir
        .resolve("reports/testAllSuitesWithDependencies/coverage-report/sourcefiles/lib/src/main/java/com.example.lib/LibMath.java.json.js")
        .toFile()

    val firstRun = executor.run(":app:testAllSuitesWithDependencies")
    assertThat(firstRun.didWorkTasks).contains(":app:testAllSuitesWithDependencies")
    assertThat(appSourceReport.exists()).isTrue()
    assertThat(libSourceReport.exists()).isTrue()
    assertThat(appSourceReport.readText()).doesNotContain("local-comment-marker")
    assertThat(libSourceReport.readText()).doesNotContain("dep-comment-marker")

    // Same-line comment edit in local :app does not change class bytecode or line numbers, yet must invalidate TestReportTask.
    app.files.update("src/main/java/com/example/app/AppCalc.java") {
      searchAndReplace("return LibMath.triple(x) + 1;", "return LibMath.triple(x) + 1; // local-comment-marker")
    }
    val afterLocalEdit = executor.run(":app:testAllSuitesWithDependencies")
    assertThat(afterLocalEdit.didWorkTasks).containsAtLeast(":app:writeDebugCoverageMetadata", ":app:testAllSuitesWithDependencies")
    assertThat(appSourceReport.readText()).contains("local-comment-marker")

    // Same-line comment edit in dependency :lib must also invalidate :app:testAllSuitesWithDependencies.
    lib.files.update("src/main/java/com/example/lib/LibMath.java") {
      searchAndReplace("return x * 3;", "return x * 3; // dep-comment-marker")
    }
    val afterDepEdit = executor.run(":app:testAllSuitesWithDependencies")
    assertThat(afterDepEdit.didWorkTasks).containsAtLeast(":lib:writeDebugCoverageMetadata", ":app:testAllSuitesWithDependencies")
    assertThat(libSourceReport.readText()).contains("dep-comment-marker")

    // Moving an unchanged file between two already-registered source roots (src/main/java -> src/debug/java) must invalidate
    // CoverageMetadataTask and TestReportTask and update the rendered source report path.
    val libMathContent = lib.resolve("src/main/java/com/example/lib/LibMath.java").toFile().readText()
    lib.files.remove("src/main/java/com/example/lib/LibMath.java")
    lib.files.add("src/debug/java/com/example/lib/LibMath.java", libMathContent)
    val afterMove = executor.run(":app:testAllSuitesWithDependencies")
    assertThat(afterMove.didWorkTasks).containsAtLeast(":lib:writeDebugCoverageMetadata", ":app:testAllSuitesWithDependencies")
    val movedLibSourceReport =
      app.buildDir
        .resolve(
          "reports/testAllSuitesWithDependencies/coverage-report/sourcefiles/lib/src/debug/java/com.example.lib/LibMath.java.json.js"
        )
        .toFile()
    assertThat(movedLibSourceReport.exists()).isTrue()
    assertThat(libSourceReport.exists()).isFalse()
    assertThat(movedLibSourceReport.readText()).contains("dep-comment-marker")

    // Clean build with unchanged sources restores TestReportTask from the local build cache with the updated source views intact.
    val cachedRun = executor.run("clean", ":app:testAllSuitesWithDependencies")
    assertThat(cachedRun.fromCacheTasks).contains(":app:testAllSuitesWithDependencies")
    assertThat(appSourceReport.readText()).contains("local-comment-marker")
    assertThat(movedLibSourceReport.readText()).contains("dep-comment-marker")
  }

  private fun parseJsJson(file: File): JsonObject {
    val text = file.readText().trim()
    val json = text.substring(text.indexOf('=') + 1).trim().removeSuffix(";")
    return JsonParser.parseString(json).asJsonObject
  }
}

/**
 * Registers a separate suite-filtered [TestReportTask] using a standalone [GlobalTaskCreationAction], mirroring how an external report
 * aggregation plugin consumes per-suite artifacts via `TEST_SUITE_ATTRIBUTE`.
 */
class SuiteFilteredReportCallback : ApplicationComponentCallback {
  override fun handleExtension(project: Project, androidComponents: ApplicationAndroidComponentsExtension) {
    val suite = project.providers.gradleProperty("filterSuite").orNull ?: return
    androidComponents.onVariants(androidComponents.selector().withName("debug")) { variant ->
      registerTestSuiteAttributeRules(project.dependencies.attributesSchema)
      fun suiteView(artifactType: AndroidArtifacts.ArtifactType) =
        variant.runtimeConfiguration.incoming.artifactView { view ->
          view.componentFilter { it is ProjectComponentIdentifier }
          view.attributes { attrs ->
            attrs.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, artifactType.type)
            attrs.attribute(TEST_SUITE_ATTRIBUTE, suite)
          }
        }

      TaskFactoryImpl(project.tasks)
        .register(
          object : GlobalTaskCreationAction<TestReportTask>() {
            override val name = "customFilteredTestReport"
            override val type = TestReportTask::class.java

            override fun configure(task: TestReportTask) {
              super.configure(task)
              task.rootProjectName.set("testRoot")
              task.rootProjectDir.set(project.rootDir)
              task.markdownReportEnabled.set(false)
              task.testResults.from(suiteView(AndroidArtifacts.ArtifactType.TEST_RESULTS).files)
              task.coverageData.from(suiteView(AndroidArtifacts.ArtifactType.TEST_COVERAGE_DATA).files)
              task.addDependencyCoverageClasses(suiteView(AndroidArtifacts.ArtifactType.COVERAGE_CLASSES).artifacts)
              task.jacocoClasspaths.from(suiteView(AndroidArtifacts.ArtifactType.JACOCO_CLASSPATH).files)
              val reportsDir = project.layout.buildDirectory.dir("reports/$name")
              task.testReport.set(reportsDir.map { it.dir("test-report") })
              task.coverageHtmlReportDir.set(reportsDir.map { it.dir("coverage-report") })
            }
          }
        )
    }
  }
}
