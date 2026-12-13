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
class ScreenshotClassPageRendererTest {

  private val classResults = AllTestResults().addTestClass("com.example.app.FooTest")

  @Test
  fun rendersOnlyTestsTabWhenNoTestFailedOrErrored() {
    classResults.addPassingTest("passes")
    classResults.addSkippedTest("isSkipped")

    assertThat(tabTitles(render(classResults))).containsExactly("Tests")
  }

  @Test
  fun rendersErrorsAndFailedTestsTabsBeforeTestsTab() {
    classResults.addFailingTest("fails")
    classResults.addErroringTest("errors")

    assertThat(tabTitles(render(classResults))).containsExactly("Errors", "Failed tests", "Tests").inOrder()
  }

  @Test
  fun breadcrumbsLinkToOverviewAndPackagePagesThenNameTheClass() {
    classResults.addPassingTest("passes")

    assertThat(render(classResults))
      .contains(
        """<div class="breadcrumbs"><a href="index.html">all</a> &gt;<a href="com.example.app.html">com.example.app</a> &gt; FooTest</div>"""
      )
  }

  @Test
  fun testsTabShowsEveryTestInNameOrderWithItsAnchorAndStatus() {
    classResults.addSkippedTest("isSkipped")
    classResults.addPassingTest("passes")
    classResults.addFailingTest("fails")
    classResults.addErroringTest("errors")

    assertThat(testSections(tabContent(render(classResults), "Tests")))
      .containsExactly(
        """<a name="errors"></a><h3 class="failures">errors</h3>""",
        """<a name="fails"></a><h3 class="failures">fails</h3>""",
        """<a name="isSkipped"></a><h3 class="skipped">isSkipped</h3>""",
        """<a name="passes"></a><h3 class="success">passes</h3>""",
      )
      .inOrder()
  }

  @Test
  fun testsTabShowsScreenshotsOfEveryTestThatHasThemEvenIfItPassed() {
    classResults.addPassingTest("passesWithScreenshots", screenshotsOf("passesWithScreenshots"))
    classResults.addFailingTest("failsWithScreenshots", screenshotsOf("failsWithScreenshots"))
    classResults.addPassingTest("passesWithoutScreenshots")

    assertThat(testSections(tabContent(render(classResults), "Tests")))
      .containsExactly(
        """<a name="failsWithScreenshots"></a><h3 class="failures">failsWithScreenshots</h3>""" +
          imagePanel(screenshotsOf("failsWithScreenshots")),
        """<a name="passesWithScreenshots"></a><h3 class="success">passesWithScreenshots</h3>""" +
          imagePanel(screenshotsOf("passesWithScreenshots")),
        """<a name="passesWithoutScreenshots"></a><h3 class="success">passesWithoutScreenshots</h3>""",
      )
      .inOrder()
  }

  @Test
  fun failedTestsTabShowsOnlyFailedTestsWithTheirScreenshots() {
    classResults.addPassingTest("passes", screenshotsOf("passes"))
    classResults.addFailingTest("fails", screenshotsOf("fails"))
    classResults.addErroringTest("errors", screenshotsOf("errors"))

    assertThat(testSections(tabContent(render(classResults), "Failed tests")))
      .containsExactly("""<a name="fails"></a><h3 class="failures">fails</h3>""" + imagePanel(screenshotsOf("fails")))
  }

  @Test
  fun errorsTabShowsOnlyTestsWithErrorsWithTheirScreenshots() {
    classResults.addPassingTest("passes", screenshotsOf("passes"))
    classResults.addFailingTest("fails", screenshotsOf("fails"))
    classResults.addErroringTest("errors", screenshotsOf("errors"))

    assertThat(testSections(tabContent(render(classResults), "Errors")))
      .containsExactly("""<a name="errors"></a><h3 class="failures">errors</h3>""" + imagePanel(screenshotsOf("errors")))
  }

  /** Renders the page of [results] without indentation, so that there is no whitespace between elements. */
  private fun render(results: ClassTestResults): String {
    val html = StringWriter()
    ScreenshotClassPageRenderer().render(results, SimpleHtmlWriter(html))
    return html.toString()
  }

  /** Returns what [ImagePanelRenderer] renders for [screenshots], without the document type that [SimpleHtmlWriter] starts with. */
  private fun imagePanel(screenshots: ScreenshotTestImages): String {
    val html = StringWriter()
    val htmlWriter = SimpleHtmlWriter(html)
    val documentType = html.toString()
    ImagePanelRenderer().render(screenshots, htmlWriter)
    return html.toString().removePrefix(documentType)
  }

  /** Returns the titles of the tabs in [html], in the order that they are shown. */
  private fun tabTitles(html: String): List<String> =
    Regex("""<a href="#tab\d+">([^<]*)</a>""").findAll(html).map { it.groupValues[1] }.toList()

  /** Returns the content of the tab with the given [title] in [html], from the tab's heading to the next tab. */
  private fun tabContent(html: String, title: String): String {
    val heading = "<h2>$title</h2>"
    assertThat(html).contains(heading)
    return html.substringAfter(heading).substringBefore("""<div id="tab""")
  }

  /** Returns the content of each test's section in [html], in the order that they are shown. */
  private fun testSections(html: String): List<String> =
    Regex("""<div class="test">(.*?)</div>""").findAll(html).map { it.groupValues[1] }.toList()

  /** Returns screenshots of the test called [testName] that are messages instead of image files, so that rendering them reads no files. */
  private fun screenshotsOf(testName: String) =
    ScreenshotTestImages(
      reference = ImagePathOrMessage.ErrorMessage("$testName reference"),
      actual = ImagePathOrMessage.ErrorMessage("$testName actual"),
      diff = ImagePathOrMessage.ErrorMessage("$testName diff"),
    )

  private fun ClassTestResults.addPassingTest(testName: String, screenshots: ScreenshotTestImages? = null) {
    addTest(testName, 1000, PROJECT, FLAVOR, screenshots)
  }

  private fun ClassTestResults.addFailingTest(testName: String, screenshots: ScreenshotTestImages? = null) {
    addTest(testName, 1000, PROJECT, FLAVOR, screenshots).addFailure("Images don't match", "", PROJECT, FLAVOR)
  }

  private fun ClassTestResults.addErroringTest(testName: String, screenshots: ScreenshotTestImages? = null) {
    addTest(testName, 1000, PROJECT, FLAVOR, screenshots).addError("Render failure", PROJECT, FLAVOR)
  }

  private fun ClassTestResults.addSkippedTest(testName: String) {
    addTest(testName, 0, PROJECT, FLAVOR, ssImages = null).ignored(PROJECT, FLAVOR)
  }
}
