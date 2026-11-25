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

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TransformedClassCacheTest {
  private val transformed = mutableListOf<String>()

  /** Transforms [fqcn], read as [bytes], into [size] bytes, recording that it was transformed. */
  private fun TransformedClassCache.load(fqcn: String, bytes: String = fqcn, size: Int = 1): ByteArray? =
    getOrTransform(fqcn, bytes.toByteArray()) {
      transformed.add(fqcn)
      ByteArray(size)
    }

  @Test
  fun transformsClassesOnceWhileTheirBytesDoNotChange() {
    val cache = TransformedClassCache()

    cache.load("com.example.A")
    cache.load("com.example.A")
    cache.load("com.example.A", bytes = "edited")
    cache.load("com.example.B", bytes = "edited")

    assertThat(transformed).containsExactly("com.example.A", "com.example.A", "com.example.B").inOrder()
    assertThat(cache.hits).isEqualTo(1)
    assertThat(cache.size).isEqualTo(3)
  }

  @Test
  fun returnsCopiesOfTheCachedBytes() {
    val cache = TransformedClassCache()
    cache.load("com.example.A")!![0] = 1

    cache.load("com.example.A")!![0] = 2

    assertThat(cache.load("com.example.A")!![0]).isEqualTo(0)
  }

  @Test
  fun evictsTheLeastRecentlyUsedClassesBeyondMaxEntries() {
    val cache = TransformedClassCache(maxEntries = 2)
    cache.load("com.example.A")
    cache.load("com.example.B")
    cache.load("com.example.A")
    transformed.clear()

    cache.load("com.example.C")
    cache.load("com.example.A")
    cache.load("com.example.B")

    assertThat(transformed).containsExactly("com.example.C", "com.example.B").inOrder()
  }

  @Test
  fun evictsTheLeastRecentlyUsedClassesBeyondMaxBytesAndDoesNotCacheLargerClasses() {
    val cache = TransformedClassCache(maxBytes = 10)
    cache.load("com.example.A", size = 4)
    cache.load("com.example.B", size = 4)
    assertThat(cache.size).isEqualTo(2)

    cache.load("com.example.C", size = 4)
    assertThat(cache.size).isEqualTo(2)
    transformed.clear()
    cache.load("com.example.A", size = 4)
    assertThat(transformed).containsExactly("com.example.A")

    cache.load("com.example.Large", size = 11)
    assertThat(cache.size).isEqualTo(2)
  }

  @Test
  fun clearForgetsAllClasses() {
    val cache = TransformedClassCache(maxBytes = 10)
    cache.load("com.example.A", size = 6)

    cache.clear()

    assertThat(cache.size).isEqualTo(0)
    cache.load("com.example.A", size = 5)
    cache.load("com.example.B", size = 5)
    assertThat(cache.size).isEqualTo(2)
    assertThat(transformed).containsExactly("com.example.A", "com.example.A", "com.example.B").inOrder()
  }

  @Test
  fun clearWhileTransformingDoesNotRepopulateCache() {
    val cache = TransformedClassCache()

    val result =
      cache.getOrTransform("com.example.A", "com.example.A".toByteArray()) {
        cache.clear()
        ByteArray(4)
      }

    assertThat(result).hasLength(4)
    assertThat(cache.size).isEqualTo(0)
    cache.load("com.example.A")
    assertThat(transformed).containsExactly("com.example.A")
  }
}
