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

package com.android.build.gradle.internal.lint

import com.android.build.api.dsl.Lint
import com.android.build.gradle.internal.dsl.LintImpl
import com.android.build.gradle.internal.plugins.KotlinMultiplatformAndroidPlugin
import com.android.build.gradle.internal.services.createDslServices
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Before
import org.junit.Test

class KmpLintOutputCollisionTest {

  private val dslServices = createDslServices()
  private lateinit var lint: Lint

  @Before
  fun setUp() {
    lint = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
  }

  @Test
  fun `getCustomReportOutputs returns empty by default and ignores stdout and stderr`() {
    assertThat(LintTaskManager.getCustomReportOutputs(lint)).isEmpty()
    assertThat(LintTaskManager.needsCopyReportTask(lint)).isFalse()

    lint.textOutput = File("stdout")
    assertThat(LintTaskManager.getCustomReportOutputs(lint)).isEmpty()
    assertThat(LintTaskManager.needsCopyReportTask(lint)).isFalse()

    lint.textOutput = File("stderr")
    assertThat(LintTaskManager.getCustomReportOutputs(lint)).isEmpty()
    assertThat(LintTaskManager.needsCopyReportTask(lint)).isFalse()
  }

  @Test
  fun `getCustomReportOutputs respects enabled flags and deterministic order`() {
    val textFile = File("/tmp/lint.txt")
    val htmlFile = File("/tmp/lint.html")
    val xmlFile = File("/tmp/lint.xml")
    val sarifFile = File("/tmp/lint.sarif")

    lint.sarifOutput = sarifFile
    lint.xmlOutput = xmlFile
    lint.htmlOutput = htmlFile
    lint.textOutput = textFile

    assertThat(LintTaskManager.needsCopyReportTask(lint)).isTrue()
    assertThat(LintTaskManager.getCustomReportOutputs(lint).mapValues { it.value.path })
      .containsExactly(
        "textOutput",
        textFile.path,
        "htmlOutput",
        htmlFile.path,
        "xmlOutput",
        xmlFile.path,
        "sarifOutput",
        sarifFile.path,
      )
      .inOrder()

    lint.htmlReport = false
    lint.sarifReport = false
    assertThat(LintTaskManager.getCustomReportOutputs(lint).mapValues { it.value.path })
      .containsExactly("textOutput", textFile.path, "xmlOutput", xmlFile.path)
      .inOrder()
  }

  @Test
  fun `formatSharedCustomReportOutputsWarning formats top-level and deprecated nested outputs`() {
    val textFile = File("/tmp/custom-lint.txt")
    val htmlFile = File("/tmp/custom-lint.html")

    assertThat(
        KotlinMultiplatformAndroidPlugin.formatSharedCustomReportOutputsWarning(
          customReportOutputs = linkedMapOf("textOutput" to textFile),
          deprecatedCustomReportOutputs = setOf("xmlOutput"),
        )
      )
      .isEqualTo(
        "Configuring custom lint report outputs (`lint.textOutput` (${textFile.path})) in a Kotlin Multiplatform project with both Android and JVM targets " +
          "causes Android and JVM lint report copy tasks (`copyAndroidMainLintReports` and `copyJvmLintReports`) to write to the same file(s), which can overwrite each other. " +
          "Remove the custom output path(s) to use the default target-specific reports in `build/reports/`."
      )

    assertThat(
        KotlinMultiplatformAndroidPlugin.formatSharedCustomReportOutputsWarning(
          customReportOutputs = linkedMapOf("textOutput" to textFile),
          deprecatedCustomReportOutputs = setOf("textOutput"),
        )
      )
      .isEqualTo(
        "`kotlin.android.lint.textOutput` now forwards to the shared top-level `lint.textOutput`. " +
          "Configuring custom lint report outputs (`lint.textOutput` (${textFile.path})) in a Kotlin Multiplatform project with both Android and JVM targets " +
          "causes Android and JVM lint report copy tasks (`copyAndroidMainLintReports` and `copyJvmLintReports`) to write to the same file(s), which can overwrite each other. " +
          "Remove the custom output path(s) to use the default target-specific reports in `build/reports/`."
      )

    assertThat(
        KotlinMultiplatformAndroidPlugin.formatSharedCustomReportOutputsWarning(
          customReportOutputs = linkedMapOf("textOutput" to textFile, "htmlOutput" to htmlFile),
          deprecatedCustomReportOutputs = setOf("textOutput", "htmlOutput"),
        )
      )
      .isEqualTo(
        "Deprecated `kotlin.android.lint` report outputs (`textOutput`, `htmlOutput`) now forward to the shared top-level `lint` block. " +
          "Configuring custom lint report outputs (`lint.textOutput` (${textFile.path}), `lint.htmlOutput` (${htmlFile.path})) in a Kotlin Multiplatform project with both Android and JVM targets " +
          "causes Android and JVM lint report copy tasks (`copyAndroidMainLintReports` and `copyJvmLintReports`) to write to the same file(s), which can overwrite each other. " +
          "Remove the custom output path(s) to use the default target-specific reports in `build/reports/`."
      )
  }
}
