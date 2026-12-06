/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.build.gradle.integration.testing.suites

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.plugins.ApplicationComponentCallback
import com.android.build.gradle.options.BooleanOption
import com.android.builder.model.v2.ide.SyncIssue
import com.android.builder.model.v2.ide.TestSuiteVariantTarget
import com.android.builder.model.v2.models.BasicTestSuite
import com.android.builder.model.v2.models.SourceType
import com.google.common.truth.Truth
import org.gradle.api.Project
import org.junit.Rule
import org.junit.Test

class TestSuitesVariantsMatchingTest {
  @get:Rule
  val rule =
    GradleRule.configure().from {
      gradleProperties { add(BooleanOption.TEST_SUITE_SUPPORT, true) }
      androidApplication {
        android {
          namespace = "com.example.test"
          buildTypes { create("staging") {} }
          flavorDimensions += "color"
          productFlavors {
            create("red") { it.dimension = "color" }
            create("blue") { it.dimension = "color" }
          }
          testOptions.customSuites.create("first") {
            it.useJunitEngine.apply { includeEngines.add("[engine:toy-junit-engine-for-tests]") }
            it.assets {}
            it.targetVariants.add("redDebug")
            it.targetVariants.add("blueDebug")
            it.targets.apply { create("t1") {} }
            it.targets.apply { create("t2") {} }
          }
          testOptions.customSuites.create("second") {
            it.useJunitEngine.apply { includeEngines.add("[engine:toy-junit-engine-for-tests]") }
            it.hostJar {}
            it.targetVariants.add("redDebug")
            it.targetVariants.add("blueDebug")
            it.targetVariants.add("redStaging")
            it.targets.apply {
              create("c1") {}
              create("c2") { testSuiteTarget -> testSuiteTarget.targetDevices.add("device1") }
              create("c3") { testSuiteTarget -> testSuiteTarget.targetDevices.add("device2") }
            }
          }
          testOptions.managedDevices {
            localDevices.create("device1") { it.device = "Pixel 2" }
            localDevices.create("device2") { it.device = "Pixel 2" }
          }
        }
        dependencies { implementation("com.google.truth:truth:0.44") }
      }
    }

  @Test
  fun testVariantMatchingTestSuite() {
    val project = rule.build
    val result = project.modelBuilder.ignoreSyncIssues(SyncIssue.SEVERITY_WARNING).fetchModels()
    Truth.assertThat(result).isNotNull()
    val models = result.container.getProject(":app")

    // verify the test suite model
    val testSuites = models.basicAndroidProject?.testSuites
    Truth.assertThat(testSuites).hasSize(2)
    val firstTestSuite = findTestSuite(testSuites!!, "first")
    val firstTestSuiteFolders = firstTestSuite.assets.single()
    Truth.assertThat(firstTestSuiteFolders.type).isEqualTo(SourceType.ASSETS)
    Truth.assertThat(firstTestSuiteFolders.directories).containsExactly(project.subProject(":app").resolve("src/first").toFile())

    val secondTestSuite = findTestSuite(testSuites, "second")
    val secondTestSuiteFolders = secondTestSuite.hostJars.single()
    Truth.assertThat(secondTestSuiteFolders.type).isEqualTo(SourceType.HOST_JAR)
    Truth.assertThat(secondTestSuiteFolders.kotlin).containsExactly(project.subProject(":app").resolve("src/second/kotlin").toFile())

    Truth.assertThat(models.basicAndroidProject?.variants).hasSize(6)

    // The deprecated accessors are still read by older versions of Android Studio, so they must remain callable and empty.
    @Suppress("DEPRECATION")
    run {
      testSuites.forEach { Truth.assertThat(it.targetsByVariant).isEmpty() }
      models.basicAndroidProject?.variants?.forEach { Truth.assertThat(it.testSuiteArtifacts).isEmpty() }
    }

    models.basicAndroidProject?.variants?.forEach { variant ->
      when (variant.name) {
        "redDebug" -> {
          val testSuites = variant.testSuiteVariantTargets
          Truth.assertThat(testSuites).hasSize(2)
          Truth.assertThat(testSuites.map { it.value.testSuiteName }).containsExactly("first", "second")
          val firstTestSuite = findTestSuite(testSuites.values, "first")
          Truth.assertThat(firstTestSuite.testSuiteName).isEqualTo("first")
          Truth.assertThat(firstTestSuite.targets.map { it.name }).containsExactly("t1", "t2")
          Truth.assertThat(firstTestSuite.targets.map { it.testTaskName })
            .containsExactly("testRedDebugFirstT1TestSuite", "testRedDebugFirstT2TestSuite")
          Truth.assertThat(testSuites["first"]).isEqualTo(firstTestSuite)

          val secondTestSuite = findTestSuite(testSuites.values, "second")
          Truth.assertThat(secondTestSuite.testSuiteName).isEqualTo("second")
          Truth.assertThat(secondTestSuite.targets.map { it.name }).containsExactly("c1", "c2", "c3")
          // A host suite ignores targetDevices, so c2 and c3 keep the plain task name.
          Truth.assertThat(secondTestSuite.targets.map { it.testTaskName })
            .containsExactly(
              "testRedDebugSecondC1TestSuite",
              "testRedDebugSecondC2TestSuite",
              "testRedDebugSecondC3TestSuite",
            )
          Truth.assertThat(testSuites["second"]).isEqualTo(secondTestSuite)
        }
        "blueDebug" -> {
          val testSuites = variant.testSuiteVariantTargets
          Truth.assertThat(testSuites).hasSize(2)
          Truth.assertThat(testSuites.map { it.value.testSuiteName }).containsExactly("first", "second")

          val firstTestSuite = findTestSuite(testSuites.values, "first")
          Truth.assertThat(firstTestSuite.testSuiteName).isEqualTo("first")
          Truth.assertThat(firstTestSuite.targets.map { it.name }).containsExactly("t1", "t2")
          Truth.assertThat(firstTestSuite.targets.map { it.testTaskName })
            .containsExactly("testBlueDebugFirstT1TestSuite", "testBlueDebugFirstT2TestSuite")
          Truth.assertThat(testSuites["first"]).isEqualTo(firstTestSuite)

          val secondTestSuite = findTestSuite(testSuites.values, "second")
          Truth.assertThat(secondTestSuite.testSuiteName).isEqualTo("second")
          Truth.assertThat(secondTestSuite.targets.map { it.name }).containsExactly("c1", "c2", "c3")
          Truth.assertThat(secondTestSuite.targets.map { it.testTaskName })
            .containsExactly(
              "testBlueDebugSecondC1TestSuite",
              "testBlueDebugSecondC2TestSuite",
              "testBlueDebugSecondC3TestSuite",
            )
          Truth.assertThat(testSuites["second"]).isEqualTo(secondTestSuite)
        }

        "redStaging" -> {
          val testSuites = variant.testSuiteVariantTargets
          Truth.assertThat(testSuites).hasSize(1)
          Truth.assertThat(testSuites.map { it.value.testSuiteName }).containsExactly("second")

          val secondTestSuite = findTestSuite(testSuites.values, "second")
          Truth.assertThat(secondTestSuite.testSuiteName).isEqualTo("second")
          Truth.assertThat(secondTestSuite.targets.map { it.name }).containsExactly("c1", "c2", "c3")
          Truth.assertThat(secondTestSuite.targets.map { it.testTaskName })
            .containsExactly(
              "testRedStagingSecondC1TestSuite",
              "testRedStagingSecondC2TestSuite",
              "testRedStagingSecondC3TestSuite",
            )
          Truth.assertThat(testSuites["second"]).isEqualTo(secondTestSuite)
        }
        else -> {
          Truth.assertThat(variant.testSuiteVariantTargets).isEmpty()
        }
      }
    }
  }

  @Test
  fun testDisabledTargetsExcludedFromModel() {
    val project = rule.build { androidApplication { pluginCallbacks += DisableTestSuiteTargetsCallback::class.java } }
    val result = project.modelBuilder.ignoreSyncIssues(SyncIssue.SEVERITY_WARNING).fetchModels()
    val variants = result.container.getProject(":app").basicAndroidProject?.variants!!

    val redDebugFirst = findTestSuite(variants.first { it.name == "redDebug" }.testSuiteVariantTargets.values, "first")
    Truth.assertThat(redDebugFirst.targets.map { it.name }).containsExactly("t1")
    Truth.assertThat(redDebugFirst.targets.map { it.testTaskName }).containsExactly("testRedDebugFirstT1TestSuite")

    val blueDebugFirst = findTestSuite(variants.first { it.name == "blueDebug" }.testSuiteVariantTargets.values, "first")
    Truth.assertThat(blueDebugFirst.targets).isEmpty()
  }

  private fun findTestSuite(testSuites: Collection<BasicTestSuite>, name: String) = testSuites.first { it.name == name }

  private fun findTestSuite(testSuites: Collection<TestSuiteVariantTarget>, name: String) = testSuites.first { it.testSuiteName == name }
}

class DisableTestSuiteTargetsCallback : ApplicationComponentCallback {
  override fun handleExtension(project: Project, androidComponents: ApplicationAndroidComponentsExtension) {
    androidComponents.beforeVariants(androidComponents.selector().withName("redDebug")) { variantBuilder ->
      variantBuilder.suites["first"]?.targets?.get("t2")?.enable = false
    }
    androidComponents.beforeVariants(androidComponents.selector().withName("blueDebug")) { variantBuilder ->
      variantBuilder.suites["first"]?.targets?.values?.forEach { it.enable = false }
    }
  }
}
