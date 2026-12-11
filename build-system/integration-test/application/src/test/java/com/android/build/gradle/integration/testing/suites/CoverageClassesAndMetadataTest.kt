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

package com.android.build.gradle.integration.testing.suites

import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.AndroidProjectDefinition.Companion.DEFAULT_LIB_PATH
import com.android.build.gradle.integration.common.fixture.project.plugins.LibraryComponentCallback
import com.android.build.gradle.options.BooleanOption
import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.readLines
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.junit.Rule
import org.junit.Test

/** Integration tests for `bundle<Variant>CoverageClasses` and `write<Variant>CoverageMetadata` on application and library variants. */
class CoverageClassesAndMetadataTest {

  @get:Rule
  val rule = GradleRule.from {
    androidLibrary {
      pluginCallbacks += CoverageClassesLibraryCallback::class.java
      files {
        add(
          "src/main/java/com/example/lib/LibJava.java",
          "package com.example.lib; public class LibJava { public static int answer() { return 42; } }",
        )
        add("src/main/kotlin/com/example/lib/LibKotlin.kt", "package com.example.lib\nclass LibKotlin { fun greeting() = \"hello\" }")
        add("src/main/res/values/strings.xml", "<resources><string name=\"lib_name\">Lib</string></resources>")
      }
    }
    androidApplication {
      dependencies { implementation(project(DEFAULT_LIB_PATH)) }
      files {
        add(
          "src/main/java/com/example/app/AppJava.java",
          "package com.example.app; import com.example.lib.LibJava; public class AppJava { public static int value() { return LibJava.answer(); } }",
        )
        add("src/main/kotlin/com/example/app/AppKotlin.kt", "package com.example.app\nclass AppKotlin { fun label() = \"app\" }")
        add("src/main/res/values/strings.xml", "<resources><string name=\"app_name\">App</string></resources>")
      }
    }
  }

  @Test
  fun bundleCoverageClasses_copiesOwnProjectClasses_withoutRClassOrMetaInf() {
    val build = rule.build
    val app = build.androidApplication()
    val lib = build.androidLibrary()

    var result = build.executor.run(":app:bundleDebugCoverageClasses", ":lib:bundleDebugCoverageClasses")
    assertThat(result.didWorkTasks).containsAtLeast(":app:bundleDebugCoverageClasses", ":lib:bundleDebugCoverageClasses")

    val appClassesDir = app.intermediatesDir.resolve("coverage_classes/debug/bundleDebugCoverageClasses")
    assertThat(relativeFiles(appClassesDir)).containsExactly("com/example/app/AppJava.class", "com/example/app/AppKotlin.class")

    val libClassesDir = lib.intermediatesDir.resolve("coverage_classes/debug/bundleDebugCoverageClasses")
    assertThat(relativeFiles(libClassesDir))
      .containsExactly("com/example/lib/LibJava.class", "com/example/lib/LibKotlin.class", "com/example/lib/Generated.class")

    // Running again with no changes is up to date.
    result = build.executor.run(":app:bundleDebugCoverageClasses", ":lib:bundleDebugCoverageClasses")
    assertThat(result.upToDateTasks).containsAtLeast(":app:bundleDebugCoverageClasses", ":lib:bundleDebugCoverageClasses")

    // Adding a source file incrementally adds its class file to the bundled coverage classes.
    lib.files.add("src/main/java/com/example/lib/Added.java", "package com.example.lib; public class Added {}")
    result = build.executor.run(":lib:bundleDebugCoverageClasses")
    assertThat(result.didWorkTasks).contains(":lib:bundleDebugCoverageClasses")
    assertThat(relativeFiles(libClassesDir))
      .containsExactly(
        "com/example/lib/LibJava.class",
        "com/example/lib/LibKotlin.class",
        "com/example/lib/Generated.class",
        "com/example/lib/Added.class",
      )
  }

  @Test
  fun bundleCoverageClasses_includesVariantApiDirectoryClasses_andExcludesJarsAndMetaInf() {
    val build = rule.build
    val lib = build.androidLibrary()

    val result = build.executor.withArgument("-PappendVariantApiClasses=true").run(":lib:bundleDebugCoverageClasses")
    assertThat(result.didWorkTasks).containsAtLeast(":lib:appendDebugClassesDir", ":lib:bundleDebugCoverageClasses")

    val libClassesDir = lib.intermediatesDir.resolve("coverage_classes/debug/bundleDebugCoverageClasses")
    assertThat(relativeFiles(libClassesDir))
      .containsExactly(
        "com/example/lib/LibJava.class",
        "com/example/lib/LibKotlin.class",
        "com/example/lib/Generated.class",
        "com/example/lib/AddedInDir.class",
      )
  }

  @Test
  fun writeCoverageMetadata_writesRootRelativeSourceDirs_andTracksSourceChanges() {
    val build = rule.build
    val app = build.androidApplication()
    val lib = build.androidLibrary()
    val appMetadataFile = app.intermediatesDir.resolve("coverage_metadata/debug/writeDebugCoverageMetadata/coverage-metadata.txt")
    val libMetadataFile = lib.intermediatesDir.resolve("coverage_metadata/debug/writeDebugCoverageMetadata/coverage-metadata.txt")

    var result = build.executor.run(":app:writeDebugCoverageMetadata", ":lib:writeDebugCoverageMetadata", ":lib:compileDebugJavaWithJavac")

    // The task that generates sources runs first: the location of its directory is one of its outputs.
    assertThat(result.didWorkTasks)
      .containsAtLeast(":app:writeDebugCoverageMetadata", ":lib:generateDebugSourcesForTest", ":lib:writeDebugCoverageMetadata")
    val appLines = appMetadataFile.readLines()
    assertThat(appLines.dropLast(1))
      .containsExactly(
        "modulePath=:app",
        "testedVariantName=debug",
        "sourceDirectory=app/src/main/java",
        "sourceDirectory=app/src/debug/java",
        "sourceDirectory=app/src/main/kotlin",
        "sourceDirectory=app/src/debug/kotlin",
      )
      .inOrder()
    assertThat(appLines.last()).matches("sourcesFingerprint=[0-9a-f]{64}")

    val initialLibLines = libMetadataFile.readLines()
    assertThat(initialLibLines.dropLast(1)).containsExactlyElementsIn(EXPECTED_LIB_COVERAGE_METADATA).inOrder()
    val initialLibFingerprint = initialLibLines.last()
    assertThat(initialLibFingerprint).matches("sourcesFingerprint=[0-9a-f]{64}")

    // Re-running with no source or directory changes stays up to date.
    result = build.executor.run(":lib:writeDebugCoverageMetadata")
    assertThat(result.upToDateTasks).contains(":lib:writeDebugCoverageMetadata")

    // Editing a source file (even a comment-only edit) updates the fingerprint so cacheable downstream coverage reports invalidate.
    lib.files.update("src/main/java/com/example/lib/LibJava.java") {
      replaceWith("package com.example.lib; public class LibJava { public static int answer() { return 42; } /* comment */ }")
    }
    result = build.executor.run(":lib:writeDebugCoverageMetadata")
    assertThat(result.didWorkTasks).contains(":lib:writeDebugCoverageMetadata")
    val afterCommentLines = libMetadataFile.readLines()
    assertThat(afterCommentLines.dropLast(1)).containsExactlyElementsIn(EXPECTED_LIB_COVERAGE_METADATA).inOrder()
    val afterCommentFingerprint = afterCommentLines.last()
    assertThat(afterCommentFingerprint).matches("sourcesFingerprint=[0-9a-f]{64}")
    assertThat(afterCommentFingerprint).isNotEqualTo(initialLibFingerprint)

    // Adding a source file also updates the fingerprint.
    lib.files.add("src/main/java/com/example/lib/Added.java", "package com.example.lib; public class Added {}")
    result = build.executor.run(":lib:writeDebugCoverageMetadata", ":lib:compileDebugJavaWithJavac")
    assertThat(result.didWorkTasks).containsAtLeast(":lib:compileDebugJavaWithJavac", ":lib:writeDebugCoverageMetadata")
    val afterAddFingerprint = libMetadataFile.readLines().last()
    assertThat(afterAddFingerprint).isNotEqualTo(afterCommentFingerprint)

    // Moving an unchanged file between two already-registered source roots (src/main/java -> src/debug/java) also re-runs the task and
    // updates the fingerprint so downstream coverage reports refresh their source file paths.
    lib.files.remove("src/main/java/com/example/lib/Added.java")
    lib.files.add("src/debug/java/com/example/lib/Added.java", "package com.example.lib; public class Added {}")
    result = build.executor.run(":lib:writeDebugCoverageMetadata")
    assertThat(result.didWorkTasks).contains(":lib:writeDebugCoverageMetadata")
    val afterMoveFingerprint = libMetadataFile.readLines().last()
    assertThat(afterMoveFingerprint).matches("sourcesFingerprint=[0-9a-f]{64}")
    assertThat(afterMoveFingerprint).isNotEqualTo(afterAddFingerprint)

    // Adding a new source directory re-runs the task and records the root-relative path.
    result = build.executor.withArgument("-PextraSourceDirectory=src/extra/java").run(":lib:writeDebugCoverageMetadata")
    assertThat(result.didWorkTasks).contains(":lib:writeDebugCoverageMetadata")
    val afterExtraDirLines = libMetadataFile.readLines()
    assertThat(afterExtraDirLines.dropLast(1))
      .containsExactlyElementsIn(EXPECTED_LIB_COVERAGE_METADATA + "sourceDirectory=lib/src/extra/java")
    assertThat(afterExtraDirLines.last()).matches("sourcesFingerprint=[0-9a-f]{64}")
  }

  @Test
  fun tasksDoNotRunOnAssemble_andAreNotRegisteredWhenReportAggregationDisabled() {
    val build = rule.build

    val assembleResult = build.executor.run(":app:assembleDebug")
    assertThat(assembleResult.tasks)
      .containsNoneOf(
        ":app:bundleDebugCoverageClasses",
        ":app:writeDebugCoverageMetadata",
        ":lib:bundleDebugCoverageClasses",
        ":lib:writeDebugCoverageMetadata",
      )

    val disabledClassesResult =
      build.executor.with(BooleanOption.REPORT_AGGREGATION_SUPPORT, false).expectFailure().run(":lib:bundleDebugCoverageClasses")
    disabledClassesResult.assertErrorContains("task 'bundleDebugCoverageClasses' not found in project ':lib'")

    val disabledMetadataResult =
      build.executor.with(BooleanOption.REPORT_AGGREGATION_SUPPORT, false).expectFailure().run(":lib:writeDebugCoverageMetadata")
    disabledMetadataResult.assertErrorContains("task 'writeDebugCoverageMetadata' not found in project ':lib'")
  }

  private fun relativeFiles(dir: Path): List<String> =
    dir.toFile().walk().filter { it.isFile }.map { it.relativeTo(dir.toFile()).invariantSeparatorsPath }.toList()

  companion object {
    private val EXPECTED_LIB_COVERAGE_METADATA =
      listOf(
        "modulePath=:lib",
        "testedVariantName=debug",
        "sourceDirectory=lib/src/main/java",
        "sourceDirectory=lib/src/debug/java",
        "sourceDirectory=lib/build/generated/java/generateDebugSourcesForTest",
        "sourceDirectory=lib/src/main/kotlin",
        "sourceDirectory=lib/src/debug/kotlin",
      )
  }
}

/**
 * Adds a generated Java source directory via the Variant API, plus optional extra source directory (`-PextraSourceDirectory=...`) and
 * optional Variant API scoped class directory + jar (`-PappendVariantApiClasses=true`).
 */
class CoverageClassesLibraryCallback : LibraryComponentCallback {
  override fun handleExtension(project: Project, androidComponents: LibraryAndroidComponentsExtension) {
    val extraSourceDirectory = project.providers.gradleProperty("extraSourceDirectory")
    val appendVariantApiClasses = project.providers.gradleProperty("appendVariantApiClasses")
    androidComponents.onVariants { variant ->
      val variantName = variant.name.replaceFirstChar { it.uppercase() }
      val generator = project.tasks.register("generate${variantName}SourcesForTest", GenerateCoverageClassesSourcesTask::class.java)
      variant.sources.java?.addGeneratedSourceDirectory(generator, GenerateCoverageClassesSourcesTask::outputDirectory)
      if (extraSourceDirectory.isPresent) {
        variant.sources.java?.addStaticSourceDirectory(extraSourceDirectory.get())
      }
      if (appendVariantApiClasses.orNull == "true") {
        val dirTask = project.tasks.register("append${variantName}ClassesDir", AppendCoverageClassesDirTask::class.java)
        variant.artifacts
          .forScope(ScopedArtifacts.Scope.PROJECT)
          .use(dirTask)
          .toAppend(ScopedArtifact.CLASSES, AppendCoverageClassesDirTask::outputDirectory)

        val jarTask = project.tasks.register("append${variantName}ClassesJar", AppendCoverageClassesJarTask::class.java)
        variant.artifacts
          .forScope(ScopedArtifacts.Scope.PROJECT)
          .use(jarTask)
          .toAppend(ScopedArtifact.CLASSES, AppendCoverageClassesJarTask::outputJar)
      }
    }
  }
}

abstract class GenerateCoverageClassesSourcesTask : DefaultTask() {
  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun generate() {
    val source = outputDirectory.get().asFile.resolve("com/example/lib/Generated.java")
    source.parentFile.mkdirs()
    source.writeText("package com.example.lib; public class Generated {}")
  }
}

abstract class AppendCoverageClassesDirTask : DefaultTask() {
  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun generate() {
    val dir = outputDirectory.get().asFile
    dir.resolve("com/example/lib").mkdirs()
    dir.resolve("com/example/lib/AddedInDir.class").writeBytes(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
    dir.resolve("META-INF/services").mkdirs()
    dir.resolve("META-INF/MANIFEST.MF").writeText("Manifest-Version: 1.0\n")
    dir.resolve("META-INF/services/com.example.Service").writeText("com.example.lib.AddedInDir\n")
  }
}

abstract class AppendCoverageClassesJarTask : DefaultTask() {
  @get:OutputFile abstract val outputJar: RegularFileProperty

  @TaskAction
  fun generate() {
    val jar = outputJar.get().asFile
    jar.parentFile.mkdirs()
    JarOutputStream(jar.outputStream().buffered()).use { out ->
      out.putNextEntry(JarEntry("com/example/lib/AddedInJar.class"))
      out.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
      out.closeEntry()
    }
  }
}
