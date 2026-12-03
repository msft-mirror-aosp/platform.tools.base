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

import com.android.Version
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import com.android.build.gradle.integration.common.fixture.GradleBuildResult
import com.android.build.gradle.integration.common.fixture.project.GradleBuild
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.AndroidProjectDefinition.Companion.DEFAULT_LIB_PATH
import com.android.build.gradle.integration.common.fixture.project.plugins.ApplicationComponentCallback
import com.android.build.gradle.integration.common.fixture.project.plugins.LibraryComponentCallback
import com.android.build.gradle.internal.publishing.AndroidArtifacts
import com.android.build.gradle.internal.publishing.TEST_SUITE_ATTRIBUTE
import com.android.build.gradle.options.BooleanOption
import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readLines
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.junit.Rule
import org.junit.Test

/**
 * Checks what a module publishes per test suite, for the consumers that select a test suite: the results and the coverage data of the test
 * tasks of the suite, and what computing code coverage from that data needs, which are the classes of the module and its source
 * directories.
 *
 * The library has unit tests and a host test suite, both with code coverage, and the device tests that every library has. The application
 * depends on it, and has a task that resolves the data of the test suite that the `testSuite` property names.
 */
class TestSuiteDataPublishingTest {

  @get:Rule
  val rule =
    GradleRule.configure()
      .withMavenRepository {
        jar("org.junit.platform:junit-platform-engine:1.13.3")
        jar("org.junit.platform:junit-platform-launcher:1.13.3")
        jar("org.jetbrains.kotlin:kotlin-stdlib:2.1.20")
        jar("com.test:toy-junit-engine:1.0")
          .addClasses(ToyJunitEngineForTesting::class.java, ToyTestDescriptor::class.java, TestEngineLogger::class.java)
          .addTextFile("META-INF/services/org.junit.platform.engine.TestEngine", ToyJunitEngineForTesting::class.java.name)
      }
      .from {
        gradleProperties { add(BooleanOption.TEST_SUITE_SUPPORT, true) }
        androidLibrary {
          android {
            buildTypes { named("debug") { it.enableUnitTestCoverage = true } }
            testOptions.customSuites.create("hostSuite") {
              it.codeCoverage = true
              it.useJunitEngine.apply {
                includeEngines.add("[engine:toy-junit-engine-for-tests]")
                enginesDependencies.add("com.android.tools.build:gradle-api:${Version.ANDROID_GRADLE_PLUGIN_VERSION}")
                enginesDependencies.add("org.junit.platform:junit-platform-launcher")
                enginesDependencies.add("com.test:toy-junit-engine:1.0")
                enginesDependencies.add("org.junit.platform:junit-platform-engine:1.13.3")
              }
              it.hostJar {}
              it.targetVariants.add("debug")
              it.targets.create("t1") {}
            }
          }
          pluginCallbacks += AddSourceDirectoriesCallback::class.java
          dependencies { testImplementation("junit:junit:4.13.2") }
          files {
            add(
              "src/main/java/com/example/lib/Lib.java",
              "package com.example.lib; public class Lib { public static int answer() { return 42; } }",
            )
            add(
              "src/test/java/com/example/lib/LibTest.java",
              // language=java
              """
              package com.example.lib;

              import org.junit.Assert;
              import org.junit.Test;

              public class LibTest {
                  @Test
                  public void answer() {
                      Assert.assertEquals(42, Lib.answer());
                  }
              }
              """
                .trimIndent(),
            )
            add("src/hostSuite/java/com/example/lib/HostSuiteTest.java", "package com.example.lib; public class HostSuiteTest {}")
          }
        }
        androidApplication {
          pluginCallbacks += ResolveTestSuiteDataCallback::class.java
          dependencies { implementation(project(DEFAULT_LIB_PATH)) }
        }
      }

  @Test
  fun aConsumerOfTheUnitTests_onlyRunsTheirTask_andGetsTheirData() {
    val build = rule.build

    val result = build.executor.withArgument("-PtestSuite=UnitTest").run(":app:resolveTestSuiteData")

    assertThat(result.didWorkTasks)
      .containsAtLeast(":lib:testDebugUnitTest", ":lib:bundleDebugCoverageClasses", ":lib:writeDebugCoverageMetadata")
    // The tasks of the other test suites aren't even in the task graph, nor are the tasks that collect the data of all the test suites.
    assertThat(result.testTasksOfTheLibrary()).containsExactly(":lib:testDebugUnitTest")
    assertThat(result.tasks.filter { it.contains("HostSuite") }).isEmpty()

    val data = build.resolvedTestSuiteData()
    // The results that are published are those that the task prepares for the reports, named after the test class and a hash.
    assertThat(data.getValue("testResults").single().listDirectoryEntries("TEST-com.example.lib.LibTest_*.xml")).hasSize(1)
    val coverageData = data.getValue("coverageData").single()
    assertThat(coverageData.listDirectoryEntries().map { it.name }).containsExactly("testDebugUnitTest.exec", "metadata.txt")
    assertThat(coverageData.resolve("metadata.txt").readLines())
      .containsAtLeast("modulePath=:lib", "testedVariantName=debug", "testSuiteName=UnitTest")
    build.assertCoverageClassesOfTheLibrary(data.getValue("coverageClasses"))
  }

  @Test
  fun aConsumerOfATestSuite_onlyRunsItsTasks_andGetsItsData() {
    val build = rule.build

    // Test suites match ignoring case, as the reports filter them.
    val result = build.executor.withArgument("-PtestSuite=hostsuite").run(":app:resolveTestSuiteData")

    val testTask = "testDebugHostSuiteT1TestSuite"
    assertThat(result.didWorkTasks).containsAtLeast(":lib:$testTask", ":lib:bundleDebugCoverageClasses", ":lib:writeDebugCoverageMetadata")
    assertThat(result.testTasksOfTheLibrary()).containsExactly(":lib:$testTask")
    assertThat(result.tasks.filter { it.contains("UnitTest") }).isEmpty()

    val data = build.resolvedTestSuiteData()
    assertThat(data.getValue("testResults").single().listDirectoryEntries("TEST-*.xml")).hasSize(1)
    val coverageData = data.getValue("coverageData").single()
    assertThat(coverageData.listDirectoryEntries().map { it.name }).containsExactly("$testTask.exec", "metadata.txt")
    assertThat(coverageData.resolve("metadata.txt").readLines())
      .containsAtLeast("modulePath=:lib", "testedVariantName=debug", "testSuiteName=hostSuite", "testTarget=t1")
    build.assertCoverageClassesOfTheLibrary(data.getValue("coverageClasses"))
  }

  @Test
  fun aConsumerOfATestSuiteThatAModuleDoesNotHave_getsNothingFromIt_andRunsNoneOfItsTasks() {
    val build = rule.build

    val result = build.executor.withArgument("-PtestSuite=otherSuite").run(":app:resolveTestSuiteData")

    // The module isn't even compiled: its classes are published with the coverage data of each of its test suites.
    assertThat(result.tasks.filter { it.startsWith(":lib:") }).isEmpty()
    assertThat(build.resolvedTestSuiteData()).isEmpty()
  }

  /** The test tasks of the library that are in the task graph, and its tasks that collect test results. */
  private fun GradleBuildResult.testTasksOfTheLibrary(): List<String> = tasks.filter {
    it.startsWith(":lib:test") || it.startsWith(":lib:connected") || it.contains("TestResultsCollection")
  }

  /** The files that the task of the application resolved, by kind. */
  private fun GradleBuild.resolvedTestSuiteData(): Map<String, List<Path>> =
    androidApplication()
      .buildDir
      .resolve(ResolveTestSuiteDataTask.OUTPUT_FILE_NAME)
      .readLines()
      .filter { it.isNotEmpty() }
      .groupBy({ it.substringBefore('=') }, { Paths.get(it.substringAfter('=')) })

  /**
   * Checks what a consumer gets to compute the code coverage of the library: the directory of its classes, including those compiled from
   * generated sources and not its R classes, and the file with its source directories. It's the same for every test suite.
   */
  private fun GradleBuild.assertCoverageClassesOfTheLibrary(coverageClasses: List<Path>) {
    assertThat(coverageClasses).hasSize(2)
    val classes = coverageClasses.single { it.isDirectory() }
    val classFiles = classes.toFile().walk().filter { it.isFile }.map { it.relativeTo(classes.toFile()).invariantSeparatorsPath }.toList()
    assertThat(classFiles).containsExactly("com/example/lib/Lib.class", "com/example/lib/Generated.class")
    val metadata = coverageClasses.single { !it.isDirectory() }
    assertThat(metadata.name).isEqualTo("coverage-metadata.txt")
    assertThat(metadata.readLines()).containsExactlyElementsIn(EXPECTED_COVERAGE_METADATA).inOrder()
  }

  companion object {
    /** The lines of the file that the library publishes with its classes. */
    private val EXPECTED_COVERAGE_METADATA =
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

/** Adds a task-generated source directory to the variants of a library through the variant API. */
class AddSourceDirectoriesCallback : LibraryComponentCallback {
  override fun handleExtension(project: Project, androidComponents: LibraryAndroidComponentsExtension) {
    androidComponents.onVariants { variant ->
      val variantName = variant.name.replaceFirstChar { it.uppercase() }
      val generator = project.tasks.register("generate${variantName}SourcesForTest", GenerateSourcesTask::class.java)
      variant.sources.java?.addGeneratedSourceDirectory(generator, GenerateSourcesTask::outputDirectory)
    }
  }
}

abstract class GenerateSourcesTask : DefaultTask() {
  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun generate() {
    val source = outputDirectory.get().asFile.resolve("com/example/lib/Generated.java")
    source.parentFile.mkdirs()
    source.writeText("package com.example.lib; public class Generated {}")
  }
}

/**
 * Registers a task that resolves what the modules that an application depends on publish for the test suite that the `testSuite` property
 * names, as a consumer that reports on that test suite does.
 */
class ResolveTestSuiteDataCallback : ApplicationComponentCallback {
  override fun handleExtension(project: Project, androidComponents: ApplicationAndroidComponentsExtension) {
    val testSuite = project.providers.gradleProperty("testSuite")
    if (!testSuite.isPresent) return
    androidComponents.onVariants(androidComponents.selector().withName("debug")) { variant ->
      fun testSuiteData(artifactType: AndroidArtifacts.ArtifactType): FileCollection =
        variant.runtimeConfiguration.incoming
          .artifactView { view ->
            view.componentFilter { it is ProjectComponentIdentifier }
            view.attributes { attributes ->
              attributes.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, artifactType.type)
              attributes.attribute(TEST_SUITE_ATTRIBUTE, testSuite.get())
            }
          }
          .files
      project.tasks.register("resolveTestSuiteData", ResolveTestSuiteDataTask::class.java) { task ->
        task.testResults.from(testSuiteData(AndroidArtifacts.ArtifactType.TEST_RESULTS))
        task.coverageData.from(testSuiteData(AndroidArtifacts.ArtifactType.TEST_COVERAGE_DATA))
        task.coverageClasses.from(testSuiteData(AndroidArtifacts.ArtifactType.COVERAGE_CLASSES))
        task.outputFile.set(project.layout.buildDirectory.file(ResolveTestSuiteDataTask.OUTPUT_FILE_NAME))
      }
    }
  }
}

/** Writes the files that it resolves, one per line, as `<kind>=<path>`. */
abstract class ResolveTestSuiteDataTask : DefaultTask() {
  @get:InputFiles @get:PathSensitive(PathSensitivity.ABSOLUTE) abstract val testResults: ConfigurableFileCollection

  @get:InputFiles @get:PathSensitive(PathSensitivity.ABSOLUTE) abstract val coverageData: ConfigurableFileCollection

  @get:InputFiles @get:PathSensitive(PathSensitivity.ABSOLUTE) abstract val coverageClasses: ConfigurableFileCollection

  @get:OutputFile abstract val outputFile: RegularFileProperty

  @TaskAction
  fun resolve() {
    val lines =
      testResults.files.map { "testResults=$it" } +
        coverageData.files.map { "coverageData=$it" } +
        coverageClasses.files.map { "coverageClasses=$it" }
    outputFile.get().asFile.writeText(lines.joinToString("\n"))
  }

  companion object {
    const val OUTPUT_FILE_NAME = "testSuiteData.txt"
  }
}
