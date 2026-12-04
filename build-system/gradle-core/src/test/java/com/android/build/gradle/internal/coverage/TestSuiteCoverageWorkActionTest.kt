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

package com.android.build.gradle.internal.coverage

import com.android.testutils.truth.PathSubject.assertThat
import com.android.tools.coverage.proto.CoverageMetadataProto.BlockMetadata
import com.android.tools.coverage.proto.CoverageMetadataProto.ClassMetadata
import com.android.tools.coverage.proto.CoverageMetadataProto.CoverageHits
import com.android.tools.coverage.proto.CoverageMetadataProto.CoverageMetadata
import com.android.tools.coverage.proto.CoverageMetadataProto.LineMetadata
import com.android.tools.coverage.proto.CoverageMetadataProto.MethodMetadata
import com.google.common.truth.Truth.assertThat
import com.google.protobuf.ByteString
import java.io.File
import java.util.BitSet
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.jacoco.core.data.ExecutionDataStore
import org.jacoco.core.data.ExecutionDataWriter
import org.jacoco.core.data.SessionInfoStore
import org.jacoco.core.instr.Instrumenter
import org.jacoco.core.internal.data.CRC64
import org.jacoco.core.runtime.LoggerRuntime
import org.jacoco.core.runtime.RuntimeData
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import org.w3c.dom.Element

class TestSuiteCoverageWorkActionTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private lateinit var project: Project

  @Before
  fun setUp() {
    project = ProjectBuilder.builder().withProjectDir(temporaryFolder.newFolder("project")).build()
  }

  @Test
  fun reportIsGeneratedFromOnDeviceCoverage() {
    val coverageDir = temporaryFolder.newFolder("coverage")
    writeOnDeviceCoverage(File(coverageDir, "coverage_data"))
    val reportDir = temporaryFolder.newFolder("report")

    coverageWorker(coverageDir.walk().filter { it.isFile }.toList(), reportDir).execute()

    assertThat(File(reportDir, "report.xml")).exists()
    assertThat(File(reportDir, "report.xml").readText()).contains("<class name=\"com/example/app/Foo\"")
    assertThat(File(reportDir, "index.html")).exists()
  }

  @Test
  fun reportOfASuiteWithHostAndDeviceTestsIncludesTheOnDeviceCoverage() {
    val hostCoverageFile = File(temporaryFolder.newFolder("host"), "test.exec").apply { writeText("") }
    val coverageDir = temporaryFolder.newFolder("coverage")
    writeOnDeviceCoverage(File(coverageDir, "coverage_data"))
    val reportDir = temporaryFolder.newFolder("report")

    coverageWorker(coverageDir.walk().filter { it.isFile }.toList() + hostCoverageFile, reportDir).execute()

    assertThat(File(reportDir, "report.xml").readText()).contains("<class name=\"com/example/app/Foo\"")
    assertThat(File(reportDir, "index.html")).exists()
  }

  @Test
  fun reportIncludesClassesThatTheTestedVariantCompilesWithoutASource() {
    val coverageDir = temporaryFolder.newFolder("coverage")
    writeOnDeviceCoverage(File(coverageDir, "coverage_data"), COMPONENT)
    val reportDir = temporaryFolder.newFolder("report")

    coverageWorker(coverageDir.walk().filter { it.isFile }.toList(), reportDir, classFolders = listOf(componentClassFolder())).execute()

    assertThat(File(reportDir, "report.xml").readText()).contains("<class name=\"$COMPONENT\"")
  }

  @Test
  fun reportOfSeveralOnDeviceRunsIncludesClassesThatTheTestedVariantCompilesWithoutASource() {
    val coverageDir = temporaryFolder.newFolder("coverage")
    writeOnDeviceCoverage(File(coverageDir, "device-1/coverage_data"), COMPONENT)
    writeOnDeviceCoverage(File(coverageDir, "device-2/coverage_data"), COMPONENT)
    val reportDir = temporaryFolder.newFolder("report")

    coverageWorker(coverageDir.walk().filter { it.isFile }.toList(), reportDir, classFolders = listOf(componentClassFolder())).execute()

    assertThat(File(reportDir, "report.xml").readText()).contains("<class name=\"$COMPONENT\"")
  }

  @Test
  fun reportOfSeveralOnDeviceRunsIsTheirUnion() {
    val coverageDir = temporaryFolder.newFolder("coverage")
    // Each device takes one branch of Foo.bar(), and its run numbers the blocks differently.
    writeOnDeviceCoverageOfBranch(
      File(coverageDir, "device-1/coverage_data"),
      ifId = 10,
      thenId = 11,
      elseId = 12,
      hitBlockIds = setOf(10, 11),
    )
    writeOnDeviceCoverageOfBranch(File(coverageDir, "device-2/coverage_data"), ifId = 3, thenId = 5, elseId = 9, hitBlockIds = setOf(3, 9))
    val reportDir = temporaryFolder.newFolder("report")

    coverageWorker(coverageDir.walk().filter { it.isFile }.toList(), reportDir).execute()

    // The class and the lines of its source file both have the coverage of a run of the two branches.
    val docFactory = DocumentBuilderFactory.newInstance()
    docFactory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
    val report = docFactory.newDocumentBuilder().parse(File(reportDir, "report.xml")).documentElement
    val fooClass =
      report.getElementsByTagName("class").let { nodes ->
        (0 until nodes.length).map { nodes.item(it) as Element }.single { it.getAttribute("name") == "com/example/app/Foo" }
      }
    val classCounters =
      (0 until fooClass.childNodes.length)
        .mapNotNull { fooClass.childNodes.item(it) as? Element }
        .filter { it.tagName == "counter" }
        .associate { it.getAttribute("type") to (it.getAttribute("covered").toInt() to it.getAttribute("missed").toInt()) }
    assertThat(classCounters["INSTRUCTION"]).isEqualTo(10 to 0)
    assertThat(classCounters["BRANCH"]).isEqualTo(2 to 0)
    assertThat(classCounters["LINE"]).isEqualTo(3 to 0)
    val sourceLines =
      report
        .getElementsByTagName("sourcefile")
        .let { nodes ->
          (0 until nodes.length).map { nodes.item(it) as Element }.single { it.getAttribute("name") == "Foo.kt" }
        }
        .getElementsByTagName("line")
        .let { nodes ->
          (0 until nodes.length)
            .map { nodes.item(it) as Element }
            .associate { line ->
              line.getAttribute("nr").toInt() to listOf("ci", "mi", "cb", "mb").joinToString(" ") { "$it=${line.getAttribute(it)}" }
            }
        }
    assertThat(sourceLines).containsExactly(3, "ci=2 mi=0 cb=2 mb=0", 4, "ci=4 mi=0 cb=0 mb=0", 5, "ci=4 mi=0 cb=0 mb=0")
    assertThat(File(reportDir, "index.html")).exists()
  }

  @Test
  fun nonDebuggableRunAsCoverageFileIsDeletedAndLeavesNoEmptyReportDir() {
    val coverageDataDir = File(temporaryFolder.newFolder("coverage"), "coverage_data").apply { mkdirs() }
    val invalidEcFile = File(coverageDataDir, "coverage.ec").apply { writeText("run-as: package not debuggable: com.example.app\n") }
    val legacyRunAsEcFile = File(coverageDataDir, "legacy.ec").apply { writeText("run-as: Package 'com.legacy.app' is not debuggable\n") }
    val corruptEcFile = File(coverageDataDir, "corrupt.ec").apply { writeText("corrupt") }
    val emptyExecFile = File(coverageDataDir, "empty.exec").apply { writeText("") }
    val reportDir = temporaryFolder.newFolder("report")
    val warnings = mutableListOf<String>()

    assertThat(filterValidJacocoCoverageFiles(listOf(invalidEcFile, legacyRunAsEcFile, corruptEcFile, emptyExecFile), warnings::add))
      .containsExactly(emptyExecFile)
    assertThat(warnings)
      .containsExactly(
        "Cannot collect code coverage because tested package 'com.example.app' is not debuggable.",
        "Cannot collect code coverage because tested package 'com.legacy.app' is not debuggable.",
        "Ignoring invalid JaCoCo coverage file: ${corruptEcFile.absolutePath}",
      )
    assertThat(invalidEcFile).doesNotExist()
    assertThat(legacyRunAsEcFile).doesNotExist()
    assertThat(corruptEcFile).doesNotExist()
    assertThat(emptyExecFile).exists()

    val secondInvalidEc = File(coverageDataDir, "coverage2.ec").apply { writeText("run-as: package not debuggable: com.example.app\n") }
    coverageWorker(listOf(secondInvalidEc), reportDir).execute()

    assertThat(secondInvalidEc).doesNotExist()
    assertThat(reportDir).doesNotExist()
  }

  @Test
  fun reportIsGeneratedFromOnDeviceCoverageWhenReportDirWasDeletedBeforehand() {
    val coverageDir = temporaryFolder.newFolder("coverage")
    writeOnDeviceCoverage(File(coverageDir, "coverage_data"))
    val nonExistentReportDir = File(temporaryFolder.root, "fresh-report-dir")

    coverageWorker(coverageDir.walk().filter { it.isFile }.toList(), nonExistentReportDir).execute()

    assertThat(File(nonExistentReportDir, "report.xml")).exists()
    assertThat(File(nonExistentReportDir, "index.html")).exists()
  }

  @Test
  fun validJacocoCoverageFileIsKeptAndReportedOn() {
    val classFolder = temporaryFolder.newFolder("jacoco-classes")
    val execFile = File(temporaryFolder.newFolder("coverage"), "coverage.ec")
    writeJacocoCoverage(execFile, classFolder)
    val reportDir = temporaryFolder.newFolder("report")
    val warnings = mutableListOf<String>()

    assertThat(filterValidJacocoCoverageFiles(listOf(execFile), warnings::add)).containsExactly(execFile)
    assertThat(warnings).isEmpty()
    assertThat(execFile).exists()

    coverageWorker(listOf(execFile), reportDir, classFolders = listOf(classFolder)).execute()

    val coveredClassName = CoveredClass::class.java.name.replace('.', '/')
    val classReport =
      Regex("<class name=\"${Regex.escape(coveredClassName)}\".*?</class>", RegexOption.DOT_MATCHES_ALL)
        .find(File(reportDir, "report.xml").readText())
        ?.value
    assertThat(classReport).containsMatch("<counter type=\"INSTRUCTION\" missed=\"\\d+\" covered=\"[1-9]")
    assertThat(File(reportDir, "index.html")).exists()
  }

  /**
   * Writes the JaCoCo execution data of a run of [CoveredClass] to [execFile], as the JaCoCo agent does for the tested app, and copies the
   * class file of [CoveredClass] into [classFolder] for the report.
   */
  private fun writeJacocoCoverage(execFile: File, classFolder: File) {
    val className = CoveredClass::class.java.name
    val classFileName = className.replace('.', '/') + ".class"
    val classBytes = CoveredClass::class.java.classLoader.getResourceAsStream(classFileName)!!.use { it.readBytes() }
    File(classFolder, classFileName).apply { parentFile.mkdirs() }.writeBytes(classBytes)

    val runtime = LoggerRuntime()
    val instrumentedBytes = Instrumenter(runtime).instrument(classBytes, className)
    val runtimeData = RuntimeData()
    val executionData = ExecutionDataStore()
    val sessionInfos = SessionInfoStore()
    runtime.startup(runtimeData)
    try {
      val classLoader =
        object : ClassLoader(CoveredClass::class.java.classLoader) {
          override fun loadClass(name: String, resolve: Boolean): Class<*> =
            if (name == className) defineClass(name, instrumentedBytes, 0, instrumentedBytes.size) else super.loadClass(name, resolve)
        }
      (classLoader.loadClass(className).getDeclaredConstructor().newInstance() as Runnable).run()
      runtimeData.collect(executionData, sessionInfos, false)
    } finally {
      runtime.shutdown()
    }
    execFile.outputStream().use { output ->
      val writer = ExecutionDataWriter(output)
      sessionInfos.accept(writer)
      executionData.accept(writer)
    }
  }

  /** A class that [writeJacocoCoverage] runs with JaCoCo's instrumentation. */
  class CoveredClass : Runnable {
    override fun run() {}
  }

  @Test
  fun reportAnalyzesTheClassesThatTheAgentDumped() {
    // Tests that render previews run the tested classes after the renderer rewrote them: the coverage data is for the rewritten classes,
    // which the agent dumped, and not for the classes on disk.
    val classFolder = temporaryFolder.newFolder("classes")
    File(classFolder, "com/example/app/Foo.class").apply { parentFile.mkdirs() }.writeBytes(fooClass(rewritten = false))
    val rewrittenFoo = fooClass(rewritten = true)
    val classDumpDir = temporaryFolder.newFolder("dump")
    File(classDumpDir, "com/example/app/Foo.%016x.class".format(CRC64.classId(rewrittenFoo)))
      .apply { parentFile.mkdirs() }
      .writeBytes(rewrittenFoo)
    val execFile = File(temporaryFolder.newFolder("host"), "test.exec")
    runBar(rewrittenFoo, execFile)
    val reportDir = temporaryFolder.newFolder("report")
    val reportOfClassesOnDiskDir = temporaryFolder.newFolder("report_of_classes_on_disk")

    coverageWorker(listOf(execFile), reportDir, classFolders = listOf(classFolder), classDumpDirs = listOf(classDumpDir)).execute()
    coverageWorker(listOf(execFile), reportOfClassesOnDiskDir, classFolders = listOf(classFolder)).execute()

    assertThat(barLineCounter(File(reportDir, "report.xml"))).isEqualTo("""<counter type="LINE" missed="0" covered="1"/>""")
    // The coverage data does not match the class on disk.
    assertThat(barLineCounter(File(reportOfClassesOnDiskDir, "report.xml"))).isEqualTo("""<counter type="LINE" missed="1" covered="0"/>""")
  }

  @Test
  fun reportAnalyzesTheDumpedClassesAsKotlinClasses() {
    // The renderer renames the kotlin package, the kotlin.Metadata annotation that marks Kotlin classes included.
    val classFolder = temporaryFolder.newFolder("classes")
    File(classFolder, "com/example/app/Foo.class")
      .apply { parentFile.mkdirs() }
      .writeBytes(fooClass(rewritten = false, inlinesFunction = true))
    val rewrittenFoo = fooClass(rewritten = true, inlinesFunction = true)
    val classDumpDir = temporaryFolder.newFolder("dump")
    File(classDumpDir, "com/example/app/Foo.%016x.class".format(CRC64.classId(rewrittenFoo)))
      .apply { parentFile.mkdirs() }
      .writeBytes(rewrittenFoo)
    val execFile = File(temporaryFolder.newFolder("host"), "test.exec")
    runBar(rewrittenFoo, execFile)
    val reportDir = temporaryFolder.newFolder("report")
    val reportOfDumpedClassesAsTheyAreDir = temporaryFolder.newFolder("report_of_dumped_classes_as_they_are")

    coverageWorker(listOf(execFile), reportDir, classFolders = listOf(classFolder), classDumpDirs = listOf(classDumpDir)).execute()
    coverageWorker(listOf(execFile), reportOfDumpedClassesAsTheyAreDir, classFolders = listOf(classDumpDir)).execute()

    // The coverage data matches the class with the kotlin package renamed back, and the line of the inlined function is left out.
    assertThat(barLineCounter(File(reportDir, "report.xml"))).isEqualTo("""<counter type="LINE" missed="0" covered="1"/>""")
    assertThat(File(reportDir, "report.xml").readText()).doesNotContain("""<line nr="$INLINED_LINE" """)
    // JaCoCo does not see that the dumped class is a Kotlin class, so it reports the line of the inlined function.
    assertThat(barLineCounter(File(reportOfDumpedClassesAsTheyAreDir, "report.xml")))
      .isEqualTo("""<counter type="LINE" missed="0" covered="2"/>""")
  }

  @Test
  fun reportSkipsCorruptDumpedClassWithoutAbortingOtherClasses() {
    val classFolder = temporaryFolder.newFolder("classes")
    File(classFolder, "com/example/app/Foo.class").apply { parentFile.mkdirs() }.writeBytes(fooClass(rewritten = false))
    File(classFolder, "com/example/app/Corrupt.class").apply { parentFile.mkdirs() }.writeBytes(fooClass(rewritten = false))
    val rewrittenFoo = fooClass(rewritten = true)
    val corruptBytes = byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte())
    val corruptId = CRC64.classId(corruptBytes)
    val classDumpDir = temporaryFolder.newFolder("dump")
    File(classDumpDir, "com/example/app/Foo.%016x.class".format(CRC64.classId(rewrittenFoo)))
      .apply { parentFile.mkdirs() }
      .writeBytes(rewrittenFoo)
    File(classDumpDir, "com/example/app/Corrupt.%016x.class".format(corruptId)).apply { parentFile.mkdirs() }.writeBytes(corruptBytes)
    val execFile = File(temporaryFolder.newFolder("host"), "test.exec")
    runBar(rewrittenFoo, execFile)
    // Append execution data for Corrupt so selectClassFilesFromDump selects the corrupt dump file.
    val existingLoader = org.jacoco.core.tools.ExecFileLoader().apply { load(execFile) }
    existingLoader.executionDataStore.put(org.jacoco.core.data.ExecutionData(corruptId, "com/example/app/Corrupt", booleanArrayOf(true)))
    execFile.outputStream().use { out ->
      val writer = ExecutionDataWriter(out)
      existingLoader.sessionInfoStore.accept(writer)
      existingLoader.executionDataStore.accept(writer)
    }
    val reportDir = temporaryFolder.newFolder("report")

    coverageWorker(listOf(execFile), reportDir, classFolders = listOf(classFolder), classDumpDirs = listOf(classDumpDir)).execute()

    assertThat(barLineCounter(File(reportDir, "report.xml"))).isEqualTo("""<counter type="LINE" missed="0" covered="1"/>""")
  }

  /**
   * Returns the class file of `com.example.app.Foo`, with a static `bar()` method on line 3 of `Foo.kt`, as compiled or [rewritten] by the
   * renderer. If [inlinesFunction], it is a Kotlin class, and `bar()` runs the body of an inlined function on [INLINED_LINE].
   */
  private fun fooClass(rewritten: Boolean, inlinesFunction: Boolean = false): ByteArray {
    val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
    writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "com/example/app/Foo", null, "java/lang/Object", null)
    writer.visitSource("Foo.kt", if (inlinesFunction) FOO_SMAP else null)
    if (inlinesFunction) {
      writer.visitAnnotation(if (rewritten) "L_layoutlib_/_internal_/kotlin/Metadata;" else "Lkotlin/Metadata;", true).visitEnd()
    }
    val bar = writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "bar", "()V", null, null)
    bar.visitCode()
    if (rewritten) {
      // What a rewrite could add, e.g. the call that tracks the classes that rendering uses.
      bar.visitInsn(Opcodes.NOP)
    }
    if (inlinesFunction) {
      val inlinedLine = Label()
      bar.visitLabel(inlinedLine)
      bar.visitLineNumber(INLINED_LINE, inlinedLine)
      bar.visitInsn(Opcodes.NOP)
    }
    val line = Label()
    bar.visitLabel(line)
    bar.visitLineNumber(3, line)
    bar.visitInsn(Opcodes.RETURN)
    bar.visitMaxs(0, 0)
    bar.visitEnd()
    writer.visitEnd()
    return writer.toByteArray()
  }

  /** Runs `Foo.bar()` of [classBytes] with JaCoCo, and writes the coverage data to [execFile]. */
  private fun runBar(classBytes: ByteArray, execFile: File) {
    val runtime = LoggerRuntime()
    val instrumented = Instrumenter(runtime).instrument(classBytes, "Foo")
    val runtimeData = RuntimeData()
    runtime.startup(runtimeData)
    try {
      val classLoader =
        object : ClassLoader(javaClass.classLoader) {
          fun defineFoo(): Class<*> = defineClass("com.example.app.Foo", instrumented, 0, instrumented.size)
        }
      classLoader.defineFoo().getMethod("bar").invoke(null)
      val executionData = ExecutionDataStore()
      val sessionInfos = SessionInfoStore()
      runtimeData.collect(executionData, sessionInfos, false)
      execFile.outputStream().use { out ->
        val writer = ExecutionDataWriter(out)
        sessionInfos.accept(writer)
        executionData.accept(writer)
      }
    } finally {
      runtime.shutdown()
    }
  }

  /** Returns the line counter of `Foo.bar()` in the XML [report]. */
  private fun barLineCounter(report: File): String? =
    Regex("""<method name="bar" desc="\(\)V" line="3">.*?(<counter type="LINE"[^>]*/>)""").find(report.readText())?.groupValues?.get(1)

  /** Returns a class folder with the class file of [COMPONENT], which Hilt generates the source of outside the source folders. */
  private fun componentClassFolder(): File {
    val classFolder = temporaryFolder.newFolder("classes")
    File(classFolder, "$COMPONENT.class").apply { parentFile.mkdirs() }.writeText("")
    return classFolder
  }

  /**
   * Writes the files of one on-device coverage run that hit the blocks with [hitBlockIds] of `Foo.bar()`, which has an `if` of two
   * instructions on line 3 that leads to a block of four instructions on line 4 or to another one on line 5.
   */
  private fun writeOnDeviceCoverageOfBranch(runDir: File, ifId: Int, thenId: Int, elseId: Int, hitBlockIds: Set<Int>) {
    runDir.mkdirs()
    val metadata =
      CoverageMetadata.newBuilder()
        .setVersion(1)
        .addClasses(
          ClassMetadata.newBuilder()
            .setClassName("Lcom/example/app/Foo;")
            .setSourceFile("Foo.kt")
            .addMethods(
              MethodMetadata.newBuilder()
                .setName("bar")
                .setSignature("(Z)V")
                .addBlocks(
                  BlockMetadata.newBuilder()
                    .setBlockId(ifId)
                    .setBranchCount(2)
                    .addSuccessorBlockIds(thenId)
                    .addSuccessorBlockIds(elseId)
                    .addLines(LineMetadata.newBuilder().setLineNumber(3).setInstructionCount(2))
                )
                .addBlocks(
                  BlockMetadata.newBuilder().setBlockId(thenId).addLines(LineMetadata.newBuilder().setLineNumber(4).setInstructionCount(4))
                )
                .addBlocks(
                  BlockMetadata.newBuilder().setBlockId(elseId).addLines(LineMetadata.newBuilder().setLineNumber(5).setInstructionCount(4))
                )
            )
        )
        .build()
    File(runDir, ON_DEVICE_COVERAGE_METADATA_FILE).outputStream().use { metadata.writeTo(it) }
    val hitBlocks = BitSet().apply { hitBlockIds.forEach { set(it) } }
    val hits = CoverageHits.newBuilder().setVersion(1).setHitMask(ByteString.copyFrom(hitBlocks.toByteArray())).build()
    File(runDir, ON_DEVICE_COVERAGE_HITS_FILE).outputStream().use { hits.writeTo(it) }
  }

  /** Writes the files of one on-device coverage run, in which `Foo.bar()` was hit and the `builder()` methods of [otherClasses] weren't. */
  private fun writeOnDeviceCoverage(runDir: File, vararg otherClasses: String) {
    runDir.mkdirs()
    val metadata =
      CoverageMetadata.newBuilder()
        .setVersion(1)
        .addClasses(
          ClassMetadata.newBuilder()
            .setClassName("Lcom/example/app/Foo;")
            .setSourceFile("Foo.kt")
            .addMethods(
              MethodMetadata.newBuilder()
                .setName("bar")
                .setSignature("()V")
                .addBlocks(
                  BlockMetadata.newBuilder()
                    .setBlockId(0)
                    .setBranchCount(1)
                    .addLines(LineMetadata.newBuilder().setLineNumber(3).setInstructionCount(2))
                )
            )
        )
        .addAllClasses(
          otherClasses.mapIndexed { index, name ->
            ClassMetadata.newBuilder()
              .setClassName("L$name;")
              .setSourceFile(name.substringAfterLast('/') + ".java")
              .addMethods(
                MethodMetadata.newBuilder()
                  .setName("builder")
                  .setSignature("()V")
                  .addBlocks(
                    BlockMetadata.newBuilder()
                      .setBlockId(index + 1)
                      .setBranchCount(1)
                      .addLines(LineMetadata.newBuilder().setLineNumber(5).setInstructionCount(2))
                  )
              )
              .build()
          }
        )
        .build()
    File(runDir, ON_DEVICE_COVERAGE_METADATA_FILE).outputStream().use { metadata.writeTo(it) }
    val hits = CoverageHits.newBuilder().setVersion(1).setHitMask(ByteString.copyFrom(BitSet().apply { set(0) }.toByteArray())).build()
    File(runDir, ON_DEVICE_COVERAGE_HITS_FILE).outputStream().use { hits.writeTo(it) }
  }

  private fun coverageWorker(
    coverageFiles: List<File>,
    reportDir: File,
    classFolders: List<File> = emptyList(),
    classDumpDirs: List<File> = emptyList(),
  ): TestSuiteCoverageWorkAction {
    val sourceFolder = File(temporaryFolder.root, "src/main/kotlin")
    File(sourceFolder, "com/example/app/Foo.kt")
      .apply { parentFile.mkdirs() }
      .writeText("package com.example.app\n\nclass Foo {\n  fun bar() {}\n}\n")
    return object : TestSuiteCoverageWorkAction() {
      override fun getParameters(): TestSuiteCoverageWorkParameters {
        return object : TestSuiteCoverageWorkParameters {
          override val coverageFiles = project.files(coverageFiles)
          override val reportDir = project.objects.directoryProperty().apply { set(reportDir) }
          override val classFolders = project.files(classFolders)
          override val classDumpDirs = project.files(classDumpDirs)
          override val sourceFolders = project.files(sourceFolder)
          override val reportName = project.objects.property(String::class.java).apply { set("debug") }
          override val projectName = project.objects.property(String::class.java).apply { set(":app") }
          override val variantName = project.objects.property(String::class.java).apply { set("debug") }
          override val testSuiteName = project.objects.property(String::class.java).apply { set("mySuite") }
          override val rootProjectName = project.objects.property(String::class.java).apply { set("project") }
          override val rootProjectDir = project.objects.directoryProperty().apply { set(temporaryFolder.root) }
        }
      }
    }
  }

  private companion object {
    /** A class that Hilt generates the source of. */
    const val COMPONENT = "com/example/app/DaggerApp_HiltComponents_SingletonC"

    /** The line of the body of an inlined function in a Kotlin class `Foo`: past the end of `Foo.kt`, as [FOO_SMAP] says. */
    const val INLINED_LINE = 11

    /** The SMAP of a Kotlin class `Foo` that inlines a function of `Inline.kt` on [INLINED_LINE]. `Foo.kt` has 5 lines. */
    val FOO_SMAP =
      """
      SMAP
      Foo.kt
      Kotlin
      *S Kotlin
      *F
      + 1 Foo.kt
      com/example/app/Foo
      + 2 Inline.kt
      com/example/app/InlineKt
      *L
      1#1,5:1
      7#2:$INLINED_LINE
      *E
      """
        .trimIndent()
  }
}
