/*
 * Copyright (C) 2023 The Android Open Source Project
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

import com.android.Version
import com.android.build.gradle.integration.common.fixture.GradleBuildResult
import com.android.build.gradle.integration.common.fixture.GradleTaskExecutor
import com.android.build.gradle.integration.common.fixture.GradleTestProjectBuilder
import com.android.build.gradle.integration.common.utils.TestFileUtils
import com.android.build.gradle.options.BooleanOption
import com.android.build.gradle.options.BooleanOption.LINT_ANALYSIS_PER_COMPONENT
import com.android.build.gradle.options.StringOption.LINT_RESERVED_MEMORY_PER_TASK
import com.android.sdklib.SdkVersionInfo
import com.android.testutils.truth.PathSubject
import com.android.utils.FileUtils
import com.google.common.truth.Truth
import java.io.File
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class KotlinMultiplatformAndroidLintTest(
  private val lintAnalysisPerComponent: Boolean,
  private val aggregateReports: Boolean,
) {
  @get:Rule val project = GradleTestProjectBuilder().fromTestProject("kotlinMultiplatform").create()

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "lintAnalysisPerComponent_{0}_aggregateReports_{1}")
    fun params() =
      listOf(true, false).flatMap { lintAnalysisPerComponent ->
        listOf(true, false).map { aggregateReports -> arrayOf(lintAnalysisPerComponent, aggregateReports) }
      }

    const val byteOrderMark = "\ufeff"
  }

  @Before
  fun setUp() {
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      lint {
          enable += "ByteOrderMark"
          textReport = true
          abortOnError = false
      }

      kotlin {
          android {
              compilations.configureEach {
                  compileTaskProvider.configure {
                      compilerOptions {
                          jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
                      }
                  }
              }
          }
      }
      """
        .trimIndent(),
    )
  }

  @Test
  fun `test lint reports error when calling desugared apis in androidMain sourceset`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)

    getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintAndroidMain")

    val reportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")

    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile)
      .containsAllOf(
        "Error: Call requires API level 26, or core library desugaring (current min is 22): java.time.LocalDate#getMonth [NewApi]",
        "Error: Call requires API level 26, or core library desugaring (current min is 22): java.time.LocalDate#now [NewApi]",
      )
  }

  @Test
  fun `test lint reports error when calling desugared apis in commonMain sourceset`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    addNewApiIssuesToKmpFirstLib(addCommonMainIssues = true)

    getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintAndroidMain")

    val reportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")

    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile)
      .containsAllOf(
        "Error: Call requires API level 26, or core library desugaring (current min is 22): java.time.LocalDate#getMonth [NewApi]",
        "Error: Call requires API level 26, or core library desugaring (current min is 22): java.time.LocalDate#now [NewApi]",
      )
  }

  @Test
  fun `test lint reports error when calling desugared apis in android unitTest sourceset`() {
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      lint {
          checkTestSources = true
      }
      """
        .trimIndent(),
    )

    addNewApiIssuesToKmpFirstLib(addAndroidTestOnJvmIssues = true)

    val result = getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintAndroidMain")
    result.assertTask(":kmpFirstLib:lintAnalyzeAndroidHostTest").didWork()
    result.assertTask(":kmpFirstLib:generateAndroidHostTestLintModel").didWork()

    val reportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")

    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile)
      .containsAllOf(
        "Error: Call requires API level 26, or core library desugaring (current min is 22): java.time.LocalDate#getMonth [NewApi]",
        "Error: Call requires API level 26, or core library desugaring (current min is 22): java.time.LocalDate#now [NewApi]",
      )
  }

  @Test
  fun `test lint resolves kmp test source path variables when lint model task is realized early`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    val kmpFirstLib = project.getSubproject("kmpFirstLib")
    TestFileUtils.appendToFile(
      kmpFirstLib.ktsBuildFile,
      """
      lint {
          checkTestSources = true
          enable += "StopShip"
          htmlReport = true
          sarifReport = true
      }

      afterEvaluate {
          // Realize generateAndroidHostTestLintModel before commonTest and extra test source
          // directories are wired into androidHostTest, simulating the non-deterministic task
          // realization order under Gradle Isolated Projects.
          tasks.named("generateAndroidHostTestLintModel").get()
          kotlin.sourceSets.getByName("androidHostTest").kotlin.srcDir("src/extraTest0/kotlin")
          kotlin.sourceSets.getByName("androidHostTest").kotlin.srcDir("src/extraTest1/kotlin")
      }
      """
        .trimIndent(),
    )

    val testFile = FileUtils.join(kmpFirstLib.projectDir, "src", "commonTest", "kotlin", "com", "example", "kmpfirstlib", "AccountTest.kt")
    testFile.parentFile.mkdirs()
    testFile.writeText(
      """
      package com.example.kmpfirstlib

      class AccountTest {
          // STOPSHIP: verify lint path variable expansion on KMP test sources
          fun testAccount() {}
      }
      """
        .trimIndent()
    )

    val result = getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintAndroidMain")
    result.assertTask(":kmpFirstLib:lintAnalyzeAndroidHostTest").didWork()
    result.assertTask(":kmpFirstLib:generateAndroidHostTestLintModel").didWork()

    val txtReport = File(kmpFirstLib.buildDir, "reports/${reportPrefix()}-androidMain.txt")
    val htmlReport = File(kmpFirstLib.buildDir, "reports/${reportPrefix()}-androidMain.html")
    val sarifReport = File(kmpFirstLib.buildDir, "reports/${reportPrefix()}-androidMain.sarif")

    val expectedRelativePath = FileUtils.join("src", "commonTest", "kotlin", "com", "example", "kmpfirstlib", "AccountTest.kt")
    PathSubject.assertThat(txtReport).exists()
    PathSubject.assertThat(txtReport).contains(expectedRelativePath)
    PathSubject.assertThat(txtReport).doesNotContain("testSourceProvider*")

    PathSubject.assertThat(htmlReport).exists()
    PathSubject.assertThat(htmlReport).doesNotContain("testSourceProvider*")

    PathSubject.assertThat(sarifReport).exists()
    PathSubject.assertThat(sarifReport).doesNotContain("testSourceProvider*")
  }

  @Test
  fun `test app checkDependencies works`() {
    TestFileUtils.appendToFile(
      project.getSubproject("app").ktsBuildFile,
      """
      android {
          defaultConfig {
              minSdk = 24
          }
          lint {
              checkDependencies = true
              textReport = true
              abortOnError = false
          }
      }
      """
        .trimIndent(),
    )

    // Change dependency on kmpJvmOnly to api dependency; lint won't report issues otherwise.
    TestFileUtils.searchAndReplace(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      "implementation(project(\":kmpJvmOnly\"))",
      "api(project(\":kmpJvmOnly\"))",
    )

    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)

    // Add ByteOrderMark to kmpJvmOnly code
    TestFileUtils.addMethod(
      FileUtils.join(
        project.getSubproject("kmpJvmOnly").projectDir,
        "src",
        "jvmMain",
        "kotlin",
        "com",
        "example",
        "kmpjvmonly",
        "KmpJvmOnlyLibClass.kt",
      ),
      // language=kotlin
      """
                fun getByteOrderMark(): String {
                    return "$byteOrderMark"
                }
            """
        .trimIndent(),
    )

    getExecutor().run(listOf(":app:clean") + lintTasks("Debug", aggregateReports, ":app"))

    val reportFile =
      File(
        project.getSubproject("app").buildDir,
        if (aggregateReports) "reports/aggregated-lint-results-debug.txt" else "reports/lint-results-debug.txt",
      )

    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile)
      .containsAllOf(
        "Error: Call requires API level 26, or core library desugaring (current min is 24): java.time.LocalDate#getMonth [NewApi]",
        "Error: Call requires API level 26, or core library desugaring (current min is 24): java.time.LocalDate#now [NewApi]",
        "Found byte-order-mark in the middle of a file [ByteOrderMark]",
      )
  }

  @Test
  fun `test running lint on kmpJvmOnly`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpJvmOnly").ktsBuildFile,
      """
      lint {
          enable += "ByteOrderMark"
          textReport = true
          abortOnError = false
      }
      """
        .trimIndent(),
    )

    // Add ByteOrderMark to kmpJvmOnly code
    TestFileUtils.addMethod(
      FileUtils.join(
        project.getSubproject("kmpJvmOnly").projectDir,
        "src",
        "jvmMain",
        "kotlin",
        "com",
        "example",
        "kmpjvmonly",
        "KmpJvmOnlyLibClass.kt",
      ),
      // language=kotlin
      """
                fun getByteOrderMark(): String {
                    return "$byteOrderMark"
                }
            """
        .trimIndent(),
    )

    getExecutor().run(":kmpJvmOnly:clean", ":kmpJvmOnly:lint")

    val reportFile = File(project.getSubproject("kmpJvmOnly").buildDir, "reports/${reportPrefix()}.txt")

    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).contains("Found byte-order-mark in the middle of a file [ByteOrderMark]")
  }

  /** Regression test for KMT-625: standalone lint must scan shared source sets, not just jvmMain. */
  @Test
  fun `test running lint on kmpJvmOnly commonMain sourceset`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpJvmOnly").ktsBuildFile,
      """
      lint {
          enable += "ByteOrderMark"
          textReport = true
          abortOnError = false
      }
      """
        .trimIndent(),
    )

    // Add ByteOrderMark to kmpJvmOnly commonMain code
    TestFileUtils.addMethod(
      FileUtils.join(
        project.getSubproject("kmpJvmOnly").projectDir,
        "src",
        "commonMain",
        "kotlin",
        "com",
        "example",
        "kmpjvmonly",
        "KmpCommonJvmOnlyLibClass.kt",
      ),
      // language=kotlin
      """
                fun getByteOrderMark(): String {
                    return "$byteOrderMark"
                }
            """
        .trimIndent(),
    )

    getExecutor().run(":kmpJvmOnly:clean", ":kmpJvmOnly:lint")

    val reportFile = File(project.getSubproject("kmpJvmOnly").buildDir, "reports/${reportPrefix()}.txt")

    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).contains("Found byte-order-mark in the middle of a file [ByteOrderMark]")
  }

  @Test
  fun `test running lint on kmpJvmOnly with java`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    TestFileUtils.searchAndReplace(
      project.getSubproject("kmpJvmOnly").ktsBuildFile,
      "jvm()",
      """
      jvm {
          //withJava()
      }
      """
        .trimIndent(),
    )
    TestFileUtils.appendToFile(
      project.getSubproject("kmpJvmOnly").ktsBuildFile,
      """
      lint {
          enable += "ByteOrderMark"
          textReport = true
          abortOnError = false
      }
      """
        .trimIndent(),
    )

    val javaFile = FileUtils.join(project.getSubproject("kmpJvmOnly").projectDir, "src", "jvmMain", "java", "com", "example", "Foo.java")
    javaFile.parentFile.mkdirs()
    TestFileUtils.appendToFile(
      javaFile,
      // language=java
      """
                package com.example;

                public class Foo {
                    private String foo = "$byteOrderMark";
                }
            """
        .trimIndent(),
    )

    getExecutor().run(":kmpJvmOnly:clean", ":kmpJvmOnly:lint")

    val reportFile = File(project.getSubproject("kmpJvmOnly").buildDir, "reports/${reportPrefix()}.txt")

    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).contains("Found byte-order-mark in the middle of a file [ByteOrderMark]")
  }

  @Test
  fun `test running lint on project with jvm and android targets`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          jvm()
      }
      lint {
          enable += "ByteOrderMark"
          textReport = true
          abortOnError = false
      }
      """
        .trimIndent(),
    )

    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)

    val jvmClassFile =
      FileUtils.join(project.getSubproject("kmpFirstLib").projectDir, "src", "jvmMain", "kotlin", "com", "example", "Foo.kt")
    jvmClassFile.parentFile.mkdirs()
    TestFileUtils.appendToFile(
      jvmClassFile,
      // language=kotlin
      """
                package com.example

                fun getByteOrderMark(): String {
                    return "$byteOrderMark"
                }
            """
        .trimIndent(),
    )

    getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lint")

    val jvmReportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}.txt")
    PathSubject.assertThat(jvmReportFile).exists()
    PathSubject.assertThat(jvmReportFile).contains("Found byte-order-mark in the middle of a file [ByteOrderMark]")

    val androidrReportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(androidrReportFile).exists()
    PathSubject.assertThat(androidrReportFile)
      .containsAllOf(
        "Error: Call requires API level 26, or core library desugaring (current min is 22): java.time.LocalDate#getMonth [NewApi]",
        "Error: Call requires API level 26, or core library desugaring (current min is 22): java.time.LocalDate#now [NewApi]",
      )
  }

  /**
   * Regression test for b/559621195: standalone JVM lint report on a KMP project with both jvm and android targets must include project
   * dependency lint models and partial results when checkDependencies is true, and exclude dependency issues when checkDependencies is
   * false.
   */
  @Test
  fun `test checkDependencies on project with jvm and android targets`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    Assume.assumeFalse(aggregateReports)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          jvm()
          sourceSets.getByName("jvmMain") {
              dependencies {
                  implementation(project(":kmpJvmOnly"))
              }
          }
      }
      lint {
          checkDependencies = false
          enable += "ByteOrderMark"
          textReport = true
          abortOnError = false
      }
      """
        .trimIndent(),
    )
    TestFileUtils.appendToFile(
      project.getSubproject("kmpJvmOnly").ktsBuildFile,
      """
      lint {
          enable += "ByteOrderMark"
      }
      """
        .trimIndent(),
    )

    val kmpJvmOnlyFile =
      FileUtils.join(
        project.getSubproject("kmpJvmOnly").projectDir,
        "src",
        "jvmMain",
        "kotlin",
        "com",
        "example",
        "kmpjvmonly",
        "KmpJvmOnlyLibClass.kt",
      )
    TestFileUtils.addMethod(
      kmpJvmOnlyFile,
      // language=kotlin
      """
                fun getByteOrderMark(): String {
                    return "$byteOrderMark"
                }
            """
        .trimIndent(),
    )

    // With checkDependencies = false, dependency analysis runs for partial results, but dependency issues are not reported.
    getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintJvm").apply {
      assertTask(":kmpJvmOnly:lintAnalyzeJvmMain").didWork()
    }
    val jvmReportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}.txt")
    PathSubject.assertThat(jvmReportFile).contentWithUnixLineSeparatorsIsExactly("No issues found.")

    // With checkDependencies = true, dependency issues from :kmpJvmOnly are reported and configuration cache is reused.
    TestFileUtils.searchAndReplace(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      "checkDependencies = false",
      "checkDependencies = true",
    )
    getExecutor().run(":kmpFirstLib:lintJvm")
    getExecutor().run(":kmpFirstLib:lintJvm").assertConfigurationCacheHit()

    PathSubject.assertThat(jvmReportFile)
      .contentWithUnixLineSeparatorsIsExactly(
        """
        ${kmpJvmOnlyFile.absolutePath}:9: Error: Found byte-order-mark in the middle of a file [ByteOrderMark]
            return "$byteOrderMark"
                    ~

           Explanation for issues of type "ByteOrderMark":
           Lint will flag any byte-order-mark (BOM) characters it finds in the middle
           of a file. Since we expect files to be encoded with UTF-8 (see the
           EnforceUTF8 issue), the BOM characters are not necessary, and they are not
           handled correctly by all tools. For example, if you have a BOM as part of a
           resource name in one particular translation, that name will not be
           considered identical to the base resource's name and the translation will
           not be used.

           https://en.wikipedia.org/wiki/Byte_order_mark

        1 error
        """
          .trimIndent()
      )
  }

  @Test
  fun `test checkDependencies on KMP project with custom jvm target name`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    Assume.assumeFalse(aggregateReports)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          jvm("desktop")
          sourceSets.getByName("desktopMain") {
              dependencies {
                  implementation(project(":kmpJvmOnly"))
                  implementation(project(":kmpSecondLib"))
              }
          }
      }
      lint {
          checkDependencies = true
          enable += "ByteOrderMark"
          textReport = true
          abortOnError = false
      }
      """
        .trimIndent(),
    )
    TestFileUtils.appendToFile(
      project.getSubproject("kmpJvmOnly").ktsBuildFile,
      """
      lint {
          enable += "ByteOrderMark"
      }
      """
        .trimIndent(),
    )
    TestFileUtils.searchAndReplace(
      project.getSubproject("kmpSecondLib").ktsBuildFile,
      "id(\"com.android.kotlin.multiplatform.library\")",
      """
      id("com.android.kotlin.multiplatform.library")
      id("com.android.lint")
      """
        .trimIndent(),
    )
    TestFileUtils.appendToFile(
      project.getSubproject("kmpSecondLib").ktsBuildFile,
      """
      lint {
          enable += "ByteOrderMark"
      }
      """
        .trimIndent(),
    )

    val kmpJvmOnlyFile =
      FileUtils.join(
        project.getSubproject("kmpJvmOnly").projectDir,
        "src",
        "jvmMain",
        "kotlin",
        "com",
        "example",
        "kmpjvmonly",
        "KmpJvmOnlyLibClass.kt",
      )
    TestFileUtils.addMethod(
      kmpJvmOnlyFile,
      // language=kotlin
      """
                fun getByteOrderMark(): String {
                    return "$byteOrderMark"
                }
            """
        .trimIndent(),
    )

    val kmpSecondLibJvmFile =
      FileUtils.join(
        project.getSubproject("kmpSecondLib").projectDir,
        "src",
        "jvmMain",
        "kotlin",
        "com",
        "example",
        "kmpsecondlib",
        "KmpSecondLibJvmBom.kt",
      )
    kmpSecondLibJvmFile.parentFile.mkdirs()
    kmpSecondLibJvmFile.writeText(
      // language=kotlin
      """
      package com.example.kmpsecondlib

      fun getSecondLibJvmByteOrderMark(): String {
          return "$byteOrderMark"
      }
      """
        .trimIndent()
    )

    getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintJvm").apply {
      assertTask(":kmpFirstLib:lintAnalyzeDesktopMain").didWork()
      assertTask(":kmpJvmOnly:lintAnalyzeJvmMain").didWork()
      assertTask(":kmpSecondLib:lintAnalyzeJvmMain").didWork()
    }

    val jvmReportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}.txt")
    PathSubject.assertThat(jvmReportFile)
      .contentWithUnixLineSeparatorsIsExactly(
        """
        ${kmpJvmOnlyFile.absolutePath}:9: Error: Found byte-order-mark in the middle of a file [ByteOrderMark]
            return "$byteOrderMark"
                    ~
        ${kmpSecondLibJvmFile.absolutePath}:4: Error: Found byte-order-mark in the middle of a file [ByteOrderMark]
            return "$byteOrderMark"
                    ~

           Explanation for issues of type "ByteOrderMark":
           Lint will flag any byte-order-mark (BOM) characters it finds in the middle
           of a file. Since we expect files to be encoded with UTF-8 (see the
           EnforceUTF8 issue), the BOM characters are not necessary, and they are not
           handled correctly by all tools. For example, if you have a BOM as part of a
           resource name in one particular translation, that name will not be
           considered identical to the base resource's name and the translation will
           not be used.

           https://en.wikipedia.org/wiki/Byte_order_mark

        2 errors
        """
          .trimIndent()
      )
  }

  @Test
  fun `test explicit lint baseline warns and serializes updateLintBaseline with jvm and android targets`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    Assume.assumeFalse(aggregateReports)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          jvm()
      }
      lint {
          enable += "ByteOrderMark"
          textReport = true
          abortOnError = false
          baseline = file("custom-lint-baseline.xml")
      }
      """
        .trimIndent(),
    )

    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)

    val jvmClassFile =
      FileUtils.join(project.getSubproject("kmpFirstLib").projectDir, "src", "jvmMain", "kotlin", "com", "example", "Foo.kt")
    jvmClassFile.parentFile.mkdirs()
    TestFileUtils.appendToFile(
      jvmClassFile,
      // language=kotlin
      """
                package com.example

                fun getByteOrderMark(): String {
                    return "$byteOrderMark"
                }
            """
        .trimIndent(),
    )

    val baselineFile = File(project.getSubproject("kmpFirstLib").projectDir, "custom-lint-baseline.xml")
    PathSubject.assertThat(baselineFile).doesNotExist()

    val updateResult = getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:updateLintBaseline")
    updateResult.assertOutputContains(
      "Configuring an explicit `lint.baseline` in a Kotlin Multiplatform project with both Android and JVM targets " +
        "causes Android and JVM `:updateLintBaseline` tasks to share the same baseline file (${baselineFile.path}), which can overwrite each other. " +
        "Remove the explicit `lint.baseline` and set `android.experimental.lint.defaultBaselineConvention=true` " +
        "to use separate target-specific baselines (`lint-baseline-android.xml` and `lint-baseline-jvm.xml`)."
    )
    Truth.assertThat(updateResult.tasks)
      .containsAtLeast(":kmpFirstLib:updateLintBaselineJvm", ":kmpFirstLib:updateLintBaselineAndroidMain")
      .inOrder()
    PathSubject.assertThat(baselineFile).exists()

    val standardDryRunTasks =
      extractDryRunTasks(getExecutor().with(BooleanOption.LINT_REPORT_AGGREGATION, false).withArgument("--dry-run").run(":kmpFirstLib:lint"))
    Truth.assertThat(standardDryRunTasks).containsAtLeast(":kmpFirstLib:lintReportJvm", ":kmpFirstLib:lintReportAndroidMain").inOrder()

    val aggregatedDryRunTasks =
      extractDryRunTasks(getExecutor().with(BooleanOption.LINT_REPORT_AGGREGATION, true).withArgument("--dry-run").run(":kmpFirstLib:lint"))
    Truth.assertThat(aggregatedDryRunTasks)
      .containsAtLeast(
        ":kmpFirstLib:createLocalLintReportJvm",
        ":kmpFirstLib:createAggregatedLintReportJvm",
        ":kmpFirstLib:createLocalLintReportAndroidMain",
        ":kmpFirstLib:createAggregatedLintReportAndroidMain",
      )
      .inOrder()
  }

  @Test
  fun `test custom lint outputs warn and serialize copy tasks with jvm and android targets`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    val kmpFirstLib = project.getSubproject("kmpFirstLib")
    val customTextOutput = File(kmpFirstLib.projectDir, "custom-lint.txt")
    val customHtmlOutput = File(kmpFirstLib.projectDir, "custom-lint.html")
    val customXmlOutput = File(kmpFirstLib.projectDir, "custom-lint.xml")

    // Android-only KMP project: no custom output collision warning.
    TestFileUtils.appendToFile(
      kmpFirstLib.ktsBuildFile,
      """
      lint {
          textOutput = file("custom-lint.txt")
      }
      """
        .trimIndent(),
    )
    getExecutor().run(":kmpFirstLib:tasks").assertOutputDoesNotContain("Configuring custom lint report outputs")

    // Multi-target KMP with stdout textOutput: ignored (no collision warning and no copy tasks).
    TestFileUtils.searchAndReplace(
      kmpFirstLib.ktsBuildFile,
      """textOutput = file("custom-lint.txt")""",
      """textOutput = File("stdout")""",
    )
    TestFileUtils.appendToFile(
      kmpFirstLib.ktsBuildFile,
      """
      kotlin {
          jvm()
      }
      """
        .trimIndent(),
    )
    val stdoutTasksResult = getExecutor().run(":kmpFirstLib:tasks")
    stdoutTasksResult.assertOutputDoesNotContain("Configuring custom lint report outputs")
    Truth.assertThat(extractLintTaskNames(stdoutTasksResult)).containsNoneOf("copyAndroidMainLintReports", "copyJvmLintReports")

    // Multi-target KMP with custom textOutput and htmlOutput: warns and serializes copy tasks.
    TestFileUtils.searchAndReplace(
      kmpFirstLib.ktsBuildFile,
      """textOutput = File("stdout")""",
      """
      textOutput = file("custom-lint.txt")
      htmlOutput = file("custom-lint.html")
      """
        .trimIndent(),
    )
    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)
    val jvmClassFile = FileUtils.join(kmpFirstLib.projectDir, "src", "jvmMain", "kotlin", "com", "example", "Foo.kt")
    jvmClassFile.parentFile.mkdirs()
    TestFileUtils.appendToFile(
      jvmClassFile,
      // language=kotlin
      """
      package com.example

      fun getByteOrderMark(): String {
          return "$byteOrderMark"
      }
      """
        .trimIndent(),
    )

    val lintResult = getExecutor().run(":kmpFirstLib:lint")
    lintResult.assertOutputContains(
      "Configuring custom lint report outputs (`lint.textOutput` (${customTextOutput.path}), `lint.htmlOutput` (${customHtmlOutput.path})) " +
        "in a Kotlin Multiplatform project with both Android and JVM targets " +
        "causes Android and JVM lint report copy tasks (`copyAndroidMainLintReports` and `copyJvmLintReports`) to write to the same file(s), which can overwrite each other. " +
        "Remove the custom output path(s) to use the default target-specific reports in `build/reports/`."
    )
    Truth.assertThat(lintResult.tasks)
      .containsAtLeast(":kmpFirstLib:copyJvmLintReports", ":kmpFirstLib:copyAndroidMainLintReports")
      .inOrder()
    PathSubject.assertThat(customTextOutput).exists()
    PathSubject.assertThat(customHtmlOutput).exists()
    PathSubject.assertThat(File(kmpFirstLib.buildDir, "reports/${reportPrefix()}.txt"))
      .contains("Found byte-order-mark in the middle of a file [ByteOrderMark]")
    PathSubject.assertThat(File(kmpFirstLib.buildDir, "reports/${reportPrefix()}-androidMain.txt"))
      .contains("Error: Call requires API level 26, or core library desugaring (current min is 22): java.time.LocalDate#now [NewApi]")
    getExecutor().run(":kmpFirstLib:lint").assertConfigurationCacheHit()

    // Deprecated nested kotlin.android.lint.xmlOutput includes forwarding note in warning.
    TestFileUtils.searchAndReplace(
      kmpFirstLib.ktsBuildFile,
      """
      textOutput = file("custom-lint.txt")
      htmlOutput = file("custom-lint.html")
      """
        .trimIndent(),
      "",
    )
    TestFileUtils.appendToFile(
      kmpFirstLib.ktsBuildFile,
      """
      kotlin {
          android {
              lint {
                  xmlOutput = file("custom-lint.xml")
              }
          }
      }
      """
        .trimIndent(),
    )
    getExecutor()
      .run(":kmpFirstLib:tasks")
      .assertOutputContains(
        "`kotlin.android.lint.xmlOutput` now forwards to the shared top-level `lint.xmlOutput`. " +
          "Configuring custom lint report outputs (`lint.xmlOutput` (${customXmlOutput.path})) " +
          "in a Kotlin Multiplatform project with both Android and JVM targets " +
          "causes Android and JVM lint report copy tasks (`copyAndroidMainLintReports` and `copyJvmLintReports`) to write to the same file(s), which can overwrite each other. " +
          "Remove the custom output path(s) to use the default target-specific reports in `build/reports/`."
      )
  }

  @Test
  fun `test default lint baselines convention on project with jvm and android targets`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          jvm()
      }
      lint {
          enable += "ByteOrderMark"
          textReport = true
          abortOnError = false
      }
      """
        .trimIndent(),
    )

    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)

    val jvmClassFile =
      FileUtils.join(project.getSubproject("kmpFirstLib").projectDir, "src", "jvmMain", "kotlin", "com", "example", "Foo.kt")
    jvmClassFile.parentFile.mkdirs()
    TestFileUtils.appendToFile(
      jvmClassFile,
      // language=kotlin
      """
                package com.example

                fun getByteOrderMark(): String {
                    return "$byteOrderMark"
                }
            """
        .trimIndent(),
    )

    val jvmBaselineFile = File(project.getSubproject("kmpFirstLib").projectDir, "lint-baseline-jvm.xml")
    val androidBaselineFile = File(project.getSubproject("kmpFirstLib").projectDir, "lint-baseline-android.xml")
    val defaultBaselineFile = File(project.getSubproject("kmpFirstLib").projectDir, "lint-baseline.xml")
    PathSubject.assertThat(jvmBaselineFile).doesNotExist()
    PathSubject.assertThat(androidBaselineFile).doesNotExist()
    PathSubject.assertThat(defaultBaselineFile).doesNotExist()

    getExecutor().with(BooleanOption.LINT_DEFAULT_BASELINE_CONVENTION, true).run(":kmpFirstLib:clean", ":kmpFirstLib:updateLintBaseline")

    PathSubject.assertThat(jvmBaselineFile).exists()
    PathSubject.assertThat(androidBaselineFile).exists()
    PathSubject.assertThat(defaultBaselineFile).doesNotExist()

    PathSubject.assertThat(jvmBaselineFile).contains("ByteOrderMark")
    PathSubject.assertThat(jvmBaselineFile).doesNotContain("NewApi")
    PathSubject.assertThat(androidBaselineFile).contains("NewApi")
    PathSubject.assertThat(androidBaselineFile).doesNotContain("ByteOrderMark")

    getExecutor().with(BooleanOption.LINT_DEFAULT_BASELINE_CONVENTION, true).run(":kmpFirstLib:lint")
    val androidReportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(androidReportFile).exists()
    PathSubject.assertThat(androidReportFile).doesNotContain("Error: Call requires API level 26")
    val jvmReportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}.txt")
    PathSubject.assertThat(jvmReportFile).exists()
    PathSubject.assertThat(jvmReportFile).doesNotContain("Found byte-order-mark in the middle of a file")
  }

  @Test
  fun `test legacy lint baseline fallback on KMP project in reporting mode`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          jvm()
      }
      lint {
          enable += "ByteOrderMark"
          textReport = true
          abortOnError = false
      }
      """
        .trimIndent(),
    )

    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)

    val jvmClassFile =
      FileUtils.join(project.getSubproject("kmpFirstLib").projectDir, "src", "jvmMain", "kotlin", "com", "example", "Foo.kt")
    jvmClassFile.parentFile.mkdirs()
    TestFileUtils.appendToFile(
      jvmClassFile,
      // language=kotlin
      """
                package com.example

                fun getByteOrderMark(): String {
                    return "$byteOrderMark"
                }
            """
        .trimIndent(),
    )

    val legacyBaselineFile = File(project.getSubproject("kmpFirstLib").projectDir, "lint-baseline.xml")
    val jvmBaselineFile = File(project.getSubproject("kmpFirstLib").projectDir, "lint-baseline-jvm.xml")
    val androidBaselineFile = File(project.getSubproject("kmpFirstLib").projectDir, "lint-baseline-android.xml")

    TestFileUtils.appendToFile(
      legacyBaselineFile,
      """
      <issues format="6" by="lint">
          <issue
              id="ByteOrderMark"
              message="Found byte-order-mark in the middle of a file"
              errorLine1="    return &quot;$byteOrderMark&quot;"
              errorLine2="            ~">
              <location
                  file="src/jvmMain/kotlin/com/example/Foo.kt"
                  line="4"
                  column="13"/>
          </issue>
          <issue
              id="NewApi"
              message="Call requires API level 26, or core library desugaring (current min is 22): `java.time.LocalDate#getMonth`"
              errorLine1="    val date = LocalDate.now().month.name"
              errorLine2="                               ~~~~~">
              <location
                  file="src/androidMain/kotlin/com/example/kmpfirstlib/KmpAndroidFirstLibClass.kt"
                  line="34"
                  column="32"/>
          </issue>
          <issue
              id="NewApi"
              message="Call requires API level 26, or core library desugaring (current min is 22): `java.time.LocalDate#now`"
              errorLine1="    val date = LocalDate.now().month.name"
              errorLine2="                         ~~~">
              <location
                  file="src/androidMain/kotlin/com/example/kmpfirstlib/KmpAndroidFirstLibClass.kt"
                  line="34"
                  column="26"/>
          </issue>
      </issues>
      """
        .trimIndent(),
    )

    PathSubject.assertThat(jvmBaselineFile).doesNotExist()
    PathSubject.assertThat(androidBaselineFile).doesNotExist()
    PathSubject.assertThat(legacyBaselineFile).exists()

    getExecutor().with(BooleanOption.LINT_DEFAULT_BASELINE_CONVENTION, true).run(":kmpFirstLib:clean", ":kmpFirstLib:lint")

    val jvmReportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}.txt")
    PathSubject.assertThat(jvmReportFile).exists()
    PathSubject.assertThat(jvmReportFile).doesNotContain("Found byte-order-mark in the middle of a file")

    val androidReportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(androidReportFile).exists()
    PathSubject.assertThat(androidReportFile).doesNotContain("Error: Call requires API level 26")
  }

  @Test
  fun `test legacy lint baseline is not used after migration to target baselines`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          jvm()
      }
      lint {
          enable += "ByteOrderMark"
          textReport = true
          abortOnError = false
      }
      """
        .trimIndent(),
    )

    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)

    val jvmClassFile =
      FileUtils.join(project.getSubproject("kmpFirstLib").projectDir, "src", "jvmMain", "kotlin", "com", "example", "Foo.kt")
    jvmClassFile.parentFile.mkdirs()
    TestFileUtils.appendToFile(
      jvmClassFile,
      // language=kotlin
      """
                package com.example

                fun getByteOrderMark(): String {
                    return "$byteOrderMark"
                }
            """
        .trimIndent(),
    )

    val legacyBaselineFile = File(project.getSubproject("kmpFirstLib").projectDir, "lint-baseline.xml")
    val jvmBaselineFile = File(project.getSubproject("kmpFirstLib").projectDir, "lint-baseline-jvm.xml")
    val androidBaselineFile = File(project.getSubproject("kmpFirstLib").projectDir, "lint-baseline-android.xml")

    // Legacy baseline initially exists
    TestFileUtils.appendToFile(
      legacyBaselineFile,
      """
      <issues format="6" by="lint">
          <issue
              id="ByteOrderMark"
              message="Found byte-order-mark in the middle of a file"
              errorLine1="    return &quot;$byteOrderMark&quot;"
              errorLine2="            ~">
              <location
                  file="src/jvmMain/kotlin/com/example/Foo.kt"
                  line="4"
                  column="13"/>
          </issue>
      </issues>
      """
        .trimIndent(),
    )

    // Running updateLintBaseline creates target-specific baselines
    getExecutor().with(BooleanOption.LINT_DEFAULT_BASELINE_CONVENTION, true).run(":kmpFirstLib:updateLintBaseline")
    PathSubject.assertThat(jvmBaselineFile).exists()
    PathSubject.assertThat(androidBaselineFile).exists()

    // If JVM baseline is deleted (e.g. all JVM issues were fixed), running lint should not fall back
    // to the stale legacy baseline because the project has already migrated to target-specific baselines
    jvmBaselineFile.delete()

    getExecutor().with(BooleanOption.LINT_DEFAULT_BASELINE_CONVENTION, true).run(":kmpFirstLib:clean", ":kmpFirstLib:lint")

    val jvmReportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}.txt")
    PathSubject.assertThat(jvmReportFile).exists()
    PathSubject.assertThat(jvmReportFile).contains("Found byte-order-mark in the middle of a file")

    val androidReportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(androidReportFile).exists()
    PathSubject.assertThat(androidReportFile).doesNotContain("Error: Call requires API level 26")
  }

  @Test
  fun `test running lint on app with KMP dependency with jvm and android targets`() {
    TestFileUtils.appendToFile(
      project.getSubproject("app").ktsBuildFile,
      """
      android {
          defaultConfig {
              minSdk = 24
          }
          lint {
              checkDependencies = true
              textReport = true
              abortOnError = false
          }
      }
      """
        .trimIndent(),
    )

    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          jvm()
      }
      lint {
          enable += "ByteOrderMark"
          textReport = true
          abortOnError = false
      }
      """
        .trimIndent(),
    )

    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)

    val jvmClassFile =
      FileUtils.join(project.getSubproject("kmpFirstLib").projectDir, "src", "jvmMain", "kotlin", "com", "example", "Foo.kt")
    jvmClassFile.parentFile.mkdirs()
    TestFileUtils.appendToFile(
      jvmClassFile,
      // language=kotlin
      """
                package com.example

                fun getByteOrderMark(): String {
                    return "$byteOrderMark"
                }
            """
        .trimIndent(),
    )

    getExecutor().run(listOf(":app:clean") + lintTasks("Debug", aggregateReports, ":app"))

    val reportFile =
      File(
        project.getSubproject("app").buildDir,
        if (aggregateReports) "reports/aggregated-lint-results-debug.txt" else "reports/lint-results-debug.txt",
      )

    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile)
      .containsAllOf(
        "Error: Call requires API level 26, or core library desugaring (current min is 24): java.time.LocalDate#getMonth [NewApi]",
        "Error: Call requires API level 26, or core library desugaring (current min is 24): java.time.LocalDate#now [NewApi]",
      )
    // We don't expect to see non-Android lint issues in downstream lint reports.
    PathSubject.assertThat(reportFile).doesNotContain("Found byte-order-mark in the middle of a file [ByteOrderMark]")
  }

  @Test
  fun `test app checkDependencies falls back to exploded aar when KMP dependency omits lint plugin`() {
    Assume.assumeFalse(aggregateReports)
    TestFileUtils.appendToFile(
      project.getSubproject("app").ktsBuildFile,
      """
      android {
          defaultConfig { minSdk = 24 }
          lint { checkDependencies = true; textReport = true; abortOnError = false }
      }
      """
        .trimIndent(),
    )
    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)
    removeLintPluginFromKmpFirstLib()

    getExecutor().run(":app:clean", ":app:lintDebug").apply {
      assertOutputContains(
        """
        Warning: Lint will treat :kmpFirstLib as an external dependency and not analyze it.
         * Recommended Action: Apply the 'com.android.lint' plugin to project :kmpFirstLib (for Kotlin Multiplatform Android libraries) or ensure lint is enabled for its variant to enable lint to analyze those sources.
        """
          .trimIndent()
      )
      assertOutputDoesNotContain("Warning: Lint will treat :androidLib as an external dependency")
    }

    val reportFile = File(project.getSubproject("app").buildDir, "reports/lint-results-debug.txt")
    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).doesNotContain("java.time.LocalDate")

    val librariesXmlFile =
      File(
        project.getSubproject("app").buildDir,
        "intermediates/lint_report_lint_model/debug/generateDebugLintReportModel/debug-artifact-libraries.xml",
      )
    PathSubject.assertThat(librariesXmlFile).contains("""resolved="artifacts:kmpFirstLib:unspecified"""")
    PathSubject.assertThat(librariesXmlFile).doesNotContain("""project=":kmpFirstLib"""")
    PathSubject.assertThat(librariesXmlFile).contains("""project=":androidLib"""")
  }

  @Test
  fun `test no lint tasks if lint plugin not applied`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    val lintTasksWithPlugin = extractLintTaskNames(getExecutor().run("kmpFirstLib:tasks"))
    val expectedTasks =
      if (aggregateReports) {
        listOf("lint", "lintAggregatedAndroidMain", "lintAndroidMain", "lintFix", "lintVital", "updateLintBaseline")
      } else {
        listOf("lint", "lintAndroidMain", "lintFix", "lintVital", "updateLintBaseline")
      }
    Truth.assertThat(lintTasksWithPlugin).containsExactlyElementsIn(expectedTasks)

    removeLintPluginFromKmpFirstLib()
    val lintTasksWithoutPlugin = extractLintTaskNames(getExecutor().run("kmpFirstLib:tasks"))
    Truth.assertThat(lintTasksWithoutPlugin).isEmpty()
  }

  @Test
  fun `test kmp test lint tasks only registered when lint plugin applied`() {
    Truth.assertThat(getKmpTestLintTaskNames())
      .containsExactly(
        "generateAndroidDeviceTestLintModel",
        "generateAndroidHostTestLintModel",
        "lintAnalyzeAndroidDeviceTest",
        "lintAnalyzeAndroidHostTest",
      )

    removeLintPluginFromKmpFirstLib()
    Truth.assertThat(getKmpTestLintTaskNames()).isEmpty()
  }

  private fun getKmpTestLintTaskNames(): List<String> {
    val taskNames = mutableListOf<String>()
    getExecutor().run(":kmpFirstLib:tasks", "--all").stdout.use { scanner ->
      while (scanner.hasNextLine()) {
        val taskName = scanner.nextLine().trim().substringBefore(" ")
        if (
          taskName.contains("lint", ignoreCase = true) && (taskName.contains("AndroidHostTest") || taskName.contains("AndroidDeviceTest"))
        ) {
          taskNames.add(taskName)
        }
      }
    }
    return taskNames
  }

  @Test
  fun `test lint on KMP project with android target but no jvm target`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)

    val result = getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lint")
    result.assertTask(":kmpFirstLib:lintAndroidMain").didWork()

    val jvmReportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}.txt")
    PathSubject.assertThat(jvmReportFile).doesNotExist()

    val androidReportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(androidReportFile).exists()
    PathSubject.assertThat(androidReportFile)
      .contains("Error: Call requires API level 26, or core library desugaring (current min is 22): java.time.LocalDate#now [NewApi]")

    // Verify lifecycle tasks (updateLintBaseline, lintFix, lintVital) work cleanly without creating
    // phantom JVM baselines or executing JVM lint tasks.
    val baselineResult = getExecutor().with(BooleanOption.LINT_DEFAULT_BASELINE_CONVENTION, true).run(":kmpFirstLib:updateLintBaseline")
    baselineResult.assertTask(":kmpFirstLib:updateLintBaselineAndroidMain").didWork()
    val androidBaselineFile = File(project.getSubproject("kmpFirstLib").projectDir, "lint-baseline-android.xml")
    val jvmBaselineFile = File(project.getSubproject("kmpFirstLib").projectDir, "lint-baseline-jvm.xml")
    PathSubject.assertThat(androidBaselineFile).exists()
    PathSubject.assertThat(androidBaselineFile).contains("NewApi")
    PathSubject.assertThat(jvmBaselineFile).doesNotExist()

    val fixAndVitalResult = getExecutor().run(":kmpFirstLib:lintFix", ":kmpFirstLib:lintVital")
    fixAndVitalResult.assertTask(":kmpFirstLib:lintFixAndroidMain").didWork()

    // Verify check task still depends on lint -> lintAndroidMain.
    val dryRunTasks = extractDryRunTasks(getExecutor().withArgument("--dry-run").run(":kmpFirstLib:check"))
    Truth.assertThat(dryRunTasks).containsAtLeast(":kmpFirstLib:lint", ":kmpFirstLib:lintAndroidMain")

    val allLintTasks = extractLintTaskNames(getExecutor().run(":kmpFirstLib:tasks", "--all"))
    Truth.assertThat(allLintTasks).containsAtLeast("lint", "lintAndroidMain", "lintFix", "updateLintBaseline", "lintVital")
    Truth.assertThat(allLintTasks.filter { it.contains("Jvm", ignoreCase = true) }).isEmpty()
  }

  @Test
  fun `test lint report aggregation on project with jvm and android targets`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          jvm()
          sourceSets.getByName("jvmMain") { dependencies { implementation(project(":kmpJvmOnly")) } }
      }
      lint { checkDependencies = false }
      """
        .trimIndent(),
    )
    TestFileUtils.appendToFile(project.getSubproject("kmpJvmOnly").ktsBuildFile, """lint { enable += "ByteOrderMark" }""")
    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)

    val jvmClassFile = File(project.getSubproject("kmpFirstLib").projectDir, "src/jvmMain/kotlin/com/example/Foo.kt")
    jvmClassFile.parentFile.mkdirs()
    jvmClassFile.writeText("package com.example\nfun getByteOrderMark(): String { return \"$byteOrderMark\" }\n")
    val kmpJvmOnlyFile =
      File(project.getSubproject("kmpJvmOnly").projectDir, "src/jvmMain/kotlin/com/example/kmpjvmonly/KmpJvmOnlyLibClass.kt")
    TestFileUtils.addMethod(kmpJvmOnlyFile, """fun getByteOrderMark(): String { return "$byteOrderMark" }""")

    val result = getExecutor().with(BooleanOption.LINT_REPORT_AGGREGATION, true).run(":kmpFirstLib:clean", ":kmpFirstLib:lint")
    Truth.assertThat(result.tasks)
      .containsAtLeast(
        ":kmpFirstLib:createLocalLintReportAndroidMain",
        ":kmpFirstLib:createAggregatedLintReportAndroidMain",
        ":kmpFirstLib:lintAndroidMain",
        ":kmpFirstLib:lintAggregatedAndroidMain",
        ":kmpFirstLib:createLocalLintReportJvm",
        ":kmpFirstLib:createAggregatedLintReportJvm",
        ":kmpFirstLib:lintJvm",
        ":kmpFirstLib:lintAggregatedJvm",
      )
    Truth.assertThat(result.tasks).containsNoneOf(":kmpFirstLib:lintReportAndroidMain", ":kmpFirstLib:lintReportJvm")

    fun expectedBomReport(vararg entries: Triple<File, Int, String>): String = buildString {
      for ((file, line, indent) in entries) {
        appendLine("${file.absolutePath}:$line: Error: Found byte-order-mark in the middle of a file [ByteOrderMark]")
        appendLine("""${indent}fun getByteOrderMark(): String { return "$byteOrderMark" }""")
        appendLine("${indent}                                         ~")
      }
      append(
        "\n   Explanation for issues of type \"ByteOrderMark\":\n" +
          "   Lint will flag any byte-order-mark (BOM) characters it finds in the middle\n" +
          "   of a file. Since we expect files to be encoded with UTF-8 (see the\n" +
          "   EnforceUTF8 issue), the BOM characters are not necessary, and they are not\n" +
          "   handled correctly by all tools. For example, if you have a BOM as part of a\n" +
          "   resource name in one particular translation, that name will not be\n" +
          "   considered identical to the base resource's name and the translation will\n" +
          "   not be used.\n\n" +
          "   https://en.wikipedia.org/wiki/Byte_order_mark\n\n" +
          "${entries.size} error${if (entries.size == 1) "" else "s"}"
      )
    }

    val reportsDir = File(project.getSubproject("kmpFirstLib").buildDir, "reports")
    PathSubject.assertThat(File(reportsDir, "local-lint-results.txt"))
      .contentWithUnixLineSeparatorsIsExactly(expectedBomReport(Triple(jvmClassFile, 2, "")))
    PathSubject.assertThat(File(reportsDir, "aggregated-lint-results.txt"))
      .contentWithUnixLineSeparatorsIsExactly(expectedBomReport(Triple(jvmClassFile, 2, ""), Triple(kmpJvmOnlyFile, 8, "    ")))
    PathSubject.assertThat(File(reportsDir, "local-lint-results.html"))
      .containsAllOf("<title>Lint Report Without Dependencies</title>", "const lintReport = {")
    PathSubject.assertThat(File(reportsDir, "aggregated-lint-results.html"))
      .containsAllOf("<title>Lint Report With Dependencies</title>", "const lintReport = {")
    val newApiError = "Error: Call requires API level 26, or core library desugaring (current min is 22): java.time.LocalDate#now [NewApi]"
    PathSubject.assertThat(File(reportsDir, "local-lint-results-androidMain.txt")).contains(newApiError)
    PathSubject.assertThat(File(reportsDir, "aggregated-lint-results-androidMain.txt")).contains(newApiError)
  }

  @Test
  fun `test lint on KMP project with no android or jvm targets`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    TestFileUtils.searchAndReplace(project.getSubproject("kmpJvmOnly").ktsBuildFile, "jvm()", "js()")

    val result = getExecutor().run(":kmpJvmOnly:clean", ":kmpJvmOnly:lint")
    Truth.assertThat(result.tasks).contains(":kmpJvmOnly:lint")

    val reportFile = File(project.getSubproject("kmpJvmOnly").buildDir, "reports/${reportPrefix()}.txt")
    PathSubject.assertThat(reportFile).doesNotExist()

    val lifecycleResult =
      getExecutor()
        .with(BooleanOption.LINT_DEFAULT_BASELINE_CONVENTION, true)
        .run(":kmpJvmOnly:updateLintBaseline", ":kmpJvmOnly:lintFix", ":kmpJvmOnly:lintVital")
    Truth.assertThat(lifecycleResult.tasks)
      .containsAtLeast(":kmpJvmOnly:updateLintBaseline", ":kmpJvmOnly:lintFix", ":kmpJvmOnly:lintVital")
    val jvmBaselineFile = File(project.getSubproject("kmpJvmOnly").projectDir, "lint-baseline-jvm.xml")
    PathSubject.assertThat(jvmBaselineFile).doesNotExist()

    val dryRunTasks = extractDryRunTasks(getExecutor().withArgument("--dry-run").run(":kmpJvmOnly:check"))
    Truth.assertThat(dryRunTasks).contains(":kmpJvmOnly:lint")

    val allLintTasks = extractLintTaskNames(getExecutor().run(":kmpJvmOnly:tasks", "--all"))
    Truth.assertThat(allLintTasks).containsExactly("lint", "lintFix", "lintVital", "updateLintBaseline")
  }

  /** Regression test for b/330911660 */
  @Test
  fun `test external KMP dependency`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpJvmOnly").ktsBuildFile,
      """
      kotlin {
          sourceSets.getByName("jvmTest") {
              dependencies {
                  implementation("org.jetbrains.skiko:skiko:0.7.7")
              }
          }
      }
      """
        .trimIndent(),
    )

    getExecutor().run(":kmpJvmOnly:clean", ":kmpJvmOnly:lint")
  }

  @Test
  fun `test lint targetSdk falls back to minSdk when unset`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    addCustomSplashScreenToKmpFirstLib()

    getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintAndroidMain")

    val lintModelFile =
      File(project.getSubproject("kmpFirstLib").buildDir, "intermediates/incremental/lintAnalyzeAndroidMain/androidMain.xml")
    PathSubject.assertThat(lintModelFile).exists()
    PathSubject.assertThat(lintModelFile).contains("""targetSdkVersion="22"""")

    val reportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).doesNotContain("CustomSplashScreen")
  }

  @Test
  fun `test lint respects explicit lint targetSdk`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      lint {
          targetSdk = 31
      }
      """
        .trimIndent(),
    )
    addCustomSplashScreenToKmpFirstLib()

    getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintAndroidMain")

    val lintModelFile =
      File(project.getSubproject("kmpFirstLib").buildDir, "intermediates/incremental/lintAnalyzeAndroidMain/androidMain.xml")
    PathSubject.assertThat(lintModelFile).exists()
    PathSubject.assertThat(lintModelFile).contains("""targetSdkVersion="31"""")

    val reportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).contains("Warning: The application should not provide its own launch screen [CustomSplashScreen]")
  }

  @Test
  fun `test lint respects explicit lint targetSdkPreview`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    val previewCodename = SdkVersionInfo.getBuildCode(SdkVersionInfo.HIGHEST_KNOWN_API) ?: "CINNAMON_BUN"
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      lint {
          targetSdkPreview = "$previewCodename"
      }
      """
        .trimIndent(),
    )
    addCustomSplashScreenToKmpFirstLib()

    getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintAndroidMain")

    val lintModelFile =
      File(project.getSubproject("kmpFirstLib").buildDir, "intermediates/incremental/lintAnalyzeAndroidMain/androidMain.xml")
    PathSubject.assertThat(lintModelFile).exists()
    PathSubject.assertThat(lintModelFile).contains("""targetSdkVersion="$previewCodename"""")

    val reportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).contains("Warning: The application should not provide its own launch screen [CustomSplashScreen]")
  }

  @Test
  fun `test top-level lint disable and abortOnError configure KMP Android lint`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)

    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      lint {
          abortOnError = true
      }
      """
        .trimIndent(),
    )
    val failureResult = getExecutor().expectFailure().run(":kmpFirstLib:clean", ":kmpFirstLib:lintAndroidMain")
    val kmpFirstLib = project.getSubproject("kmpFirstLib")
    val sourceFile =
      FileUtils.join(kmpFirstLib.projectDir, "src", "androidMain", "kotlin", "com", "example", "kmpfirstlib", "KmpAndroidFirstLibClass.kt")
    val reportFile = File(kmpFirstLib.buildDir, "reports/${reportPrefix()}-androidMain.txt")
    val intermediateReportFile =
      File(
        kmpFirstLib.buildDir,
        if (aggregateReports) {
          "intermediates/lint_intermediate_text_report/androidMain/createLocalLintReportAndroidMain/lint-results-androidMain.txt"
        } else {
          "intermediates/lint_intermediate_text_report/androidMain/lintReportAndroidMain/lint-results-androidMain.txt"
        },
      )
    val expectedLintError =
      """
      For more details, see https://developer.android.com/studio/write/lint#snapshot

      Lint found 2 errors. First failure:

      ${sourceFile.absolutePath}:34: Error: Call requires API level 26, or core library desugaring (current min is 22): java.time.LocalDate#getMonth [NewApi]
          val date = LocalDate.now().month.name
                                     ~~~~~

      The full lint text report is located at:
        ${intermediateReportFile.absolutePath}
      """
        .trimIndent()
    failureResult.assertErrorContains(expectedLintError.lines().joinToString("\n") { "  $it" })

    TestFileUtils.appendToFile(
      kmpFirstLib.ktsBuildFile,
      """
      lint {
          disable += "NewApi"
      }
      """
        .trimIndent(),
    )
    val passResult = getExecutor().run(":kmpFirstLib:lintAndroidMain")
    passResult.assertOutputDoesNotContain("kotlin.android.lint")

    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).doesNotContain("NewApi")
  }

  @Test
  fun `test lintLifecycle finalizeDsl configures KMP Android lint when lint plugin applied after KMP Android library plugin`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    verifyLintLifecycleFinalizeDslAndTaskRegistration()
  }

  @Test
  fun `test lintLifecycle finalizeDsl configures KMP Android lint when lint plugin applied before KMP Android library plugin`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    replaceRegex(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      Regex("""id\("com\.android\.kotlin\.multiplatform\.library"\)\r?\n(\s*)id\("com\.android\.lint"\)"""),
      "id(\"com.android.lint\")\n\$1id(\"com.android.kotlin.multiplatform.library\")",
    )
    verifyLintLifecycleFinalizeDslAndTaskRegistration()
  }

  private fun verifyLintLifecycleFinalizeDslAndTaskRegistration() {
    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)
    addCustomSplashScreenToKmpFirstLib()
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      lintLifecycle {
          finalizeDsl { lint ->
              lint.disable += "NewApi"
              lint.targetSdk = 31
              lint.ignoreTestSources = true
          }
      }
      """
        .trimIndent(),
    )

    val result = getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lint")
    result.assertTask(":kmpFirstLib:lintAndroidMain").didWork()

    val lintModelFile =
      File(project.getSubproject("kmpFirstLib").buildDir, "intermediates/incremental/lintAnalyzeAndroidMain/androidMain.xml")
    PathSubject.assertThat(lintModelFile).exists()
    PathSubject.assertThat(lintModelFile).contains("""targetSdkVersion="31"""")

    val reportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).doesNotContain("NewApi")
    PathSubject.assertThat(reportFile).contains("Warning: The application should not provide its own launch screen [CustomSplashScreen]")

    // Verifies finalizeDsl ran before KMP test lint task registration (ignoreTestSources = true).
    Truth.assertThat(getKmpTestLintTaskNames()).isEmpty()
  }

  @Test
  fun `test settings lint flows into KMP Android lint`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    val existingSettings = project.settingsFile.readText()
    project.settingsFile.writeText(
      """
      pluginManagement {
          apply from: "../commonLocalRepo.gradle", to: pluginManagement
      }
      plugins {
          id("com.android.settings") version "${Version.ANDROID_GRADLE_PLUGIN_VERSION}"
      }
      android {
          lint {
              disable.add("NewApi")
              targetSdk = 36
          }
      }
      $existingSettings
      """
        .trimIndent()
    )
    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)
    addCustomSplashScreenToKmpFirstLib()

    getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintAndroidMain")

    val lintModelFile =
      File(project.getSubproject("kmpFirstLib").buildDir, "intermediates/incremental/lintAnalyzeAndroidMain/androidMain.xml")
    PathSubject.assertThat(lintModelFile).exists()
    // API 36+ serializes with major.minor format ("36.0") in AndroidVersion / LintModel XML.
    PathSubject.assertThat(lintModelFile).contains("""targetSdkVersion="36.0"""")

    val reportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).doesNotContain("NewApi")
    PathSubject.assertThat(reportFile).contains("Warning: The application should not provide its own launch screen [CustomSplashScreen]")
  }

  @Test
  fun `test deprecated nested kotlin android lint forwards with warning when lint plugin applied`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)
    addCustomSplashScreenToKmpFirstLib()
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          android {
              lint {
                  disable += "NewApi"
                  targetSdk = 31
              }
          }
      }
      """
        .trimIndent(),
    )

    val result = getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintAndroidMain")
    result.assertOutputContains(
      """
      DSL element 'kotlin.android.lint' is obsolete and has been replaced with 'lint'.
      It will be removed in version 10.0 of the Android Gradle plugin.
      """
        .trimIndent()
    )

    val lintModelFile =
      File(project.getSubproject("kmpFirstLib").buildDir, "intermediates/incremental/lintAnalyzeAndroidMain/androidMain.xml")
    PathSubject.assertThat(lintModelFile).exists()
    PathSubject.assertThat(lintModelFile).contains("""targetSdkVersion="31"""")

    val reportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).doesNotContain("NewApi")
    PathSubject.assertThat(reportFile).contains("Warning: The application should not provide its own launch screen [CustomSplashScreen]")
  }

  @Test
  fun `test deprecated nested kotlin android lint replays when lint plugin applied later`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    removeLintPluginFromKmpFirstLib()
    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)
    addCustomSplashScreenToKmpFirstLib()
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          android {
              lint {
                  disable += "NewApi"
                  targetSdk = 31
                  textReport = true
                  abortOnError = false
              }
          }
      }
      apply(plugin = "com.android.lint")
      """
        .trimIndent(),
    )

    val result = getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintAndroidMain")
    result.assertOutputContains(
      """
      DSL element 'kotlin.android.lint' is obsolete and has been replaced with 'lint'.
      It will be removed in version 10.0 of the Android Gradle plugin.
      """
        .trimIndent()
    )

    val lintModelFile =
      File(project.getSubproject("kmpFirstLib").buildDir, "intermediates/incremental/lintAnalyzeAndroidMain/androidMain.xml")
    PathSubject.assertThat(lintModelFile).exists()
    PathSubject.assertThat(lintModelFile).contains("""targetSdkVersion="31"""")

    val reportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).doesNotContain("NewApi")
    PathSubject.assertThat(reportFile).contains("Warning: The application should not provide its own launch screen [CustomSplashScreen]")
  }

  @Test
  fun `test deprecated nested kotlin android lint property access replays when lint plugin applied later`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    removeLintPluginFromKmpFirstLib()
    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)
    addCustomSplashScreenToKmpFirstLib()
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          android {
              lint.disable += "NewApi"
              lint.targetSdk = 31
              lint.textReport = true
              lint.abortOnError = false
          }
      }
      apply(plugin = "com.android.lint")
      """
        .trimIndent(),
    )

    val result = getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintAndroidMain")
    result.assertOutputContains(
      """
      DSL element 'kotlin.android.lint' is obsolete and has been replaced with 'lint'.
      It will be removed in version 10.0 of the Android Gradle plugin.
      """
        .trimIndent()
    )

    val lintModelFile =
      File(project.getSubproject("kmpFirstLib").buildDir, "intermediates/incremental/lintAnalyzeAndroidMain/androidMain.xml")
    PathSubject.assertThat(lintModelFile).exists()
    PathSubject.assertThat(lintModelFile).contains("""targetSdkVersion="31"""")

    val reportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).doesNotContain("NewApi")
    PathSubject.assertThat(reportFile).contains("Warning: The application should not provide its own launch screen [CustomSplashScreen]")
  }

  @Test
  fun `test dual configuration of top-level lint and deprecated nested lint isolates getters and merges writes`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)
    addCustomSplashScreenToKmpFirstLib()
    val sharedLintXml = File(project.getSubproject("kmpFirstLib").projectDir, "shared-lint.xml")
    sharedLintXml.writeText(
      """
      <?xml version="1.0" encoding="UTF-8"?>
      <lint>
          <issue id="NewApi" severity="ignore" />
      </lint>
      """
        .trimIndent()
    )
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      lint {
          check(lintConfig == null) { "Expected top-level lintConfig to be unset" }
          lintConfig = file("shared-lint.xml")
      }
      kotlin {
          android {
              lint {
                  check(lintConfig == null) { "Expected nested lintConfig to stay isolated from top-level lint" }
                  lintConfig = file("shared-lint.xml")
                  targetSdk = 31
              }
          }
      }
      """
        .trimIndent(),
    )

    getExecutor().run(":kmpFirstLib:clean", ":kmpFirstLib:lintAndroidMain")

    val lintModelFile =
      File(project.getSubproject("kmpFirstLib").buildDir, "intermediates/incremental/lintAnalyzeAndroidMain/androidMain.xml")
    PathSubject.assertThat(lintModelFile).exists()
    PathSubject.assertThat(lintModelFile).contains("""targetSdkVersion="31"""")

    val reportFile = File(project.getSubproject("kmpFirstLib").buildDir, "reports/${reportPrefix()}-androidMain.txt")
    PathSubject.assertThat(reportFile).exists()
    PathSubject.assertThat(reportFile).doesNotContain("NewApi")
    PathSubject.assertThat(reportFile).contains("Warning: The application should not provide its own launch screen [CustomSplashScreen]")
  }

  @Test
  fun `test deprecated nested kotlin android lint warns when lint plugin not applied`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    removeLintPluginFromKmpFirstLib()
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          android {
              lint {
                  disable += "NewApi"
              }
          }
      }
      """
        .trimIndent(),
    )

    val result = getExecutor().run(":kmpFirstLib:tasks")
    result.assertOutputContains(
      "The 'com.android.lint' plugin is not applied, so lint configuration in 'kotlin.android.lint' has no effect and no lint tasks will be registered. " +
        "Apply the 'com.android.lint' plugin and move your lint configuration to the top-level 'lint {}' block."
    )
    Truth.assertThat(extractLintTaskNames(result)).isEmpty()
    Truth.assertThat(getKmpTestLintTaskNames()).isEmpty()
  }

  @Test
  fun `test separate nested and top-level baselines warn on shared baseline`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin {
          jvm()
          android {
              lint {
                  baseline = file("android-lint-baseline.xml")
              }
          }
      }
      lint {
          baseline = file("jvm-lint-baseline.xml")
      }
      """
        .trimIndent(),
    )
    val jvmBaselineFile = File(project.getSubproject("kmpFirstLib").projectDir, "jvm-lint-baseline.xml")
    val result = getExecutor().run(":kmpFirstLib:tasks")
    result.assertOutputContains(
      "`kotlin.android.lint.baseline` now forwards to the shared top-level `lint.baseline`. " +
        "Configuring an explicit `lint.baseline` in a Kotlin Multiplatform project with both Android and JVM targets " +
        "causes Android and JVM `:updateLintBaseline` tasks to share the same baseline file (${jvmBaselineFile.path}), which can overwrite each other. " +
        "Remove the explicit `lint.baseline` and set `android.experimental.lint.defaultBaselineConvention=true` " +
        "to use separate target-specific baselines (`lint-baseline-android.xml` and `lint-baseline-jvm.xml`)."
    )
  }

  @Test
  fun `test deprecated nested kotlin android lint is locked in onVariants`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      androidComponents {
          onVariants {
              kotlin {
                  android {
                      lint.abortOnError = false
                  }
              }
          }
      }
      """
        .trimIndent(),
    )
    val failureResult = getExecutor().expectFailure().run(":kmpFirstLib:tasks")
    failureResult.assertErrorContains(
      """
      It is too late to set abortOnError
      It has already been read to configure this project.
      Consider either moving this call to be during evaluation,
      or using the variant API.
      """
        .trimIndent()
    )
  }

  @Test
  fun `test kmp android lint error and updateLintBaseline hints recommend top-level lint block`() {
    Assume.assumeTrue(lintAnalysisPerComponent)
    val updateResult = getExecutor().run(":kmpFirstLib:updateLintBaselineAndroidMain")
    updateResult.assertOutputContains(
      """
      No baseline file is specified, so no baseline file will be created.

      Please specify a baseline file in the build.gradle file like so:

      ```
      lint {
          baseline = file("lint-baseline.xml")
      }
      ```
      """
        .trimIndent()
    )

    TestFileUtils.searchAndReplace(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      "abortOnError = false",
      "abortOnError = true",
    )
    addNewApiIssuesToKmpFirstLib(addAndroidMainIssues = true)

    val failureResult = getExecutor().expectFailure().run(":kmpFirstLib:lintAndroidMain")
    failureResult.assertErrorContains(
      """
      Lint found errors in the project; aborting build.

      Fix the issues identified by lint, or create a baseline to see only new errors.
      To create a baseline, run `gradlew updateLintBaseline` after adding the following to the module's build.gradle file:
      ```
      lint {
          baseline = file("lint-baseline.xml")
      }
      ```
      For more details, see https://developer.android.com/studio/write/lint#snapshot
      """
        .trimIndent()
    )
  }

  private fun removeLintPluginFromKmpFirstLib() {
    val buildFile = project.getSubproject("kmpFirstLib").ktsBuildFile
    replaceRegex(buildFile, Regex("""[ \t]*id\("com\.android\.lint"\)\r?\n?"""), "")
    replaceRegex(
      buildFile,
      Regex("""lint \{\r?\n\s*enable \+= "ByteOrderMark"\r?\n\s*textReport = true\r?\n\s*abortOnError = false\r?\n\}"""),
      "",
    )
  }

  private fun replaceRegex(file: File, pattern: Regex, replacement: String) {
    val content = file.readText()
    val updated = content.replace(pattern, replacement)
    Truth.assertWithMessage("Pattern %s not found in %s", pattern, file).that(updated).isNotEqualTo(content)
    file.writeText(updated)
  }

  private fun addCustomSplashScreenToKmpFirstLib() {
    val splashActivityFile =
      FileUtils.join(
        project.getSubproject("kmpFirstLib").projectDir,
        "src",
        "androidMain",
        "kotlin",
        "com",
        "example",
        "kmpfirstlib",
        "MySplashActivity.kt",
      )
    TestFileUtils.appendToFile(
      splashActivityFile,
      // language=kotlin
      """
      package com.example.kmpfirstlib

      import android.app.Activity

      class MySplashActivity : Activity()
      """
        .trimIndent(),
    )
  }

  private fun addNewApiIssuesToKmpFirstLib(
    addCommonMainIssues: Boolean = false,
    addAndroidMainIssues: Boolean = false,
    addAndroidTestOnJvmIssues: Boolean = false,
  ) {
    if (addCommonMainIssues) {
      TestFileUtils.addMethod(
        FileUtils.join(
          project.getSubproject("kmpFirstLib").projectDir,
          "src",
          "commonMain",
          "kotlin",
          "com",
          "example",
          "kmpfirstlib",
          "KmpCommonFirstLibClass.kt",
        ),
        """
        fun desugaringTestUsingDate() {
            val date = LocalDate.now().month.name
        }
        """
          .trimIndent(),
      )
    }
    if (addAndroidMainIssues) {
      TestFileUtils.addMethod(
        FileUtils.join(
          project.getSubproject("kmpFirstLib").projectDir,
          "src",
          "androidMain",
          "kotlin",
          "com",
          "example",
          "kmpfirstlib",
          "KmpAndroidFirstLibClass.kt",
        ),
        """
        fun desugaringTestUsingDate() {
            val date = LocalDate.now().month.name
        }
        """
          .trimIndent(),
      )
    }
    if (addAndroidTestOnJvmIssues) {

      TestFileUtils.addMethod(
        FileUtils.join(
          project.getSubproject("kmpFirstLib").projectDir,
          "src",
          "androidHostTest",
          "kotlin",
          "com",
          "example",
          "kmpfirstlib",
          "KmpAndroidFirstLibClassTest.kt",
        ),
        """
        @Test
        fun desugaringTestUsingDate() {
            val date = LocalDate.now().month.name
        }
        """
          .trimIndent(),
      )
    }
  }

  private fun extractLintTaskNames(result: GradleBuildResult): Set<String> {
    val taskLinePattern = Regex("^([a-zA-Z][a-zA-Z0-9]*)(?: - .*)?$")
    return buildSet {
      result.processOutput { line ->
        taskLinePattern.matchEntire(line.trim())?.groupValues?.get(1)?.takeIf { it.startsWith("lint") || it.contains("Lint") }?.let(::add)
      }
    }
  }

  private fun extractDryRunTasks(result: GradleBuildResult): List<String> = buildList {
    result.processOutput { line ->
      val trimmed = line.trim()
      if (trimmed.startsWith(":") && trimmed.endsWith(" SKIPPED")) {
        add(trimmed.removeSuffix(" SKIPPED"))
      }
    }
  }

  private fun reportPrefix(): String = if (aggregateReports) "local-lint-results" else "lint-results"

  private fun getExecutor(): GradleTaskExecutor {
    // Set LINT_RESERVED_MEMORY_PER_TASK to "256M" to reduce time required to run the tests
    return project
      .executor()
      .with(LINT_ANALYSIS_PER_COMPONENT, lintAnalysisPerComponent)
      .with(BooleanOption.LINT_REPORT_AGGREGATION, aggregateReports)
      .with(LINT_RESERVED_MEMORY_PER_TASK, "256M")
  }
}
