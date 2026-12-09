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
package com.android.ide.common.signing

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.EllipticCurve
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SigningKeyValidatorTest {

  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun rsa1024IsFlaggedAsWeakAcrossAllOverloads() {
    val keystoreFile = File(tempFolder.newFolder(), "weak_rsa.jks")
    KeystoreHelper.createNewStore(
      null,
      keystoreFile,
      "storePass",
      "keyPass",
      "weakKey",
      "CN=Weak Test",
      25,
      1024,
    )
    val info = KeystoreHelper.getCertificateInfo(null, keystoreFile, "storePass", "keyPass", "weakKey")
    val cert = info.certificate

    val result = SigningKeyValidator.validate(cert.publicKey)
    assertThat(result.isWeak).isTrue()
    assertThat(result.isStrong).isFalse()
    assertThat(result.algorithm).isEqualTo("RSA")
    assertThat(result.keySizeBits).isEqualTo(1024)
    assertThat(result.keyDescription()).isEqualTo("RSA (1024 bits)")
    assertThat(result.reason).contains("1024 bits")
    assertThat(result.reason).contains("2048 bits")
    assertThat(result.warningMessage).contains("RSA (1024 bits)")
    assertThat(result.warningMessage).contains("Play App Signing")
    assertThat(result.warningMessage).contains("v3")
    assertThat(result.warningMessage).contains(SigningKeyValidator.APP_SIGNING_DOCS_URL)

    assertThat(SigningKeyValidator.validate(cert)).isEqualTo(result)
    assertThat(SigningKeyValidator.validate(info)).isEqualTo(result)
  }

  @Test
  fun rsa2048And4096AreStrong() {
    for (bits in listOf(2048, 3072, 4096)) {
      val keyPair = generateRsaKeyPair(bits)
      val result = SigningKeyValidator.validate(keyPair.public)
      assertThat(result.isWeak).isFalse()
      assertThat(result.isStrong).isTrue()
      assertThat(result.algorithm).isEqualTo("RSA")
      assertThat(result.keySizeBits).isEqualTo(bits)
      assertThat(result.reason).isNull()
      assertThat(result.warningMessage).isNull()
    }
  }

  @Test
  fun ecBelow256IsFlaggedAsWeak() {
    for (bits in listOf(192, 224)) {
      val weakEcKey = createSyntheticEcPublicKey(bits)
      val result = SigningKeyValidator.validate(weakEcKey)
      assertThat(result.isWeak).isTrue()
      assertThat(result.algorithm).isEqualTo("EC")
      assertThat(result.keySizeBits).isEqualTo(bits)
      assertThat(result.keyDescription()).isEqualTo("EC ($bits bits)")
      assertThat(result.reason).contains("256 bits")
      assertThat(result.warningMessage).contains(SigningKeyValidator.APP_SIGNING_DOCS_URL)
    }
  }

  @Test
  fun ec256And384AreStrong() {
    for ((curve, expectedBits) in listOf("secp256r1" to 256, "secp384r1" to 384)) {
      val keyPair = generateEcKeyPair(curve)
      val result = SigningKeyValidator.validate(keyPair.public)
      assertThat(result.isWeak).isFalse()
      assertThat(result.isStrong).isTrue()
      assertThat(result.algorithm).isEqualTo("EC")
      assertThat(result.keySizeBits).isEqualTo(expectedBits)
      assertThat(result.reason).isNull()
      assertThat(result.warningMessage).isNull()
    }
  }

  @Test
  fun allDsaKeysAreFlaggedAsWeak() {
    for (bits in listOf(1024, 2048)) {
      val keyPair = generateDsaKeyPair(bits)
      val result = SigningKeyValidator.validate(keyPair.public)
      assertThat(result.isWeak).isTrue()
      assertThat(result.algorithm).isEqualTo("DSA")
      assertThat(result.keySizeBits).isEqualTo(bits)
      assertThat(result.keyDescription()).isEqualTo("DSA ($bits bits)")
      assertThat(result.reason).contains("DSA")
      assertThat(result.warningMessage).contains("DSA ($bits bits)")
      assertThat(result.warningMessage).contains("Play App Signing")
      assertThat(result.warningMessage).contains(SigningKeyValidator.APP_SIGNING_DOCS_URL)
    }
  }

  @Test
  fun unknownModernAlgorithmIsNotFlaggedAsWeak() {
    val customKey =
      object : PublicKey {
        override fun getAlgorithm(): String = "Ed25519"

        override fun getFormat(): String = "X.509"

        override fun getEncoded(): ByteArray = byteArrayOf(1, 2, 3)
      }
    val result = SigningKeyValidator.validate(customKey)
    assertThat(result.isWeak).isFalse()
    assertThat(result.algorithm).isEqualTo("Ed25519")
    assertThat(result.keySizeBits).isNull()
    assertThat(result.keyDescription()).isEqualTo("Ed25519")
  }

  private fun generateRsaKeyPair(bits: Int): KeyPair {
    val gen = KeyPairGenerator.getInstance("RSA")
    gen.initialize(bits)
    return gen.generateKeyPair()
  }

  private fun generateEcKeyPair(curveName: String): KeyPair {
    val gen = KeyPairGenerator.getInstance("EC")
    gen.initialize(ECGenParameterSpec(curveName))
    return gen.generateKeyPair()
  }

  private fun generateDsaKeyPair(bits: Int): KeyPair {
    val gen = KeyPairGenerator.getInstance("DSA")
    gen.initialize(bits)
    return gen.generateKeyPair()
  }

  private fun createSyntheticEcPublicKey(orderBits: Int): ECPublicKey {
    val order = BigInteger.ONE.shiftLeft(orderBits - 1).add(BigInteger.ONE)
    val curve = EllipticCurve(ECFieldFp(order), BigInteger.ONE, BigInteger.ONE)
    val spec = ECParameterSpec(curve, ECPoint(BigInteger.ONE, BigInteger.ONE), order, 1)
    return object : ECPublicKey {
      override fun getW(): ECPoint = ECPoint(BigInteger.ONE, BigInteger.ONE)

      override fun getParams(): ECParameterSpec = spec

      override fun getAlgorithm(): String = "EC"

      override fun getFormat(): String = "X.509"

      override fun getEncoded(): ByteArray = byteArrayOf()
    }
  }
}
