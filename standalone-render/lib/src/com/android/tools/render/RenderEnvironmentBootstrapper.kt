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

package com.android.tools.render

import com.android.SdkConstants
import com.android.ide.common.rendering.api.ResourceNamespace
import com.android.ide.common.rendering.api.SessionParams
import com.android.ide.common.resources.configuration.FolderConfiguration
import com.android.resources.ResourceType
import com.android.sdklib.AndroidVersion
import com.android.sdklib.AndroidVersionUtil
import com.android.sdklib.SdkVersionInfo
import com.android.tools.configurations.Configuration
import com.android.tools.configurations.Wallpaper
import com.android.tools.module.ModuleKey
import com.android.tools.render.configuration.StandaloneConfigurationModelModule
import com.android.tools.render.configuration.StandaloneConfigurationSettings
import com.android.tools.render.environment.StandaloneEnvironmentContext
import com.android.tools.render.framework.IJFramework
import com.android.tools.rendering.RenderService
import com.android.tools.rendering.api.RenderModelManifest
import com.android.tools.res.FrameworkOverlay
import com.android.tools.res.LocalResourceRepository
import com.android.tools.res.SingleRepoResourceRepositoryManager
import com.android.tools.res.apk.ApkResourceRepository
import com.android.tools.res.ids.ResourceIdManagerBase
import com.android.tools.res.ids.ResourceIdManagerModelModule
import com.android.tools.res.ids.apk.ApkResourceIdManager
import com.android.tools.sdk.AndroidPlatform
import com.android.tools.sdk.AndroidSdkData
import com.intellij.openapi.util.Disposer
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.Properties
import java.util.TimeZone
import java.util.logging.Logger

private val logger = Logger.getLogger(RenderEnvironmentBootstrapper::class.java.name)

/**
 * Resolves the bundled Layoutlib [AndroidVersion] from `<layoutlibPath>/build.prop`, falling back to [SdkVersionInfo.HIGHEST_SUPPORTED_API]
 * if missing or unreadable.
 */
internal fun resolveLayoutlibAndroidVersion(layoutlibPath: String): AndroidVersion {
  val fallback = AndroidVersion(SdkVersionInfo.HIGHEST_SUPPORTED_API, null)
  if (layoutlibPath.isBlank()) {
    logger.fine("Layoutlib path is blank; falling back to API ${SdkVersionInfo.HIGHEST_SUPPORTED_API}")
    return fallback
  }

  val buildPropPath =
    try {
      Path.of(layoutlibPath, SdkConstants.FN_BUILD_PROP)
    } catch (e: InvalidPathException) {
      logger.warning("Invalid layoutlib path '$layoutlibPath'; falling back to API ${SdkVersionInfo.HIGHEST_SUPPORTED_API}: ${e.message}")
      return fallback
    }

  if (!Files.isRegularFile(buildPropPath)) {
    logger.warning("Layoutlib build.prop not found at $buildPropPath; falling back to API ${SdkVersionInfo.HIGHEST_SUPPORTED_API}")
    return fallback
  }

  val properties =
    try {
      Properties().apply { Files.newInputStream(buildPropPath).use { load(it) } }
    } catch (e: IOException) {
      logger.warning(
        "Failed to read layoutlib build.prop at $buildPropPath; falling back to API ${SdkVersionInfo.HIGHEST_SUPPORTED_API}: ${e.message}"
      )
      return fallback
    } catch (e: IllegalArgumentException) {
      logger.warning(
        "Malformed layoutlib build.prop at $buildPropPath; falling back to API ${SdkVersionInfo.HIGHEST_SUPPORTED_API}: ${e.message}"
      )
      return fallback
    }

  val propertyMap = properties.stringPropertyNames().associateWith { properties.getProperty(it).trim() }.filterValues { it.isNotEmpty() }
  val resolved =
    try {
      AndroidVersionUtil.androidVersionFromDeviceProperties(propertyMap)?.takeIf { it.androidApiLevel.majorVersion > 0 }
    } catch (e: IllegalArgumentException) {
      logger.warning(
        "Malformed layoutlib build.prop at $buildPropPath; falling back to API ${SdkVersionInfo.HIGHEST_SUPPORTED_API}: ${e.message}"
      )
      return fallback
    }

  if (resolved == null) {
    logger.warning("Invalid or missing Android SDK version in $buildPropPath; falling back to API ${SdkVersionInfo.HIGHEST_SUPPORTED_API}")
    return fallback
  }

  return resolved
}

/** Bootstraps the Layoutlib and IntelliJ environment required for standalone rendering. */
class RenderEnvironmentBootstrapper
@JvmOverloads
constructor(
  private val fontsPath: String?,
  private val resourceApkPath: String?,
  private val namespace: String,
  private val classPath: List<String>,
  private val projectClassPath: List<String>,
  private val layoutlibPath: String,
  private val resourceDirs: List<String> = emptyList(),
  private val rClassJars: List<String> = emptyList(),
  private val manifest: RenderModelManifest? = null,
) {
  /** Initializes the environment and returns a configured [Renderer]. */
  fun bootstrap(): Renderer {
    TimeZone.getDefault()

    val project = IJFramework.createProject()
    val moduleClassLoaderManager = StandaloneModuleClassLoaderManager(classPath + rClassJars, projectClassPath)

    val apkIdManager = ApkResourceIdManager()
    resourceApkPath?.let { apkIdManager.loadApkResources(it) }

    val baseIdManager = ResourceIdManagerBase(ResourceIdManagerModelModule.appModule(true), true)

    val resourceIdManager = StandaloneResourceIdManager(apkIdManager, baseIdManager)

    val rClassResolver = RClassResourceResolver(moduleClassLoaderManager)
    val rClassPackages = rClassResolver.resolve(rClassJars, resourceIdManager, apkIdManager)

    val apkResourcesRepo =
      if (resourceApkPath != null) ApkResourceRepository(resourceApkPath, resourceIdManager::findById)
      else LocalResourceRepository.EmptyRepository<Path>()

    val resourcesRepo =
      if (resourceDirs.isNotEmpty()) {
        StandaloneResourceRepository(resourceDirs, apkResourcesRepo)
      } else {
        apkResourcesRepo
      }

    val androidVersion = resolveLayoutlibAndroidVersion(layoutlibPath)
    val androidTarget = StandaloneAndroidTarget(androidVersion)
    val androidModuleInfo = StandaloneModuleInfo(namespace, androidVersion)

    val androidSdkData = AndroidSdkData.getSdkDataWithoutValidityCheck(File(""))

    val androidPlatform = AndroidPlatform(androidSdkData, androidTarget)

    val resourceRepositoryManager = SingleRepoResourceRepositoryManager(resourcesRepo)

    val environment = StandaloneEnvironmentContext(project, moduleClassLoaderManager, StandaloneFontCacheService(fontsPath))
    val moduleDependencies = StandaloneModuleDependencies(rClassPackages)
    val moduleKey = ModuleKey()

    val defaultTheme =
      if (resourcesRepo.hasResources(ResourceNamespace.RES_AUTO, ResourceType.STYLE, "Theme.Material3.DayNight.NoActionBar")) {
        "@style/Theme.Material3.DayNight.NoActionBar"
      } else {
        "@android:style/Theme.Material.Light.NoActionBar" // Fallback if app does not depend on Material 3
      }

    val configModule =
      StandaloneConfigurationModelModule(
        resourceRepositoryManager,
        androidModuleInfo,
        androidPlatform,
        moduleKey,
        moduleDependencies,
        namespace,
        environment.layoutlibContext,
        layoutlibPath,
        defaultTheme,
      )

    val configurationSettings = StandaloneConfigurationSettings(configModule, androidTarget)

    // Standalone rendering runs headlessly without the IDE ConfigurationManager.
    // Providing these defaults matches Android Studio and PreviewConfiguration.applyTo,
    // ensuring proper resolution of Material 3 themes, dynamic color tokens, and system UI settings.
    val baseConfiguration =
      Configuration.create(configurationSettings, FolderConfiguration()).apply {
        setTheme(defaultTheme)
        setWallpaper(Wallpaper.GREEN) // Default dynamic color palette (Wallpaper.kt)
        // Defaults in SystemUiPreferences.kt
        setGestureNav(true)
        setEdgeToEdge(true)
        setCutoutOverlay(FrameworkOverlay.CUTOUT_NONE)
        setFontScale(1.0f)
        // Default device ("medium_phone") without frame.
        configurationSettings.defaultDevice?.let { setDevice(it, false) }
      }

    val resolvedManifest =
      manifest
        ?: resourceApkPath?.let { StandaloneRenderModelManifest.fromApk(it) }
        ?: resourceDirs.firstNotNullOfOrNull { dir ->
          StandaloneRenderModelManifest.fromPath(dir)
            ?: File(dir).parentFile?.let { StandaloneRenderModelManifest.fromPath(it.absolutePath) }
        }

    val module =
      StandaloneRenderModelModule(
        resourceRepositoryManager,
        androidModuleInfo,
        androidPlatform,
        moduleKey,
        moduleDependencies,
        project,
        namespace,
        environment,
        resourceIdManager,
        resourceApkPath,
        resolvedManifest,
      )

    val renderService = RenderService {
      it.apply {
        disableDecorations()
        withRenderingMode(SessionParams.RenderingMode.SHRINK)
        disableSecurityManager()
      }
    }
    Disposer.register(project, renderService)

    return Renderer(project, module, renderService, baseConfiguration, moduleClassLoaderManager)
  }
}
