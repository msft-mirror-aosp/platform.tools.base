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

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectClassFilesTest {
  @get:Rule val tempFolder = TemporaryFolder()

  private val classesDir by lazy { tempFolder.newFolder("classes") }

  @Test
  fun resolvesClassesInClassPathOrder() {
    val overlay = tempFolder.newFolder("overlay")
    val jar = tempFolder.newFile("project.jar")
    TestClass("com/example/HomeKt").apply { revision = "built" }.writeTo(classesDir)
    TestClass("com/example/HomeKt").apply { revision = "edited" }.writeTo(overlay)
    ZipOutputStream(jar.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("com/example/JarKt.class"))
      zip.write(TestClass("com/example/JarKt").toBytes())
      zip.closeEntry()
    }

    val digests = FileDigestCache()
    ProjectClassFiles(listOf(overlay.absolutePath, classesDir.absolutePath, jar.absolutePath), digests).use { files ->
      assertThat(files.resolve("com/example/HomeKt")?.digest)
        .isEqualTo(FileDigestCache.sha256(File(overlay, "com/example/HomeKt.class").readBytes()))
      assertThat(files.resolve("com/example/JarKt")?.digest).isEqualTo(FileDigestCache.sha256(TestClass("com/example/JarKt").toBytes()))
      assertThat(files.resolve("com/example/MissingKt")).isNull()
      assertThat(files.contains("com/example/JarKt")).isTrue()
      assertThat(files.contains("com/example/MissingKt")).isFalse()
    }
  }

  @Test
  fun doesNotReadClassFilesModifiedAfterTheyWereResolved() {
    val home = TestClass("com/example/HomeKt").apply { revision = "resolved" }.writeTo(classesDir)

    ProjectClassFiles(listOf(classesDir.absolutePath), FileDigestCache()).use { files ->
      val resolved = files.resolve("com/example/HomeKt")!!
      TestClass("com/example/HomeKt").apply { revision = "modified" }.writeTo(classesDir)

      // The bytes no longer match the digest.
      assertThat(resolved.digest).isNotNull()
      assertThat(resolved.bytes).isNull()
    }
    assertThat(home.exists()).isTrue()
  }

  @Test
  fun classesThatMayBeInAJarThatCannotBeReadNeverMatch() {
    val jar = tempFolder.newFile("being-written.jar").apply { writeText("not a zip file yet") }
    TestClass("com/example/HomeKt").writeTo(classesDir)

    ProjectClassFiles(listOf(jar.absolutePath, classesDir.absolutePath), FileDigestCache()).use { files ->
      val resolved = files.resolve("com/example/HomeKt")
      assertThat(resolved).isNotNull()
      assertThat(resolved!!.digest).isNull()
      // Fail closed when lookup reaches an unreadable JAR so callers do not treat potentially shadowed classes as external.
      assertThat(files.contains("com/example/HomeKt")).isTrue()
    }
  }

  @Test
  fun resolveAndContainsFailAfterClose() {
    val jar = tempFolder.newFile("project.jar").also { writeJar(it, TestClass("com/example/JarKt")) }
    val files = ProjectClassFiles(listOf(jar.absolutePath, classesDir.absolutePath), FileDigestCache())
    assertThat(files.contains("com/example/JarKt")).isTrue()

    files.close()
    files.close()

    assertThat(runCatching { files.resolve("com/example/JarKt") }.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
    assertThat(runCatching { files.contains("com/example/JarKt") }.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
    assertThat(runCatching { files.wasShadowingEntryModifiedSince("com/example/JarKt", FileTime.from(Instant.now())) }.exceptionOrNull())
      .isInstanceOf(IllegalStateException::class.java)
  }

  @Test
  fun detectsShadowingEntriesModifiedSince() {
    val overlay = tempFolder.newFolder("overlay")
    val precedingJar = tempFolder.newFile("preceding.jar").also { writeJar(it, TestClass("com/example/OtherKt")) }
    val trailingOverlay = tempFolder.newFolder("trailing")
    TestClass("com/example/HomeKt").writeTo(classesDir)
    TestClass("com/other/HelperKt").writeTo(classesDir)
    TestClass("com/example/ShadowedKt").writeTo(overlay)
    TestClass("com/example/TrailingKt").writeTo(trailingOverlay)
    val nowMs = System.currentTimeMillis()
    val pastCutoff = FileTime.fromMillis(nowMs + 30_000)
    val futureCutoff = FileTime.fromMillis(nowMs + 120_000)

    // Modifications in entries after the resolving entry do not shadow it.
    File(trailingOverlay, "com/example").setLastModified(nowMs + 60_000)
    ProjectClassFiles(
        listOf(overlay.absolutePath, precedingJar.absolutePath, classesDir.absolutePath, trailingOverlay.absolutePath),
        FileDigestCache(),
      )
      .use { files ->
        assertThat(files.wasShadowingEntryModifiedSince("com/example/HomeKt", pastCutoff)).isFalse()
      }

    // A preceding directory whose package directory (or nearest existing ancestor up to root) was modified at/after `since` flags
    // shadowing.
    File(overlay, "com/example").setLastModified(nowMs + 60_000)
    ProjectClassFiles(listOf(overlay.absolutePath, precedingJar.absolutePath, classesDir.absolutePath), FileDigestCache()).use { files ->
      assertThat(files.wasShadowingEntryModifiedSince("com/example/HomeKt", pastCutoff)).isTrue()
      assertThat(files.wasShadowingEntryModifiedSince("com/example/HomeKt", futureCutoff)).isFalse()
      // Unrelated package directory falls back to its nearest existing ancestor (`com`), which was not modified.
      assertThat(files.wasShadowingEntryModifiedSince("com/other/HelperKt", pastCutoff)).isFalse()
    }

    // Deleting the package directory falls back to its nearest existing ancestor (`com`) up to the classpath root.
    File(overlay, "com/example").deleteRecursively()
    File(overlay, "com").setLastModified(nowMs + 60_000)
    ProjectClassFiles(listOf(overlay.absolutePath, classesDir.absolutePath), FileDigestCache()).use { files ->
      assertThat(files.wasShadowingEntryModifiedSince("com/example/HomeKt", pastCutoff)).isTrue()
    }

    // A preceding JAR modified at or after `since` also flags shadowing.
    precedingJar.setLastModified(nowMs + 60_000)
    ProjectClassFiles(listOf(precedingJar.absolutePath, classesDir.absolutePath), FileDigestCache()).use { files ->
      assertThat(files.wasShadowingEntryModifiedSince("com/example/HomeKt", pastCutoff)).isTrue()
      assertThat(files.wasShadowingEntryModifiedSince("com/example/HomeKt", futureCutoff)).isFalse()
    }

    // A whole preceding root directory or JAR that existed at batch start and was deleted mid-batch flags shadowing,
    // while an entry that did not exist at batch start does not.
    val missingEntry = File(tempFolder.root, "never-existed")
    assertThat(overlay.deleteRecursively()).isTrue()
    ProjectClassFiles(listOf(overlay.absolutePath, classesDir.absolutePath), FileDigestCache()).use { files ->
      assertThat(files.wasShadowingEntryModifiedSince("com/example/HomeKt", futureCutoff, booleanArrayOf(true, true))).isTrue()
    }
    assertThat(precedingJar.delete()).isTrue()
    ProjectClassFiles(listOf(precedingJar.absolutePath, classesDir.absolutePath), FileDigestCache()).use { files ->
      assertThat(files.wasShadowingEntryModifiedSince("com/example/HomeKt", futureCutoff, booleanArrayOf(true, true))).isTrue()
    }
    ProjectClassFiles(listOf(missingEntry.absolutePath, classesDir.absolutePath), FileDigestCache()).use { files ->
      assertThat(files.wasShadowingEntryModifiedSince("com/example/HomeKt", pastCutoff, booleanArrayOf(false, true))).isFalse()
    }
  }

  @Test
  fun fileDigestCacheReadsFilesAgainOnlyWhenTheyChange() {
    val home = TestClass("com/example/HomeKt").apply { revision = "1" }.writeTo(classesDir)
    val cache = FileDigestCache()
    var reads = 0
    fun digest(): String? =
      cache.digestOf(FileDigestCache.stampOf(home)!!) {
        reads++
        home.readBytes()
      }

    val first = digest()
    assertThat(first).isEqualTo(FileDigestCache.sha256(home.readBytes()))
    assertThat(digest()).isEqualTo(first)
    assertThat(reads).isEqualTo(1)

    TestClass("com/example/HomeKt").apply { revision = "2" }.writeTo(classesDir)
    val second = digest()
    assertThat(second).isEqualTo(FileDigestCache.sha256(home.readBytes()))
    assertThat(second).isNotEqualTo(first)
    assertThat(reads).isEqualTo(2)

    cache.clear()
    assertThat(digest()).isEqualTo(second)
    assertThat(reads).isEqualTo(3)

    // An in-flight read across clear() still returns the digest without repopulating the cache.
    cache.clear()
    var concurrentReads = 0
    val stamp = FileDigestCache.stampOf(home)!!
    val clearedDigest =
      cache.digestOf(stamp) {
        concurrentReads++
        cache.clear()
        home.readBytes()
      }
    assertThat(clearedDigest).isEqualTo(second)
    assertThat(
        cache.digestOf(stamp) {
          concurrentReads++
          home.readBytes()
        }
      )
      .isEqualTo(second)
    assertThat(concurrentReads).isEqualTo(2)
  }

  @Test
  fun fileDigestCacheEvictsTheLeastRecentlyUsedDigestsAndForgetsUnreadableFiles() {
    val stamps = listOf("AKt", "BKt", "CKt").map { FileDigestCache.stampOf(TestClass("com/example/$it").writeTo(classesDir))!! }
    val (a, b, c) = stamps
    val cache = FileDigestCache(maxEntries = 2)
    val reads = mutableListOf<String>()
    fun digest(stamp: FileDigestCache.FileStamp): String? =
      cache.digestOf(stamp) {
        reads.add(File(stamp.path).name)
        File(stamp.path).readBytes()
      }

    digest(a)
    digest(b)
    digest(a)
    // Evicts b, the least recently used.
    digest(c)
    digest(a)
    digest(b)
    assertThat(reads).containsExactly("AKt.class", "BKt.class", "CKt.class", "BKt.class").inOrder()

    // The entries of a JAR are cached apart from each other and from the JAR itself.
    assertThat(cache.digestOf(a, "x.class") { byteArrayOf(1) }).isEqualTo(FileDigestCache.sha256(byteArrayOf(1)))
    assertThat(cache.digestOf(a, "y.class") { byteArrayOf(2) }).isEqualTo(FileDigestCache.sha256(byteArrayOf(2)))

    // A file that cannot be read has no digest, and is read again next time.
    assertThat(cache.digestOf(b) { throw IOException("locked") }).isNull()
    assertThat(cache.digestOf(b) { File(b.path).readBytes() }).isEqualTo(FileDigestCache.sha256(File(b.path).readBytes()))
  }

  @Test
  fun stampOfTellsFilesFromDirectoriesAndMissingFiles() {
    val home = TestClass("com/example/HomeKt").writeTo(classesDir)

    val stamp = FileDigestCache.stampOf(home)!!
    assertThat(stamp.path).isEqualTo(home.path)
    assertThat(stamp.size).isEqualTo(home.length())
    assertThat(FileDigestCache.stampOf(classesDir)).isNull()
    assertThat(FileDigestCache.stampOf(File(classesDir, "com/example/MissingKt.class"))).isNull()
  }

  @Test
  fun readsClassFilesOfDirectoriesAndJarsAndSkipsEntriesWithoutTheClass() {
    val missingJar = File(tempFolder.root, "missing.jar")
    val otherJar = tempFolder.newFile("other.jar").also { writeJar(it, TestClass("com/example/OtherKt")) }
    val firstJar = tempFolder.newFile("first.jar").also { writeJar(it, TestClass("com/example/JarKt").apply { revision = "first" }) }
    val secondJar = tempFolder.newFile("second.jar").also { writeJar(it, TestClass("com/example/JarKt").apply { revision = "second" }) }
    TestClass("com/example/HomeKt").writeTo(classesDir)
    val firstBytes = TestClass("com/example/JarKt").apply { revision = "first" }.toBytes()

    val unread =
      ProjectClassFiles(listOf(missingJar, otherJar, classesDir, firstJar, secondJar).map { it.absolutePath }, FileDigestCache()).use {
        files ->
        // Missing entries, and JARs without the class, are skipped.
        assertThat(files.resolve("com/example/HomeKt")!!.bytes).isEqualTo(File(classesDir, "com/example/HomeKt.class").readBytes())
        // An earlier JAR shadows a later one.
        val jarClass = files.resolve("com/example/JarKt")!!
        assertThat(jarClass.digest).isEqualTo(FileDigestCache.sha256(firstBytes))
        assertThat(jarClass.bytes).isEqualTo(firstBytes)
        files.resolve("com/example/OtherKt")!!
      }

    // The JARs are closed: the class files that were not read have no bytes anymore.
    assertThat(unread.digest).isNotNull()
    assertThat(unread.bytes).isNull()
  }

  private fun writeJar(jar: File, vararg classes: TestClass) {
    ZipOutputStream(jar.outputStream()).use { zip ->
      for (testClass in classes) {
        zip.putNextEntry(ZipEntry("${testClass.name}.class"))
        zip.write(testClass.toBytes())
        zip.closeEntry()
      }
    }
  }
}
