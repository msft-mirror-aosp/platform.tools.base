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

package com.android.build.api.variant.impl

import com.android.build.api.artifact.impl.ArtifactsImpl
import com.android.build.api.dsl.AgpTestSuiteInputParameters
import com.android.build.api.dsl.DefaultConfig
import com.android.build.api.dsl.ProductFlavor
import com.android.build.api.dsl.TestTaskContext
import com.android.build.api.dsl.TestedExtension
import com.android.build.api.variant.Component
import com.android.build.api.variant.InternalSources
import com.android.build.api.variant.TestSuiteSourceSet
import com.android.build.api.variant.VariantBuilder
import com.android.build.gradle.internal.api.HostJarTestSuiteSourceSet
import com.android.build.gradle.internal.api.TestApkTestSuiteSourceSet
import com.android.build.gradle.internal.component.ApplicationCreationConfig
import com.android.build.gradle.internal.component.LibraryCreationConfig
import com.android.build.gradle.internal.component.TestSuiteCreationConfig
import com.android.build.gradle.internal.component.VariantCreationConfig
import com.android.build.gradle.internal.core.dsl.LibraryVariantDslInfo
import com.android.build.gradle.internal.core.dsl.VariantDslInfo
import com.android.build.gradle.internal.coverage.JacocoOptions
import com.android.build.gradle.internal.coverage.getTestSuiteJacocoVersion
import com.android.build.gradle.internal.dsl.AgpTestSuiteImpl
import com.android.build.gradle.internal.dsl.BackupAgpTestSuiteImpl
import com.android.build.gradle.internal.dsl.TestSuiteHostJarSpecImpl
import com.android.build.gradle.internal.fixtures.FakeProviderFactory
import com.android.build.gradle.internal.fixtures.ProjectFactory
import com.android.build.gradle.internal.manifest.ManifestData
import com.android.build.gradle.internal.manifest.ManifestDataProvider
import com.android.build.gradle.internal.scope.InternalArtifactType
import com.android.build.gradle.internal.scope.MutableTaskContainer
import com.android.build.gradle.internal.services.BuiltInKaptSupportMode
import com.android.build.gradle.internal.services.TaskCreationServices
import com.android.build.gradle.internal.services.VariantServices
import com.android.build.gradle.internal.services.createDslServices
import com.android.build.gradle.internal.services.createProjectServices
import com.android.build.gradle.internal.services.createTaskCreationServices
import com.android.build.gradle.internal.services.createVariantPropertiesApiServices
import com.android.build.gradle.internal.tasks.factory.GlobalTaskCreationConfig
import com.android.build.gradle.internal.testsuites.impl.JUnitEngineSpecForVariantBuilder
import com.android.build.gradle.internal.testsuites.impl.JavaCompileCreationConfigForTestSuite
import com.android.build.gradle.internal.testsuites.impl.TestSuiteApkCreationConfig
import com.android.build.gradle.internal.testsuites.impl.TestSuiteBuilderImpl
import com.android.build.gradle.internal.testsuites.impl.TestSuiteHostJarCreationConfig
import com.android.build.gradle.internal.testsuites.impl.TestSuiteHostJarSources
import com.android.build.gradle.internal.testsuites.impl.TestSuiteSources
import com.android.build.gradle.internal.testsuites.impl.TestSuiteTargetBuilderImpl
import com.android.build.gradle.internal.variant.VariantComponentInfo
import com.android.build.gradle.options.BooleanOption
import com.android.build.gradle.options.ProjectOptions
import com.android.builder.core.ComponentTypeImpl
import com.android.builder.errors.IssueReporter
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.api.plugins.ExtensionContainer
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.testing.Test as GradleTest
import org.gradle.testing.jacoco.plugins.JacocoPluginExtension
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.Mockito.withSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever

class TestSuiteImplTest {

  @Test
  fun testAndroidResourcesIncluded() {
    val dslServices = createDslServices()
    val variantServices = createVariantPropertiesApiServices()
    val junitEngineSpec = mock(JUnitEngineSpecForVariantBuilder::class.java)
    val mapProp = variantServices.mapPropertyOf(String::class.java, String::class.java, emptyMap())
    `when`(junitEngineSpec.inputProperties).thenReturn(mapProp)

    val testedVariantComponent =
      mock(VariantComponentInfo::class.java) as VariantComponentInfo<VariantBuilder, VariantDslInfo, VariantCreationConfig>
    val global = mock(GlobalTaskCreationConfig::class.java)
    val services = mock(TaskCreationServices::class.java)
    val artifacts = mock(ArtifactsImpl::class.java)
    val defaultConfig = mock(DefaultConfig::class.java)

    fun createTestSuiteImpl(suite: AgpTestSuiteImpl): TestSuiteImpl {
      val testSuiteBuilder = mock(TestSuiteBuilderImpl::class.java)
      `when`(testSuiteBuilder.name).thenReturn(suite.name)
      `when`(testSuiteBuilder.testSuite).thenReturn(suite)
      `when`(testSuiteBuilder.junitEngineSpec).thenReturn(junitEngineSpec)
      return TestSuiteImpl(
        testSuiteBuilder = testSuiteBuilder,
        sourceContainers = emptyList(),
        testedVariantComponent = testedVariantComponent,
        global = global,
        variantServices = variantServices,
        services = services,
        artifacts = artifacts,
        defaultConfig = defaultConfig,
        manifestDataProviderBuilder = { mock(ManifestDataProvider::class.java) },
      )
    }

    // When no TestSuiteHostJarSpecImpl container exists, TestSuiteImpl.androidResourcesIncluded falls back to
    // AgpTestSuiteImpl.androidResourcesIncluded.
    val suiteWithDefaultTrue = dslServices.newInstance(AgpTestSuiteImpl::class.java, "screenshot", dslServices, true)
    assertThat(createTestSuiteImpl(suiteWithDefaultTrue).androidResourcesIncluded).isTrue()

    val customSuite = dslServices.newInstance(AgpTestSuiteImpl::class.java, "unit", dslServices, false)
    assertThat(createTestSuiteImpl(customSuite).androidResourcesIncluded).isFalse()

    // Initial hostJar {} seeds enableAndroidResources from AgpTestSuiteImpl.androidResourcesIncluded (false).
    customSuite.hostJar {}
    val hostJarSpec = customSuite.getSourceContainers().filterIsInstance<TestSuiteHostJarSpecImpl>().single()
    assertThat(hostJarSpec.enableAndroidResources).isFalse()
    assertThat(createTestSuiteImpl(customSuite).androidResourcesIncluded).isFalse()

    // Configuring enableAndroidResources = true and then invoking a second hostJar {} block preserves enableAndroidResources == true.
    customSuite.hostJar { enableAndroidResources = true }
    customSuite.hostJar {}
    assertThat(hostJarSpec.enableAndroidResources).isTrue()
    assertThat(createTestSuiteImpl(customSuite).androidResourcesIncluded).isTrue()
  }

  @Test
  fun testInstrumentationRunnerFromManifest() {
    val testSuiteBuilder = mock(TestSuiteBuilderImpl::class.java)
    val agpTestSuite = mock(AgpTestSuiteImpl::class.java)
    val junitEngineSpec = mock(JUnitEngineSpecForVariantBuilder::class.java)
    `when`(testSuiteBuilder.testSuite).thenReturn(agpTestSuite)
    `when`(agpTestSuite.requiresUpdateTask).thenReturn(false)
    `when`(testSuiteBuilder.junitEngineSpec).thenReturn(junitEngineSpec)

    val variantServices = createVariantPropertiesApiServices()
    val mapProp = variantServices.mapPropertyOf(String::class.java, String::class.java, emptyMap())
    `when`(junitEngineSpec.inputProperties).thenReturn(mapProp)

    val testedVariantComponent =
      mock(VariantComponentInfo::class.java) as VariantComponentInfo<VariantBuilder, VariantDslInfo, VariantCreationConfig>
    val global = mock(GlobalTaskCreationConfig::class.java)
    val services = mock(TaskCreationServices::class.java)
    val artifacts = mock(ArtifactsImpl::class.java)
    val defaultConfig = mock(DefaultConfig::class.java)

    val manifestData = ManifestData(instrumentationRunner = "com.example.custom.CustomRunner")
    val manifestDataProvider = mock(ManifestDataProvider::class.java)
    `when`(manifestDataProvider.manifestData).thenReturn(variantServices.provider { manifestData })

    val testSuiteImpl =
      TestSuiteImpl(
        testSuiteBuilder = testSuiteBuilder,
        sourceContainers = emptyList(),
        testedVariantComponent = testedVariantComponent,
        global = global,
        variantServices = variantServices,
        services = services,
        artifacts = artifacts,
        defaultConfig = defaultConfig,
        manifestDataProviderBuilder = { manifestDataProvider },
      )

    val testApkSource = mock(TestSuiteSourceSet.TestApk::class.java)
    `when`(testApkSource.manifestFile).thenReturn(File("fake/path/AndroidManifest.xml"))

    val runnerProvider = testSuiteImpl.instrumentationRunner(testApkSource)
    assertThat(runnerProvider.get()).isEqualTo("com.example.custom.CustomRunner")
  }

  @Test
  fun testInstrumentationRunnerFallbackWhenManifestEmpty() {
    val testSuiteBuilder = mock(TestSuiteBuilderImpl::class.java)
    val agpTestSuite = mock(AgpTestSuiteImpl::class.java)
    val junitEngineSpec = mock(JUnitEngineSpecForVariantBuilder::class.java)
    `when`(testSuiteBuilder.testSuite).thenReturn(agpTestSuite)
    `when`(agpTestSuite.requiresUpdateTask).thenReturn(false)
    `when`(testSuiteBuilder.junitEngineSpec).thenReturn(junitEngineSpec)

    val variantServices = createVariantPropertiesApiServices()
    val mapProp = variantServices.mapPropertyOf(String::class.java, String::class.java, emptyMap())
    `when`(junitEngineSpec.inputProperties).thenReturn(mapProp)

    val testedVariantComponent =
      mock(VariantComponentInfo::class.java) as VariantComponentInfo<VariantBuilder, VariantDslInfo, VariantCreationConfig>
    val global = mock(GlobalTaskCreationConfig::class.java)
    val services = mock(TaskCreationServices::class.java)
    val artifacts = mock(ArtifactsImpl::class.java)
    val defaultConfig = mock(DefaultConfig::class.java)

    val manifestData = ManifestData(instrumentationRunner = null)
    val manifestDataProvider = mock(ManifestDataProvider::class.java)
    `when`(manifestDataProvider.manifestData).thenReturn(variantServices.provider { manifestData })

    val testSuiteImpl =
      TestSuiteImpl(
        testSuiteBuilder = testSuiteBuilder,
        sourceContainers = emptyList(),
        testedVariantComponent = testedVariantComponent,
        global = global,
        variantServices = variantServices,
        services = services,
        artifacts = artifacts,
        defaultConfig = defaultConfig,
        manifestDataProviderBuilder = { manifestDataProvider },
      )

    val testApkSource = mock(TestSuiteSourceSet.TestApk::class.java)
    `when`(testApkSource.manifestFile).thenReturn(File("fake/path/AndroidManifest.xml"))

    val runnerProvider = testSuiteImpl.instrumentationRunner(testApkSource)
    assertThat(runnerProvider.get()).isEqualTo("androidx.test.runner.AndroidJUnitRunner")
  }

  @Test
  fun testInstrumentationRunnerForBackupTestSuite() {
    val testSuiteBuilder = mock(TestSuiteBuilderImpl::class.java)
    val backupAgpTestSuite = mock(BackupAgpTestSuiteImpl::class.java)
    val junitEngineSpec = mock(JUnitEngineSpecForVariantBuilder::class.java)
    `when`(testSuiteBuilder.testSuite).thenReturn(backupAgpTestSuite)
    `when`(backupAgpTestSuite.requiresUpdateTask).thenReturn(false)
    `when`(testSuiteBuilder.junitEngineSpec).thenReturn(junitEngineSpec)

    val variantServices = createVariantPropertiesApiServices()
    val mapProp = variantServices.mapPropertyOf(String::class.java, String::class.java, emptyMap())
    `when`(junitEngineSpec.inputProperties).thenReturn(mapProp)

    val testedVariantComponent =
      mock(VariantComponentInfo::class.java) as VariantComponentInfo<VariantBuilder, VariantDslInfo, VariantCreationConfig>
    val global = mock(GlobalTaskCreationConfig::class.java)
    val services = mock(TaskCreationServices::class.java)
    val artifacts = mock(ArtifactsImpl::class.java)
    val defaultConfig = mock(DefaultConfig::class.java)

    val manifestData = ManifestData(instrumentationRunner = null)
    val manifestDataProvider = mock(ManifestDataProvider::class.java)
    `when`(manifestDataProvider.manifestData).thenReturn(variantServices.provider { manifestData })

    val testSuiteImpl =
      TestSuiteImpl(
        testSuiteBuilder = testSuiteBuilder,
        sourceContainers = emptyList(),
        testedVariantComponent = testedVariantComponent,
        global = global,
        variantServices = variantServices,
        services = services,
        artifacts = artifacts,
        defaultConfig = defaultConfig,
        manifestDataProviderBuilder = { manifestDataProvider },
      )

    val testApkSource = mock(TestSuiteSourceSet.TestApk::class.java)
    `when`(testApkSource.manifestFile).thenReturn(File("fake/path/AndroidManifest.xml"))

    val runnerProvider = testSuiteImpl.instrumentationRunner(testApkSource)
    assertThat(runnerProvider.get()).isEqualTo("androidx.test.backup.BackupRestoreTestRunner")
  }

  private fun libraryInstrumentationRunner(defaultRunner: String?, flavorRunners: List<String?> = emptyList()): String {
    val testSuiteBuilder = mock(TestSuiteBuilderImpl::class.java)
    val agpTestSuite = mock(AgpTestSuiteImpl::class.java)
    val junitEngineSpec = mock(JUnitEngineSpecForVariantBuilder::class.java)
    `when`(testSuiteBuilder.testSuite).thenReturn(agpTestSuite)
    `when`(agpTestSuite.requiresUpdateTask).thenReturn(false)
    `when`(testSuiteBuilder.junitEngineSpec).thenReturn(junitEngineSpec)

    val variantServices = createVariantPropertiesApiServices()
    val mapProp = variantServices.mapPropertyOf(String::class.java, String::class.java, emptyMap())
    `when`(junitEngineSpec.inputProperties).thenReturn(mapProp)

    val libraryDslInfo = mock(LibraryVariantDslInfo::class.java)
    val flavors = flavorRunners.map { runner ->
      mock(ProductFlavor::class.java).also { `when`(it.testInstrumentationRunner).thenReturn(runner) }
    }
    `when`(libraryDslInfo.productFlavorList).thenReturn(flavors)

    val libraryVariant = mock(LibraryCreationConfig::class.java)
    val testedVariantComponent =
      mock(VariantComponentInfo::class.java) as VariantComponentInfo<VariantBuilder, VariantDslInfo, VariantCreationConfig>
    `when`(testedVariantComponent.variantDslInfo).thenReturn(libraryDslInfo)
    `when`(testedVariantComponent.variant).thenReturn(libraryVariant)

    val defaultConfig = mock(DefaultConfig::class.java)
    `when`(defaultConfig.testInstrumentationRunner).thenReturn(defaultRunner)

    val manifestDataProvider = mock(ManifestDataProvider::class.java)
    `when`(manifestDataProvider.manifestData).thenReturn(variantServices.provider { ManifestData(instrumentationRunner = null) })

    val testSuiteImpl =
      TestSuiteImpl(
        testSuiteBuilder = testSuiteBuilder,
        sourceContainers = emptyList(),
        testedVariantComponent = testedVariantComponent,
        global = mock(GlobalTaskCreationConfig::class.java),
        variantServices = variantServices,
        services = mock(TaskCreationServices::class.java),
        artifacts = mock(ArtifactsImpl::class.java),
        defaultConfig = defaultConfig,
        manifestDataProviderBuilder = { manifestDataProvider },
      )

    val testApkSource = mock(TestSuiteSourceSet.TestApk::class.java)
    `when`(testApkSource.manifestFile).thenReturn(File("fake/path/AndroidManifest.xml"))
    return testSuiteImpl.instrumentationRunner(testApkSource).get()
  }

  @Test
  fun testInstrumentationRunnerFromLibraryDefaultConfig() {
    assertThat(libraryInstrumentationRunner(defaultRunner = "com.example.lib.CustomRunner")).isEqualTo("com.example.lib.CustomRunner")
  }

  @Test
  fun testInstrumentationRunnerFromLibraryFlavorOverridesDefaultConfig() {
    assertThat(
        libraryInstrumentationRunner(
          defaultRunner = "com.example.lib.DefaultRunner",
          flavorRunners = listOf("com.example.lib.FlavorRunner"),
        )
      )
      .isEqualTo("com.example.lib.FlavorRunner")
  }

  @Test
  fun testInstrumentationRunnerDefaultForLibraryWhenUnconfigured() {
    assertThat(libraryInstrumentationRunner(defaultRunner = null)).isEqualTo("androidx.test.runner.AndroidJUnitRunner")
  }

  @Test
  fun testTestSuiteApkCreationConfigComponentType() {
    val testSuite = mock(TestSuiteCreationConfig::class.java)
    val testedVariant = mock(ApplicationCreationConfig::class.java)
    `when`(testSuite.testedVariant).thenReturn(testedVariant)
    val sourceContainer = mock(TestSuiteSourceContainer::class.java)

    val creationConfig = TestSuiteApkCreationConfig(testSuite, sourceContainer)
    assertThat(creationConfig.componentType).isEqualTo(ComponentTypeImpl.TEST_APK)
  }

  @Test
  fun testTestSuiteApkCreationConfigBuiltInKotlinAndKapt() {
    val testSuite = mock(TestSuiteCreationConfig::class.java)
    val testedVariant = mock(ApplicationCreationConfig::class.java)
    `when`(testSuite.testedVariant).thenReturn(testedVariant)

    val sourceContainer = mock(TestSuiteSourceContainer::class.java)
    val sourceContainerArtifacts = mock(ArtifactsImpl::class.java)
    `when`(sourceContainer.artifacts).thenReturn(sourceContainerArtifacts)

    @Suppress("UNCHECKED_CAST") val suiteKotlincDir = mock(Provider::class.java) as Provider<Directory>
    @Suppress("UNCHECKED_CAST") val mainKotlincDir = mock(Provider::class.java) as Provider<Directory>
    @Suppress("UNCHECKED_CAST") val mainKaptClassesDir = mock(Provider::class.java) as Provider<Directory>

    `when`(sourceContainerArtifacts.get(InternalArtifactType.BUILT_IN_KOTLINC)).thenReturn(suiteKotlincDir)
    `when`(testedVariant.getBuiltInKotlincOutput()).thenReturn(mainKotlincDir)
    `when`(testedVariant.useBuiltInKotlinSupport).thenReturn(true)
    `when`(testedVariant.builtInKaptSupportMode).thenReturn(BuiltInKaptSupportMode.Supported.BuiltInKaptPluginApplied)
    `when`(testedVariant.useBuiltInKaptSupport).thenReturn(true)
    `when`(testedVariant.getBuiltInKaptArtifact(InternalArtifactType.BUILT_IN_KAPT_CLASSES_DIR)).thenReturn(mainKaptClassesDir)

    val creationConfig = TestSuiteApkCreationConfig(testSuite, sourceContainer)

    // Resolves BUILT_IN_KOTLINC from the test suite's own sourceContainer.artifacts rather than testedVariant
    assertThat(creationConfig.getBuiltInKotlincOutput()).isSameInstanceAs(suiteKotlincDir)

    // Built-in Kapt is disabled on test suites even if enabled on testedVariant
    assertThat(creationConfig.builtInKaptSupportMode).isEqualTo(BuiltInKaptSupportMode.NotSupported)
    assertThat(creationConfig.useBuiltInKaptSupport).isFalse()
    assertThat(creationConfig.getBuiltInKaptArtifact(InternalArtifactType.BUILT_IN_KAPT_CLASSES_DIR)).isNull()

    // When built-in Kotlin support is false, getBuiltInKotlincOutput() returns null
    `when`(testedVariant.useBuiltInKotlinSupport).thenReturn(false)
    assertThat(creationConfig.getBuiltInKotlincOutput()).isNull()
  }

  @Test
  fun testTestSuiteHostJarCreationConfigBuiltInKotlinAndKapt() {
    val testSuite = mock(TestSuiteCreationConfig::class.java)
    val testedVariant = mock(ApplicationCreationConfig::class.java, withSettings().extraInterfaces(Component::class.java))
    `when`(testSuite.testedVariant).thenReturn(testedVariant)

    val sourceContainer = mock(TestSuiteSourceContainer::class.java)
    val sourceContainerArtifacts = mock(ArtifactsImpl::class.java)
    `when`(sourceContainer.artifacts).thenReturn(sourceContainerArtifacts)

    @Suppress("UNCHECKED_CAST") val suiteKotlincDir = mock(Provider::class.java) as Provider<Directory>
    @Suppress("UNCHECKED_CAST") val mainKotlincDir = mock(Provider::class.java) as Provider<Directory>
    @Suppress("UNCHECKED_CAST") val mainKaptClassesDir = mock(Provider::class.java) as Provider<Directory>

    `when`(sourceContainerArtifacts.get(InternalArtifactType.BUILT_IN_KOTLINC)).thenReturn(suiteKotlincDir)
    `when`(testedVariant.getBuiltInKotlincOutput()).thenReturn(mainKotlincDir)
    `when`(testedVariant.useBuiltInKotlinSupport).thenReturn(true)
    `when`(testedVariant.builtInKaptSupportMode).thenReturn(BuiltInKaptSupportMode.Supported.BuiltInKaptPluginApplied)
    `when`(testedVariant.useBuiltInKaptSupport).thenReturn(true)
    `when`(testedVariant.getBuiltInKaptArtifact(InternalArtifactType.BUILT_IN_KAPT_CLASSES_DIR)).thenReturn(mainKaptClassesDir)

    val creationConfig = TestSuiteHostJarCreationConfig(testSuite, sourceContainer)

    // Resolves BUILT_IN_KOTLINC from the test suite's own sourceContainer.artifacts rather than testedVariant
    assertThat(creationConfig.getBuiltInKotlincOutput()).isSameInstanceAs(suiteKotlincDir)

    // Built-in Kapt is disabled on test suites even if enabled on testedVariant
    assertThat(creationConfig.builtInKaptSupportMode).isEqualTo(BuiltInKaptSupportMode.NotSupported)
    assertThat(creationConfig.useBuiltInKaptSupport).isFalse()
    assertThat(creationConfig.getBuiltInKaptArtifact(InternalArtifactType.BUILT_IN_KAPT_CLASSES_DIR)).isNull()

    // When built-in Kotlin support is false, getBuiltInKotlincOutput() returns null
    `when`(testedVariant.useBuiltInKotlinSupport).thenReturn(false)
    assertThat(creationConfig.getBuiltInKotlincOutput()).isNull()
  }

  @Test
  fun testTestSuiteSourcesDelegation() {
    val delegate = mock(InternalSources::class.java)
    val sourceContainer = mock(TestSuiteSourceContainer::class.java)
    val sourceSet = mock(TestApkTestSuiteSourceSet::class.java)
    `when`(sourceContainer.source).thenReturn(sourceSet)

    val mockJava = mock(FlatSourceDirectoriesImpl::class.java)
    val mockKotlin = mock(FlatSourceDirectoriesImpl::class.java)
    val mockResources = mock(FlatSourceDirectoriesImpl::class.java)
    val mockRes = mock(LayeredSourceDirectoriesImpl::class.java)
    `when`(sourceSet.java).thenReturn(mockJava)
    `when`(sourceSet.kotlin).thenReturn(mockKotlin)
    `when`(sourceSet.resources).thenReturn(mockResources)
    `when`(sourceSet.res).thenReturn(mockRes)

    val testSuiteSources = TestSuiteSources(delegate, sourceContainer)

    assertThat(testSuiteSources.java).isSameInstanceAs(mockJava)
    assertThat(testSuiteSources.kotlin).isSameInstanceAs(mockKotlin)
    assertThat(testSuiteSources.resources).isSameInstanceAs(mockResources)
    assertThat(testSuiteSources.res).isSameInstanceAs(mockRes)
  }

  @Test
  fun testCodeCoverageEnabled() {
    val testSuiteBuilder = mock(TestSuiteBuilderImpl::class.java)
    val agpTestSuite = mock(AgpTestSuiteImpl::class.java)
    val junitEngineSpec = mock(JUnitEngineSpecForVariantBuilder::class.java)
    `when`(testSuiteBuilder.testSuite).thenReturn(agpTestSuite)
    `when`(agpTestSuite.requiresUpdateTask).thenReturn(false)
    `when`(testSuiteBuilder.junitEngineSpec).thenReturn(junitEngineSpec)
    `when`(testSuiteBuilder._enableCodeCoverage).thenReturn(true)

    val testedVariantComponent =
      mock(VariantComponentInfo::class.java) as VariantComponentInfo<VariantBuilder, VariantDslInfo, VariantCreationConfig>
    val global = mock(GlobalTaskCreationConfig::class.java)
    val variantServices = mock(VariantServices::class.java)
    val mapProperty = mock(MapProperty::class.java) as MapProperty<String, String>
    `when`(variantServices.mapPropertyOf(String::class.java, String::class.java, mapOf())).thenReturn(mapProperty)
    val booleanProvider = mock(Provider::class.java) as Provider<Boolean>
    `when`(booleanProvider.get()).thenReturn(false)
    `when`(variantServices.provider<Boolean>(any())).thenReturn(booleanProvider)
    val services = mock(TaskCreationServices::class.java)
    val artifacts = mock(ArtifactsImpl::class.java)
    val defaultConfig = mock(DefaultConfig::class.java)

    val testSuiteImpl =
      TestSuiteImpl(
        testSuiteBuilder = testSuiteBuilder,
        sourceContainers = emptyList(),
        testedVariantComponent = testedVariantComponent,
        global = global,
        variantServices = variantServices,
        services = services,
        artifacts = artifacts,
        defaultConfig = defaultConfig,
        manifestDataProviderBuilder = { mock(ManifestDataProvider::class.java) },
      )

    assertEquals(true, testSuiteImpl.codeCoverageEnabled)
  }

  @Test
  fun testTestSuiteHostJarCreationConfigAndroidResources() {
    val testSuite = mock(TestSuiteCreationConfig::class.java)
    val testedVariant = mock(ApplicationCreationConfig::class.java, withSettings().extraInterfaces(Component::class.java))
    `when`(testSuite.testedVariant).thenReturn(testedVariant)

    val buildFeatures = mock(com.android.build.gradle.internal.scope.BuildFeatureValues::class.java)
    `when`(testedVariant.buildFeatures).thenReturn(buildFeatures)
    `when`(buildFeatures.androidResources).thenReturn(true)
    `when`(testedVariant.componentType).thenReturn(ComponentTypeImpl.BASE_APK)

    val baseResConfig = mock(com.android.build.gradle.internal.component.features.AndroidResourcesCreationConfig::class.java)
    `when`(testedVariant.androidResourcesCreationConfig).thenReturn(baseResConfig)

    val sourceContainer = mock(TestSuiteSourceContainer::class.java)
    val sourceContainerArtifacts = mock(ArtifactsImpl::class.java)
    `when`(sourceContainer.artifacts).thenReturn(sourceContainerArtifacts)

    @Suppress("UNCHECKED_CAST") val suiteRClassJar = mock(Provider::class.java) as Provider<org.gradle.api.file.RegularFile>
    `when`(sourceContainerArtifacts.get(InternalArtifactType.COMPILE_AND_RUNTIME_R_CLASS_JAR)).thenReturn(suiteRClassJar)

    `when`(testSuite.androidResourcesIncluded).thenReturn(true)
    val creationConfigWithRes = TestSuiteHostJarCreationConfig(testSuite, sourceContainer)
    assertThat(creationConfigWithRes.androidResourcesCreationConfig?.compiledRClassArtifact).isSameInstanceAs(suiteRClassJar)

    `when`(testSuite.androidResourcesIncluded).thenReturn(false)
    val creationConfigWithoutRes = TestSuiteHostJarCreationConfig(testSuite, sourceContainer)
    assertThat(creationConfigWithoutRes.androidResourcesCreationConfig).isSameInstanceAs(baseResConfig)
  }

  @Test
  fun testTestSuiteHostJarSourcesManifest() {
    val delegate = mock(InternalSources::class.java)
    val sourceContainer = mock(TestSuiteSourceContainer::class.java)
    val sourceSet = mock(HostJarTestSuiteSourceSet::class.java)
    `when`(sourceContainer.source).thenReturn(sourceSet)
    `when`(sourceContainer.project).thenReturn(ProjectFactory.project)

    val variantServices = createVariantPropertiesApiServices()
    val testedMainManifest = File("main/AndroidManifest.xml")
    val testedOverlay = File("debug/AndroidManifest.xml")
    `when`(delegate.manifestFile).thenReturn(testedMainManifest)
    `when`(delegate.manifestOverlayFiles).thenReturn(variantServices.provider { listOf(testedOverlay) })

    val suiteManifest = File("suite/AndroidManifest.xml")
    `when`(sourceSet.manifestFileCandidate).thenReturn(suiteManifest)

    val hostJarSources = TestSuiteHostJarSources(delegate, sourceContainer)
    assertThat(hostJarSources.manifestFile).isEqualTo(suiteManifest)
    assertThat(hostJarSources.manifestOverlayFiles.get()).isEmpty()
  }

  @Test
  fun testJavaCompileCreationConfigForTestSuiteBuiltInKotlincOutput() {
    val testSuite = mock(TestSuiteCreationConfig::class.java)
    val testedVariant = mock(ApplicationCreationConfig::class.java, withSettings().extraInterfaces(Component::class.java))
    `when`(testSuite.testedVariant).thenReturn(testedVariant)

    val sourceContainer = mock(TestSuiteSourceContainer::class.java)
    val sourceContainerArtifacts = mock(ArtifactsImpl::class.java)
    `when`(sourceContainer.artifacts).thenReturn(sourceContainerArtifacts)

    @Suppress("UNCHECKED_CAST") val suiteKotlincDir = mock(Provider::class.java) as Provider<Directory>
    `when`(sourceContainerArtifacts.get(InternalArtifactType.BUILT_IN_KOTLINC)).thenReturn(suiteKotlincDir)
    `when`(testedVariant.useBuiltInKotlinSupport).thenReturn(true)

    val sourceSet = mock(HostJarTestSuiteSourceSet::class.java)
    val services = mock(TaskCreationServices::class.java)
    val taskContainer = mock(MutableTaskContainer::class.java)
    val javaCompileConfig = JavaCompileCreationConfigForTestSuite(sourceContainer, sourceSet, testedVariant, services, taskContainer)

    assertThat(javaCompileConfig.builtInKotlincOutput).isNull()

    val hostJarConfig = TestSuiteHostJarCreationConfig(testSuite, sourceContainer)
    `when`(sourceContainer.creationConfig).thenReturn(hostJarConfig)
    assertThat(javaCompileConfig.builtInKotlincOutput).isSameInstanceAs(suiteKotlincDir)

    `when`(testedVariant.useBuiltInKotlinSupport).thenReturn(false)
    assertThat(javaCompileConfig.builtInKotlincOutput).isNull()
  }

  @Test
  fun testInstrumentationRunnerPrefersEngineInputPropertyOverDefault() {
    val testSuiteBuilder = mock(TestSuiteBuilderImpl::class.java)
    val agpTestSuite = mock(AgpTestSuiteImpl::class.java)
    val junitEngineSpec = mock(JUnitEngineSpecForVariantBuilder::class.java)
    `when`(testSuiteBuilder.testSuite).thenReturn(agpTestSuite)
    `when`(agpTestSuite.requiresUpdateTask).thenReturn(false)
    `when`(testSuiteBuilder.junitEngineSpec).thenReturn(junitEngineSpec)

    val variantServices = createVariantPropertiesApiServices()
    val mapProp =
      variantServices.mapPropertyOf(
        String::class.java,
        String::class.java,
        mapOf("android-test.instrumentation-runner-class" to "com.example.SuiteRunner"),
      )
    `when`(junitEngineSpec.inputProperties).thenReturn(mapProp)

    val testedVariantComponent =
      mock(VariantComponentInfo::class.java) as VariantComponentInfo<VariantBuilder, VariantDslInfo, VariantCreationConfig>
    val manifestDataProvider = mock(ManifestDataProvider::class.java)
    `when`(manifestDataProvider.manifestData).thenReturn(variantServices.provider { ManifestData(instrumentationRunner = null) })

    val testSuiteImpl =
      TestSuiteImpl(
        testSuiteBuilder = testSuiteBuilder,
        sourceContainers = emptyList(),
        testedVariantComponent = testedVariantComponent,
        global = mock(GlobalTaskCreationConfig::class.java),
        variantServices = variantServices,
        services = mock(TaskCreationServices::class.java),
        artifacts = mock(ArtifactsImpl::class.java),
        defaultConfig = mock(DefaultConfig::class.java),
        manifestDataProviderBuilder = { manifestDataProvider },
      )

    val testApkSource = mock(TestSuiteSourceSet.TestApk::class.java)
    `when`(testApkSource.manifestFile).thenReturn(File("fake/path/AndroidManifest.xml"))

    assertThat(testSuiteImpl.instrumentationRunner(testApkSource).get()).isEqualTo("com.example.SuiteRunner")
  }

  @Test
  fun testLibrarySuiteInstrumentsItsOwnTestPackage() {
    val variantServices = createVariantPropertiesApiServices()

    fun createLibrarySuite(inputProperties: Map<String, String>): TestSuiteImpl {
      val testSuiteBuilder = mock(TestSuiteBuilderImpl::class.java)
      val agpTestSuite = mock(AgpTestSuiteImpl::class.java)
      val junitEngineSpec = mock(JUnitEngineSpecForVariantBuilder::class.java)
      `when`(testSuiteBuilder.testSuite).thenReturn(agpTestSuite)
      `when`(agpTestSuite.requiresUpdateTask).thenReturn(false)
      `when`(testSuiteBuilder.junitEngineSpec).thenReturn(junitEngineSpec)
      `when`(junitEngineSpec.inputProperties)
        .thenReturn(variantServices.mapPropertyOf(String::class.java, String::class.java, inputProperties))

      val library = mock(VariantCreationConfig::class.java)
      `when`(library.componentType).thenReturn(ComponentTypeImpl.LIBRARY)
      `when`(library.applicationId).thenReturn(variantServices.provider { "com.example.lib" })
      @Suppress("UNCHECKED_CAST")
      val testedVariantComponent =
        mock(VariantComponentInfo::class.java) as VariantComponentInfo<VariantBuilder, VariantDslInfo, VariantCreationConfig>
      `when`(testedVariantComponent.variant).thenReturn(library)

      return TestSuiteImpl(
        testSuiteBuilder = testSuiteBuilder,
        sourceContainers = emptyList(),
        testedVariantComponent = testedVariantComponent,
        global = mock(GlobalTaskCreationConfig::class.java),
        variantServices = variantServices,
        services = mock(TaskCreationServices::class.java),
        artifacts = mock(ArtifactsImpl::class.java),
        defaultConfig = mock(DefaultConfig::class.java),
        manifestDataProviderBuilder = { mock(ManifestDataProvider::class.java) },
      )
    }

    val defaultSuite = createLibrarySuite(mapOf("android-test.test-package-id" to ""))
    assertThat(defaultSuite.testApplicationId.get()).isEqualTo("com.example.lib.test")
    assertThat(defaultSuite.instrumentationTargetPackageId.get()).isEqualTo("com.example.lib.test")

    val customSuite = createLibrarySuite(mapOf("android-test.test-package-id" to "com.custom.test"))
    assertThat(customSuite.testApplicationId.get()).isEqualTo("com.custom.test")
    assertThat(customSuite.instrumentationTargetPackageId.get()).isEqualTo("com.custom.test")
  }

  @Test
  fun testTargetDevicesIgnoredOnHostOnlySuite() {
    val variantServices = createVariantPropertiesApiServices()

    fun createSuite(inputs: Set<AgpTestSuiteInputParameters>): TestSuiteImpl {
      val testSuiteBuilder = mock(TestSuiteBuilderImpl::class.java)
      val agpTestSuite = mock(AgpTestSuiteImpl::class.java)
      val junitEngineSpec = mock(JUnitEngineSpecForVariantBuilder::class.java)
      val targetBuilder = mock(TestSuiteTargetBuilderImpl::class.java)
      `when`(testSuiteBuilder.name).thenReturn("mySuite")
      `when`(testSuiteBuilder.testSuite).thenReturn(agpTestSuite)
      `when`(agpTestSuite.requiresUpdateTask).thenReturn(false)
      `when`(testSuiteBuilder.junitEngineSpec).thenReturn(junitEngineSpec)
      `when`(junitEngineSpec.inputs).thenReturn(inputs.toMutableList())
      `when`(junitEngineSpec.inputProperties).thenReturn(variantServices.mapPropertyOf(String::class.java, String::class.java, emptyMap()))

      `when`(targetBuilder.name).thenReturn("t1")
      `when`(targetBuilder.enable).thenReturn(true)
      `when`(targetBuilder.targetDevices).thenReturn(mutableListOf("pixel6"))
      `when`(targetBuilder.uniqueName()).thenReturn("pixel6T1")
      `when`(testSuiteBuilder.targets).thenReturn(mapOf("t1" to targetBuilder))

      val testedVariant = mock(VariantCreationConfig::class.java)
      `when`(testedVariant.name).thenReturn("debug")
      @Suppress("UNCHECKED_CAST")
      val testedVariantComponent =
        mock(VariantComponentInfo::class.java) as VariantComponentInfo<VariantBuilder, VariantDslInfo, VariantCreationConfig>
      `when`(testedVariantComponent.variant).thenReturn(testedVariant)

      return TestSuiteImpl(
        testSuiteBuilder = testSuiteBuilder,
        sourceContainers = emptyList(),
        testedVariantComponent = testedVariantComponent,
        global = mock(GlobalTaskCreationConfig::class.java),
        variantServices = variantServices,
        services = mock(TaskCreationServices::class.java),
        artifacts = mock(ArtifactsImpl::class.java),
        defaultConfig = mock(DefaultConfig::class.java),
        manifestDataProviderBuilder = { mock(ManifestDataProvider::class.java) },
      )
    }

    val hostSuite = createSuite(setOf(AgpTestSuiteInputParameters.TEST_CLASSES))
    val hostTarget = hostSuite.targets.getValue("t1")
    assertThat(hostTarget.targetDevices).isEmpty()
    assertThat(hostTarget.uniqueName).isEqualTo("t1")
    assertThat(hostTarget.testTaskName).isEqualTo("testDebugMySuiteT1TestSuite")

    val deviceSuite = createSuite(setOf(AgpTestSuiteInputParameters.TEST_APKS))
    val deviceTarget = deviceSuite.targets.getValue("t1")
    assertThat(deviceTarget.targetDevices).containsExactly("pixel6")
    assertThat(deviceTarget.uniqueName).isEqualTo("pixel6T1")
    assertThat(deviceTarget.testTaskName).isEqualTo("testDebugMySuitePixel6T1TestSuite")
  }

  @Test
  fun testTargetConfigureTestTasksScopesToMatchingTarget() {
    val recorded = mutableListOf<String>()
    val dslServices = createDslServices()
    val suite = dslServices.newInstance(AgpTestSuiteImpl::class.java, "mySuite", dslServices, false)

    suite.apply {
      targets.apply {
        create("t1") { it.configureTestTasks { ctx -> recorded.add("stale-t1:${ctx.targetName}") } }
        remove(getByName("t1"))
        create("t1").apply { configureTestTasks { ctx -> recorded.add("t1:${ctx.targetName}") } }
        register("t2") { it.configureTestTasks { ctx -> recorded.add("t2:${ctx.targetName}") } }
      }
      configureTestTasks { ctx -> recorded.add("suite:${ctx.targetName}") }
    }

    assertThat(suite.testTaskConfigActions).hasSize(1)
    val snapshotByTarget = suite.getTargetTestTaskConfigActions()
    assertThat(snapshotByTarget.keys).containsExactly("t1", "t2")
    assertThat(snapshotByTarget.getValue("t1")).hasSize(1)
    assertThat(snapshotByTarget.getValue("t2")).hasSize(1)

    val variantServices = createVariantPropertiesApiServices()
    val testSuiteBuilder = mock(TestSuiteBuilderImpl::class.java)
    val junitEngineSpec = mock(JUnitEngineSpecForVariantBuilder::class.java)
    `when`(testSuiteBuilder.name).thenReturn("mySuite")
    `when`(testSuiteBuilder.testSuite).thenReturn(suite)
    `when`(testSuiteBuilder.junitEngineSpec).thenReturn(junitEngineSpec)
    `when`(junitEngineSpec.inputProperties).thenReturn(variantServices.mapPropertyOf(String::class.java, String::class.java, emptyMap()))

    @Suppress("UNCHECKED_CAST")
    val testedVariantComponent =
      mock(VariantComponentInfo::class.java) as VariantComponentInfo<VariantBuilder, VariantDslInfo, VariantCreationConfig>

    val testSuiteImpl =
      TestSuiteImpl(
        testSuiteBuilder = testSuiteBuilder,
        sourceContainers = emptyList(),
        testedVariantComponent = testedVariantComponent,
        global = mock(GlobalTaskCreationConfig::class.java),
        variantServices = variantServices,
        services = mock(TaskCreationServices::class.java),
        artifacts = mock(ArtifactsImpl::class.java),
        defaultConfig = mock(DefaultConfig::class.java),
        manifestDataProviderBuilder = { mock(ManifestDataProvider::class.java) },
      )
    testSuiteImpl.configureTestTasks { ctx -> recorded.add("variant:${ctx.targetName}") }

    // Post-construction DSL mutations must not leak into an already constructed TestSuiteImpl.
    suite.configureTestTasks { ctx -> recorded.add("late-suite:${ctx.targetName}") }
    suite.targets.getByName("t1").configureTestTasks { ctx -> recorded.add("late-t1:${ctx.targetName}") }

    fun ctxFor(name: String) =
      object : TestTaskContext {
        override val targetName: String = name
        override val isUpdateTask: Boolean = false
        override val suiteName: String = "mySuite"
        override val targetedVariant: String = "debug"
        override val targetedDevices: Collection<String> = emptyList()
      }

    fun configuredActionsFor(targetName: String): List<Action<GradleTest>> {
      val actions = mutableListOf<Action<GradleTest>>()
      @Suppress("UNCHECKED_CAST") val taskProvider = mock(TaskProvider::class.java) as TaskProvider<GradleTest>
      `when`(taskProvider.configure(any())).thenAnswer { invocation ->
        actions.add(invocation.getArgument(0))
        Unit
      }
      testSuiteImpl.runTestTaskConfigurationActions(ctxFor(targetName), taskProvider)
      return actions
    }

    val dummyTask = mock(GradleTest::class.java)

    val t1Actions = configuredActionsFor("t1")
    assertThat(t1Actions).hasSize(3)
    t1Actions.forEach { it.execute(dummyTask) }
    assertThat(recorded).containsExactly("suite:t1", "t1:t1", "variant:t1").inOrder()

    recorded.clear()
    val t2Actions = configuredActionsFor("t2")
    assertThat(t2Actions).hasSize(3)
    t2Actions.forEach { it.execute(dummyTask) }
    assertThat(recorded).containsExactly("suite:t2", "t2:t2", "variant:t2").inOrder()

    recorded.clear()
    val t3Actions = configuredActionsFor("t3")
    assertThat(t3Actions).hasSize(2)
    t3Actions.forEach { it.execute(dummyTask) }
    assertThat(recorded).containsExactly("suite:t3", "variant:t3").inOrder()
  }

  @Test
  fun testTestSuiteApkNamespaceAndConflict() {
    fun createApkConfig(testNs: String?): Pair<TestSuiteApkCreationConfig, IssueReporter> {
      val testSuite = mock(TestSuiteCreationConfig::class.java)
      val testedVariant = mock(ApplicationCreationConfig::class.java)
      `when`(testedVariant.namespace).thenReturn(ProjectFactory.project.providers.provider { "com.example.app" })
      `when`(testSuite.testedVariant).thenReturn(testedVariant)

      val issueReporter = mock(IssueReporter::class.java)
      val variantServices = mock(VariantServices::class.java)
      `when`(variantServices.issueReporter).thenReturn(issueReporter)
      `when`(testSuite.variantServices).thenReturn(variantServices)

      val project = mock(Project::class.java)
      val extensions = mock(ExtensionContainer::class.java)
      val testedExtension = mock(TestedExtension::class.java)
      `when`(testedExtension.testNamespace).thenReturn(testNs)
      `when`(extensions.findByType(TestedExtension::class.java)).thenReturn(testedExtension)
      `when`(project.extensions).thenReturn(extensions)

      val sourceContainer = mock(TestSuiteSourceContainer::class.java)
      `when`(sourceContainer.project).thenReturn(project)

      return TestSuiteApkCreationConfig(testSuite, sourceContainer) to issueReporter
    }

    assertThat(createApkConfig(null).first.namespace.get()).isEqualTo("com.example.app.test")
    assertThat(createApkConfig("com.example.custom.testns").first.namespace.get()).isEqualTo("com.example.custom.testns")

    val (conflictConfig, issueReporter) = createApkConfig("com.example.app")
    assertThat(conflictConfig.namespace.get()).isEqualTo("com.example.app")
    verify(issueReporter)
      .reportError(
        IssueReporter.Type.NAMESPACE_CONFLICT,
        "namespace and testNamespace have the same value (\"com.example.app\"), which is not allowed.",
      )
  }

  @Test
  fun testTestSuiteHostJarSourcesDoesNotDelegateVariantSpecificSources() {
    val delegate = mock(InternalSources::class.java)
    val flatSource = mock(FlatSourceDirectoriesImpl::class.java)
    val layeredSource = mock(LayeredSourceDirectoriesImpl::class.java)
    `when`(delegate.baselineProfiles).thenReturn(flatSource)
    `when`(delegate.keepRules).thenReturn(flatSource)
    `when`(delegate.aidl).thenReturn(flatSource)
    `when`(delegate.renderscript).thenReturn(flatSource)
    `when`(delegate.shaders).thenReturn(layeredSource)
    `when`(delegate.mlModels).thenReturn(layeredSource)
    `when`(delegate.extraSources).thenReturn(listOf(flatSource))

    val apkSourceContainer = mock(TestSuiteSourceContainer::class.java)
    `when`(apkSourceContainer.source).thenReturn(mock(TestApkTestSuiteSourceSet::class.java))
    val apkSuiteSources = TestSuiteSources(delegate, apkSourceContainer)

    val hostJarSourceContainer = mock(TestSuiteSourceContainer::class.java)
    `when`(hostJarSourceContainer.source).thenReturn(mock(HostJarTestSuiteSourceSet::class.java))
    val hostJarSources = TestSuiteHostJarSources(delegate, hostJarSourceContainer)

    for (suiteSources in listOf(apkSuiteSources, hostJarSources)) {
      assertThat(suiteSources.baselineProfiles).isNull()
      assertThat(suiteSources.aidl).isNull()
      assertThat(suiteSources.renderscript).isNull()
      assertThat(suiteSources.shaders).isNull()
      assertThat(suiteSources.mlModels).isNull()
      assertThat(suiteSources.extraSources).isEmpty()
      assertThrows(UnsupportedOperationException::class.java) { suiteSources.getByName("custom") }
      verify(delegate, never()).getByName(any())

      var callbackInvoked = false
      suiteSources.baselineProfiles { callbackInvoked = true }
      suiteSources.aidl { callbackInvoked = true }
      suiteSources.renderscript { callbackInvoked = true }
      suiteSources.shaders { callbackInvoked = true }
      suiteSources.mlModels { callbackInvoked = true }
      assertThat(callbackInvoked).isFalse()
    }

    assertThat(hostJarSources.keepRules).isNull()
    var hostJarKeepRulesCallbackInvoked = false
    hostJarSources.keepRules { hostJarKeepRulesCallbackInvoked = true }
    assertThat(hostJarKeepRulesCallbackInvoked).isFalse()
  }

  @Test
  fun testTestSuiteApkCreationConfigRequiresJacocoAndPackageRuntime() {
    fun createConfig(
      isLibrary: Boolean,
      debuggable: Boolean,
      codeCoverageEnabled: Boolean,
      onTheFly: Boolean,
    ): TestSuiteApkCreationConfig {
      val projectOptions =
        ProjectOptions(
          FakeProviderFactory(
            FakeProviderFactory.factory,
            mapOf(BooleanOption.ENABLE_ON_THE_FLY_CODE_COVERAGE.propertyName to onTheFly.toString()),
          )
        )
      val services = createTaskCreationServices(createProjectServices(ProjectFactory.project, projectOptions = projectOptions))
      val testedVariant = if (isLibrary) mock(LibraryCreationConfig::class.java) else mock(ApplicationCreationConfig::class.java)
      whenever(testedVariant.componentType).thenReturn(if (isLibrary) ComponentTypeImpl.LIBRARY else ComponentTypeImpl.BASE_APK)
      whenever(testedVariant.debuggable).thenReturn(debuggable)
      whenever(testedVariant.services).thenReturn(services)

      val testSuite = mock(TestSuiteCreationConfig::class.java)
      whenever(testSuite.testedVariant).thenReturn(testedVariant)
      whenever(testSuite.codeCoverageEnabled).thenReturn(codeCoverageEnabled)

      return TestSuiteApkCreationConfig(testSuite, mock(TestSuiteSourceContainer::class.java))
    }

    val debugLibOffline = createConfig(isLibrary = true, debuggable = true, codeCoverageEnabled = true, onTheFly = false)
    assertThat(debugLibOffline.requiresJacocoTransformation).isTrue()
    assertThat(debugLibOffline.packageJacocoRuntime).isTrue()

    val debugLibOnTheFly = createConfig(isLibrary = true, debuggable = true, codeCoverageEnabled = true, onTheFly = true)
    assertThat(debugLibOnTheFly.requiresJacocoTransformation).isTrue()
    assertThat(debugLibOnTheFly.packageJacocoRuntime).isFalse()

    val releaseLibOffline = createConfig(isLibrary = true, debuggable = false, codeCoverageEnabled = true, onTheFly = false)
    assertThat(releaseLibOffline.requiresJacocoTransformation).isFalse()
    assertThat(releaseLibOffline.packageJacocoRuntime).isFalse()

    val releaseLibOnTheFly = createConfig(isLibrary = true, debuggable = false, codeCoverageEnabled = true, onTheFly = true)
    assertThat(releaseLibOnTheFly.requiresJacocoTransformation).isFalse()
    assertThat(releaseLibOnTheFly.packageJacocoRuntime).isFalse()

    val debugAppOffline = createConfig(isLibrary = false, debuggable = true, codeCoverageEnabled = true, onTheFly = false)
    assertThat(debugAppOffline.requiresJacocoTransformation).isFalse()
    assertThat(debugAppOffline.packageJacocoRuntime).isFalse()
  }

  @Test
  fun testVariantRequiresJacocoTransformationSkipsNonDebuggableDeviceSuites() {
    fun createVariant(debuggable: Boolean, suites: Map<String, TestSuiteCreationConfig>): ApplicationVariantImpl {
      val variant = mock(ApplicationVariantImpl::class.java)
      whenever(variant.debuggable).thenReturn(debuggable)
      whenever(variant.deviceTests).thenReturn(emptyMap())
      whenever(variant.suites).thenReturn(suites)
      whenever(variant.requiresJacocoTransformation).thenCallRealMethod()
      return variant
    }

    val deviceSuite = mock(TestSuiteCreationConfig::class.java)
    whenever(deviceSuite.codeCoverageEnabled).thenReturn(true)
    whenever(deviceSuite.sources).thenReturn(listOf(mock(TestSuiteSourceSet.TestApk::class.java)))

    val hostSuite = mock(TestSuiteCreationConfig::class.java)
    whenever(hostSuite.codeCoverageEnabled).thenReturn(true)
    whenever(hostSuite.sources).thenReturn(listOf(mock(TestSuiteSourceSet.HostJar::class.java)))

    assertThat(createVariant(debuggable = true, suites = mapOf("device" to deviceSuite)).requiresJacocoTransformation).isTrue()
    assertThat(createVariant(debuggable = false, suites = mapOf("device" to deviceSuite)).requiresJacocoTransformation).isFalse()
    assertThat(createVariant(debuggable = true, suites = mapOf("host" to hostSuite)).requiresJacocoTransformation).isFalse()
  }

  @Test
  fun testGetTestSuiteJacocoVersionIgnoresDeviceVersionForNonDebuggableHybridSuite() {
    val project = mock(Project::class.java)
    val extensions = mock(ExtensionContainer::class.java)
    val jacocoPluginExtension = mock(JacocoPluginExtension::class.java)
    whenever(jacocoPluginExtension.toolVersion).thenReturn("0.8.12")
    whenever(extensions.findByType(JacocoPluginExtension::class.java)).thenReturn(jacocoPluginExtension)
    whenever(project.extensions).thenReturn(extensions)

    val projectOptions = ProjectOptions(FakeProviderFactory(FakeProviderFactory.factory, emptyMap()))
    val services = createTaskCreationServices(createProjectServices(ProjectFactory.project, projectOptions = projectOptions))
    val jacocoOptions = mock(JacocoOptions::class.java)
    whenever(jacocoOptions.versionSetByUser).thenReturn(false)
    whenever(jacocoOptions.jacocoVersion).thenReturn("0.8.16")
    val global = mock(GlobalTaskCreationConfig::class.java)
    whenever(global.testCoverage).thenReturn(jacocoOptions)

    fun createHybridSuite(debuggable: Boolean): TestSuiteCreationConfig {
      val testedVariant = mock(ApplicationCreationConfig::class.java)
      whenever(testedVariant.debuggable).thenReturn(debuggable)
      whenever(testedVariant.services).thenReturn(services)
      whenever(testedVariant.global).thenReturn(global)

      val hostContainer = mock(TestSuiteSourceContainer::class.java)
      whenever(hostContainer.source).thenReturn(mock(TestSuiteSourceSet.HostJar::class.java))
      val apkContainer = mock(TestSuiteSourceContainer::class.java)
      whenever(apkContainer.source).thenReturn(mock(TestSuiteSourceSet.TestApk::class.java))

      val suite = mock(TestSuiteCreationConfig::class.java)
      whenever(suite.testedVariant).thenReturn(testedVariant)
      whenever(suite.sourceContainers).thenReturn(listOf(hostContainer, apkContainer))
      return suite
    }

    assertThat(getTestSuiteJacocoVersion(project, createHybridSuite(debuggable = true))).isNull()
    assertThat(getTestSuiteJacocoVersion(project, createHybridSuite(debuggable = false))).isEqualTo("0.8.12")
  }
}
