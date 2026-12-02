/*
 * Copyright (C) 2018 The Android Open Source Project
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

package com.android.build.gradle.internal.dependency

import com.android.build.gradle.internal.dexing.createR8Tools
import com.android.build.gradle.internal.errors.MessageReceiverImpl
import com.android.build.gradle.internal.fixtures.FakeConfigurableFileCollection
import com.android.build.gradle.internal.fixtures.FakeFileChange
import com.android.build.gradle.internal.fixtures.FakeGradleDirectory
import com.android.build.gradle.internal.fixtures.FakeGradleProperty
import com.android.build.gradle.internal.fixtures.FakeGradleProvider
import com.android.build.gradle.internal.fixtures.FakeGradleRegularFile
import com.android.build.gradle.internal.fixtures.FakeInputChanges
import com.android.build.gradle.internal.fixtures.FakeTransformOutputs
import com.android.build.gradle.internal.services.R8D8ThreadPoolBuildService
import com.android.build.gradle.internal.tasks.testR8ClassloaderBuildServiceProperty
import com.android.build.gradle.internal.tasks.testR8Jar
import com.android.build.gradle.internal.tasks.withTestR8ClassLoader
import com.android.build.gradle.internal.transforms.testdata.Animal
import com.android.build.gradle.internal.transforms.testdata.CarbonForm
import com.android.build.gradle.internal.transforms.testdata.Cat
import com.android.build.gradle.internal.transforms.testdata.ClassUsingInterfaceWithDefaultMethod
import com.android.build.gradle.internal.transforms.testdata.InterfaceWithDefaultMethod
import com.android.build.gradle.internal.transforms.testdata.StandAloneClass
import com.android.build.gradle.internal.transforms.testdata.Toy
import com.android.build.gradle.options.SyncOptions
import com.android.builder.dexing.ClassFileInputs
import com.android.testutils.TestClassesGenerator
import com.android.testutils.TestInputsGenerator
import com.android.testutils.TestUtils
import com.android.testutils.apk.Dex
import com.android.testutils.truth.DexSubject.assertThat
import com.android.testutils.truth.DexSubject.assertThatDex
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.pow
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import org.gradle.api.Action
import org.gradle.api.artifacts.dsl.DependencyHandler
import org.gradle.api.artifacts.transform.TransformSpec
import org.gradle.api.attributes.AttributeContainer
import org.gradle.api.file.FileSystemLocation
import org.gradle.api.file.FileType
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.work.ChangeType
import org.gradle.work.InputChanges
import org.junit.AfterClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.kotlin.any
import org.objectweb.asm.Type
import org.slf4j.LoggerFactory

/** Tests for dexing artifact transform. */
class DexingTransformTest {

  @Rule @JvmField val tmp = TemporaryFolder()

  @Test
  fun testDexingJar() {
    val input = tmp.newFile("classes.jar")
    val dexingTransform =
      TestDexingTransform(FakeGradleProvider(FakeGradleRegularFile(input)), parameters = TestDexingTransform.TestParameters())
    val outputs = FakeTransformOutputs(tmp)
    TestInputsGenerator.jarWithEmptyClasses(input.toPath(), listOf("test/A"))
    dexingTransform.transform(outputs)
    assertThatDex(outputs.outputDirectory.resolve("${computeDexDirName(outputs.outputDirectory)}/classes.dex"))
      .containsExactlyClassesIn(listOf("Ltest/A;"))
  }

  @Test
  fun testDexingWithNoOpGlobalSyntheticsConsumer() {
    val input = tmp.newFile("classes.jar")
    val dexingTransform =
      TestDexingTransform(
        FakeGradleProvider(FakeGradleRegularFile(input)),
        parameters = TestDexingTransform.TestParameters(enableGlobalSynthetics = true, useNoOpGlobalSyntheticsConsumer = true),
      )
    val outputs = FakeTransformOutputs(tmp)
    TestInputsGenerator.jarWithEmptyClasses(input.toPath(), listOf("test/A"))
    dexingTransform.transform(outputs)

    // The output should be directly in the root directory (classes.dex), NOT under "dex/classes.dex"
    assertThatDex(outputs.outputDirectory.resolve("classes.dex")).containsExactlyClassesIn(listOf("Ltest/A;"))
  }

  @Test
  fun testDexingDir() {
    val input = tmp.newFolder("classes")
    val dexingTransform =
      TestDexingTransform(FakeGradleProvider(FakeGradleDirectory(input)), parameters = TestDexingTransform.TestParameters())
    val outputs = FakeTransformOutputs(tmp)

    TestInputsGenerator.dirWithEmptyClasses(input.toPath(), listOf("test/A"))
    dexingTransform.transform(outputs)

    val dexFiles = outputs.outputDirectory.walk().filter { it.path.endsWith(".dex") }.toList()
    assertThat(dexFiles).containsExactly(outputs.outputDirectory.resolve("${computeDexDirName(outputs.outputDirectory)}/test/A.dex"))
    val dexClasses = dexFiles.flatMap { Dex(it).classes.keys }
    assertThat(dexClasses).containsExactly("Ltest/A;")
  }

  @Test
  fun testDexingBigJar() {
    val methodsPerClass = 200
    // more than 64K methods
    val totalMethods = (2.0.pow(16) + methodsPerClass).toInt()

    val input = tmp.newFile("classes.jar")
    ZipOutputStream(input.outputStream()).use {
      for (i in 0 until (totalMethods / methodsPerClass)) {
        val methodNames = (0 until methodsPerClass).map { index -> "foo$index:()V" }
        val classContent = TestClassesGenerator.classWithEmptyMethods("test/A$i", *methodNames.toTypedArray())

        it.putNextEntry(ZipEntry("test/A$i.class"))
        it.write(classContent)
        it.closeEntry()
      }
    }
    val transform = TestDexingTransform(FakeGradleProvider(FakeGradleRegularFile(input)), parameters = TestDexingTransform.TestParameters())
    val outputs = FakeTransformOutputs(tmp)
    transform.transform(outputs)

    assertThat(
        Dex(outputs.outputDirectory.resolve("${computeDexDirName(outputs.outputDirectory)}/classes.dex")).classes.size +
          Dex(outputs.outputDirectory.resolve("${computeDexDirName(outputs.outputDirectory)}/classes2.dex")).classes.size
      )
      .isEqualTo(totalMethods / methodsPerClass)
  }

  @Test
  fun testDexingWithDesugaring() {
    val input = tmp.newFolder("classes")
    val classes = listOf(Animal::class.java, CarbonForm::class.java, Toy::class.java, Cat::class.java)
    TestInputsGenerator.pathWithClasses(input.toPath(), classes)
    val dexingTransform =
      TestDexingTransform(
        FakeGradleProvider(FakeGradleDirectory(input)),
        parameters = TestDexingTransform.TestParameters(desugaring = true),
      )
    val outputs = FakeTransformOutputs(tmp)
    dexingTransform.transform(outputs)

    val dexFiles = outputs.outputDirectory.walk().filter { it.path.endsWith(".dex") }.toList()
    assertThat(dexFiles).hasSize(classes.size)
    val dexClasses = dexFiles.flatMap { Dex(it).classes.keys }
    assertThat(dexClasses).hasSize(classes.size + 1)
    assertThat(dexClasses).containsAtLeastElementsIn(classes.map { Type.getDescriptor(it) })
    val synthesizedLambdas = dexClasses.filter { it.contains("\$\$ExternalSyntheticLambda") }
    assertThat(synthesizedLambdas).hasSize(1)
  }

  @Test
  fun testDexingWithDesugaringBootclasspath() {
    val bootclasspath = tmp.newFile("bootclasspath.jar")
    TestInputsGenerator.pathWithClasses(bootclasspath.toPath(), listOf(Animal::class.java, CarbonForm::class.java, Toy::class.java))

    val input = tmp.newFile("classes.jar")
    val classes = listOf(Cat::class.java)
    TestInputsGenerator.pathWithClasses(input.toPath(), classes)
    val dexingTransform =
      TestDexingTransform(
        FakeGradleProvider(FakeGradleRegularFile(input)),
        classpath = listOf(),
        parameters = TestDexingTransform.TestParameters(desugaring = true),
      )
    val outputs = FakeTransformOutputs(tmp)
    dexingTransform.transform(outputs)

    val dex = Dex(outputs.outputDirectory.resolve("${computeDexDirName(outputs.outputDirectory)}/classes.dex"))
    assertThat(dex).containsClassesIn(classes.map { Type.getDescriptor(it) })
    assertThat(dex.classes).hasSize(classes.size + 1)

    val synthesizedLambdas = dex.classes.keys.filter { it.contains("\$\$ExternalSyntheticLambda") }
    assertThat(synthesizedLambdas).hasSize(1)
  }

  @Test
  fun testIncrementalDexingWithDesugaring() {
    val input = tmp.newFolder("classes")
    val outputs = FakeTransformOutputs(tmp)

    val classes =
      listOf(InterfaceWithDefaultMethod::class.java, ClassUsingInterfaceWithDefaultMethod::class.java, StandAloneClass::class.java)
    TestInputsGenerator.pathWithClasses(input.toPath(), classes)
    var dexingTransform =
      TestDexingTransform(
        FakeGradleProvider(FakeGradleDirectory(input)),
        parameters = TestDexingTransform.TestParameters(desugaring = true),
        inputChanges = FakeInputChanges(incremental = false, inputChanges = emptyList()),
      )
    dexingTransform.transform(outputs)

    var dexFiles = outputs.outputDirectory.walk().filter { it.path.endsWith(".dex") }.toList()
    assertThat(dexFiles).hasSize(classes.size)
    var dexClasses = dexFiles.flatMap { Dex(it).classes.keys }
    assertThat(dexClasses).hasSize(classes.size + 1)
    val synthesizedDefaultMethodClass =
      Type.getDescriptor(InterfaceWithDefaultMethod::class.java).replace("InterfaceWithDefaultMethod", "InterfaceWithDefaultMethod\$-CC")
    assertThat(dexClasses).containsExactlyElementsIn(classes.map { Type.getDescriptor(it) } + synthesizedDefaultMethodClass)

    val interfaceWithDefaultMethodClass = TestInputsGenerator.getPath(InterfaceWithDefaultMethod::class.java)
    val classUsingInterfaceWithDefaultMethodClass = TestInputsGenerator.getPath(ClassUsingInterfaceWithDefaultMethod::class.java)
    val standAloneClass = TestInputsGenerator.getPath(StandAloneClass::class.java)

    val interfaceWithDefaultMethodDex =
      "${computeDexDirName(outputs.outputDirectory)}/${interfaceWithDefaultMethodClass.replace(".class", ".dex")}"
    val classUsingInterfaceWithDefaultMethodDex =
      "${computeDexDirName(outputs.outputDirectory)}/${classUsingInterfaceWithDefaultMethodClass.replace(".class", ".dex")}"
    val standAloneClassDex = "${computeDexDirName(outputs.outputDirectory)}/${standAloneClass.replace(".class", ".dex")}"

    val interfaceWithDefaultMethodTimestampBefore =
      Files.getLastModifiedTime(outputs.outputDirectory.resolve(interfaceWithDefaultMethodDex).toPath())
    val classUsingInterfaceWithDefaultMethodTimestampBefore =
      Files.getLastModifiedTime(outputs.outputDirectory.resolve(classUsingInterfaceWithDefaultMethodDex).toPath())
    val standAloneClassTimestampBefore = Files.getLastModifiedTime(outputs.outputDirectory.resolve(standAloneClassDex).toPath())

    dexingTransform =
      TestDexingTransform(
        FakeGradleProvider(FakeGradleDirectory(input)),
        parameters = TestDexingTransform.TestParameters(desugaring = true),
        inputChanges =
          FakeInputChanges(
            incremental = true,
            inputChanges =
              listOf(
                FakeFileChange(
                  file = input.resolve(interfaceWithDefaultMethodClass),
                  changeType = ChangeType.MODIFIED,
                  fileType = FileType.FILE,
                  normalizedPath = interfaceWithDefaultMethodClass,
                )
              ),
          ),
      )
    TestUtils.waitForFileSystemTick()
    dexingTransform.transform(outputs)

    dexFiles = outputs.outputDirectory.walk().filter { it.path.endsWith(".dex") }.toList()
    assertThat(dexFiles).hasSize(classes.size)
    dexClasses = dexFiles.flatMap { Dex(it).classes.keys }
    assertThat(dexClasses).hasSize(classes.size + 1)
    assertThat(dexClasses).containsExactlyElementsIn(classes.map { Type.getDescriptor(it) } + synthesizedDefaultMethodClass)

    val interfaceWithDefaultMethodTimestampAfter =
      Files.getLastModifiedTime(outputs.outputDirectory.resolve(interfaceWithDefaultMethodDex).toPath())
    val classUsingInterfaceWithDefaultMethodTimestampAfter =
      Files.getLastModifiedTime(outputs.outputDirectory.resolve(classUsingInterfaceWithDefaultMethodDex).toPath())
    val standAloneClassTimestampAfter = Files.getLastModifiedTime(outputs.outputDirectory.resolve(standAloneClassDex).toPath())

    assertNotEquals(interfaceWithDefaultMethodTimestampBefore, interfaceWithDefaultMethodTimestampAfter)
    assertNotEquals(classUsingInterfaceWithDefaultMethodTimestampBefore, classUsingInterfaceWithDefaultMethodTimestampAfter)
    assertEquals(standAloneClassTimestampBefore, standAloneClassTimestampAfter)
  }

  @Test
  fun testJarUsesSharedThreadPoolAndMatchesDirectOutput() {
    val input = tmp.newFile("pool_input.jar")
    val classNames = (0 until 20).map { "test/A$it" }
    TestInputsGenerator.jarWithEmptyClasses(input.toPath(), classNames)
    val directDexDir = tmp.newFolder("direct_jar_dex")
    dexWithDirectExecutor(input, directDexDir, dexPerClass = false)

    val threadPoolService = TestR8D8ThreadPoolBuildService()
    try {
      val outputs = FakeTransformOutputs(tmp)
      TestDexingTransform(
          FakeGradleProvider(FakeGradleRegularFile(input)),
          parameters = TestDexingTransform.TestParameters(r8D8ThreadPoolBuildService = threadPoolService),
        )
        .transform(outputs)

      assertThat(threadPoolService.threadPoolInitialized).isTrue()
      assertThat(threadPoolService.threadPool.isShutdown).isFalse()
      val poolDex = outputs.outputDirectory.resolve("${computeDexDirName(outputs.outputDirectory)}/classes.dex")
      assertThat(poolDex.readBytes()).isEqualTo(directDexDir.resolve("classes.dex").readBytes())
      assertThatDex(poolDex).containsExactlyClassesIn(classNames.map { "L$it;" })
    } finally {
      threadPoolService.close()
    }
  }

  @Test
  fun testDirectoryUsesSharedThreadPoolAndMatchesDirectOutput() {
    val input = tmp.newFolder("pool_input_dir")
    val classNames = (0 until 20).map { "test/A$it" }
    TestInputsGenerator.dirWithEmptyClasses(input.toPath(), classNames)
    val directDexDir = tmp.newFolder("direct_dir_dex")
    dexWithDirectExecutor(input, directDexDir, dexPerClass = true)

    val threadPoolService = TestR8D8ThreadPoolBuildService()
    try {
      val outputs = FakeTransformOutputs(tmp)
      TestDexingTransform(
          FakeGradleProvider(FakeGradleDirectory(input)),
          parameters = TestDexingTransform.TestParameters(r8D8ThreadPoolBuildService = threadPoolService),
        )
        .transform(outputs)

      assertThat(threadPoolService.threadPoolInitialized).isTrue()
      assertThat(threadPoolService.threadPool.isShutdown).isFalse()
      val poolDexDir = outputs.outputDirectory.resolve(computeDexDirName(outputs.outputDirectory))
      for (className in classNames) {
        assertThat(poolDexDir.resolve("$className.dex").readBytes()).isEqualTo(directDexDir.resolve("$className.dex").readBytes())
      }
    } finally {
      threadPoolService.close()
    }
  }

  @Test
  fun testDexingRegistrationWiresThreadPoolBuildServiceAsInternalParameter() {
    val threadPoolService = TestR8D8ThreadPoolBuildService()
    try {
      val capturedParams = TestDexingTransform.TestParameters()
      val attributeContainer = mock(AttributeContainer::class.java)
      @Suppress("UNCHECKED_CAST") val transformSpec = mock(TransformSpec::class.java) as TransformSpec<BaseDexingTransform.Parameters>
      `when`(transformSpec.parameters).thenReturn(capturedParams)
      `when`(transformSpec.from).thenReturn(attributeContainer)
      `when`(transformSpec.to).thenReturn(attributeContainer)

      val dependencyHandler = mock(DependencyHandler::class.java)
      doAnswer { invocation ->
          @Suppress("UNCHECKED_CAST") val action = invocation.getArgument<Action<TransformSpec<BaseDexingTransform.Parameters>>>(1)
          action.execute(transformSpec)
          null
        }
        .`when`(dependencyHandler)
        .registerTransform(any<Class<BaseDexingTransform<BaseDexingTransform.Parameters>>>(), any())

      val poolProvider = FakeGradleProvider<R8D8ThreadPoolBuildService>(threadPoolService)
      val allComponents =
        DexingRegistration.ComponentAgnosticParameters(
          projectName = ":test",
          dependencyHandler = dependencyHandler,
          bootClasspath = FakeConfigurableFileCollection(),
          errorFormat = SyncOptions.ErrorFormatMode.MACHINE_PARSABLE,
          desugarLibConfigFiles = FakeConfigurableFileCollection(),
          disableIncrementalDexing = false,
          components = emptyList(),
          r8Classpath = FakeConfigurableFileCollection(testR8Jar),
          r8ClassloaderBuildService = FakeGradleProvider(null),
          r8D8ThreadPoolBuildService = poolProvider,
        )
      val component =
        DexingRegistration.ComponentSpecificParameters(
          minSdkVersion = 24,
          debuggable = true,
          enableCoreLibraryDesugaring = false,
          enableGlobalSynthetics = false,
          useNoOpGlobalSyntheticsConsumer = false,
          enableApiModeling = true,
          dependenciesClassesAreInstrumented = false,
          asmTransformComponent = null,
          useJacocoTransformInstrumentation = false,
          enableDesugaring = true,
          needsClasspath = false,
          useFullClasspath = false,
          componentIfUsingFullClasspath = null,
        )

      DexingRegistration.registerTransform(allComponents, component)

      assertThat(capturedParams.r8D8ThreadPoolBuildService.orNull).isSameInstanceAs(threadPoolService)
      val getter = BaseDexingTransform.Parameters::class.java.getMethod("getR8D8ThreadPoolBuildService")
      assertThat(getter.getAnnotation(Internal::class.java)).isNotNull()
      assertThat(getter.getAnnotation(Input::class.java)).isNull()
    } finally {
      threadPoolService.close()
    }
  }

  /** Dexes [input] with D8 on the current thread (no executor service), as the reference output. */
  private fun dexWithDirectExecutor(input: File, outputDir: File, dexPerClass: Boolean) {
    withTestR8ClassLoader { r8ClassLoader ->
      val r8Tools = createR8Tools(r8ClassLoader)
      r8Tools.createClassFileProviderFactory(emptyList()).use { emptyProvider ->
        val directBuilder =
          r8Tools.createD8DexBuilder(
            minSdkVersion = 12,
            debuggable = true,
            dexPerClass = dexPerClass,
            withDesugaring = false,
            desugarBootclasspath = emptyProvider,
            desugarClasspath = emptyProvider,
            coreLibDesugarConfig = null,
            enableApiModeling = true,
            messageReceiver =
              MessageReceiverImpl(SyncOptions.ErrorFormatMode.MACHINE_PARSABLE, LoggerFactory.getLogger(DexingTransformTest::class.java)),
            useNoOpGlobalSyntheticsConsumer = false,
            d8ExecutorService = null,
          )
        ClassFileInputs.fromPath(input.toPath()).use { classFileInput ->
          classFileInput.entries { _, _ -> true }.use { entries -> directBuilder.convert(entries, outputDir.toPath(), null) }
        }
      }
    }
  }

  private class TestR8D8ThreadPoolBuildService(threadPoolSize: Int = 4) : R8D8ThreadPoolBuildService() {
    var threadPoolInitialized = false
      private set

    private val params =
      object : Parameters() {
        override val threadPoolSize: Property<Int> =
          object : Property<Int> by FakeGradleProperty(threadPoolSize) {
            override fun get(): Int {
              threadPoolInitialized = true
              return threadPoolSizeValue
            }
          }
      }

    private val threadPoolSizeValue = threadPoolSize

    override fun getParameters(): Parameters = params
  }

  private class TestDexingTransform(
    override val inputArtifact: Provider<FileSystemLocation>,
    private val parameters: TestParameters,
    private val classpath: List<File>? = null,
    override val inputChanges: InputChanges = FakeInputChanges(),
  ) : BaseDexingTransform<BaseDexingTransform.Parameters>() {

    override fun computeClasspathFiles() = classpath

    class TestParameters(
      minSdkVersion: Int = 12,
      debuggable: Boolean = true,
      bootClasspath: List<File> = listOf(),
      desugaring: Boolean = false,
      errorFormat: SyncOptions.ErrorFormatMode = SyncOptions.ErrorFormatMode.MACHINE_PARSABLE,
      enableGlobalSynthetics: Boolean = true,
      useNoOpGlobalSyntheticsConsumer: Boolean = false,
      r8D8ThreadPoolBuildService: R8D8ThreadPoolBuildService = sharedThreadPoolService,
    ) : Parameters {
      override var projectName = FakeGradleProperty(":test")
      override var debuggable = FakeGradleProperty(debuggable)
      override val minSdkVersion = FakeGradleProperty(minSdkVersion)
      override val bootClasspath = FakeConfigurableFileCollection(bootClasspath)
      override val errorFormat = FakeGradleProperty(errorFormat)
      override val enableDesugaring = FakeGradleProperty(desugaring)
      override val desugarLibConfigFiles = FakeConfigurableFileCollection()
      override val enableGlobalSynthetics = FakeGradleProperty(enableGlobalSynthetics)
      override val useNoOpGlobalSyntheticsConsumer = FakeGradleProperty(useNoOpGlobalSyntheticsConsumer)
      override val enableApiModeling = FakeGradleProperty(enableGlobalSynthetics)
      override val r8Classpath = FakeConfigurableFileCollection(testR8Jar)
      override val r8ClassloaderBuildService = testR8ClassloaderBuildServiceProperty()
      override val r8D8ThreadPoolBuildService = FakeGradleProperty<R8D8ThreadPoolBuildService>(r8D8ThreadPoolBuildService)
    }

    override fun getParameters(): Parameters {
      return parameters
    }
  }

  companion object {
    /** BaseDexingTransform always dexes on the shared pool, so tests that don't check the pool themselves share this one. */
    private val sharedThreadPoolService = TestR8D8ThreadPoolBuildService()

    @AfterClass
    @JvmStatic
    fun closeSharedThreadPool() {
      sharedThreadPoolService.close()
    }
  }
}
