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

import com.android.build.gradle.internal.test.tasks.TestReportTask.VariantCoverageXmlWorkAction
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.CONNECTED_TEST_TEST_SUITE_NAME
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.TEST_SUITE_METADATA_MODULE_KEY
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.TEST_SUITE_METADATA_SUITE_KEY
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.TEST_SUITE_METADATA_VARIANT_KEY
import com.android.testutils.truth.PathSubject.assertThat
import com.android.tools.coverage.proto.CoverageMetadataProto.BlockMetadata
import com.android.tools.coverage.proto.CoverageMetadataProto.ClassMetadata
import com.android.tools.coverage.proto.CoverageMetadataProto.CoverageHits
import com.android.tools.coverage.proto.CoverageMetadataProto.CoverageMetadata
import com.android.tools.coverage.proto.CoverageMetadataProto.LineMetadata
import com.android.tools.coverage.proto.CoverageMetadataProto.MethodMetadata
import com.android.utils.FileUtils
import com.google.common.truth.Truth.assertThat
import com.google.protobuf.ByteString
import java.io.File
import java.io.IOException
import java.util.BitSet
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertFailsWith
import org.gradle.api.Project
import org.gradle.api.logging.Logger
import org.gradle.api.tasks.VerificationException
import org.gradle.testfixtures.ProjectBuilder
import org.jacoco.core.data.ExecutionDataStore
import org.jacoco.core.data.ExecutionDataWriter
import org.jacoco.core.data.SessionInfoStore
import org.jacoco.core.instr.Instrumenter
import org.jacoco.core.runtime.LoggerRuntime
import org.jacoco.core.runtime.RuntimeData
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.w3c.dom.Document
import org.w3c.dom.Element

class TestReportTaskTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private lateinit var project: Project
  private lateinit var task: TestableTestReportTask
  private lateinit var testResultsDir: File
  private lateinit var testReportDir: File
  private val warnings = mutableListOf<String>()

  abstract class TestableTestReportTask : TestReportTask() {
    var overrideLogger: Logger? = null

    override fun getLogger(): Logger = overrideLogger ?: super.getLogger()

    fun runTaskAction() {
      doTaskAction()
    }
  }

  @Before
  fun setUp() {
    warnings.clear()
    project = ProjectBuilder.builder().withProjectDir(temporaryFolder.newFolder()).build()
    task = project.tasks.register("testAllSuites", TestableTestReportTask::class.java).get()
    task.overrideLogger =
      mock<Logger> {
        on { warn(any<String>()) } doAnswer
          { invocation ->
            warnings.add(invocation.getArgument(0))
            Unit
          }
        on { warn(any<String>(), any<Throwable>()) } doAnswer
          { invocation ->
            warnings.add(invocation.getArgument(0))
            Unit
          }
      }
    testResultsDir = temporaryFolder.newFolder("testResults")
    testReportDir = temporaryFolder.newFolder("testReport")
    task.rootProjectName.set("MyProject")
    task.rootProjectDir.set(project.rootDir)
    task.testResults.from(testResultsDir)
    task.testReport.set(testReportDir)
  }

  @Test
  fun doTaskAction_failingTest_throwsVerificationExceptionAfterWritingReport() {
    writeTestResults(failingTest = true)

    val exception = assertFailsWith<VerificationException> { task.runTaskAction() }

    assertThat(exception.message).startsWith("There were failing tests. See the report at: ")
    assertThat(exception.message).contains("index.html")
    assertThat(testReportDir.resolve("index.html")).exists()
    assertThat(testReportDir.resolve("data.js")).exists()
  }

  @Test
  fun doTaskAction_passingTests_succeeds() {
    writeTestResults(failingTest = false)

    task.runTaskAction()

    assertThat(testReportDir.resolve("index.html")).exists()
    assertThat(testReportDir.resolve("data.js")).exists()
  }

  @Test
  fun doTaskAction_markdownReportEnabled_writesReportMd() {
    writeTestResults(failingTest = false)
    task.markdownReportEnabled.set(true)

    task.runTaskAction()

    assertThat(testReportDir.resolve("report.md")).exists()
    assertThat(testReportDir.resolve("report.md").readText()).contains("# Test report: MyProject")
  }

  @Test
  fun doTaskAction_failingTestWithMarkdownReport_writesReportMdBeforeFailing() {
    writeTestResults(failingTest = true)
    task.markdownReportEnabled.set(true)

    val exception = assertFailsWith<VerificationException> { task.runTaskAction() }

    assertThat(testReportDir.resolve("report.md").readText()).contains("### :app > com.example.app.ExampleTest > testOther")
    // The failure message is the last thing the build prints, so it also points to report.md.
    assertThat(exception.message).startsWith("There were failing tests. See the report at: ")
    assertThat(exception.message!!.lines().last()).startsWith("Markdown version: ")
    assertThat(exception.message!!.lines().last()).endsWith("report.md")
  }

  @Test
  fun doTaskAction_failingTestWithoutMarkdownReport_doesNotMentionReportMd() {
    writeTestResults(failingTest = true)
    task.markdownReportEnabled.set(false)

    val exception = assertFailsWith<VerificationException> { task.runTaskAction() }

    assertThat(exception.message).doesNotContain("report.md")
  }

  @Test
  fun doTaskAction_markdownReportDisabled_doesNotWriteReportMd() {
    writeTestResults(failingTest = false)
    task.markdownReportEnabled.set(false)

    task.runTaskAction()

    assertThat(testReportDir.resolve("report.md")).doesNotExist()
  }

  @Test
  fun doTaskAction_sameVariantJacocoVersionMismatch_warnsAndSkipsVariantCoverage() {
    writeTestResults(failingTest = false)
    val classesDir = temporaryFolder.newFolder("classes")
    val coverageMetaFile =
      temporaryFolder.newFile("coverage-metadata.txt").apply {
        writeText("modulePath=:app\ntestedVariantName=debug\n")
      }
    task.addLocalCoverageVariant(
      task.project.provider { task.project.layout.projectDirectory.dir(classesDir.absolutePath) },
      task.project.provider { task.project.layout.projectDirectory.file(coverageMetaFile.absolutePath) },
    )

    val unitCovDir =
      temporaryFolder.newFolder("unitCov").apply {
        resolve("metadata.txt")
          .writeText("modulePath=:app\ntestedVariantName=debug\ntestSuiteName=UnitTest\ntestTarget=host\njacocoVersion=0.8.14")
        resolve("testDebugUnitTest.exec").writeBytes(byteArrayOf(1, 2, 3))
      }
    val androidCovDir =
      temporaryFolder.newFolder("androidCov").apply {
        resolve("metadata.txt")
          .writeText("modulePath=:app\ntestedVariantName=debug\ntestSuiteName=androidTest\ntestTarget=connected\njacocoVersion=0.8.16")
        resolve("coverage.ec").writeBytes(byteArrayOf(4, 5, 6))
      }
    val coverageHtmlDir = temporaryFolder.newFolder("coverageHtml")
    task.coverageData.from(unitCovDir, androidCovDir)
    task.coverageHtmlReportDir.set(coverageHtmlDir)

    task.runTaskAction()

    val warningText = warnings.joinToString("\n")
    assertThat(warningText)
      .contains("Cannot generate coverage report for :app (variant 'debug'). Please ensure a single Jacoco version is configured.")
    assertThat(testReportDir.resolve("index.html")).exists()
    assertThat(coverageHtmlDir.resolve("index.html")).doesNotExist()
  }

  @Test
  fun doTaskAction_missingJacocoVersionInMetadata_warnsAndSkipsVariantCoverage() {
    writeTestResults(failingTest = false)
    val classesDir = temporaryFolder.newFolder("classesMissing")
    val coverageMetaFile =
      temporaryFolder.newFile("coverage-metadata-missing.txt").apply {
        writeText("modulePath=:app\ntestedVariantName=debug\n")
      }
    task.addLocalCoverageVariant(
      task.project.provider { task.project.layout.projectDirectory.dir(classesDir.absolutePath) },
      task.project.provider { task.project.layout.projectDirectory.file(coverageMetaFile.absolutePath) },
    )

    val mixedSuiteCovDir =
      temporaryFolder.newFolder("mixedCov").apply {
        resolve("metadata.txt").writeText("modulePath=:app\ntestedVariantName=debug\ntestSuiteName=mixedSuite\ntestTarget=t1")
        resolve("test.exec").writeBytes(byteArrayOf(1, 2, 3))
      }
    val coverageHtmlDir = temporaryFolder.newFolder("coverageHtmlMissing")
    task.coverageData.from(mixedSuiteCovDir)
    task.coverageHtmlReportDir.set(coverageHtmlDir)

    task.runTaskAction()

    val warningText = warnings.joinToString("\n")
    assertThat(warningText)
      .contains("Cannot generate coverage report for :app (variant 'debug'). Please ensure a single Jacoco version is configured.")
    assertThat(coverageHtmlDir.resolve("index.html")).doesNotExist()
  }

  @Test
  fun doTaskAction_missingJacocoClasspathForVersion_warnsAndSkipsVariantCoverage() {
    writeTestResults(failingTest = false)
    val classesDir = temporaryFolder.newFolder("classesNoCp")
    val coverageMetaFile =
      temporaryFolder.newFile("coverage-metadata-nocp.txt").apply {
        writeText("modulePath=:app\ntestedVariantName=debug\n")
      }
    task.addLocalCoverageVariant(
      task.project.provider { task.project.layout.projectDirectory.dir(classesDir.absolutePath) },
      task.project.provider { task.project.layout.projectDirectory.file(coverageMetaFile.absolutePath) },
    )

    val unitCovDir =
      temporaryFolder.newFolder("unitCovNoCp").apply {
        resolve("metadata.txt")
          .writeText("modulePath=:app\ntestedVariantName=debug\ntestSuiteName=UnitTest\ntestTarget=host\njacocoVersion=0.8.14")
        resolve("testDebugUnitTest.exec").writeBytes(byteArrayOf(1, 2, 3))
      }
    val coverageHtmlDir = temporaryFolder.newFolder("coverageHtmlNoCp")
    task.coverageData.from(unitCovDir)
    task.coverageHtmlReportDir.set(coverageHtmlDir)

    task.runTaskAction()

    val warningText = warnings.joinToString("\n")
    assertThat(warningText)
      .contains("Cannot generate coverage report for :app (variant 'debug'): JaCoCo Ant classpath for version '0.8.14' was not resolved.")
    assertThat(coverageHtmlDir.resolve("index.html")).doesNotExist()
  }

  @Test
  fun variantCoverageXmlWorkAction_generatesPerSuiteAndAggregatedXmlWithMetadata() {
    val classDir = temporaryFolder.newFolder("workerClasses")
    val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
    writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "com/example/app/Foo", null, "java/lang/Object", null)
    writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).apply {
      visitCode()
      visitVarInsn(Opcodes.ALOAD, 0)
      visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
      visitInsn(Opcodes.RETURN)
      visitMaxs(0, 0)
      visitEnd()
    }
    writer.visitEnd()
    File(classDir, "com/example/app/Foo.class").apply { parentFile.mkdirs() }.writeBytes(writer.toByteArray())

    val sourceDir = temporaryFolder.newFolder("workerSrc")
    File(sourceDir, "com/example/app/Foo.kt").apply { parentFile.mkdirs() }.writeText("package com.example.app\nclass Foo")

    val suiteDir = temporaryFolder.newFolder("workerSuiteDir")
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
                    .addLines(LineMetadata.newBuilder().setLineNumber(2).setInstructionCount(2))
                )
            )
            .build()
        )
        .build()
    File(suiteDir, "coverage_metadata.pb").outputStream().use { metadata.writeTo(it) }
    val hits = CoverageHits.newBuilder().setVersion(1).setHitMask(ByteString.copyFrom(BitSet().apply { set(0) }.toByteArray())).build()
    File(suiteDir, "coverage_hits.pb").outputStream().use { hits.writeTo(it) }

    val xmlOutDir = temporaryFolder.newFolder("workerXmlOut")
    val action =
      object : TestReportTask.VariantCoverageXmlWorkAction() {
        override fun getParameters(): TestReportTask.VariantCoverageWorkParameters =
          object : TestReportTask.VariantCoverageWorkParameters {
            override val reportOutputDir = project.objects.directoryProperty().apply { set(xmlOutDir) }
            override val modulePath = project.objects.property(String::class.java).apply { set(":app") }
            override val variantName = project.objects.property(String::class.java).apply { set("debug") }
            override val classFolders = project.files(classDir)
            override val sourceFolders = project.files(sourceDir)
            override val relativeSourceFolders =
              project.objects.listProperty(String::class.java).apply { set(listOf("app/src/main/kotlin")) }
            override val coverageDirSuiteNames = project.objects.listProperty(String::class.java).apply { set(listOf("androidTest")) }
            override val coverageDirPaths = project.objects.listProperty(String::class.java).apply { set(listOf(suiteDir.absolutePath)) }
          }
      }

    action.execute()

    val androidTestXml = xmlOutDir.resolve("debugAppAndroidTestXmlReport.xml")
    val aggregatedXml = xmlOutDir.resolve("debugAppAggregatedXmlReport.xml")
    assertThat(androidTestXml).exists()
    assertThat(aggregatedXml).exists()
    val androidXmlText = androidTestXml.readText()
    assertThat(androidXmlText).contains("name=\"modulePath\" value=\":app\"")
    assertThat(androidXmlText).contains("name=\"testedVariantName\" value=\"debug\"")
    assertThat(androidXmlText).contains("name=\"testSuiteName\" value=\"androidTest\"")
    assertThat(androidXmlText).contains("path=\"app/src/main/kotlin\"")
    assertThat(aggregatedXml.readText()).contains("name=\"testSuiteName\" value=\"Aggregated\"")
  }

  @Test
  fun doTaskAction_failingTestAndJacocoMismatch_throwsVerificationExceptionAndWarns() {
    writeTestResults(failingTest = true)
    val classesDir = temporaryFolder.newFolder("classesFailMismatch")
    val coverageMetaFile =
      temporaryFolder.newFile("coverage-metadata-fail-mismatch.txt").apply {
        writeText("modulePath=:app\ntestedVariantName=debug\n")
      }
    task.addLocalCoverageVariant(
      task.project.provider { task.project.layout.projectDirectory.dir(classesDir.absolutePath) },
      task.project.provider { task.project.layout.projectDirectory.file(coverageMetaFile.absolutePath) },
    )
    val unitCovDir =
      temporaryFolder.newFolder("unitCovFailMismatch").apply {
        resolve("metadata.txt")
          .writeText("modulePath=:app\ntestedVariantName=debug\ntestSuiteName=UnitTest\ntestTarget=host\njacocoVersion=0.8.14")
        resolve("testDebugUnitTest.exec").writeBytes(byteArrayOf(1, 2, 3))
      }
    val androidCovDir =
      temporaryFolder.newFolder("androidCovFailMismatch").apply {
        resolve("metadata.txt")
          .writeText("modulePath=:app\ntestedVariantName=debug\ntestSuiteName=androidTest\ntestTarget=connected\njacocoVersion=0.8.16")
        resolve("coverage.ec").writeBytes(byteArrayOf(4, 5, 6))
      }
    task.coverageData.from(unitCovDir, androidCovDir)
    task.coverageHtmlReportDir.set(temporaryFolder.newFolder("coverageHtmlFailMismatch"))

    val exception = assertFailsWith<VerificationException> { task.runTaskAction() }

    assertThat(exception.message).startsWith("There were failing tests. See the report at: ")
    assertThat(warnings.joinToString("\n"))
      .contains("Cannot generate coverage report for :app (variant 'debug'). Please ensure a single Jacoco version is configured.")
  }

  @Test
  fun variantCoverageXmlWorkAction_corruptedJacocoExec_preservesHealthySiblingSuiteAndAggregatedXml() {
    val classDir = temporaryFolder.newFolder("corruptSiblingClasses")
    val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
    writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "com/example/app/Foo", null, "java/lang/Object", null)
    writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).apply {
      visitCode()
      visitVarInsn(Opcodes.ALOAD, 0)
      visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
      visitInsn(Opcodes.RETURN)
      visitMaxs(0, 0)
      visitEnd()
    }
    writer.visitEnd()
    File(classDir, "com/example/app/Foo.class").apply { parentFile.mkdirs() }.writeBytes(writer.toByteArray())

    val sourceDir = temporaryFolder.newFolder("corruptSiblingSrc")
    File(sourceDir, "com/example/app/Foo.kt").apply { parentFile.mkdirs() }.writeText("package com.example.app\nclass Foo")

    val corruptExec = temporaryFolder.newFolder("corruptSuiteDir").resolve("bad.exec").apply { writeText("CORRUPTED") }
    val healthySuiteDir = temporaryFolder.newFolder("healthySiblingSuiteDir")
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
                    .addLines(LineMetadata.newBuilder().setLineNumber(2).setInstructionCount(2))
                )
            )
            .build()
        )
        .build()
    File(healthySuiteDir, "coverage_metadata.pb").outputStream().use { metadata.writeTo(it) }
    val hits = CoverageHits.newBuilder().setVersion(1).setHitMask(ByteString.copyFrom(BitSet().apply { set(0) }.toByteArray())).build()
    File(healthySuiteDir, "coverage_hits.pb").outputStream().use { hits.writeTo(it) }

    val xmlOutDir = temporaryFolder.newFolder("corruptXmlOut")
    val action =
      object : TestReportTask.VariantCoverageXmlWorkAction() {
        override fun getParameters(): TestReportTask.VariantCoverageWorkParameters =
          object : TestReportTask.VariantCoverageWorkParameters {
            override val reportOutputDir = project.objects.directoryProperty().apply { set(xmlOutDir) }
            override val modulePath = project.objects.property(String::class.java).apply { set(":app") }
            override val variantName = project.objects.property(String::class.java).apply { set("debug") }
            override val classFolders = project.files(classDir)
            override val sourceFolders = project.files(sourceDir)
            override val relativeSourceFolders =
              project.objects.listProperty(String::class.java).apply { set(listOf("app/src/main/kotlin")) }
            override val coverageDirSuiteNames =
              project.objects.listProperty(String::class.java).apply { set(listOf("UnitTest", "androidTest")) }
            override val coverageDirPaths =
              project.objects.listProperty(String::class.java).apply {
                set(listOf(corruptExec.parentFile.absolutePath, healthySuiteDir.absolutePath))
              }
          }
      }

    action.execute()

    // Upstream corrupted input must not be deleted (read-only validation), and healthy sibling + Aggregated XMLs must still succeed.
    assertThat(corruptExec).exists()
    assertThat(xmlOutDir.resolve("debugAppUnitTestXmlReport.xml")).doesNotExist()
    assertThat(xmlOutDir.resolve("debugAppAndroidTestXmlReport.xml")).exists()
    assertThat(xmlOutDir.resolve("debugAppAggregatedXmlReport.xml")).exists()
  }

  @Test
  fun variantCoverageXmlWorkAction_headerValidStreamCorruptJacocoExec_preservesHealthyJacocoSiblingAndAggregatedXml() {
    val classDir = temporaryFolder.newFolder("streamCorruptClasses")
    val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
    writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "com/example/app/Foo", null, "java/lang/Object", null)
    writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).apply {
      visitCode()
      visitVarInsn(Opcodes.ALOAD, 0)
      visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
      visitInsn(Opcodes.RETURN)
      visitMaxs(0, 0)
      visitEnd()
    }
    writer.visitEnd()
    File(classDir, "com/example/app/Foo.class").apply { parentFile.mkdirs() }.writeBytes(writer.toByteArray())

    val sourceDir = temporaryFolder.newFolder("streamCorruptSrc")
    File(sourceDir, "com/example/app/Foo.kt").apply { parentFile.mkdirs() }.writeText("package com.example.app\nclass Foo")

    val corruptExec =
      temporaryFolder.newFolder("streamCorruptSuiteDir").resolve("corrupt.exec").apply {
        outputStream().use { out ->
          ExecutionDataWriter(out).flush()
          out.write(0xFF)
        }
      }
    val healthyExec =
      temporaryFolder.newFolder("healthyJacocoSuiteDir").resolve("good.exec").apply {
        outputStream().use { ExecutionDataWriter(it).flush() }
      }

    val xmlOutDir = temporaryFolder.newFolder("streamCorruptXmlOut")
    val action =
      object : TestReportTask.VariantCoverageXmlWorkAction() {
        override fun getParameters(): TestReportTask.VariantCoverageWorkParameters =
          object : TestReportTask.VariantCoverageWorkParameters {
            override val reportOutputDir = project.objects.directoryProperty().apply { set(xmlOutDir) }
            override val modulePath = project.objects.property(String::class.java).apply { set(":app") }
            override val variantName = project.objects.property(String::class.java).apply { set("debug") }
            override val classFolders = project.files(classDir)
            override val sourceFolders = project.files(sourceDir)
            override val relativeSourceFolders =
              project.objects.listProperty(String::class.java).apply { set(listOf("app/src/main/kotlin")) }
            override val coverageDirSuiteNames =
              project.objects.listProperty(String::class.java).apply { set(listOf("UnitTest", "hostSuite")) }
            override val coverageDirPaths =
              project.objects.listProperty(String::class.java).apply {
                set(listOf(corruptExec.parentFile.absolutePath, healthyExec.parentFile.absolutePath))
              }
          }
      }

    action.execute()

    assertThat(corruptExec).exists()
    assertThat(xmlOutDir.resolve("debugAppUnitTestXmlReport.xml")).doesNotExist()
    val hostSuiteXml = xmlOutDir.resolve("debugAppHostSuiteXmlReport.xml")
    val aggregatedXml = xmlOutDir.resolve("debugAppAggregatedXmlReport.xml")
    assertThat(hostSuiteXml).exists()
    assertThat(aggregatedXml).exists()
    assertThat(aggregatedXml.readText()).contains("name=\"com/example/app/Foo\"")
  }

  @Test
  fun variantCoverageXmlWorkAction_formatProjectName() {
    assertThat(VariantCoverageXmlWorkAction.formatProjectName(":app")).isEqualTo("App")
    assertThat(VariantCoverageXmlWorkAction.formatProjectName(":core:datastore")).isEqualTo("CoreDatastore")
    assertThat(VariantCoverageXmlWorkAction.formatProjectName("app")).isEqualTo("App")
    assertThat(VariantCoverageXmlWorkAction.formatProjectName("")).isEqualTo("")
    assertThat(VariantCoverageXmlWorkAction.formatProjectName(":")).isEqualTo("")
  }

  @Test
  fun variantCoverageXmlWorkAction_injectMetadataInXmlReport() {
    val tempDir = temporaryFolder.newFolder("injectMeta")
    val xmlFile = copyResourceToFolder("jacocoReport/com/android/tools/build/tests/myapplication/report.xml", tempDir)

    val properties =
      mapOf(
        TEST_SUITE_METADATA_MODULE_KEY to ":app",
        TEST_SUITE_METADATA_SUITE_KEY to "UnitTest",
        TEST_SUITE_METADATA_VARIANT_KEY to "debug",
      )
    val sourceFolders = listOf("app/src/main/java", "app/src/main/kotlin")

    VariantCoverageXmlWorkAction.injectMetadataInXmlReport(xmlFile, properties, sourceFolders)

    assertThat(xmlFile).exists()

    val docFactory = DocumentBuilderFactory.newInstance()
    docFactory.isValidating = false
    docFactory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
    docFactory.isIgnoringElementContentWhitespace = true
    val document: Document = docFactory.newDocumentBuilder().parse(xmlFile)

    val propertiesNode = document.getElementsByTagName("properties").item(0) as Element
    val propertyElements = propertiesNode.childNodes
    assertThat(propertyElements.length).isEqualTo(3)
    for (i in 0 until propertyElements.length) {
      val propertyElement = propertyElements.item(i)
      val name = propertyElement.attributes.getNamedItem("name").nodeValue
      val value = propertyElement.attributes.getNamedItem("value").nodeValue
      assertThat(properties).containsEntry(name, value)
    }

    val sourcesNode = document.getElementsByTagName("sources").item(0) as Element
    val fileElements = sourcesNode.childNodes
    assertThat(fileElements.length).isEqualTo(2)
    for (i in 0 until fileElements.length) {
      val path = fileElements.item(i).attributes.getNamedItem("path").nodeValue
      assertThat(sourceFolders).contains(path)
    }
  }

  @Test
  fun variantCoverageXmlWorkAction_handlesSuiteXmlFileNameCollisions() {
    val reportOutputDir = temporaryFolder.newFolder("name_collisions_out")
    // Distinct suite keys that capitalize to the same base file name ("MySuite"), plus a suite colliding with "Aggregated".
    val lowerSuiteDir = temporaryFolder.newFolder("lower_suite").apply { File(this, "a.exec").writeText("") }
    val upperSuiteDir = temporaryFolder.newFolder("upper_suite").apply { File(this, "b.exec").writeText("") }
    val aggregatedSuiteDir = temporaryFolder.newFolder("aggregated_suite").apply { File(this, "c.exec").writeText("") }

    variantCoverageWorker(
        reportOutputDir,
        suiteDirs = listOf("mySuite" to lowerSuiteDir, "MySuite" to upperSuiteDir, "aggregated" to aggregatedSuiteDir),
      )
      .execute()

    assertThat(reportOutputDir.list()?.toList())
      .containsExactly(
        "debugAppMySuiteXmlReport.xml",
        "debugAppMySuiteXmlReport_1.xml",
        "debugAppAggregatedXmlReport.xml",
        "debugAppAggregatedXmlReport_1.xml",
      )
    assertThat(readReportProperties(File(reportOutputDir, "debugAppMySuiteXmlReport.xml")))
      .containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "mySuite")
    assertThat(readReportProperties(File(reportOutputDir, "debugAppMySuiteXmlReport_1.xml")))
      .containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "MySuite")
    assertThat(readReportProperties(File(reportOutputDir, "debugAppAggregatedXmlReport.xml")))
      .containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "aggregated")
    assertThat(readReportProperties(File(reportOutputDir, "debugAppAggregatedXmlReport_1.xml")))
      .containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "Aggregated")
  }

  @Test
  fun variantCoverageXmlWorkAction_reportsOnDeviceCoverageOfConnectedTests() {
    val reportOutputDir = temporaryFolder.newFolder("on_device_connected_out")
    val connectedDir = temporaryFolder.newFolder("on_device_connected")
    writeOnDeviceCoverage(File(connectedDir, "device-1/coverage_data"))

    variantCoverageWorker(reportOutputDir, suiteDirs = listOf(CONNECTED_TEST_TEST_SUITE_NAME to connectedDir)).execute()

    val xmlReport = File(reportOutputDir, "debugAppAndroidTestXmlReport.xml")
    assertThat(xmlReport).exists()
    assertThat(readReportProperties(xmlReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, CONNECTED_TEST_TEST_SUITE_NAME)
    assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Foo\"")
    // The test class has no source in the tested variant, so it isn't part of the report.
    assertThat(xmlReport.readText()).doesNotContain("FooTest")
  }

  @Test
  fun variantCoverageXmlWorkAction_reportsOnDeviceCoverageOfTestSuites() {
    val reportOutputDir = temporaryFolder.newFolder("on_device_suite_out")
    val suiteDir = temporaryFolder.newFolder("on_device_suite")
    writeOnDeviceCoverage(File(suiteDir, "coverage_data"))

    variantCoverageWorker(reportOutputDir, suiteDirs = listOf("mySuite" to suiteDir)).execute()

    val xmlReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    assertThat(xmlReport).exists()
    assertThat(readReportProperties(xmlReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "mySuite")
    assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Foo\"")
  }

  @Test
  fun variantCoverageXmlWorkAction_unreadableOnDeviceCoverageDoesNotStopOtherReports() {
    val reportOutputDir = temporaryFolder.newFolder("unreadable_on_device_out")
    val connectedDir = temporaryFolder.newFolder("unreadable_connected")
    val connectedRunDir = File(connectedDir, "device-1/coverage_data").apply { mkdirs() }
    File(connectedRunDir, "coverage_metadata.pb").writeText("not a proto")
    File(connectedRunDir, "coverage_hits.pb").writeText("not a proto")
    val suiteDir = temporaryFolder.newFolder("healthy_on_device_suite")
    writeOnDeviceCoverage(File(suiteDir, "coverage_data"))

    variantCoverageWorker(
        reportOutputDir,
        suiteDirs = listOf(CONNECTED_TEST_TEST_SUITE_NAME to connectedDir, "mySuite" to suiteDir),
      )
      .execute()

    assertThat(File(reportOutputDir, "debugAppAndroidTestXmlReport.xml")).doesNotExist()
    assertThat(File(reportOutputDir, "debugAppMySuiteXmlReport.xml")).exists()
    assertThat(File(reportOutputDir, "debugAppAggregatedXmlReport.xml")).exists()
  }

  @Test
  fun variantCoverageXmlWorkAction_aggregatedReportIncludesOnDeviceCoverage() {
    val reportOutputDir = temporaryFolder.newFolder("agg_includes_on_device_out")
    val unitTestDir = temporaryFolder.newFolder("unit_test_dir").apply { File(this, "test.exec").writeText("") }
    val connectedDir = temporaryFolder.newFolder("connected_dir")
    writeOnDeviceCoverage(File(connectedDir, "device-1/coverage_data"))

    variantCoverageWorker(
        reportOutputDir,
        suiteDirs = listOf("UnitTest" to unitTestDir, CONNECTED_TEST_TEST_SUITE_NAME to connectedDir),
      )
      .execute()

    val xmlReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(xmlReport).exists()
    assertThat(readReportProperties(xmlReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "Aggregated")
    assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Foo\"")
  }

  @Test
  fun variantCoverageXmlWorkAction_aggregatedReportWithOnlyOnDeviceCoverage() {
    val reportOutputDir = temporaryFolder.newFolder("agg_only_on_device_out")
    val connectedDir = temporaryFolder.newFolder("only_on_device_connected")
    writeOnDeviceCoverage(File(connectedDir, "device-1/coverage_data"))
    val suiteDir = temporaryFolder.newFolder("only_on_device_suite")
    writeOnDeviceCoverage(File(suiteDir, "coverage_data"))

    variantCoverageWorker(
        reportOutputDir,
        suiteDirs = listOf(CONNECTED_TEST_TEST_SUITE_NAME to connectedDir, "mySuite" to suiteDir),
      )
      .execute()

    val xmlReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(xmlReport).exists()
    assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Foo\"")
  }

  @Test
  fun variantCoverageXmlWorkAction_mergesJacocoAndOnDeviceCoverageOfTestSuite() {
    val reportOutputDir = temporaryFolder.newFolder("merge_jacoco_on_device_out")
    val suiteDir = temporaryFolder.newFolder("mixed_suite_coverage")
    File(suiteDir, "testDebugMySuiteT1TestSuite.exec").writeText("")
    writeOnDeviceCoverage(File(suiteDir, "device-1/coverage_data"))
    writeOnDeviceCoverage(
      File(suiteDir, "device-2/coverage_data"),
      onDeviceClass(className = "Lcom/example/app/Qux;", sourceFile = "Qux.kt", methodName = "qux", blockId = 2, line = 3),
    )
    File(temporaryFolder.root, "src/main/kotlin/com/example/app/Qux.kt").apply { parentFile.mkdirs() }.writeText("package com.example.app")
    val classFolder = temporaryFolder.newFolder("merge_classes")
    writeClass(classFolder, "com/example/app/Bar")

    variantCoverageWorker(reportOutputDir, suiteDirs = listOf("mySuite" to suiteDir), classFolders = listOf(classFolder)).execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    assertThat(readReportProperties(suiteReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "mySuite")
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Bar\"")
      assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Foo\"")
      assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Qux\"")
    }
  }

  @Test
  fun variantCoverageXmlWorkAction_reportsClassesThatTheTestedVariantCompilesWithoutASource() {
    val reportOutputDir = temporaryFolder.newFolder("no_source_class_out")
    val connectedDir = temporaryFolder.newFolder("no_source_connected")
    val component = "com/example/app/DaggerApp_HiltComponents_SingletonC"
    writeOnDeviceCoverage(
      File(connectedDir, "device-1/coverage_data"),
      onDeviceClass(
        className = "L$component;",
        sourceFile = "DaggerApp_HiltComponents_SingletonC.java",
        methodName = "builder",
        blockId = 2,
        line = 5,
      ),
    )
    val classFolder = temporaryFolder.newFolder("no_source_classes")
    File(classFolder, "$component.class").apply { parentFile.mkdirs() }.writeText("")

    variantCoverageWorker(
        reportOutputDir,
        suiteDirs = listOf(CONNECTED_TEST_TEST_SUITE_NAME to connectedDir),
        classFolders = listOf(classFolder),
      )
      .execute()

    val xmlReport = File(reportOutputDir, "debugAppAndroidTestXmlReport.xml").readText()
    assertThat(xmlReport).contains("<class name=\"$component\"")
    assertThat(xmlReport).doesNotContain("FooTest")
  }

  @Test
  fun variantCoverageXmlWorkAction_unionsJacocoCoverageOfTheTargetsOfATestSuite() {
    val classFolder = temporaryFolder.newFolder("jacoco_targets_classes")
    val target1Dir = temporaryFolder.newFolder("suite_t1")
    val target2Dir = temporaryFolder.newFolder("suite_t2")
    val bothTargetsDir = temporaryFolder.newFolder("suite_both")
    writeJacocoCoverage(File(target1Dir, "t1.exec"), classFolder) { it.methodA(true) }
    writeJacocoCoverage(File(target2Dir, "t2.exec"), classFolder) {
      it.methodA(false)
      it.methodB(true)
    }
    writeJacocoCoverage(File(bothTargetsDir, "both.exec"), classFolder) {
      it.methodA(true)
      it.methodA(false)
      it.methodB(true)
    }
    fun suiteCounters(folderName: String, vararg targetDirs: File): Map<String, Pair<Int, Int>> {
      val reportOutputDir = temporaryFolder.newFolder(folderName)
      variantCoverageWorker(reportOutputDir, suiteDirs = targetDirs.map { "mySuite" to it }, classFolders = listOf(classFolder)).execute()
      return readCounters(File(reportOutputDir, "debugAppMySuiteXmlReport.xml"))
    }
    val target1Counters = suiteCounters("out_t1", target1Dir)
    val target2Counters = suiteCounters("out_t2", target2Dir)
    val bothTargetsCounters = suiteCounters("out_both", bothTargetsDir)

    val reportOutputDir = temporaryFolder.newFolder("jacoco_targets_out")
    variantCoverageWorker(
        reportOutputDir,
        suiteDirs = listOf("mySuite" to target1Dir, "mySuite" to target2Dir),
        classFolders = listOf(classFolder),
      )
      .execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    assertThat(readReportProperties(suiteReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "mySuite")
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      val counters = readCounters(xmlReport)
      assertThat(counters).isEqualTo(bothTargetsCounters)
      for (type in listOf("INSTRUCTION", "BRANCH")) {
        assertThat(counters.getValue(type).first).isGreaterThan(target1Counters.getValue(type).first)
        assertThat(counters.getValue(type).first).isGreaterThan(target2Counters.getValue(type).first)
      }
    }
  }

  @Test
  fun variantCoverageXmlWorkAction_unionsConnectedAndManagedDeviceCoverageUnderAndroidTest() {
    val classFolder = temporaryFolder.newFolder("jacoco_gmd_classes")
    val connectedDir = temporaryFolder.newFolder("jacoco_connected")
    val managedDevice1Dir = temporaryFolder.newFolder("device1_coverage")
    val managedDevice2Dir = temporaryFolder.newFolder("device2_coverage")
    writeJacocoCoverage(File(connectedDir, "connected.ec"), classFolder) { it.methodA(true) }
    writeJacocoCoverage(File(managedDevice1Dir, "device1.ec"), classFolder) { it.methodA(false) }
    writeJacocoCoverage(File(managedDevice2Dir, "device2.ec"), classFolder) { it.methodB(true) }

    val expectedUnionDir = temporaryFolder.newFolder("union_expected")
    writeJacocoCoverage(File(expectedUnionDir, "all.ec"), classFolder) {
      it.methodA(true)
      it.methodA(false)
      it.methodB(true)
    }
    val expectedOutputDir = temporaryFolder.newFolder("out_expected")
    variantCoverageWorker(
        expectedOutputDir,
        suiteDirs = listOf(CONNECTED_TEST_TEST_SUITE_NAME to expectedUnionDir),
        classFolders = listOf(classFolder),
      )
      .execute()
    val expectedCounters = readCounters(File(expectedOutputDir, "debugAppAndroidTestXmlReport.xml"))

    val reportOutputDir = temporaryFolder.newFolder("jacoco_gmd_out")
    variantCoverageWorker(
        reportOutputDir,
        suiteDirs =
          listOf(
            CONNECTED_TEST_TEST_SUITE_NAME to connectedDir,
            CONNECTED_TEST_TEST_SUITE_NAME to managedDevice1Dir,
            CONNECTED_TEST_TEST_SUITE_NAME to managedDevice2Dir,
          ),
        classFolders = listOf(classFolder),
      )
      .execute()

    val androidTestReport = File(reportOutputDir, "debugAppAndroidTestXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(androidTestReport.name, aggregatedReport.name)
    assertThat(readReportProperties(androidTestReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, CONNECTED_TEST_TEST_SUITE_NAME)
    for (xmlReport in listOf(androidTestReport, aggregatedReport)) {
      assertThat(readCounters(xmlReport)).isEqualTo(expectedCounters)
    }
  }

  @Test
  fun variantCoverageXmlWorkAction_unionsJacocoCoverageOfTheDevicesOfATestSuite() {
    val classFolder = temporaryFolder.newFolder("jacoco_devices_classes")
    fun coverageFile(targetDir: File, path: String) = File(targetDir, path).apply { parentFile.mkdirs() }
    val devicesDir = temporaryFolder.newFolder("suite_devices")
    writeJacocoCoverage(coverageFile(devicesDir, "device-1/coverage_data/coverage.ec"), classFolder) { it.methodA(true) }
    writeJacocoCoverage(coverageFile(devicesDir, "device-2/coverage_data/coverage.ec"), classFolder) {
      it.methodA(false)
      it.methodB(true)
    }
    val singleDeviceDir = temporaryFolder.newFolder("suite_single_device")
    writeJacocoCoverage(coverageFile(singleDeviceDir, "coverage_data/coverage.ec"), classFolder) {
      it.methodA(true)
      it.methodA(false)
      it.methodB(true)
    }
    val singleDeviceOutputDir = temporaryFolder.newFolder("out_single_device")
    variantCoverageWorker(singleDeviceOutputDir, suiteDirs = listOf("mySuite" to singleDeviceDir), classFolders = listOf(classFolder))
      .execute()
    val singleDeviceCounters = readCounters(File(singleDeviceOutputDir, "debugAppMySuiteXmlReport.xml"))

    val reportOutputDir = temporaryFolder.newFolder("jacoco_devices_out")
    variantCoverageWorker(reportOutputDir, suiteDirs = listOf("mySuite" to devicesDir), classFolders = listOf(classFolder)).execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    assertThat(singleDeviceCounters.getValue("BRANCH").first).isGreaterThan(0)
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      assertThat(readCounters(xmlReport)).isEqualTo(singleDeviceCounters)
    }
  }

  @Test
  fun variantCoverageXmlWorkAction_unionsOnDeviceCoverageOfTheTargetsOfATestSuite() {
    val reportOutputDir = temporaryFolder.newFolder("on_device_targets_out")
    val target1Dir = temporaryFolder.newFolder("on_device_target1")
    val target2Dir = temporaryFolder.newFolder("on_device_target2")
    writeOnDeviceCoverage(File(target1Dir, "device-1/coverage_data"), listOf(fooWithIf(ifId = 10, thenId = 11, elseId = 12)), setOf(10, 11))
    writeOnDeviceCoverage(File(target2Dir, "device-2/coverage_data"), listOf(fooWithIf(ifId = 3, thenId = 5, elseId = 9)), setOf(3, 9))

    variantCoverageWorker(reportOutputDir, suiteDirs = listOf("mySuite" to target1Dir, "mySuite" to target2Dir)).execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    assertThat(readReportProperties(suiteReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "mySuite")
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      assertCoversBothBranchesOfFoo(xmlReport)
    }
  }

  @Test
  fun variantCoverageXmlWorkAction_unionsOnDeviceCoverageOfTheDevicesOfConnectedTests() {
    val reportOutputDir = temporaryFolder.newFolder("on_device_devices_out")
    val connectedDir = temporaryFolder.newFolder("on_device_multi_device_connected")
    writeOnDeviceCoverage(
      File(connectedDir, "device-1/coverage_data"),
      listOf(fooWithIf(ifId = 10, thenId = 11, elseId = 12)),
      setOf(10, 11),
    )
    writeOnDeviceCoverage(File(connectedDir, "device-2/coverage_data"), listOf(fooWithIf(ifId = 3, thenId = 5, elseId = 9)), setOf(3, 9))

    variantCoverageWorker(reportOutputDir, suiteDirs = listOf(CONNECTED_TEST_TEST_SUITE_NAME to connectedDir)).execute()

    val androidTestReport = File(reportOutputDir, "debugAppAndroidTestXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(androidTestReport.name, aggregatedReport.name)
    assertThat(readReportProperties(androidTestReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, CONNECTED_TEST_TEST_SUITE_NAME)
    for (xmlReport in listOf(androidTestReport, aggregatedReport)) {
      assertCoversBothBranchesOfFoo(xmlReport)
    }
  }

  @Test
  fun variantCoverageXmlWorkAction_aggregatedReportUnionsOnDeviceCoverageOfTestSuites() {
    val reportOutputDir = temporaryFolder.newFolder("agg_unions_on_device_out")
    val connectedDir = temporaryFolder.newFolder("agg_union_connected")
    val suiteDir = temporaryFolder.newFolder("agg_union_suite")
    writeOnDeviceCoverage(
      File(connectedDir, "device-1/coverage_data"),
      listOf(fooWithIf(ifId = 10, thenId = 11, elseId = 12)),
      setOf(10, 11),
    )
    writeOnDeviceCoverage(File(suiteDir, "coverage_data"), listOf(fooWithIf(ifId = 3, thenId = 5, elseId = 9)), setOf(3, 9))

    variantCoverageWorker(
        reportOutputDir,
        suiteDirs = listOf(CONNECTED_TEST_TEST_SUITE_NAME to connectedDir, "mySuite" to suiteDir),
      )
      .execute()

    for (suiteReportName in listOf("debugAppAndroidTestXmlReport.xml", "debugAppMySuiteXmlReport.xml")) {
      val counters = readCounters(File(reportOutputDir, suiteReportName))
      assertThat(counters["INSTRUCTION"]).isEqualTo(6 to 4)
      assertThat(counters["BRANCH"]).isEqualTo(1 to 1)
    }
    assertCoversBothBranchesOfFoo(File(reportOutputDir, "debugAppAggregatedXmlReport.xml"))
  }

  @Test
  fun variantCoverageXmlWorkAction_mergesJacocoAndOnDeviceCoverageOfTheTargetsOfATestSuite() {
    val reportOutputDir = temporaryFolder.newFolder("merge_targets_out")
    val classFolder = temporaryFolder.newFolder("merge_targets_classes")
    val hostTargetDir = temporaryFolder.newFolder("suite_host_target")
    val deviceTargetDir = temporaryFolder.newFolder("suite_device_target")
    writeJacocoCoverage(File(hostTargetDir, "testDebugMySuiteHostTestSuite.exec"), classFolder) { it.methodA(true) }
    writeOnDeviceCoverage(File(deviceTargetDir, "device-1/coverage_data"), listOf(fooWithIf(ifId = 0, thenId = 1, elseId = 2)), setOf(0, 1))

    val hostOnlyOutputDir = temporaryFolder.newFolder("out_host")
    variantCoverageWorker(hostOnlyOutputDir, suiteDirs = listOf("mySuite" to hostTargetDir), classFolders = listOf(classFolder)).execute()
    val sampleClass = MultiTargetSample::class.java.name.replace('.', '/')
    val hostCounters = readCounters(File(hostOnlyOutputDir, "debugAppMySuiteXmlReport.xml"), className = sampleClass)

    variantCoverageWorker(
        reportOutputDir,
        suiteDirs = listOf("mySuite" to hostTargetDir, "mySuite" to deviceTargetDir),
        classFolders = listOf(classFolder),
      )
      .execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    assertThat(readReportProperties(suiteReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "mySuite")
    assertThat(hostCounters.getValue("INSTRUCTION").first).isGreaterThan(0)
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      val sampleCounters = readCounters(xmlReport, className = sampleClass)
      for (type in listOf("INSTRUCTION", "BRANCH")) {
        assertThat(sampleCounters[type]).isEqualTo(hostCounters.getValue(type))
      }
      val fooCounters = readCounters(xmlReport, className = "com/example/app/Foo")
      assertThat(fooCounters["INSTRUCTION"]).isEqualTo(6 to 4)
      assertThat(fooCounters["BRANCH"]).isEqualTo(1 to 1)
    }
  }

  @Test
  fun variantCoverageXmlWorkAction_targetWithoutCoverageDataIsLeftOutOfTheTestSuiteReport() {
    val reportOutputDir = temporaryFolder.newFolder("empty_target_out")
    val emptyTargetDir = temporaryFolder.newFolder("suite_empty_target")
    val targetDir = temporaryFolder.newFolder("suite_non_empty_target")
    writeOnDeviceCoverage(File(targetDir, "device-1/coverage_data"))

    variantCoverageWorker(reportOutputDir, suiteDirs = listOf("mySuite" to emptyTargetDir, "mySuite" to targetDir)).execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, "debugAppAggregatedXmlReport.xml")
    assertThat(suiteReport.readText()).contains("<class name=\"com/example/app/Foo\"")
  }

  @Test
  fun variantCoverageXmlWorkAction_unreadableOnDeviceRunIsLeftOutOfTheTestSuiteReport() {
    val reportOutputDir = temporaryFolder.newFolder("unreadable_run_out")
    val unreadableTargetDir = temporaryFolder.newFolder("suite_unreadable_target")
    val unreadableRunDir = File(unreadableTargetDir, "device-1/coverage_data").apply { mkdirs() }
    File(unreadableRunDir, "coverage_metadata.pb").writeText("not a proto")
    File(unreadableRunDir, "coverage_hits.pb").writeText("not a proto")
    val targetDir = temporaryFolder.newFolder("suite_readable_target")
    writeOnDeviceCoverage(File(targetDir, "device-2/coverage_data"))

    variantCoverageWorker(reportOutputDir, suiteDirs = listOf("mySuite" to unreadableTargetDir, "mySuite" to targetDir)).execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Foo\"")
    }
  }

  @Test
  fun variantCoverageXmlWorkAction_testSuiteKeepsItsJacocoReportWhenItsOnDeviceCoverageFails() {
    val reportOutputDir = temporaryFolder.newFolder("keeps_jacoco_out")
    val suiteDir = temporaryFolder.newFolder("keeps_jacoco_suite")
    File(suiteDir, "testDebugMySuiteT1TestSuite.exec").writeText("")
    val classFolder = temporaryFolder.newFolder("keeps_jacoco_classes")
    writeClass(classFolder, "com/example/app/Bar")
    // The run can be read, but the hits can't have the id of its block, so its report can't be generated.
    val invalidClass = onDeviceClass(className = "Lcom/example/app/Foo;", sourceFile = "Foo.kt", methodName = "bar", blockId = -1, line = 3)
    writeOnDeviceCoverage(File(suiteDir, "device-1/coverage_data"), listOf(invalidClass), emptySet())

    variantCoverageWorker(reportOutputDir, suiteDirs = listOf("mySuite" to suiteDir), classFolders = listOf(classFolder)).execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    assertThat(readReportProperties(suiteReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "mySuite")
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Bar\"")
      assertThat(xmlReport.readText()).doesNotContain("<class name=\"com/example/app/Foo\"")
    }
  }

  @Test
  fun variantCoverageXmlWorkAction_onDeviceCoverageWithoutAReportIsLeftOutOfAggregated() {
    val reportOutputDir = temporaryFolder.newFolder("on_device_without_report_out")
    val connectedDir = temporaryFolder.newFolder("invalid_on_device_connected")
    val invalidClass = onDeviceClass(className = "Lcom/example/app/Foo;", sourceFile = "Foo.kt", methodName = "bar", blockId = -1, line = 3)
    writeOnDeviceCoverage(File(connectedDir, "device-1/coverage_data"), listOf(invalidClass), emptySet())
    val suiteDir = temporaryFolder.newFolder("valid_on_device_suite")
    writeOnDeviceCoverage(File(suiteDir, "device-1/coverage_data"), listOf(fooWithIf(ifId = 0, thenId = 1, elseId = 2)), setOf(0, 1))

    variantCoverageWorker(
        reportOutputDir,
        suiteDirs = listOf(CONNECTED_TEST_TEST_SUITE_NAME to connectedDir, "mySuite" to suiteDir),
      )
      .execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      val counters = readCounters(xmlReport)
      assertThat(counters["INSTRUCTION"]).isEqualTo(6 to 4)
      assertThat(counters["BRANCH"]).isEqualTo(1 to 1)
    }
  }

  interface SampleSubject {
    fun methodA(flag: Boolean): Int

    fun methodB(flag: Boolean): Int
  }

  /** A class with two methods that each have two branches, which [writeJacocoCoverage] runs with JaCoCo's instrumentation. */
  class MultiTargetSample : SampleSubject {
    override fun methodA(flag: Boolean): Int = if (flag) 1 else 2

    override fun methodB(flag: Boolean): Int = if (flag) 3 else 4
  }

  private fun variantCoverageWorker(
    reportOutputDir: File,
    suiteDirs: List<Pair<String, File>>,
    classFolders: List<File> = emptyList(),
    modulePath: String = ":app",
    variantName: String = "debug",
    relativeSourceFolders: List<String> = listOf("app/src/main/kotlin"),
  ): VariantCoverageXmlWorkAction {
    val sourceFolder = File(temporaryFolder.root, "src/main/kotlin")
    File(sourceFolder, "com/example/app/Foo.kt").apply { parentFile.mkdirs() }.writeText("package com.example.app")
    return object : VariantCoverageXmlWorkAction() {
      override fun getParameters(): TestReportTask.VariantCoverageWorkParameters =
        object : TestReportTask.VariantCoverageWorkParameters {
          override val reportOutputDir = project.objects.directoryProperty().apply { set(reportOutputDir) }
          override val modulePath = project.objects.property(String::class.java).apply { set(modulePath) }
          override val variantName = project.objects.property(String::class.java).apply { set(variantName) }
          override val classFolders = project.files(classFolders)
          override val sourceFolders = project.files(sourceFolder)
          override val relativeSourceFolders = project.objects.listProperty(String::class.java).apply { set(relativeSourceFolders) }
          override val coverageDirSuiteNames = project.objects.listProperty(String::class.java).apply { set(suiteDirs.map { it.first }) }
          override val coverageDirPaths =
            project.objects.listProperty(String::class.java).apply { set(suiteDirs.map { it.second.absolutePath }) }
        }
    }
  }

  private fun assertCoversBothBranchesOfFoo(xmlReport: File) {
    for (counters in listOf(readCounters(xmlReport), readCounters(xmlReport, className = "com/example/app/Foo"))) {
      assertThat(counters["INSTRUCTION"]).isEqualTo(10 to 0)
      assertThat(counters["BRANCH"]).isEqualTo(2 to 0)
      assertThat(counters["LINE"]).isEqualTo(3 to 0)
    }
    assertThat(readLines(xmlReport, "Foo.kt")).containsExactly(3, "ci=2 mi=0 cb=2 mb=0", 4, "ci=4 mi=0 cb=0 mb=0", 5, "ci=4 mi=0 cb=0 mb=0")
  }

  private fun writeJacocoCoverage(execFile: File, classFolder: File, action: (SampleSubject) -> Unit) {
    val className = MultiTargetSample::class.java.name
    val classFileName = className.replace('.', '/') + ".class"
    val classBytes = MultiTargetSample::class.java.classLoader.getResourceAsStream(classFileName)!!.use { it.readBytes() }
    File(classFolder, classFileName).apply { parentFile.mkdirs() }.writeBytes(classBytes)

    val runtime = LoggerRuntime()
    val instrumentedBytes = Instrumenter(runtime).instrument(classBytes, className)
    val runtimeData = RuntimeData()
    val executionData = ExecutionDataStore()
    val sessionInfos = SessionInfoStore()
    runtime.startup(runtimeData)
    try {
      val classLoader =
        object : ClassLoader(MultiTargetSample::class.java.classLoader) {
          override fun loadClass(name: String, resolve: Boolean): Class<*> =
            if (name == className) defineClass(name, instrumentedBytes, 0, instrumentedBytes.size) else super.loadClass(name, resolve)
        }
      action(classLoader.loadClass(className).getDeclaredConstructor().newInstance() as SampleSubject)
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

  private fun writeOnDeviceCoverage(runDir: File, classes: List<ClassMetadata>, hitBlockIds: Set<Int>) {
    runDir.mkdirs()
    val metadata = CoverageMetadata.newBuilder().setVersion(1).addAllClasses(classes).build()
    File(runDir, "coverage_metadata.pb").outputStream().use { metadata.writeTo(it) }
    val hitBlocks = BitSet().apply { hitBlockIds.forEach { set(it) } }
    val hits = CoverageHits.newBuilder().setVersion(1).setHitMask(ByteString.copyFrom(hitBlocks.toByteArray())).build()
    File(runDir, "coverage_hits.pb").outputStream().use { hits.writeTo(it) }
  }

  private fun writeOnDeviceCoverage(runDir: File, vararg otherClasses: ClassMetadata) {
    runDir.mkdirs()
    val metadata =
      CoverageMetadata.newBuilder()
        .setVersion(1)
        .addClasses(onDeviceClass(className = "Lcom/example/app/Foo;", sourceFile = "Foo.kt", methodName = "bar", blockId = 0, line = 3))
        .addClasses(
          onDeviceClass(className = "Lcom/example/app/FooTest;", sourceFile = "FooTest.kt", methodName = "testBar", blockId = 1, line = 7)
        )
        .addAllClasses(otherClasses.asList())
        .build()
    File(runDir, "coverage_metadata.pb").outputStream().use { metadata.writeTo(it) }
    val hitBlocks = BitSet().apply { set(0, 2) }
    val hits = CoverageHits.newBuilder().setVersion(1).setHitMask(ByteString.copyFrom(hitBlocks.toByteArray())).build()
    File(runDir, "coverage_hits.pb").outputStream().use { hits.writeTo(it) }
  }

  private fun fooWithIf(ifId: Int, thenId: Int, elseId: Int): ClassMetadata =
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
      .build()

  private fun onDeviceClass(className: String, sourceFile: String, methodName: String, blockId: Int, line: Int): ClassMetadata =
    ClassMetadata.newBuilder()
      .setClassName(className)
      .setSourceFile(sourceFile)
      .addMethods(
        MethodMetadata.newBuilder()
          .setName(methodName)
          .setSignature("()V")
          .addBlocks(
            BlockMetadata.newBuilder()
              .setBlockId(blockId)
              .setBranchCount(1)
              .addLines(LineMetadata.newBuilder().setLineNumber(line).setInstructionCount(2))
          )
      )
      .build()

  private fun writeClass(folder: File, name: String) {
    val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
    writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null)
    writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).apply {
      visitCode()
      visitVarInsn(Opcodes.ALOAD, 0)
      visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
      visitInsn(Opcodes.RETURN)
      visitMaxs(0, 0)
      visitEnd()
    }
    writer.visitEnd()
    File(folder, "$name.class").apply { parentFile.mkdirs() }.writeBytes(writer.toByteArray())
  }

  private fun readCounters(xmlReport: File, className: String? = null): Map<String, Pair<Int, Int>> {
    val root = parseReport(xmlReport)
    val element = if (className == null) root else root.elements("class").single { it.getAttribute("name") == className }
    return (0 until element.childNodes.length)
      .mapNotNull { element.childNodes.item(it) as? Element }
      .filter { it.tagName == "counter" }
      .associate { counter ->
        counter.getAttribute("type") to (counter.getAttribute("covered").toInt() to counter.getAttribute("missed").toInt())
      }
  }

  private fun readLines(xmlReport: File, name: String): Map<Int, String> =
    parseReport(xmlReport)
      .elements("sourcefile")
      .single { it.getAttribute("name") == name }
      .elements("line")
      .associate { line ->
        line.getAttribute("nr").toInt() to listOf("ci", "mi", "cb", "mb").joinToString(" ") { "$it=${line.getAttribute(it)}" }
      }

  private fun parseReport(xmlReport: File): Element {
    val docFactory = DocumentBuilderFactory.newInstance()
    docFactory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
    return docFactory.newDocumentBuilder().parse(xmlReport).documentElement
  }

  private fun Element.elements(tagName: String): List<Element> =
    getElementsByTagName(tagName).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

  private fun readReportProperties(xmlReport: File): Map<String, String> {
    val docFactory = DocumentBuilderFactory.newInstance()
    docFactory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
    val properties = docFactory.newDocumentBuilder().parse(xmlReport).getElementsByTagName("property")
    return (0 until properties.length).associate { index ->
      val property = properties.item(index) as Element
      property.getAttribute("name") to property.getAttribute("value")
    }
  }

  @Throws(IOException::class)
  private fun copyResourceToFolder(fileName: String, folder: File): File {
    val inputStream = javaClass.classLoader.getResourceAsStream(fileName) ?: throw IOException("Resource not found: $fileName")
    val file = File(folder, fileName)
    FileUtils.mkdirs(file.parentFile)
    file.outputStream().use { fileOut -> inputStream.use { it.copyTo(fileOut) } }
    return file
  }

  private fun writeTestResults(failingTest: Boolean) {
    val failure = if (failingTest) """<failure message="assertion failed">stack trace</failure>""" else ""
    testResultsDir
      .resolve("TEST-com.example.app.ExampleTest.xml")
      .writeText(
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <testsuite name="com.example.app.ExampleTest" tests="2" failures="${if (failingTest) 1 else 0}" errors="0" skipped="0" time="0.2">
            <properties>
                <property name="testedVariantName" value="debug"/>
                <property name="modulePath" value=":app"/>
                <property name="testSuiteName" value="UnitTest"/>
            </properties>
            <testcase name="testPass" classname="com.example.app.ExampleTest" time="0.1"/>
            <testcase name="testOther" classname="com.example.app.ExampleTest" time="0.1">$failure</testcase>
        </testsuite>
        """
          .trimIndent()
      )
  }
}
