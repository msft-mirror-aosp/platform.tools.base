/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.tools.uicheck.studio.analyzers

import android.graphics.RectF
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
import android.widget.TextView
import com.android.ide.common.rendering.api.ViewInfo
import com.android.tools.uicheck.UiCheckErrorType
import com.android.tools.uicheck.studio.StudioUiCheckAnalyzer
import com.android.tools.uicheck.studio.UiCheckConfiguration
import com.android.tools.uicheck.studio.UiCheckRenderResult
import com.android.utils.HtmlBuilder

/** Maximum length of a line of text, according to Material Design guidelines. */
private const val MAX_LENGTH = 120

/** [StudioUiCheckAnalyzer] for issues where a line of text is longer than [MAX_LENGTH] characters. */
object LongTextAnalyzer : StudioUiCheckAnalyzer() {
  override val type: UiCheckErrorType
    get() = UiCheckErrorType.LONG_TEXT

  override fun findIssues(renderResult: UiCheckRenderResult, configuration: UiCheckConfiguration): List<UiCheckIssueContent> {
    val issues = mutableListOf<UiCheckIssueContent>()
    val viewsToAnalyze = ArrayDeque(renderResult.rootViews)
    while (viewsToAnalyze.isNotEmpty()) {
      val view = viewsToAnalyze.removeLast()
      view.children.forEach { viewsToAnalyze.addLast(it) }
      if (hasLongText(view)) {
        issues.add(createIssueContent(view))
      }
    }
    return issues
  }

  private fun hasLongText(view: ViewInfo): Boolean {
    (view.viewObject as? TextView)?.layout?.let {
      for (i in 0 until it.lineCount) {
        val numChars = it.getLineVisibleEnd(i) - it.getEllipsisCount(i) - it.getLineStart(i) + 1
        if (numChars > MAX_LENGTH) {
          return true
        }
      }
    }
    val data =
      (view.accessibilityObject as? AccessibilityNodeInfo)
        ?.extras
        ?.getParcelableArray(EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY, RectF::class.java)
    if (!data.isNullOrEmpty()) {
      var lineBottom = data[0]?.bottom ?: return false
      var charCount = 1
      var index = 1
      while (index < data.size) {
        val currentCharPosition = data[index]
        index++
        if (currentCharPosition == null) {
          continue
        }
        val currentBottom = currentCharPosition.bottom
        if (currentBottom == lineBottom) {
          charCount++
          if (charCount > MAX_LENGTH) {
            return true
          }
        } else {
          lineBottom = currentBottom
          charCount = 1
        }
      }
    }
    return false
  }

  private fun createIssueContent(view: ViewInfo): UiCheckIssueContent {
    val summary = "${nameWithId(view)} has lines containing more than 120 characters"
    val simpleName = simpleName(view)
    val url = "https://m3.material.io/foundations/layout/applying-layout/window-size-classes#a9594611-a6d4-4dce-abcb-15e7dd431f8a"
    val provider = { count: Int ->
      HtmlBuilder()
        .add("$simpleName has lines containing more than 120 characters in ${previewConfigurations(count)}.")
        .newline()
        .add("Material Design recommends reducing the width of TextView or switching to a ")
        .addLink("multi-column layout", url)
        .add(" for breakpoints >= 600dp.")
    }
    return UiCheckIssueContent(view = view, message = summary, descriptionProvider = provider)
  }
}
