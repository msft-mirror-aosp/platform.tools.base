/*
 * Copyright (C) 2018 The Android Open Source Project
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

package com.android.build.gradle.integration.lint;

import static com.android.build.gradle.integration.common.truth.ScannerSubject.assertThat;
import static com.android.testutils.truth.PathSubject.assertThat;

import static com.google.common.truth.Truth.assertThat;

import com.android.build.gradle.integration.common.fixture.GradleBuildResult;
import com.android.build.gradle.integration.common.fixture.GradleTaskExecutor;
import com.android.build.gradle.integration.common.fixture.GradleTestProject;
import com.android.build.gradle.integration.common.runner.FilterableParameterized;
import com.android.build.gradle.options.BooleanOption;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

/** Integration test for lint analyzing Kotlin code from Gradle. */
@RunWith(FilterableParameterized.class)
public class LintKotlinTest {

    @Parameterized.Parameters(name = "runLintInProcess = {0}, aggregateReports = {1}")
    public static List<Object[]> getParameters() {
        return LintReportAggregationTestUtils.withAndWithoutReportAggregation(
                List.of(new Object[] {true}, new Object[] {false}));
    }

    @Parameterized.Parameter(0)
    public boolean runLintInProcess;

    @Parameterized.Parameter(1)
    public boolean aggregateReports;

    @Rule
    public final GradleTestProject project =
            GradleTestProject.builder()
                    .fromTestProject("lintKotlin")
                    .create();

    @Test
    public void checkFindErrors() throws Exception {
        getExecutor().expectFailure().run("clean", ":app:lintDebug");
        GradleBuildResult result = getExecutor().expectFailure().run(":app:lintDebug");
        String reportTask =
                LintReportAggregationTestUtils.lintLocalReportTask(
                        "Debug", aggregateReports, ":app");
        assertThat(result.getFailedTasks()).contains(":app:lintDebug");
        assertThat(result.getUpToDateTasks()).contains(reportTask);
        assertThat(result.getFailedTasks()).doesNotContain(reportTask);

        Throwable exception = result.getException();
        while (exception.getCause() != null && exception.getCause() != exception) {
            exception = exception.getCause();
        }
        assertThat(exception.getMessage())
                .contains("Lint found errors in the project; aborting build");

        assertThat(result.getStdout()).contains("Lint found 9 errors, 4 warnings. First failure:");
        assertThat(result.getStdout())
                .contains(
                        "AndroidManifest.xml:5: Error: Class referenced "
                                + "in the manifest, com.example.android.lint.kotlin.MainActivity, "
                                + "was not found in the project or the libraries [MissingClass]");

        File lintReport = project.file("app/lint-report.xml");
        assertThat(lintReport)
                .contains(
                        "errorLine1=\"    public SampleFragment(String foo) { // Deliberate lint"
                                + " error\"");
        assertThat(lintReport).contains("id=\"ValidFragment\"");
        assertThat(lintReport).doesNotContain("id=\"CallSuper\"");

        File lintResults = project.file("app/build/reports/lint-results.txt");
        assertThat(lintResults).contains("9 errors, 4 warnings");
        // lib_activity_layout.xml is only in the library module, which the local report excludes
        // because checkDependencies is false.
        assertThat(lintResults).doesNotContain("lib_activity_layout.xml");

        if (aggregateReports) {
            checkAggregatedReport();
        }
    }

    /**
     * Checks that the aggregated report fails the build like the local one, and that it contains
     * both the app's and the library's issues.
     */
    private void checkAggregatedReport() throws Exception {
        GradleBuildResult result = getExecutor().expectFailure().run(":app:lintAggregatedDebug");
        String reportTask =
                LintReportAggregationTestUtils.lintAggregatedReportTask("Debug", ":app");
        result.assertTask(":app:lintAggregatedDebug").failed();
        result.assertTask(reportTask).didWork();
        assertThat(result.getFailedTasks()).doesNotContain(reportTask);
        result.assertErrorContains("Lint found errors in the project; aborting build.");

        File reportFile =
                project.file(
                        LintReportAggregationTestUtils.lintAggregatedTextReportPath(
                                "Debug", "app"));
        assertThat(reportFile)
                .contains(
                        "AndroidManifest.xml:5: Error: Class referenced in the manifest,"
                                + " com.example.android.lint.kotlin.MainActivity, was not found"
                                + " in the project or the libraries [MissingClass]");
        String report = Files.readString(reportFile.toPath());
        // SampleFragment.java is only in the app module.
        assertThat(report)
                .containsMatch("SampleFragment\\.java:\\d+: Error: .*\\[ValidFragment\\]");
        // lib_activity_layout.xml is only in the library module.
        assertThat(report)
                .containsMatch("lib_activity_layout\\.xml:\\d+: Warning: .*\\[HardcodedText\\]");
    }

    private GradleTaskExecutor getExecutor() {
        return project.executor()
                .with(BooleanOption.RUN_LINT_IN_PROCESS, runLintInProcess)
                .with(BooleanOption.LINT_REPORT_AGGREGATION, aggregateReports);
    }
}
