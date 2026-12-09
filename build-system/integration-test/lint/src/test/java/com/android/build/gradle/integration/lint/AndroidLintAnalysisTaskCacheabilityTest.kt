/*
 * Copyright (C) 2021 The Android Open Source Project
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

import com.android.build.gradle.integration.common.fixture.GradleTestProject
import com.android.build.gradle.integration.common.utils.TestFileUtils
import com.android.build.gradle.internal.lint.AndroidLintAnalysisTask
import com.android.build.gradle.internal.scope.InternalArtifactType
import com.android.build.gradle.internal.scope.InternalArtifactType.ANDROID_TEST_LINT_PARTIAL_RESULTS
import com.android.build.gradle.internal.scope.InternalArtifactType.LINT_PARTIAL_RESULTS
import com.android.build.gradle.internal.scope.InternalArtifactType.TEST_FIXTURES_LINT_PARTIAL_RESULTS
import com.android.build.gradle.internal.scope.InternalArtifactType.UNIT_TEST_LINT_PARTIAL_RESULTS
import com.android.build.gradle.options.BooleanOption
import com.android.testutils.truth.PathSubject.assertThat
import com.android.utils.FileUtils
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import org.gradle.api.file.Directory
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** This test checks that the [AndroidLintAnalysisTask]'s outputs are not affected by properties which aren't annotated as inputs. */
class AndroidLintAnalysisTaskCacheabilityTest {

  @get:Rule val project1: GradleTestProject = createGradleTestProject("project1")

  @get:Rule val project2: GradleTestProject = createGradleTestProject("project2")

  @get:Rule val tmp = TemporaryFolder()

  private val extraSourceDirMap by lazy {
    mapOf(":app" to tmp.newFolder(), ":feature" to tmp.newFolder(), ":lib" to tmp.newFolder(), ":java-lib" to tmp.newFolder())
  }

  private val extraTestSourceDirMap by lazy {
    mapOf(":app" to tmp.newFolder(), ":feature" to tmp.newFolder(), ":lib" to tmp.newFolder(), ":java-lib" to tmp.newFolder())
  }

  /**
   * Add source directories that are outside the project directories. Add debug source directories to the Android modules, and add an extra
   * java source directory to the java library. Add an extra test java source directory to all the modules.
   */
  @Before
  fun before() {
    listOf(":app", ":feature", ":lib", ":java-lib").forEach { moduleName ->
      val extraSourceDir = extraSourceDirMap[moduleName]!!
      FileUtils.copyDirectory(FileUtils.join(project1.getSubproject(moduleName).projectDir, "src", "main"), extraSourceDir)
      val oldJavaFile = FileUtils.join(extraSourceDir, "java", "com", "example", "Foo.java")
      val newJavaFile = FileUtils.join(extraSourceDir, "java", "com", "example", "Extra.java")
      FileUtils.copyFile(oldJavaFile, newJavaFile)
      FileUtils.delete(oldJavaFile)
      TestFileUtils.searchAndReplace(newJavaFile, "Foo", "Extra")
      val extraTestSourceDir = extraTestSourceDirMap[moduleName]!!
      val extraTestJavaFile = FileUtils.join(extraTestSourceDir, "java", "com", "example", "Test.java")
      extraTestJavaFile.parentFile.mkdirs()
      FileUtils.copyFile(newJavaFile, extraTestJavaFile)
      TestFileUtils.searchAndReplace(extraTestJavaFile, "Extra", "Test")
      if (moduleName != ":java-lib") {
        val manifestFile = FileUtils.join(extraSourceDir, "AndroidManifest.xml")
        TestFileUtils.searchAndReplace(manifestFile, "<app", "<!--\ufeff--><app")
        val resFile = FileUtils.join(extraSourceDir, "res", "values", "strings.xml")
        resFile.parentFile.mkdirs()
        resFile.writeText(
          """
                        <resources>
                            <string name="${moduleName.substring(1)}Extra">Extra</string>
                        </resources>
                    """
            .trimIndent()
        )
      }
      listOf(project1, project2).forEach { project ->
        val extraSourceDirPath = FileUtils.toSystemIndependentPath(extraSourceDir.absolutePath)
        val extraTestSourceDirPath = FileUtils.toSystemIndependentPath(extraTestSourceDir.absolutePath)
        if (moduleName == ":java-lib") {
          TestFileUtils.appendToFile(
            project.getSubproject(moduleName).buildFile,
            """

                            sourceSets {
                                main {
                                    java.srcDirs += '$extraSourceDirPath/java'
                                }
                                test {
                                    java.srcDirs += '$extraTestSourceDirPath/java'
                                }
                            }
                        """
              .trimIndent(),
          )
        } else {
          TestFileUtils.appendToFile(
            project.getSubproject(moduleName).buildFile,
            """

                            android {
                                sourceSets {
                                    debug.setRoot('$extraSourceDirPath')
                                    test {
                                        java.srcDirs += '$extraTestSourceDirPath/java'
                                    }
                                }
                            }
                        """
              .trimIndent(),
          )
        }
      }
    }
  }

  @Test fun testDifferentProjectsProduceSameAnalysisOutputs() = testDifferentProjectsProduceSameAnalysisOutputs(aggregateReports = false)

  /** Like [testDifferentProjectsProduceSameAnalysisOutputs], but checks the aggregated report. */
  @Test
  fun testDifferentProjectsProduceSameAnalysisOutputsWithReportAggregation() =
    testDifferentProjectsProduceSameAnalysisOutputs(aggregateReports = true)

  private fun testDifferentProjectsProduceSameAnalysisOutputs(aggregateReports: Boolean) {
    val tasks = listOf(":app:clean") + lintTasks("Debug", aggregateReports, ":app")
    executor(project1, aggregateReports).run(tasks)
    executor(project2, aggregateReports).run(tasks)

    // Assert that the differences between the projects cause differences in the projects' lint
    // reports.
    val lintReport1 = lintReportFile(project1, aggregateReports)
    val lintReport2 = lintReportFile(project2, aggregateReports)
    assertThat(lintReport1).contains("project1")
    assertThat(lintReport1).doesNotContain("project2")
    assertThat(lintReport1).doesNotContain("projectDir")
    assertThat(lintReport1).doesNotContain("buildDir")
    assertThat(lintReport2).contains("project2")
    assertThat(lintReport2).doesNotContain("project1")
    assertThat(lintReport2).doesNotContain("projectDir")
    assertThat(lintReport2).doesNotContain("buildDir")

    // Assert that lint issues from extra source directories are present in the lint reports
    val slash = File.separator
    listOf(":app", ":feature", ":lib", ":java-lib").forEach { moduleName ->
      listOf(lintReport1, lintReport2).forEach { lintReport ->
        assertThat(lintReport).contains("${extraSourceDirMap[moduleName]!!.name}${slash}java${slash}com${slash}example${slash}Extra.java")
        assertThat(lintReport)
          .contains("${extraTestSourceDirMap[moduleName]!!.name}${slash}java${slash}com${slash}example${slash}Test.java")
        if (moduleName != ":java-lib") {
          assertThat(lintReport).contains("${extraSourceDirMap[moduleName]!!.name}${slash}res${slash}values${slash}strings.xml")
          assertThat(lintReport).contains("${extraSourceDirMap[moduleName]!!.name}${slash}AndroidManifest.xml")
        }
      }
    }

    // Assert that lint analysis outputs are identical and contain the project and build
    // directory encodings
    val moduleNameToArtifactTypeMap: Map<String, List<InternalArtifactType<Directory>>> =
      mapOf(
        ":app" to
          listOf(
            ANDROID_TEST_LINT_PARTIAL_RESULTS,
            LINT_PARTIAL_RESULTS,
            TEST_FIXTURES_LINT_PARTIAL_RESULTS,
            UNIT_TEST_LINT_PARTIAL_RESULTS,
          ),
        ":feature" to listOf(ANDROID_TEST_LINT_PARTIAL_RESULTS, LINT_PARTIAL_RESULTS, UNIT_TEST_LINT_PARTIAL_RESULTS),
        ":lib" to
          listOf(
            ANDROID_TEST_LINT_PARTIAL_RESULTS,
            LINT_PARTIAL_RESULTS,
            TEST_FIXTURES_LINT_PARTIAL_RESULTS,
            UNIT_TEST_LINT_PARTIAL_RESULTS,
          ),
        ":java-lib" to listOf(LINT_PARTIAL_RESULTS, UNIT_TEST_LINT_PARTIAL_RESULTS),
      )
    moduleNameToArtifactTypeMap.forEach { moduleName, artifactTypes ->
      artifactTypes.forEach { artifactType ->
        val taskFolder =
          when (artifactType) {
            is LINT_PARTIAL_RESULTS -> "lintAnalyzeDebug"
            is TEST_FIXTURES_LINT_PARTIAL_RESULTS -> "lintAnalyzeDebugTestFixtures"
            is ANDROID_TEST_LINT_PARTIAL_RESULTS -> "lintAnalyzeDebugAndroidTest"
            is UNIT_TEST_LINT_PARTIAL_RESULTS -> "lintAnalyzeDebugUnitTest"
            else -> ""
          }
        val partialResultsDir1 =
          if (moduleName == ":java-lib") {
            FileUtils.join(
              project1.getSubproject(moduleName).getIntermediateFile(artifactType.getFolderName()),
              "global",
              if (artifactType == LINT_PARTIAL_RESULTS) {
                "lintAnalyzeJvmMain"
              } else {
                "lintAnalyzeJvmTest"
              },
            )
          } else {
            FileUtils.join(project1.getSubproject(moduleName).getIntermediateFile(artifactType.getFolderName()), "debug", taskFolder, "out")
          }
        val partialResultsDir2 =
          if (moduleName == ":java-lib") {
            FileUtils.join(
              project2.getSubproject(moduleName).getIntermediateFile(artifactType.getFolderName()),
              "global",
              if (artifactType == LINT_PARTIAL_RESULTS) {
                "lintAnalyzeJvmMain"
              } else {
                "lintAnalyzeJvmTest"
              },
            )
          } else {
            FileUtils.join(project2.getSubproject(moduleName).getIntermediateFile(artifactType.getFolderName()), "debug", taskFolder, "out")
          }
        val lintDefiniteFileName = "lint-definite.xml"
        val lintPartialFileName = "lint-partial.xml"
        val lintResourcesFileName = "lint-resources.xml"
        val lintThreadDetectorDirName = "ThreadConstraint"

        // First check that the contents of partialResultsDir1 and partialResultsDir2 are
        // identical
        listOf(partialResultsDir1, partialResultsDir2).forEach {
          val expectedFileList =
            if (moduleName != ":java-lib" && artifactType == LINT_PARTIAL_RESULTS) {
              listOf(
                File(it, lintDefiniteFileName),
                File(it, lintPartialFileName),
                File(it, lintResourcesFileName),
                File(it, lintThreadDetectorDirName),
              )
            } else {
              listOf(File(it, lintDefiniteFileName), File(it, lintPartialFileName), File(it, lintThreadDetectorDirName))
            }
          assertThat(it.listFiles()?.asList()).containsExactlyElementsIn(expectedFileList)
        }
        assertThat(File(partialResultsDir1, lintDefiniteFileName).readText())
          .isEqualTo(File(partialResultsDir2, lintDefiniteFileName).readText())
        assertThat(File(partialResultsDir1, lintPartialFileName).readText())
          .isEqualTo(File(partialResultsDir2, lintPartialFileName).readText())
        if (moduleName != ":java-lib" && artifactType == LINT_PARTIAL_RESULTS) {
          assertThat(File(partialResultsDir1, lintResourcesFileName).readText())
            .isEqualTo(File(partialResultsDir2, lintResourcesFileName).readText())
        }

        // Then for all subsequent checks, we only need to check partialResultsDir1
        if (moduleName == ":java-lib") {
          if (artifactType == LINT_PARTIAL_RESULTS) {
            assertThat(File(partialResultsDir1, lintDefiniteFileName).readText()).contains("{$moduleName*projectDir}")
            assertThat(File(partialResultsDir1, lintDefiniteFileName).readText())
              .contains("{$moduleName*main*MAIN*sourceProvider*0*javaDir*0}")
            assertThat(File(partialResultsDir1, lintDefiniteFileName).readText())
              .contains("{$moduleName*main*MAIN*sourceProvider*0*javaDir*1}")
          } else {
            assertThat(File(partialResultsDir1, lintDefiniteFileName).readText())
              .contains("{$moduleName*main*UNIT_TEST*testSourceProvider*0*javaDir*0}")
            assertThat(File(partialResultsDir1, lintDefiniteFileName).readText())
              .contains("{$moduleName*main*UNIT_TEST*testSourceProvider*0*javaDir*1}")
          }
        } else {
          when (artifactType) {
            ANDROID_TEST_LINT_PARTIAL_RESULTS -> {
              assertThat(File(partialResultsDir1, lintDefiniteFileName).readText())
                .contains("{$moduleName*debug*INSTRUMENTATION_TEST*testSourceProvider*0*javaDir*0}")
            }
            LINT_PARTIAL_RESULTS -> {
              assertThat(File(partialResultsDir1, lintDefiniteFileName).readText()).contains("{$moduleName*projectDir}")
              assertThat(File(partialResultsDir1, lintDefiniteFileName).readText()).contains("{$moduleName*buildDir}")
              assertThat(File(partialResultsDir1, lintDefiniteFileName).readText())
                .contains("{$moduleName*debug*MAIN*sourceProvider*0*manifest*1}")
              assertThat(File(partialResultsDir1, lintDefiniteFileName).readText())
                .contains("{$moduleName*debug*MAIN*sourceProvider*0*javaDir*0}")
              assertThat(File(partialResultsDir1, lintPartialFileName).readText())
                .contains("{$moduleName*debug*MAIN*sourceProvider*0*resDir*1}")
            }
            TEST_FIXTURES_LINT_PARTIAL_RESULTS -> {
              assertThat(File(partialResultsDir1, lintDefiniteFileName).readText())
                .contains("{$moduleName*debug*TEST_FIXTURES*testFixturesSourceProvider*0*javaDir*0}")
            }
            UNIT_TEST_LINT_PARTIAL_RESULTS -> {
              assertThat(File(partialResultsDir1, lintDefiniteFileName).readText())
                .contains("{$moduleName*debug*UNIT_TEST*testSourceProvider*0*javaDir*0}")
              assertThat(File(partialResultsDir1, lintDefiniteFileName).readText())
                .contains("{$moduleName*debug*UNIT_TEST*testSourceProvider*0*javaDir*1}")
            }
            else -> {
              fail("Unexpected artifactType")
            }
          }
        }

        // assert that the lint analysis outputs do not contain the extra source paths.
        assertThat(File(partialResultsDir1, lintDefiniteFileName).readText()).doesNotContain(extraSourceDirMap[moduleName]!!.name)
        assertThat(File(partialResultsDir1, lintDefiniteFileName).readText()).doesNotContain(extraTestSourceDirMap[moduleName]!!.name)
        assertThat(File(partialResultsDir1, lintPartialFileName).readText()).doesNotContain(extraSourceDirMap[moduleName]!!.name)
        assertThat(File(partialResultsDir1, lintPartialFileName).readText()).doesNotContain(extraTestSourceDirMap[moduleName]!!.name)
      }
    }
  }

  /**
   * Lint's encoding and decoding of source set paths depends on all the lint tasks having the correct source set information. This test
   * checks that the expected lint tasks are not UP-TO-DATE after modifying the library module's source directories.
   */
  @Test fun testLintNotUpToDateAfterModifyingSourceSets() = testLintNotUpToDateAfterModifyingSourceSets(aggregateReports = false)

  /** Like [testLintNotUpToDateAfterModifyingSourceSets], but also checks the aggregated report task. */
  @Test
  fun testLintNotUpToDateAfterModifyingSourceSetsWithReportAggregation() =
    testLintNotUpToDateAfterModifyingSourceSets(aggregateReports = true)

  private fun testLintNotUpToDateAfterModifyingSourceSets(aggregateReports: Boolean) {
    // Create extra source folders. foo1 and foo2 are identical, but bar is different.
    listOf("foo1", "foo2", "bar").forEach { srcDirName ->
      val srcDir = FileUtils.join(project1.getSubproject(":lib").projectDir, "src", srcDirName)
      val assetFile = FileUtils.join(srcDir, "assets", if (srcDirName == "bar") "bar.txt" else "foo.txt")
      assetFile.parentFile.mkdirs()
      assetFile.writeText(if (srcDirName == "bar") "bar" else "foo")
    }

    // With lint report aggregation, also run lintAggregatedDebug so that the aggregated report task, which reports the :lib issues, is
    // checked too. The local report task doesn't report dependency issues, but it still consumes the :lib lint models and partial results
    // (its lint model is written with useModuleDependencyLintModels = true), so the :lib tasks run either way.
    val tasks = lintTasks("Debug", aggregateReports, ":app")
    val reportTasks = lintReportTasks("Debug", aggregateReports, ":app")
    executor(project1, aggregateReports).run(tasks).apply {
      reportTasks.forEach { assertTask(it).didWork() }
      assertTask(":app:lintAnalyzeDebug").didWork()
      assertTask(":lib:lintAnalyzeDebug").didWork()
      assertTask(":lib:generateDebugLintModel").didWork()
    }

    // Add new source directories and check that expected tasks do work
    TestFileUtils.appendToFile(
      project1.getSubproject(":lib").buildFile,
      """

      android {
          sourceSets {
              main.assets.srcDirs += 'src/foo1/assets'
              main.assets.srcDirs += 'src/bar/assets'
          }
      }
      """
        .trimIndent(),
    )
    executor(project1, aggregateReports).run(tasks).apply {
      reportTasks.forEach { assertTask(it).didWork() }
      assertTask(":app:lintAnalyzeDebug").didWork()
      assertTask(":lib:lintAnalyzeDebug").didWork()
      assertTask(":lib:generateDebugLintModel").didWork()
    }

    // Replace foo1 and foo2 and check again.
    TestFileUtils.searchAndReplace(project1.getSubproject(":lib").buildFile, "foo1", "foo2")
    executor(project1, aggregateReports).run(tasks).apply {
      reportTasks.forEach { assertTask(it).didWork() }
      assertTask(":app:lintAnalyzeDebug").wasUpToDate()
      assertTask(":lib:lintAnalyzeDebug").didWork()
      assertTask(":lib:generateDebugLintModel").didWork()
    }

    // Swap the order in which the foo2 and bar directories are added and check again.
    TestFileUtils.searchAndReplace(project1.getSubproject(":lib").buildFile, "foo2", "temp")
    TestFileUtils.searchAndReplace(project1.getSubproject(":lib").buildFile, "bar", "foo2")
    TestFileUtils.searchAndReplace(project1.getSubproject(":lib").buildFile, "temp", "bar")
    executor(project1, aggregateReports).run(tasks).apply {
      reportTasks.forEach { assertTask(it).didWork() }
      assertTask(":app:lintAnalyzeDebug").wasUpToDate()
      assertTask(":lib:lintAnalyzeDebug").didWork()
      assertTask(":lib:generateDebugLintModel").didWork()
    }

    // Add a fake source directory and check again.
    TestFileUtils.appendToFile(
      project1.getSubproject(":lib").buildFile,
      """

      android {
          sourceSets {
              main.assets.srcDirs += 'src/fake/assets'
          }
      }
      """
        .trimIndent(),
    )
    executor(project1, aggregateReports).run(tasks).apply {
      reportTasks.forEach { assertTask(it).didWork() }
      assertTask(":app:lintAnalyzeDebug").wasUpToDate()
      assertTask(":lib:lintAnalyzeDebug").didWork()
      assertTask(":lib:generateDebugLintModel").didWork()
    }

    // Switch the order of the fake source directory and check again.
    TestFileUtils.searchAndReplace(project1.getSubproject(":lib").buildFile, "fake", "temp")
    TestFileUtils.searchAndReplace(project1.getSubproject(":lib").buildFile, "bar", "fake")
    TestFileUtils.searchAndReplace(project1.getSubproject(":lib").buildFile, "temp", "bar")
    executor(project1, aggregateReports).run(tasks).apply {
      reportTasks.forEach { assertTask(it).didWork() }
      assertTask(":app:lintAnalyzeDebug").wasUpToDate()
      assertTask(":lib:lintAnalyzeDebug").didWork()
      assertTask(":lib:generateDebugLintModel").didWork()
    }
  }

  @Test
  fun testLintAnalysisTasksFromCache() {
    TestFileUtils.appendToFile(project1.gradlePropertiesFile, "\norg.gradle.caching=true\n")
    project1.executor().run("clean", ":app:lintDebug")
    project1.executor().run("clean", ":app:lintDebug").apply {
      assertTask(":app:lintAnalyzeDebug").wasFromCache()
      assertTask(":app:lintAnalyzeDebugAndroidTest").wasFromCache()
      assertTask(":app:lintAnalyzeDebugTestFixtures").wasFromCache()
      assertTask(":app:lintAnalyzeDebugUnitTest").wasFromCache()
      assertTask(":feature:lintAnalyzeDebug").wasFromCache()
      assertTask(":feature:lintAnalyzeDebugAndroidTest").wasFromCache()
      assertTask(":feature:lintAnalyzeDebugUnitTest").wasFromCache()
      assertTask(":lib:lintAnalyzeDebug").wasFromCache()
      assertTask(":lib:lintAnalyzeDebugAndroidTest").wasFromCache()
      assertTask(":lib:lintAnalyzeDebugTestFixtures").wasFromCache()
      assertTask(":lib:lintAnalyzeDebugUnitTest").wasFromCache()
      assertTask(":java-lib:lintAnalyzeJvmMain").wasFromCache()
      assertTask(":java-lib:lintAnalyzeJvmTest").wasFromCache()
    }
  }

  /**
   * Lint analysis tasks should run again if the build file changes.
   *
   * Regression test for b/328960698.
   */
  @Test
  fun testCacheMissAfterBuildFileComment() {
    TestFileUtils.appendToFile(project1.gradlePropertiesFile, "\norg.gradle.caching=true\n")
    project1.executor().run("clean", ":app:lintDebug")
    TestFileUtils.appendToFile(project1.getSubproject("app").buildFile, "// comment")
    project1.executor().run("clean", ":app:lintDebug").apply {
      assertTask(":app:lintAnalyzeDebug").didWork()
      assertTask(":app:lintAnalyzeDebugAndroidTest").didWork()
      assertTask(":app:lintAnalyzeDebugTestFixtures").didWork()
      assertTask(":app:lintAnalyzeDebugUnitTest").didWork()
      assertTask(":feature:lintAnalyzeDebug").wasFromCache()
      assertTask(":feature:lintAnalyzeDebugAndroidTest").wasFromCache()
      assertTask(":feature:lintAnalyzeDebugUnitTest").wasFromCache()
      assertTask(":lib:lintAnalyzeDebug").wasFromCache()
      assertTask(":lib:lintAnalyzeDebugAndroidTest").wasFromCache()
      assertTask(":lib:lintAnalyzeDebugTestFixtures").wasFromCache()
      assertTask(":lib:lintAnalyzeDebugUnitTest").wasFromCache()
      assertTask(":java-lib:lintAnalyzeJvmMain").wasFromCache()
      assertTask(":java-lib:lintAnalyzeJvmTest").wasFromCache()
    }
  }

  /**
   * Moving an unchanged source file from one source root to another (e.g., src/main/java to src/main/kotlin) must invalidate the lint
   * analysis task because lint's partial results encode each file's location via the index of its source directory. Previously, the task
   * was UP-TO-DATE or FROM-CACHE after such a move, and lint reported issues at the old, nonexistent location.
   *
   * Regression test for b/566069554.
   */
  @Test fun testLintAnalysisNotReusedAfterMovingSourceRoot() = testLintAnalysisNotReusedAfterMovingSourceRoot(aggregateReports = false)

  /** Like [testLintAnalysisNotReusedAfterMovingSourceRoot], but checks the aggregated report. */
  @Test
  fun testLintAnalysisNotReusedAfterMovingSourceRootWithReportAggregation() =
    testLintAnalysisNotReusedAfterMovingSourceRoot(aggregateReports = true)

  private fun testLintAnalysisNotReusedAfterMovingSourceRoot(aggregateReports: Boolean) {
    TestFileUtils.appendToFile(project1.gradlePropertiesFile, "\norg.gradle.caching=true\n")
    val lib = project1.getSubproject(":lib")
    // Explicitly register src/main/kotlin so that this test doesn't depend on the default source directories.
    TestFileUtils.appendToFile(lib.buildFile, "\nandroid.sourceSets.main.java.srcDirs += 'src/main/kotlin'\n")
    val javaRoot = FileUtils.join(lib.projectDir, "src", "main", "java")
    val kotlinRoot = FileUtils.join(lib.projectDir, "src", "main", "kotlin")
    // Prefix with a separator so that these don't also match the java-lib module's Foo.java.
    val fooInJava = File.separator + FileUtils.join("lib", "src", "main", "java", "com", "example", "Foo.java")
    val fooInKotlin = File.separator + FileUtils.join("lib", "src", "main", "kotlin", "com", "example", "Foo.java")
    val lintReport = lintReportFile(project1, aggregateReports)
    val tasks = lintTasks("Debug", aggregateReports, ":app")

    executor(project1, aggregateReports).run(listOf("clean") + tasks)
    assertThat(lintReport).contains(fooInJava)
    assertThat(lintReport).doesNotContain(fooInKotlin)

    // Move src/main/java to src/main/kotlin, and check that the build cache entry from the first build is not reused, even though the
    // configuration cache entry is.
    Files.move(javaRoot.toPath(), kotlinRoot.toPath())
    executor(project1, aggregateReports).run(listOf("clean") + tasks).apply {
      assertConfigurationCacheHit()
      assertTask(":lib:lintAnalyzeDebug").didWork()
    }
    assertThat(lintReport).contains(fooInKotlin)
    assertThat(lintReport).doesNotContain(fooInJava)

    // Move the sources back without cleaning, and check that the task is not UP-TO-DATE, but that the (still valid) build cache entry from
    // the first build is reused.
    Files.move(kotlinRoot.toPath(), javaRoot.toPath())
    executor(project1, aggregateReports).run(tasks).apply { assertTask(":lib:lintAnalyzeDebug").wasFromCache() }
    assertThat(lintReport).contains(fooInJava)
    assertThat(lintReport).doesNotContain(fooInKotlin)
  }

  /**
   * Like [testLintAnalysisNotReusedAfterMovingSourceRoot], but both source directories exist before and after the move, and the ordered
   * sequence of (relative path, content) of all source files is unchanged, so the move is only visible in which directory each file is in.
   * This test also covers the UP-TO-DATE check, whereas [testLintAnalysisNotReusedAfterMovingSourceRoot] covers the build cache.
   *
   * Regression test for b/566069554.
   */
  @Test
  fun testLintAnalysisNotReusedAfterMovingFileBetweenExistingSourceRoots() =
    testLintAnalysisNotReusedAfterMovingFileBetweenExistingSourceRoots(aggregateReports = false)

  /** Like [testLintAnalysisNotReusedAfterMovingFileBetweenExistingSourceRoots], but checks the aggregated report. */
  @Test
  fun testLintAnalysisNotReusedAfterMovingFileBetweenExistingSourceRootsWithReportAggregation() =
    testLintAnalysisNotReusedAfterMovingFileBetweenExistingSourceRoots(aggregateReports = true)

  private fun testLintAnalysisNotReusedAfterMovingFileBetweenExistingSourceRoots(aggregateReports: Boolean) {
    TestFileUtils.appendToFile(project1.gradlePropertiesFile, "\norg.gradle.caching=true\n")
    val lib = project1.getSubproject(":lib")
    TestFileUtils.appendToFile(lib.buildFile, "\nandroid.sourceSets.main.java.srcDirs += 'src/main/kotlin'\n")
    val fooInJavaFile = FileUtils.join(lib.projectDir, "src", "main", "java", "com", "example", "Foo.java")
    val fooInKotlinFile = FileUtils.join(lib.projectDir, "src", "main", "kotlin", "com", "example", "Foo.java")
    // Zoo.java sorts after Foo.java, so the overall order of files is the same before and after moving Foo.java.
    val zooInKotlinFile = FileUtils.join(lib.projectDir, "src", "main", "kotlin", "com", "example", "Zoo.java")
    zooInKotlinFile.parentFile.mkdirs()
    zooInKotlinFile.writeText("package com.example;\n\npublic class Zoo {}\n")
    val fooInJava = File.separator + FileUtils.join("lib", "src", "main", "java", "com", "example", "Foo.java")
    val fooInKotlin = File.separator + FileUtils.join("lib", "src", "main", "kotlin", "com", "example", "Foo.java")
    val lintReport = lintReportFile(project1, aggregateReports)
    val tasks = lintTasks("Debug", aggregateReports, ":app")

    executor(project1, aggregateReports).run(tasks)
    assertThat(lintReport).contains(fooInJava)
    assertThat(lintReport).doesNotContain(fooInKotlin)

    // Move Foo.java to src/main/kotlin without cleaning, and check that the task is not UP-TO-DATE. src/main/java still exists (it contains
    // the now empty com/example directory).
    Files.move(fooInJavaFile.toPath(), fooInKotlinFile.toPath())
    executor(project1, aggregateReports).run(tasks).apply {
      assertConfigurationCacheHit()
      assertTask(":lib:lintAnalyzeDebug").didWork()
    }
    assertThat(lintReport).contains(fooInKotlin)
    assertThat(lintReport).doesNotContain(fooInJava)

    // Move Foo.java back without cleaning.
    Files.move(fooInKotlinFile.toPath(), fooInJavaFile.toPath())
    executor(project1, aggregateReports).run(tasks).apply { assertTask(":lib:lintAnalyzeDebug").wasFromCache() }
    assertThat(lintReport).contains(fooInJava)
    assertThat(lintReport).doesNotContain(fooInKotlin)
  }

  private fun executor(project: GradleTestProject, aggregateReports: Boolean) =
    project.executor().with(BooleanOption.LINT_REPORT_AGGREGATION, aggregateReports)

  /**
   * Returns the app module's debug text report that includes issues from its dependencies: the aggregated report with lint report
   * aggregation, or the textOutput report without it.
   */
  private fun lintReportFile(project: GradleTestProject, aggregateReports: Boolean) =
    project.file(if (aggregateReports) lintAggregatedTextReportPath("Debug", "app") else "app/lint-report.txt")
}
