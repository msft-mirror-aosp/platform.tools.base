/*
 * Copyright (C) 2017 The Android Open Source Project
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

package com.android.build.gradle.internal.tasks

import com.android.build.gradle.internal.dexing.DexParameters
import com.android.build.gradle.internal.fixtures.FakeFileChange
import com.android.build.gradle.internal.fixtures.FakeGradleWorkExecutor
import com.android.build.gradle.internal.fixtures.FakeNoOpAnalyticsService
import com.android.build.gradle.internal.fixtures.FakeObjectFactory
import com.android.build.gradle.internal.fixtures.FakeProviderFactory
import com.android.build.gradle.internal.profile.AnalyticsService
import com.android.build.gradle.internal.scope.Java8LangSupport
import com.android.build.gradle.internal.services.R8D8ThreadPoolBuildService
import com.android.build.gradle.options.SyncOptions
import com.android.testutils.TestClassesGenerator
import com.android.testutils.TestInputsGenerator.dirWithEmptyClasses
import com.android.testutils.TestInputsGenerator.jarWithEmptyClasses
import com.android.testutils.TestUtils
import com.android.testutils.apk.Dex
import com.android.testutils.truth.DexSubject.assertThat
import com.android.testutils.truth.PathSubject.assertThat
import com.android.utils.FileUtils
import com.google.common.collect.ImmutableList
import com.google.common.collect.Iterables
import com.google.common.hash.Hashing
import com.google.common.io.ByteStreams
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.ObjectOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.regex.Pattern
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.gradle.api.Project
import org.gradle.api.file.FileType
import org.gradle.api.provider.Property
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.work.ChangeType
import org.gradle.work.FileChange
import org.gradle.workers.WorkerExecutor
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runners.Parameterized

/** Testing the [DexArchiveBuilderTaskDelegate]. */
class DexArchiveBuilderDelegateTest {

  private lateinit var out: Path

  @JvmField @Rule var tmpDir = TemporaryFolder()

  private lateinit var project: Project
  private lateinit var workerExecutor: WorkerExecutor

  @Before
  fun setUp() {
    out = tmpDir.root.toPath().resolve("out")

    project = ProjectBuilder.builder().withProjectDir(tmpDir.newFolder()).build()
    workerExecutor = FakeGradleWorkExecutor(project.objects, tmpDir.newFolder())

    Files.createDirectories(out)
  }

  @Test
  fun testInitialBuild() {
    val dirInput = tmpDir.root.toPath().resolve("dir_input")
    dirWithEmptyClasses(dirInput, ImmutableList.of("$PACKAGE/A"))

    val jarInput = tmpDir.root.toPath().resolve("input.jar")
    jarWithEmptyClasses(jarInput, ImmutableList.of("$PACKAGE/B"))

    getDelegate(projectClasses = setOf(dirInput.toFile(), jarInput.toFile()), projectOutput = out.toFile()).doProcess()

    assertThat(FileUtils.find(out.toFile(), Pattern.compile(".*\\.dex"))).hasSize(1)
    val jarDexArchives = FileUtils.find(out.toFile(), Pattern.compile(".*\\.jar"))
    assertThat(jarDexArchives).hasSize(1)
  }

  @Test
  fun testEntryRemovedFromTheArchive() {
    val inputDir = tmpDir.root.toPath().resolve("dir_input")
    val inputJar = tmpDir.root.toPath().resolve("input.jar")

    dirWithEmptyClasses(inputDir, ImmutableList.of("$PACKAGE/A", "$PACKAGE/B"))
    jarWithEmptyClasses(inputJar, ImmutableList.of("$PACKAGE/C"))

    val inputFileHashes = tmpDir.newFile()
    getDelegate(
        projectClasses = setOf(inputDir.toFile(), inputJar.toFile()),
        projectOutput = out.toFile(),
        inputJarHashesFile = inputFileHashes,
      )
      .doProcess()

    assertThat(FileUtils.find(out.toFile(), "B.dex").orNull()).isFile()

    val toDelete = inputDir.resolve("$PACKAGE/B.class").toFile()
    assertThat(toDelete.delete()).isTrue()

    val change = FakeFileChange(toDelete, ChangeType.REMOVED, FileType.FILE, "$PACKAGE/B.class")
    getDelegate(
        projectClasses = setOf(inputDir.toFile(), inputJar.toFile()),
        isIncremental = true,
        projectChanges = setOf(change),
        projectOutput = out.toFile(),
        inputJarHashesFile = inputFileHashes,
      )
      .doProcess()

    assertThat(FileUtils.find(out.toFile(), "B.dex").orNull()).isNull()
    assertThat(FileUtils.find(out.toFile(), "A.dex").orNull()).isFile()
  }

  @Test
  fun testNonIncremental() {
    val inputDir = tmpDir.root.toPath().resolve("dir_input")
    dirWithEmptyClasses(inputDir, ImmutableList.of("$PACKAGE/A"))

    val inputJar = tmpDir.root.toPath().resolve("input.jar")
    jarWithEmptyClasses(inputJar, ImmutableList.of("$PACKAGE/B"))

    getDelegate(projectClasses = setOf(inputDir.toFile(), inputJar.toFile()), projectOutput = out.toFile()).doProcess()

    val inputDir2 = tmpDir.root.toPath().resolve("dir_2_input")
    dirWithEmptyClasses(inputDir2, ImmutableList.of("$PACKAGE/C"))

    getDelegate(projectClasses = setOf(inputDir2.toFile(), inputJar.toFile()), projectOutput = out.toFile()).doProcess()

    assertThat(FileUtils.find(out.toFile(), "A.dex").orNull()).isNull()
  }

  @Test
  fun testIncrementalUnchangedDirInput() {
    val input = tmpDir.newFolder("classes").toPath()
    dirWithEmptyClasses(input, ImmutableList.of("test/A", "test/B"))

    val inputJarHashesFile = tmpDir.newFile().also { writeEmptyInputJarHashes(it) }
    getDelegate(
        isIncremental = true,
        projectClasses = setOf(input.toFile()),
        projectOutput = out.toFile(),
        inputJarHashesFile = inputJarHashesFile,
      )
      .doProcess()

    assertThat(FileUtils.getAllFiles(out.toFile())).isEmpty()
  }

  /** Regression test for b/65241720. */
  @Test
  fun testDirectoryRemovedInIncrementalBuild() {
    val input = tmpDir.root.toPath().resolve("classes")
    val nestedDir = input.resolve("nested_dir")
    Files.createDirectories(nestedDir)
    val nestedDirOutput = out.resolve("nested_dir")
    Files.createDirectories(nestedDirOutput)

    val inputJarHashesFile = tmpDir.newFile().also { writeEmptyInputJarHashes(it) }
    getDelegate(
        isIncremental = true,
        projectClasses = setOf(input.toFile()),
        projectOutput = out.toFile(),
        projectChanges = setOf(FakeFileChange(nestedDir.toFile(), ChangeType.REMOVED, FileType.DIRECTORY, "nested_dir")),
        inputJarHashesFile = inputJarHashesFile,
      )
      .doProcess()

    assertThat(nestedDirOutput).doesNotExist()
  }

  @Test
  fun testMultiReleaseJar() {
    val input = tmpDir.root.toPath().resolve("classes.jar")
    ZipOutputStream(Files.newOutputStream(input)).use { stream ->
      stream.putNextEntry(ZipEntry("test/A.class"))
      stream.write(TestClassesGenerator.emptyClass("test", "A"))
      stream.closeEntry()
      stream.putNextEntry(ZipEntry("module-info.class"))
      stream.write(byteArrayOf(0x1))
      stream.closeEntry()
      stream.putNextEntry(ZipEntry("META-INF/9/test/B.class"))
      stream.write(TestClassesGenerator.emptyClass("test", "B"))
      stream.closeEntry()
      stream.putNextEntry(ZipEntry("/META-INF/9/test/C.class"))
      stream.write(TestClassesGenerator.emptyClass("test", "C"))
      stream.closeEntry()
    }

    getDelegate(projectClasses = setOf(input.toFile()), projectOutput = out.toFile()).doProcess()

    // verify output contains only test/A
    val jarWithDex = Iterables.getOnlyElement(FileUtils.getAllFiles(out.toFile()))
    ZipFile(jarWithDex).use { zipFile ->
      assertThat(zipFile.size()).isEqualTo(1)
      val inputStream = zipFile.getInputStream(zipFile.entries().nextElement())

      val dex = Dex(ByteStreams.toByteArray(inputStream), "unknown")
      assertThat(dex).containsExactlyClassesIn(ImmutableList.of("Ltest/A;"))
    }
  }

  @Test
  fun testMultiReleaseDir() {
    val input =
      tmpDir.root.resolve("classes").also {
        it.resolve("test").mkdirs()
        it.resolve("test/A.class").writeBytes(TestClassesGenerator.emptyClass("test", "A"))
        it.resolve("META-INF/9/test/").mkdirs()
        it.resolve("META-INF/9/test/C.class").writeBytes(TestClassesGenerator.emptyClass("test", "C"))
        it.resolve("module-info.class").writeBytes("should be ignored".toByteArray())
      }

    val inputJarHashes = tmpDir.newFile()
    getDelegate(projectClasses = setOf(input), projectOutput = out.toFile(), inputJarHashesFile = inputJarHashes).doProcess()

    assertThat(FileUtils.find(out.toFile(), "A.dex").orNull()).isFile()
    assertThat(FileUtils.find(out.toFile(), "C.dex").orNull()).isNull()

    // Remove module-info.class, the build should succeed (regression test for bug 164036336)
    val moduleInfoClass = input.resolve("module-info.class")
    FileUtils.delete(moduleInfoClass)
    @Suppress("UnstableApiUsage")
    getDelegate(
        isIncremental = true,
        projectClasses = setOf(input),
        projectOutput = out.toFile(),
        projectChanges = setOf(FakeFileChange(moduleInfoClass, ChangeType.REMOVED, FileType.FILE, "module-info.class")),
        inputJarHashesFile = inputJarHashes,
      )
      .doProcess()
  }

  @Test
  fun testJarNameDoesNotImpactOutput() {
    val inputJar1 = tmpDir.root.toPath().resolve("input_1.jar")
    jarWithEmptyClasses(inputJar1, ImmutableList.of("$PACKAGE/A", "$PACKAGE/B", "$PACKAGE/C"))

    getDelegate(projectClasses = setOf(inputJar1.toFile()), projectOutput = out.toFile()).doProcess()

    val outputNames = out.toFile().list()

    val inputJar2 = inputJar1.resolveSibling("input_2.jar")
    Files.copy(inputJar1, inputJar2)

    getDelegate(projectClasses = setOf(inputJar2.toFile()), projectOutput = out.toFile()).doProcess()

    assertThat(out.toFile().list()).isEqualTo(outputNames)
  }

  /** Check that each input JAR is mapped 1:1 to a single content-hashed output JAR. */
  @Test
  fun testJarMappedOneToOne() {
    val jarInput = tmpDir.root.toPath().resolve("multi_pkg.jar")
    val jarClasses = (0 until 8).map { "com/example/pkg$it/C$it" }
    jarWithEmptyClasses(jarInput, jarClasses)

    getDelegate(projectClasses = setOf(jarInput.toFile()), projectOutput = out.toFile(), numberOfBuckets = 4).doProcess()

    val outputJars = FileUtils.find(out.toFile(), Pattern.compile(".*\\.jar"))
    val expectedHash = Hashing.sha256().hashBytes(Files.readAllBytes(jarInput)).toString()
    assertThat(outputJars.map { it.name }).containsExactly("$expectedHash.jar")
    assertThat(readAllDexClassesInJars(out.toFile())).containsExactlyElementsIn(jarClasses.map { "L$it;" })
  }

  @Test
  fun testJarOutputsIndependentOfNumberOfBuckets() {
    val jarInput = tmpDir.root.toPath().resolve("multi_pkg.jar")
    val jarClasses = (0 until 8).map { "com/example/pkg$it/A" }
    jarWithEmptyClasses(jarInput, jarClasses)

    val dirInput = tmpDir.root.toPath().resolve("dir_input")
    dirWithEmptyClasses(dirInput, ImmutableList.of("$PACKAGE/DirA", "$PACKAGE/DirB"))

    val outWith1Bucket = tmpDir.newFolder("out_1")
    val outWith5Buckets = tmpDir.newFolder("out_5")

    getDelegate(
        projectClasses = setOf(jarInput.toFile(), dirInput.toFile()),
        projectOutput = outWith1Bucket,
        numberOfBuckets = 1,
        inputJarHashesFile = tmpDir.newFile("hashes_1"),
      )
      .doProcess()

    getDelegate(
        projectClasses = setOf(jarInput.toFile(), dirInput.toFile()),
        projectOutput = outWith5Buckets,
        numberOfBuckets = 5,
        inputJarHashesFile = tmpDir.newFile("hashes_5"),
      )
      .doProcess()

    val snapshot1 = snapshotDir(outWith1Bucket)
    val snapshot5 = snapshotDir(outWith5Buckets)

    assertThat(snapshot1.keys.count { it.endsWith(".jar") }).isEqualTo(1)
    assertThat(snapshot5).isEqualTo(snapshot1)
  }

  @Test
  fun testAllClassesFromMultiPackageJarAreDexedWhenDirectoryBucketsIsOne() {
    val jarInput = tmpDir.root.toPath().resolve("many_pkgs.jar")
    val jarClasses = (0 until 20).map { "com/example/pkg$it/C$it" }
    jarWithEmptyClasses(jarInput, jarClasses)

    getDelegate(projectClasses = setOf(jarInput.toFile()), projectOutput = out.toFile(), numberOfBuckets = 1).doProcess()

    val expectedDescriptors = jarClasses.map { "L$it;" }
    assertThat(readAllDexClassesInJars(out.toFile())).containsExactlyElementsIn(expectedDescriptors)
  }

  @Test
  fun testIncrementalModifiedJarReplacesPreviousOutputAndGlobalSynthetics() {
    val jarInput = tmpDir.root.toPath().resolve("modifiable.jar")
    val initialClasses = (0 until 10).map { "com/example/pkg$it/Old$it" }
    jarWithEmptyClasses(jarInput, initialClasses)

    val globalSyntheticsDir = tmpDir.newFolder("global_synthetics")
    val inputJarHashes = tmpDir.newFile()
    getDelegate(
        projectClasses = setOf(jarInput.toFile()),
        projectOutput = out.toFile(),
        projectGlobalSyntheticsOutput = globalSyntheticsDir,
        numberOfBuckets = 1,
        inputJarHashesFile = inputJarHashes,
      )
      .doProcess()

    val initialHash = Hashing.sha256().hashBytes(Files.readAllBytes(jarInput)).toString()
    val initialOutputJars = FileUtils.find(out.toFile(), Pattern.compile(".*\\.jar")).map { it.name }
    assertThat(initialOutputJars).containsExactly("$initialHash.jar")

    // Simulate a global synthetics file produced for the previous JAR hash to verify cleanup.
    val staleGlobalSyntheticsFile = globalSyntheticsDir.resolve("$initialHash/global.globals")
    FileUtils.mkdirs(staleGlobalSyntheticsFile.parentFile)
    staleGlobalSyntheticsFile.writeBytes(byteArrayOf(1, 2, 3))

    val updatedClasses = (0 until 10).map { "com/example/pkg$it/New$it" }
    jarWithEmptyClasses(jarInput, updatedClasses)
    val updatedHash = Hashing.sha256().hashBytes(Files.readAllBytes(jarInput)).toString()

    getDelegate(
        isIncremental = true,
        projectClasses = setOf(jarInput.toFile()),
        projectChanges = setOf(FakeFileChange(jarInput.toFile(), ChangeType.MODIFIED, FileType.FILE, "")),
        projectOutput = out.toFile(),
        projectGlobalSyntheticsOutput = globalSyntheticsDir,
        numberOfBuckets = 1,
        inputJarHashesFile = inputJarHashes,
      )
      .doProcess()

    val updatedOutputJars = FileUtils.find(out.toFile(), Pattern.compile(".*\\.jar")).map { it.name }
    assertThat(updatedOutputJars).containsExactly("$updatedHash.jar")
    assertThat(staleGlobalSyntheticsFile).doesNotExist()
    assertThat(staleGlobalSyntheticsFile.parentFile).doesNotExist()
    assertThat(readAllDexClassesInJars(out.toFile())).containsExactlyElementsIn(updatedClasses.map { "L$it;" })
  }

  @Test
  fun testJarUsesThreadPoolDeterministicallyAndLazily() {
    val jarInput = tmpDir.root.toPath().resolve("multi_pkg.jar")
    val jarClasses = (0 until 30).map { "com/example/pkg$it/C$it" }
    jarWithEmptyClasses(jarInput, jarClasses)

    val dirInput = tmpDir.root.toPath().resolve("dir_input")
    dirWithEmptyClasses(dirInput, ImmutableList.of("$PACKAGE/DirA"))

    val outDirect = tmpDir.newFolder("out_direct")
    val outPooled = tmpDir.newFolder("out_pooled")
    val hashesPooled = tmpDir.newFile("hashes_pooled")
    val desugarGraphPooled = tmpDir.newFolder("desugar_graph_pooled")

    val fakeService =
      object : R8D8ThreadPoolBuildService() {
        override fun getParameters(): Parameters =
          object : Parameters() {
            override val threadPoolSize: Property<Int> = FakeObjectFactory.factory.property(Int::class.java).value(4)
          }
      }
    var serviceAccessed = false
    val serviceProperty =
      project.objects
        .property(R8D8ThreadPoolBuildService::class.java)
        .value(
          project.providers.provider {
            serviceAccessed = true
            fakeService
          }
        )

    fakeService.use {
      // Directory-only input does not touch the thread pool service.
      getDelegate(
          projectClasses = setOf(dirInput.toFile()),
          projectOutput = tmpDir.newFolder("out_dir_only"),
          java8Desugaring = Java8LangSupport.D8,
          inputJarHashesFile = tmpDir.newFile("hashes_dir_only"),
          r8D8ThreadPoolBuildService = serviceProperty,
        )
        .doProcess()
      assertThat(serviceAccessed).isFalse()

      // Direct single-threaded JAR dexing (service = null).
      getDelegate(
          projectClasses = setOf(jarInput.toFile()),
          projectOutput = outDirect,
          java8Desugaring = Java8LangSupport.D8,
          inputJarHashesFile = tmpDir.newFile("hashes_direct"),
          r8D8ThreadPoolBuildService = null,
        )
        .doProcess()

      // Pooled JAR dexing uses the shared thread pool and produces byte-for-byte identical output.
      getDelegate(
          projectClasses = setOf(jarInput.toFile()),
          projectOutput = outPooled,
          java8Desugaring = Java8LangSupport.D8,
          desugarGraphDir = desugarGraphPooled,
          inputJarHashesFile = hashesPooled,
          r8D8ThreadPoolBuildService = serviceProperty,
        )
        .doProcess()
      assertThat(serviceAccessed).isTrue()

      // Incremental run with unchanged JAR does not lazily materialize the thread pool service.
      serviceAccessed = false
      getDelegate(
          isIncremental = true,
          projectClasses = setOf(jarInput.toFile()),
          projectOutput = outPooled,
          java8Desugaring = Java8LangSupport.D8,
          desugarGraphDir = desugarGraphPooled,
          inputJarHashesFile = hashesPooled,
          r8D8ThreadPoolBuildService = serviceProperty,
        )
        .doProcess()
      assertThat(serviceAccessed).isFalse()
    }

    assertThat(snapshotDir(outPooled)).isEqualTo(snapshotDir(outDirect))
  }

  @Test
  fun testMultipleConcurrentJarsWithSharedThreadPoolAreDeterministic() {
    val jarInputs =
      (0 until 3).map { jarIdx ->
        val jarPath = tmpDir.root.toPath().resolve("concurrent_$jarIdx.jar")
        val classes = (0 until 20).map { clsIdx -> "com/example/j$jarIdx/p${clsIdx % 5}/C$clsIdx" }
        jarWithEmptyClasses(jarPath, classes)
        jarPath.toFile()
      }

    val outDirect = tmpDir.newFolder("out_multi_direct")
    val outPooled = tmpDir.newFolder("out_multi_pooled")

    getDelegate(
        projectClasses = jarInputs.toSet(),
        projectOutput = outDirect,
        java8Desugaring = Java8LangSupport.D8,
        inputJarHashesFile = tmpDir.newFile("hashes_multi_direct"),
        r8D8ThreadPoolBuildService = null,
      )
      .doProcess()

    val fakeService =
      object : R8D8ThreadPoolBuildService() {
        override fun getParameters(): Parameters =
          object : Parameters() {
            override val threadPoolSize: Property<Int> = FakeObjectFactory.factory.property(Int::class.java).value(4)
          }
      }
    val serviceProperty = project.objects.property(R8D8ThreadPoolBuildService::class.java).value(fakeService)

    fakeService.use {
      getDelegate(
          projectClasses = jarInputs.toSet(),
          projectOutput = outPooled,
          java8Desugaring = Java8LangSupport.D8,
          inputJarHashesFile = tmpDir.newFile("hashes_multi_pooled"),
          r8D8ThreadPoolBuildService = serviceProperty,
        )
        .doProcess()
    }

    val directSnapshot = snapshotDir(outDirect)
    val pooledSnapshot = snapshotDir(outPooled)
    assertThat(pooledSnapshot.keys.count { it.endsWith(".jar") }).isEqualTo(jarInputs.size)
    assertThat(pooledSnapshot).isEqualTo(directSnapshot)
  }

  @Test
  fun test_removingInputHashesRunsNonIncrementally() {
    val input = tmpDir.root.toPath().resolve("input")
    dirWithEmptyClasses(input, listOf("test/A", "test/B"))

    val inputJarHashes = tmpDir.newFile()
    getDelegate(projectClasses = setOf(input.toFile()), projectOutput = out.toFile(), inputJarHashesFile = inputJarHashes).doProcess()

    val initialTimestamp = FileUtils.find(out.toFile(), "A.dex").get().lastModified()
    inputJarHashes.delete()
    TestUtils.waitForFileSystemTick()

    getDelegate(
        projectClasses = setOf(input.toFile()),
        projectOutput = out.toFile(),
        isIncremental = true,
        inputJarHashesFile = inputJarHashes,
      )
      .doProcess()

    assertThat(FileUtils.find(out.toFile(), "A.dex").get().lastModified()).isGreaterThan(initialTimestamp)
  }

  /** Regression test for b/308401803. */
  @Test
  fun testBuildDoesNotFailWhenJarIsMovedAcrossScopes() {
    val inputJar = tmpDir.root.resolve("input.jar")
    jarWithEmptyClasses(inputJar.toPath(), listOf("$PACKAGE/A", "$PACKAGE/B", "$PACKAGE/C"))

    val projectOutput = out.toFile().resolve("projectOutput")
    val externalLibsOutput = out.toFile().resolve("externalLibsOutput")

    val inputJarHashesFile = tmpDir.newFile()

    getDelegate(
        projectClasses = setOf(inputJar),
        externalLibClasses = emptySet(),
        projectOutput = projectOutput,
        externalLibsOutput = externalLibsOutput,
        inputJarHashesFile = inputJarHashesFile,
      )
      .doProcess()

    val projectOutputJar = projectOutput.listFiles()!!.single()
    val outputJarContentsInFirstBuild = projectOutputJar.readBytes()

    getDelegate(
        projectClasses = emptySet(),
        externalLibClasses = setOf(inputJar),
        projectOutput = projectOutput,
        externalLibsOutput = externalLibsOutput,
        inputJarHashesFile = inputJarHashesFile,
        isIncremental = true,
        projectChanges = setOf(FakeFileChange(inputJar, ChangeType.REMOVED, FileType.FILE, "")),
        externalLibChanges = setOf(FakeFileChange(inputJar, ChangeType.ADDED, FileType.FILE, "")),
      )
      .doProcess()

    val externalLibsOutputJar = externalLibsOutput.listFiles()!!.single()
    val outputJarContentsInSecondBuild = externalLibsOutputJar.readBytes()

    assertThat(outputJarContentsInSecondBuild).isEqualTo(outputJarContentsInFirstBuild)
  }

  private fun snapshotDir(dir: File): Map<String, String> =
    dir
      .walkTopDown()
      .filter { it.isFile }
      .associate { file ->
        file.relativeTo(dir).invariantSeparatorsPath to Hashing.sha256().hashBytes(file.readBytes()).toString()
      }

  private fun readAllDexClassesInJars(dir: File): List<String> =
    FileUtils.find(dir, Pattern.compile(".*\\.jar")).flatMap { jarFile ->
      ZipFile(jarFile).use { zip ->
        zip
          .entries()
          .asSequence()
          .flatMap { entry ->
            val bytes = ByteStreams.toByteArray(zip.getInputStream(entry))
            Dex(bytes, entry.name).classes.keys.asSequence()
          }
          .toList()
      }
    }

  private fun getDelegate(
    isIncremental: Boolean = false,
    isDebuggable: Boolean = true,
    minSdkVersion: Int = 1,
    projectClasses: Set<File> = emptySet(),
    projectChanges: Set<FileChange> = emptySet(),
    externalLibClasses: Set<File> = emptySet(),
    externalLibChanges: Set<FileChange> = emptySet(),
    projectOutput: File = tmpDir.newFolder(),
    projectGlobalSyntheticsOutput: File? = null,
    externalLibsOutput: File = tmpDir.newFolder(),
    java8Desugaring: Java8LangSupport = Java8LangSupport.UNUSED,
    desugaringClasspath: Set<File> = emptySet(),
    desugarGraphDir: File? = tmpDir.newFolder().takeIf { java8Desugaring == Java8LangSupport.D8 },
    libConfiguration: String? = null,
    numberOfBuckets: Int = 1,
    inputJarHashesFile: File = tmpDir.newFile(),
    r8D8ThreadPoolBuildService: Property<R8D8ThreadPoolBuildService>? = null,
  ): DexArchiveBuilderTaskDelegate {
    return DexArchiveBuilderTaskDelegate(
      isIncremental = isIncremental,
      projectClasses = projectClasses,
      projectChangedClasses = projectChanges,
      subProjectClasses = emptySet(),
      subProjectChangedClasses = emptySet(),
      externalLibClasses = externalLibClasses,
      externalLibChangedClasses = externalLibChanges,
      mixedScopeClasses = emptySet(),
      mixedScopeChangedClasses = emptySet(),
      projectOutputs = DexArchiveBuilderTaskDelegate.DexingOutputs(projectOutput, projectGlobalSyntheticsOutput),
      subProjectOutputs = DexArchiveBuilderTaskDelegate.DexingOutputs(tmpDir.newFolder(), null),
      externalLibsOutputs = DexArchiveBuilderTaskDelegate.DexingOutputs(externalLibsOutput, null),
      mixedScopeOutputs = DexArchiveBuilderTaskDelegate.DexingOutputs(tmpDir.newFolder(), null),
      inputJarHashesFile = inputJarHashesFile,
      desugarClasspathChangedClasses = emptySet(),
      desugarGraphDir = desugarGraphDir,
      numberOfBuckets = numberOfBuckets,
      workerExecutor = workerExecutor,
      dexParams =
        DexParameters(
          minSdkVersion = minSdkVersion,
          debuggable = isDebuggable,
          withDesugaring = (java8Desugaring == Java8LangSupport.D8),
          desugarBootclasspath = emptyList(),
          desugarClasspath = desugaringClasspath.toList(),
          coreLibDesugarConfig = libConfiguration,
          enableApiModeling = true,
          errorFormatMode = SyncOptions.ErrorFormatMode.HUMAN_READABLE,
        ),
      projectPath = FakeProviderFactory.factory.provider { "" },
      taskPath = "",
      analyticsService = FakeObjectFactory.factory.property(AnalyticsService::class.java).value(FakeNoOpAnalyticsService()),
      r8Classpath = setOf(testR8Jar),
      r8ClassloaderBuildService = testR8ClassloaderBuildServiceProperty(),
      r8D8ThreadPoolBuildService = r8D8ThreadPoolBuildService,
    )
  }

  companion object {
    @JvmStatic @Parameterized.Parameters(name = "incrementalDexingTaskV2_{0}") fun parameters() = listOf(arrayOf(false), arrayOf(true))
  }
}

internal fun writeEmptyInputJarHashes(file: File) {
  ObjectOutputStream(file.outputStream().buffered()).use { it.writeObject(mutableMapOf<File, String>()) }
}

private const val PACKAGE = "com/example/tools"
