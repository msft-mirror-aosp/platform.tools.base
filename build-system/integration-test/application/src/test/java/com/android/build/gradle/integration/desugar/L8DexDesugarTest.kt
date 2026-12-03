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

package com.android.build.gradle.integration.desugar

import com.android.build.gradle.integration.common.fixture.DESUGAR_DEPENDENCY_VERSION
import com.android.build.gradle.integration.common.fixture.GradleTestProject
import com.android.build.gradle.integration.common.fixture.app.MinimalSubProject
import com.android.build.gradle.integration.common.truth.ScannerSubject
import com.android.build.gradle.integration.common.truth.TruthHelper
import com.android.build.gradle.integration.common.truth.TruthHelper.assertThatApk
import com.android.build.gradle.integration.common.utils.TestFileUtils
import com.android.build.gradle.internal.dependency.L8DesugarLibTransform
import com.android.build.gradle.options.IntegerOption
import com.android.testutils.apk.AndroidArchive.checkValidClassName
import com.android.testutils.apk.Dex
import com.android.testutils.truth.DexSubject.assertThat
import kotlin.test.fail
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class L8DexDesugarTest {

  @Rule @JvmField val project = GradleTestProject.builder().fromTestApp(MinimalSubProject.app("com.example.test")).create()

  private val desugarClass = "Lj$/util/stream/Stream;"
  private val desugarClassCompanion = "Lj$/util/stream/Stream$-CC;"
  private val normalClass = "Lcom/example/test/BuildConfig;"

  @Before
  fun setUp() {
    project.buildFile.appendText(
      "\n" +
        """
            android {
                compileOptions.coreLibraryDesugaringEnabled = true
                buildFeatures {
                    buildConfig = true
                }
            }
            dependencies {
                coreLibraryDesugaring "$DESUGAR_DEPENDENCY"
            }
        """
          .trimIndent()
    )
  }

  @Test
  fun testNativeMultiDexWithoutKeepRule() {
    normalSetUp()
    project.executor().run("assembleDebug")
    val apk = project.getApk(GradleTestProject.ApkType.DEBUG)
    val desugarLibDex: Dex = getDexWithDesugarClass(desugarClass, apk.allDexes) ?: fail("Failed to find the dex with desugar lib classes")
    assertThat(desugarLibDex).doesNotContainClasses(normalClass)
  }

  @Test
  fun testLegacyMultidexMainDexIsNotDesugarLib() {
    normalSetUp()
    project.buildFile.appendText(
      "\n" +
        """
        android.defaultConfig.minSdkVersion = 19
        """
          .trimIndent()
    )
    project.executor().run("assembleDebug")
    val apk = project.getApk(GradleTestProject.ApkType.DEBUG)
    assertThatApk(apk).doesNotContainMainClass(desugarClass)
    assertThatApk(apk).hasSecondaryClass(desugarClass)
  }

  @Test
  fun testNativeMultiDexWithoutKeepRuleBundle() {
    normalSetUp()
    project.executor().run("bundleDebug")
    project.getBundle(GradleTestProject.ApkType.DEBUG).use {
      val desugarLibDex: Dex =
        getDexWithDesugarClass(desugarClass, it.getDexListForModule("base")) ?: fail("Failed to find the dex with desugar lib classes")
      assertThat(desugarLibDex).doesNotContainClasses(normalClass)
    }
  }

  /** Java 8 language desugaring is always required for core library desugaring. */
  @Test
  fun testLangDesugarPrerequisite() {
    project.buildFile.appendText(
      "\n" +
        """
        android.defaultConfig.minSdkVersion = 21
        android.compileOptions.sourceCompatibility 1.7
        android.compileOptions.targetCompatibility 1.7
        """
          .trimIndent()
    )
    // check error message in debug build
    val debugResult = project.executor().expectFailure().run("assembleDebug")
    TruthHelper.assertThat(debugResult.failureMessage)
      .contains("In order to use core library desugaring, please enable java 8 language desugaring " + "with D8 or R8.")
    // check error message in release build
    val releaseResult = project.executor().expectFailure().run("clean", "assembleRelease")
    TruthHelper.assertThat(releaseResult.failureMessage)
      .contains("In order to use core library desugaring, please enable java 8 language desugaring " + "with D8 or R8.")

    project.buildFile.appendText(
      "\n" +
        """
        android.compileOptions.sourceCompatibility = JavaVersion.VERSION_1_8
        android.compileOptions.targetCompatibility = JavaVersion.VERSION_1_8
        """
          .trimIndent()
    )
    project.executor().run("assembleRelease")
  }

  /**
   * Verifies that the L8 mapping file is correctly generated and merged into the final R8 obfuscation mapping file when core library
   * desugaring is enabled.
   */
  @Test
  fun testMappingFileIsGeneratedAndMerged() {
    normalSetUp()
    project.buildFile.appendText(
      "\n" +
        """
        android {
            buildTypes {
                debug {
                    minifyEnabled true
                    proguardFiles getDefaultProguardFile('proguard-android-optimize.txt'), 'proguard-rules.pro'
                }
            }
        }
        """
          .trimIndent()
    )

    project.file("proguard-rules.pro").writeText("-keep class com.example.test.BuildConfig { *; }")

    project.executor().run("assembleDebug")

    val mappingFile = project.file("build/outputs/mapping/debug/mapping.txt")

    assertTrue("Mapping file should exist at $mappingFile", mappingFile.exists())

    val content = mappingFile.readLines()

    // Verify App Mapping (R8)
    val hasAppMapping = content.any { it.contains("com.example.test.BuildConfig ->") }
    TruthHelper.assertThat(hasAppMapping).named("Contains App Mapping").isTrue()

    // Verify L8 Mapping (Desugared Lib)
    val hasL8Header = content.any { it.contains(EXPECTED_L8_HEADER) }
    TruthHelper.assertThat(hasL8Header).named("Contains L8 Separator").isTrue()

    val mappingPrtFile = project.file("build/outputs/mapping/debug/mapping.prt")
    assertTrue("Partitioned mapping file should exist at $mappingPrtFile", mappingPrtFile.exists())

    // Verify Partitioned Mapping (.prt) Contents
    java.util.zip.ZipFile(mappingPrtFile).use { zipFile ->
      val entries = zipFile.entries().toList().map { it.name }
      TruthHelper.assertThat(entries).named("Partitioned Mapping contains METADATA").contains("METADATA")
      TruthHelper.assertThat(entries.size).named("Partitioned Mapping contains multiple partitions").isGreaterThan(1)
    }
  }

  /**
   * Verifies that the L8 mapping merge logic is skipped when core library desugaring is disabled, ensuring standard R8 builds are
   * unaffected and do not contain L8 artifacts.
   */
  @Test
  fun testMappingNotMergedWhenDesugaringDisabled() {
    project.buildFile.appendText(
      "\n" +
        """
        android {
            compileOptions.coreLibraryDesugaringEnabled = false
            buildTypes.debug {
                minifyEnabled true
                proguardFiles getDefaultProguardFile('proguard-android-optimize.txt'), 'proguard-rules.pro'
            }
        }
        """
          .trimIndent()
    )

    project.file("proguard-rules.pro").writeText("-keep class com.example.test.BuildConfig { *; }")

    project.executor().run("assembleDebug")

    val mappingFile = project.file("build/outputs/mapping/debug/mapping.txt")

    assertTrue("Mapping file should exist from R8", mappingFile.exists())

    val content = mappingFile.readLines()

    // It must contain R8 mappings
    val hasAppMapping = content.any { it.contains("com.example.test.BuildConfig ->") }
    TruthHelper.assertThat(hasAppMapping).named("Contains App Mapping").isTrue()

    // It must not contain L8 content
    val hasL8Header = content.any { it.contains(EXPECTED_L8_HEADER) }
    TruthHelper.assertThat(hasL8Header).named("Should NOT contain L8 Separator").isFalse()
  }

  /**
   * Regression test for b/532206373.
   *
   * Two things together used to give L8 the same file as both its input and output mapping:
   * - tasks are configured eagerly (here `tasks.all {}`, which large builds and older plugins often do)
   * - a third-party plugin transforms OBFUSCATION_MAPPING_FILE (here a task like the Kotlin Compose mapping merge)
   *
   * L8 then deleted the shared file during its output clean-up before reading it, and replaced the whole obfuscation mapping with a stub
   * that held only the L8 section. The final mapping must keep the R8 mapping, the third-party section and the L8 section, and every task
   * in the transform chain must write to its own file.
   */
  @Test
  fun testMappingIsMergedWithEagerTaskConfigurationAndThirdPartyTransform() {
    normalSetUp()
    project.buildFile.appendText(
      "\n" +
        """
        android {
            buildTypes {
                debug {
                    minifyEnabled true
                    proguardFiles getDefaultProguardFile('proguard-android-optimize.txt'), 'proguard-rules.pro'
                }
            }
        }

        abstract class AppendMappingSectionTask extends DefaultTask {
            @InputFile abstract RegularFileProperty getOriginalFile()
            @OutputFile abstract RegularFileProperty getOutput()

            @TaskAction
            void run() {
                File inFile = originalFile.get().asFile
                File outFile = output.get().asFile
                if (inFile.canonicalPath == outFile.canonicalPath) {
                    throw new GradleException("Transform input and output are the same file: " + inFile)
                }
                outFile.text = inFile.text + "\n$THIRD_PARTY_SECTION\n"
            }
        }

        androidComponents {
            onVariants(selector().withBuildType("debug")) { variant ->
                def task = project.tasks.register("appendMappingSection" + variant.name.capitalize(), AppendMappingSectionTask)
                variant.artifacts.use(task)
                    .wiredWithFiles({ it.originalFile }, { it.output })
                    .toTransform(com.android.build.api.artifact.SingleArtifact.OBFUSCATION_MAPPING_FILE.INSTANCE)
            }
        }

        // Configure every task as soon as it is registered.
        tasks.all { }
        """
          .trimIndent()
    )
    project.file("proguard-rules.pro").writeText("-keep class com.example.test.BuildConfig { *; }")

    // Run the transform explicitly: depending on the transform order, nothing in assembleDebug may consume the final mapping.
    project.executor().run("assembleDebug", "appendMappingSectionDebug")

    val content = project.file("build/outputs/mapping/debug/mapping.txt").readLines()
    TruthHelper.assertThat(content.any { it.contains("com.example.test.BuildConfig ->") }).named("Contains App Mapping").isTrue()
    TruthHelper.assertThat(content).named("Mapping content").contains(THIRD_PARTY_SECTION)
    TruthHelper.assertThat(content).named("Mapping content").contains(EXPECTED_L8_HEADER)
  }

  /** MultidexEnabled is required for core library desugaring when minSdkVersion is less than 21. */
  @Test
  fun testMultidexEnabledPrerequisite() {
    project.buildFile.appendText(
      "\n" +
        """
        android.defaultConfig.minSdkVersion = 19
        android.compileOptions.sourceCompatibility = JavaVersion.VERSION_1_8
        android.compileOptions.targetCompatibility = JavaVersion.VERSION_1_8
        """
          .trimIndent()
    )

    val result = project.executor().expectFailure().run("assembleDebug")
    TruthHelper.assertThat(result.failureMessage).contains("In order to use core library desugaring, please enable multidex.")

    project.buildFile.appendText(
      "\n" +
        """
        android.defaultConfig.multiDexEnabled = true
        """
          .trimIndent()
    )
    project.executor().run("assembleDebug")
  }

  @Test
  fun testMissingCoreLibraryDependency() {
    normalSetUp()
    // make sure core library dependency is missing
    TestFileUtils.searchAndReplace(project.buildFile, """coreLibraryDesugaring "$DESUGAR_DEPENDENCY"""", "")
    // check error message when L8DexDesugarLibTransform runs
    var result = project.executor().expectFailure().run("assembleDebug")
    result.stderr.use { ScannerSubject.assertThat(it).contains(MISSING_DEPS_ERROR) }
    // check error message when L8DexDesugarLibTask runs
    result = project.executor().expectFailure().run("clean", "assembleRelease")
    result.stderr.use { ScannerSubject.assertThat(it).contains(MISSING_DEPS_ERROR) }
  }

  /** Regression test for b/204795033. */
  @Test
  fun testL8HandlesTargetDevice() {
    normalSetUp()
    project.buildFile.appendText(
      "\n" +
        """
        android.defaultConfig.minSdkVersion = 21
        """
          .trimIndent()
    )

    project.executor().with(IntegerOption.IDE_TARGET_DEVICE_API, 24).run("assembleDebug")
    val apkApi24 = project.getApk(GradleTestProject.ApkType.DEBUG, GradleTestProject.ApkLocation.Intermediates)
    assertThatApk(apkApi24).doesNotContainClass(desugarClassCompanion)

    project.executor().with(IntegerOption.IDE_TARGET_DEVICE_API, 23).run("assembleDebug")
    val apkApi23 = project.getApk(GradleTestProject.ApkType.DEBUG, GradleTestProject.ApkLocation.Intermediates)
    assertThatApk(apkApi23).hasClass(desugarClassCompanion)
  }

  /** Regression test for b/293206305. */
  @Test
  fun testL8DesugarLibTransformWithDifferentMinSdkVersions() {
    project.buildFile.appendText(
      "\n" +
        """
        android {
            flavorDimensions "flavor"
            productFlavors {
                foo {
                    dimension "flavor"
                    minSdkVersion 22
                }
                bar {
                    dimension "flavor"
                    minSdkVersion 24
                }
            }
        }
        """
          .trimIndent()
    )
    val result = project.executor().run(":l8DexDesugarLibFooRelease", ":l8DexDesugarLibBarRelease")

    // Check that the transform is executed once for each minSdkVersion
    result.assertOutputContains("Running ${L8DesugarLibTransform::class.java.simpleName} with minSdkVersion = 22")
    result.assertOutputContains("Running ${L8DesugarLibTransform::class.java.simpleName} with minSdkVersion = 24")
  }

  /**
   * L8 uses the shared R8/D8 thread pool only in minified builds, where it runs after R8 on the critical path. Debug and non-minified
   * release builds keep running L8 on a direct executor.
   */
  @Test
  fun testL8UsesSharedThreadPoolOnlyWhenMinified() {
    normalSetUp()
    project.buildFile.appendText(
      "\n" +
        """
        android {
            buildTypes {
                release {
                    minifyEnabled true
                    proguardFiles getDefaultProguardFile('proguard-android-optimize.txt'), 'proguard-rules.pro'
                }
                unminifiedRelease {
                    initWith release
                    minifyEnabled false
                }
            }
        }
        tasks.withType(com.android.build.gradle.internal.tasks.L8DexDesugarLibTask).configureEach {
            doFirst { task ->
                println("${'$'}{task.name} useSharedThreadPool=${'$'}{task.useSharedThreadPool.get()}")
            }
        }
        """
          .trimIndent()
    )
    // Keep a class so that R8 produces code for L8 to trace.
    project.file("proguard-rules.pro").writeText("-keep class com.example.test.BuildConfig { *; }")
    val result = project.executor().run(":l8DexDesugarLibDebug", ":l8DexDesugarLibRelease", ":l8DexDesugarLibUnminifiedRelease")
    result.assertOutputContains("l8DexDesugarLibDebug useSharedThreadPool=false")
    result.assertOutputContains("l8DexDesugarLibRelease useSharedThreadPool=true")
    result.assertOutputContains("l8DexDesugarLibUnminifiedRelease useSharedThreadPool=false")
  }

  private fun normalSetUp() {
    project.buildFile.appendText(
      "\n" +
        """
        android.defaultConfig.minSdkVersion = 21
        android.defaultConfig.multiDexEnabled = true
        android.compileOptions.sourceCompatibility = JavaVersion.VERSION_1_8
        android.compileOptions.targetCompatibility = JavaVersion.VERSION_1_8
        """
          .trimIndent()
    )
  }

  private fun getDexWithDesugarClass(desugarClass: String, dexes: Collection<Dex>): Dex? = dexes.find {
    checkValidClassName(desugarClass)
    it.classes.keys.contains(desugarClass)
  }

  companion object {
    private const val DESUGAR_DEPENDENCY = "com.android.tools:desugar_jdk_libs:$DESUGAR_DEPENDENCY_VERSION"
    private const val MISSING_DEPS_ERROR =
      "coreLibraryDesugaring configuration contains no " +
        "dependencies. If you intend to enable core library desugaring, please add " +
        "dependencies to coreLibraryDesugaring configuration."
    private const val EXPECTED_L8_HEADER = "# L8 Desugaring Mapping"
    private const val THIRD_PARTY_SECTION = "# Third-party mapping section"
  }
}
