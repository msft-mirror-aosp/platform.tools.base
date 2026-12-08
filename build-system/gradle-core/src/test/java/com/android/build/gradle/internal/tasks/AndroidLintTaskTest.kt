/*
 * Copyright (C) 2020 The Android Open Source Project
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

package com.android.build.gradle.internal.tasks

import com.android.Version
import com.android.build.gradle.internal.fixtures.FakeGradleWorkExecutor
import com.android.build.gradle.internal.fixtures.FakeLogger
import com.android.build.gradle.internal.fixtures.FakeNoOpAnalyticsService
import com.android.build.gradle.internal.lint.AndroidLintTask
import com.android.build.gradle.internal.lint.AndroidLintWorkAction
import com.android.build.gradle.internal.lint.LintMode
import com.android.build.gradle.internal.services.LintClassLoaderBuildService
import com.google.common.truth.Truth.assertThat
import javax.inject.Inject
import kotlin.test.assertFailsWith
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.workers.WorkerExecutor
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Unit tests for [AndroidLintTask]. */
class AndroidLintTaskTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private lateinit var task: AndroidLintTask

  abstract class TaskForTest @Inject constructor(testWorkerExecutor: WorkerExecutor, val testLogger: FakeLogger) : AndroidLintTask() {
    override val workerExecutor = testWorkerExecutor

    override fun getLogger() = testLogger
  }

  @Before
  fun setUp() {
    val project = ProjectBuilder.builder().withProjectDir(temporaryFolder.root).build()
    task =
      project.tasks
        .register(
          "androidLintTask",
          TaskForTest::class.java,
          FakeGradleWorkExecutor(project.objects, temporaryFolder.newFolder()),
          object : FakeLogger() {
            override fun warn(message: String) {
              warnings.add(message)
            }
          },
        )
        .get()
    task.analyticsService.set(FakeNoOpAnalyticsService())
  }

  @Test
  fun testGenerateCommandLineArguments() {
    task.autoFix.set(false)
    task.fatalOnly.set(false)
    task.systemPropertyInputs.javaHome.set("javaHome")
    task.androidSdkHome.set("androidSdkHome")
    task.intermediateTextReport.set(temporaryFolder.newFile())
    task.textReportEnabled.set(false)
    task.htmlReportEnabled.set(false)
    task.xmlReportEnabled.set(false)
    task.sarifReportEnabled.set(false)
    task.printStackTrace.set(true)
    task.lintTool.lintCacheDirectory.set(temporaryFolder.newFolder())
    task.lintTool.versionKey.set(Version.ANDROID_TOOLS_BASE_VERSION + "_foo")
    task.lintMode.set(LintMode.REPORTING)
    task.missingBaselineIsEmptyBaseline.set(true)
    task.baselineOmitLineNumbers.set(true)
    task.offline.set(true)
    val commandLineArguments = task.generateCommandLineArguments().joinToString(" ")
    assertThat(commandLineArguments).contains("--client-id gradle")
    assertThat(commandLineArguments).contains("--client-name AGP")
    assertThat(commandLineArguments).contains("--client-version ${Version.ANDROID_GRADLE_PLUGIN_VERSION}")
    assertThat(commandLineArguments).contains("--missing-baseline-is-empty-baseline")
    assertThat(commandLineArguments).contains("--offline")
    assertThat(commandLineArguments).contains("--stacktrace")
    assertThat(commandLineArguments).contains("--baseline-omit-line-numbers")
    assertThat(commandLineArguments).doesNotContain("--html-v2")
  }

  @Test
  fun testGenerateCommandLineArgumentsWithHtmlV2() {
    task.autoFix.set(false)
    task.fatalOnly.set(false)
    task.systemPropertyInputs.javaHome.set("javaHome")
    task.androidSdkHome.set("androidSdkHome")
    task.intermediateTextReport.set(temporaryFolder.newFile())
    task.textReportEnabled.set(false)
    task.htmlReportEnabled.set(true)
    task.htmlReportOutputFile.set(temporaryFolder.newFile())
    task.xmlReportEnabled.set(false)
    task.sarifReportEnabled.set(false)
    task.printStackTrace.set(true)
    task.lintTool.lintCacheDirectory.set(temporaryFolder.newFolder())
    task.lintTool.versionKey.set(Version.ANDROID_TOOLS_BASE_VERSION + "_foo")
    task.lintMode.set(LintMode.REPORTING)
    task.missingBaselineIsEmptyBaseline.set(true)
    task.baselineOmitLineNumbers.set(true)
    task.offline.set(true)
    task.useHtmlV2.set(true)

    val commandLineArguments = task.generateCommandLineArguments()
    assertThat(commandLineArguments).contains("--html-v2")
    assertThat(commandLineArguments).doesNotContain("--html")
  }

  @Test
  fun testGetUpdateBaselineWarningForAndroidProject() {
    assertThat(AndroidLintTask.getUpdateBaselineWarning(topLevelLintDsl = false))
      .isEqualTo(
        """
        No baseline file is specified, so no baseline file will be created.

        Please specify a baseline file in the build.gradle file like so:

        ```
        android {
            lint {
                baseline = file("lint-baseline.xml")
            }
        }
        ```
        """
          .trimIndent()
      )
  }

  @Test
  fun testGetUpdateBaselineWarningForTopLevelLintDsl() {
    assertThat(AndroidLintTask.getUpdateBaselineWarning(topLevelLintDsl = true))
      .isEqualTo(
        """
        No baseline file is specified, so no baseline file will be created.

        Please specify a baseline file in the build.gradle file like so:

        ```
        lint {
            baseline = file("lint-baseline.xml")
        }
        ```
        """
          .trimIndent()
      )
  }

  @Test
  fun testUpdateBaselineActionWarnsWithTopLevelLintDslForKmpAndroid() {
    val classLoaderService = LintClassLoaderBuildService.RegistrationAction(task.project).execute()
    task.lintTool.lintClassLoaderBuildService.set(classLoaderService)
    task.lintMode.set(LintMode.UPDATE_BASELINE)
    task.android.set(true)
    task.topLevelLintDsl.set(true)

    task.taskAction()

    assertThat((task as TaskForTest).testLogger.warnings)
      .containsExactly(
        """
        No baseline file is specified, so no baseline file will be created.

        Please specify a baseline file in the build.gradle file like so:

        ```
        lint {
            baseline = file("lint-baseline.xml")
        }
        ```
        """
          .trimIndent()
      )
  }

  @Test
  fun testMaybeThrowExceptionForKmpAndroid() {
    val e =
      assertFailsWith<RuntimeException> {
        AndroidLintWorkAction.maybeThrowException(
          execResult = AndroidLintWorkAction.ERRNO_ERRORS,
          android = true,
          fatalOnly = false,
          lintMode = LintMode.REPORTING,
          abbreviatedLintOutput = "Foo",
          hasBaseline = false,
          topLevelLintDsl = true,
        )
      }
    assertThat(e)
      .hasMessageThat()
      .isEqualTo(
        """
        Lint found errors in the project; aborting build.

        Fix the issues identified by lint, or create a baseline to see only new errors.
        To create a baseline, run `gradlew updateLintBaseline` after adding the following to the module's build.gradle file:
        ```
        lint {
            baseline = file("lint-baseline.xml")
        }
        ```
        For more details, see https://developer.android.com/studio/write/lint#snapshot

        Foo
        """
          .trimIndent()
      )
  }
}
