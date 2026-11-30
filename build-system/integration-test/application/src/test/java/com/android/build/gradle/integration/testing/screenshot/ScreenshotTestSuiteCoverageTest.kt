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

import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.options.BooleanOption
import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readLines
import org.junit.Rule
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.NodeList

/**
 * Checks the code coverage report of a screenshot test suite (`testOptions.screenshotTests`), whose tests render Compose previews.
 *
 * The previews of `src/screenshotTest` render `CoveredCard` and the `isOnline = true` branch of `StatusBadge`; nothing renders
 * `UncoveredCard`, and nothing loads `NeverLoaded`.
 */
class ScreenshotTestSuiteCoverageTest {

  @get:Rule
  val rule = GradleRule.from {
    androidApplication {
      setupScreenshotTestSuiteProjectNoScreenshotTestSource(targetVariants = listOf("debug"))
      android { testOptions.screenshotTests.named("screenshotTest") { it.codeCoverage = true } }
      files {
        add("src/main/java/com/Cards.kt", CARDS_SOURCE)
        add("src/main/java/com/NeverLoaded.kt", NEVER_LOADED_SOURCE)
        add("src/screenshotTest/java/com/CardsPreviewTest.kt", CARDS_PREVIEW_TEST_SOURCE)
      }
    }
    gradleProperties {
      add(BooleanOption.ENABLE_SCREENSHOT_TEST, true)
      add(BooleanOption.TEST_SUITE_SUPPORT, true)
    }
  }

  @Test
  fun coverageReportCoversTheRenderedComposables() {
    val build = rule.build
    val appProject = build.androidApplication()
    val classDumpDir = appProject.buildDir.resolve(CLASS_DUMP_DIR)

    build.updateReferenceImageWithTestSuite()
    // The update task collects no coverage.
    assertThat(classDumpDir.exists()).named("class dump dir exists after the update task").isFalse()

    build.validateScreenshotTestWithTestSuite()

    // The JaCoCo agent dumps the classes that the renderer rewrote, which the coverage data is for.
    val dumpedCards =
      Files.walk(classDumpDir).use { files -> files.filter { it.isRegularFile() && it.name.startsWith("CardsKt.") }.toList() }
    assertThat(dumpedCards).isNotEmpty()

    val report = parseReport(getTestSuiteCoverageReportDir(appProject).resolve("report.xml"))

    // Only the tested classes, including the one that the tests never loaded.
    assertThat(report.classNames).containsAtLeast("pkg/name/CardsKt", "pkg/name/NeverLoaded")
    assertThat(report.classNames).doesNotContain("pkg/name/CardsPreviewTestKt")

    // Line coverage per composable. Branch counters are not checked: most branches are the skipping checks of Compose.
    val (coveredCardMissedLines, coveredCardCoveredLines) = report.lineCounter("pkg/name/CardsKt", "CoveredCard")
    assertThat(coveredCardCoveredLines).named("CoveredCard covered lines").isGreaterThan(0)
    assertThat(coveredCardMissedLines).named("CoveredCard missed lines").isEqualTo(0)
    val (uncoveredCardMissedLines, uncoveredCardCoveredLines) = report.lineCounter("pkg/name/CardsKt", "UncoveredCard")
    assertThat(uncoveredCardCoveredLines).named("UncoveredCard covered lines").isEqualTo(0)
    assertThat(uncoveredCardMissedLines).named("UncoveredCard missed lines").isGreaterThan(0)
    val (neverLoadedMissedLines, neverLoadedCoveredLines) = report.lineCounter("pkg/name/NeverLoaded", "answer")
    assertThat(neverLoadedCoveredLines).named("NeverLoaded.answer covered lines").isEqualTo(0)
    assertThat(neverLoadedMissedLines).named("NeverLoaded.answer missed lines").isGreaterThan(0)

    // Only the `isOnline == true` branch of StatusBadge is rendered.
    val cardsSource = appProject.resolve("src/main/java/com/Cards.kt").readLines()
    val onlineLine = cardsSource.indexOfFirst { it.contains("Text(\"Online\")") } + 1
    val offlineLine = cardsSource.indexOfFirst { it.contains("Text(\"Offline\")") } + 1
    val lines = report.lines("Cards.kt")
    // The lines of inlined functions are left out, as for classes that were not rewritten.
    assertThat(lines.keys.max()).named("last line of Cards.kt in the report").isAtMost(cardsSource.size)
    assertThat(lines.getValue(onlineLine).getAttribute("ci").toInt()).named("covered instructions on line $onlineLine").isGreaterThan(0)
    assertThat(lines.getValue(offlineLine).getAttribute("ci").toInt()).named("covered instructions on line $offlineLine").isEqualTo(0)
    assertThat(lines.getValue(offlineLine).getAttribute("mi").toInt()).named("missed instructions on line $offlineLine").isGreaterThan(0)
  }

  private fun parseReport(xml: Path): Report {
    assertThat(xml.exists()).named("$xml exists").isTrue()
    return Report(
      DocumentBuilderFactory.newInstance()
        .apply { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        .newDocumentBuilder()
        .parse(xml.toFile())
    )
  }

  /** The XML coverage report of JaCoCo. */
  private class Report(private val doc: Document) {
    val classNames: List<String>
      get() = doc.getElementsByTagName("class").asElements().map { it.getAttribute("name") }

    /** Returns the (missed, covered) lines of the method [methodName] of the class [className]. */
    fun lineCounter(className: String, methodName: String): Pair<Int, Int> {
      val clazz = doc.getElementsByTagName("class").asElements().single { it.getAttribute("name") == className }
      val method = clazz.getElementsByTagName("method").asElements().single { it.getAttribute("name") == methodName }
      val counter = method.childElements("counter").single { it.getAttribute("type") == "LINE" }
      return counter.getAttribute("missed").toInt() to counter.getAttribute("covered").toInt()
    }

    /** Returns the line elements of the source file [sourceFile], by line number. */
    fun lines(sourceFile: String): Map<Int, Element> =
      doc
        .getElementsByTagName("sourcefile")
        .asElements()
        .single { it.getAttribute("name") == sourceFile }
        .childElements("line")
        .associateBy { it.getAttribute("nr").toInt() }

    private fun NodeList.asElements(): List<Element> = (0 until length).map { item(it) }.filterIsInstance<Element>()

    private fun Element.childElements(tag: String): List<Element> = childNodes.asElements().filter { it.tagName == tag }
  }

  companion object {
    private const val CLASS_DUMP_DIR = "intermediates/test_suite_coverage_class_dump/screenshotTest/debug/default"

    private val CARDS_SOURCE =
      """
      package pkg.name

      import androidx.compose.foundation.layout.Column
      import androidx.compose.material.Text
      import androidx.compose.runtime.Composable

      @Composable
      fun CoveredCard(title: String = "Covered") {
          // Column is inline: its body is in the class, on lines past the end of this file.
          Column {
              Text(title)
          }
      }

      @Composable
      fun UncoveredCard(title: String = "Uncovered") {
          Text(title)
      }

      @Composable
      fun StatusBadge(isOnline: Boolean) {
          if (isOnline) {
              Text("Online")
          } else {
              Text("Offline")
          }
      }
      """
        .trimIndent()

    private val NEVER_LOADED_SOURCE =
      """
      package pkg.name

      class NeverLoaded {
          fun answer(): Int {
              return 42
          }
      }
      """
        .trimIndent()

    private val CARDS_PREVIEW_TEST_SOURCE =
      """
      package pkg.name

      import androidx.compose.runtime.Composable
      import androidx.compose.ui.tooling.preview.Preview
      import com.android.tools.screenshot.PreviewTest

      @PreviewTest
      @Preview(showBackground = true)
      @Composable
      fun CoveredCardPreview() {
          CoveredCard()
      }

      @PreviewTest
      @Preview(showBackground = true)
      @Composable
      fun StatusBadgeOnlinePreview() {
          StatusBadge(isOnline = true)
      }
      """
        .trimIndent()
  }
}
