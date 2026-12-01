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

package com.android.build.gradle.internal.dexing

import com.android.builder.dexing.R8Version
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/** Unit tests for [wrapIsolatedR8Failures]. */
class WrapIsolatedR8FailuresTest {

  private fun expectedMessage(cause: Throwable): String {
    val shippedVersion = R8Version.VERSION_AGP_WAS_SHIPPED_WITH
    return "Failed to execute R8 via isolated ClassLoader (likely an incompatible R8 version; " +
      "AGP was compiled against R8 $shippedVersion). If you overrode the R8 version, remove the override or " +
      "use a compatible R8 version from the same major version: $cause"
  }

  @Test
  fun returnsResult() {
    assertThat(wrapIsolatedR8Failures { 42 }).isEqualTo(42)
  }

  @Test
  fun reportsLinkageErrorAsIncompatibleR8() {
    val cause = NoSuchMethodError("missing")
    val error = assertThrows(RuntimeException::class.java) { wrapIsolatedR8Failures { throw cause } }
    assertThat(error).hasMessageThat().isEqualTo(expectedMessage(cause))
    assertThat(error).hasCauseThat().isSameInstanceAs(cause)
  }

  @Test
  fun reportsLinkageErrorWithoutMessageAsIncompatibleR8() {
    val cause = NoClassDefFoundError()
    val error = assertThrows(RuntimeException::class.java) { wrapIsolatedR8Failures { throw cause } }
    assertThat(error).hasMessageThat().isEqualTo(expectedMessage(cause))
    assertThat(error).hasCauseThat().isSameInstanceAs(cause)
  }

  @Test
  fun reportsReflectionFailuresAsIncompatibleR8() {
    for (cause in listOf(NoSuchMethodException("missingMethod"), NoSuchFieldException("missingField"))) {
      val error = assertThrows(RuntimeException::class.java) { wrapIsolatedR8Failures { throw cause } }
      assertThat(error).hasMessageThat().isEqualTo(expectedMessage(cause))
      assertThat(error).hasCauseThat().isSameInstanceAs(cause)
    }
  }

  @Test
  fun reportsWrappedLinkageErrorAsIncompatibleR8() {
    val rootCause = NoSuchMethodError("missing")
    val wrapper = RuntimeException("R8 compilation failed", rootCause)
    val error = assertThrows(RuntimeException::class.java) { wrapIsolatedR8Failures { throw wrapper } }
    assertThat(error).hasMessageThat().isEqualTo(expectedMessage(rootCause))
    assertThat(error).hasCauseThat().isSameInstanceAs(wrapper)
  }

  @Test
  fun rethrowsOtherFailuresUnchanged() {
    val cause = IllegalStateException("tool failure")
    val error = assertThrows(IllegalStateException::class.java) { wrapIsolatedR8Failures { throw cause } }
    assertThat(error).isSameInstanceAs(cause)
  }
}
