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

package com.android.build.gradle.internal.ide.kmp

import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import com.android.build.api.variant.impl.AndroidVersionImpl
import com.android.build.gradle.internal.SdkComponentsBuildService
import com.android.build.gradle.internal.component.KmpCreationConfig
import com.android.build.gradle.internal.dependency.VariantDependencies
import com.android.build.gradle.internal.dependency.VariantDependencies.Companion.CONFIG_NAME_CORE_LIBRARY_DESUGARING
import com.android.build.gradle.internal.fixtures.FakeSyncIssueReporter
import com.android.build.gradle.internal.scope.BuildFeatureValues
import com.android.build.gradle.internal.services.createProjectServices
import com.android.build.gradle.internal.services.createTaskCreationServices
import com.android.build.gradle.internal.tasks.factory.GlobalTaskCreationConfig
import com.android.builder.core.ComponentTypeImpl
import com.android.kotlin.multiplatform.ide.models.serialization.androidTargetKey
import com.android.repository.Revision
import com.google.common.truth.Truth.assertThat
import org.gradle.api.Project
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.testfixtures.ProjectBuilder
import org.jetbrains.kotlin.tooling.core.mutableExtrasOf
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class KotlinModelBuildingConfiguratorTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private lateinit var project: Project

  @Before
  fun setUp() {
    project = ProjectBuilder.builder().withProjectDir(temporaryFolder.newFolder()).build()
    project.configurations.create(VariantDependencies.CONFIG_NAME_LINTCHECKS)
  }

  @Test
  fun testBootClasspathIsEmptyWhenSdkNotSetupCorrectly() {
    val versionedSdkLoader = mock<SdkComponentsBuildService.VersionedSdkLoader>()
    whenever(versionedSdkLoader.sdkSetupCorrectly).thenReturn(project.provider { false })

    // Mirrors BootClasspathConfigImpl.filteredBootClasspath when SdkHandler.initTarget returns null
    // in IDE sync mode: querying .get() throws MissingValueException.
    val missingBootClasspath =
      project.objects.listProperty(RegularFile::class.java).apply {
        set(project.provider { null })
      }

    val androidTarget = setupTargetModels(versionedSdkLoader, missingBootClasspath)

    val model = androidTarget.extras[androidTargetKey]
    assertThat(model).isNotNull()
    assertThat(model!!.bootClasspathList).isEmpty()
    assertThat(model.desugaredMethodsFilesList).isEmpty()
  }

  @Test
  fun testDesugaredMethodsSkippedWhenSdkNotSetupAndCoreLibraryDesugaringEnabled() {
    project.configurations.create(CONFIG_NAME_CORE_LIBRARY_DESUGARING)
    val versionedSdkLoader = mock<SdkComponentsBuildService.VersionedSdkLoader>()
    whenever(versionedSdkLoader.sdkSetupCorrectly).thenReturn(project.provider { false })

    val missingBootClasspath = project.objects.listProperty(RegularFile::class.java).apply { set(project.provider { null }) }

    val androidTarget =
      setupTargetModels(
        versionedSdkLoader = versionedSdkLoader,
        filteredBootClasspath = missingBootClasspath,
        isCoreLibraryDesugaringEnabled = true,
      )

    val model = androidTarget.extras[androidTargetKey]
    assertThat(model).isNotNull()
    assertThat(model!!.bootClasspathList).isEmpty()
    assertThat(model.desugaredMethodsFilesList).isEmpty()
  }

  @Test
  fun testBootClasspathPopulatedWhenSdkSetupCorrectly() {
    val versionedSdkLoader = mock<SdkComponentsBuildService.VersionedSdkLoader>()
    whenever(versionedSdkLoader.sdkSetupCorrectly).thenReturn(project.provider { true })

    val androidJar = project.layout.projectDirectory.file("android.jar")
    val bootClasspath =
      project.objects.listProperty(RegularFile::class.java).apply {
        add(androidJar)
      }

    val androidTarget = setupTargetModels(versionedSdkLoader, bootClasspath)

    val model = androidTarget.extras[androidTargetKey]
    assertThat(model).isNotNull()
    assertThat(model!!.bootClasspathList.map { it.absolutePath }).containsExactly(androidJar.asFile.absolutePath)
  }

  private fun setupTargetModels(
    versionedSdkLoader: SdkComponentsBuildService.VersionedSdkLoader,
    filteredBootClasspath: Provider<List<RegularFile>>,
    isCoreLibraryDesugaringEnabled: Boolean = false,
  ): KotlinMultiplatformAndroidLibraryTarget {
    val projectServices = createProjectServices(project = project)
    val taskCreationServices = createTaskCreationServices(projectServices)
    val fakeDepConfig = project.configurations.maybeCreate("fakeDependency")

    val global = mock<GlobalTaskCreationConfig>()
    whenever(global.versionedSdkLoader).thenReturn(project.provider { versionedSdkLoader })
    whenever(global.filteredBootClasspath).thenReturn(filteredBootClasspath)
    whenever(global.buildToolsRevision).thenReturn(Revision.parseRevision("35.0.0"))
    whenever(global.resourcePrefix).thenReturn("")
    whenever(global.fakeDependency).thenReturn(fakeDepConfig)

    val mainVariant = mock<KmpCreationConfig>()
    whenever(mainVariant.global).thenReturn(global)
    whenever(mainVariant.androidDeviceTest).thenReturn(null)
    whenever(mainVariant.buildFeatures).thenReturn(mock<BuildFeatureValues>())
    whenever(mainVariant.componentType).thenReturn(ComponentTypeImpl.KMP_ANDROID)
    whenever(mainVariant.isCoreLibraryDesugaringEnabledLintCheck).thenReturn(isCoreLibraryDesugaringEnabled)
    whenever(mainVariant.minSdk).thenReturn(AndroidVersionImpl(24))
    whenever(mainVariant.services).thenReturn(taskCreationServices)
    whenever(mainVariant.withJava).thenReturn(false)

    val androidTarget = mock<KotlinMultiplatformAndroidLibraryTarget>()
    whenever(androidTarget.extras).thenReturn(mutableExtrasOf())

    KotlinModelBuildingConfigurator.setupAndroidTargetModels(
      project = project,
      mainVariant = mainVariant,
      androidTarget = androidTarget,
      projectOptions = projectServices.projectOptions,
      issueReporter = FakeSyncIssueReporter(),
    )
    return androidTarget
  }
}
