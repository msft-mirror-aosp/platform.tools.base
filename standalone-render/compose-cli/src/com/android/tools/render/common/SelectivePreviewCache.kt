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

import com.android.tools.render.RenderConfiguration
import com.android.tools.render.compose.ComposeScreenshot
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.FileTime
import java.time.Instant

/**
 * Caches the images and component trees of Compose previews rendered by a warm renderer, with the project classes each render depended on,
 * so that a later batch copies them instead of rendering the previews again when none of those classes changed.
 *
 * Previews then render in `O(affected)` instead of `O(total)` time when a few files of a module change: for each rendered
 * [ComposeScreenshot], the renderer records the project classes whose code ran, and [ProjectClassClosure] adds the classes the image may
 * depend on without running their code in that render. A cached render is reused while the `.class` files of all those classes, resolved in
 * the order of the project classpath of the batch, have the same SHA-256 digest. Since `kotlinc` inlines `const val` values in their
 * callers, which the incremental and fast compilations recompile, those callers change too when a constant changes.
 *
 * The cache only depends on the project classes: the caller must scope it to inputs that change everything else, like resources and library
 * classes, by dropping it when they change. Only renders without errors are cached, and only [ComposeScreenshot]s.
 *
 * Bounded to [maxEntries] renders and [maxBytes] bytes of images and component trees, evicting the least recently used ones.
 */
internal class SelectivePreviewCache(private val maxEntries: Int = DEFAULT_MAX_ENTRIES, private val maxBytes: Long = DEFAULT_MAX_BYTES) {
  /** Identifies the render of a screenshot: the same [ComposeScreenshot] rendered with the same [configuration]. */
  data class Key(
    val methodFQN: String,
    val previewId: String,
    val previewParams: Map<String, String>,
    val methodParams: List<Map<String, String>>,
    val previewWrapperFqn: String?,
    val discoverPreviews: Boolean,
    val configuration: RenderConfiguration,
  )

  private class Entry(
    val results: List<PreviewScreenshotResult>,
    /** The files the render wrote, by path relative to the output folder. */
    val files: Map<String, ByteArray>,
    /** The SHA-256 digests of the `.class` files of the project classes the render depended on, by internal class name. */
    val classDigests: Map<String, String>,
    /**
     * The classes of [classDigests] the render depended on through its own code, unlike the ones it depended on only because their code ran
     * before it in the same project classloader.
     */
    val ownClasses: Set<String>,
    /** Internal names of referenced classes that were absent from the project classpath when the render was cached. */
    val missingClasses: Set<String>,
    /** The classes of [missingClasses] referenced through the render's own code rather than only through earlier renders. */
    val ownMissingClasses: Set<String>,
  ) {
    val sizeBytes: Long = files.values.sumOf { it.size.toLong() }
  }

  private val lock = Any()
  private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)
  private var totalBytes = 0L
  private val fileDigests = FileDigestCache()
  private val classSummaries = ClassSummaryCache()

  /** Number of cached renders. */
  val size: Int
    get() = synchronized(lock) { entries.size }

  /** The key of the render of [screenshot] with [configuration], or `null` if it cannot be cached. */
  fun keyOf(screenshot: PreviewScreenshot, configuration: RenderConfiguration): Key? {
    if (screenshot !is ComposeScreenshot) return null
    return Key(
      methodFQN = screenshot.methodFQN,
      previewId = screenshot.previewId,
      previewParams = screenshot.previewParams,
      methodParams = screenshot.methodParams,
      previewWrapperFqn = screenshot.previewWrapperFqn,
      discoverPreviews = screenshot.discoverPreviews,
      configuration = configuration,
    )
  }

  /** What [Batch.reuse] found for a screenshot. */
  sealed class Reuse {
    /** The cached render was reused, with these [results]. */
    class Hit(val results: List<PreviewScreenshotResult>) : Reuse()

    /**
     * There is no reusable render. [isolate] when the cached render only depended on changed classes because their code ran before it in
     * the same project classloader: rendered in a fresh one, its next render does not depend on them anymore.
     */
    data class Miss(val isolate: Boolean) : Reuse()
  }

  /** Starts a batch rendered with [projectClassPath], before rendering any of its previews. Must be closed. */
  fun startBatch(projectClassPath: List<String>): Batch = Batch(projectClassPath, FileTime.from(Instant.now()))

  /** Drops all cached renders. */
  fun clear() {
    synchronized(lock) {
      entries.clear()
      totalBytes = 0L
    }
    fileDigests.clear()
    classSummaries.clear()
  }

  /**
   * A batch of screenshots rendered with the same project classpath, which started at [startTime]. Not thread-safe.
   *
   * The classloader may load a class file after the batch started, so a render is not cached if a class file it depends on was modified
   * since: its digest might not be the one of the bytes the render ran. File systems stamp files with a clock that can lag the system time
   * by a few milliseconds, so files modified within that lag after the start may go unnoticed.
   *
   * The class files of the cached renders are resolved once per batch, so the cached renders a batch reuses match its class files as they
   * were when it started; the class files of a render are resolved again when it is cached, after it ran.
   */
  inner class Batch internal constructor(private val projectClassPath: List<String>, private val startTime: FileTime) : Closeable {
    private val classFiles = ProjectClassFiles(projectClassPath, fileDigests)
    private val initialExistingEntries = BooleanArray(projectClassPath.size) { File(projectClassPath[it]).exists() }

    /**
     * Writes the files of the cached render of [key] into [outputFolder] and returns its results in a [Reuse.Hit], or returns a
     * [Reuse.Miss] if there is no cached render of [key], if one of the classes it depended on changed, or if a previously missing
     * referenced class appeared on the project classpath.
     */
    fun reuse(key: Key, outputFolder: String): Reuse {
      val entry = synchronized(lock) { entries[key] } ?: return MISS
      var changedEarlierClass = false
      for ((className, digest) in entry.classDigests) {
        if (classFiles.resolve(className)?.digest == digest) continue
        if (className in entry.ownClasses) {
          removeIfCurrent(key, entry)
          return MISS
        }
        changedEarlierClass = true
      }
      for (className in entry.missingClasses) {
        if (!classFiles.contains(className)) continue
        if (className in entry.ownMissingClasses) {
          removeIfCurrent(key, entry)
          return MISS
        }
        changedEarlierClass = true
      }
      if (changedEarlierClass) {
        removeIfCurrent(key, entry)
        return Reuse.Miss(isolate = true)
      }
      val root = Paths.get(outputFolder).toAbsolutePath().normalize()
      try {
        for ((relativePath, bytes) in entry.files) {
          val path = resolveInside(root, relativePath) ?: return MISS
          path.parent?.let { Files.createDirectories(it) }
          Files.write(path, bytes)
        }
      } catch (_: IOException) {
        return MISS
      }
      return Reuse.Hit(entry.results)
    }

    /**
     * Caches [results], the results of rendering [key] into [outputFolder], if they have no errors and [executedClasses], the project
     * classes whose code ran while rendering it, include the class of the preview method. Otherwise forgets any earlier render of [key].
     *
     * [earlierClasses] are the project classes whose code ran in the same project classloader before: the render may depend on the state
     * they left, like the caches they filled. When only classes it depends on through them change, a later batch renders it again alone in
     * a fresh project classloader (see [Reuse.Miss.isolate]).
     */
    fun store(
      key: Key,
      results: List<PreviewScreenshotResult>,
      outputFolder: String,
      executedClasses: Set<String>,
      earlierClasses: Set<String> = emptySet(),
    ) {
      val entry =
        try {
          ProjectClassFiles(projectClassPath, fileDigests).use { renderClassFiles ->
            createEntry(renderClassFiles, key, results, outputFolder, executedClasses, earlierClasses)
          }
        } catch (_: IOException) {
          null
        }
      if (entry == null) {
        remove(key)
        return
      }
      synchronized(lock) {
        entries.remove(key)?.let { totalBytes -= it.sizeBytes }
        if (entry.sizeBytes > maxBytes) return
        entries[key] = entry
        totalBytes += entry.sizeBytes
        val iterator = entries.values.iterator()
        while ((entries.size > maxEntries || totalBytes > maxBytes) && iterator.hasNext()) {
          totalBytes -= iterator.next().sizeBytes
          iterator.remove()
        }
      }
    }

    /** Forgets the cached render of [key], if any. */
    fun remove(key: Key) {
      synchronized(lock) { entries.remove(key)?.let { totalBytes -= it.sizeBytes } }
    }

    /** Forgets [entry], the cached render of [key], unless a newer render of [key] replaced it. */
    private fun removeIfCurrent(key: Key, entry: Entry) {
      synchronized(lock) {
        if (entries[key] === entry) {
          entries.remove(key)
          totalBytes -= entry.sizeBytes
        }
      }
    }

    override fun close() {
      classFiles.close()
    }

    private fun createEntry(
      classFiles: ProjectClassFiles,
      key: Key,
      results: List<PreviewScreenshotResult>,
      outputFolder: String,
      executedClasses: Set<String>,
      earlierClasses: Set<String>,
    ): Entry? {
      if (results.isEmpty() || results.any { it.error != null }) return null
      val root = Paths.get(outputFolder).toAbsolutePath().normalize()
      val files = LinkedHashMap<String, ByteArray>()
      // Renders larger than the cache are rejected before reading all their files and computing their classes.
      var sizeBytes = 0L
      fun read(relativePath: String): ByteArray? = readInside(root, relativePath, maxBytes - sizeBytes)?.also { sizeBytes += it.size }
      for (result in results) {
        if (key.configuration.renderImage) {
          if (result.imagePath.isEmpty()) return null
          files[result.imagePath] = read(result.imagePath) ?: return null
        }
        if (key.configuration.includeComponentTree) {
          val treePath = result.componentTreePath ?: return null
          files[treePath] = read(treePath) ?: return null
        }
      }
      val (previewClass, previewMethod) = previewClassAndMethod(classFiles, key.methodFQN) ?: return null
      val executed = executedClasses.mapTo(HashSet()) { ProjectClassClosure.normalizeClassName(it) }
      // The preview method runs in its class: if that class was not recorded, the recorded classes are incomplete.
      if (previewClass !in executed) return null
      val earlier = earlierClasses.mapTo(HashSet()) { ProjectClassClosure.normalizeClassName(it) }
      val ownRoots = executed + listOfNotNull(previewClass, key.previewWrapperFqn?.let { ProjectClassClosure.normalizeClassName(it) })
      val closureFinder = ProjectClassClosure(classFiles, classSummaries)
      val ownClosure = closureFinder.compute(ownRoots, previewClass, previewMethod) ?: return null
      val ownMissingClasses = closureFinder.missingClasses.toSet()
      val earlierRoots = earlier.filter { it !in ownClosure }
      val closure = if (earlierRoots.isEmpty()) ownClosure else closureFinder.expand(earlierRoots) ?: return null
      val missingClasses = if (earlierRoots.isEmpty()) ownMissingClasses else closureFinder.missingClasses.toSet()
      // External classes (like `java/lang/Object` or `kotlin/Unit` in roots, annotations, or bytecode) are skipped by
      // ProjectClassClosure. A missing referenced class is only unsafe if a project classpath entry that could have held it changed or
      // disappeared mid-batch.
      val checkedMissingPackages = HashSet<String>()
      for (className in missingClasses) {
        if (
          checkedMissingPackages.add(className.substringBeforeLast('/', "")) &&
            classFiles.wasShadowingEntryModifiedSince(className, startTime, initialExistingEntries)
        ) {
          return null
        }
      }
      val classDigests = LinkedHashMap<String, String>()
      for (className in closure) {
        val classFile = classFiles.resolve(className) ?: return null
        if (
          classFile.lastModified >= startTime || classFiles.wasShadowingEntryModifiedSince(className, startTime, initialExistingEntries)
        ) {
          return null
        }
        classDigests[className] = classFile.digest ?: return null
      }
      return Entry(results, files, classDigests, ownClosure, missingClasses, ownMissingClasses)
    }

    /**
     * The internal name of the project class of the method [methodFQN] (for example `com/example/HomeKt` for
     * `com.example.HomeKt.HomePreview`, or `com/example/Outer$Inner` for `com.example.Outer.Inner.preview`) and the method name, or `null`
     * if the class is not a project class.
     */
    private fun previewClassAndMethod(classFiles: ProjectClassFiles, methodFQN: String): Pair<String, String>? {
      val methodName = methodFQN.substringAfterLast('.', "")
      var className = methodFQN.substringBeforeLast('.', "").replace('.', '/')
      if (methodName.isEmpty() || className.isEmpty()) return null
      while (true) {
        if (classFiles.contains(className)) return className to methodName
        val lastSeparator = className.lastIndexOf('/')
        if (lastSeparator < 0) return null
        className = className.substring(0, lastSeparator) + "$" + className.substring(lastSeparator + 1)
      }
    }
  }

  /** The path of [relativePath] in [root], or `null` if it is absolute or outside [root]. */
  private fun resolveInside(root: Path, relativePath: String): Path? {
    val relative =
      try {
        Paths.get(relativePath)
      } catch (_: InvalidPathException) {
        return null
      }
    if (relative.isAbsolute) return null
    return root.resolve(relative).normalize().takeIf { it.startsWith(root) }
  }

  /** The bytes of the regular file [relativePath] in [root], or `null` if it is not one or is larger than [maxSize]. */
  private fun readInside(root: Path, relativePath: String, maxSize: Long): ByteArray? {
    val path = resolveInside(root, relativePath) ?: return null
    if (!Files.isRegularFile(path) || Files.size(path) > maxSize) return null
    return Files.readAllBytes(path)
  }

  companion object {
    private val MISS = Reuse.Miss(isolate = false)

    const val DEFAULT_MAX_ENTRIES = 512
    const val DEFAULT_MAX_BYTES = 64L * 1024 * 1024
  }
}
