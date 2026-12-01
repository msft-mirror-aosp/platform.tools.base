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

package com.android.builder.dexing

import com.android.tools.r8.Version
import com.google.common.truth.Truth.assertThat
import java.util.UUID
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import org.junit.Assert.assertThrows
import org.junit.Test

/** Unit tests for [runIfR8ApiSupported]. */
class R8ApiSupportTest {

  private fun captureR8Warnings(block: () -> Unit): List<String> {
    val logger = Logger.getLogger("R8")
    val messages = mutableListOf<String>()
    val handler =
      object : Handler() {
        override fun publish(record: LogRecord) {
          if (record.level == Level.WARNING) messages.add(record.message)
        }

        override fun flush() {}

        override fun close() {}
      }
    logger.addHandler(handler)
    try {
      block()
    } finally {
      logger.removeHandler(handler)
    }
    return messages
  }

  @Test
  fun logsWarningOnlyForMissingR8Apis() {
    val expectedVersion = Version.getVersionString().substringBefore(' ')
    val firstFeature = "isolated splits (${UUID.randomUUID()})"
    val secondFeature = "configuration analysis reports (${UUID.randomUUID()})"
    var executed = false
    val warnings = captureR8Warnings {
      assertThat(runIfR8ApiSupported(firstFeature) { executed = true }).isTrue()
      assertThat(runIfR8ApiSupported(firstFeature) { throw NoSuchMethodError("missing") }).isFalse()
      assertThat(runIfR8ApiSupported(firstFeature) { throw NoSuchMethodError("missing again") }).isFalse()
      assertThat(
          runIfR8ApiSupported(secondFeature) {
            throw NoClassDefFoundError("com/android/tools/r8/ByteArrayConsumer")
          }
        )
        .isFalse()
    }
    assertThat(executed).isTrue()
    assertThat(warnings)
      .containsExactly(
        "R8 $expectedVersion does not support $firstFeature; ignoring",
        "R8 $expectedVersion does not support $secondFeature; ignoring",
      )
      .inOrder()
  }

  @Test
  fun rethrowsNonR8ClassDefAndOtherLinkageErrors() {
    val missingDep = NoClassDefFoundError("com/example/BrokenDependency")
    val verifyError = VerifyError("bad")
    val warnings = captureR8Warnings {
      assertThat(assertThrows(NoClassDefFoundError::class.java) { runIfR8ApiSupported("f") { throw missingDep } })
        .isSameInstanceAs(missingDep)
      assertThat(assertThrows(VerifyError::class.java) { runIfR8ApiSupported("f") { throw verifyError } }).isSameInstanceAs(verifyError)
    }
    assertThat(warnings).isEmpty()
  }
}
