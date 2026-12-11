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

package com.android.build.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project

@Deprecated("The 'com.android.experimental.built-in-kotlin' plugin is deprecated and will be removed in AGP 10.0.")
@Suppress("unused")
class ExperimentalAndroidKotlinPlugin : Plugin<Project> {

  override fun apply(project: Project) {
    project.logger.warn(
      "The 'com.android.experimental.built-in-kotlin' plugin is deprecated and will be removed in AGP 10.0. " +
        "Built-in Kotlin is enabled by default in AGP 9.0 and higher, so remove this plugin from ${project.displayName} " +
        "(or replace it with 'com.android.built-in-kotlin' if you opted out with 'android.builtInKotlin=false'). " +
        "For more information, see https://developer.android.com/build/migrate-to-built-in-kotlin."
    )
    project.plugins.apply(AndroidKotlinPlugin::class.java)
  }
}
