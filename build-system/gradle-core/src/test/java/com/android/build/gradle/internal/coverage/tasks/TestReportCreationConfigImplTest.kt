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

package com.android.build.gradle.internal.coverage.tasks

import com.android.build.api.variant.impl.FlatSourceDirectoriesImpl
import com.android.build.gradle.internal.component.DeviceTestCreationConfig
import com.android.build.gradle.internal.component.HostTestCreationConfig
import com.android.build.gradle.internal.component.TestComponentCreationConfig
import com.android.build.gradle.internal.component.VariantCreationConfig
import com.android.build.gradle.internal.publishing.AndroidArtifacts
import com.android.build.gradle.internal.scope.InternalArtifactType
import com.android.builder.core.ComponentType
import com.android.builder.core.ComponentTypeImpl
import com.google.common.truth.Truth.assertThat
import org.gradle.api.file.Directory
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class TestReportCreationConfigImplTest {

  private val variant: VariantCreationConfig = mock(defaultAnswer = RETURNS_DEEP_STUBS)

  @Before
  fun setUp() {
    whenever(variant.name).thenReturn("debug")
  }

  @Test
  fun testTaskCreationProperties_areTheVariants() {
    val config = TestReportCreationConfigImpl(variant, emptyList())

    assertThat(config.name).isEqualTo("debug")
    assertThat(config.services).isSameInstanceAs(variant.services)
    assertThat(config.taskContainer).isSameInstanceAs(variant.taskContainer)
    assertThat(config.artifacts).isSameInstanceAs(variant.artifacts)
    assertThat(config.global).isSameInstanceAs(variant.global)
    assertThat(config.lifecycleTasks).isSameInstanceAs(variant.lifecycleTasks)
    assertThat(config.globalArtifacts).isSameInstanceAs(variant.global.globalArtifacts)
  }

  @Test
  fun testSources_areTheVariantsJavaAndKotlinSources() {
    val config = TestReportCreationConfigImpl(variant, emptyList())
    val javaAction: (FlatSourceDirectoriesImpl) -> Unit = {}
    val kotlinAction: (FlatSourceDirectoriesImpl) -> Unit = {}

    config.java(javaAction)
    config.kotlin(kotlinAction)

    assertThat(config.java).isSameInstanceAs(variant.sources.java)
    assertThat(config.kotlin).isSameInstanceAs(variant.sources.kotlin)
    verify(variant.sources).java(javaAction)
    verify(variant.sources).kotlin(kotlinAction)
  }

  @Test
  fun testDependantModulesReports_areTheCoverageDataOfTheProjectDependencies() {
    val reports = mock<FileCollection>()
    whenever(
        variant.variantDependencies.getArtifactFileCollection(
          AndroidArtifacts.ConsumedConfigType.RUNTIME_CLASSPATH,
          AndroidArtifacts.ArtifactScope.PROJECT,
          AndroidArtifacts.ArtifactType.CODE_COVERAGE_DATA,
        )
      )
      .thenReturn(reports)

    assertThat(TestReportCreationConfigImpl(variant, emptyList()).dependantModulesReports).isSameInstanceAs(reports)
  }

  @Test
  fun testUnitTestCoverageFile_isTheCoverageFileOfTheVariantsUnitTest() {
    val unitTest = testComponent<HostTestCreationConfig>("debug", ComponentTypeImpl.UNIT_TEST)
    val coverageFile = mock<Provider<RegularFile>>()
    whenever(unitTest.artifacts.get(InternalArtifactType.UNIT_TEST_CODE_COVERAGE)).thenReturn(coverageFile)

    assertThat(TestReportCreationConfigImpl(variant, listOf(unitTest)).unitTestCoverageFile).isSameInstanceAs(coverageFile)
  }

  @Test
  fun testUnitTestCoverageFile_isNullWhenTheUnitTestHasNoCoverage() {
    val unitTest = testComponent<HostTestCreationConfig>("debug", ComponentTypeImpl.UNIT_TEST, codeCoverageEnabled = false)

    assertThat(TestReportCreationConfigImpl(variant, listOf(unitTest)).unitTestCoverageFile).isNull()
  }

  @Test
  fun testUnitTestCoverageFile_ignoresTheUnitTestsOfOtherVariants() {
    val unitTest = testComponent<HostTestCreationConfig>("release", ComponentTypeImpl.UNIT_TEST)

    assertThat(TestReportCreationConfigImpl(variant, listOf(unitTest)).unitTestCoverageFile).isNull()
  }

  @Test
  fun testUnitTestCoverageFile_ignoresHostTestsThatAreNotUnitTests() {
    val screenshotTest = testComponent<HostTestCreationConfig>("debug", ComponentTypeImpl.SCREENSHOT_TEST)

    assertThat(TestReportCreationConfigImpl(variant, listOf(screenshotTest)).unitTestCoverageFile).isNull()
  }

  @Test
  fun testConnectedTestCoverageDirectory_isTheCoverageDirectoryOfTheVariantsDeviceTest() {
    val deviceTest = testComponent<DeviceTestCreationConfig>("debug", ComponentTypeImpl.ANDROID_TEST)
    val coverageDirectory = mock<Provider<Directory>>()
    whenever(deviceTest.artifacts.get(InternalArtifactType.CODE_COVERAGE)).thenReturn(coverageDirectory)

    assertThat(TestReportCreationConfigImpl(variant, listOf(deviceTest)).connectedTestCoverageDirectory).isSameInstanceAs(coverageDirectory)
  }

  @Test
  fun testConnectedTestCoverageDirectory_isNullWhenTheDeviceTestHasNoCoverage() {
    val deviceTest = testComponent<DeviceTestCreationConfig>("debug", ComponentTypeImpl.ANDROID_TEST, codeCoverageEnabled = false)

    assertThat(TestReportCreationConfigImpl(variant, listOf(deviceTest)).connectedTestCoverageDirectory).isNull()
  }

  @Test
  fun testConnectedTestCoverageDirectory_ignoresTheDeviceTestsOfOtherVariants() {
    val deviceTest = testComponent<DeviceTestCreationConfig>("release", ComponentTypeImpl.ANDROID_TEST)

    assertThat(TestReportCreationConfigImpl(variant, listOf(deviceTest)).connectedTestCoverageDirectory).isNull()
  }

  @Test
  fun testConnectedTestCoverageDirectory_ignoresHostTests() {
    val unitTest = testComponent<HostTestCreationConfig>("debug", ComponentTypeImpl.UNIT_TEST)

    assertThat(TestReportCreationConfigImpl(variant, listOf(unitTest)).connectedTestCoverageDirectory).isNull()
  }

  private inline fun <reified T : TestComponentCreationConfig> testComponent(
    variantName: String,
    type: ComponentType,
    codeCoverageEnabled: Boolean = true,
  ): T =
    mock<T>(defaultAnswer = RETURNS_DEEP_STUBS).also {
      whenever(it.mainVariant.name).thenReturn(variantName)
      whenever(it.componentType).thenReturn(type)
      whenever(it.codeCoverageEnabled).thenReturn(codeCoverageEnabled)
    }
}
