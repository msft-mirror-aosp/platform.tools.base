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

package com.android.build.gradle.integration.testing.screenshot

import com.android.build.gradle.integration.common.fixture.GradleBuildResult
import com.android.build.gradle.integration.common.fixture.project.GradleBuild
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.GradleBuildDefinition
import com.android.build.gradle.options.BooleanOption
import com.android.testutils.truth.PathSubject.assertThat
import com.google.common.truth.Truth.assertThat
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Checks when Gradle reuses the outputs of the tasks of a screenshot test suite: the validation task is up to date and cacheable like a
 * Gradle `Test` task, and the update task is up to date but never stored in or loaded from the build cache.
 */
class ScreenshotTestSuiteCachingTest {

  @get:Rule val buildCacheDir = TemporaryFolder()

  // Both copies of the project have the same root project name, but not the same directory.
  @get:Rule val rule = GradleRule.from(folderName = "projectCopy1", logicalName = PROJECT_NAME) { createProject() }

  @get:Rule val relocatedRule = GradleRule.from(folderName = "projectCopy2", logicalName = PROJECT_NAME) { createProject() }

  private fun GradleBuildDefinition.createProject() {
    // No module specific jar on the buildscript class path, so that both copies of the project load AGP from the same class path, which is
    // part of the cache key of the tasks.
    androidApplication { setupScreenshotTestSuiteProject(addEmptyJarToClassPath = false, targetVariants = listOf("debug")) }

    gradleProperties {
      add(BooleanOption.ENABLE_SCREENSHOT_TEST, true)
      add(BooleanOption.TEST_SUITE_SUPPORT, true)
    }
  }

  private val updateTask = getTestSuiteUpdateTaskName()
  private val validateTask = getTestSuiteValidateTaskName()

  @Test
  fun validationIsUpToDateUntilAnInputChanges() {
    val build = rule.build
    val appProject = build.androidApplication()

    build.updateReferenceImageWithTestSuite().assertTask(updateTask).didWork()
    build.updateReferenceImageWithTestSuite().assertTask(updateTask).wasUpToDate()

    build.validateScreenshotTestWithTestSuite().assertTask(validateTask).didWork()
    build.validateScreenshotTestWithTestSuite().assertTask(validateTask).wasUpToDate()

    // Overwrite one reference image with a visually distinct preview (default size vs 800x800dp) so validation fails, and verify the next
    // build runs again because the task failed previously.
    val referenceDir = getTestSuiteReferenceDir(appProject, "pkg.name.ExampleTest")
    val changedImage = referenceDir.resolve(EXPECTED_EXAMPLE_TEST_REFERENCE_IMAGES[0]).toFile()
    val differentImage = referenceDir.resolve(EXPECTED_EXAMPLE_TEST_REFERENCE_IMAGES[1]).toFile()
    assertThat(changedImage.readBytes().contentEquals(differentImage.readBytes())).isFalse()
    val originalImage = buildCacheDir.newFile("original.png")
    changedImage.copyTo(originalImage, overwrite = true)
    differentImage.copyTo(changedImage, overwrite = true)
    build.validateScreenshotTestWithTestSuite(expectFailure = true).assertTask(validateTask).failed()
    build.validateScreenshotTestWithTestSuite(expectFailure = true).assertTask(validateTask).failed()

    originalImage.copyTo(changedImage, overwrite = true)
    build.validateScreenshotTestWithTestSuite().assertTask(validateTask).didWork()
    build.validateScreenshotTestWithTestSuite().assertTask(validateTask).wasUpToDate()

    // A changed preview runs the validation again, and the update task too.
    modifyPreviewSourceFiles(appProject)
    build.validateScreenshotTestWithTestSuite(expectFailure = true).assertTask(validateTask).failed()
    build.updateReferenceImageWithTestSuite().assertTask(updateTask).didWork()
    build.validateScreenshotTestWithTestSuite().assertTask(validateTask).didWork()
  }

  @Test
  fun validationIsLoadedFromBuildCacheButUpdateIsNot() {
    val build = rule.build { settings { enableLocalCache(buildCacheDir.root.toPath()) } }
    val appProject = build.androidApplication()

    build.updateWithBuildCache().assertTask(updateTask).didWork()
    build.validateWithBuildCache().assertTask(validateTask).didWork()

    build.sstExecutor().run("clean")
    build.updateWithBuildCache().assertTask(updateTask).didWork()
    build.validateWithBuildCache().assertTask(validateTask).wasFromCache()
    assertThat(getTestSuiteHtmlReportIndexFile(appProject)).exists()
    assertThat(getTestSuiteRenderedDir(appProject, "pkg.name.ExampleTest").listDirectoryEntries().map { it.name })
      .containsExactlyElementsIn(EXPECTED_EXAMPLE_TEST_REFERENCE_IMAGES)

    // The same project in another directory loads the validation from the cache: the task is relocatable.
    val relocatedBuild = relocatedRule.build { settings { enableLocalCache(buildCacheDir.root.toPath()) } }
    val relocatedApp = relocatedBuild.androidApplication()
    relocatedBuild.updateWithBuildCache().assertTask(updateTask).didWork()
    relocatedBuild.validateWithBuildCache().assertTask(validateTask).wasFromCache()
    assertThat(getTestSuiteHtmlReportIndexFile(relocatedApp)).exists()
    assertThat(getTestSuiteRenderedDir(relocatedApp, "pkg.name.ExampleTest").listDirectoryEntries().map { it.name })
      .containsExactlyElementsIn(EXPECTED_EXAMPLE_TEST_REFERENCE_IMAGES)
  }

  @Test
  fun updateAndValidationRunInOneBuild() {
    val build = rule.build

    // Request validate before update on the command line to prove mustRunAfter reorders them and satisfies implicit dependency validation.
    val result = build.sstExecutor().run(validateTask, updateTask)

    result.assertTask(updateTask).didWork()
    result.assertTask(validateTask).didWork()
    result.assertTask(validateTask).ranAfter(updateTask)
  }

  private companion object {
    const val PROJECT_NAME = "screenshotProject"
  }

  private fun GradleBuild.updateWithBuildCache(): GradleBuildResult = sstExecutor().withArgument("--build-cache").run(updateTask)

  private fun GradleBuild.validateWithBuildCache(): GradleBuildResult =
    sstExecutor().withArgument("--build-cache").withArgument("-Dorg.gradle.caching.debug=true").run(validateTask)
}
