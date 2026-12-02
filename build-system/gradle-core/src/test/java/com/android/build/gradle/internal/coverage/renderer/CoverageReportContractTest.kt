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

package com.android.build.gradle.internal.coverage.renderer

import com.android.build.gradle.internal.fixtures.FakeGradleDirectory
import com.android.build.gradle.internal.fixtures.FakeGradleDirectoryProperty
import com.android.testutils.TestUtils
import com.android.utils.FileUtils
import com.google.common.truth.Truth.assertThat
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import java.io.File
import java.nio.file.Path
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pins the data that the coverage report writes for its JavaScript: `fullReport` in data/report-data.js, and the entries of
 * `window.coverageData` in sourcefiles/<path>.json.js.
 *
 * The expected data is in golden files, which the JavaScript tests in src/test/js/coverage_report_contract_test.js load into the real
 * report. So a change to the data that the report can't handle fails one of the two tests.
 *
 * To update the golden files after an intended change, set [REGENERATE_GOLDEN_FILES] to true and run this test from IntelliJ, or copy them
 * from the test.outputs/outputs.zip that Bazel keeps when this test fails. Then run the tests of
 * //tools/base/build-system/gradle-core/src/test/js.
 */
class CoverageReportContractTest {

  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun `report data matches the golden files that the JavaScript tests use`() {
    val actual = generateReportData()
    if (REGENERATE_GOLDEN_FILES) {
      FileUtils.deleteRecursivelyIfExists(GOLDEN_DIR)
      writeFiles(GOLDEN_DIR, actual)
    }
    val golden = readGoldenFiles()
    if (actual != golden) {
      val outputDir = TestUtils.getTestOutputDir().resolve("coverage-report-contract/golden").toFile()
      writeFiles(outputDir, actual)
      val changed = (actual.keys + golden.keys).filter { actual[it] != golden[it] }.sorted()
      fail(
        "The coverage report data doesn't match the golden files: ${changed.joinToString()}.\n" +
          "If the change is intended, replace $CONTRACT_PATH/golden with $outputDir (in test.outputs/outputs.zip under Bazel), " +
          "and make sure that //tools/base/build-system/gradle-core/src/test/js:all still passes."
      )
    }
  }

  @Test
  fun `every source file of a class has a source file report`() {
    val data = generateReportData()
    val classes =
      data.getValue(REPORT_DATA).asJsonObject.getAsJsonArray("modules").flatMap { module ->
        module.asJsonObject.getAsJsonArray("packages").flatMap { it.asJsonObject.getAsJsonArray("classes") }
      }
    val sourceFilePaths =
      classes
        .flatMap { it.asJsonObject.getAsJsonArray("variantSourceFilePaths").map { path -> path.asJsonObject.get("path").asString } }
        .toSet()

    assertThat(sourceFilePaths).isNotEmpty()
    assertThat(data.keys).containsAtLeastElementsIn(sourceFilePaths.map { "$SOURCE_FILES/$it.json" })
  }

  @Test
  fun `REGENERATE_GOLDEN_FILES is not checked in`() {
    assertThat(REGENERATE_GOLDEN_FILES).isFalse()
  }

  /** Generates the report from the inputs in [CONTRACT_PATH], and returns its data by golden file name. */
  private fun generateReportData(): Map<String, JsonElement> {
    val reportDir = tempFolder.newFolder("report")
    val htmlReportDir = FakeGradleDirectoryProperty(FakeGradleDirectory(reportDir))

    CodeCoverageReportOrchestrator.orchestrate(
      // One XML report per directory, in a fixed order, as the order of the files in a directory depends on the file system.
      inputDirectories =
        listOf("app-aggregated", "app-android-test", "app-unit-test", "lib-aggregated").map {
          CONTRACT_DIR.resolve("input/$it").toFile()
        },
      htmlReportDir = htmlReportDir,
      rootProjectName = "ContractProject",
      rootProjectDir = CONTRACT_DIR.resolve("project").toFile(),
    )

    val data = sortedMapOf<String, JsonElement>()

    // codecoveragescript.js reads the global `fullReport`.
    val reportData = reportDir.resolve("data/report-data.js").readText()
    assertThat(reportData).startsWith(REPORT_DATA_PREFIX)
    assertThat(reportData).endsWith(";")
    data[REPORT_DATA] =
      JsonParser.parseString(reportData.removePrefix(REPORT_DATA_PREFIX).removeSuffix(";")).asJsonObject.apply {
        // It depends on the time, and on the locale and time zone of the machine.
        addProperty("timeStamp", "TIMESTAMP")
      }

    // sourceviewscript.js loads sourcefiles/<path>.json.js, and reads window.coverageData[<path>].
    val sourceFilesDir = reportDir.resolve(SOURCE_FILES)
    sourceFilesDir
      .walk()
      .filter { it.isFile }
      .forEach { file ->
        val path = file.relativeTo(sourceFilesDir).invariantSeparatorsPath.removeSuffix(".json.js")
        val match = checkNotNull(SOURCE_FILE_SCRIPT.matchEntire(file.readText())) { "Unexpected content in $file" }
        assertThat(JsonParser.parseString(match.groupValues[1]).asString).isEqualTo(path)
        data["$SOURCE_FILES/$path.json"] = JsonParser.parseString(match.groupValues[2])
      }
    return data
  }

  private fun readGoldenFiles(): Map<String, JsonElement> =
    GOLDEN_DIR.walk()
      .filter { it.isFile && it.extension == "json" }
      .associate { it.relativeTo(GOLDEN_DIR).invariantSeparatorsPath to JsonParser.parseString(it.readText()) }

  private fun writeFiles(dir: File, data: Map<String, JsonElement>) {
    data.forEach { (name, json) -> dir.resolve(name).apply { parentFile.mkdirs() }.writeText(PRETTY_GSON.toJson(json) + "\n") }
  }

  companion object {
    /** Set to true to rewrite the golden files when running this test from IntelliJ, where they are in the source tree. */
    private const val REGENERATE_GOLDEN_FILES = false

    private const val CONTRACT_PATH = "tools/base/build-system/gradle-core/src/test/data/coverage-report-contract"
    private val CONTRACT_DIR: Path = TestUtils.resolveWorkspacePath(CONTRACT_PATH)
    private val GOLDEN_DIR: File = CONTRACT_DIR.resolve("golden").toFile()

    private const val REPORT_DATA = "report-data.json"
    private const val REPORT_DATA_PREFIX = "const fullReport = "
    private const val SOURCE_FILES = "sourcefiles"
    private val SOURCE_FILE_SCRIPT =
      Regex(
        """window\.coverageData = window\.coverageData \|\| \{\};\nwindow\.coverageData\[("(?:[^"\\]|\\.)*")] = (.*);""",
        RegexOption.DOT_MATCHES_ALL,
      )
    private val PRETTY_GSON = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
  }
}
