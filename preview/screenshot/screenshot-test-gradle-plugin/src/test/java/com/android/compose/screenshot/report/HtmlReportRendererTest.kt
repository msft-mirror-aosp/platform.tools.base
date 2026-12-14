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
import java.io.File
import java.io.StringWriter
import org.gradle.reporting.ReportRenderer
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

private const val DOCTYPE = """<!DOCTYPE HTML PUBLIC "-//W3C//DTD HTML 4.01//EN" "http://www.w3.org/TR/html4/strict.dtd">"""

@RunWith(JUnit4::class)
class HtmlReportRendererTest {

  @get:Rule val tempDirRule = TemporaryFolder()

  /** Renders its model as the text of a paragraph. */
  private val paragraphRenderer =
    object : ReportRenderer<String, SimpleHtmlWriter>() {
      override fun render(model: String, writer: SimpleHtmlWriter) {
        writer.startElement("p").characters(model).endElement()
      }
    }

  @Test
  fun substringAfterLastReturnsTextAfterLastSeparator() {
    assertThat(HtmlReportRenderer.substringAfterLast("com/example/report/style.css", "/")).isEqualTo("style.css")
    assertThat(HtmlReportRenderer.substringAfterLast("a::b::c", "::")).isEqualTo("c")
  }

  @Test
  fun substringAfterLastReturnsEmptyStringWhenSeparatorIsMissing() {
    assertThat(HtmlReportRenderer.substringAfterLast("README", ".")).isEmpty()
  }

  @Test
  fun textReportRendererImplWrapsDelegateOutputInHtmlDocument() {
    val html = StringWriter()

    HtmlReportRenderer.TextReportRendererImpl(paragraphRenderer).writeTo("Hello", html)

    assertThat(html.toString()).isEqualTo(htmlDocument("<p>Hello</p>"))
  }

  @Test
  fun rendererWritesHtmlDocumentToFile() {
    val page = File(tempDirRule.root, "report/index.html")

    HtmlReportRenderer().renderer(paragraphRenderer).writeTo("Hello", page)

    assertThat(page.readText()).isEqualTo(htmlDocument("<p>Hello</p>"))
  }

  @Test
  fun rendererCopiesRequiredResourcesIntoDirectoriesNamedAfterTheirExtensions() {
    val resourcesDir = tempDirRule.newFolder("resources")
    val style = File(resourcesDir, "style.css").apply { writeText("body { color: red; }") }
    val script = File(resourcesDir, "report.js").apply { writeText("console.log('report');") }
    val htmlRenderer = HtmlReportRenderer()
    htmlRenderer.requireResource(style.toURI().toURL())
    htmlRenderer.requireResource(script.toURI().toURL())
    val reportDir = File(tempDirRule.root, "report")

    htmlRenderer.renderer(paragraphRenderer).writeTo("Hello", File(reportDir, "index.html"))

    assertThat(filesIn(reportDir) - "index.html")
      .containsExactly("css/style.css", "body { color: red; }", "js/report.js", "console.log('report');")
  }

  @Test
  fun rendererDoesNotOverwriteResourcesAlreadyInReportDirectory() {
    val style = File(tempDirRule.newFolder("resources"), "style.css").apply { writeText("body { color: red; }") }
    val htmlRenderer = HtmlReportRenderer()
    htmlRenderer.requireResource(style.toURI().toURL())
    val reportDir = tempDirRule.newFolder("report")
    val existingStyle =
      File(reportDir, "css/style.css").apply {
        parentFile.mkdirs()
        writeText("body { color: blue; }")
      }

    htmlRenderer.renderer(paragraphRenderer).writeTo("Hello", File(reportDir, "index.html"))

    assertThat(existingStyle.readText()).isEqualTo("body { color: blue; }")
  }

  /** Returns the HTML document that wraps [content] in an html element, one element per line, as [SimpleHtmlWriter] writes it. */
  private fun htmlDocument(content: String): String = listOf(DOCTYPE, "<html>", content, "</html>", "").joinToString(System.lineSeparator())

  /** Returns the text of each file in [dir] and its subdirectories, by the file's path relative to [dir]. */
  private fun filesIn(dir: File): Map<String, String> =
    dir.walk().filter { it.isFile }.associate { it.relativeTo(dir).invariantSeparatorsPath to it.readText() }
}
