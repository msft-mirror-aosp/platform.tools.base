/*
 * Copyright (C) 2017 The Android Open Source Project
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

import static com.android.build.gradle.integration.lint.LintReportAggregationTestUtils.lintAggregatedTextReportPath;
import static com.android.build.gradle.integration.lint.LintReportAggregationTestUtils.lintReportTasks;
import static com.android.build.gradle.integration.lint.LintReportAggregationTestUtils.lintTasks;
import static com.android.build.gradle.options.BooleanOption.LINT_ANALYSIS_PER_COMPONENT;
import static com.android.testutils.truth.PathSubject.assertThat;

import static com.google.common.truth.Truth.assertThat;

import com.android.build.gradle.integration.common.fixture.GradleBuildResult;
import com.android.build.gradle.integration.common.fixture.GradleTaskExecutor;
import com.android.build.gradle.integration.common.fixture.GradleTestProject;
import com.android.build.gradle.integration.common.utils.TestFileUtils;
import com.android.build.gradle.options.BooleanOption;

import com.google.common.collect.ImmutableList;

import kotlin.io.FilesKt;
import kotlin.text.Charsets;

import org.jetbrains.annotations.NotNull;
import org.junit.Rule;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/**
 * Integration test for running lint from gradle on a model with java (including indirect java)
 * dependencies, as well as dependencies that are not the hardcoded string "compile".
 *
 * <p>Tip: To execute just this test run:
 *
 * <pre>
 *     $ cd tools
 *     $ ./gradlew :base:build-system:integration-test:lint:test --tests=LintDependencyModelTest
 * </pre>
 */
public class LintDependencyModelTest {

    @Rule
    public final GradleTestProject project =
            GradleTestProject.builder()
                    .fromTestProject("lintDeps")
                    .create();

    @Test
    public void checkFindNestedResult() throws Exception {
        checkFindNestedResult(false);
    }

    /** Like {@link #checkFindNestedResult()}, but checks the aggregated report. */
    @Test
    public void checkFindNestedResultWithReportAggregation() throws Exception {
        checkFindNestedResult(true);
    }

    private void checkFindNestedResult(boolean aggregateReports) throws Exception {
        ImmutableList<String> tasks =
                ImmutableList.<String>builder()
                        .add(":app:clean")
                        .addAll(lintTasks("Debug", aggregateReports, ":app"))
                        .build();
        // Run twice to catch issues with configuration caching
        getExecutor(aggregateReports).run(tasks);
        getExecutor(aggregateReports).run(tasks);
        project.getBuildResult().assertConfigurationCacheHit();

        String textReport = readTextReportToString(aggregateReports);

        // Library dependency graph:
        //        ----------app----------
        //       /            \          \            depends on
        //   javalib2      androidlib    javalib
        //          \     /         \                 which depend on
        //        indirectlib      indirectlib2

        // All five libraries will trigger the SdCardPath detector.
        // The lint.xml in androidLib marks it as information, which applies to indirectLib2.
        // However, indirectlib is reachable via two projects (javalib2 and androidlib) so it's
        // ambiguous which should apply. (TODO: b/160392650: decide on a deterministic semantic)

        // We've configured SdCardPath to be an error, so we expect to see it
        // in androidlib and indirectlib2 as error; in indirectlib1 there's more
        // ambiguity since it's imported from two contexts and either is fine.

        assertThat(textReport)
                .contains(
                        "androidlib/src/main/java/com/example/mylibrary/MyClass.java:4: Hint: Do"
                                + " not hardcode");
        assertThat(textReport)
                .contains(
                        "javalib/src/main/java/com/example/MyClass.java:4: Warning: Do not"
                                + " hardcode");
        assertThat(textReport)
                .contains(
                        "javalib2/src/main/java/com/example2/MyClass.java:4: Warning: Do not"
                                + " hardcode");
        // This issue is turned off in javalib but still returns to (default) enabled when
        // processing
        // its sibling
        assertThat(textReport)
                .contains(
                        "javalib2/src/main/java/com/example2/MyClass.java:5: Warning: Use"
                                + " Boolean.valueOf(false)");
        assertThat(textReport)
                .doesNotContain(
                        "javalib/src/main/java/com/example/MyClass.java:5: Warning: Use"
                                + " Boolean.valueOf(false)");
        // TODO(b/182859396): These 2 should be informational, as explained in comments above
        assertThat(textReport)
                .contains(
                        "indirectlib/src/main/java/com/example/MyClass2.java:4: Warning: Do not"
                                + " hardcode");
        assertThat(textReport)
                .contains(
                        "indirectlib2/src/main/java/com/example2/MyClass2.java:4: Warning: Do not"
                                + " hardcode");
    }

    @Test
    public void checkLintUpToDate() throws Exception {
        checkLintUpToDate(false);
    }

    /** Like {@link #checkLintUpToDate()}, but also checks the aggregated report task. */
    @Test
    public void checkLintUpToDateWithReportAggregation() throws Exception {
        checkLintUpToDate(true);
    }

    private void checkLintUpToDate(boolean aggregateReports) throws Exception {
        ImmutableList<String> tasks =
                ImmutableList.<String>builder()
                        .addAll(lintReportTasks("Debug", aggregateReports, ":app"))
                        .add(
                                ":app:lintAnalyzeDebug",
                                ":app:lintAnalyzeDebugAndroidTest",
                                ":app:lintAnalyzeDebugUnitTest",
                                ":androidlib:lintAnalyzeDebug",
                                ":androidlib:lintAnalyzeDebugAndroidTest",
                                ":androidlib:lintAnalyzeDebugUnitTest",
                                ":javalib:lintAnalyzeJvmMain",
                                ":javalib:lintAnalyzeJvmTest",
                                ":javalib2:lintAnalyzeJvmMain",
                                ":javalib2:lintAnalyzeJvmTest",
                                ":indirectlib:lintAnalyzeJvmMain",
                                ":indirectlib:lintAnalyzeJvmTest",
                                ":indirectlib2:lintAnalyzeJvmMain",
                                ":indirectlib2:lintAnalyzeJvmTest")
                        .build();

        List<String> lintTaskPaths = lintTasks("Debug", aggregateReports, ":app");
        GradleBuildResult firstResult = getExecutor(aggregateReports).run(lintTaskPaths);
        tasks.forEach(taskName -> firstResult.assertTask(taskName).didWork());
        String textReport = readTextReportToString(aggregateReports);
        // TODO(b/182859396): There should be 5 warnings; see TODO in checkFindNestedResult().
        assertThat(textReport).contains("0 errors, 6 warnings");

        GradleBuildResult secondResult = getExecutor(aggregateReports).run(lintTaskPaths);
        tasks.forEach(taskName -> secondResult.assertTask(taskName).wasUpToDate());
    }

    /**
     * With lint report aggregation, the local report only contains the app module's issues, and the
     * aggregated report also contains the issues from the app's dependencies.
     */
    @Test
    public void checkLocalReportExcludesDependencyIssues() throws Exception {
        getExecutor(true).run(lintTasks("Debug", true, ":app"));

        String localReport = readReportToString(project.file("app/lint-report.txt"));
        String aggregatedReport = readTextReportToString(true);
        // Make sure the local report is a complete report, so that the doesNotContain checks below
        // can't pass on an empty or truncated file.
        assertThat(localReport).containsMatch("(\\d+ errors?, \\d+ warnings?|No issues found)");
        List<String> dependencyFiles =
                Arrays.asList(
                        "androidlib/src/main/java/com/example/mylibrary/MyClass.java",
                        "javalib/src/main/java/com/example/MyClass.java",
                        "javalib2/src/main/java/com/example2/MyClass.java",
                        "indirectlib/src/main/java/com/example/MyClass2.java",
                        "indirectlib2/src/main/java/com/example2/MyClass2.java");
        for (String dependencyFile : dependencyFiles) {
            assertThat(localReport).doesNotContain(dependencyFile);
            assertThat(aggregatedReport).contains(dependencyFile);
        }
    }

    // Regression test for b/187964502
    @Test
    public void testMultipleJavaModuleDependencies() throws Exception {
        testMultipleJavaModuleDependencies(false);
    }

    /**
     * Like {@link #testMultipleJavaModuleDependencies()}, but with lint report aggregation, in
     * which case both the local and the aggregated report tasks consume the report lint model.
     */
    @Test
    public void testMultipleJavaModuleDependenciesWithReportAggregation() throws Exception {
        testMultipleJavaModuleDependencies(true);
    }

    private void testMultipleJavaModuleDependencies(boolean aggregateReports) throws Exception {
        TestFileUtils.searchAndReplace(
                project.getSubproject("app").getBuildFile(),
                "checkDependencies = true",
                "checkDependencies = false");

        getExecutor(aggregateReports).run(lintTasks("Debug", aggregateReports, ":app"));

        File lintModelDir =
                project.getSubproject("app")
                        .getIntermediatesDir()
                        .toPath()
                        .resolve("lint_report_lint_model/debug/generateDebugLintReportModel")
                        .toFile();
        assertThat(lintModelDir).isDirectory();

        File librariesModelFile = new File(lintModelDir, "debug-artifact-libraries.xml");
        assertThat(librariesModelFile).isFile();
        List<String> expectedStrings =
                Arrays.asList(
                        "project=\":javalib\"",
                        "project=\":javalib2\"",
                        "project=\":indirectlib\"",
                        "project=\":indirectlib2\"");
        for (String expectedString : expectedStrings) {
            assertThat(String.join("\n", Files.readAllLines(librariesModelFile.toPath())))
                    .contains(expectedString);
        }
    }

    @Test
    public void testLintAnalysisDoesWorkWhenDependencyPartialResultsChange() throws Exception {
        project.executor().with(LINT_ANALYSIS_PER_COMPONENT, true).run(":app:lintDebug");

        TestFileUtils.searchAndReplace(
                project.getSubproject("javalib").file("lint.xml"), "ignore", "information");

        GradleBuildResult result =
                project.executor().with(LINT_ANALYSIS_PER_COMPONENT, true).run(":app:lintDebug");
        // The app's lint analysis task does work in this case because the partial results from the
        // javalib module are different after tweaking its lint.xml file.
        result.assertTask(":app:lintAnalyzeDebug").didWork();
    }

    private GradleTaskExecutor getExecutor(boolean aggregateReports) {
        return project.executor().with(BooleanOption.LINT_REPORT_AGGREGATION, aggregateReports);
    }

    /**
     * Returns the app's debug text report that includes issues from its dependencies: the
     * aggregated report with lint report aggregation, or the textOutput report without it.
     */
    @NotNull
    private String readTextReportToString(boolean aggregateReports) {
        return readReportToString(
                project.file(
                        aggregateReports
                                ? lintAggregatedTextReportPath("Debug", "app")
                                : "app/lint-report.txt"));
    }

    @NotNull
    private static String readReportToString(@NotNull File textReportFile) {
        String textReport =
                FilesKt.readText(textReportFile, Charsets.UTF_8)
                        // Allow searching for substrings in Windows file reports as well
                        .replace("\\", "/");
        return textReport;
    }
}
