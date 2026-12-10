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

package com.android.compose.screenshot.report

import com.google.common.truth.Truth.assertThat
import java.io.StringWriter
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

private const val PROJECT = ":app"
private const val FLAVOR = "debug"

@RunWith(JUnit4::class)
class OverviewPageRendererTest {

  @Test
  fun rendersOnlyEmptyClassesTabWhenThereAreNoResults() {
    val html = render(AllTestResults())

    assertThat(tabTitles(html)).containsExactly("Classes")
    assertThat(rowTexts(tabContent(html, "Classes")))
      .containsExactly("Class | Tests | Errors | Failures | Skipped | Duration | Success rate")
  }

  @Test
  fun rendersPackagesAndClassesTabsWhenAllTestsPass() {
    val results = AllTestResults()
    results.addPassingTest("com.example.FooTest", "passes", durationMillis = 1000)

    assertThat(tabTitles(render(results))).containsExactly("Packages", "Classes").inOrder()
  }

  @Test
  fun rendersErrorsAndFailedTestsTabsBeforePackagesAndClasses() {
    val results = AllTestResults()
    results.addFailingTest("com.example.FooTest", "fails", durationMillis = 1000)
    results.addErroringTest("com.example.FooTest", "errors", durationMillis = 1000)

    assertThat(tabTitles(render(results))).containsExactly("Errors", "Failed tests", "Packages", "Classes").inOrder()
  }

  @Test
  fun packagesTabLinksEachPackageWithItsCounts() {
    val results = AllTestResults()
    results.addPassingTest("com.example.a.FooTest", "passes", durationMillis = 1000)
    results.addFailingTest("com.example.a.FooTest", "fails", durationMillis = 500)
    results.addFailingTest("com.example.a.BarTest", "fails", durationMillis = 250)
    results.addErroringTest("com.example.a.BarTest", "errors", durationMillis = 250)
    results.addPassingTest("com.example.b.BazTest", "passes", durationMillis = 250)
    results.addSkippedTest("com.example.b.BazTest", "skipped")

    val packagesTab = tabContent(render(results), "Packages")

    assertThat(rowTexts(packagesTab))
      .containsExactly(
        "Package | Tests | Errors | Failures | Skipped | Duration | Success rate",
        "com.example.a | 4 | 1 | 2 | 0 | 2.000s | 25%",
        "com.example.b | 2 | 0 | 0 | 1 | 0.250s | 100%",
      )
      .inOrder()
    assertThat(packagesTab).contains("""<td class="failures"><a href="com.example.a.html">com.example.a</a></td>""")
    assertThat(packagesTab).contains("""<td class="failures">25%</td>""")
    assertThat(packagesTab).contains("""<td class="success"><a href="com.example.b.html">com.example.b</a></td>""")
    assertThat(packagesTab).contains("""<td class="success">100%</td>""")
  }

  @Test
  fun classesTabLinksEveryClassOfEveryPackageWithItsCounts() {
    val results = AllTestResults()
    results.addPassingTest("com.example.a.FooTest", "passes", durationMillis = 1000)
    results.addFailingTest("com.example.a.FooTest", "fails", durationMillis = 500)
    results.addErroringTest("com.example.b.BarTest", "errors", durationMillis = 250)
    results.addSkippedTest("com.example.b.BarTest", "skipped")
    results.addPassingTest("com.example.b.BazTest", "passes", durationMillis = 250)

    val classesTab = tabContent(render(results), "Classes")

    assertThat(rowTexts(classesTab))
      .containsExactly(
        "Class | Tests | Errors | Failures | Skipped | Duration | Success rate",
        "com.example.a.FooTest | 2 | 0 | 1 | 0 | 1.500s | 50%",
        "com.example.b.BarTest | 2 | 1 | 0 | 1 | 0.250s | 0%",
        "com.example.b.BazTest | 1 | 0 | 0 | 0 | 0.250s | 100%",
      )
      .inOrder()
    assertThat(classesTab).contains("""<a href="com.example.a.FooTest.html">com.example.a.FooTest</a>""")
    assertThat(classesTab).contains("""<a href="com.example.b.BarTest.html">com.example.b.BarTest</a>""")
    assertThat(classesTab).contains("""<a href="com.example.b.BazTest.html">com.example.b.BazTest</a>""")
    assertThat(classesTab).contains("""<td class="failures">50%</td>""")
    assertThat(classesTab).contains("""<td class="failures">0%</td>""")
    assertThat(classesTab).contains("""<td class="success">100%</td>""")
  }

  @Test
  fun rendersSummaryRightBelowTitleWithoutBreadcrumbs() {
    val results = AllTestResults()
    results.addPassingTest("com.example.FooTest", "passes", durationMillis = 1000)

    assertThat(render(results)).contains("""<h1>Test Summary</h1><div id="summary">""")
  }

  /** Renders [results] without indentation, so that each table row is on a single line. */
  private fun render(results: AllTestResults): String {
    val html = StringWriter()
    OverviewPageRenderer().render(results, SimpleHtmlWriter(html))
    return html.toString()
  }

  /** Returns the titles of the tabs in [html], in the order that they are shown. */
  private fun tabTitles(html: String): List<String> =
    Regex("""<a href="#tab\d+">([^<]*)</a>""").findAll(html).map { it.groupValues[1] }.toList()

  /** Returns the content of the tab with the given [title] in [html], after the tab's heading. */
  private fun tabContent(html: String, title: String): String {
    val heading = "<h2>$title</h2>"
    assertThat(html).contains(heading)
    return html.substringAfter(heading).substringBefore("</div>")
  }

  /** Returns the text of each table row in [html], with the texts of its cells separated by " | ". */
  private fun rowTexts(html: String): List<String> =
    Regex("<tr>(.*?)</tr>")
      .findAll(html)
      .map { row -> Regex(">([^<]+)<").findAll(row.groupValues[1]).joinToString(" | ") { it.groupValues[1] } }
      .toList()

  private fun AllTestResults.addPassingTest(className: String, testName: String, durationMillis: Long) {
    addTest(className, testName, durationMillis, PROJECT, FLAVOR, ssImages = null)
  }

  private fun AllTestResults.addFailingTest(className: String, testName: String, durationMillis: Long) {
    addTest(className, testName, durationMillis, PROJECT, FLAVOR, ssImages = null).addFailure("Images don't match", "", PROJECT, FLAVOR)
  }

  private fun AllTestResults.addErroringTest(className: String, testName: String, durationMillis: Long) {
    addTest(className, testName, durationMillis, PROJECT, FLAVOR, ssImages = null).addError("Render failure", PROJECT, FLAVOR)
  }

  private fun AllTestResults.addSkippedTest(className: String, testName: String) {
    addTest(className, testName, 0, PROJECT, FLAVOR, ssImages = null).ignored(PROJECT, FLAVOR)
  }
}
