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

package com.android.build.gradle.internal.test.tasks

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CoverageMetadataTaskTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private lateinit var project: Project
  private lateinit var task: TestableCoverageMetadataTask
  private lateinit var outputFile: File
  private val emptyFingerprintLine =
    "${CoverageMetadataTask.SOURCES_FINGERPRINT_KEY}=${CoverageMetadataTask.computeSourcesFingerprint(emptyList(), null)}"

  abstract class TestableCoverageMetadataTask : CoverageMetadataTask() {
    fun runTaskAction() {
      doTaskAction()
    }
  }

  @Before
  fun setUp() {
    project = ProjectBuilder.builder().withProjectDir(temporaryFolder.newFolder()).build()
    task = project.tasks.register("writeDebugCoverageMetadata", TestableCoverageMetadataTask::class.java).get()
    task.projectPath.set(":feature:lib")
    task.variantName = "debug"
    task.testedVariantName.set("debug")
    outputFile = File(temporaryFolder.newFolder("output"), CoverageMetadataTask.COVERAGE_METADATA_FILE_NAME)
    task.outputFile.set(outputFile)
  }

  @Test
  fun testDoTaskAction_writesTheModuleTheVariantAndTheSourceDirectories() {
    task.sourceDirectories.set(
      listOf("feature/lib/src/main/java", "feature/lib/build/generated/ksp/debug/kotlin", "feature/lib/src/main/kotlin")
    )

    task.runTaskAction()

    assertThat(outputFile.readLines())
      .containsExactly(
        "modulePath=:feature:lib",
        "testedVariantName=debug",
        "sourceDirectory=feature/lib/src/main/java",
        "sourceDirectory=feature/lib/build/generated/ksp/debug/kotlin",
        "sourceDirectory=feature/lib/src/main/kotlin",
        emptyFingerprintLine,
      )
      .inOrder()
  }

  @Test
  fun testDoTaskAction_writesASourceDirectoryOnce() {
    // The Java and the Kotlin sources of a variant can share a directory.
    task.sourceDirectories.set(listOf("lib/src/main/java", "lib/src/main/kotlin", "lib/src/main/java"))

    task.runTaskAction()

    assertThat(outputFile.readLines())
      .containsExactly(
        "modulePath=:feature:lib",
        "testedVariantName=debug",
        "sourceDirectory=lib/src/main/java",
        "sourceDirectory=lib/src/main/kotlin",
        emptyFingerprintLine,
      )
      .inOrder()
  }

  @Test
  fun testDoTaskAction_withoutSourceDirectories_writesTheModuleAndTheVariant() {
    task.sourceDirectories.set(emptyList())

    task.runTaskAction()

    assertThat(outputFile.readLines()).containsExactly("modulePath=:feature:lib", "testedVariantName=debug", emptyFingerprintLine).inOrder()
  }

  @Test
  fun testDoTaskAction_overwritesThePreviousFile() {
    outputFile.writeText("sourceDirectory=lib/src/removed/java")
    task.sourceDirectories.set(listOf("lib/src/main/java"))

    task.runTaskAction()

    assertThat(outputFile.readLines())
      .containsExactly("modulePath=:feature:lib", "testedVariantName=debug", "sourceDirectory=lib/src/main/java", emptyFingerprintLine)
      .inOrder()
  }

  @Test
  fun testRelativePaths_areRelativeToTheRootProject() {
    val rootDir = temporaryFolder.newFolder("root")

    val paths =
      CoverageMetadataTask.relativePaths(
        listOf(
          directory(File(rootDir, "feature/lib/src/main/java")),
          directory(File(rootDir, "feature/lib/build/generated/ksp/debug/kotlin")),
          // A directory of the root project itself.
          directory(File(rootDir, "src")),
        ),
        rootDir,
      )

    assertThat(paths).containsExactly("feature/lib/src/main/java", "feature/lib/build/generated/ksp/debug/kotlin", "src").inOrder()
  }

  @Test
  fun testRelativePaths_ofADirectoryOutsideTheRootProject() {
    val rootDir = temporaryFolder.newFolder("root")
    val sharedDir = File(temporaryFolder.newFolder("shared"), "src")

    assertThat(CoverageMetadataTask.relativePaths(listOf(directory(sharedDir)), rootDir)).containsExactly("../shared/src")
  }

  @Test
  fun testParseMetadataFile_readsModuleVariantAndSourceDirectories() {
    task.sourceDirectories.set(listOf("feature/lib/src/main/java", "feature/lib/src/main/kotlin"))
    task.runTaskAction()

    val parsed = CoverageMetadataTask.parseMetadataFile(outputFile)

    assertThat(parsed)
      .isEqualTo(
        CoverageMetadataTask.Companion.CoverageVariantMetadata(
          modulePath = ":feature:lib",
          testedVariantName = "debug",
          sourceDirectories = listOf("feature/lib/src/main/java", "feature/lib/src/main/kotlin"),
        )
      )
  }

  @Test
  fun testParseMetadataFile_missingFileOrRequiredKeys_returnsNull() {
    assertThat(CoverageMetadataTask.parseMetadataFile(File(temporaryFolder.root, "does-not-exist.txt"))).isNull()
    outputFile.writeText("modulePath=:feature:lib\n")
    assertThat(CoverageMetadataTask.parseMetadataFile(outputFile)).isNull()
  }

  @Test
  fun testDoTaskAction_sourceFileContentChange_updatesFingerprint() {
    val rootDir = temporaryFolder.newFolder("fpRoot")
    val srcDir = File(rootDir, "lib/src/main/java").apply { mkdirs() }
    val sourceFile =
      File(srcDir, "com/example/Foo.java").apply {
        parentFile.mkdirs()
        writeText("package com.example;\nclass Foo { int x() { return 1; } }\n")
      }
    task.rootProjectDir.set(rootDir)
    task.sourceDirectories.set(listOf("lib/src/main/java"))
    task.sourceFiles.set(listOf(project.provider { listOf(project.fileTree(srcDir)) }))

    task.runTaskAction()
    val firstFingerprint = outputFile.readLines().single { it.startsWith("${CoverageMetadataTask.SOURCES_FINGERPRINT_KEY}=") }

    // Comment-only edit does not change bytecode, but must change the source fingerprint.
    sourceFile.writeText("package com.example;\nclass Foo { int x() { return 1; } // updated comment\n}\n")
    task.runTaskAction()
    val secondFingerprint = outputFile.readLines().single { it.startsWith("${CoverageMetadataTask.SOURCES_FINGERPRINT_KEY}=") }

    assertThat(firstFingerprint).matches("${CoverageMetadataTask.SOURCES_FINGERPRINT_KEY}=[0-9a-f]{64}")
    assertThat(secondFingerprint).matches("${CoverageMetadataTask.SOURCES_FINGERPRINT_KEY}=[0-9a-f]{64}")
    assertThat(secondFingerprint).isNotEqualTo(firstFingerprint)
  }

  @Test
  fun testComputeSourcesFingerprint_isRelocatableAcrossRootDirectories() {
    val rootA = temporaryFolder.newFolder("checkoutA")
    val rootB = temporaryFolder.newFolder("checkoutB")
    val srcA = File(rootA, "lib/src/main/kotlin").apply { mkdirs() }
    val srcB = File(rootB, "lib/src/main/kotlin").apply { mkdirs() }
    File(srcA, "com/example/Bar.kt").apply {
      parentFile.mkdirs()
      writeText("package com.example\nclass Bar\n")
    }
    File(srcB, "com/example/Bar.kt").apply {
      parentFile.mkdirs()
      writeText("package com.example\nclass Bar\n")
    }

    val fpA = CoverageMetadataTask.computeSourcesFingerprint(listOf(project.fileTree(srcA)), rootA)
    val fpB = CoverageMetadataTask.computeSourcesFingerprint(listOf(project.fileTree(srcB)), rootB)

    assertThat(fpA).isEqualTo(fpB)
  }

  @Test
  fun testComputeSourcesFingerprint_deduplicatesOverlappingTreesAndIsOrderIndependent() {
    val rootDir = temporaryFolder.newFolder("orderRoot")
    val javaDir = File(rootDir, "lib/src/main/java").apply { mkdirs() }
    val kotlinDir = File(rootDir, "lib/src/main/kotlin").apply { mkdirs() }
    File(javaDir, "A.java").writeText("class A {}")
    File(kotlinDir, "B.kt").writeText("class B")

    val fp1 =
      CoverageMetadataTask.computeSourcesFingerprint(
        listOf(project.fileTree(javaDir), project.fileTree(kotlinDir), project.fileTree(javaDir)),
        rootDir,
      )
    val fp2 = CoverageMetadataTask.computeSourcesFingerprint(listOf(project.fileTree(kotlinDir), project.fileTree(javaDir)), rootDir)

    assertThat(fp1).isEqualTo(fp2)
  }

  private fun directory(file: File): Directory = project.objects.directoryProperty().fileValue(file).get()
}
