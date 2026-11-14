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
import com.android.build.gradle.integration.common.fixture.project.builder.GradleBuildDefinition
import com.android.build.gradle.internal.TaskManager
import com.android.build.gradle.options.BooleanOption
import com.android.testutils.TestUtils
import com.android.testutils.truth.PathSubject.assertThat
import com.google.common.truth.Truth.assertThat
import javax.imageio.ImageIO
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import org.junit.Rule
import org.junit.Test

/** Edge case tests for screenshot test suites declared through `testOptions.screenshotTests`. */
class ScreenshotEdgeCaseTestSuiteTest {

  @get:Rule
  val rule =
    GradleRule.configure().withProfileOutput().from {
      androidApplication { setupScreenshotTestSuiteProject() }
      androidLibrary { setupScreenshotTestSuiteProject() }
      repeat(2) { androidLibrary(":lib2_$it") { setupScreenshotTestSuiteProject(addEmptyJarToClassPath = false) } }
      gradleProperties {
        add(BooleanOption.ENABLE_SCREENSHOT_TEST, true)
        add(BooleanOption.TEST_SUITE_SUPPORT, true)
      }
    }

  @Test
  fun runPreviewScreenshotTestWithNoSourceFiles() {
    val build = rule.build {
      androidApplication {
        files {
          remove("src/screenshotTest/java/com/ExampleTest.kt")
          remove("src/screenshotTest/java/com/TopLevelPreviewTest.kt")
          remove("src/screenshotTest/java/com/AnotherPreviewParameterProvider.kt")
        }
      }
    }
    val appProject = build.androidApplication()

    val result = build.validateScreenshotTestWithTestSuite()
    result.assertTask(getTestSuiteValidateTaskName()).wasSkipped()

    val indexHtmlReport = getTestSuiteHtmlReportIndexFile(appProject)
    assertThat(indexHtmlReport).doesNotExist()
  }

  @Test
  fun runPreviewScreenshotTestWithSourceFilesAndNoPreviewsToTest() {
    val build = rule.build {
      androidApplication {
        files {
          update("src/screenshotTest/java/com/ExampleTest.kt").transform {
            """
            /*
            $it
            */
            """
              .trimIndent()
          }
          update("src/screenshotTest/java/com/TopLevelPreviewTest.kt").transform {
            """
            /*
            $it
            */
            """
              .trimIndent()
          }
        }
      }
    }
    val appProject = build.androidApplication()

    build.validateScreenshotTestWithTestSuite(expectFailure = true)

    val indexHtmlReport = getTestSuiteHtmlReportIndexFile(appProject)
    assertThat(indexHtmlReport).exists()
  }

  @Test
  fun runPreviewScreenshotTestWithNoPreviewAnnotation() {
    val build = rule.build {
      androidApplication {
        files {
          add(
            "src/screenshotTest/java/com/PreviewTestWithoutPreview.kt",
            """
            package pkg.name

            import com.android.tools.screenshot.PreviewTest

            @PreviewTest
            fun previewTestWithoutPreview() {}
            """
              .trimIndent(),
          )
        }
      }
    }
    val appProject = build.androidApplication()

    build.validateScreenshotTestWithTestSuite(expectFailure = true)

    val indexHtmlReport = getTestSuiteHtmlReportIndexFile(appProject)
    assertThat(indexHtmlReport).exists()

    val xmlReport = getTestSuiteXmlReportFile(appProject, testClassFqcn = "pkg.name.PreviewTestWithoutPreviewKt")
    assertThat(xmlReport).exists()
    assertThat(xmlReport.readText()).contains("@Preview annotation is required for @PreviewTest")
  }

  @Test
  fun runPreviewScreenshotTestWithUnknownDevice() {
    val build = rule.build {
      androidApplication {
        files {
          add(
            "src/screenshotTest/java/com/UnknownDeviceTest.kt",
            """
            package pkg.name

            import androidx.compose.runtime.Composable
            import androidx.compose.ui.tooling.preview.Preview
            import com.android.tools.screenshot.PreviewTest

            @PreviewTest
            @Preview(device = "id:tv_1080")
            @Composable
            fun unknownDeviceTest() {}
            """
              .trimIndent(),
          )
        }
      }
    }
    val appProject = build.androidApplication()

    // Without the device check, the preview would silently be rendered on the default phone.
    val updateResult = build.updateReferenceImageWithTestSuite(expectFailure = true)
    updateResult.assertErrorContains("references an unknown device id, got: 'id:tv_1080' (did you mean 'id:tv_1080p'?)")
    assertThat(getTestSuiteReferenceDir(appProject, "pkg.name.UnknownDeviceTestKt")).doesNotExist()

    build.validateScreenshotTestWithTestSuite(expectFailure = true)
    val xmlReport = getTestSuiteXmlReportFile(appProject, testClassFqcn = "pkg.name.UnknownDeviceTestKt")
    assertThat(xmlReport).exists()
    assertThat(xmlReport.readText()).contains("references an unknown device id")
  }

  @Test
  fun runPreviewScreenshotTestWithSamePreviewNameContainingDotsOnTwoMethods() {
    val build = rule.build {
      androidApplication {
        files {
          add(
            "src/screenshotTest/java/com/DottedPreviewNameTest.kt",
            """
            package pkg.name

            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.size
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.tooling.preview.Preview
            import androidx.compose.ui.unit.dp
            import com.android.tools.screenshot.PreviewTest

            @PreviewTest
            @Preview(name = "Devices.PHONE", widthDp = 40, heightDp = 40)
            @Composable
            fun redBox() {
                Box(Modifier.size(40.dp).background(Color.Red))
            }

            @PreviewTest
            @Preview(name = "Devices.PHONE", widthDp = 40, heightDp = 40)
            @Composable
            fun blueBox() {
                Box(Modifier.size(40.dp).background(Color.Blue))
            }
            """
              .trimIndent(),
          )
        }
      }
    }
    val appProject = build.androidApplication()

    build.updateReferenceImageWithTestSuite()

    // Both previews have the same annotation, so they only differ by method name, which must not be cut off at the '.' of the name.
    val referenceDir = getTestSuiteReferenceDir(appProject, "pkg.name.DottedPreviewNameTestKt")
    val referenceNames = referenceDir.listDirectoryEntries("*.png").map { it.name }.sorted()
    assertThat(referenceNames).hasSize(2)
    assertThat(referenceNames[0]).startsWith("blueBox_Devices.PHONE_")
    assertThat(referenceNames[1]).startsWith("redBox_Devices.PHONE_")
    build.validateScreenshotTestWithTestSuite()
  }

  @Test
  fun runPreviewScreenshotTestWithoutDeviceUsesTheDefaultPreviewDevice() {
    val build = rule.build {
      androidApplication {
        files {
          add(
            "src/screenshotTest/java/com/DefaultDeviceTest.kt",
            """
            package pkg.name

            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.fillMaxSize
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.tooling.preview.Preview
            import com.android.tools.screenshot.PreviewTest

            @PreviewTest
            @Preview
            @Composable
            fun fullScreen() {
                Box(Modifier.fillMaxSize().background(Color.Red))
            }
            """
              .trimIndent(),
          )
        }
      }
    }
    val appProject = build.androidApplication()

    build.updateReferenceImageWithTestSuite()

    // Like the Android Studio preview, a preview without a device is rendered on pixel_5 (1080x2340 px), not on medium_phone (1080x2400).
    val reference = getTestSuiteReferenceDir(appProject, "pkg.name.DefaultDeviceTestKt").listDirectoryEntries("*.png").single()
    val image = ImageIO.read(reference.toFile())
    assertThat(image.width).isEqualTo(1080)
    assertThat(image.height).isEqualTo(2340)
  }

  @Test
  fun runPreviewScreenshotTestWithoutShowBackgroundKeepsUndrawnAreasTransparent() {
    val build = rule.build {
      androidApplication {
        files {
          add(
            "src/screenshotTest/java/com/BackgroundTest.kt",
            """
            package pkg.name

            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.size
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Alignment
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.tooling.preview.Preview
            import androidx.compose.ui.unit.dp
            import com.android.tools.screenshot.PreviewTest

            @Composable
            private fun SmallRedBox() {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(20.dp).background(Color.Red))
                }
            }

            @PreviewTest
            @Preview
            @Composable
            fun withoutBackground() = SmallRedBox()

            @PreviewTest
            @Preview(showBackground = true)
            @Composable
            fun withBackground() = SmallRedBox()
            """
              .trimIndent(),
          )
        }
      }
    }
    val appProject = build.androidApplication()

    build.updateReferenceImageWithTestSuite()

    // Like the Android Studio preview, only showBackground paints a background behind the content.
    val referenceDir = getTestSuiteReferenceDir(appProject, "pkg.name.BackgroundTestKt")
    fun cornerAndCenterAlpha(methodName: String): Pair<Int, Int> {
      val image = ImageIO.read(referenceDir.listDirectoryEntries("${methodName}_*.png").single().toFile())
      return (image.getRGB(0, 0) ushr 24) to (image.getRGB(image.width / 2, image.height / 2) ushr 24)
    }
    assertThat(cornerAndCenterAlpha("withoutBackground")).isEqualTo(0 to 255)
    assertThat(cornerAndCenterAlpha("withBackground")).isEqualTo(255 to 255)
  }

  @Test
  fun runPreviewScreenshotTestsWithMissingUiToolingDep() {
    val uiToolingDep = "androidx.compose.ui:ui-tooling:${TaskManager.COMPOSE_UI_VERSION}"
    val build = rule.build {
      androidApplication {
        dependencies { remove("implementation", uiToolingDep) }
        android {
          testOptions.screenshotTests.named("screenshotTest") {
            it.dependencies { implementation.add(uiToolingDep) }
          }
        }
      }
    }

    build.updateReferenceImageWithTestSuite()

    build.androidApplication().reconfigure {
      resetAndroidDsl()
      android {
        namespace = "pkg.name.app"
        compileSdk { version = release(GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION) }
        defaultConfig.apply {
          minSdk = 24
          testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
        buildFeatures.apply { compose = true }
        composeOptions.kotlinCompilerExtensionVersion = TestUtils.COMPOSE_COMPILER_FOR_TESTS
        testOptions.screenshotTests.create("screenshotTest") {
          it.engineVersion = "+"
          it.targetVariants.addAll(listOf("debug", "release"))
          it.dependencies {
            implementation.add("com.android.tools.screenshot:screenshot-validation-api:+")
          }
        }
      }
    }

    // Unlike the screenshot test plugin, test suites don't check for ui-tooling before rendering, so rendering fails instead.
    val result = build.validateScreenshotTestWithTestSuite(expectFailure = true)
    result.assertErrorContains("Screenshot rendering failed:")
    result.assertErrorContains("Missing Classes: androidx.compose.ui.tooling.ComposeViewAdapter")
  }

  @Test
  fun runScreenshotTestWithNoSource() {
    val build = rule.build { androidApplication(":appWithNoSource") { setupScreenshotTestSuiteProjectNoScreenshotTestSource() } }
    build.updateReferenceImageWithTestSuite(projectName = "appWithNoSource")
    build.validateScreenshotTestWithTestSuite(projectName = "appWithNoSource")
  }

  @Test
  fun runScreenshotTestWithEmptyPreview() {
    val build = rule.build {
      gradleProperties {
        add("org.gradle.java.installations.auto-detect", "false")
        add(
          "org.gradle.java.installations.paths",
          listOf(
              TestUtils.getJava17Jdk().toString().replace("\\", "/"),
              TestUtils.getJava25Jdk().toString().replace("\\", "/"),
            )
            .joinToString(","),
        )
      }
      androidApplication {
        files.update("src/screenshotTest/java/com/TopLevelPreviewTest.kt").searchAndReplace("SimpleComposable()", "")
        kotlin { jvmToolchain(25) }
      }
    }
    build.updateReferenceImageWithTestSuite()
    build.validateScreenshotTestWithTestSuite()
  }

  @Test
  fun runScreenshotTestWithRenderingException() {
    val build = rule.build {
      androidApplication {
        files {
          add(
            "src/screenshotTest/java/com/FailingRenderTest.kt",
            """
            package pkg.name

            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.size
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.draw.drawBehind
            import androidx.compose.ui.unit.dp
            import androidx.compose.ui.tooling.preview.Preview
            import androidx.compose.runtime.Composable
            import com.android.tools.screenshot.PreviewTest

            class FailingRenderTest {
                @PreviewTest
                @Preview(name = "failingRender")
                @Composable
                fun failingRenderTest() {
                    Box(
                        modifier = Modifier
                            .size(100.dp)
                            .drawBehind {
                                throw RuntimeException("Simulated draw-time RenderProblem")
                            }
                    )
                }
            }
            """
              .trimIndent(),
          )
        }
      }
    }
    val appProject = build.androidApplication()
    val result = build.updateReferenceImageWithTestSuite(expectFailure = true)

    result.assertErrorContains("Screenshot rendering failed:")
    result.assertErrorContains("Render Problems:")

    val failingTestReferenceScreenshotDir = getTestSuiteReferenceDir(appProject, "pkg.name.FailingRenderTest")
    assertThat(failingTestReferenceScreenshotDir).doesNotExist()
  }

  @Test
  fun runScreenshotTestRegisteredWithLazyApi() {
    val build = rule.build {
      androidLibrary(":libRegistered") { setupScreenshotTestSuiteProject(useRegister = true) }
    }

    val tasksResult = build.executor.run(":libRegistered:tasks", "--all")
    tasksResult.assertOutputContains(getTestSuiteValidateTaskName(variantName = "debug", projectName = ""))
    tasksResult.assertOutputContains(getTestSuiteUpdateTaskName(variantName = "debug", projectName = ""))
    tasksResult.assertOutputContains(getTestSuiteValidateTaskName(variantName = "release", projectName = ""))
    tasksResult.assertOutputContains(getTestSuiteUpdateTaskName(variantName = "release", projectName = ""))

    build.updateReferenceImageWithTestSuite(projectName = "libRegistered")
    build.validateScreenshotTestWithTestSuite(projectName = "libRegistered")
  }
}
