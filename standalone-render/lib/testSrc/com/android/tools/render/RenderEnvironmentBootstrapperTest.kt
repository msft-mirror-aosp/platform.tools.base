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
import com.android.sdklib.AndroidApiLevel
import com.android.sdklib.AndroidVersion
import com.android.sdklib.SdkVersionInfo
import com.android.testutils.TestUtils
import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RenderEnvironmentBootstrapperTest {
  @Rule @JvmField val tempFolder = TemporaryFolder()

  @Rule @JvmField val renderTest = RenderTestRule()

  private fun writeBuildProp(dir: Path, content: String): Path {
    Files.writeString(dir.resolve(SdkConstants.FN_BUILD_PROP), content)
    return dir
  }

  @Test
  fun releaseBuildPropResolvesReleaseVersion() {
    val dir =
      writeBuildProp(
        tempFolder.newFolder("release-layoutlib").toPath(),
        """
        ro.build.version.sdk=37
        ro.build.version.codename=REL
        """
          .trimIndent(),
      )

    val version = resolveLayoutlibAndroidVersion(dir.toString())

    assertThat(version).isEqualTo(AndroidVersion(37, null))
    assertThat(version.isPreview).isFalse()
    assertThat(version.androidApiLevel.majorVersion).isEqualTo(37)
    assertThat(version.codename).isNull()
  }

  @Test
  fun previewBuildPropResolvesPreviewVersion() {
    val dir =
      writeBuildProp(
        tempFolder.newFolder("preview-layoutlib").toPath(),
        """
        ro.build.version.sdk=37
        ro.build.version.codename=CinnamonBun
        """
          .trimIndent(),
      )

    val version = resolveLayoutlibAndroidVersion(dir.toString())

    assertThat(version).isEqualTo(AndroidVersion(37, "CinnamonBun"))
    assertThat(version.isPreview).isTrue()
    assertThat(version.androidApiLevel.majorVersion).isEqualTo(37)
    assertThat(version.codename).isEqualTo("CinnamonBun")
  }

  @Test
  fun sdkFullBuildPropResolvesMinorVersion() {
    val dir =
      writeBuildProp(
        tempFolder.newFolder("minor-layoutlib").toPath(),
        """
        ro.build.version.sdk=36
        ro.build.version.sdk_full=36.1
        ro.build.version.codename=REL
        """
          .trimIndent(),
      )

    val version = resolveLayoutlibAndroidVersion(dir.toString())

    assertThat(version).isEqualTo(AndroidVersion(36, 1))
    assertThat(version.androidApiLevel).isEqualTo(AndroidApiLevel(36, 1))
    assertThat(version.isPreview).isFalse()
  }

  @Test
  fun emptySdkFullFallsBackToSdkProperty() {
    val dir =
      writeBuildProp(
        tempFolder.newFolder("empty-sdk-full-layoutlib").toPath(),
        """
        ro.build.version.sdk=35
        ro.build.version.sdk_full=
        ro.build.version.codename=REL
        """
          .trimIndent(),
      )

    val version = resolveLayoutlibAndroidVersion(dir.toString())

    assertThat(version).isEqualTo(AndroidVersion(35, null))
    assertThat(version.isPreview).isFalse()
  }

  @Test
  fun missingBuildPropFallsBackToHighestSupportedApi() {
    val emptyDir = tempFolder.newFolder("empty-layoutlib").toPath()
    val missingDir = emptyDir.resolve("does-not-exist")
    val expected = AndroidVersion(SdkVersionInfo.HIGHEST_SUPPORTED_API, null)

    assertThat(resolveLayoutlibAndroidVersion(emptyDir.toString())).isEqualTo(expected)
    assertThat(resolveLayoutlibAndroidVersion(missingDir.toString())).isEqualTo(expected)
    assertThat(resolveLayoutlibAndroidVersion("")).isEqualTo(expected)
  }

  @Test
  fun malformedBuildPropFallsBackToHighestSupportedApi() {
    val expected = AndroidVersion(SdkVersionInfo.HIGHEST_SUPPORTED_API, null)

    val nonIntDir =
      writeBuildProp(
        tempFolder.newFolder("non-int-sdk").toPath(),
        """
        ro.build.version.sdk=not-an-int
        ro.build.version.codename=REL
        """
          .trimIndent(),
      )
    val missingSdkDir =
      writeBuildProp(
        tempFolder.newFolder("missing-sdk").toPath(),
        """
        ro.build.version.codename=REL
        """
          .trimIndent(),
      )
    val zeroSdkDir =
      writeBuildProp(
        tempFolder.newFolder("zero-sdk").toPath(),
        """
        ro.build.version.sdk=0
        ro.build.version.codename=REL
        """
          .trimIndent(),
      )
    val negativeSdkDir =
      writeBuildProp(
        tempFolder.newFolder("negative-sdk").toPath(),
        """
        ro.build.version.sdk=-5
        ro.build.version.codename=REL
        """
          .trimIndent(),
      )
    val invalidCodenameDir =
      writeBuildProp(
        tempFolder.newFolder("invalid-codename").toPath(),
        """
        ro.build.version.sdk=37
        ro.build.version.codename=invalid codename!
        """
          .trimIndent(),
      )
    val malformedEscapeDir =
      writeBuildProp(
        tempFolder.newFolder("malformed-escape").toPath(),
        "ro.build.version.sdk=\\uZZZZ\n",
      )

    assertThat(resolveLayoutlibAndroidVersion(nonIntDir.toString())).isEqualTo(expected)
    assertThat(resolveLayoutlibAndroidVersion(missingSdkDir.toString())).isEqualTo(expected)
    assertThat(resolveLayoutlibAndroidVersion(zeroSdkDir.toString())).isEqualTo(expected)
    assertThat(resolveLayoutlibAndroidVersion(negativeSdkDir.toString())).isEqualTo(expected)
    assertThat(resolveLayoutlibAndroidVersion(invalidCodenameDir.toString())).isEqualTo(expected)
    assertThat(resolveLayoutlibAndroidVersion(malformedEscapeDir.toString())).isEqualTo(expected)
  }

  @Test
  fun bundledLayoutlibBuildPropResolvesMatchingVersion() {
    val layoutlibDir = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val buildProp = layoutlibDir.resolve(SdkConstants.FN_BUILD_PROP)
    val rawSdkLine = Files.readAllLines(buildProp).firstOrNull { it.startsWith("ro.build.version.sdk=") }
    assertThat(rawSdkLine).isNotNull()
    val expectedSdk = rawSdkLine!!.substringAfter("ro.build.version.sdk=").trim().toInt()

    val version = resolveLayoutlibAndroidVersion(layoutlibDir.toString())

    assertThat(version.androidApiLevel.majorVersion).isAtLeast(34)
    assertThat(version.androidApiLevel.majorVersion).isEqualTo(expectedSdk)
  }

  @Test
  fun bootstrapConfiguresTargetAndModuleInfoFromLayoutlibBuildProp() {
    val layoutlibDir = TestUtils.resolveWorkspacePath("prebuilts/studio/layoutlib")
    val expectedVersion = resolveLayoutlibAndroidVersion(layoutlibDir.toString())

    val bootstrapper =
      RenderEnvironmentBootstrapper(
        fontsPath = null,
        resourceApkPath = null,
        namespace = "",
        classPath = emptyList(),
        projectClassPath = emptyList(),
        layoutlibPath = layoutlibDir.toString(),
      )
    bootstrapper.bootstrap().use { renderer ->
      val targetVersion = renderer.baseConfiguration.target?.version
      assertThat(targetVersion).isNotNull()
      assertThat(targetVersion!!.androidApiLevel.majorVersion).isAtLeast(34)
      assertThat(targetVersion).isEqualTo(expectedVersion)
      assertThat(renderer.baseConfiguration.settings.highestApiTarget?.version).isEqualTo(targetVersion)

      val moduleInfo = renderer.module.info
      assertThat(moduleInfo).isNotNull()
      assertThat(moduleInfo!!.minSdkVersion).isEqualTo(targetVersion)
      assertThat(moduleInfo.targetSdkVersion).isEqualTo(targetVersion)
      assertThat(moduleInfo.buildSdkVersion).isEqualTo(targetVersion)
    }
  }
}
