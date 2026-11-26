/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.tools.render.common

import com.android.tools.render.compose.ComposeScreenshot
import com.android.tools.render.drawable.DrawableScreenshot
import com.android.tools.render.layout.LayoutScreenshot
import com.android.tools.render.wear.WearTileScreenshot
import java.io.StringWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonSerializationTest {
  @Test
  fun testJsonToPreviewRendering() {
    // language=json
    val jsonString =
      """
      {
        "fontsPath": "/path/to/fonts",
        "layoutlibPath": "/path/to/layout/lib",
        "outputFolder": "/path/to/output/folder",
        "metaDataFolder": "/path/to/meta-data/folder",
        "classPath": [
          "/path/to/lib1.jar",
          "/path/to/lib2.jar",
          "/path/to/classes"
        ],
        "projectClassPath": [
          "/path/to/lib1.jar",
          "/path/to/lib2.jar",
          "/path/to/classes"
        ],
        "namespace": "com.my.package",
        "resourceApkPath": "/path/to/resource.apk",
        "screenshots": [
          {
            "methodFQN": "com.my.package.ClKt.Method1",
            "methodParams": [],
            "previewParams": {},
            "previewId": "/path/to/image/pattern/name"
          }
        ],
        "resultsFilePath": "/path/to/my_results.json"
      }
      """
        .trimIndent()

    val previewRendering = readPreviewRenderingJson(jsonString.reader())

    val expectedPreviewRendering =
      PreviewRendering(
        "/path/to/fonts",
        "/path/to/layout/lib",
        "/path/to/output/folder",
        "/path/to/meta-data/folder",
        listOf("/path/to/lib1.jar", "/path/to/lib2.jar", "/path/to/classes"),
        listOf("/path/to/lib1.jar", "/path/to/lib2.jar", "/path/to/classes"),
        "com.my.package",
        "/path/to/resource.apk",
        listOf(ComposeScreenshot("com.my.package.ClKt.Method1", emptyList(), emptyMap(), "/path/to/image/pattern/name")),
        "/path/to/my_results.json",
      )

    assertEquals(expectedPreviewRendering, previewRendering)
  }

  @Test
  fun testJsonToScreenshots() {
    // language=json
    val jsonString =
      """
      {
        "screenshots": [
          {
            "methodFQN": "com.my.package.ClKt.Method1",
            "methodParams": [
              {
                "provider": "com.my.package2.SomeParameterProvider"
              }
            ],
            "previewParams": {
              "name": "Dark theme",
              "uiMode": "32"
            },
            "previewId": "/path/to/image/pattern/name",
            "previewType": "COMPOSE"
          },
          {
            "methodFQN": "com.my.package.Cl2Kt.Method3",
            "methodParams": [],
            "previewParams": {
              "name": "Light theme"
            },
            "previewId": "/path/to/image/pattern/name",
            "previewType": "COMPOSE"
          },
          {
            "methodFQN": "com.my.package.Cl3Kt.Method5",
            "methodParams": [
              {
                "provider": "com.my.package2.SomeOtherParameterProvider"
              }
            ],
            "previewParams": {},
            "previewId": "/path/to/image/pattern/name",
            "previewType": "COMPOSE"
          },
          {
            "methodFQN": "com.my.package.Cl3Kt.TilePreviewMethod",
            "previewParams": {
              "name": "tile preview"
            },
            "previewId": "/path/to/image/pattern/name",
            "previewType": "WEAR_TILE"
          }
        ]
      }
      """
        .trimIndent()

    val screenshots = readPreviewScreenshotsJson(jsonString.reader())

    assertEquals(
      listOf(
        ComposeScreenshot(
          "com.my.package.ClKt.Method1",
          listOf(mapOf("provider" to "com.my.package2.SomeParameterProvider")),
          mapOf("name" to "Dark theme", "uiMode" to "32"),
          "/path/to/image/pattern/name",
        ),
        ComposeScreenshot("com.my.package.Cl2Kt.Method3", emptyList(), mapOf("name" to "Light theme"), "/path/to/image/pattern/name"),
        ComposeScreenshot(
          "com.my.package.Cl3Kt.Method5",
          listOf(mapOf("provider" to "com.my.package2.SomeOtherParameterProvider")),
          emptyMap(),
          "/path/to/image/pattern/name",
        ),
        WearTileScreenshot("com.my.package.Cl3Kt.TilePreviewMethod", mapOf("name" to "tile preview"), "/path/to/image/pattern/name"),
      ),
      screenshots,
    )
  }

  @Test
  fun testScreenshotJsonWithoutPreviewTypeDefaultsToComposeScreenshot() {
    // language=json
    val jsonString =
      """
      {
        "screenshots": [
          {
            "methodFQN": "com.my.package.ClKt.Method1",
            "methodParams": [
              {
                "provider": "com.my.package2.SomeParameterProvider"
              }
            ],
            "previewParams": {
              "name": "Dark theme",
              "uiMode": "32"
            },
            "previewId": "/path/to/image/pattern/name"
          }
        ]
      }
      """
        .trimIndent()

    val screenshots = readPreviewScreenshotsJson(jsonString.reader())

    assertEquals(
      listOf(
        ComposeScreenshot(
          "com.my.package.ClKt.Method1",
          listOf(mapOf("provider" to "com.my.package2.SomeParameterProvider")),
          mapOf("name" to "Dark theme", "uiMode" to "32"),
          "/path/to/image/pattern/name",
        )
      ),
      screenshots,
    )
  }

  @Test
  fun testPreviewRenderingToJsonAndBack() {
    val screenshot = ComposeScreenshot("com.my.package.ClKt.Method1", emptyList(), emptyMap(), "/path/to/image/pattern/name")
    val previewRendering =
      PreviewRendering(
        "/path/to/fonts",
        "/path/to/layout/lib",
        "/path/to/output/folder",
        "/path/to/meta-data/folder",
        listOf("/path/to/lib1.jar", "/path/to/lib2.jar", "/path/to/classes"),
        listOf("/path/to/lib1.jar", "/path/to/lib2.jar", "/path/to/classes"),
        "com.my.package",
        "/path/to/resource.apk",
        listOf(screenshot),
        "/path/to/my_results.json",
      )

    val stringWriter = StringWriter()

    writePreviewRenderingToJson(stringWriter, previewRendering)

    val restoredPreviewRendering = readPreviewRenderingJson(stringWriter.toString().reader())

    assertEquals(previewRendering, restoredPreviewRendering)

    val previewRenderingWithRClasses =
      previewRendering.copy(
        resourceDirs = listOf("/path/to/res1", "/path/to/res2"),
        rClassJars = listOf("/path/to/R.jar"),
      )
    val stringWriterWithRClasses = StringWriter()
    writePreviewRenderingToJson(stringWriterWithRClasses, previewRenderingWithRClasses)
    val restoredWithRClasses = readPreviewRenderingJson(stringWriterWithRClasses.toString().reader())
    assertEquals(previewRenderingWithRClasses, restoredWithRClasses)
  }

  @Test
  fun testScreenshotsToJsonAndBack() {
    val screenshots =
      listOf(
        ComposeScreenshot(
          "com.my.package.ClKt.Method1",
          listOf(mapOf("provider" to "com.my.package2.SomeParameterProvider")),
          mapOf("name" to "Dark theme", "uiMode" to "32"),
          "/path/to/image/pattern/name",
        ),
        ComposeScreenshot("com.my.package.Cl2Kt.Method3", emptyList(), mapOf("name" to "Light theme"), "/path/to/image/pattern/name"),
        ComposeScreenshot(
          "com.my.package.Cl3Kt.Method5",
          listOf(mapOf("provider" to "com.my.package2.SomeOtherParameterProvider")),
          emptyMap(),
          "/path/to/image/pattern/name",
        ),
        WearTileScreenshot("com.my.package.Cl3Kt.TilePreviewMethod", mapOf("name" to "tile preview"), "/path/to/image/pattern/name"),
        DrawableScreenshot("R.drawable.ic_logo", mapOf("backgroundColor" to "#000000"), "ic_logo"),
        LayoutScreenshot("R.layout.activity_main", mapOf("theme" to "Theme.MyApp"), "activity_main"),
      )

    val stringWriter = StringWriter()
    writePreviewScreenshotsToJson(stringWriter, screenshots)

    val restoredScreenshots = readPreviewScreenshotsJson(stringWriter.toString().reader())

    assertEquals(screenshots, restoredScreenshots)
  }

  @Test
  fun testJsonToPreviewRenderingResult_GlobalError() {
    // language=json
    val jsonString =
      """
      {
        "globalError": "Error message\nStack trace line 1\nStackTrace line 2"
      }
      """
        .trimIndent()

    val previewRenderingResult = readPreviewRenderingResultJson(jsonString.reader())

    val expectedPreviewRenderingResult =
      PreviewRenderingResult(
        """
        Error message
        Stack trace line 1
        StackTrace line 2
        """
          .trimIndent(),
        emptyList(),
      )

    assertEquals(expectedPreviewRenderingResult, previewRenderingResult)
  }

  @Test
  fun testJsonToPreviewRenderingResult_ScreenshotResults() {
    // language=json
    val jsonString =
      """
      {
        "screenshotResults": [
          {
            "previewId": "previewId1",
            "methodFQN": "methodFQN1",
            "imagePath": "pkg/class/image1.png",
            "displayName": "customDisplayName"
          },
          {
            "previewId": "previewId2",
            "methodFQN": "methodFQN2",
            "imagePath": "pkg/class/image2.png",
            "error": {
                "status": "ERROR_RENDER_TASK",
                "message": "Error message",
                "stackTrace": "Error message\nStack trace line 1\nStackTrace line 2",
                "problems": [],
                "brokenClasses": [],
                "missingClasses": []
            }
          },
          {
            "previewId": "previewId3",
            "methodFQN": "methodFQN3",
            "error": {
                "status": "SUCCESS",
                "message": "",
                "stackTrace": "",
                "problems": [
                  {
                    "html": "<html>Some error description</html>"
                  },
                  {
                    "html": "<html>Some other error description</html>",
                    "stackTrace": "Other error message\nStack trace line 1\nStackTrace line 2"
                  }
                ],
                "brokenClasses": [
                  {
                    "className": "com.baz.Qwe",
                    "stackTrace": "Error message\nStack trace line 1\nStackTrace line 2"
                  }
                ],
                "missingClasses": ["com.foo.Bar"]
            },
            "imagePath": "pkg/class/image3.png"
          }
        ]
      }
      """
        .trimIndent()

    val previewRenderingResult = readPreviewRenderingResultJson(jsonString.reader())

    val expectedPreviewRenderingResult =
      PreviewRenderingResult(
        null,
        listOf(
          PreviewScreenshotResult("previewId1", "methodFQN1", "pkg/class/image1.png", null, "customDisplayName"),
          PreviewScreenshotResult(
            "previewId2",
            "methodFQN2",
            "pkg/class/image2.png",
            ScreenshotError(
              "ERROR_RENDER_TASK",
              "Error message",
              """
              Error message
              Stack trace line 1
              StackTrace line 2
              """
                .trimIndent(),
              emptyList(),
              emptyList(),
              emptyList(),
            ),
          ),
          PreviewScreenshotResult(
            "previewId3",
            "methodFQN3",
            "pkg/class/image3.png",
            ScreenshotError(
              "SUCCESS",
              "",
              "",
              listOf(
                RenderProblem("<html>Some error description</html>", null),
                RenderProblem(
                  "<html>Some other error description</html>",
                  """
                  Other error message
                  Stack trace line 1
                  StackTrace line 2
                  """
                    .trimIndent(),
                ),
              ),
              listOf(
                BrokenClass(
                  "com.baz.Qwe",
                  """
                  Error message
                  Stack trace line 1
                  StackTrace line 2
                  """
                    .trimIndent(),
                )
              ),
              listOf("com.foo.Bar"),
            ),
          ),
        ),
      )

    assertEquals(expectedPreviewRenderingResult, previewRenderingResult)
  }

  @Test
  fun testPreviewRenderingResultToJsonAndBack_GlobalError() {
    val previewRenderingResult =
      PreviewRenderingResult(
        """
        Error message
        Stack trace line 1
        StackTrace line 2
        """
          .trimIndent(),
        emptyList(),
      )

    val stringWriter = StringWriter()
    writePreviewRenderingResult(stringWriter, previewRenderingResult)

    val restoredPreviewRenderingResult = readPreviewRenderingResultJson(stringWriter.toString().reader())

    assertEquals(previewRenderingResult, restoredPreviewRenderingResult)
  }

  @Test
  fun testPreviewRenderingResultToJsonAndBack_ScreenshotResults() {
    val previewRenderingResult =
      PreviewRenderingResult(
        null,
        listOf(
          PreviewScreenshotResult("previewId1", "methodFQN1", "pkg/class/image.png", null, "customDisplayName"),
          PreviewScreenshotResult(
            "previewId2",
            "methodFQN2",
            "pkg/class/image2.png",
            ScreenshotError(
              "ERROR_RENDER_TASK",
              "Error message",
              """
              Error message
              Stack trace line 1
              StackTrace line 2
              """
                .trimIndent(),
              emptyList(),
              emptyList(),
              emptyList(),
            ),
          ),
          PreviewScreenshotResult(
            "previewId3",
            "methodFQN3",
            "pkg/class/image3.png",
            ScreenshotError(
              "SUCCESS",
              "",
              "",
              listOf(
                RenderProblem("<html>Some error description</html>", null),
                RenderProblem(
                  "<html>Some other error description</html>",
                  """
                  Other error message
                  Stack trace line 1
                  StackTrace line 2
                  """
                    .trimIndent(),
                ),
              ),
              listOf(
                BrokenClass(
                  "com.baz.Qwe",
                  """
                  Error message
                  Stack trace line 1
                  StackTrace line 2
                  """
                    .trimIndent(),
                )
              ),
              listOf("com.foo.Bar"),
            ),
          ),
        ),
      )

    val stringWriter = StringWriter()
    writePreviewRenderingResult(stringWriter, previewRenderingResult)

    val restoredPreviewRenderingResult = readPreviewRenderingResultJson(stringWriter.toString().reader())

    assertEquals(previewRenderingResult, restoredPreviewRenderingResult)
  }

  @Test
  fun testPreviewRenderingResultWithComponentTreePathToJsonAndBack() {
    val previewRenderingResult =
      PreviewRenderingResult(
        null,
        listOf(
          PreviewScreenshotResult(
            previewId = "previewId1",
            methodFQN = "methodFQN1",
            imagePath = "pkg/class/image.png",
            error = null,
            displayName = "customDisplayName",
            componentTreePath = "pkg/class/image.json",
          ),
          PreviewScreenshotResult(
            previewId = "previewId2",
            methodFQN = "methodFQN2",
            imagePath = "",
            error = null,
            displayName = null,
            componentTreePath = "pkg/class/image2.json",
          ),
        ),
      )

    val stringWriter = StringWriter()
    writePreviewRenderingResult(stringWriter, previewRenderingResult)

    val restoredPreviewRenderingResult = readPreviewRenderingResultJson(stringWriter.toString().reader())

    assertEquals(previewRenderingResult, restoredPreviewRenderingResult)
  }

  @Test
  fun testPreviewRenderingResultWithWarningsToJsonAndBack() {
    val withWarnings =
      PreviewScreenshotResult(
        previewId = "previewId1",
        methodFQN = "methodFQN1",
        imagePath = "pkg/class/image1.png",
        error = null,
        warnings = listOf(RenderProblem("<b>Unsupported</b> spec", null), RenderProblem("Layout warning", "Warn trace")),
      )
    val withoutWarnings =
      PreviewScreenshotResult(
        previewId = "previewId2",
        methodFQN = "methodFQN2",
        imagePath = "pkg/class/image2.png",
        error = null,
      )
    val previewRenderingResult = PreviewRenderingResult(null, listOf(withWarnings, withoutWarnings))

    val stringWriter = StringWriter()
    writePreviewRenderingResult(stringWriter, previewRenderingResult)
    val jsonText = stringWriter.toString()

    // Empty warnings list is omitted from JSON, while non-empty warnings are preserved.
    assertTrue(jsonText.contains("\"warnings\""))
    val withoutWarningsBlock = jsonText.substringAfter("\"previewId2\"")
    assertFalse(withoutWarningsBlock.contains("\"warnings\""))

    val restoredPreviewRenderingResult = readPreviewRenderingResultJson(jsonText.reader())
    assertEquals(previewRenderingResult, restoredPreviewRenderingResult)
  }

  @Test
  fun testPreviewRenderingResultWithRenderMetricsToJsonAndBack() {
    val withMetrics =
      PreviewScreenshotResult(
        previewId = "previewId1",
        methodFQN = "methodFQN1",
        imagePath = "pkg/class/image1.png",
        error = null,
        renderMetrics =
          PreviewRenderMetrics(
            expandAxis = "vertical",
            hasCustomMaxSize = true,
            scrollTo = "end",
            hitExpandSizeCap = true,
            hitMaxImageSizeLimit = true,
            unsupportedUiToolingFallback = true,
          ),
      )
    val withNullableMetricFields =
      PreviewScreenshotResult(
        previewId = "previewId2",
        methodFQN = "methodFQN2",
        imagePath = "pkg/class/image2.png",
        error = null,
        renderMetrics = PreviewRenderMetrics(hitMaxImageSizeLimit = false),
      )
    val withoutMetrics =
      PreviewScreenshotResult(
        previewId = "previewId3",
        methodFQN = "methodFQN3",
        imagePath = "pkg/class/image3.png",
        error = null,
        renderMetrics = null,
      )
    val previewRenderingResult = PreviewRenderingResult(null, listOf(withMetrics, withNullableMetricFields, withoutMetrics))

    val stringWriter = StringWriter()
    writePreviewRenderingResult(stringWriter, previewRenderingResult)
    val jsonText = stringWriter.toString()

    assertTrue(jsonText.contains("\"renderMetrics\""))
    val withoutMetricsBlock = jsonText.substringAfter("\"previewId3\"")
    assertFalse(withoutMetricsBlock.contains("\"renderMetrics\""))

    val restoredPreviewRenderingResult = readPreviewRenderingResultJson(jsonText.reader())
    assertEquals(previewRenderingResult, restoredPreviewRenderingResult)
  }
}
