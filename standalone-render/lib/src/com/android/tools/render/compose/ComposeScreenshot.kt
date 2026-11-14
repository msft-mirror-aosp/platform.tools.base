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

package com.android.tools.render.compose

import com.android.tools.configurations.Configuration
import com.android.tools.preview.ComposePreviewElement
import com.android.tools.preview.ConfigurablePreviewElement
import com.android.tools.preview.ParametrizedComposePreviewElementInstance
import com.android.tools.preview.ParametrizedComposePreviewElementTemplate
import com.android.tools.preview.PreviewParameter
import com.android.tools.preview.SingleComposePreviewElementInstance
import com.android.tools.preview.applyTo
import com.android.tools.preview.config.getDefaultPreviewDevice
import com.android.tools.preview.previewAnnotationToPreviewElement
import com.android.tools.render.StandaloneRenderModelModule
import com.android.tools.render.common.DeserializedAnnotatedMethod
import com.android.tools.render.common.DeserializedAnnotationAttributesProvider
import com.android.tools.render.common.PreviewScreenshot
import com.android.tools.render.common.ResolvedScreenshotLayout
import com.android.tools.render.common.ScreenshotPreviewElement
import com.android.tools.rendering.api.RenderModelModule
import com.android.tools.rendering.classloading.ClassTransform

/**
 * Information required to render a screenshot of a compose preview.
 *
 * @param previewId Identifier for this preview. When [discoverPreviews] is `true` (and [previewParams] and [methodParams] are empty), this
 *   value is ignored for discovered previews—each discovered `@Preview` gets its own id—and is only used to report method-level errors.
 * @param discoverPreviews When `true` and both [previewParams] and [methodParams] are empty, [com.android.tools.render.Renderer] discovers
 *   all `@Preview` annotations on [methodFQN] from bytecode. Set to `false` when the screenshot already represents a resolved bare
 *   `@Preview` so sibling `@Preview` annotations on the same method are not re-discovered.
 */
data class ComposeScreenshot(
  override val methodFQN: String,
  val methodParams: List<Map<String, String>>,
  override val previewParams: Map<String, String>,
  override val previewId: String,
  override val previewWrapperFqn: String? = null,
  val discoverPreviews: Boolean = previewParams.isEmpty() && methodParams.isEmpty(),
) : PreviewScreenshot {

  override fun toPreviewElement(module: StandaloneRenderModelModule): ScreenshotPreviewElement {
    val attrProvider = DeserializedAnnotationAttributesProvider(this.previewParams)
    val annotatedMethod = DeserializedAnnotatedMethod(this.methodFQN, this.methodParams)
    return ComposeScreenshotPreviewElement(
      previewAnnotationToPreviewElement(
        attrProvider,
        annotatedMethod,
        null,
        { basePreviewElement, parameters -> parameterizedElementConstructor(module, basePreviewElement, parameters) },
        previewWrapperProviderFqn = previewWrapperFqn,
        buildPreviewName = { nameParameter ->
          if (nameParameter != null) "${annotatedMethod.name} - $nameParameter" else annotatedMethod.name
        },
      )
    )
  }
}

data class ComposeScreenshotPreviewElement(private val composePreviewElement: ComposePreviewElement<Unit>) :
  ScreenshotPreviewElement, ConfigurablePreviewElement<Unit> by composePreviewElement {

  /**
   * Like the Android Studio Compose preview, a preview without a device, or with one that can't be found, uses the default preview device.
   */
  override fun applyToConfiguration(configuration: Configuration) {
    applyTo(configuration) { it.settings.getDefaultPreviewDevice() }
  }

  /**
   * Like the Android Studio Compose preview (`useTransparentRendering = !showDecorations`), a preview without decorations has no window
   * background: the areas it doesn't draw stay transparent, unless `showBackground` paints a background.
   */
  override fun usesTransparentBackground(showDecorations: Boolean): Boolean = !showDecorations

  override fun resolveXmlLayouts() = composePreviewElement.resolve().map { it.toPreviewXml().buildString() }

  override fun resolveLayouts(): Sequence<ResolvedScreenshotLayout> =
    composePreviewElement.resolve().map { instance ->
      val displayName =
        if (instance is ParametrizedComposePreviewElementInstance<*>) {
          instance.displayName?.takeIf { it.isNotBlank() }
        } else {
          null
        }
      ResolvedScreenshotLayout(
        instance.toPreviewXml().buildString(),
        displayName,
        deviceSpec = instance.configuration.deviceSpec.takeIf { it.isNotEmpty() },
      )
    }
}

private fun parameterizedElementConstructor(
  module: StandaloneRenderModelModule,
  basePreviewElement: SingleComposePreviewElementInstance<Unit>,
  parameters: Collection<PreviewParameter>,
): ComposePreviewElement<Unit> {
  return ParametrizedComposePreviewElementTemplate(basePreviewElement, parameters) { element ->
    RenderModelModule.ClassLoaderProvider {
      parent: ClassLoader?,
      additionalProjectTransform: ClassTransform,
      additionalNonProjectTransform: ClassTransform,
      onNewModuleClassLoader: Runnable ->
      module.environment.moduleClassLoaderManager.getPrivate(parent).also { onNewModuleClassLoader.run() }
    }
  }
}
