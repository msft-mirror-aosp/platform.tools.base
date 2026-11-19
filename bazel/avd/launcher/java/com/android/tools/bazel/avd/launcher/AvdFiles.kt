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

package com.android.tools.bazel.avd.launcher

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.util.EnumSet

internal data class EmulatorLogSummary(
  val exists: Boolean,
  val crashDbPath: Path?,
  val tailLines: List<String>,
)

/** Filesystem helpers for AVD snapshot preparation, relocation, and diagnostics. */
internal object AvdFiles {

  fun parseSourceProperties(file: Path): Map<String, String> {
    val result = mutableMapOf<String, String>()
    for (line in Files.readAllLines(file, StandardCharsets.UTF_8)) {
      val eq = line.indexOf('=')
      if (eq > 0 && !line.trimStart().startsWith("#")) {
        val key = line.substring(0, eq).trim()
        val value = line.substring(eq + 1).trim()
        result[key] = value
      }
    }
    return result
  }

  /**
   * Replaces placeholder strings in all `.ini` files under [rootDir].
   *
   * Uses ISO-8859-1 so arbitrary single-byte sequences are preserved verbatim across read/write while matching ASCII placeholders.
   */
  fun relocateIniFiles(rootDir: Path, replacements: Map<String, String>) {
    if (!Files.isDirectory(rootDir)) {
      return
    }
    Files.walk(rootDir).use { stream ->
      stream
        .filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".ini") }
        .forEach { file ->
          val original = Files.readString(file, StandardCharsets.ISO_8859_1)
          var updated = original
          for ((old, new) in replacements) {
            if (updated.contains(old)) {
              updated = updated.replace(old, new)
            }
          }
          if (updated != original) {
            Files.writeString(file, updated, StandardCharsets.ISO_8859_1)
          }
        }
    }
  }

  fun copyDirectoryDereferencingSymlinks(source: Path, target: Path) {
    Files.walkFileTree(
      source,
      EnumSet.of(FileVisitOption.FOLLOW_LINKS),
      Int.MAX_VALUE,
      object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
          val destDir = target.resolve(source.relativize(dir))
          Files.createDirectories(destDir)
          makeWritable(destDir, isDir = true)
          return FileVisitResult.CONTINUE
        }

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
          val destFile = target.resolve(source.relativize(file))
          copyFile(file, destFile)
          return FileVisitResult.CONTINUE
        }
      },
    )
  }

  /**
   * Copies a regular file (dereferencing symlinks) and ensures the destination is owner-writable.
   *
   * Uses [Files.copy] for OS-level fast copy on large AVD disk/RAM images without pulling in `tools.common`'s `FileUtils`. Safe under
   * `NoNioFilesCopy` because Windows is unsupported and [makeWritable] clears any read-only permissions on the copy.
   */
  @Suppress("NoNioFilesCopy")
  fun copyFile(source: Path, target: Path) {
    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
    makeWritable(target, isDir = false)
  }

  private fun makeWritable(path: Path, isDir: Boolean) {
    try {
      val perms = Files.getPosixFilePermissions(path).toMutableSet()
      perms.add(PosixFilePermission.OWNER_WRITE)
      perms.add(PosixFilePermission.OWNER_READ)
      if (isDir) {
        perms.add(PosixFilePermission.OWNER_EXECUTE)
      }
      Files.setPosixFilePermissions(path, perms)
    } catch (_: UnsupportedOperationException) {
      path.toFile().setWritable(true, false)
    }
  }

  fun moveDirectory(source: Path, target: Path) {
    try {
      Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: IOException) {
      // Fall back to copy + delete when moving across filesystems or replacing a non-empty dir.
      deleteRecursively(target)
      copyDirectoryDereferencingSymlinks(source, target)
      deleteRecursively(source)
    }
  }

  fun deleteRecursively(path: Path) {
    if (!Files.exists(path)) {
      return
    }
    Files.walkFileTree(
      path,
      object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
          Files.deleteIfExists(file)
          return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
          Files.deleteIfExists(dir)
          return FileVisitResult.CONTINUE
        }
      },
    )
  }

  /**
   * Streams [path] in a single pass with lossy UTF-8 decoding, returning the last [crashDbRegex] match and up to the last [tailLineCount]
   * lines without loading the entire log into memory.
   */
  fun scanEmulatorLog(
    path: Path,
    crashDbRegex: Regex,
    tailLineCount: Int = 100,
  ): EmulatorLogSummary {
    if (!Files.isRegularFile(path)) {
      return EmulatorLogSummary(exists = false, crashDbPath = null, tailLines = emptyList())
    }
    val tail = ArrayDeque<String>(tailLineCount)
    var lastCrashDb: String? = null
    val decoder =
      StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
    try {
      BufferedReader(InputStreamReader(Files.newInputStream(path), decoder)).useLines { lines ->
        lines.forEach { line ->
          crashDbRegex.find(line)?.let { match -> lastCrashDb = match.groupValues[1] }
          if (tailLineCount > 0) {
            if (tail.size == tailLineCount) {
              tail.removeFirst()
            }
            tail.addLast(line)
          }
        }
      }
    } catch (_: IOException) {
      // Return whatever diagnostics were collected before the read failure.
    }
    return EmulatorLogSummary(
      exists = true,
      crashDbPath = lastCrashDb?.takeIf { it.isNotEmpty() }?.let(Path::of),
      tailLines = tail.toList(),
    )
  }

  fun readFileTextQuietly(path: Path): String =
    try {
      if (Files.isRegularFile(path)) Files.readString(path, StandardCharsets.UTF_8) else ""
    } catch (_: IOException) {
      ""
    }
}
