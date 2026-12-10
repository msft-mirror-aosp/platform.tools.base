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

@file:JvmName("LintReportAggregationTestUtils")

package com.android.build.gradle.integration.lint

import java.util.Locale

/*
 * Helpers for tests that run both with and without com.android.build.gradle.options.BooleanOption.LINT_REPORT_AGGREGATION.
 *
 * [projectPath] parameters are Gradle project paths, e.g. `:app`. The root project can be passed as either `""` (the default) or `":"`.
 */

/**
 * Returns the path of the task that writes the local (without dependencies) lint report for [variant]: `createLocalLintReport<Variant>`
 * with lint report aggregation, or `lintReport<Variant>` without it.
 */
@JvmOverloads
fun lintLocalReportTask(variant: String, aggregateReports: Boolean, projectPath: String = ""): String =
  taskPath(projectPath, if (aggregateReports) "createLocalLintReport$variant" else "lintReport$variant")

/** Returns the path of the task that writes the aggregated (with dependencies) lint report for [variant]. */
@JvmOverloads
fun lintAggregatedReportTask(variant: String, projectPath: String = ""): String =
  taskPath(projectPath, "createAggregatedLintReport$variant")

/**
 * Returns the paths of all the tasks that write lint reports for [variant]: the local report task, plus the aggregated report task when
 * [aggregateReports] is true.
 */
@JvmOverloads
fun lintReportTasks(variant: String, aggregateReports: Boolean, projectPath: String = ""): List<String> = buildList {
  add(lintLocalReportTask(variant, aggregateReports, projectPath))
  if (aggregateReports) add(lintAggregatedReportTask(variant, projectPath))
}

/**
 * Returns the paths of the user-facing lint tasks for [variant]: `lint<Variant>`, plus `lintAggregated<Variant>` when [aggregateReports] is
 * true.
 */
@JvmOverloads
fun lintTasks(variant: String, aggregateReports: Boolean, projectPath: String = ""): List<String> = buildList {
  add(taskPath(projectPath, "lint$variant"))
  if (aggregateReports) add(taskPath(projectPath, "lintAggregated$variant"))
}

/**
 * Returns the relative path of the aggregated text report for [variant].
 *
 * [moduleDir] is the module's directory relative to the root project (e.g. `app`), not its Gradle path (e.g. `:app`). If it's empty (the
 * default), the returned path is relative to the module itself.
 *
 * This mirrors `AndroidLintTask.AggregatedLintReportCreationAction`, which writes the report to the module's reports directory
 * (`build/reports`) with the `aggregated-lint-results` prefix, and `registerLintReportArtifacts`, which appends `-<variant name>.txt`.
 * Unlike the local report, the aggregated report isn't copied to the DSL's `textOutput` location.
 */
@JvmOverloads
fun lintAggregatedTextReportPath(variant: String, moduleDir: String = ""): String {
  val prefix = if (moduleDir.isEmpty()) "" else "${moduleDir.trimEnd('/')}/"
  return "${prefix}build/reports/aggregated-lint-results-${variant.replaceFirstChar { it.lowercase(Locale.US) }}.txt"
}

/**
 * Returns the module-relative paths of the text reports to check for [variant]: [textOutputPath] (the DSL's `textOutput` location, where
 * the local report is copied), plus the aggregated report when [aggregateReports] is true.
 */
fun lintTextReportPaths(variant: String, aggregateReports: Boolean, textOutputPath: String): List<String> = buildList {
  add(textOutputPath)
  if (aggregateReports) add(lintAggregatedTextReportPath(variant))
}

/**
 * Returns the module-relative path of the text report for [variant] that includes issues from dependencies: the aggregated report when
 * [aggregateReports] is true, or [textOutputPath] (the DSL's `textOutput` location, which includes dependency issues when
 * `checkDependencies` is true) otherwise.
 */
fun lintTextReportWithDependenciesPath(variant: String, aggregateReports: Boolean, textOutputPath: String): String =
  if (aggregateReports) lintAggregatedTextReportPath(variant) else textOutputPath

/**
 * The module-relative path of the aggregated text report written by the standalone lint plugin (`com.android.lint`).
 *
 * Unlike [lintAggregatedTextReportPath], the standalone plugin doesn't append a variant name to the report file name.
 */
const val LINT_STANDALONE_AGGREGATED_TEXT_REPORT_PATH = "build/reports/aggregated-lint-results.txt"

/**
 * Returns the extra build arguments for a build in which every task in [lintTasks] is expected to fail.
 *
 * With lint report aggregation, `lint` depends on both `lint<Variant>` and `lintAggregated<Variant>`, so this is `--continue`: that way
 * both tasks run (and write their reports) regardless of which one Gradle schedules first. Because `--continue` also lets the build fail if
 * only one of them fails, callers should assert exactly which tasks failed, e.g. with
 * `assertThat(result.failedTasks).containsExactlyElementsIn(lintTasks(...))`. Without aggregation, there's only one failing lint task, so
 * no extra arguments are needed.
 */
fun failingLintTasksArguments(aggregateReports: Boolean): List<String> = if (aggregateReports) listOf("--continue") else emptyList()

/**
 * Returns every combination of [parameters] with `aggregateReports` set to false and to true, appending `aggregateReports` as the last
 * parameter of each combination.
 *
 * Use this rather than hand-picking which combinations also run with lint report aggregation: lint runs (in or out of process) in the
 * report tasks, so options like `RUN_LINT_IN_PROCESS` affect the aggregated report task as much as the local one.
 */
fun withAndWithoutReportAggregation(parameters: List<Array<out Any>>): List<Array<Any>> = parameters.flatMap { params ->
  listOf(false, true).map { aggregateReports -> arrayOf(*params, aggregateReports) }
}

private fun taskPath(projectPath: String, taskName: String): String = "${projectPath.trimEnd(':')}:$taskName"
