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

/**
 * Result of rendering a batch of previews.
 *
 * Note: Side-channel fields ([fatalJvmError], [renderThreadPoisonedReason], [selectiveCacheHits]) are declared outside the `data class`
 * primary constructor, so callers must not use [copy] on instances whose side-channel fields matter (as [copy] drops them).
 */
data class PreviewRenderingResult(
  // Exception that is not bound to a particular screenshot
  val globalError: String?,
  val screenshotResults: List<PreviewScreenshotResult>,
) {
  /**
   * Class name of a fatal [VirtualMachineError] (other than [StackOverflowError], such as `"OutOfMemoryError"`) caught during rendering, or
   * `null` when no fatal JVM error occurred.
   *
   * Declared outside the `data class` primary constructor to preserve binary compatibility of generated `copy` and `componentN` methods and
   * JSON round-trip equality.
   */
  var fatalJvmError: String? = null
    private set

  /**
   * `true` when rendering failed due to a fatal [VirtualMachineError] (other than [StackOverflowError]), indicating that the hosting JVM
   * should retire instead of serving further requests.
   */
  val isFatalJvmError: Boolean
    get() = fatalJvmError != null

  /**
   * Non-null reason when this request found Layoutlib's single render thread still blocked by the timed-out work of a previous request (for
   * example, an infinite loop in a preview's composition) after the full recovery probe window, or `null` when the render thread was
   * available or recovered in place. A long-lived host should replace the process when this is set, since every later preview would fail.
   *
   * This field is in-process only and is not serialized to JSON. Declared outside the `data class` primary constructor to preserve binary
   * compatibility of generated `copy` and `componentN` methods; note that [copy] drops this field.
   */
  var renderThreadPoisonedReason: String? = null
    private set

  /**
   * `true` when Layoutlib's single render thread remains poisoned after rendering this batch, indicating that a long-running daemon hosting
   * this JVM should retire after delivering the response.
   */
  val isRenderThreadPoisoned: Boolean
    get() = renderThreadPoisonedReason != null

  constructor(
    globalError: String?,
    screenshotResults: List<PreviewScreenshotResult>,
    fatalJvmError: String?,
  ) : this(globalError, screenshotResults) {
    this.fatalJvmError = fatalJvmError
  }

  /**
   * Number of [screenshotResults] whose images and component trees were copied from an earlier render of the same preview, because none of
   * the project classes that render depended on changed since.
   *
   * This field is in-process only and is not serialized to JSON. Declared outside the `data class` primary constructor to preserve binary
   * compatibility of generated `copy` and `componentN` methods; note that [copy] drops this field.
   */
  var selectiveCacheHits: Int = 0
    private set

  constructor(
    globalError: String?,
    screenshotResults: List<PreviewScreenshotResult>,
    fatalJvmError: String?,
    renderThreadPoisonedReason: String?,
  ) : this(globalError, screenshotResults) {
    this.fatalJvmError = fatalJvmError
    this.renderThreadPoisonedReason = renderThreadPoisonedReason
  }

  constructor(
    globalError: String?,
    screenshotResults: List<PreviewScreenshotResult>,
    fatalJvmError: String?,
    renderThreadPoisonedReason: String?,
    selectiveCacheHits: Int,
  ) : this(globalError, screenshotResults, fatalJvmError, renderThreadPoisonedReason) {
    this.selectiveCacheHits = selectiveCacheHits
  }
}
