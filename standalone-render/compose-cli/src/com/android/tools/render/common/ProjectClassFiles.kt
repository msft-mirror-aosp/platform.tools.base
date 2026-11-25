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

package com.android.tools.render.common

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * The `.class` files of a project classpath, resolved like the project classloader does: the first entry (a directory or a JAR) that
 * contains a class wins, so classes in an overlay directory placed before the build outputs shadow the built ones.
 *
 * Opens JAR files lazily and keeps them open until [close]. Not thread-safe.
 */
internal class ProjectClassFiles(private val projectClassPath: List<String>, private val digests: FileDigestCache) : Closeable {
  private sealed class Jar {
    class Open(val zip: ZipFile, val stamp: FileDigestCache.FileStamp) : Jar()

    /** A JAR that could not be opened, or that was replaced while it was opened. */
    class Unreadable(val lastModified: FileTime) : Jar()
  }

  /** The JARs of the project classpath, or `null` for the files that do not exist. */
  private val jars = HashMap<String, Jar?>()
  private val directories = HashMap<String, Boolean>()
  private val resolved = HashMap<String, ResolvedClass?>()
  private val resolvedEntryIndices = HashMap<String, Int>()
  private val directoryModifiedTimes = HashMap<Path, FileTime?>()
  private var closed = false

  /**
   * A class file of the project: [digest] is the SHA-256 of [bytes], or `null` if the file was modified while it was read, and
   * [lastModified] when its file (or its JAR) was last modified.
   */
  class ResolvedClass(val digest: String?, val lastModified: FileTime, private val read: () -> ByteArray?) {
    /** The bytes of the class file, or `null` if they cannot be read or are no longer the ones of [digest]. */
    val bytes: ByteArray? by lazy { digest?.let { expected -> read()?.takeIf { FileDigestCache.sha256(it) == expected } } }
  }

  /**
   * The class file of [internalName] (for example `com/example/FooKt`), or `null` if no entry of the project classpath contains it. A class
   * file that cannot be read, or that may be in a JAR that cannot be read, has a `null` [ResolvedClass.digest], so that it never matches.
   */
  fun resolve(internalName: String): ResolvedClass? {
    check(!closed) { "ProjectClassFiles is closed" }
    // Not getOrPut, which would look up the classes of other classpath entries again since it does not keep null values.
    if (internalName in resolved) return resolved[internalName]
    return findClass(internalName).also { resolved[internalName] = it }
  }

  private fun findClass(internalName: String): ResolvedClass? {
    val relativePath = "$internalName.class"
    for ((index, entry) in projectClassPath.withIndex()) {
      val root = File(entry)
      if (directories.getOrPut(entry) { root.isDirectory }) {
        val file = File(root, relativePath)
        val stamp = FileDigestCache.stampOf(file) ?: continue
        val digest = digests.digestOf(stamp) { file.readBytes().also { if (FileDigestCache.stampOf(file) != stamp) throw IOException() } }
        resolvedEntryIndices[internalName] = index
        return ResolvedClass(digest, stamp.lastModified) { readOrNull(file) }
      } else {
        val jar =
          when (val opened = if (entry in jars) jars[entry] else openJar(root).also { jars[entry] = it }) {
            null -> continue
            // The class may be in a JAR that cannot be read: the lookup must not fall through to the next entries.
            is Jar.Unreadable -> {
              resolvedEntryIndices[internalName] = index
              return ResolvedClass(null, opened.lastModified) { null }
            }
            is Jar.Open -> opened
          }
        val zipEntry = jar.zip.getEntry(relativePath) ?: continue
        val read = { jar.zip.getInputStream(zipEntry).use { it.readBytes() } }
        val digest =
          digests.digestOf(jar.stamp, zipEntry.name) { read().also { if (FileDigestCache.stampOf(root) != jar.stamp) throw IOException() } }
        resolvedEntryIndices[internalName] = index
        return ResolvedClass(digest, jar.stamp.lastModified) {
          try {
            read()
          } catch (_: IOException) {
            null
          } catch (_: IllegalStateException) {
            // Thrown by ZipFile.getInputStream once this is closed.
            null
          }
        }
      }
    }
    return null
  }

  /**
   * Whether any classpath entry preceding the one that resolved [internalName] may have shadowed it before [since] — because a preceding
   * directory's package directory (or nearest existing ancestor up to that classpath root) or a preceding JAR was modified at or after
   * [since], or because an entry present in [previouslyExistingEntries] at batch start was deleted.
   */
  fun wasShadowingEntryModifiedSince(
    internalName: String,
    since: FileTime,
    previouslyExistingEntries: BooleanArray? = null,
  ): Boolean {
    check(!closed) { "ProjectClassFiles is closed" }
    if (internalName !in resolved) resolve(internalName)
    val limit = resolvedEntryIndices[internalName] ?: projectClassPath.size
    val packageName = internalName.substringBeforeLast('/', "")
    for (index in 0 until limit) {
      val entry = projectClassPath[index]
      val root = File(entry)
      if (directories.getOrPut(entry) { root.isDirectory }) {
        if (isPackageDirectoryModifiedSince(root, packageName, since)) return true
      } else {
        val jar = if (entry in jars) jars[entry] else openJar(root).also { jars[entry] = it }
        when (jar) {
          null ->
            if (previouslyExistingEntries != null && index < previouslyExistingEntries.size && previouslyExistingEntries[index]) return true
          is Jar.Open -> if (jar.stamp.lastModified >= since) return true
          is Jar.Unreadable -> if (jar.lastModified >= since) return true
        }
      }
    }
    return false
  }

  private fun isPackageDirectoryModifiedSince(root: File, packageName: String, since: FileTime): Boolean {
    val rootPath: Path
    val packageDir: Path
    try {
      rootPath = root.toPath().toAbsolutePath().normalize()
      packageDir = if (packageName.isEmpty()) rootPath else rootPath.resolve(packageName).normalize()
    } catch (_: InvalidPathException) {
      return true
    }
    if (!packageDir.startsWith(rootPath)) return true
    var current: Path? = packageDir
    while (current != null && current.startsWith(rootPath)) {
      if (Files.isDirectory(current)) {
        val modified =
          if (current in directoryModifiedTimes) {
            directoryModifiedTimes[current]
          } else {
            readDirectoryModifiedTime(current).also { directoryModifiedTimes[current] = it }
          }
        return modified == null || modified >= since
      }
      if (current == rootPath) break
      current = current.parent
    }
    // `directories[entry]` was true during resolution, so the root disappeared since; fail closed.
    return true
  }

  private fun readDirectoryModifiedTime(dir: Path): FileTime? =
    try {
      Files.getLastModifiedTime(dir)
    } catch (_: IOException) {
      null
    }

  /**
   * Whether [internalName] is, or may be, a class of the project. Returns `true` if a classpath entry contains it or if lookup reaches a
   * JAR that cannot be read before finding it, so callers fail closed rather than treating a class in an unreadable JAR as external.
   */
  fun contains(internalName: String): Boolean = resolve(internalName) != null

  override fun close() {
    if (closed) return
    closed = true
    jars.values.forEach { runCatching { (it as? Jar.Open)?.zip?.close() } }
    jars.clear()
    directories.clear()
    resolved.clear()
    resolvedEntryIndices.clear()
    directoryModifiedTimes.clear()
  }

  private fun openJar(file: File): Jar? {
    // Read the attributes first: the digests of its entries are checked against them after reading each entry.
    val stamp = FileDigestCache.stampOf(file) ?: return null
    val zip =
      try {
        ZipFile(file)
      } catch (_: IOException) {
        return Jar.Unreadable(stamp.lastModified)
      }
    // The JAR may have been replaced since its attributes were read.
    if (FileDigestCache.stampOf(file) != stamp) {
      runCatching { zip.close() }
      return Jar.Unreadable(stamp.lastModified)
    }
    return Jar.Open(zip, stamp)
  }

  private fun readOrNull(file: File): ByteArray? =
    try {
      file.readBytes()
    } catch (_: IOException) {
      null
    }
}

/**
 * Remembers the SHA-256 digest of files (and of JAR entries) as long as their size, modification time and file key (the inode, when
 * available) do not change, so that checking the classes of a preview does not read the files that did not change. Modification times have
 * the precision of the file system (nanoseconds on most Linux file systems), so files rewritten within the same millisecond, like class
 * files of consecutive compilations, are told apart. Bounded to [maxEntries] entries.
 */
internal class FileDigestCache(private val maxEntries: Int = 50_000) {
  /** The attributes of a file that change when it is modified or replaced. */
  data class FileStamp(val path: String, val size: Long, val lastModified: FileTime, val fileKey: Any?)

  private data class Key(val file: FileStamp, val entry: String?)

  private val digests =
    object : LinkedHashMap<Key, String>(16, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, String>?): Boolean = size > maxEntries
    }
  private var generation = 0L

  /** The digest of the file with the attributes [file], read with [read], or `null` if it cannot be read. */
  fun digestOf(file: FileStamp, read: () -> ByteArray): String? = digestOf(Key(file, null), read)

  /** The digest of the entry [entryName] of the JAR file with the attributes [jar], read with [read], or `null` if it cannot be read. */
  fun digestOf(jar: FileStamp, entryName: String, read: () -> ByteArray): String? = digestOf(Key(jar, entryName), read)

  private fun digestOf(key: Key, read: () -> ByteArray): String? {
    val startGeneration =
      synchronized(digests) {
        digests[key]?.let {
          return it
        }
        generation
      }
    val digest =
      try {
        sha256(read())
      } catch (_: IOException) {
        return null
      }
    synchronized(digests) {
      if (generation == startGeneration) digests[key] = digest
    }
    return digest
  }

  fun clear() {
    synchronized(digests) {
      generation++
      digests.clear()
    }
  }

  companion object {
    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    /** The attributes of [file], or `null` if it does not exist or cannot be read. */
    fun stampOf(file: File): FileStamp? {
      // Most lookups are for classes of other classpath entries: avoid the cost of an exception for them.
      if (!file.isFile) return null
      return try {
        val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        // It may have been replaced by a directory since it was checked.
        if (!attributes.isRegularFile) return null
        FileStamp(file.path, attributes.size(), attributes.lastModifiedTime(), attributes.fileKey())
      } catch (_: IOException) {
        null
      } catch (_: InvalidPathException) {
        null
      }
    }

    fun sha256(bytes: ByteArray): String {
      val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
      val chars = CharArray(digest.size * 2)
      for ((i, byte) in digest.withIndex()) {
        chars[2 * i] = HEX_DIGITS[(byte.toInt() shr 4) and 0xf]
        chars[2 * i + 1] = HEX_DIGITS[byte.toInt() and 0xf]
      }
      return String(chars)
    }
  }
}
