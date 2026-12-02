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

package com.android.build.gradle.integration.bundle

import com.android.build.api.artifact.SingleArtifact.RUNTIME_SYMBOL_LIST
import com.android.build.gradle.integration.common.fixture.project.AabSelector
import com.android.build.gradle.integration.common.fixture.project.ApkSelector
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.internal.scope.InternalArtifactType.COMPILE_AND_RUNTIME_R_CLASS_JAR
import com.android.build.gradle.internal.scope.InternalArtifactType.D8_METADATA
import com.android.build.gradle.options.BooleanOption
import com.android.testutils.truth.PathSubject.assertThat
import com.android.tools.build.bundletool.model.BundleModule
import com.google.common.truth.Truth
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.streams.toList
import org.junit.Rule
import org.junit.Test

class WatchFaceFormatBundleTest {

  @get:Rule
  val rule = GradleRule.from {
    androidApplication(":watchface") {
      android {
        namespace = "com.example.watchface"
        defaultConfig {
          applicationId = "com.example.watchface"
          minSdk = 33
          versionCode = 1
          versionName = "1.0"
        }
        enableKotlin = false
      }
      files {
        update("src/main/AndroidManifest.xml")
          .replaceWith(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <uses-feature android:name="android.hardware.type.watch" />
                <application
                    android:hasCode="false"
                    android:label="@string/watch_face_name">
                    <meta-data
                        android:name="com.google.android.wearable.standalone"
                        android:value="true" />
                    <property
                        android:name="com.google.wear.watchface.format.version"
                        android:value="1" />
                </application>
            </manifest>
            """
              .trimIndent()
          )
        add(
          "src/main/res/values/strings.xml",
          """
          <resources>
              <string name="watch_face_name">Test Watch Face</string>
          </resources>
          """
            .trimIndent(),
        )
        add(
          "src/main/res/raw/watchface.xml",
          """
          <WatchFace width="450" height="450">
              <Scene />
          </WatchFace>
          """
            .trimIndent(),
        )
      }
    }
  }

  @Test
  fun watchFaceBundleAndApkHaveNoDexFiles() {
    val build = rule.build
    val watchface = build.androidApplication(":watchface")

    build.executor.run(
      ":watchface:bundleRelease",
      ":watchface:bundleDebug",
      ":watchface:assembleRelease",
      ":watchface:assembleDebug",
    )

    val releaseRJar = watchface.resolve(COMPILE_AND_RUNTIME_R_CLASS_JAR).resolve("release/processReleaseResources/R.jar")
    val debugRJar = watchface.resolve(COMPILE_AND_RUNTIME_R_CLASS_JAR).resolve("debug/processDebugResources/R.jar")
    assertThat(releaseRJar).doesNotExist()
    assertThat(debugRJar).doesNotExist()

    val releaseRTxt = watchface.resolve(RUNTIME_SYMBOL_LIST).resolve("release/processReleaseResources/R.txt")
    val debugRTxt = watchface.resolve(RUNTIME_SYMBOL_LIST).resolve("debug/processDebugResources/R.txt")
    assertThat(releaseRTxt).exists()
    assertThat(debugRTxt).exists()

    watchface.assertAab(AabSelector.RELEASE_SIGNED) {
      exists()
      contains("/base/res/raw/watchface.xml")
    }
    watchface.withAppBundle(AabSelector.RELEASE_SIGNED) {
      Truth.assertThat(baseModule.findEntriesUnderPath(BundleModule.DEX_DIRECTORY).toList()).isEmpty()
    }
    watchface.assertAab(AabSelector.DEBUG) {
      exists()
      contains("/base/res/raw/watchface.xml")
    }
    watchface.withAppBundle(AabSelector.DEBUG) {
      Truth.assertThat(baseModule.findEntriesUnderPath(BundleModule.DEX_DIRECTORY).toList()).isEmpty()
    }
    watchface.assertApk(ApkSelector.RELEASE) {
      exists()
      classes().isEmpty()
    }
    watchface.assertApk(ApkSelector.DEBUG) {
      exists()
      classes().isEmpty()
    }
    assertNoDexEntriesInZip(watchface.getApkLocationForCopy(ApkSelector.RELEASE))
    assertNoDexEntriesInZip(watchface.getApkLocationForCopy(ApkSelector.DEBUG))
  }

  @Test
  fun minifiedWatchFaceBundleAndApkHaveNoDexFiles() {
    val build = rule.build
    val watchface = build.androidApplication(":watchface")
    watchface.reconfigure {
      android {
        buildTypes {
          named("release") {
            it.isMinifyEnabled = true
            it.isShrinkResources = false
          }
        }
      }
    }

    build.executor.run(":watchface:bundleRelease", ":watchface:assembleRelease")

    val releaseRJar = watchface.resolve(COMPILE_AND_RUNTIME_R_CLASS_JAR).resolve("release/processReleaseResources/R.jar")
    assertThat(releaseRJar).doesNotExist()
    watchface.assertAab(AabSelector.RELEASE_SIGNED) {
      exists()
      contains("/base/res/raw/watchface.xml")
    }
    watchface.withAppBundle(AabSelector.RELEASE_SIGNED) {
      Truth.assertThat(baseModule.findEntriesUnderPath(BundleModule.DEX_DIRECTORY).toList()).isEmpty()
    }
    assertNoDexEntriesInZip(watchface.getApkLocationForCopy(ApkSelector.RELEASE))
  }

  @Test
  fun togglingHasCodeUpdatesRJarAndDebugDexIncrementally() {
    val build = rule.build
    val watchface = build.androidApplication(":watchface")
    val debugRJar = watchface.resolve(COMPILE_AND_RUNTIME_R_CLASS_JAR).resolve("debug/processDebugResources/R.jar")
    val releaseD8Metadata = watchface.resolve(D8_METADATA).resolve("release/mergeDexRelease/d8-metadata.dat")
    val executor = build.executor.with(BooleanOption.ENABLE_GLOBAL_SYNTHETICS_FOR_ALL_DEBUG_BUILDS, true)

    watchface.files.update("src/main/AndroidManifest.xml").searchAndReplace("""android:hasCode="false"""", """android:hasCode="true"""")
    executor.run(":watchface:assembleDebug", ":watchface:assembleRelease")

    assertThat(debugRJar).exists()
    assertThat(releaseD8Metadata).exists()
    watchface.assertApk(ApkSelector.DEBUG) {
      exists()
      contains("classes.dex")
      contains("classes2.dex")
    }

    watchface.files.update("src/main/AndroidManifest.xml").searchAndReplace("""android:hasCode="true"""", """android:hasCode="false"""")
    executor.run(":watchface:assembleDebug", ":watchface:bundleDebug", ":watchface:bundleRelease")

    assertThat(debugRJar).doesNotExist()
    assertThat(releaseD8Metadata).doesNotExist()
    watchface.assertApk(ApkSelector.DEBUG) {
      exists()
      classes().isEmpty()
    }
    assertNoDexEntriesInZip(watchface.getApkLocationForCopy(ApkSelector.DEBUG))
    watchface.withAppBundle(AabSelector.DEBUG) {
      Truth.assertThat(baseModule.findEntriesUnderPath(BundleModule.DEX_DIRECTORY).toList()).isEmpty()
    }
    watchface.assertAab(AabSelector.RELEASE_SIGNED) {
      exists()
      doesNotContain("/BUNDLE-METADATA/com.android.tools/d8.json")
    }
    watchface.withAppBundle(AabSelector.RELEASE_SIGNED) {
      Truth.assertThat(baseModule.findEntriesUnderPath(BundleModule.DEX_DIRECTORY).toList()).isEmpty()
    }

    watchface.files.update("src/main/AndroidManifest.xml").searchAndReplace("""android:hasCode="false"""", """android:hasCode="true"""")
    executor.run(":watchface:assembleDebug")

    assertThat(debugRJar).exists()
    watchface.assertApk(ApkSelector.DEBUG) {
      exists()
      contains("classes.dex")
      contains("classes2.dex")
    }
  }

  private fun assertNoDexEntriesInZip(zipPath: Path) {
    ZipFile(zipPath.toFile()).use { zip ->
      val dexEntries = zip.entries().asSequence().map { it.name }.filter { it.endsWith(".dex") }.toList()
      Truth.assertThat(dexEntries).isEmpty()
    }
  }
}
