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

import android.widget.ScrollView
import com.android.ide.common.rendering.api.ViewInfo
import com.android.tools.uicheck.UiCheckErrorType
import com.android.tools.uicheck.studio.StudioUiCheckAnalyzer
import com.android.tools.uicheck.studio.UiCheckConfiguration
import com.android.tools.uicheck.studio.UiCheckRenderResult
import com.android.utils.HtmlBuilder

private val scrollViewInterfaces =
  setOf(
    "com.android.internal.widget.ScrollingView",
    "androidx.core.view.ScrollingView",
    "androidx.core.view.NestedScrollingParent",
    "androidx.core.view.NestedScrollingParent2",
    "androidx.core.view.NestedScrollingParent3",
  )

/** [StudioUiCheckAnalyzer] for issues where a child view is not fully contained within the bounds of its parent. */
object BoundsAnalyzer : StudioUiCheckAnalyzer() {
  override val type: UiCheckErrorType
    get() = UiCheckErrorType.BOUNDS

  override fun findIssues(renderResult: UiCheckRenderResult, configuration: UiCheckConfiguration): List<UiCheckIssueContent> {
    val issues = mutableListOf<UiCheckIssueContent>()
    val viewsToAnalyze = ArrayDeque(renderResult.rootViews.filterNot { isScrollingView(it) })
    while (viewsToAnalyze.isNotEmpty()) {
      val view = viewsToAnalyze.removeLast()
      val width = view.right - view.left
      val height = view.bottom - view.top
      view.children.forEach {
        if (isScrollingView(it)) {
          return@forEach
        }
        viewsToAnalyze.addLast(it)
        if (isOutOfBounds(it, width, height)) {
          issues.add(createIssueContent(it))
        }
      }
    }
    return issues
  }

  private fun isOutOfBounds(child: ViewInfo, width: Int, height: Int): Boolean {
    // Bounds of children are defined relative to their parent
    return (child.top < 0 || child.bottom > height || child.left < 0 || child.right > width)
  }

  private fun createIssueContent(view: ViewInfo): UiCheckIssueContent {
    val viewName = simpleName(view)
    val summary = "${nameWithId(view)} is partially hidden in layout"
    val provider = { count: Int ->
      HtmlBuilder()
        .add(
          "$viewName is partially hidden in layout because it is not contained within the bounds of its parent in ${
          previewConfigurations(count)
        }."
        )
        .newline()
        .add("Fix this issue by adjusting the size or position of $viewName.")
    }
    return UiCheckIssueContent(view = view, message = summary, descriptionProvider = provider)
  }

  private fun isScrollingView(view: ViewInfo): Boolean {
    if (view.viewObject is ScrollView) {
      return true
    }
    return view.viewObject.javaClass.interfaces.any { it.name in scrollViewInterfaces }
  }
}
