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

import com.android.build.api.variant.SigningCertificate
import com.android.build.api.variant.SigningConfigInfo
import com.android.build.gradle.internal.dsl.SigningConfig as DslSigningConfig
import com.android.build.gradle.internal.fixtures.FakeGradleDirectory
import com.android.build.gradle.internal.services.createDslServices
import com.android.build.gradle.internal.services.createVariantPropertiesApiServices
import com.android.ide.common.signing.KeystoreHelper
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import org.gradle.api.GradleException
import org.gradle.api.file.Directory
import org.gradle.api.provider.Property
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SigningConfigProviderTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  @Test
  fun testSetConfigProvider() {
    val services = createVariantPropertiesApiServices()
    val signingConfigImpl = SigningConfigImpl(null, services, 1, null)

    val expectedStoreFile = File("/path/to/test.keystore")
    val expectedStorePassword = "testStorePassword"
    val expectedKeyAlias = "testKeyAlias"
    val expectedKeyPassword = "testKeyPassword"
    val expectedStoreType = "JKS"

    val signingConfigInfo =
      SigningConfigInfo(
        storeFile = expectedStoreFile,
        storePassword = expectedStorePassword,
        keyAlias = expectedKeyAlias,
        keyPassword = expectedKeyPassword,
        storeType = expectedStoreType,
      )

    val provider = services.provider { signingConfigInfo }
    signingConfigImpl.from(provider)

    assertThat(signingConfigImpl.storeFile.get().absolutePath).isEqualTo(expectedStoreFile.absolutePath)
    assertThat(signingConfigImpl.storePassword.get()).isEqualTo(expectedStorePassword)
    assertThat(signingConfigImpl.keyAlias.get()).isEqualTo(expectedKeyAlias)
    assertThat(signingConfigImpl.keyPassword.get()).isEqualTo(expectedKeyPassword)
    assertThat(signingConfigImpl.storeType.get()).isEqualTo(expectedStoreType)
  }

  @Test
  fun testSetConfigProviderWithSlowFetch() {
    val services = createVariantPropertiesApiServices()
    val signingConfigImpl = SigningConfigImpl(null, services, 1, null)

    val expectedStoreFile = File("/path/to/test.keystore")
    val expectedStorePassword = "slowTestStorePassword"
    val expectedKeyAlias = "slowTestKeyAlias"
    val expectedKeyPassword = "slowTestKeyPassword"

    fun fetchProperties(): Map<String, String> {
      Thread.sleep(100)
      return mapOf(
        "storeFile" to expectedStoreFile.absolutePath,
        "storePassword" to expectedStorePassword,
        "keyAlias" to expectedKeyAlias,
        "keyPassword" to expectedKeyPassword,
      )
    }

    signingConfigImpl.from(
      services.provider {
        val slowFetch = fetchProperties()
        SigningConfigInfo(
          File(slowFetch["storeFile"] as String),
          slowFetch["storePassword"] as String,
          slowFetch["keyAlias"] as String,
          slowFetch["keyPassword"] as String,
          java.security.KeyStore.getDefaultType(),
        )
      }
    )

    assertThat(signingConfigImpl.storeFile.get().absolutePath).isEqualTo(expectedStoreFile.absolutePath)
    assertThat(signingConfigImpl.storePassword.get()).isEqualTo(expectedStorePassword)
    assertThat(signingConfigImpl.keyAlias.get()).isEqualTo(expectedKeyAlias)
    assertThat(signingConfigImpl.keyPassword.get()).isEqualTo(expectedKeyPassword)
    assertThat(signingConfigImpl.storeType.get()).isEqualTo("pkcs12")
  }

  @Test
  fun testHasConfigLazyEvaluation() {
    val services = createVariantPropertiesApiServices()
    val signingConfigImpl = SigningConfigImpl(null, services, 1, null)

    var slowFetchCalled = false
    val expectedStoreFile = File("/path/to/test.keystore")
    val expectedStorePassword = "lazyTestStorePassword"
    val expectedKeyAlias = "lazyTestKeyAlias"
    val expectedKeyPassword = "lazyTestKeyPassword"

    signingConfigImpl.from(
      services.provider {
        slowFetchCalled = true
        SigningConfigInfo(
          expectedStoreFile,
          expectedStorePassword,
          expectedKeyAlias,
          expectedKeyPassword,
          java.security.KeyStore.getDefaultType(),
        )
      }
    )

    // hasConfig() and isSigningReady() should be true since provider is set,
    // but they should NOT evaluate the provider (which would set slowFetchCalled to true)
    assertThat(signingConfigImpl.hasConfig()).isTrue()
    assertThat(slowFetchCalled).isFalse()

    // Only when we resolve the property values should the provider be evaluated
    assertThat(signingConfigImpl.storeFile.get().absolutePath).isEqualTo(expectedStoreFile.absolutePath)
    assertThat(slowFetchCalled).isTrue()
  }

  @Test
  fun testFromProviderClearsNameWhenOverridingDslSigningConfig() {
    val dslServices = createDslServices()
    val dslSigningConfig = dslServices.newDecoratedInstance(DslSigningConfig::class.java, "release", dslServices)
    dslSigningConfig.enableV3Signing = true

    val services = createVariantPropertiesApiServices()
    val signingConfigImpl = SigningConfigImpl(dslSigningConfig, services, 28, null)

    assertThat(signingConfigImpl.name).isEqualTo("release")
    assertThat(signingConfigImpl.hasConfig()).isTrue()

    var providerEvaluated = false
    val provider = services.provider {
      providerEvaluated = true
      SigningConfigInfo(
        storeFile = File("/path/to/test.keystore"),
        storePassword = "testStorePassword",
        keyAlias = "testKeyAlias",
        keyPassword = "testKeyPassword",
        storeType = "JKS",
      )
    }
    signingConfigImpl.from(provider)

    assertThat(signingConfigImpl.name).isNull()
    assertThat(signingConfigImpl.hasConfig()).isTrue()
    assertThat(providerEvaluated).isFalse()
    assertThat(signingConfigImpl.enableV3Signing.get()).isTrue()
    assertThat(signingConfigImpl.storeFile.get().absolutePath).isEqualTo(File("/path/to/test.keystore").absolutePath)
    assertThat(providerEvaluated).isTrue()
  }

  @Test
  fun testFromDslSigningConfigRestoresNameAndClearsProviderState() {
    val dslServices = createDslServices()
    val incompleteDsl = dslServices.newDecoratedInstance(DslSigningConfig::class.java, "incompleteRelease", dslServices)

    val services = createVariantPropertiesApiServices()
    val signingConfigImpl = SigningConfigImpl(null, services, 28, null)
    signingConfigImpl.from(
      services.provider {
        SigningConfigInfo(
          storeFile = File("/path/to/test.keystore"),
          storePassword = "testStorePassword",
          keyAlias = "testKeyAlias",
          keyPassword = "testKeyPassword",
          storeType = "JKS",
        )
      }
    )

    assertThat(signingConfigImpl.name).isNull()

    signingConfigImpl.from(incompleteDsl)

    assertThat(signingConfigImpl.name).isEqualTo("incompleteRelease")
    assertThat(signingConfigImpl.hasConfig()).isTrue()
    assertThat(signingConfigImpl.storeFile.orNull).isNull()
  }

  @Test
  fun testCertificateAbsentWhenNoSigningConfig() {
    val services = createVariantPropertiesApiServices()
    val withoutValidation = SigningConfigImpl(null, services, 28, null)
    assertThat(withoutValidation.certificate.isPresent).isFalse()
    assertThat(withoutValidation.certificate.orNull).isNull()

    val presentValidation = services.provider<Directory> { FakeGradleDirectory(temporaryFolder.root) }
    val withValidation = SigningConfigImpl(null, services, 28, null, presentValidation)
    assertThat(withValidation.certificate.isPresent).isFalse()
    assertThat(withValidation.certificate.orNull).isNull()
  }

  @Test
  fun testCertificateAbsentWhenValidationArtifactAbsent() {
    val services = createVariantPropertiesApiServices()
    val absentValidation = services.provider<Directory> { null }
    var providerEvaluated = false
    val signingConfigImpl = SigningConfigImpl(null, services, 28, null, absentValidation)
    signingConfigImpl.from(
      services.provider {
        providerEvaluated = true
        SigningConfigInfo(File("/nonexistent.jks"), "storePass", "alias", "keyPass", "jks")
      }
    )

    assertThat(signingConfigImpl.certificate.isPresent).isFalse()
    assertThat(signingConfigImpl.certificate.orNull).isNull()
    assertThat(providerEvaluated).isFalse()
  }

  @Test
  fun testCertificateFromDslSigningConfig() {
    val keystoreFile = File(temporaryFolder.root, "dsl.jks")
    KeystoreHelper.createNewStore("jks", keystoreFile, "storePass", "keyPass", "keyAlias", "CN=DSL Cert", 100)
    val expectedBytes = KeystoreHelper.getCertificateInfo("jks", keystoreFile, "storePass", "keyPass", "keyAlias").certificate.encoded

    val dslServices = createDslServices()
    val dslSigningConfig =
      dslServices.newDecoratedInstance(DslSigningConfig::class.java, "release", dslServices).apply {
        storeFile = keystoreFile
        storePassword = "storePass"
        keyAlias = "keyAlias"
        keyPassword = "keyPass"
        storeType = "jks"
      }

    val services = createVariantPropertiesApiServices()
    val presentValidation = services.provider<Directory> { FakeGradleDirectory(temporaryFolder.root) }
    val signingConfigImpl = SigningConfigImpl(dslSigningConfig, services, 28, null, presentValidation)

    val actualCert = signingConfigImpl.certificate.get()
    val actualBytes = actualCert.encoded
    assertThat(actualBytes).isEqualTo(expectedBytes)
    // Verify callers receive defensive copies so mutating one read cannot affect subsequent reads,
    // including repeated reads on the same memoized SigningCertificate instance.
    actualBytes[0] = (actualBytes[0].toInt() xor 0xFF).toByte()
    assertThat(actualCert.encoded).isEqualTo(expectedBytes)
    assertThat(signingConfigImpl.certificate.get().encoded).isEqualTo(expectedBytes)

    val parsed = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(expectedBytes)) as X509Certificate
    assertThat(parsed.subjectX500Principal.name).isEqualTo("CN=DSL Cert")
  }

  @Test
  fun testCertificateFromProviderIsLazyAndReflectsOverride() {
    val keystoreA = File(temporaryFolder.root, "a.jks")
    val keystoreB = File(temporaryFolder.root, "b.jks")
    KeystoreHelper.createNewStore("jks", keystoreA, "storePassA", "keyPassA", "aliasA", "CN=Cert A", 100)
    KeystoreHelper.createNewStore("jks", keystoreB, "storePassB", "keyPassB", "aliasB", "CN=Cert B", 100)
    val expectedA = KeystoreHelper.getCertificateInfo("jks", keystoreA, "storePassA", "keyPassA", "aliasA").certificate.encoded
    val expectedB = KeystoreHelper.getCertificateInfo("jks", keystoreB, "storePassB", "keyPassB", "aliasB").certificate.encoded

    val dslServices = createDslServices()
    val dslA =
      dslServices.newDecoratedInstance(DslSigningConfig::class.java, "release", dslServices).apply {
        storeFile = keystoreA
        storePassword = "storePassA"
        keyAlias = "aliasA"
        keyPassword = "keyPassA"
        storeType = "jks"
      }

    val services = createVariantPropertiesApiServices()
    val presentValidation = services.provider<Directory> { FakeGradleDirectory(temporaryFolder.root) }
    val signingConfigImpl = SigningConfigImpl(dslA, services, 28, null, presentValidation)
    val certProvider = signingConfigImpl.certificate

    var providerEvaluated = false
    signingConfigImpl.from(
      services.provider {
        providerEvaluated = true
        SigningConfigInfo(keystoreB, "storePassB", "aliasB", "keyPassB", "jks")
      }
    )

    assertThat(providerEvaluated).isFalse()
    assertThat(certProvider.get().encoded).isEqualTo(expectedB)
    assertThat(providerEvaluated).isTrue()

    // Also verify overriding a provider back to a DSL signing config before reading.
    val secondImpl = SigningConfigImpl(null, services, 28, null, presentValidation)
    val secondCertProvider = secondImpl.certificate
    var secondProviderEvaluated = false
    secondImpl.from(
      services.provider {
        secondProviderEvaluated = true
        SigningConfigInfo(keystoreB, "storePassB", "aliasB", "keyPassB", "jks")
      }
    )
    secondImpl.from(dslA)
    assertThat(secondCertProvider.get().encoded).isEqualTo(expectedA)
    assertThat(secondProviderEvaluated).isFalse()
  }

  @Test
  fun testCertificateThrowsGradleExceptionWithoutLeakingPasswords() {
    val keystoreFile = File(temporaryFolder.root, "creds.jks")
    KeystoreHelper.createNewStore("jks", keystoreFile, "secretStorePass", "secretKeyPass", "alias", "CN=Creds", 100)

    val services = createVariantPropertiesApiServices()
    val wrongPassImpl = SigningConfigImpl(null, services, 28, null)
    wrongPassImpl.from(services.provider { SigningConfigInfo(keystoreFile, "wrongStorePass", "alias", "wrongKeyPass", "jks") })

    val wrongPassError = assertThrows(GradleException::class.java) { wrongPassImpl.certificate.get() }
    generateSequence<Throwable>(wrongPassError) { it.cause }
      .forEach { throwable ->
        assertThat(throwable.message ?: "").doesNotContain("wrongStorePass")
        assertThat(throwable.message ?: "").doesNotContain("wrongKeyPass")
      }

    val missingFile = File(temporaryFolder.root, "missing.jks")
    val missingFileImpl = SigningConfigImpl(null, services, 28, null)
    missingFileImpl.from(services.provider { SigningConfigInfo(missingFile, "secretStorePass", "alias", "secretKeyPass", "jks") })
    val missingFileError = assertThrows(GradleException::class.java) { missingFileImpl.certificate.get() }
    assertThat(missingFileError.message).contains(missingFile.absolutePath)
  }

  @Test
  fun testCertificateProviderDisallowsChanges() {
    val services = createVariantPropertiesApiServices()
    val signingConfigImpl = SigningConfigImpl(null, services, 28, null)
    @Suppress("UNCHECKED_CAST") val asProperty = signingConfigImpl.certificate as Property<SigningCertificate>
    assertThrows(IllegalStateException::class.java) { asProperty.set(SigningCertificateImpl(byteArrayOf(1, 2, 3))) }
  }

  @Test
  fun testSigningCertificateImplValueSemanticsAndDefensiveCopy() {
    val input = byteArrayOf(1, 2, 3)
    val certA = SigningCertificateImpl(input)
    input[0] = 9
    assertThat(certA.encoded).isEqualTo(byteArrayOf(1, 2, 3))

    val certB = SigningCertificateImpl(byteArrayOf(1, 2, 3))
    val certC = SigningCertificateImpl(byteArrayOf(4, 5, 6))
    assertThat(certA).isEqualTo(certB)
    assertThat(certA.hashCode()).isEqualTo(certB.hashCode())
    assertThat(certA).isNotEqualTo(certC)
    assertThat(certA.toString()).isEqualTo("SigningCertificate(encodedSize=3)")

    val serialized = ByteArrayOutputStream().apply { ObjectOutputStream(this).use { it.writeObject(certA) } }.toByteArray()
    val deserialized = ObjectInputStream(ByteArrayInputStream(serialized)).use { it.readObject() } as SigningCertificate
    assertThat(deserialized).isEqualTo(certA)
    val deserializedBytes = deserialized.encoded
    assertThat(deserializedBytes).isEqualTo(byteArrayOf(1, 2, 3))
    deserializedBytes[0] = 7
    assertThat(deserialized.encoded).isEqualTo(byteArrayOf(1, 2, 3))
  }
}
