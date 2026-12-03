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

package com.android.build.gradle.integration.application

import com.android.build.gradle.integration.common.fixture.BaseGradleExecutor
import com.android.build.gradle.integration.common.fixture.project.ApkSelector
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.BuildFileType
import com.android.build.gradle.integration.common.fixture.project.builder.GradleBuildDefinition
import com.android.build.gradle.integration.common.utils.SigningHelper
import com.android.ide.common.signing.KeystoreHelper
import com.android.testutils.apk.Apk
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Properties
import org.junit.Rule
import org.junit.Test

class SigningConfigCertificateTest {

  @get:Rule
  val rule = GradleRule.from {
    buildFileType = BuildFileType.KTS
    androidApplication {}
  }

  @Test
  fun testDefaultDebugAndUnsignedReleaseCertificate() {
    val build = rule.build
    val app = build.androidApplication()

    app.files
      .update("build.gradle.kts")
      .append(
        """
      $READ_CERT_TASK_DECL

      android {
          compileSdk = ${GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION}
      }
      androidComponents {
          onVariants { variant ->
              val capName = variant.name.replaceFirstChar { it.uppercaseChar() }
              tasks.register<ReadCertificateTask>("read${'$'}{capName}Certificate") {
                  certificate.set(variant.signingConfig.certificate)
                  outputFile.set(layout.buildDirectory.file("cert/${'$'}{variant.name}.der"))
              }
          }
      }
      """
          .trimIndent()
      )

    val executor = build.executor.withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.ON)
    val debugResult = executor.run(":app:readDebugCertificate")
    assertThat(debugResult.didWorkTasks).contains(":app:validateSigningDebug")
    assertThat(debugResult.tasks).doesNotContain(":app:packageDebug")

    val debugCertBytes = app.buildDir.resolve("cert/debug.der").toFile().readBytes()
    executor.run(":app:assembleDebug")
    val apkPath = app.getApkLocationForCopy(ApkSelector.DEBUG)
    val apkCertBytes = SigningHelper.assertApkSignaturesVerify(Apk(apkPath), 30).signerCertificates.first().encoded
    assertThat(debugCertBytes).isEqualTo(apkCertBytes)

    val releaseResult = executor.run(":app:readReleaseCertificate")
    assertThat(releaseResult.tasks).doesNotContain(":app:validateSigningRelease")
    assertThat(app.buildDir.resolve("cert/release.der").toFile().readText()).isEqualTo("ABSENT")
  }

  @Test
  fun testDslSigningConfigAndKeystoreReplacementWithProjectIsolation() {
    val build = rule.build { settings { enableFeaturePreview("STABLE_CONFIGURATION_CACHE") } }
    val app = build.androidApplication()

    val keystoreA = build.directory.resolve("keystoreA.jks").toFile()
    val keystoreB = build.directory.resolve("keystoreB.jks").toFile()
    KeystoreHelper.createNewStore("jks", keystoreA, "storePass", "keyPass", "keyAlias", "CN=Keystore A", 100)
    KeystoreHelper.createNewStore("jks", keystoreB, "storePass", "keyPass", "keyAlias", "CN=Keystore B", 100)
    val expectedA = KeystoreHelper.getCertificateInfo("jks", keystoreA, "storePass", "keyPass", "keyAlias").certificate.encoded
    val expectedB = KeystoreHelper.getCertificateInfo("jks", keystoreB, "storePass", "keyPass", "keyAlias").certificate.encoded

    app.files
      .update("build.gradle.kts")
      .append(
        """
      $READ_CERT_TASK_DECL

      android {
          compileSdk = ${GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION}
          signingConfigs {
              create("release") {
                  storeFile = file("${keystoreA.invariantSeparatorsPath}")
                  storePassword = "storePass"
                  keyAlias = "keyAlias"
                  keyPassword = "keyPass"
                  storeType = "jks"
              }
          }
          buildTypes {
              release {
                  signingConfig = signingConfigs.getByName("release")
              }
          }
      }
      androidComponents {
          onVariants(selector().withName("release")) { variant ->
              tasks.register<ReadCertificateTask>("readReleaseCertificate") {
                  certificate.set(variant.signingConfig.certificate)
                  outputFile.set(layout.buildDirectory.file("cert/release.der"))
              }
          }
      }
      """
          .trimIndent()
      )

    val executor = build.executor.withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.PROJECT_ISOLATION)
    val outFile = app.buildDir.resolve("cert/release.der").toFile()

    val result1 = executor.run(":app:readReleaseCertificate")
    result1.assertConfigurationCacheMiss()
    assertThat(result1.didWorkTasks).contains(":app:readReleaseCertificate")
    assertThat(outFile.readBytes()).isEqualTo(expectedA)

    val result2 = executor.run(":app:readReleaseCertificate")
    result2.assertConfigurationCacheHit()
    assertThat(result2.upToDateTasks).contains(":app:readReleaseCertificate")

    // Replace keystore in place and verify config cache hit still detects the updated certificate.
    assertThat(keystoreA.delete()).isTrue()
    assertThat(keystoreB.renameTo(keystoreA)).isTrue()

    val result3 = executor.run(":app:readReleaseCertificate")
    result3.assertConfigurationCacheHit()
    assertThat(result3.didWorkTasks).contains(":app:readReleaseCertificate")
    assertThat(outFile.readBytes()).isEqualTo(expectedB)
  }

  @Test
  fun testProviderOverrideInLaterOnVariantsIsLazyAndConfigCacheCompatible() {
    val build = rule.build
    val app = build.androidApplication()

    val keystoreA = build.directory.resolve("keystoreA.jks").toFile()
    val keystoreB = build.directory.resolve("keystoreB.jks").toFile()
    KeystoreHelper.createNewStore("jks", keystoreA, "storePass", "keyPass", "keyAlias", "CN=Provider A", 100)
    KeystoreHelper.createNewStore("jks", keystoreB, "storePass", "keyPass", "keyAlias", "CN=Provider B", 100)
    val expectedA = KeystoreHelper.getCertificateInfo("jks", keystoreA, "storePass", "keyPass", "keyAlias").certificate.encoded
    val expectedB = KeystoreHelper.getCertificateInfo("jks", keystoreB, "storePass", "keyPass", "keyAlias").certificate.encoded

    val propsFile = build.directory.resolve("signing.properties").toFile()
    Properties()
      .apply {
        setProperty("storeFile", keystoreA.absolutePath)
        setProperty("storePassword", "storePass")
        setProperty("keyAlias", "keyAlias")
        setProperty("keyPassword", "keyPass")
        setProperty("storeType", "jks")
      }
      .also { props -> propsFile.outputStream().use { props.store(it, null) } }

    app.files.update("build.gradle.kts").transform { original ->
      """
      import com.android.build.api.variant.SigningConfigInfo
      import java.util.Properties

      """
        .trimIndent() +
        original +
        """
        $READ_CERT_TASK_DECL

        abstract class SigningConfigValueSource : ValueSource<SigningConfigInfo, SigningConfigValueSource.Params> {
            interface Params : ValueSourceParameters {
                val propertiesFile: RegularFileProperty
            }
            override fun obtain(): SigningConfigInfo? {
                println("=== SigningConfigValueSource.obtain() called ===")
                val file = parameters.propertiesFile.orNull?.asFile ?: return null
                if (!file.exists()) return null
                val props = Properties().apply { file.inputStream().use { load(it) } }
                return SigningConfigInfo(
                    File(props.getProperty("storeFile")),
                    props.getProperty("storePassword"),
                    props.getProperty("keyAlias"),
                    props.getProperty("keyPassword"),
                    props.getProperty("storeType"),
                )
            }
        }

        android {
            compileSdk = ${GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION}
        }
        androidComponents {
            // Consumer registers before the plugin that supplies the lazy signing config.
            onVariants(selector().withName("release")) { variant ->
                tasks.register<ReadCertificateTask>("readReleaseCertificate") {
                    certificate.set(variant.signingConfig.certificate)
                    outputFile.set(layout.buildDirectory.file("cert/release.der"))
                }
            }
            onVariants(selector().withName("release")) { variant ->
                val lazySigningConfig = providers.of(SigningConfigValueSource::class.java) {
                    parameters.propertiesFile.set(layout.projectDirectory.file("../signing.properties"))
                }
                variant.signingConfig.from(lazySigningConfig)
            }
        }
        """
          .trimIndent()
    }

    val executor = build.executor.withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.ON)
    val outFile = app.buildDir.resolve("cert/release.der").toFile()
    val helpResult = executor.run("help")
    helpResult.assertOutputDoesNotContain("=== SigningConfigValueSource.obtain() called ===")
    assertThat(outFile.exists()).isFalse()

    val result1 = executor.run(":app:readReleaseCertificate")
    result1.assertConfigurationCacheMiss()
    assertThat(outFile.readBytes()).isEqualTo(expectedA)

    assertThat(keystoreA.delete()).isTrue()
    assertThat(keystoreB.renameTo(keystoreA)).isTrue()

    val result2 = executor.run(":app:readReleaseCertificate")
    result2.assertConfigurationCacheHit()
    assertThat(result2.didWorkTasks).contains(":app:readReleaseCertificate")
    assertThat(outFile.readBytes()).isEqualTo(expectedB)
  }

  @Test
  fun testDslOverrideInLaterOnVariantsAndDeviceTest() {
    val build = rule.build
    val app = build.androidApplication()

    val customKeystore = build.directory.resolve("custom.jks").toFile()
    KeystoreHelper.createNewStore("jks", customKeystore, "storePass", "keyPass", "customAlias", "CN=Custom Override", 100)
    val expectedCustom = KeystoreHelper.getCertificateInfo("jks", customKeystore, "storePass", "keyPass", "customAlias").certificate.encoded

    app.files
      .update("build.gradle.kts")
      .append(
        """
      $READ_CERT_TASK_DECL

      android {
          compileSdk = ${GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION}
          signingConfigs {
              create("custom") {
                  storeFile = file("${customKeystore.invariantSeparatorsPath}")
                  storePassword = "storePass"
                  keyAlias = "customAlias"
                  keyPassword = "keyPass"
                  storeType = "jks"
              }
          }
      }
      androidComponents {
          onVariants(selector().withName("release")) { variant ->
              tasks.register<ReadCertificateTask>("readReleaseCertificate") {
                  certificate.set(variant.signingConfig.certificate)
                  outputFile.set(layout.buildDirectory.file("cert/release.der"))
              }
          }
          onVariants(selector().withName("release")) { variant ->
              variant.signingConfig.from(android.signingConfigs.getByName("custom"))
          }
          onVariants(selector().withName("debug")) { variant ->
              val deviceTest = variant.deviceTests.values.single()
              tasks.register<ReadCertificateTask>("readDebugAndroidTestCertificate") {
                  certificate.set(deviceTest.signingConfig!!.certificate)
                  outputFile.set(layout.buildDirectory.file("cert/debugAndroidTest.der"))
              }
          }
      }
      """
          .trimIndent()
      )

    val executor = build.executor.withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.ON)
    executor.run(":app:readReleaseCertificate", ":app:readDebugAndroidTestCertificate")

    assertThat(app.buildDir.resolve("cert/release.der").toFile().readBytes()).isEqualTo(expectedCustom)
    val androidTestCertBytes = app.buildDir.resolve("cert/debugAndroidTest.der").toFile().readBytes()
    val androidTestCert =
      CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(androidTestCertBytes)) as X509Certificate
    assertThat(androidTestCert.subjectX500Principal.name).contains("Android Debug")
  }

  @Test
  fun testTaskBackedProviderOverrideWithConfigCache() {
    val build = rule.build
    val app = build.androidApplication()

    val sourceKeystore = build.directory.resolve("source.jks").toFile()
    KeystoreHelper.createNewStore("jks", sourceKeystore, "storePass", "keyPass", "taskAlias", "CN=Task Generated", 100)
    val expectedBytes = KeystoreHelper.getCertificateInfo("jks", sourceKeystore, "storePass", "keyPass", "taskAlias").certificate.encoded

    app.files.update("build.gradle.kts").transform { original ->
      """
      import com.android.build.api.variant.SigningConfigInfo

      """
        .trimIndent() +
        original +
        """
        $READ_CERT_TASK_DECL

        abstract class CopyKeystoreTask : DefaultTask() {
            @get:InputFile
            abstract val sourceFile: RegularFileProperty

            @get:OutputFile
            abstract val outputFile: RegularFileProperty

            @TaskAction
            fun run() {
                val out = outputFile.get().asFile
                out.parentFile.mkdirs()
                sourceFile.get().asFile.copyTo(out, overwrite = true)
            }
        }

        android {
            compileSdk = ${GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION}
        }
        androidComponents {
            onVariants(selector().withName("release")) { variant ->
                tasks.register<ReadCertificateTask>("readReleaseCertificate") {
                    certificate.set(variant.signingConfig.certificate)
                    outputFile.set(layout.buildDirectory.file("cert/release.der"))
                }
            }
            onVariants(selector().withName("release")) { variant ->
                val copyTask = tasks.register<CopyKeystoreTask>("copyReleaseKeystore") {
                    sourceFile.set(file("${sourceKeystore.invariantSeparatorsPath}"))
                    outputFile.set(layout.buildDirectory.file("generated-keystore/release.jks"))
                }
                variant.signingConfig.from(
                    copyTask.flatMap { it.outputFile }.map { regFile ->
                        SigningConfigInfo(regFile.asFile, "storePass", "taskAlias", "keyPass", "jks")
                    }
                )
            }
        }
        """
          .trimIndent()
    }

    val executor = build.executor.withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.ON)
    val result = executor.run(":app:readReleaseCertificate")
    assertThat(result.didWorkTasks).contains(":app:copyReleaseKeystore")
    assertThat(result.didWorkTasks).contains(":app:validateSigningRelease")
    assertThat(app.buildDir.resolve("cert/release.der").toFile().readBytes()).isEqualTo(expectedBytes)
  }

  @Test
  fun testConfigurationTimeReadDisallowed() {
    val build = rule.build
    val app = build.androidApplication()

    app.files
      .update("build.gradle.kts")
      .append(
        """
      android {
          compileSdk = ${GradleBuildDefinition.DEFAULT_COMPILE_SDK_VERSION}
      }
      androidComponents {
          onVariants(selector().withName("debug")) { variant ->
              variant.signingConfig.certificate.orNull
          }
      }
      """
          .trimIndent()
      )

    val failure = build.executor.expectFailure().run("help")
    failure.assertErrorContains("Cannot query the value of this property because configuration of project ':app' has not completed yet.")
  }

  companion object {
    private const val READ_CERT_TASK_DECL =
      """
      abstract class ReadCertificateTask : DefaultTask() {
          @get:Input
          @get:Optional
          abstract val certificate: Property<com.android.build.api.variant.SigningCertificate>

          @get:OutputFile
          abstract val outputFile: RegularFileProperty

          @TaskAction
          fun run() {
              val out = outputFile.get().asFile
              out.parentFile.mkdirs()
              val bytes = certificate.orNull?.encoded
              if (bytes == null) {
                  out.writeText("ABSENT")
              } else {
                  out.writeBytes(bytes)
              }
          }
      }
      """
  }
}
