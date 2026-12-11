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

package com.android.build.gradle.integration.cacheability

import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.BuildFileType
import com.android.build.gradle.integration.common.fixture.project.builder.GradleBuildDefinition
import com.android.build.gradle.integration.common.utils.SigningHelper
import com.android.ide.common.signing.KeystoreHelper
import com.android.testutils.apk.Apk
import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BundleToApkCacheabilityTest {

  @get:Rule val tempDir = TemporaryFolder()

  @get:Rule val rule1 = GradleRule.from(folderName = "projectCopy1") { createProject() }

  @get:Rule val rule2 = GradleRule.from(folderName = "projectCopy2") { createProject() }

  private fun GradleBuildDefinition.createProject() {
    buildFileType = BuildFileType.KTS
    androidApplication {
      android {
        defaultConfig.minSdk = 21
        defaultConfig.versionCode = 1
      }
    }
  }

  private fun prepareBuild(rule: GradleRule, cacheDir: Path) =
    rule
      .build { settings { enableLocalCache(cacheDir) } }
      .apply {
        androidApplication()
          .files
          .update("build.gradle.kts")
          .append(
            """
        android {
            signingConfigs {
                create("myConfig") {
                    storeFile = file("keystore.jks")
                    storePassword = "$STORE_PASSWORD"
                    keyAlias = "$KEY_ALIAS"
                    keyPassword = "$KEY_PASSWORD"
                }
            }
            buildTypes {
                debug {
                    signingConfig = signingConfigs.getByName("myConfig")
                }
            }
        }
        """
              .trimIndent()
          )
      }

  @Test
  fun packageUniversalApkIsCacheable() {
    val cacheDir = tempDir.newFolder("build-cache").toPath()
    val build1 = prepareBuild(rule1, cacheDir)
    val build2 = prepareBuild(rule2, cacheDir)

    val keystore1 = build1.directory.resolve("app/keystore.jks").toFile()
    KeystoreHelper.createNewStore("jks", keystore1, STORE_PASSWORD, KEY_PASSWORD, KEY_ALIAS, "CN=Keystore A", 100)
    keystore1.copyTo(build2.directory.resolve("app/keystore.jks").toFile(), overwrite = true)

    build1.executor.withArgument("--build-cache").run(":app:makeApkFromBundleForDebug", ":app:packageDebugUniversalApk").apply {
      assertTask(":app:makeApkFromBundleForDebug").didWork()
      assertTask(":app:packageDebugUniversalApk").didWork()
    }
    build2.executor.withArgument("--build-cache").run(":app:makeApkFromBundleForDebug", ":app:packageDebugUniversalApk").apply {
      assertTask(":app:makeApkFromBundleForDebug").wasFromCache()
      assertTask(":app:packageDebugUniversalApk").wasFromCache()
    }
  }

  @Test
  fun keystoreContentChangeInvalidatesCache() {
    val cacheDir = tempDir.newFolder("build-cache").toPath()
    val build1 = prepareBuild(rule1, cacheDir)
    val build2 = prepareBuild(rule2, cacheDir)

    KeystoreHelper.createNewStore(
      "jks",
      build1.directory.resolve("app/keystore.jks").toFile(),
      STORE_PASSWORD,
      KEY_PASSWORD,
      KEY_ALIAS,
      "CN=Keystore A",
      100,
    )
    KeystoreHelper.createNewStore(
      "jks",
      build2.directory.resolve("app/keystore.jks").toFile(),
      STORE_PASSWORD,
      KEY_PASSWORD,
      KEY_ALIAS,
      "CN=Keystore B",
      100,
    )

    build1.executor.withArgument("--build-cache").run(":app:makeApkFromBundleForDebug", ":app:packageDebugUniversalApk").apply {
      assertTask(":app:makeApkFromBundleForDebug").didWork()
      assertTask(":app:packageDebugUniversalApk").didWork()
    }
    build2.executor.withArgument("--build-cache").run(":app:makeApkFromBundleForDebug", ":app:packageDebugUniversalApk").apply {
      assertTask(":app:makeApkFromBundleForDebug").didWork()
      assertTask(":app:packageDebugUniversalApk").didWork()
    }

    val apksFile = build2.directory.resolve("app/build/intermediates/apks_from_bundle/debug/makeApkFromBundleForDebug/bundle.apks").toFile()
    val extractedSplitApk = tempDir.newFile("split.apk").toPath()
    ZipFile(apksFile).use { zip ->
      val apkEntry = zip.entries().asSequence().first { it.name.endsWith(".apk") }
      zip.getInputStream(apkEntry).use { input -> Files.copy(input, extractedSplitApk, StandardCopyOption.REPLACE_EXISTING) }
    }
    Apk(extractedSplitApk).use { apk ->
      val result = SigningHelper.assertApkSignaturesVerify(apk, 21)
      assertThat(result.signerCertificates.first().subjectX500Principal.name).isEqualTo("CN=Keystore B")
    }

    val universalApk = build2.directory.resolve("app/build/outputs/apk_from_bundle/debug/app-debug-universal.apk")
    Apk(universalApk).use { apk ->
      val result = SigningHelper.assertApkSignaturesVerify(apk, 21)
      assertThat(result.signerCertificates.first().subjectX500Principal.name).isEqualTo("CN=Keystore B")
    }
  }

  @Test
  fun universalApkCacheEntryPreservesSiblingsAndIgnoresOutputFileName() {
    val cacheDir = tempDir.newFolder("build-cache").toPath()
    val build1 = prepareBuild(rule1, cacheDir)
    val build2 = prepareBuild(rule2, cacheDir)
    build2.androidApplication().files.update("build.gradle.kts").append("\nbase.archivesName.set(\"renamed\")\n")

    val keystore1 = build1.directory.resolve("app/keystore.jks").toFile()
    KeystoreHelper.createNewStore("jks", keystore1, STORE_PASSWORD, KEY_PASSWORD, KEY_ALIAS, "CN=Keystore A", 100)
    keystore1.copyTo(build2.directory.resolve("app/keystore.jks").toFile(), overwrite = true)

    val outputDir1 = build1.directory.resolve("app/build/outputs/apk_from_bundle/debug")
    val keep1 = outputDir1.resolve("keep1.txt")
    Files.createDirectories(outputDir1)
    Files.writeString(keep1, "keep1")

    build1.executor.withArgument("--build-cache").run(":app:packageDebugUniversalApk").apply {
      assertTask(":app:packageDebugUniversalApk").didWork()
    }
    assertThat(Files.exists(keep1)).isTrue()

    val outputDir2 = build2.directory.resolve("app/build/outputs/apk_from_bundle/debug")
    val keep2 = outputDir2.resolve("keep2.txt")
    Files.createDirectories(outputDir2)
    Files.writeString(keep2, "keep2")

    build2.executor.withArgument("--build-cache").run(":app:packageDebugUniversalApk").apply {
      assertTask(":app:packageDebugUniversalApk").wasFromCache()
    }
    assertThat(Files.exists(keep2)).isTrue()
    assertThat(Files.exists(outputDir2.resolve("keep1.txt"))).isFalse()
    assertThat(Files.exists(outputDir2.resolve("renamed-debug-universal.apk"))).isTrue()
  }

  companion object {
    private const val STORE_PASSWORD = "storePassword"
    private const val KEY_PASSWORD = "keyPassword"
    private const val KEY_ALIAS = "key0"
  }
}
