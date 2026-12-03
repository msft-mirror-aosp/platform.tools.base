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

package com.android.build.gradle.integration.lint

import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.PluginType
import com.android.build.gradle.options.BooleanOption
import com.android.testutils.truth.PathSubject.assertThat
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Integration test for lint report aggregation and HTML v2 in the standalone lint plugin. */
@RunWith(Parameterized::class)
class LintStandaloneReportAggregationTest(private val lintAnalysisPerComponent: Boolean) {

  companion object {
    @Parameterized.Parameters(name = "lintAnalysisPerComponent_{0}") @JvmStatic fun params() = listOf(true, false)
  }

  @get:Rule
  val rule = GradleRule.from {
    javaLibrary(":java-lib1") {
      applyPlugin(PluginType.LINT) {
        checkDependencies = false
        abortOnError = false
        textReport = true
        disable += "JavaPluginLanguageLevel"
      }
      dependencies { implementation(project(":java-lib2")) }
      files.add(
        "src/main/java/com/example/lib1/Lib1Class.java",
        "package com.example.lib1;\npublic class Lib1Class {\n    public Boolean getOne() {\n        return new Boolean(true);\n    }\n}\n",
      )
    }
    javaLibrary(":java-lib2") {
      applyPlugin(PluginType.LINT) { disable += "JavaPluginLanguageLevel" }
      files.add(
        "src/main/java/com/example/lib2/Lib2Class.java",
        "package com.example.lib2;\npublic class Lib2Class {\n    public Boolean getTwo() {\n        return new Boolean(true);\n    }\n}\n",
      )
    }
  }

  private fun executor(aggregation: Boolean = true) =
    rule.build.executor
      .with(BooleanOption.LINT_ANALYSIS_PER_COMPONENT, lintAnalysisPerComponent)
      .with(BooleanOption.LINT_REPORT_AGGREGATION, aggregation)

  private fun expectedUseValueOfReport(vararg files: File, severity: String = "Warning", filteredByBaseline: File? = null): String =
    buildString {
      filteredByBaseline?.let {
        appendLine(
          "${it.absolutePath}: Hint: 1 warning was filtered out because it is listed in the baseline file, ${it.name} [LintBaseline]"
        )
      }
      for (file in files) {
        appendLine("${file.absolutePath}:4: $severity: Use Boolean.valueOf(true) instead [UseValueOf]")
        appendLine("        return new Boolean(true);")
        appendLine("               ~~~~~~~~~~~~~~~~~")
      }
      append(
        "\n   Explanation for issues of type \"UseValueOf\":\n" +
          "   You should not call the constructor for wrapper classes directly, such\n" +
          "   as`new Integer(42)`. Instead, call the valueOf factory method, such as\n" +
          "   Integer.valueOf(42). This will typically use less memory because common\n" +
          "   integers such as 0 and 1 will share a single instance.\n\n"
      )
      append(if (severity == "Error") "${files.size} error" else "0 errors, ${files.size} warning${if (files.size == 1) "" else "s"}")
      filteredByBaseline?.let { append(" (and 1 warning filtered by baseline ${it.name})") }
    }

  @Test
  fun testLintReportAggregationDisabledPreservesExistingBehavior() {
    val build = rule.build
    val result = executor(aggregation = false).run(":java-lib1:lint")

    assertThat(result.tasks).containsAtLeast(":java-lib1:lintReportJvm", ":java-lib1:lintJvm")
    assertThat(result.tasks)
      .containsNoneOf(":java-lib1:createLocalLintReportJvm", ":java-lib1:createAggregatedLintReportJvm", ":java-lib1:lintAggregatedJvm")

    val lib1File = build.javaLibrary(":java-lib1").resolve("src/main/java/com/example/lib1/Lib1Class.java").toFile()
    val reportsDir = build.javaLibrary(":java-lib1").buildDir.resolve("reports")
    assertThat(reportsDir.resolve("lint-results.txt")).contentWithUnixLineSeparatorsIsExactly(expectedUseValueOfReport(lib1File))
    assertThat(reportsDir.resolve("lint-results.html")).apply {
      exists()
      doesNotContain("<title>Lint Report Without Dependencies</title>")
      doesNotContain("const lintReport = {")
    }
    assertThat(reportsDir.resolve("local-lint-results.txt")).doesNotExist()
    assertThat(reportsDir.resolve("aggregated-lint-results.txt")).doesNotExist()
  }

  @Test
  fun testLintReportAggregationEnabled() {
    val build = rule.build
    build.javaLibrary(":java-lib1").reconfigure {
      reconfigurePlugin(PluginType.LINT) {
        checkDependencies = true
        textOutput = projectDotFile("copied-lint-results.txt")
      }
    }
    val result = executor().run(":java-lib1:lint")
    assertThat(result.tasks)
      .containsAtLeast(
        ":java-lib1:createLocalLintReportJvm",
        ":java-lib1:createAggregatedLintReportJvm",
        ":java-lib1:lintJvm",
        ":java-lib1:lintAggregatedJvm",
        ":java-lib1:copyJvmLintReports",
      )
    assertThat(result.tasks).doesNotContain(":java-lib1:lintReportJvm")

    executor().run(":java-lib1:lint").apply {
      assertConfigurationCacheHit()
      assertTask(":java-lib1:createLocalLintReportJvm").wasUpToDate()
      assertTask(":java-lib1:createAggregatedLintReportJvm").wasUpToDate()
    }

    val lib1File = build.javaLibrary(":java-lib1").resolve("src/main/java/com/example/lib1/Lib1Class.java").toFile()
    val lib2File = build.javaLibrary(":java-lib2").resolve("src/main/java/com/example/lib2/Lib2Class.java").toFile()
    val expectedLocalText = expectedUseValueOfReport(lib1File)
    val reportsDir = build.javaLibrary(":java-lib1").buildDir.resolve("reports")

    assertThat(reportsDir.resolve("local-lint-results.txt")).contentWithUnixLineSeparatorsIsExactly(expectedLocalText)
    assertThat(reportsDir.resolve("aggregated-lint-results.txt"))
      .contentWithUnixLineSeparatorsIsExactly(expectedUseValueOfReport(lib1File, lib2File))
    assertThat(build.javaLibrary(":java-lib1").resolve("copied-lint-results.txt")).contentWithUnixLineSeparatorsIsExactly(expectedLocalText)
    assertThat(reportsDir.resolve("lint-results.txt")).doesNotExist()

    assertThat(reportsDir.resolve("local-lint-results.html"))
      .containsAllOf("<title>Lint Report Without Dependencies</title>", "const lintReport = {")
    assertThat(reportsDir.resolve("aggregated-lint-results.html"))
      .containsAllOf("<title>Lint Report With Dependencies</title>", "const lintReport = {")
    for (name in
      listOf("local-lint-results.xml", "aggregated-lint-results.xml", "local-lint-results.sarif", "aggregated-lint-results.sarif")) {
      assertThat(reportsDir.resolve(name)).exists()
    }
  }

  @Test
  fun testLintReportAggregationAbortOnError() {
    val build = rule.build
    build.javaLibrary(":java-lib1").files.update("src/main/java/com/example/lib1/Lib1Class.java") {
      searchAndReplace("return new Boolean(true);", "return Boolean.TRUE;")
    }
    build.javaLibrary(":java-lib1").reconfigure {
      reconfigurePlugin(PluginType.LINT) {
        error += "UseValueOf"
        abortOnError = true
      }
    }
    executor().run(":java-lib1:lintJvm").apply {
      assertTask(":java-lib1:createLocalLintReportJvm").didWork()
      assertTask(":java-lib1:lintJvm").didWork()
    }

    val result = executor().expectFailure().run(":java-lib1:lint")
    assertThat(result.failedTasks).containsExactly(":java-lib1:lintAggregatedJvm")
    val lib2File = build.javaLibrary(":java-lib2").resolve("src/main/java/com/example/lib2/Lib2Class.java").toFile()
    result.assertOutputContains(expectedUseValueOfReport(lib2File, severity = "Error"))
  }

  @Test
  fun testLintReportAggregationUpdateLintBaseline() {
    val build = rule.build
    build.javaLibrary(":java-lib1").reconfigure { reconfigurePlugin(PluginType.LINT) { checkDependencies = true } }
    executor().with(BooleanOption.LINT_DEFAULT_BASELINE_CONVENTION, true).run(":java-lib1:updateLintBaseline")

    val baselineFile = build.javaLibrary(":java-lib1").resolve("lint-baseline.xml")
    assertThat(baselineFile).apply {
      exists()
      contains("Lib1Class.java")
      doesNotContain("Lib2Class.java")
    }
  }

  @Test
  fun testLintReportAggregationMissingExplicitBaseline() {
    val build = rule.build
    build.javaLibrary(":java-lib1").reconfigure {
      reconfigurePlugin(PluginType.LINT) {
        checkDependencies = true
        baseline = projectDotFile("explicit-baseline.xml")
      }
    }
    val baselineFile = build.javaLibrary(":java-lib1").resolve("explicit-baseline.xml")
    val reportsDir = build.javaLibrary(":java-lib1").buildDir.resolve("reports")
    val lib1File = build.javaLibrary(":java-lib1").resolve("src/main/java/com/example/lib1/Lib1Class.java").toFile()
    val lib2File = build.javaLibrary(":java-lib2").resolve("src/main/java/com/example/lib2/Lib2Class.java").toFile()
    fun exec() = executor().with(BooleanOption.MISSING_LINT_BASELINE_IS_EMPTY_BASELINE, false)

    // Running only aggregated reporting must not auto-create the missing baseline with dependency issues.
    exec().run(":java-lib1:lintAggregatedJvm")
    assertThat(baselineFile).doesNotExist()
    assertThat(reportsDir.resolve("aggregated-lint-results.txt"))
      .contentWithUnixLineSeparatorsIsExactly(expectedUseValueOfReport(lib1File, lib2File))

    // Running :lint creates the local-only baseline cleanly without racing with aggregated reporting.
    val firstLint = exec().expectFailure().run(":java-lib1:lint")
    assertThat(firstLint.failedTasks).containsExactly(":java-lib1:lintJvm")
    firstLint.assertErrorContains("Aborting build since new baseline file was created")
    if (":java-lib1:createAggregatedLintReportJvm" in firstLint.tasks) {
      assertThat(firstLint.tasks.indexOf(":java-lib1:createLocalLintReportJvm"))
        .isLessThan(firstLint.tasks.indexOf(":java-lib1:createAggregatedLintReportJvm"))
    }
    assertThat(baselineFile).apply {
      exists()
      contains("Lib1Class.java")
      doesNotContain("Lib2Class.java")
    }

    // Re-running :lint runs local before aggregated reporting and applies the local baseline to both.
    val secondLint = exec().run(":java-lib1:lint")
    assertThat(secondLint.tasks.indexOf(":java-lib1:createLocalLintReportJvm"))
      .isLessThan(secondLint.tasks.indexOf(":java-lib1:createAggregatedLintReportJvm"))
    assertThat(reportsDir.resolve("local-lint-results.txt"))
      .contentWithUnixLineSeparatorsIsExactly(
        "${baselineFile.toFile().absolutePath}: Hint: 1 warning was filtered out because it is listed in the baseline file, explicit-baseline.xml [LintBaseline]\n" +
          "No errors or warnings (and 1 warning filtered by baseline explicit-baseline.xml)"
      )
    assertThat(reportsDir.resolve("aggregated-lint-results.txt"))
      .contentWithUnixLineSeparatorsIsExactly(expectedUseValueOfReport(lib2File, filteredByBaseline = baselineFile.toFile()))
  }
}
