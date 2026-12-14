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

import android.widget.EditText
import com.android.ide.common.rendering.api.ViewInfo
import com.android.tools.uicheck.UiCheckErrorType
import com.android.tools.uicheck.studio.StudioUiCheckAnalyzer
import com.android.tools.uicheck.studio.UiCheckConfiguration
import com.android.tools.uicheck.studio.UiCheckRenderResult
import com.android.utils.HtmlBuilder

private const val TEXT_FIELD_MAX_DP_WIDTH = 488

/** [StudioUiCheckAnalyzer] for issues where a text field is wider than the recommended 488dp. */
object TextFieldSizeAnalyzer : StudioUiCheckAnalyzer() {
  override val type: UiCheckErrorType
    get() = UiCheckErrorType.TEXT_FIELD_SIZE

  override fun findIssues(renderResult: UiCheckRenderResult, configuration: UiCheckConfiguration): List<UiCheckIssueContent> {
    val issues = mutableListOf<UiCheckIssueContent>()
    val viewsToAnalyze = ArrayDeque(renderResult.rootViews)
    while (viewsToAnalyze.isNotEmpty()) {
      val view = viewsToAnalyze.removeLast()
      view.children.forEach { viewsToAnalyze.addLast(it) }
      if (isWideTextField(view, configuration)) {
        issues.add(createIssueContent(view))
      }
    }
    return issues
  }

  private fun isWideTextField(view: ViewInfo, configuration: UiCheckConfiguration): Boolean {
    if (!checkIsClass(view, EditText::class.java)) {
      return false
    }
    val widthInDp = pxToDp(configuration, view.right - view.left)
    return widthInDp > TEXT_FIELD_MAX_DP_WIDTH
  }

  private fun createIssueContent(view: ViewInfo): UiCheckIssueContent {
    val summary = "The text field ${nameWithId(view)} is too wide"
    val simpleName = simpleName(view)
    val provider = { count: Int ->
      HtmlBuilder()
        .add("The text field $simpleName is wider than ${TEXT_FIELD_MAX_DP_WIDTH}dp in ${previewConfigurations(count)}.")
        .newline()
        .add("Material Design recommends text fields to be no wider than ${TEXT_FIELD_MAX_DP_WIDTH}dp")
    }
    return UiCheckIssueContent(view = view, message = summary, descriptionProvider = provider)
  }
}
