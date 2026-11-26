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

package com.android.tools.render.common

import com.android.tools.render.compose.ComposeScreenshot
import com.android.tools.render.drawable.DrawableScreenshot
import com.android.tools.render.layout.LayoutScreenshot
import com.android.tools.render.wear.WearTileScreenshot
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.Reader
import java.io.Writer

private const val FONTS_PATH = "fontsPath"
private const val LAYOUTLIB_PATH = "layoutlibPath"
private const val OUTPUT_FOLDER = "outputFolder"
private const val META_DATA_FOLDER = "metaDataFolder"
private const val CLASS_PATH = "classPath"
private const val PROJECT_CLASS_PATH = "projectClassPath"
private const val NAMESPACE = "namespace"
private const val RESOURCE_APK_PATH = "resourceApkPath"
private const val SCREENSHOTS = "screenshots"
private const val METHOD_FQN = "methodFQN"
private const val METHOD_PARAMS = "methodParams"
private const val PREVIEW_PARAMS = "previewParams"
private const val RESULTS_FILE_PATH = "resultsFilePath"
private const val RESOURCE_DIRS = "resourceDirs"
private const val R_CLASS_JARS = "rClassJars"
private const val PREVIEW_TYPE = "previewType"

private const val PREVIEW_ID = "previewId"
private const val GLOBAL_ERROR = "globalError"
private const val SCREENSHOT_RESULTS = "screenshotResults"
private const val IMAGE_PATH = "imagePath"
private const val DISPLAY_NAME = "displayName"
private const val COMPONENT_TREE_PATH = "componentTreePath"
private const val SCREENSHOT_ERROR = "error"
private const val WARNINGS = "warnings"
private const val RENDER_METRICS = "renderMetrics"
private const val EXPAND_AXIS = "expandAxis"
private const val HAS_CUSTOM_MAX_SIZE = "hasCustomMaxSize"
private const val SCROLL_TO = "scrollTo"
private const val HIT_EXPAND_SIZE_CAP = "hitExpandSizeCap"
private const val HIT_MAX_IMAGE_SIZE_LIMIT = "hitMaxImageSizeLimit"
private const val UNSUPPORTED_UI_TOOLING_FALLBACK = "unsupportedUiToolingFallback"
private const val STATUS = "status"
private const val MESSAGE = "message"
private const val STACKTRACE = "stackTrace"
private const val PROBLEMS = "problems"
private const val HTML = "html"
private const val CLASS_NAME = "className"
private const val BROKEN_CLASSES = "brokenClasses"
private const val MISSING_CLASSES = "missingClasses"

private enum class PreviewType {
  COMPOSE,
  WEAR_TILE,
  DRAWABLE,
  LAYOUT,
}

/** Reads JSON text from [jsonReader] containing serialized [PreviewRendering]. */
fun readPreviewRenderingJson(jsonReader: Reader): PreviewRendering {
  var fontsPath: String? = null
  var layoutlibPath: String? = null
  var outputFolder: String? = null
  var metaDataFolder: String? = null
  val classPath = mutableListOf<String>()
  val projectClassPath = mutableListOf<String>()
  val resourceDirs = mutableListOf<String>()
  val rClassJars = mutableListOf<String>()
  var namespace: String? = null
  var resourceApkPath: String? = null
  var screenshots: List<PreviewScreenshot>? = null
  var resultsFilePath: String? = null
  JsonReader(jsonReader).use { reader ->
    reader.beginObject()
    while (reader.hasNext()) {
      when (val fieldName = reader.nextName()) {
        FONTS_PATH -> {
          fontsPath = reader.nextString()
        }
        LAYOUTLIB_PATH -> {
          layoutlibPath = reader.nextString()
        }
        OUTPUT_FOLDER -> {
          outputFolder = reader.nextString()
        }
        META_DATA_FOLDER -> {
          metaDataFolder = reader.nextString()
        }
        CLASS_PATH -> {
          reader.beginArray()
          while (reader.hasNext()) {
            classPath.add(reader.nextString())
          }
          reader.endArray()
        }
        PROJECT_CLASS_PATH -> {
          reader.beginArray()
          while (reader.hasNext()) {
            projectClassPath.add(reader.nextString())
          }
          reader.endArray()
        }
        RESOURCE_DIRS -> {
          reader.beginArray()
          while (reader.hasNext()) {
            resourceDirs.add(reader.nextString())
          }
          reader.endArray()
        }
        R_CLASS_JARS -> {
          reader.beginArray()
          while (reader.hasNext()) {
            rClassJars.add(reader.nextString())
          }
          reader.endArray()
        }
        NAMESPACE -> {
          namespace = reader.nextString()
        }
        RESOURCE_APK_PATH -> {
          resourceApkPath = reader.nextString()
        }
        SCREENSHOTS -> {
          screenshots = readPreviewScreenshots(reader)
        }
        RESULTS_FILE_PATH -> {
          resultsFilePath = reader.nextString()
        }
        else -> {
          val fieldValue = reader.nextString()
          println("$fieldName $fieldValue")
        }
      }
    }

    reader.endObject()
  }

  return PreviewRendering(
    fontsPath,
    layoutlibPath ?: throw IllegalArgumentException("Layoutlib path is missing"),
    outputFolder ?: throw IllegalArgumentException("Output folder path is missing"),
    metaDataFolder ?: throw IllegalArgumentException("Meta Data folder path is missing"),
    classPath,
    projectClassPath,
    namespace ?: throw IllegalArgumentException("Namespace is missing"),
    resourceApkPath ?: throw IllegalArgumentException("Resource APK path is missing"),
    screenshots ?: emptyList(),
    resultsFilePath ?: throw IllegalArgumentException("Results file path is missing"),
    resourceDirs,
    rClassJars,
  )
}

private fun readPreviewScreenshot(reader: JsonReader): PreviewScreenshot {
  var methodFQN: String? = null
  val methodParams = mutableListOf<Map<String, String>>()
  var previewId: String? = null
  val previewParams = mutableMapOf<String, String>()
  var previewType: PreviewType? = null
  reader.beginObject()
  while (reader.hasNext()) {
    when (reader.nextName()) {
      METHOD_FQN -> {
        methodFQN = reader.nextString()
      }

      METHOD_PARAMS -> {
        reader.beginArray()
        while (reader.hasNext()) {
          reader.beginObject()
          val methodParam = mutableMapOf<String, String>()
          while (reader.hasNext()) {
            methodParam[reader.nextName()] = reader.nextString()
          }
          methodParams.add(methodParam)
          reader.endObject()
        }
        reader.endArray()
      }

      PREVIEW_ID -> {
        previewId = reader.nextString()
      }

      PREVIEW_PARAMS -> {
        reader.beginObject()
        while (reader.hasNext()) {
          previewParams[reader.nextName()] = reader.nextString()
        }
        reader.endObject()
      }

      PREVIEW_TYPE -> {
        val rawPreviewType = reader.nextString()
        previewType = PreviewType.valueOf(rawPreviewType)
      }
      else -> reader.skipValue()
    }
  }
  reader.endObject()
  return when (previewType) {
    null,
    PreviewType.COMPOSE ->
      ComposeScreenshot(
        methodFQN ?: throw IllegalArgumentException("FQN of a method is missing"),
        methodParams,
        previewParams,
        previewId ?: throw IllegalArgumentException("Preview Id is missing"),
      )
    PreviewType.WEAR_TILE ->
      WearTileScreenshot(
        methodFQN = methodFQN ?: throw IllegalArgumentException("FQN of a method is missing"),
        previewParams = previewParams,
        previewId = previewId ?: throw IllegalArgumentException("Preview Id is missing"),
      )
    PreviewType.DRAWABLE ->
      DrawableScreenshot(
        methodFQN = methodFQN ?: throw IllegalArgumentException("FQN of a drawable resource is missing"),
        previewParams = previewParams,
        previewId = previewId ?: throw IllegalArgumentException("Preview Id is missing"),
      )
    PreviewType.LAYOUT ->
      LayoutScreenshot(
        methodFQN = methodFQN ?: throw IllegalArgumentException("FQN of a layout resource is missing"),
        previewParams = previewParams,
        previewId = previewId ?: throw IllegalArgumentException("Preview Id is missing"),
      )
  }
}

private fun readPreviewScreenshots(reader: JsonReader): List<PreviewScreenshot> {
  val screenshots = mutableListOf<PreviewScreenshot>()
  reader.beginArray()
  while (reader.hasNext()) {
    screenshots.add(readPreviewScreenshot(reader))
  }
  reader.endArray()
  return screenshots
}

/** Reads a list of [PreviewScreenshot] from a [JsonReader]. */
fun readPreviewScreenshotsJson(jsonReader: Reader): List<PreviewScreenshot> {
  return JsonReader(jsonReader).use { reader ->
    reader.beginObject()
    val screenshotsEntryName = reader.nextName()
    if (screenshotsEntryName != SCREENSHOTS) {
      throw IllegalArgumentException("$SCREENSHOTS entry is missing")
    }
    val results = readPreviewScreenshots(reader)
    reader.endObject()
    results
  }
}

/** Serializes [previewRendering] to [jsonWriter] in JSON format. */
fun writePreviewRenderingToJson(jsonWriter: Writer, previewRendering: PreviewRendering) {
  JsonWriter(jsonWriter).use { writer ->
    writer.setIndent("  ")
    writer.beginObject()
    previewRendering.fontsPath?.let { writer.name(FONTS_PATH).value(it) }
    writer.name(LAYOUTLIB_PATH).value(previewRendering.layoutlibPath)
    writer.name(OUTPUT_FOLDER).value(previewRendering.outputFolder)
    writer.name(META_DATA_FOLDER).value(previewRendering.metaDataFolder)
    writer.name(CLASS_PATH)
    writer.beginArray()
    previewRendering.classPath.forEach { writer.value(it) }
    writer.endArray()
    writer.name(PROJECT_CLASS_PATH)
    writer.beginArray()
    previewRendering.projectClassPath.forEach { writer.value(it) }
    writer.endArray()
    writer.name(NAMESPACE).value(previewRendering.namespace)
    writer.name(RESOURCE_APK_PATH).value(previewRendering.resourceApkPath)
    writer.name(SCREENSHOTS)
    writePreviewScreenshots(writer, previewRendering.screenshots)
    writer.name(RESULTS_FILE_PATH).value(previewRendering.resultsFilePath)
    if (previewRendering.resourceDirs.isNotEmpty()) {
      writer.name(RESOURCE_DIRS)
      writer.beginArray()
      previewRendering.resourceDirs.forEach { writer.value(it) }
      writer.endArray()
    }
    if (previewRendering.rClassJars.isNotEmpty()) {
      writer.name(R_CLASS_JARS)
      writer.beginArray()
      previewRendering.rClassJars.forEach { writer.value(it) }
      writer.endArray()
    }
    writer.endObject()
  }
}

private fun writeComposeScreenshot(writer: JsonWriter, screenshot: ComposeScreenshot) {
  writer.beginObject()
  writer.name(METHOD_FQN).value(screenshot.methodFQN)
  writer.name(METHOD_PARAMS)
  writer.beginArray()
  screenshot.methodParams.forEach { param ->
    writer.beginObject()
    param.forEach { writer.name(it.key).value(it.value) }
    writer.endObject()
  }
  writer.endArray()
  writer.name(PREVIEW_PARAMS)
  writer.beginObject()
  screenshot.previewParams.forEach { writer.name(it.key).value(it.value) }
  writer.endObject()
  writer.name(PREVIEW_ID).value(screenshot.previewId)
  writer.name(PREVIEW_TYPE).value(PreviewType.COMPOSE.name)
  writer.endObject()
}

private fun writeWearTileScreenshot(writer: JsonWriter, screenshot: WearTileScreenshot) {
  writer.beginObject()
  writer.name(METHOD_FQN).value(screenshot.methodFQN)
  writer.name(PREVIEW_PARAMS)
  writer.beginObject()
  screenshot.previewParams.forEach { writer.name(it.key).value(it.value) }
  writer.endObject()
  writer.name(PREVIEW_ID).value(screenshot.previewId)
  writer.name(PREVIEW_TYPE).value(PreviewType.WEAR_TILE.name)
  writer.endObject()
}

private fun writeDrawableScreenshot(writer: JsonWriter, screenshot: DrawableScreenshot) {
  writer.beginObject()
  writer.name(METHOD_FQN).value(screenshot.methodFQN)
  writer.name(PREVIEW_PARAMS)
  writer.beginObject()
  screenshot.previewParams.forEach { writer.name(it.key).value(it.value) }
  writer.endObject()
  writer.name(PREVIEW_ID).value(screenshot.previewId)
  writer.name(PREVIEW_TYPE).value(PreviewType.DRAWABLE.name)
  writer.endObject()
}

private fun writeLayoutScreenshot(writer: JsonWriter, screenshot: LayoutScreenshot) {
  writer.beginObject()
  writer.name(METHOD_FQN).value(screenshot.methodFQN)
  writer.name(PREVIEW_PARAMS)
  writer.beginObject()
  screenshot.previewParams.forEach { writer.name(it.key).value(it.value) }
  writer.endObject()
  writer.name(PREVIEW_ID).value(screenshot.previewId)
  writer.name(PREVIEW_TYPE).value(PreviewType.LAYOUT.name)
  writer.endObject()
}

private fun writePreviewScreenshots(writer: JsonWriter, screenshots: List<PreviewScreenshot>) {
  writer.beginArray()
  screenshots.forEach {
    when (it) {
      is ComposeScreenshot -> writeComposeScreenshot(writer, it)
      is WearTileScreenshot -> writeWearTileScreenshot(writer, it)
      is DrawableScreenshot -> writeDrawableScreenshot(writer, it)
      is LayoutScreenshot -> writeLayoutScreenshot(writer, it)
      else -> throw IllegalArgumentException("Serialization of $it is not yet supported.")
    }
  }
  writer.endArray()
}

/** Writes a list of [PreviewScreenshot] to a [Writer] as a json array. */
fun writePreviewScreenshotsToJson(jsonWriter: Writer, screenshots: List<PreviewScreenshot>) {
  JsonWriter(jsonWriter).use { writer ->
    writer.setIndent("  ")
    writer.beginObject()
    writer.name(SCREENSHOTS)
    writePreviewScreenshots(writer, screenshots)
    writer.endObject()
  }
}

private fun readRenderProblems(reader: JsonReader): List<RenderProblem> {
  val problems = mutableListOf<RenderProblem>()
  reader.beginArray()
  while (reader.hasNext()) {
    reader.beginObject()
    var html: String? = null
    var problemStackTrace: String? = null
    while (reader.hasNext()) {
      when (reader.nextName()) {
        HTML -> html = reader.nextString()
        STACKTRACE -> problemStackTrace = reader.nextString()
        else -> reader.skipValue()
      }
    }
    problems.add(RenderProblem(html ?: throw IllegalArgumentException("HTML is missing"), problemStackTrace))
    reader.endObject()
  }
  reader.endArray()
  return problems
}

private fun writeRenderProblems(writer: JsonWriter, problems: List<RenderProblem>) {
  writer.beginArray()
  problems.forEach { problem ->
    writer.beginObject()
    writer.name(HTML).value(problem.html)
    problem.stackTrace?.let { writer.name(STACKTRACE).value(it) }
    writer.endObject()
  }
  writer.endArray()
}

private fun readScreenshotError(reader: JsonReader): ScreenshotError {
  var status: String? = null
  var message: String? = null
  var stackTrace: String? = null
  val problems = mutableListOf<RenderProblem>()
  val brokenClasses = mutableListOf<BrokenClass>()
  val missingClasses = mutableListOf<String>()
  reader.beginObject()
  while (reader.hasNext()) {
    when (reader.nextName()) {
      STATUS -> {
        status = reader.nextString()
      }
      MESSAGE -> {
        message = reader.nextString()
      }
      STACKTRACE -> {
        stackTrace = reader.nextString()
      }
      PROBLEMS -> {
        problems.addAll(readRenderProblems(reader))
      }
      BROKEN_CLASSES -> {
        reader.beginArray()
        while (reader.hasNext()) {
          reader.beginObject()
          var className: String? = null
          var classStackTrace: String? = null
          while (reader.hasNext()) {
            when (reader.nextName()) {
              CLASS_NAME -> {
                className = reader.nextString()
              }
              STACKTRACE -> {
                classStackTrace = reader.nextString()
              }
              else -> reader.skipValue()
            }
          }
          brokenClasses.add(
            BrokenClass(
              className ?: throw IllegalArgumentException("Class name is missing"),
              classStackTrace ?: throw IllegalArgumentException("Stack trace is missing"),
            )
          )
          reader.endObject()
        }
        reader.endArray()
      }
      MISSING_CLASSES -> {
        reader.beginArray()
        while (reader.hasNext()) {
          missingClasses.add(reader.nextString())
        }
        reader.endArray()
      }
      else -> reader.skipValue()
    }
  }
  reader.endObject()
  return ScreenshotError(
    status ?: throw IllegalArgumentException("Status is missing"),
    message ?: throw IllegalArgumentException("Message is missing"),
    stackTrace ?: throw IllegalArgumentException("Stack trace is missing"),
    problems,
    brokenClasses,
    missingClasses,
  )
}

private fun readPreviewRenderMetrics(reader: JsonReader): PreviewRenderMetrics {
  var expandAxis: String? = null
  var hasCustomMaxSize = false
  var scrollTo: String? = null
  var hitExpandSizeCap = false
  var hitMaxImageSizeLimit = false
  var unsupportedUiToolingFallback = false
  reader.beginObject()
  while (reader.hasNext()) {
    when (reader.nextName()) {
      EXPAND_AXIS -> {
        expandAxis =
          if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            null
          } else {
            reader.nextString()
          }
      }
      HAS_CUSTOM_MAX_SIZE -> {
        hasCustomMaxSize = reader.nextBoolean()
      }
      SCROLL_TO -> {
        scrollTo =
          if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            null
          } else {
            reader.nextString()
          }
      }
      HIT_EXPAND_SIZE_CAP -> {
        hitExpandSizeCap = reader.nextBoolean()
      }
      HIT_MAX_IMAGE_SIZE_LIMIT -> {
        hitMaxImageSizeLimit = reader.nextBoolean()
      }
      UNSUPPORTED_UI_TOOLING_FALLBACK -> {
        unsupportedUiToolingFallback = reader.nextBoolean()
      }
      else -> reader.skipValue()
    }
  }
  reader.endObject()
  return PreviewRenderMetrics(
    expandAxis = expandAxis,
    hasCustomMaxSize = hasCustomMaxSize,
    scrollTo = scrollTo,
    hitExpandSizeCap = hitExpandSizeCap,
    hitMaxImageSizeLimit = hitMaxImageSizeLimit,
    unsupportedUiToolingFallback = unsupportedUiToolingFallback,
  )
}

private fun writePreviewRenderMetrics(writer: JsonWriter, renderMetrics: PreviewRenderMetrics) {
  writer.beginObject()
  renderMetrics.expandAxis?.let { writer.name(EXPAND_AXIS).value(it) }
  writer.name(HAS_CUSTOM_MAX_SIZE).value(renderMetrics.hasCustomMaxSize)
  renderMetrics.scrollTo?.let { writer.name(SCROLL_TO).value(it) }
  writer.name(HIT_EXPAND_SIZE_CAP).value(renderMetrics.hitExpandSizeCap)
  writer.name(HIT_MAX_IMAGE_SIZE_LIMIT).value(renderMetrics.hitMaxImageSizeLimit)
  writer.name(UNSUPPORTED_UI_TOOLING_FALLBACK).value(renderMetrics.unsupportedUiToolingFallback)
  writer.endObject()
}

private fun readPreviewScreenshotResult(reader: JsonReader): PreviewScreenshotResult {
  var screenshotError: ScreenshotError? = null
  var previewId: String? = null
  var methodFQN: String? = null
  var imagePath: String? = null
  var displayName: String? = null
  var componentTreePath: String? = null
  val warnings = mutableListOf<RenderProblem>()
  var renderMetrics: PreviewRenderMetrics? = null
  reader.beginObject()
  while (reader.hasNext()) {
    when (reader.nextName()) {
      PREVIEW_ID -> {
        previewId = reader.nextString()
      }
      METHOD_FQN -> {
        methodFQN = reader.nextString()
      }
      IMAGE_PATH -> {
        imagePath = reader.nextString()
      }
      DISPLAY_NAME -> {
        displayName = reader.nextString()
      }
      COMPONENT_TREE_PATH -> {
        componentTreePath = reader.nextString()
      }
      SCREENSHOT_ERROR -> {
        screenshotError = readScreenshotError(reader)
      }
      WARNINGS -> {
        warnings.addAll(readRenderProblems(reader))
      }
      RENDER_METRICS -> {
        renderMetrics =
          if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            null
          } else {
            readPreviewRenderMetrics(reader)
          }
      }
      else -> reader.skipValue()
    }
  }
  reader.endObject()
  return PreviewScreenshotResult(
    previewId = previewId ?: throw IllegalArgumentException("Preview Id is missing"),
    methodFQN = methodFQN ?: throw IllegalArgumentException("Method FQN is missing"),
    imagePath = imagePath ?: throw IllegalArgumentException("Image path missing"),
    error = screenshotError,
    displayName = displayName,
    componentTreePath = componentTreePath,
    warnings = warnings,
    renderMetrics = renderMetrics,
  )
}

/** Reads JSON text from [jsonReader] containing serialized [PreviewRenderingResult]. */
fun readPreviewRenderingResultJson(jsonReader: Reader): PreviewRenderingResult {
  var globalError: String? = null
  val screenshotResults = mutableListOf<PreviewScreenshotResult>()
  JsonReader(jsonReader).use { reader ->
    reader.beginObject()
    while (reader.hasNext()) {
      when (val nextName = reader.nextName()) {
        GLOBAL_ERROR -> {
          globalError = reader.nextString()
        }

        SCREENSHOT_RESULTS -> {
          reader.beginArray()
          while (reader.hasNext()) {
            screenshotResults.add(readPreviewScreenshotResult(reader))
          }
          reader.endArray()
        }
        else -> {
          reader.skipValue()
        }
      }
    }
    reader.endObject()
  }
  return PreviewRenderingResult(globalError, screenshotResults)
}

private fun writePreviewScreenshotResultToJson(writer: JsonWriter, screenshotResult: PreviewScreenshotResult) {
  writer.beginObject()
  writer.name(PREVIEW_ID).value(screenshotResult.previewId)
  writer.name(METHOD_FQN).value(screenshotResult.methodFQN)
  writer.name(IMAGE_PATH).value(screenshotResult.imagePath)
  screenshotResult.displayName?.let { writer.name(DISPLAY_NAME).value(it) }
  screenshotResult.componentTreePath?.let { writer.name(COMPONENT_TREE_PATH).value(it) }
  screenshotResult.error?.let { screenshotError ->
    writer.name(SCREENSHOT_ERROR)
    writer.beginObject()
    writer.name(STATUS).value(screenshotError.status)
    writer.name(MESSAGE).value(screenshotError.message)
    writer.name(STACKTRACE).value(screenshotError.stackTrace)
    writer.name(PROBLEMS)
    writeRenderProblems(writer, screenshotError.problems)
    writer.name(BROKEN_CLASSES)
    writer.beginArray()
    screenshotError.brokenClasses.forEach {
      writer.beginObject()
      writer.name(CLASS_NAME).value(it.className)
      writer.name(STACKTRACE).value(it.stackTrace)
      writer.endObject()
    }
    writer.endArray()
    writer.name(MISSING_CLASSES)
    writer.beginArray()
    screenshotError.missingClasses.forEach { writer.value(it) }
    writer.endArray()
    writer.endObject()
  }
  if (screenshotResult.warnings.isNotEmpty()) {
    writer.name(WARNINGS)
    writeRenderProblems(writer, screenshotResult.warnings)
  }
  screenshotResult.renderMetrics?.let { renderMetrics ->
    writer.name(RENDER_METRICS)
    writePreviewRenderMetrics(writer, renderMetrics)
  }
  writer.endObject()
}

/** Serializes [PreviewRenderingResult] to a [jsonWriter] in JSON format. */
fun writePreviewRenderingResult(jsonWriter: Writer, previewRenderingResult: PreviewRenderingResult) {
  JsonWriter(jsonWriter).use { writer ->
    writer.setIndent("  ")
    writer.beginObject()
    previewRenderingResult.globalError?.let { writer.name(GLOBAL_ERROR).value(it) }
    writer.name(SCREENSHOT_RESULTS)
    writer.beginArray()
    previewRenderingResult.screenshotResults.forEach { screenshotResult -> writePreviewScreenshotResultToJson(writer, screenshotResult) }
    writer.endArray()
    writer.endObject()
  }
}
