/*
 * Copyright (C) 2019 The Android Open Source Project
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

package com.android.build.gradle.integration.resources

import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.internal.scope.InternalArtifactType
import com.android.build.gradle.options.BooleanOption
import com.android.testutils.TestInputsGenerator.jarWithTextEntries
import com.android.utils.FileUtils
import com.google.common.truth.Truth.assertThat
import java.util.zip.ZipFile
import kotlin.io.path.exists
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Tests related to [MergeJavaResourceTask] */
@RunWith(Parameterized::class)
class MergeJavaResourceTaskTest(val enableOptimizations: Boolean, val enableBuildConfigAsBytecode: Boolean) {

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "enableOptimizations={0}, enableBuildConfigAsBytecode={1}")
    fun data() = listOf(arrayOf(true, true), arrayOf(true, false), arrayOf(false, true), arrayOf(false, false))
  }

  @get:Rule
  val rule =
    GradleRule.configure()
      .withMavenRepository {
        jar("com.example:lib1:0.1").addTextFile("conflict_res", "a")
        jar("com.example:lib2:0.1").addTextFile("conflict_res", "b")
        jar("com.example:libWithAdditionalArtifact:0.1").addTextFile("content1", "a").addTextFile("content2", "b")
        aar("com.example", "aarWithMultipleJars", "0.1")
          .addSecondaryJar("common-jvm") { addTextFile("META-INF/MANIFEST.MF", "a") }
          .addSecondaryJar("common") { addTextFile("META-INF/MANIFEST.MF", "b") }
          .addSecondaryJar("core") { addTextFile("META-INF/MANIFEST.MF", "c") }
      }
      .from {
        androidApplication {
          android {
            namespace = "com.example.test"
            buildFeatures { buildConfig = true }
          }
        }
        gradleProperties {
          add(BooleanOption.ENABLE_JAVA_RESOURCE_OPTIMIZATIONS, enableOptimizations)
          add(BooleanOption.ENABLE_BUILD_CONFIG_AS_BYTECODE, enableBuildConfigAsBytecode)
        }
      }

  @Test
  fun ensureHelpfulErrorMessageOnConflict() {
    val build = rule.build {
      androidApplication {
        dependencies {
          implementation("com.example:lib1:0.1")
          implementation("com.example:lib2:0.1")
        }
      }
    }
    val failure = build.executor.expectFailure().run("assembleDebug")
    // Ensure that the inputs are included in the stderr output.
    failure.assertFailureMessage().contains("2 files found with path 'conflict_res' from inputs:\n - ")
  }

  @Test
  fun ensureNoJavacDependencyIfNoAnnotationProcessor() {
    val build = rule.build.executor.run("clean", "app:mergeDebugJavaResource")
    assertThat(build.didWorkTasks).doesNotContain("app:compileDebugJavaWithJavac")
  }

  @Test
  fun ensureJavacDependencyIfAnnotationProcessor() {
    val build = rule.build {
      androidApplication {
        dependencies { add("annotationProcessor", localJar("empty.jar") { jarWithTextEntries() }) }
        // A Java source, so that javac has input when BuildConfig is generated as bytecode.
        files { add("src/main/java/com/example/test/Foo.java", "package com.example.test;\n\nclass Foo {}\n") }
      }
    }
    build.executor.run("clean", "app:mergeDebugJavaResource").also {
      assertThat(it.didWorkTasks).contains(":app:compileDebugJavaWithJavac")
    }
  }

  @Test
  fun ensureJavacDependencyIfAnnotationProcessorAddedViaDefaultDependencies() {
    val build = rule.build {
      // A Java source, so that javac has input when BuildConfig is generated as bytecode.
      androidApplication { files { add("src/main/java/com/example/test/Foo.java", "package com.example.test;\n\nclass Foo {}\n") } }
    }
    build
      .androidApplication()
      .files
      .update("build.gradle")
      .append(
        """
        |configurations['annotationProcessor'].defaultDependencies { dependencies ->
        |    dependencies.add(owner.project.dependencies.create(files('empty.jar')))
        |}
        """
          .trimMargin()
      )
    val gradleBuildResult = build.executor.run("clean", ":app:mergeDebugJavaResource")
    assertThat(gradleBuildResult.didWorkTasks).contains(":app:compileDebugJavaWithJavac")
  }

  @Test
  fun ensureJavaResIsNotRunningWhenOnlyClassesChange() {
    val build = rule.build {
      androidApplication {
        files {
          add(
            "src/main/com/android/tests/basic/NewSourceFile.java",
            """
            package com.android.tests.basic;

            class NewSourceFile {
                public static int foo() {
                    return 154;
                }
            }
            """
              .trimIndent(),
          )
        }
      }
    }
    build.executor.run("assembleDebug")

    build
      .androidApplication()
      .files
      .update("src/main/com/android/tests/basic/NewSourceFile.java")
      .replaceWith(
        """
        package com.android.tests.basic;

        class NewSourceFile {
            public static int foo() {
                return 154;
            }
        }
        """
          .trimIndent()
      )
    val gradleBuildResult = build.executor.run("assembleDebug")
    assertThat(gradleBuildResult.upToDateTasks).contains(":app:mergeDebugJavaResource")
  }

  @Test
  fun ensureJavaResIsNotRunningWhenOnlyNativeLibsChange() {
    val build = rule.build
    build.executor.run("assembleDebug")
    val newNativeLib = build.androidApplication().resolve("src/main/jniLibs/x86/library.so")
    assertThat(newNativeLib.exists()).isFalse()
    FileUtils.writeToFile(newNativeLib.toFile(), "some_native_lib")
    assertThat(newNativeLib.exists()).isTrue()
    val gradleBuildResult = build.executor.run("assembleDebug")
    assertThat(gradleBuildResult.upToDateTasks).contains(":app:mergeDebugJavaResource")
  }

  @Test
  fun ensureJavaResIsRunningWhenResourcesIsAdded() {
    val build = rule.build
    build.executor.run("assembleDebug")
    val newSourceFile = build.androidApplication().resolve("src/main/resources/com/android/tests/app.txt")
    assertThat(newSourceFile.exists()).isFalse()
    FileUtils.writeToFile(newSourceFile.toFile(), """does_not_matter""".trimIndent())
    val gradleBuildResult = build.executor.run("assembleDebug")
    val javaResTask = gradleBuildResult.findTask("app:mergeDebugJavaResource")
    assertThat(gradleBuildResult.upToDateTasks).doesNotContain(":app:mergeDebugJavaResource")
  }

  @Test
  fun ensureJavaResIsRunningWhenResourcesIsChanged() {
    val build = rule.build
    build.executor.run("assembleDebug")
    val newSourceFile = build.androidApplication().resolve("src/main/resources/com/android/tests/app.txt")
    assertThat(newSourceFile.exists()).isFalse()
    FileUtils.writeToFile(newSourceFile.toFile(), """does_not_matter""".trimIndent())
    build.executor.run("assembleDebug")
    FileUtils.writeToFile(newSourceFile.toFile(), """does_not_matter_version_2""".trimIndent())
    val gradleBuildResult = build.executor.run("assembleDebug")
    val javaResTask = gradleBuildResult.findTask("app:mergeDebugJavaResource")
    assertThat(gradleBuildResult.upToDateTasks).doesNotContain(":app:mergeDebugJavaResource")
  }

  @Test
  fun ensureJavaResIsRunningWhenResourcesIsRemoved() {
    val build = rule.build
    build.executor.run("assembleDebug")
    val newSourceFile = build.androidApplication().resolve("src/main/resources/com/android/tests/app/txt")
    assertThat(newSourceFile.exists()).isFalse()
    FileUtils.writeToFile(newSourceFile.toFile(), """does_not_matter""".trimIndent())
    build.executor.run("assembleDebug")
    assertThat(newSourceFile.toFile().delete()).isTrue()
    val gradleBuildResult = build.executor.run("assembleDebug")
    val javaResTask = gradleBuildResult.findTask("app:mergeDebugJavaResource")
    assertThat(gradleBuildResult.upToDateTasks).doesNotContain(":app:mergeDebugJavaResource")
  }

  @Test
  fun ensureJavaResIsRunningWhenDirIsAdded() {
    val build = rule.build
    build.executor.run(":app:mergeDebugJavaResource")
    val newResourcesDir = build.androidApplication().resolve("src/main/resources/com/android/tests/empty_dir")
    assertThat(newResourcesDir.exists()).isFalse()
    assertThat(newResourcesDir.toFile().mkdirs()).isTrue()
    val preMergeTask = if (enableOptimizations) ":app:compressDebugJavaRes" else ":app:processDebugJavaRes"
    build.executor.run(":app:mergeDebugJavaResource").run {
      assertTask(preMergeTask).didWork()
      if (!enableOptimizations) {
        assertTask(":app:mergeDebugJavaResource").didWork()
      }
    }
  }

  // Regression test for b/377366954
  @Test
  fun javaResIncrementalBuildWithAdditionalArtifact() {
    val build = rule.build {
      androidApplication { android { dependencies { implementation("com.example:libWithAdditionalArtifact:0.1") } } }
    }
    build.executor.run("clean", "app:mergeDebugJavaResource")
    val newResourceFile = build.androidApplication().resolve("src/main/resources/file.txt")
    assertThat(newResourceFile.exists()).isFalse()
    FileUtils.writeToFile(newResourceFile.toFile(), "resource")
    build.executor.run(":app:mergeDebugJavaResource")
  }

  @Test
  fun testNoCompressDecompression() {
    val build = rule.build {
      androidApplication {
        android { androidResources { noCompress += "no_compress.txt" } }
        files {
          add(
            "src/main/resources/no_compress.txt",
            "The compressor leaves very small entries uncompressed if their uncompressed size is less than their " +
              "compressed size, so content must be large enough to use the compressed data.",
          )
          add(
            "src/main/resources/compress.txt",
            "The compressor leaves very small entries uncompressed if their " +
              "uncompressed size is less than their compressed size, so content must be large enough to use the compressed data.",
          )
        }
      }
    }

    build.executor.run(":app:mergeDebugJavaResource")

    val mergedJar =
      build.androidApplication().resolve(InternalArtifactType.MERGED_JAVA_RES).resolve("debug/mergeDebugJavaResource/base.jar")
    assertThat(mergedJar.toFile().exists()).isTrue()

    ZipFile(mergedJar.toFile()).use { zip ->
      val uncompressedEntry = zip.getEntry("no_compress.txt")
      assertThat(uncompressedEntry.method).isEqualTo(java.util.zip.ZipEntry.STORED)

      val compressedEntry = zip.getEntry("compress.txt")
      assertThat(compressedEntry.method).isEqualTo(java.util.zip.ZipEntry.DEFLATED)
    }
  }

  @Test
  fun aarWithMultipleJarsUsesDefaultPackagingOptions() {
    val build = rule.build {
      androidApplication {
        dependencies {
          implementation("com.example:aarWithMultipleJars:0.1")
        }
      }
    }

    build.executor.run(":app:mergeReleaseJavaResource")

    val mergedJar =
      build.androidApplication().resolve(InternalArtifactType.MERGED_JAVA_RES).resolve("release/mergeReleaseJavaResource/base.jar")
    assertThat(mergedJar.toFile().exists()).isTrue()

    ZipFile(mergedJar.toFile()).use { zip ->
      assertThat(zip.getEntry("META-INF/MANIFEST.MF")).isNull()
    }
  }
}
