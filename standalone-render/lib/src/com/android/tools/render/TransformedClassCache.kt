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

import com.android.annotations.concurrency.GuardedBy
import com.android.tools.rendering.classloading.ClassConverter
import com.android.tools.rendering.classloading.ClassTransform
import com.android.tools.rendering.classloading.PseudoClassLocator
import com.android.tools.rendering.classloading.loaders.DelegatingClassLoader
import com.google.common.annotations.VisibleForTesting
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import org.objectweb.asm.ClassWriter

/**
 * Remembers the bytes of project classes transformed by the project classloaders of one [StandaloneModuleClassLoaderManager], by class name
 * and SHA-256 digest of the bytes read from the project classpath, so that a fresh project classloader does not transform the classes that
 * did not change again.
 *
 * The transforms of project classes only depend on those bytes and on [classesTrackerKey], which the transformed bytes record the classes
 * under in [com.android.tools.rendering.classloading.ClassesTracker]. They are written with [ClassWriter.COMPUTE_MAXS], which does not look
 * up other classes.
 *
 * Bounded to [maxEntries] classes and [maxBytes] bytes, evicting the least recently used ones. Thread-safe.
 */
internal class TransformedClassCache(
  val classesTrackerKey: String = CLASSES_TRACKER_KEY,
  private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
  private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
  private val lock = Any()
  @GuardedBy("lock") private val entries = LinkedHashMap<String, ByteArray>(16, 0.75f, true)
  @GuardedBy("lock") private var totalBytes = 0L
  @GuardedBy("lock") private var generation = 0L
  private val hitCount = AtomicLong()

  /** Number of cached classes. */
  val size: Int
    get() = synchronized(lock) { entries.size }

  /** Number of classes that were not transformed again because their transformed bytes were cached. */
  @get:VisibleForTesting
  val hits: Long
    get() = hitCount.get()

  /**
   * Returns the transformed bytes of the class [fqcn], read from the project classpath as [bytes], computing them with [transform] if they
   * are not cached.
   */
  fun getOrTransform(fqcn: String, bytes: ByteArray, transform: (ByteArray) -> ByteArray?): ByteArray? {
    val key = fqcn + "@" + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
    val startGeneration =
      synchronized(lock) {
        entries[key]?.let {
          hitCount.incrementAndGet()
          return it.copyOf()
        }
        generation
      }
    val transformed = transform(bytes) ?: return null
    if (transformed.size <= maxBytes) {
      put(key, transformed, startGeneration)
    }
    return transformed
  }

  private fun put(key: String, transformed: ByteArray, startGeneration: Long) {
    synchronized(lock) {
      if (generation != startGeneration) return
      entries.remove(key)?.let { totalBytes -= it.size }
      if (transformed.size > maxBytes) return
      entries[key] = transformed.copyOf()
      totalBytes += transformed.size
      val iterator = entries.values.iterator()
      while ((entries.size > maxEntries || totalBytes > maxBytes) && iterator.hasNext()) {
        totalBytes -= iterator.next().size
        iterator.remove()
      }
    }
  }

  /** Forgets all cached classes. */
  fun clear() {
    synchronized(lock) {
      generation++
      entries.clear()
      totalBytes = 0L
    }
  }

  companion object {
    const val DEFAULT_MAX_ENTRIES = 16_384
    const val DEFAULT_MAX_BYTES = 32L * 1024 * 1024
  }
}

/**
 * [DelegatingClassLoader.Loader] that transforms the classes [delegate] reads with [transform] and [ClassWriter.COMPUTE_MAXS], reusing the
 * bytes of the classes [cache] transformed before.
 */
internal class CachingTransformingLoader(
  private val transform: ClassTransform,
  private val delegate: DelegatingClassLoader.Loader,
  private val pseudoClassLocator: PseudoClassLocator,
  private val cache: TransformedClassCache,
) : DelegatingClassLoader.Loader {
  override fun loadClass(fqcn: String): ByteArray? {
    val bytes = delegate.loadClass(fqcn) ?: return null
    return cache.getOrTransform(fqcn, bytes) { read ->
      if (transform.shouldRewrite(read)) {
        ClassConverter.rewriteClass(read, transform, ClassWriter.COMPUTE_MAXS, pseudoClassLocator)
      } else {
        read
      }
    }
  }
}
