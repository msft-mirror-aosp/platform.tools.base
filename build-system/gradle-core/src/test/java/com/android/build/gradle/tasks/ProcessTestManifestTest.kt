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

package com.android.build.gradle.tasks

import com.android.SdkConstants
import com.android.build.gradle.internal.fixtures.FakeNoOpAnalyticsService
import com.android.build.gradle.internal.tasks.manifest.ManifestProviderImpl
import com.android.utils.XmlUtils
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element

class ProcessTestManifestTest {

  @Rule @JvmField val temporaryFolder = TemporaryFolder()

  private lateinit var task: ProcessTestManifest
  private lateinit var tmpDir: File
  private lateinit var outManifest: File

  @Before
  fun setUp() {
    val project = ProjectBuilder.builder().withProjectDir(temporaryFolder.root).build()
    task = project.tasks.register("processDebugAndroidTestManifest", ProcessTestManifest::class.java).get()
    task.variantName = "debugAndroidTest"
    task.analyticsService.set(FakeNoOpAnalyticsService())
    task.mergeBlameFile.set(temporaryFolder.newFile("manifest-merger-blame.txt"))
    task.disallowSdkVersionsInUsesSdkInManifest.set(false)
    tmpDir = temporaryFolder.newFolder("tmp")
    outManifest = File(temporaryFolder.root, "merged-AndroidManifest.xml")
  }

  @Test
  fun testIntermediateMergePreservesGeneratedInstrumentationAndFinalMergeDropsAarInstrumentation() {
    val testManifest =
      temporaryFolder.newFile("androidTest-AndroidManifest.xml").apply {
        writeText(
          """
          <manifest xmlns:android="http://schemas.android.com/apk/res/android">
              <application android:label="Test App" />
          </manifest>
          """
            .trimIndent()
        )
      }
    val aarManifest =
      temporaryFolder.newFile("aar-AndroidManifest.xml").apply {
        writeText(
          """
          <manifest xmlns:android="http://schemas.android.com/apk/res/android"
              package="com.evil.aar">
              <instrumentation
                  android:name="com.evil.AarRunner"
                  android:targetPackage="com.example.app"
                  android:functionalTest="false"
                  android:handleProfiling="true" />
              <application>
                  <activity android:name=".AarActivity" />
              </application>
          </manifest>
          """
            .trimIndent()
        )
      }

    task.mergeManifestsForTestVariant(
      testApplicationId = "com.example.app.test",
      namespace = "com.example.app.test",
      minSdkVersion = "24",
      targetSdkVersion = "34",
      compileSdk = 34,
      testedApplicationId = "com.example.app",
      instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner",
      handleProfiling = false,
      functionalTest = true,
      testLabel = null,
      testManifestFile = testManifest,
      testManifestOverlays = emptyList(),
      appMainManifestFile = null,
      appManifestOverlays = emptyList(),
      testedAppManifestFile = null,
      manifestProviders = listOf(ManifestProviderImpl(aarManifest, ":evil-aar")),
      manifestPlaceholders = emptyMap(),
      navigationJsons = emptyList(),
      extractNativeLibs = null,
      debuggable = true,
      outManifest = outManifest,
      tmpDir = tmpDir,
    )

    val mergedXml = outManifest.readText(Charsets.UTF_8)
    assertThat(mergedXml).doesNotContain("com.evil.AarRunner")
    assertThat(mergedXml).contains("com.evil.aar.AarActivity")

    val doc = XmlUtils.parseDocument(mergedXml, true)
    val instrumentations = doc.getElementsByTagName("instrumentation")
    assertThat(instrumentations.length).isEqualTo(1)
    val instr = instrumentations.item(0) as Element
    assertThat(instr.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME)).isEqualTo("androidx.test.runner.AndroidJUnitRunner")
    assertThat(instr.getAttributeNS(SdkConstants.ANDROID_URI, "targetPackage")).isEqualTo("com.example.app")
    assertThat(instr.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_LABEL)).isEqualTo("Tests for com.example.app")
    assertThat(instr.getAttributeNS(SdkConstants.ANDROID_URI, "handleProfiling")).isEqualTo("false")
    assertThat(instr.getAttributeNS(SdkConstants.ANDROID_URI, "functionalTest")).isEqualTo("true")
  }

  @Test
  fun testToolsRemoveLabelInTestManifestRemovesGeneratedDefaultLabel() {
    val testManifest =
      temporaryFolder.newFile("androidTest-remove-label-AndroidManifest.xml").apply {
        writeText(
          """
          <manifest xmlns:android="http://schemas.android.com/apk/res/android"
              xmlns:tools="http://schemas.android.com/tools">
              <instrumentation
                  android:name="androidx.test.runner.AndroidJUnitRunner"
                  tools:remove="android:label" />
          </manifest>
          """
            .trimIndent()
        )
      }

    task.mergeManifestsForTestVariant(
      testApplicationId = "com.example.app.test",
      namespace = "com.example.app.test",
      minSdkVersion = "24",
      targetSdkVersion = "34",
      compileSdk = 34,
      testedApplicationId = "com.example.app",
      instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner",
      handleProfiling = false,
      functionalTest = true,
      testLabel = null,
      testManifestFile = testManifest,
      testManifestOverlays = emptyList(),
      appMainManifestFile = null,
      appManifestOverlays = emptyList(),
      testedAppManifestFile = null,
      manifestProviders = emptyList(),
      manifestPlaceholders = emptyMap(),
      navigationJsons = emptyList(),
      extractNativeLibs = null,
      debuggable = true,
      outManifest = outManifest,
      tmpDir = tmpDir,
    )

    val doc = XmlUtils.parseDocument(outManifest.readText(Charsets.UTF_8), true)
    val instrumentations = doc.getElementsByTagName("instrumentation")
    assertThat(instrumentations.length).isEqualTo(1)
    val instr = instrumentations.item(0) as Element
    assertThat(instr.hasAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_LABEL)).isFalse()
  }

  @Test
  fun testUnitTestPathWithNullRunnerDropsAarInstrumentation() {
    val testManifest =
      temporaryFolder.newFile("unitTest-AndroidManifest.xml").apply {
        writeText(
          """
          <manifest xmlns:android="http://schemas.android.com/apk/res/android">
              <application android:label="Unit Test" />
          </manifest>
          """
            .trimIndent()
        )
      }
    val aarManifest =
      temporaryFolder.newFile("unitTest-aar-AndroidManifest.xml").apply {
        writeText(
          """
          <manifest xmlns:android="http://schemas.android.com/apk/res/android"
              package="com.evil.unit">
              <instrumentation
                  android:name="com.evil.UnitTestAarRunner"
                  android:targetPackage="com.example.app.test" />
          </manifest>
          """
            .trimIndent()
        )
      }

    task.mergeManifestsForTestVariant(
      testApplicationId = "com.example.app.test",
      namespace = "com.example.app.test",
      minSdkVersion = "24",
      targetSdkVersion = "34",
      compileSdk = 34,
      testedApplicationId = "com.example.app",
      instrumentationRunner = null,
      handleProfiling = null,
      functionalTest = null,
      testLabel = null,
      testManifestFile = testManifest,
      testManifestOverlays = emptyList(),
      appMainManifestFile = null,
      appManifestOverlays = emptyList(),
      testedAppManifestFile = null,
      manifestProviders = listOf(ManifestProviderImpl(aarManifest, ":evil-unit-aar")),
      manifestPlaceholders = emptyMap(),
      navigationJsons = emptyList(),
      extractNativeLibs = null,
      debuggable = true,
      outManifest = outManifest,
      tmpDir = tmpDir,
    )

    val mergedXml = outManifest.readText(Charsets.UTF_8)
    assertThat(mergedXml).doesNotContain("com.evil.UnitTestAarRunner")
    val doc = XmlUtils.parseDocument(mergedXml, true)
    assertThat(doc.getElementsByTagName("instrumentation").length).isEqualTo(0)
  }

  @Test
  fun testFinalMergeDropsAarInstrumentationWhenNoUserManifest() {
    val aarManifest =
      temporaryFolder.newFile("finalOnly-aar-AndroidManifest.xml").apply {
        writeText(
          """
          <manifest xmlns:android="http://schemas.android.com/apk/res/android"
              package="com.evil.finalonly">
              <instrumentation
                  android:name="com.evil.FinalOnlyAarRunner"
                  android:targetPackage="com.example.app" />
          </manifest>
          """
            .trimIndent()
        )
      }

    task.mergeManifestsForTestVariant(
      testApplicationId = "com.example.app.test",
      namespace = "com.example.app.test",
      minSdkVersion = "24",
      targetSdkVersion = "34",
      compileSdk = 34,
      testedApplicationId = "com.example.app",
      instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner",
      handleProfiling = false,
      functionalTest = true,
      testLabel = null,
      testManifestFile = null,
      testManifestOverlays = emptyList(),
      appMainManifestFile = null,
      appManifestOverlays = emptyList(),
      testedAppManifestFile = null,
      manifestProviders = listOf(ManifestProviderImpl(aarManifest, ":evil-final-aar")),
      manifestPlaceholders = emptyMap(),
      navigationJsons = emptyList(),
      extractNativeLibs = null,
      debuggable = true,
      outManifest = outManifest,
      tmpDir = tmpDir,
    )

    val mergedXml = outManifest.readText(Charsets.UTF_8)
    assertThat(mergedXml).doesNotContain("com.evil.FinalOnlyAarRunner")
    val doc = XmlUtils.parseDocument(mergedXml, true)
    val instrumentations = doc.getElementsByTagName("instrumentation")
    assertThat(instrumentations.length).isEqualTo(1)
    val instr = instrumentations.item(0) as Element
    assertThat(instr.getAttributeNS(SdkConstants.ANDROID_URI, SdkConstants.ATTR_NAME)).isEqualTo("androidx.test.runner.AndroidJUnitRunner")
  }
}
