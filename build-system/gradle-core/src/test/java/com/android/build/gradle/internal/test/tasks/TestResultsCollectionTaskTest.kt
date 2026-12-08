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

import com.android.build.gradle.internal.test.tasks.TestResultsCollectionTask.CodeCoverageCollectionWorkerAction
import com.android.build.gradle.internal.test.tasks.TestResultsCollectionTask.CodeCoverageCollectionWorkerAction.Companion.getTestSuiteCoverageFiles
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.CONNECTED_TEST_TEST_SUITE_NAME
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.TEST_SUITE_METADATA_FILE
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.TEST_SUITE_METADATA_MODULE_KEY
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.TEST_SUITE_METADATA_SUITE_KEY
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.TEST_SUITE_METADATA_TARGET_KEY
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
import org.gradle.api.Project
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
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.w3c.dom.Document
import org.w3c.dom.Element

class TestResultsCollectionTaskTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private lateinit var project: Project
  private lateinit var task: TestableTestResultsCollectionTask
  private lateinit var outputDir: File

  abstract class TestableTestResultsCollectionTask : TestResultsCollectionTask() {
    fun runTaskAction() {
      doTaskAction()
    }
  }

  @Before
  fun setUp() {
    project = ProjectBuilder.builder().withProjectDir(temporaryFolder.newFolder()).build()
    task = project.tasks.register("testTask", TestableTestResultsCollectionTask::class.java).get()
    outputDir = temporaryFolder.newFolder("outputDir")
    task.outputDir.set(outputDir)
  }

  @Test
  fun testDoTaskAction_copiesXmlFiles() {
    val unitTestResultsDir = temporaryFolder.newFolder("unitTestResults")
    val file1 = File(unitTestResultsDir, "TEST-file1.xml").apply { writeText("<testsuite/>") }
    val file2 = File(unitTestResultsDir, "TEST-file2.xml").apply { writeText("<testsuite/>") }
    File(unitTestResultsDir, "not-xml.txt").apply { writeText("hello") }

    task.unitTestResults.set(unitTestResultsDir)

    task.runTaskAction()

    assertThat(outputDir.resolve("TEST-file1.xml")).exists()
    assertThat(outputDir.resolve("TEST-file2.xml")).exists()
    assertThat(outputDir.resolve("not-xml.txt")).doesNotExist()
  }

  @Test
  fun testDoTaskAction_preservesAttachmentsAcrossSuitesAndDependentModules() {
    fun populateSuiteResultsDir(dir: File, hash: String, moduleName: String) {
      File(dir, "TEST-BackupTest_$hash.xml").writeText("<testsuite name=\"$moduleName\"/>")
      File(dir, "not-xml.txt").writeText("ignore-me")
      File(dir, "binary").apply {
        mkdirs()
        File(this, "results.bin").writeText("binary-data")
      }
      val attachmentSlotDir = File(dir, "attachments/$hash/1").apply { mkdirs() }
      File(attachmentSlotDir, "host-log.txt").writeText("host-log-$hash")
    }

    val suiteDir1 = temporaryFolder.newFolder("suiteResults1").also { populateSuiteResultsDir(it, "hash1", ":app-t1") }
    val suiteDir2 = temporaryFolder.newFolder("suiteResults2").also { populateSuiteResultsDir(it, "hash2", ":app-t2") }
    val depModuleDir = temporaryFolder.newFolder("depModuleResults").also { populateSuiteResultsDir(it, "hash3", ":lib") }

    task.testSuiteResults.add(project.objects.directoryProperty().fileValue(suiteDir1).get())
    task.testSuiteResults.add(project.objects.directoryProperty().fileValue(suiteDir2).get())
    task.dependentModuleTestResults.from(depModuleDir)

    task.runTaskAction()

    for ((hash, moduleName) in listOf("hash1" to ":app-t1", "hash2" to ":app-t2", "hash3" to ":lib")) {
      assertThat(outputDir.resolve("TEST-BackupTest_$hash.xml").readText()).isEqualTo("<testsuite name=\"$moduleName\"/>")
      assertThat(outputDir.resolve("attachments/$hash/1/host-log.txt").readText()).isEqualTo("host-log-$hash")
    }

    assertThat(outputDir.resolve("not-xml.txt")).doesNotExist()
    assertThat(outputDir.resolve("binary")).doesNotExist()
  }

  @Test
  fun testGetTestSuiteCoverageFiles() {
    val root = temporaryFolder.newFolder("test_suite_data")
    val subDir = File(root, "coverage_data").apply { mkdirs() }
    val ecFile = File(subDir, "test.ec").apply { createNewFile() }
    val execFile = File(subDir, "test.exec").apply { createNewFile() }
    File(subDir, "metadata.txt").apply { createNewFile() }

    File(root, TEST_SUITE_METADATA_FILE).apply { writeText("$TEST_SUITE_METADATA_SUITE_KEY=my_suite") }

    val result = getTestSuiteCoverageFiles(root)

    assertThat(result).isNotNull()
    val (testSuiteName, coverageFiles) = result!!
    assertThat(testSuiteName).isEqualTo("my_suite")
    assertThat(coverageFiles).containsExactly(ecFile, execFile)
  }

  @Test
  fun testGetTestSuiteCoverageFilesNoMetadata() {
    val root = temporaryFolder.newFolder("test_suite_data_no_metadata")
    File(root, "test.ec").apply { createNewFile() }

    val result = getTestSuiteCoverageFiles(root)

    assertThat(result).isNull()
  }

  @Test
  fun testGetTestSuiteCoverageFilesDoesNotExist() {
    val root = File(temporaryFolder.root, "does_not_exist")

    val result = getTestSuiteCoverageFiles(root)

    assertThat(result).isNull()
  }

  @Test
  fun testFormatProjectName() {
    assertThat(CodeCoverageCollectionWorkerAction.formatProjectName(":app")).isEqualTo("App")
    assertThat(CodeCoverageCollectionWorkerAction.formatProjectName(":core:datastore")).isEqualTo("CoreDatastore")
    assertThat(CodeCoverageCollectionWorkerAction.formatProjectName("app")).isEqualTo("App")
    assertThat(CodeCoverageCollectionWorkerAction.formatProjectName("")).isEqualTo("")
    assertThat(CodeCoverageCollectionWorkerAction.formatProjectName(":")).isEqualTo("")
  }

  @Test
  fun testInjectMetadataInXmlReport() {
    val tempDir = temporaryFolder.newFolder()
    val xmlFile = copyResourceToFolder("jacocoReport/com/android/tools/build/tests/myapplication/report.xml", tempDir)

    val properties =
      mapOf(
        TEST_SUITE_METADATA_MODULE_KEY to "app",
        TEST_SUITE_METADATA_SUITE_KEY to "UnitTest",
        TEST_SUITE_METADATA_VARIANT_KEY to "debug",
      )
    val sourceFolders = listOf("src/main/java", "src/main/kotlin")

    CodeCoverageCollectionWorkerAction.injectMetadataInXmlReport(xmlFile, properties, sourceFolders)

    assertThat(xmlFile).exists()

    val docFactory = DocumentBuilderFactory.newInstance()
    docFactory.isValidating = false
    docFactory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
    docFactory.isIgnoringElementContentWhitespace = true
    val docBuilder = docFactory.newDocumentBuilder()
    val document: Document = docBuilder.parse(xmlFile)

    val propertiesNode = document.getElementsByTagName("properties").item(0) as Element
    assertThat(propertiesNode).isNotNull()

    val propertyElements = propertiesNode.childNodes
    assertThat(propertyElements.length).isEqualTo(3)

    for (i in 0 until propertyElements.length) {
      val propertyElement = propertyElements.item(i)
      val name = propertyElement.attributes.getNamedItem("name").nodeValue
      val value = propertyElement.attributes.getNamedItem("value").nodeValue
      assertThat(properties).containsEntry(name, value)
    }

    val sourcesNode = document.getElementsByTagName("sources").item(0) as Element
    assertThat(sourcesNode).isNotNull()

    val fileElements = sourcesNode.childNodes
    assertThat(fileElements.length).isEqualTo(2)

    for (i in 0 until fileElements.length) {
      val fileElement = fileElements.item(i)
      val path = fileElement.attributes.getNamedItem("path").nodeValue
      assertThat(sourceFolders).contains(path)
    }
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_handlesCoverageFilesNameCollisions() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir_consolidated")

    // 1. Local coverage setup: Creates local coverage file for Unit Tests.
    // This will generate locally:
    //   - "debugAppUnitTestXmlReport.xml"
    //   - "debugAppAggregatedXmlReport.xml"
    val unitTestCoverageFile = File(temporaryFolder.newFolder("local_coverage"), "test.exec").apply { writeText("") }

    // 2. Dependent Module Real-World Collision (Path Overlap):
    // Module ":foo:bar" maps to formatted name "FooBar"
    // Module ":fooBar" also maps to formatted name "FooBar"
    // Both generate "debugFooBarUnitTestXmlReport.xml"
    val depDirFooBar1 = temporaryFolder.newFolder("foo_bar_module")
    val depFileFooBar1 = File(depDirFooBar1, "debugFooBarUnitTestXmlReport.xml").apply { writeText("foo_bar_content") }

    val depDirFooBar2 = temporaryFolder.newFolder("fooBar_module")
    val depFileFooBar2 = File(depDirFooBar2, "debugFooBarUnitTestXmlReport.xml").apply { writeText("fooBar_content") }

    // 3. Dependent Module Clashing with Local Report:
    // A dependent module also happens to have a report named "debugAppUnitTestXmlReport.xml"
    val depDirClashLocal = temporaryFolder.newFolder("clash_local_module")
    val depFileClashLocal = File(depDirClashLocal, "debugAppUnitTestXmlReport.xml").apply { writeText("clashing_dependent_content") }

    val worker =
      object : CodeCoverageCollectionWorkerAction() {
        override fun getParameters(): TestResultsCollectionTask.CodeCoverageWorkParameters {
          return object : TestResultsCollectionTask.CodeCoverageWorkParameters {
            override val reportOutputDir = project.objects.directoryProperty().apply { set(reportOutputDir) }
            override val unitTestCoverageFile = project.files(unitTestCoverageFile)
            override val connectedTestCoverageDirectory = project.files()
            override val testSuiteCoverageData = project.files()
            override val classFolders = project.files()
            override val sourceFolders = project.files()
            override val dependantModulesReports = project.files(depFileFooBar1, depFileFooBar2, depFileClashLocal)
            override val variantName = project.objects.property(String::class.java).apply { set("debug") }
            override val projectName = project.objects.property(String::class.java).apply { set("app") }
            override val projectRoot = project.objects.directoryProperty().apply { set(temporaryFolder.root) }
          }
        }
      }

    worker.execute()

    val files = reportOutputDir.listFiles() ?: emptyArray()
    val names = files.map { it.name }

    // We expect the following files:
    // - Locally generated: "debugAppUnitTestXmlReport.xml", "debugAppAggregatedXmlReport.xml"
    // - Copied with no clash: "debugFooBarUnitTestXmlReport.xml" (from :foo:bar)
    // - Copied and clashing with another copy: "debugFooBarUnitTestXmlReport_1.xml" (from :fooBar)
    // - Copied and clashing with local: "debugAppUnitTestXmlReport_1.xml" (from the clash_local_module)
    assertThat(names)
      .containsExactly(
        "debugAppUnitTestXmlReport.xml",
        "debugAppAggregatedXmlReport.xml",
        "debugFooBarUnitTestXmlReport.xml",
        "debugFooBarUnitTestXmlReport_1.xml",
        "debugAppUnitTestXmlReport_1.xml",
      )

    // Verify content preservation
    val fooBar1File = File(reportOutputDir, "debugFooBarUnitTestXmlReport.xml")
    val fooBar2File = File(reportOutputDir, "debugFooBarUnitTestXmlReport_1.xml")
    val clashLocalFile = File(reportOutputDir, "debugAppUnitTestXmlReport_1.xml")

    assertThat(fooBar1File.readText()).isEqualTo("foo_bar_content")
    assertThat(fooBar2File.readText()).isEqualTo("fooBar_content")
    assertThat(clashLocalFile.readText()).isEqualTo("clashing_dependent_content")
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_reportsOnDeviceCoverageOfConnectedTests() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    val connectedDir = temporaryFolder.newFolder("connected")
    writeOnDeviceCoverage(File(connectedDir, "device-1/coverage_data"))

    coverageWorker(reportOutputDir, connectedTestCoverageDirectory = connectedDir).execute()

    val xmlReport = File(reportOutputDir, "debugAppAndroidTestXmlReport.xml")
    assertThat(xmlReport).exists()
    assertThat(readReportProperties(xmlReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "androidTest")
    assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Foo\"")
    // The test class has no source in the tested variant, so it isn't part of the report.
    assertThat(xmlReport.readText()).doesNotContain("FooTest")
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_reportsOnDeviceCoverageOfTestSuites() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    val suiteDir = temporaryFolder.newFolder("suite_coverage")
    File(suiteDir, TEST_SUITE_METADATA_FILE).writeText("$TEST_SUITE_METADATA_SUITE_KEY=mySuite")
    writeOnDeviceCoverage(File(suiteDir, "coverage_data"))

    coverageWorker(reportOutputDir, testSuiteCoverageData = suiteDir).execute()

    val xmlReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    assertThat(xmlReport).exists()
    assertThat(readReportProperties(xmlReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "mySuite")
    assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Foo\"")
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_unreadableOnDeviceCoverageDoesNotStopOtherReports() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    val connectedRunDir = File(temporaryFolder.newFolder("connected"), "device-1/coverage_data").apply { mkdirs() }
    File(connectedRunDir, "coverage_metadata.pb").writeText("not a proto")
    File(connectedRunDir, "coverage_hits.pb").writeText("not a proto")
    val suiteDir = temporaryFolder.newFolder("suite_coverage")
    File(suiteDir, TEST_SUITE_METADATA_FILE).writeText("$TEST_SUITE_METADATA_SUITE_KEY=mySuite")
    writeOnDeviceCoverage(File(suiteDir, "coverage_data"))

    coverageWorker(
        reportOutputDir,
        connectedTestCoverageDirectory = connectedRunDir.parentFile.parentFile,
        testSuiteCoverageData = suiteDir,
      )
      .execute()

    assertThat(File(reportOutputDir, "debugAppAndroidTestXmlReport.xml")).doesNotExist()
    assertThat(File(reportOutputDir, "debugAppMySuiteXmlReport.xml")).exists()
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_aggregatedReportIncludesOnDeviceCoverage() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    val unitTestCoverageFile = File(temporaryFolder.newFolder("unit_test_coverage"), "test.exec").apply { writeText("") }
    val connectedDir = temporaryFolder.newFolder("connected")
    writeOnDeviceCoverage(File(connectedDir, "device-1/coverage_data"))

    coverageWorker(reportOutputDir, unitTestCoverageFile = unitTestCoverageFile, connectedTestCoverageDirectory = connectedDir).execute()

    val xmlReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(xmlReport).exists()
    assertThat(readReportProperties(xmlReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "Aggregated")
    assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Foo\"")
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_aggregatedReportWithOnlyOnDeviceCoverage() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    val connectedDir = temporaryFolder.newFolder("connected")
    writeOnDeviceCoverage(File(connectedDir, "device-1/coverage_data"))
    val suiteDir = temporaryFolder.newFolder("suite_coverage")
    File(suiteDir, TEST_SUITE_METADATA_FILE).writeText("$TEST_SUITE_METADATA_SUITE_KEY=mySuite")
    writeOnDeviceCoverage(File(suiteDir, "coverage_data"))

    coverageWorker(reportOutputDir, connectedTestCoverageDirectory = connectedDir, testSuiteCoverageData = suiteDir).execute()

    val xmlReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(xmlReport).exists()
    assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Foo\"")
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_mergesJacocoAndOnDeviceCoverageOfTestSuite() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    // A test suite with host and device tests whose device tests use the on-device agent has both kinds of data, with an on-device run
    // per device.
    val suiteDir = temporaryFolder.newFolder("suite_coverage")
    File(suiteDir, TEST_SUITE_METADATA_FILE).writeText("$TEST_SUITE_METADATA_SUITE_KEY=mySuite")
    File(suiteDir, "testDebugMySuiteT1TestSuite.exec").writeText("")
    writeOnDeviceCoverage(File(suiteDir, "device-1/coverage_data"))
    writeOnDeviceCoverage(
      File(suiteDir, "device-2/coverage_data"),
      onDeviceClass(className = "Lcom/example/app/Qux;", sourceFile = "Qux.kt", methodName = "qux", blockId = 2, line = 3),
    )
    File(temporaryFolder.root, "src/main/kotlin/com/example/app/Qux.kt").apply { parentFile.mkdirs() }.writeText("package com.example.app")
    // Only the JaCoCo report has Bar, a class of the tested variant, only the on-device reports have Foo, and only the second run has Qux.
    val classFolder = temporaryFolder.newFolder("classes")
    writeClass(classFolder, "com/example/app/Bar")

    coverageWorker(reportOutputDir, testSuiteCoverageData = suiteDir, classFolders = listOf(classFolder)).execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    // The test suite has a single report, which merges both kinds of data, from every on-device run.
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    assertThat(readReportProperties(suiteReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "mySuite")
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Bar\"")
      assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Foo\"")
      assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Qux\"")
    }
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_reportsClassesThatTheTestedVariantCompilesWithoutASource() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    val connectedDir = temporaryFolder.newFolder("connected")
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
    // The tested variant compiles it from a source that Hilt generates outside the source folders.
    val classFolder = temporaryFolder.newFolder("classes")
    File(classFolder, "$component.class").apply { parentFile.mkdirs() }.writeText("")

    coverageWorker(reportOutputDir, connectedTestCoverageDirectory = connectedDir, classFolders = listOf(classFolder)).execute()

    val xmlReport = File(reportOutputDir, "debugAppAndroidTestXmlReport.xml").readText()
    assertThat(xmlReport).contains("<class name=\"$component\"")
    assertThat(xmlReport).doesNotContain("FooTest")
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_unionsJacocoCoverageOfTheTargetsOfATestSuite() {
    val classFolder = temporaryFolder.newFolder("jacoco_classes")
    val target1Dir = createSuiteTargetDir("suite_t1", suiteName = "mySuite", targetName = "t1")
    val target2Dir = createSuiteTargetDir("suite_t2", suiteName = "mySuite", targetName = "t2")
    val bothTargetsDir = createSuiteTargetDir("suite_both", suiteName = "mySuite", targetName = "both")
    // The targets take different branches of methodA(), and only the second one runs methodB().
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
      coverageWorker(reportOutputDir, testSuiteCoverageDataDirs = targetDirs.asList(), classFolders = listOf(classFolder)).execute()
      return readCounters(File(reportOutputDir, "debugAppMySuiteXmlReport.xml"))
    }
    val target1Counters = suiteCounters("out_t1", target1Dir)
    val target2Counters = suiteCounters("out_t2", target2Dir)
    val bothTargetsCounters = suiteCounters("out_both", bothTargetsDir)

    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    coverageWorker(reportOutputDir, testSuiteCoverageDataDirs = listOf(target1Dir, target2Dir), classFolders = listOf(classFolder))
      .execute()

    // The test suite has a single report, with the same counters as a single run of what the two targets ran.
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
  fun testCodeCoverageCollectionWorkerAction_unionsConnectedAndManagedDeviceCoverageUnderAndroidTest() {
    val classFolder = temporaryFolder.newFolder("jacoco_classes")
    val connectedDir = temporaryFolder.newFolder("connected")
    val managedDevice1Dir = createSuiteTargetDir("device1_coverage", suiteName = CONNECTED_TEST_TEST_SUITE_NAME, targetName = "device1")
    val managedDevice2Dir = createSuiteTargetDir("device2_coverage", suiteName = CONNECTED_TEST_TEST_SUITE_NAME, targetName = "device2")
    writeJacocoCoverage(File(connectedDir, "connected.ec"), classFolder) { it.methodA(true) }
    writeJacocoCoverage(File(managedDevice1Dir, "device1.ec"), classFolder) { it.methodA(false) }
    writeJacocoCoverage(File(managedDevice2Dir, "device2.ec"), classFolder) { it.methodB(true) }

    val expectedUnionDir = createSuiteTargetDir("union_expected", suiteName = CONNECTED_TEST_TEST_SUITE_NAME, targetName = "all")
    writeJacocoCoverage(File(expectedUnionDir, "all.ec"), classFolder) {
      it.methodA(true)
      it.methodA(false)
      it.methodB(true)
    }
    val expectedOutputDir = temporaryFolder.newFolder("out_expected")
    coverageWorker(expectedOutputDir, testSuiteCoverageData = expectedUnionDir, classFolders = listOf(classFolder)).execute()
    val expectedCounters = readCounters(File(expectedOutputDir, "debugAppAndroidTestXmlReport.xml"))

    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    coverageWorker(
        reportOutputDir,
        connectedTestCoverageDirectory = connectedDir,
        testSuiteCoverageDataDirs = listOf(managedDevice1Dir, managedDevice2Dir),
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
  fun testCodeCoverageCollectionWorkerAction_unionsJacocoCoverageOfTheDevicesOfATestSuite() {
    val classFolder = temporaryFolder.newFolder("jacoco_classes")
    fun coverageFile(targetDir: File, path: String) = File(targetDir, path).apply { parentFile.mkdirs() }
    // The test engine gives each device of a test task a subdirectory of the coverage directory of the task. The devices take different
    // branches of methodA(), and only the second one runs methodB().
    val devicesDir = createSuiteTargetDir("suite_devices", suiteName = "mySuite", targetName = "t1")
    writeJacocoCoverage(coverageFile(devicesDir, "device-1/coverage_data/coverage.ec"), classFolder) { it.methodA(true) }
    writeJacocoCoverage(coverageFile(devicesDir, "device-2/coverage_data/coverage.ec"), classFolder) {
      it.methodA(false)
      it.methodB(true)
    }
    val singleDeviceDir = createSuiteTargetDir("suite_single_device", suiteName = "mySuite", targetName = "t1")
    writeJacocoCoverage(coverageFile(singleDeviceDir, "coverage_data/coverage.ec"), classFolder) {
      it.methodA(true)
      it.methodA(false)
      it.methodB(true)
    }
    val singleDeviceOutputDir = temporaryFolder.newFolder("out_single_device")
    coverageWorker(singleDeviceOutputDir, testSuiteCoverageData = singleDeviceDir, classFolders = listOf(classFolder)).execute()
    val singleDeviceCounters = readCounters(File(singleDeviceOutputDir, "debugAppMySuiteXmlReport.xml"))

    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    coverageWorker(reportOutputDir, testSuiteCoverageData = devicesDir, classFolders = listOf(classFolder)).execute()

    // The test suite has a single report, with the same counters as a single device that runs what the two devices ran.
    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    assertThat(singleDeviceCounters.getValue("BRANCH").first).isGreaterThan(0)
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      assertThat(readCounters(xmlReport)).isEqualTo(singleDeviceCounters)
    }
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_unionsOnDeviceCoverageOfTheTargetsOfATestSuite() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    val target1Dir = createSuiteTargetDir("suite_connected", suiteName = "mySuite", targetName = "connected")
    val target2Dir = createSuiteTargetDir("suite_connected2", suiteName = "mySuite", targetName = "connected2")
    // Each target takes one branch of Foo.bar(), and its run numbers the blocks differently.
    writeOnDeviceCoverage(File(target1Dir, "device-1/coverage_data"), listOf(fooWithIf(ifId = 10, thenId = 11, elseId = 12)), setOf(10, 11))
    writeOnDeviceCoverage(File(target2Dir, "device-2/coverage_data"), listOf(fooWithIf(ifId = 3, thenId = 5, elseId = 9)), setOf(3, 9))

    coverageWorker(reportOutputDir, testSuiteCoverageDataDirs = listOf(target1Dir, target2Dir)).execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    assertThat(readReportProperties(suiteReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "mySuite")
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      assertCoversBothBranchesOfFoo(xmlReport)
    }
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_unionsOnDeviceCoverageOfTheDevicesOfConnectedTests() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    val connectedDir = temporaryFolder.newFolder("connected")
    writeOnDeviceCoverage(
      File(connectedDir, "device-1/coverage_data"),
      listOf(fooWithIf(ifId = 10, thenId = 11, elseId = 12)),
      setOf(10, 11),
    )
    writeOnDeviceCoverage(File(connectedDir, "device-2/coverage_data"), listOf(fooWithIf(ifId = 3, thenId = 5, elseId = 9)), setOf(3, 9))

    coverageWorker(reportOutputDir, connectedTestCoverageDirectory = connectedDir).execute()

    val androidTestReport = File(reportOutputDir, "debugAppAndroidTestXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(androidTestReport.name, aggregatedReport.name)
    assertThat(readReportProperties(androidTestReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "androidTest")
    for (xmlReport in listOf(androidTestReport, aggregatedReport)) {
      assertCoversBothBranchesOfFoo(xmlReport)
    }
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_aggregatedReportUnionsOnDeviceCoverageOfTestSuites() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    val connectedDir = temporaryFolder.newFolder("connected")
    val suiteDir = createSuiteTargetDir("suite_coverage", suiteName = "mySuite", targetName = "connected")
    // The connected tests take one branch of Foo.bar() and the test suite takes the other.
    writeOnDeviceCoverage(
      File(connectedDir, "device-1/coverage_data"),
      listOf(fooWithIf(ifId = 10, thenId = 11, elseId = 12)),
      setOf(10, 11),
    )
    writeOnDeviceCoverage(File(suiteDir, "coverage_data"), listOf(fooWithIf(ifId = 3, thenId = 5, elseId = 9)), setOf(3, 9))

    coverageWorker(reportOutputDir, connectedTestCoverageDirectory = connectedDir, testSuiteCoverageData = suiteDir).execute()

    for (suiteReportName in listOf("debugAppAndroidTestXmlReport.xml", "debugAppMySuiteXmlReport.xml")) {
      val counters = readCounters(File(reportOutputDir, suiteReportName))
      assertThat(counters["INSTRUCTION"]).isEqualTo(6 to 4)
      assertThat(counters["BRANCH"]).isEqualTo(1 to 1)
    }
    assertCoversBothBranchesOfFoo(File(reportOutputDir, "debugAppAggregatedXmlReport.xml"))
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_mergesJacocoAndOnDeviceCoverageOfTheTargetsOfATestSuite() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    val classFolder = temporaryFolder.newFolder("classes")
    // A test suite with a host target, which has JaCoCo data, and a device target that uses the on-device agent.
    val hostTargetDir = createSuiteTargetDir("suite_host_target", suiteName = "mySuite", targetName = "host")
    val deviceTargetDir = createSuiteTargetDir("suite_device_target", suiteName = "mySuite", targetName = "device")
    writeJacocoCoverage(File(hostTargetDir, "testDebugMySuiteHostTestSuite.exec"), classFolder) { it.methodA(true) }
    writeOnDeviceCoverage(File(deviceTargetDir, "device-1/coverage_data"), listOf(fooWithIf(ifId = 0, thenId = 1, elseId = 2)), setOf(0, 1))

    val hostOnlyOutputDir = temporaryFolder.newFolder("out_host")
    coverageWorker(hostOnlyOutputDir, testSuiteCoverageData = hostTargetDir, classFolders = listOf(classFolder)).execute()
    val sampleClass = MultiTargetSample::class.java.name.replace('.', '/')
    val hostCounters = readCounters(File(hostOnlyOutputDir, "debugAppMySuiteXmlReport.xml"), className = sampleClass)

    coverageWorker(reportOutputDir, testSuiteCoverageDataDirs = listOf(hostTargetDir, deviceTargetDir), classFolders = listOf(classFolder))
      .execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    assertThat(readReportProperties(suiteReport)).containsEntry(TEST_SUITE_METADATA_SUITE_KEY, "mySuite")
    assertThat(hostCounters.getValue("INSTRUCTION").first).isGreaterThan(0)
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      // The class that only the host target ran has its JaCoCo coverage, and the one that only the device target ran its on-device one.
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
  fun testCodeCoverageCollectionWorkerAction_targetWithoutCoverageDataIsLeftOutOfTheTestSuiteReport() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    val emptyTargetDir = createSuiteTargetDir("suite_empty_target", suiteName = "mySuite", targetName = "t1")
    val targetDir = createSuiteTargetDir("suite_target", suiteName = "mySuite", targetName = "t2")
    writeOnDeviceCoverage(File(targetDir, "device-1/coverage_data"))

    coverageWorker(reportOutputDir, testSuiteCoverageDataDirs = listOf(emptyTargetDir, targetDir)).execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, "debugAppAggregatedXmlReport.xml")
    assertThat(suiteReport.readText()).contains("<class name=\"com/example/app/Foo\"")
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_unreadableOnDeviceRunIsLeftOutOfTheTestSuiteReport() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    val unreadableTargetDir = createSuiteTargetDir("suite_unreadable_target", suiteName = "mySuite", targetName = "connected")
    val unreadableRunDir = File(unreadableTargetDir, "device-1/coverage_data").apply { mkdirs() }
    File(unreadableRunDir, "coverage_metadata.pb").writeText("not a proto")
    File(unreadableRunDir, "coverage_hits.pb").writeText("not a proto")
    val targetDir = createSuiteTargetDir("suite_target", suiteName = "mySuite", targetName = "connected2")
    writeOnDeviceCoverage(File(targetDir, "device-2/coverage_data"))

    coverageWorker(reportOutputDir, testSuiteCoverageDataDirs = listOf(unreadableTargetDir, targetDir)).execute()

    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      assertThat(xmlReport.readText()).contains("<class name=\"com/example/app/Foo\"")
    }
  }

  @Test
  fun testCodeCoverageCollectionWorkerAction_testSuiteKeepsItsJacocoReportWhenItsOnDeviceCoverageFails() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    val suiteDir = createSuiteTargetDir("suite_coverage", suiteName = "mySuite", targetName = "t1")
    File(suiteDir, "testDebugMySuiteT1TestSuite.exec").writeText("")
    val classFolder = temporaryFolder.newFolder("classes")
    writeClass(classFolder, "com/example/app/Bar")
    // The run can be read, but the hits can't have the id of its block, so its report can't be generated.
    val invalidClass = onDeviceClass(className = "Lcom/example/app/Foo;", sourceFile = "Foo.kt", methodName = "bar", blockId = -1, line = 3)
    writeOnDeviceCoverage(File(suiteDir, "device-1/coverage_data"), listOf(invalidClass), emptySet())

    coverageWorker(reportOutputDir, testSuiteCoverageData = suiteDir, classFolders = listOf(classFolder)).execute()

    // The reports are still the only ones of the test suite and of "Aggregated", under their names.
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
  fun testCodeCoverageCollectionWorkerAction_onDeviceCoverageWithoutAReportIsLeftOutOfAggregated() {
    val reportOutputDir = temporaryFolder.newFolder("coverage_output_dir")
    // The run of the connected tests can be read, but the hits can't have the id of its block, so its report can't be generated.
    val connectedDir = temporaryFolder.newFolder("connected")
    val invalidClass = onDeviceClass(className = "Lcom/example/app/Foo;", sourceFile = "Foo.kt", methodName = "bar", blockId = -1, line = 3)
    writeOnDeviceCoverage(File(connectedDir, "device-1/coverage_data"), listOf(invalidClass), emptySet())
    val suiteDir = createSuiteTargetDir("suite_coverage", suiteName = "mySuite", targetName = "connected")
    writeOnDeviceCoverage(File(suiteDir, "device-1/coverage_data"), listOf(fooWithIf(ifId = 0, thenId = 1, elseId = 2)), setOf(0, 1))

    coverageWorker(reportOutputDir, connectedTestCoverageDirectory = connectedDir, testSuiteCoverageData = suiteDir).execute()

    // The connected tests have no report, and "Aggregated" has the coverage of the test suite.
    val suiteReport = File(reportOutputDir, "debugAppMySuiteXmlReport.xml")
    val aggregatedReport = File(reportOutputDir, "debugAppAggregatedXmlReport.xml")
    assertThat(reportOutputDir.list()?.toList()).containsExactly(suiteReport.name, aggregatedReport.name)
    for (xmlReport in listOf(suiteReport, aggregatedReport)) {
      val counters = readCounters(xmlReport)
      assertThat(counters["INSTRUCTION"]).isEqualTo(6 to 4)
      assertThat(counters["BRANCH"]).isEqualTo(1 to 1)
    }
  }

  /** Asserts that the on-device coverage of [fooWithIf] in [xmlReport] is that of a run of both branches, at every level of the report. */
  private fun assertCoversBothBranchesOfFoo(xmlReport: File) {
    for (counters in listOf(readCounters(xmlReport), readCounters(xmlReport, className = "com/example/app/Foo"))) {
      assertThat(counters["INSTRUCTION"]).isEqualTo(10 to 0)
      assertThat(counters["BRANCH"]).isEqualTo(2 to 0)
      assertThat(counters["LINE"]).isEqualTo(3 to 0)
    }
    assertThat(readLines(xmlReport, "Foo.kt")).containsExactly(3, "ci=2 mi=0 cb=2 mb=0", 4, "ci=4 mi=0 cb=0 mb=0", 5, "ci=4 mi=0 cb=0 mb=0")
  }

  interface SampleSubject {
    fun methodA(flag: Boolean): Int

    fun methodB(flag: Boolean): Int
  }

  /** A class with two methods that each have two branches, which [writeJacocoCoverage] runs with JaCoCo's instrumentation. */
  class MultiTargetSample : SampleSubject {
    override fun methodA(flag: Boolean): Int {
      return if (flag) 1 else 2
    }

    override fun methodB(flag: Boolean): Int {
      return if (flag) 3 else 4
    }
  }

  /** Creates the coverage directory of the target [targetName] of the test suite [suiteName], with its metadata and no coverage data. */
  private fun createSuiteTargetDir(folderName: String, suiteName: String, targetName: String): File =
    temporaryFolder.newFolder(folderName).apply {
      File(this, TEST_SUITE_METADATA_FILE)
        .writeText("$TEST_SUITE_METADATA_SUITE_KEY=$suiteName\n$TEST_SUITE_METADATA_TARGET_KEY=$targetName")
    }

  /**
   * Writes the JaCoCo execution data of what [action] runs of [MultiTargetSample] to [execFile], as the JaCoCo agent does for the tested
   * app, and copies the class file of [MultiTargetSample] into [classFolder] for the report.
   */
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

  /** Writes the files of one on-device coverage run of [classes], which hit the blocks with [hitBlockIds]. */
  private fun writeOnDeviceCoverage(runDir: File, classes: List<ClassMetadata>, hitBlockIds: Set<Int>) {
    runDir.mkdirs()
    val metadata = CoverageMetadata.newBuilder().setVersion(1).addAllClasses(classes).build()
    File(runDir, "coverage_metadata.pb").outputStream().use { metadata.writeTo(it) }
    val hitBlocks = BitSet().apply { hitBlockIds.forEach { set(it) } }
    val hits = CoverageHits.newBuilder().setVersion(1).setHitMask(ByteString.copyFrom(hitBlocks.toByteArray())).build()
    File(runDir, "coverage_hits.pb").outputStream().use { hits.writeTo(it) }
  }

  /**
   * The metadata of `Foo`, whose `bar()` has an `if` of two instructions on line 3 that leads to a block of four instructions on line 4 or
   * to another one on line 5. The agent gives the blocks other ids in each run.
   */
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

  /**
   * Writes the files of one on-device coverage run: `Foo.bar()` and the test method calling it were both hit, and the blocks of
   * [otherClasses] weren't.
   */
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

  /**
   * Writes the class file of a class [name] with a default constructor into [folder], which JaCoCo reports as code of the tested variant.
   */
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

  /**
   * Returns a worker for the given coverage inputs, where only `com/example/app/Foo.kt` has a source in the tested variant, which compiles
   * the classes in [classFolders].
   */
  private fun coverageWorker(
    reportOutputDir: File,
    unitTestCoverageFile: File? = null,
    connectedTestCoverageDirectory: File? = null,
    testSuiteCoverageData: File? = null,
    testSuiteCoverageDataDirs: List<File> = emptyList(),
    classFolders: List<File> = emptyList(),
  ): CodeCoverageCollectionWorkerAction {
    val sourceFolder = File(temporaryFolder.root, "src/main/kotlin")
    File(sourceFolder, "com/example/app/Foo.kt").apply { parentFile.mkdirs() }.writeText("package com.example.app")
    return object : CodeCoverageCollectionWorkerAction() {
      override fun getParameters(): TestResultsCollectionTask.CodeCoverageWorkParameters {
        return object : TestResultsCollectionTask.CodeCoverageWorkParameters {
          override val reportOutputDir = project.objects.directoryProperty().apply { set(reportOutputDir) }
          override val unitTestCoverageFile = project.files(listOfNotNull(unitTestCoverageFile))
          override val connectedTestCoverageDirectory = project.files(listOfNotNull(connectedTestCoverageDirectory))
          override val testSuiteCoverageData = project.files(listOfNotNull(testSuiteCoverageData) + testSuiteCoverageDataDirs)
          override val classFolders = project.files(classFolders)
          override val sourceFolders = project.files(sourceFolder)
          override val dependantModulesReports = project.files()
          override val variantName = project.objects.property(String::class.java).apply { set("debug") }
          override val projectName = project.objects.property(String::class.java).apply { set("app") }
          override val projectRoot = project.objects.directoryProperty().apply { set(temporaryFolder.root) }
        }
      }
    }
  }

  /** Returns the covered and missed counts of each counter of [xmlReport], or of the class [className] in it, by type of counter. */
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

  /** Returns the coverage of each line of the source file [name] in [xmlReport], by line number. */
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
  private fun copyResourceToFolder(fileName: String, folder: File?): File {
    val inputStream = javaClass.classLoader.getResourceAsStream(fileName) ?: throw IOException("Resource not found: $fileName")

    val file = File(folder, fileName)
    FileUtils.mkdirs(file.parentFile)

    file.outputStream().use { fileOut -> inputStream.use { it.copyTo(fileOut) } }
    return file
  }
}
