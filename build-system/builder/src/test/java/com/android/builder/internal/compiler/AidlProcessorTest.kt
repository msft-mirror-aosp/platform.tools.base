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

package com.android.builder.internal.compiler

import com.android.builder.compiling.DependencyFileProcessor
import com.android.builder.internal.incremental.DependencyData
import com.android.ide.common.process.CachedProcessOutputHandler
import com.android.ide.common.process.ProcessException
import com.android.ide.common.process.ProcessExecutor
import com.android.ide.common.process.ProcessInfo
import com.android.ide.common.process.ProcessOutputHandler
import com.android.ide.common.process.ProcessResult
import com.android.testutils.truth.PathSubject.assertThat
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.io.IOException
import kotlin.test.assertFailsWith
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val AIDL_SOURCE = "package com.example;"
private const val INTERFACE_JAVA = "package com.example;\npublic interface IFoo {}\n"
private const val PLACEHOLDER_JAVA = "// This file is intentionally left blank as placeholder for parcel declaration.\n"

/** Tests for [AidlProcessor]. */
class AidlProcessorTest {
  @get:Rule val temporaryFolder = TemporaryFolder()

  private val outputHandler = CachedProcessOutputHandler()
  private lateinit var processedDepFile: File
  private var dependencyData: DependencyData? = null
  private var dependencyFileProcessor = DependencyFileProcessor { depFile ->
    processedDepFile = depFile
    DependencyData.parseDependencyFile(depFile).also { dependencyData = it }
  }
  private lateinit var sourceDir: File
  private lateinit var input: File
  private lateinit var sourceOutputDir: File
  private lateinit var generatedJava: File
  private lateinit var packagedOutputDir: File
  private lateinit var packagedInput: File

  @Before
  fun setUp() {
    sourceDir = temporaryFolder.newFolder("src")
    input = sourceDir.resolve("com/example/IFoo.aidl").apply { parentFile.mkdirs() }
    input.writeText(AIDL_SOURCE)
    sourceOutputDir = temporaryFolder.newFolder("out")
    generatedJava = sourceOutputDir.resolve("IFoo.java")
    packagedOutputDir = temporaryFolder.newFolder("packaged")
    packagedInput = packagedOutputDir.resolve("com/example/IFoo.aidl")
  }

  @Test
  fun runsAidlWithExpectedArguments() {
    val import1 = temporaryFolder.newFolder("import1")
    val import2 = temporaryFolder.newFolder("import2")
    val aidl = FakeAidl(INTERFACE_JAVA)

    callAidlProcessor(aidl, importFolders = listOf(import1, import2))

    assertThat(aidl.processInfo.executable).isEqualTo("/sdk/aidl")
    assertThat(aidl.processInfo.args)
      .containsExactly(
        "-p/sdk/framework.aidl",
        "-o${sourceOutputDir.absolutePath}",
        "-I${import1.absolutePath}",
        "-I${import2.absolutePath}",
        "-d${processedDepFile.absolutePath}",
        input.absolutePath,
      )
      .inOrder()
    assertThat(aidl.outputHandler).isSameInstanceAs(outputHandler)
  }

  @Test
  fun processesDependencyFileThenDeletesIt() {
    callAidlProcessor(FakeAidl(INTERFACE_JAVA))

    assertThat(dependencyData?.mainFile).isEqualTo(input.absolutePath)
    assertThat(processedDepFile).doesNotExist()
  }

  @Test
  fun wrapsAidlFailureInIOException() {
    val thrown = assertFailsWith<IOException> { callAidlProcessor(FakeAidl(INTERFACE_JAVA, exitCode = 1)) }

    assertThat(thrown).hasCauseThat().isInstanceOf(ProcessException::class.java)
  }

  @Test
  fun deletesParcelablePlaceholderAndPackagesAidlFile() {
    callAidlProcessor(FakeAidl(PLACEHOLDER_JAVA), packagedDir = packagedOutputDir)

    assertThat(generatedJava).doesNotExist()
    assertThat(packagedInput).hasContents(AIDL_SOURCE)
    assertThat(dependencyData?.secondaryOutputFiles).containsExactly(packagedInput.path)
  }

  @Test
  fun keepsInterfaceOutputAndDoesNotPackageIt() {
    callAidlProcessor(FakeAidl(INTERFACE_JAVA), packagedDir = packagedOutputDir, packagedList = listOf("com/example/IBar.aidl"))

    assertThat(generatedJava).exists()
    assertThat(packagedInput).doesNotExist()
    assertThat(dependencyData?.secondaryOutputFiles).isEmpty()
  }

  @Test
  fun packagesInterfaceInPackagedList() {
    callAidlProcessor(FakeAidl(INTERFACE_JAVA), packagedDir = packagedOutputDir, packagedList = listOf("com/example/IFoo.aidl"))

    assertThat(generatedJava).exists()
    assertThat(packagedInput).hasContents(AIDL_SOURCE)
    assertThat(dependencyData?.secondaryOutputFiles).containsExactly(packagedInput.path)
  }

  @Test
  fun packagesNothingWithoutPackagedOutputDir() {
    callAidlProcessor(FakeAidl(PLACEHOLDER_JAVA), packagedList = listOf("com/example/IFoo.aidl"))

    assertThat(generatedJava).doesNotExist()
    assertThat(dependencyData?.secondaryOutputFiles).isEmpty()
  }

  @Test
  fun ignoresOutputsWithoutDependencyData() {
    dependencyFileProcessor = DependencyFileProcessor.NO_OP

    callAidlProcessor(FakeAidl(PLACEHOLDER_JAVA), packagedDir = packagedOutputDir)

    assertThat(generatedJava).exists()
    assertThat(packagedInput).doesNotExist()
  }

  private fun callAidlProcessor(
    aidl: FakeAidl,
    importFolders: List<File> = listOf(),
    packagedDir: File? = null,
    packagedList: Collection<String>? = null,
  ) {
    AidlProcessor.call(
      "/sdk/aidl",
      "/sdk/framework.aidl",
      importFolders,
      sourceOutputDir,
      packagedDir,
      packagedList,
      dependencyFileProcessor,
      aidl,
      outputHandler,
      sourceDir.toPath(),
      input.toPath(),
    )
  }

  /** Stands in for the aidl tool and its result: writes IFoo.java and a dependency file, then exits with [exitCode]. */
  private class FakeAidl(private val javaContent: String, private val exitCode: Int = 0) : ProcessExecutor, ProcessResult {
    lateinit var processInfo: ProcessInfo
    lateinit var outputHandler: ProcessOutputHandler

    override fun execute(processInfo: ProcessInfo, outputHandler: ProcessOutputHandler): ProcessResult {
      this.processInfo = processInfo
      this.outputHandler = outputHandler
      val args = processInfo.args
      val generatedJava = File(args.flagValue("-o"), "IFoo.java").apply { writeText(javaContent) }
      File(args.flagValue("-d")).writeText("$generatedJava : \\\n  ${args.last()}\n")
      return this
    }

    override fun submit(processInfo: ProcessInfo, outputHandler: ProcessOutputHandler): ListenableFuture<ProcessResult> =
      throw UnsupportedOperationException()

    override fun assertNormalExitValue(): ProcessResult = if (exitCode == 0) this else throw ProcessException("aidl exited with $exitCode")

    override fun getExitValue(): Int = exitCode

    override fun rethrowFailure(): ProcessResult = this

    private fun List<String>.flagValue(flag: String) = first { it.startsWith(flag) }.removePrefix(flag)
  }
}
