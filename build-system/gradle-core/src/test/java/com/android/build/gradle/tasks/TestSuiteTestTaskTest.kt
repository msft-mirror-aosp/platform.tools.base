/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.build.gradle.tasks

import com.android.build.api.artifact.impl.ArtifactsImpl
import com.android.build.api.dsl.AgpTestSuiteInputParameters
import com.android.build.api.testsuites.TestEngineInputProperty
import com.android.build.api.variant.impl.BuiltArtifactsImpl
import com.android.build.gradle.internal.BuildToolsExecutableInput
import com.android.build.gradle.internal.component.DeviceTestCreationConfig
import com.android.build.gradle.internal.component.TestVariantCreationConfig
import com.android.build.gradle.internal.coverage.TestSuiteCoverageWorkAction
import com.android.build.gradle.internal.coverage.TestSuiteCoverageWorkParameters
import com.android.build.gradle.internal.dsl.ManagedDevices
import com.android.build.gradle.internal.dsl.ManagedVirtualDevice
import com.android.build.gradle.internal.fixtures.ProjectFactory
import com.android.build.gradle.internal.resolveTargetDevices
import com.android.build.gradle.internal.scope.InternalArtifactType
import com.android.build.gradle.internal.scope.InternalMultipleArtifactType
import com.android.build.gradle.internal.services.createDslServices
import com.android.build.gradle.internal.tasks.DeviceProviderInstrumentTestTask
import com.android.build.gradle.internal.test.report.JunitAttachmentsArgumentProvider
import com.android.build.gradle.internal.test.report.SuiteEnvironmentMetadataExtractor
import com.android.build.gradle.internal.testing.TestData
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.CONNECTED_TEST_TEST_SUITE_NAME
import com.android.build.gradle.tasks.TestSuiteTestTask.Companion.CONNECTED_TEST_TEST_SUITE_TARGET_NAME
import com.android.builder.core.ComponentType
import com.android.builder.testing.api.DeviceConfigProvider
import com.android.builder.testing.api.DeviceConnector
import com.android.builder.testing.api.DeviceException
import com.android.builder.testing.api.DeviceProvider
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.Properties
import java.util.concurrent.ExecutionException
import java.util.regex.Pattern
import kotlin.test.assertFailsWith
import org.gradle.api.Action
import org.gradle.api.InvalidUserDataException
import org.gradle.api.internal.TaskInternal
import org.gradle.api.internal.TaskOutputsInternal
import org.gradle.api.logging.Logger
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.LocalState
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.VerificationException
import org.gradle.process.CommandLineArgumentProvider
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testing.jacoco.plugins.JacocoPlugin
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import org.gradle.workers.WorkQueue
import org.gradle.workers.WorkerExecutor
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Answers.RETURNS_DEEP_STUBS
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class TestSuiteTestTaskTest {

  @get:Rule val folder = TemporaryFolder()

  @Test
  fun testSerializer() {
    val outputFile = folder.newFile()
    val testedApksProp = AgpTestSuiteInputParameters.TESTED_APKS.propertyName
    TestSuiteTestTask.AgpTestSuiteInputsSerializer.serialize(
      engineInputParameters =
        listOf(
          TestEngineInputProperty(testedApksProp, "universal.apk"),
          TestEngineInputProperty("$testedApksProp[serial1]", "device1.apk"),
          TestEngineInputProperty("$testedApksProp[serial2]", "device2.apk"),
        ),
      engineInputProperties = mapOf("foo" to "fooValue"),
      outputFile,
    )
    assertThat(outputFile.exists()).isTrue()
    val serializedInputs = Properties().also { it.load(outputFile.reader(Charsets.UTF_8)) }
    assertThat(serializedInputs).hasSize(4)
    assertThat(serializedInputs.getProperty(testedApksProp)).isEqualTo("universal.apk")
    assertThat(serializedInputs.getProperty("$testedApksProp[serial1]")).isEqualTo("device1.apk")
    assertThat(serializedInputs.getProperty("$testedApksProp[serial2]")).isEqualTo("device2.apk")
  }

  @Test
  fun testSerializer_withOrchestrator() {
    val outputFile = folder.newFile()
    val testUtilApksProp = AgpTestSuiteInputParameters.TEST_UTIL_APKS.propertyName
    val executionModeProp = AgpTestSuiteInputParameters.ANDROID_TEST_EXECUTION_MODE.propertyName
    TestSuiteTestTask.AgpTestSuiteInputsSerializer.serialize(
      engineInputParameters =
        listOf(
          TestEngineInputProperty(testUtilApksProp, "orchestrator.apk,services.apk"),
          TestEngineInputProperty(executionModeProp, "ANDROIDX_TEST_ORCHESTRATOR"),
        ),
      engineInputProperties = emptyMap(),
      outputFile,
    )
    assertThat(outputFile.exists()).isTrue()
    val serializedInputs = Properties().also { it.load(outputFile.reader(Charsets.UTF_8)) }
    assertThat(serializedInputs).hasSize(2)
    assertThat(serializedInputs.getProperty(testUtilApksProp)).isEqualTo("orchestrator.apk,services.apk")
    assertThat(serializedInputs.getProperty(executionModeProp)).isEqualTo("ANDROIDX_TEST_ORCHESTRATOR")
  }

  @Test
  fun testSerializer_withOnTheFlyCoverage() {
    val outputFile = folder.newFile()
    TestSuiteTestTask.AgpTestSuiteInputsSerializer.serialize(
      engineInputParameters = emptyList(),
      engineInputProperties = mapOf("com.android.agp.test.COVERAGE_TYPE" to "ON_THE_FLY"),
      outputFile,
    )
    assertThat(outputFile.exists()).isTrue()
    val serializedInputs = Properties().also { it.load(outputFile.reader(Charsets.UTF_8)) }
    assertThat(serializedInputs).hasSize(1)
    assertThat(serializedInputs.getProperty("com.android.agp.test.COVERAGE_TYPE")).isEqualTo("ON_THE_FLY")
  }

  @Test
  fun runUnwrappingVerificationFailures_connectedDeviceTestFailure_rethrowsVerificationException() {
    val testFailure = VerificationException("There were failing tests.")

    // DeviceProvider.use wraps the failure once.
    val thrown = assertFailsWith<VerificationException> { runUnwrappingVerificationFailures { throw ExecutionException(testFailure) } }

    assertThat(thrown).isSameInstanceAs(testFailure)
  }

  @Test
  fun runUnwrappingVerificationFailures_managedDeviceTestFailure_rethrowsVerificationException() {
    val testFailure = VerificationException("There were failing tests.")

    // The managed device lock and DeviceProvider.use each wrap the failure.
    val thrown =
      assertFailsWith<VerificationException> {
        runUnwrappingVerificationFailures { throw ExecutionException(ExecutionException(testFailure)) }
      }

    assertThat(thrown).isSameInstanceAs(testFailure)
  }

  @Test
  fun runUnwrappingVerificationFailures_otherFailure_rethrowsUnchanged() {
    val otherFailure = ExecutionException(IllegalStateException("Device went offline."))

    val thrown = assertFailsWith<ExecutionException> { runUnwrappingVerificationFailures { throw otherFailure } }

    assertThat(thrown).isSameInstanceAs(otherFailure)
  }

  @Test
  fun connectedDeviceTargets_offlineDevice_failsOnlyWhenItsConfigIsRead() {
    val onlineDevice = mock<DeviceConnector>()
    whenever(onlineDevice.serialNumber).thenReturn("emulator-5554")
    whenever(onlineDevice.apiLevel).thenReturn(26)
    val offlineDevice = mock<DeviceConnector>()
    whenever(offlineDevice.serialNumber).thenReturn("emulator-5560")
    whenever(offlineDevice.deviceConfig).thenThrow(DeviceException("device offline"))

    // Only app bundle and multi-APK tests read the configuration, so a device that went offline doesn't fail other test suites.
    val targets = TestSuiteTestTask.connectedDeviceTargets(listOf(onlineDevice, offlineDevice))

    assertThat(targets.map { it.serialNumber }).containsExactly("emulator-5554", "emulator-5560").inOrder()
    assertThat(targets.map { it.apiLevel }).containsExactly(26, null).inOrder()
    assertFailsWith<DeviceException> { targets.last().deviceConfigProvider }
  }

  @Test
  fun selectTestedApks_abiSplits_selectsApkMatchingDeviceAbi() {
    val testedApksDir = writeTestedApks(listOf("x86", "x86_64"))
    val engineInputParameters = listOf(testedApksInput(testedApksDir))

    assertThat(TestSuiteTestTask.selectTestedApks(engineInputParameters, emptySet()) { deviceConfig(listOf("x86")) })
      .containsExactly(testedApksDir.resolve("app-x86-debug.apk"))
    assertThat(TestSuiteTestTask.selectTestedApks(engineInputParameters, emptySet()) { deviceConfig(listOf("x86_64", "x86")) })
      .containsExactly(testedApksDir.resolve("app-x86_64-debug.apk"))
  }

  @Test
  fun selectTestedApks_abiSplits_noMatchingApk_returnsEmptyList() {
    val testedApksDir = writeTestedApks(listOf("x86", "x86_64"))

    assertThat(TestSuiteTestTask.selectTestedApks(listOf(testedApksInput(testedApksDir)), emptySet()) { deviceConfig(listOf("arm64-v8a")) })
      .isEmpty()
  }

  @Test
  fun selectTestedApks_singleApk_returnsNullWithoutReadingDeviceConfig() {
    val testedApksDir = writeTestedApks(listOf(null))

    assertThat(
        TestSuiteTestTask.selectTestedApks(listOf(testedApksInput(testedApksDir)), emptySet()) {
          throw AssertionError("The device config should not be read")
        }
      )
      .isNull()
  }

  @Test
  fun selectTestedApks_noBuildMetadata_returnsNull() {
    val testedApksDir = folder.newFolder().also { it.resolve("app-debug.apk").writeText("apk") }

    assertThat(
        TestSuiteTestTask.selectTestedApks(listOf(testedApksInput(testedApksDir)), emptySet()) {
          throw AssertionError("The device config should not be read")
        }
      )
      .isNull()
    assertThat(TestSuiteTestTask.selectTestedApks(emptyList(), emptySet()) { throw AssertionError("The device config should not be read") })
      .isNull()
  }

  private fun testedApksInput(testedApksDir: File) =
    TestEngineInputProperty(AgpTestSuiteInputParameters.TESTED_APKS.propertyName, testedApksDir.absolutePath)

  private fun deviceConfig(abis: List<String>): DeviceConfigProvider =
    mock<DeviceConfigProvider>().also { whenever(it.abis).thenReturn(abis.toMutableList()) }

  /** Writes an APK output directory with one APK per entry of [abis] (a `null` ABI is an APK without ABI filter) and its metadata. */
  private fun writeTestedApks(abis: List<String?>): File {
    val dir = folder.newFolder()
    val elements =
      abis.joinToString(",\n") { abi ->
        val apkName = if (abi == null) "app-debug.apk" else "app-$abi-debug.apk"
        dir.resolve(apkName).writeText("apk")
        val filters = if (abi == null) "" else """{ "filterType": "ABI", "value": "$abi" }"""
        """
        {
          "type": "${if (abi == null) "SINGLE" else "ONE_OF_MANY"}",
          "filters": [$filters],
          "versionCode": 1,
          "versionName": "1.0",
          "outputFile": "$apkName"
        }
        """
          .trimIndent()
      }
    dir
      .resolve(BuiltArtifactsImpl.METADATA_FILE_NAME)
      .writeText(
        """
        {
          "version": 3,
          "artifactType": { "type": "APK", "kind": "Directory" },
          "applicationId": "com.example.app",
          "variantName": "debug",
          "elements": [
        $elements
          ]
        }
        """
          .trimIndent()
      )
    return dir
  }

  @Test
  fun executeTests_noDevice_notifiesNoDeviceListeners() {
    val project = ProjectFactory.project
    val task = project.tasks.register("testSuiteTestTaskWithoutDevice", TestSuiteTestTask::class.java).get()
    val resultsDir = folder.newFolder().also { it.resolve("TEST-stale-engine.xml").writeText("<testsuite/>") }
    val junitXmlDir = folder.newFolder().also { it.resolve("TEST-stale-gradle.xml").writeText("<testsuite/>") }
    val xmlResultsDir = folder.newFolder().also { it.resolve("TEST-stale-aggregated.xml").writeText("<testsuite/>") }
    val coverageReportDir = folder.newFolder().also { it.resolve("stale-index.html").writeText("<html/>") }
    task.resultsDir.set(resultsDir)
    task.reports.junitXml.outputLocation.set(junitXmlDir)
    task.xmlResultsDirectory.set(xmlResultsDir)
    task.coverageReportDir.set(coverageReportDir)
    task.coverageDir.set(folder.newFolder())
    task.logFile.set(folder.newFile())
    task.streamingOutputFile.set(folder.newFile())
    task.engineInputParameters.add(TestSuiteTestTask.AgpTestSuiteInputParameter(AgpTestSuiteInputParameters.TEST_APKS, project.files()))
    DeviceProviderInstrumentTestTask.DeviceProviderFactory::class
      .java
      .getDeclaredField("deviceProvider")
      .apply { isAccessible = true }
      .set(task.deviceProviderFactory, NoDeviceProvider())
    var notified = false
    task.addNoDeviceListener { notified = true }

    assertFailsWith<DeviceException> { task.executeTests() }

    assertThat(notified).isTrue()
    assertThat(resultsDir.exists()).isFalse()
    assertThat(junitXmlDir.exists()).isFalse()
    assertThat(coverageReportDir.exists()).isFalse()
    assertThat(xmlResultsDir.listFiles()).isEmpty()
  }

  @Test
  fun extractNonDebuggableCoverageWarnings_extractsAndDeduplicatesEngineWarnings() {
    val logFile = folder.newFile("junit_engines_logging.txt")
    logFile.writeText(
      """
      Nov 18, 2026 5:00:00 AM com.android.tools.androidtest.testengine.collector.AndroidTestCoverageCollector markPackageNotDebuggable
      WARNING: Cannot collect code coverage because tested package 'com.example.app' is not debuggable.
      Nov 18, 2026 5:00:01 AM com.android.tools.androidtest.testengine.collector.CoverageAgentExtractor extractAgentIfNeeded
      WARNING: Cannot collect code coverage because tested package 'com.example.app' is not debuggable.
      INFO: Collecting code coverage data.
      """
        .trimIndent()
    )

    assertThat(TestSuiteTestTask.extractNonDebuggableCoverageWarnings(logFile))
      .containsExactly("Cannot collect code coverage because tested package 'com.example.app' is not debuggable.")
  }

  @Test
  fun executeTests_connectedDevicesExcluded_doesNotQueryConnectedDevices() {
    val project = ProjectFactory.project
    val task = project.tasks.register("testSuiteTestTaskManagedDevicesOnly", TestSuiteTestTask::class.java).get()
    task.resultsDir.set(folder.newFolder())
    task.coverageDir.set(folder.newFolder())
    task.logFile.set(folder.newFile())
    task.streamingOutputFile.set(folder.newFile())
    task.engineInputParameters.add(TestSuiteTestTask.AgpTestSuiteInputParameter(AgpTestSuiteInputParameters.TEST_APKS, project.files()))
    task.includeConnectedDevices.set(false)
    val deviceProvider = RecordingDeviceProvider()
    DeviceProviderInstrumentTestTask.DeviceProviderFactory::class
      .java
      .getDeclaredField("deviceProvider")
      .apply { isAccessible = true }
      .set(task.deviceProviderFactory, deviceProvider)
    var notified = false
    task.addNoDeviceListener { notified = true }

    // No managed device is configured, so there is no device to run the tests on.
    val thrown = assertFailsWith<DeviceException> { task.executeTests() }

    assertThat(deviceProvider.initCalled).isFalse()
    assertThat(thrown).hasMessageThat().isEqualTo("No managed devices available!")
    assertThat(notified).isTrue()
  }

  @Test
  fun testHostJarJvmArgumentProvider() {
    val project = ProjectFactory.project
    val providerJava17 = HostJarJvmArgumentProvider(project.providers.provider { true })
    assertThat(providerJava17.asArguments()).containsExactly("--add-opens=java.base/java.io=ALL-UNNAMED")

    val providerJava11 = HostJarJvmArgumentProvider(project.providers.provider { false })
    assertThat(providerJava11.asArguments()).isEmpty()
  }

  @Test
  fun testJunitAttachmentsArgumentProvider() {
    val project = ProjectFactory.project
    val dir = folder.newFolder("attachments")
    val dirProvider = project.objects.directoryProperty().fileValue(dir)
    val suppressProp = project.objects.property(Boolean::class.java)

    val provider = JunitAttachmentsArgumentProvider(dirProvider, suppressProp)
    assertThat(provider.asArguments()).containsExactly("-Djunit.platform.reporting.output.dir=${dir.absolutePath}")

    suppressProp.set(false)
    assertThat(provider.asArguments()).containsExactly("-Djunit.platform.reporting.output.dir=${dir.absolutePath}")

    suppressProp.set(true)
    assertThat(provider.asArguments()).isEmpty()
  }

  @Test
  fun runsOnDevices_hostOnlySuite_isFalse() {
    val hostOnlyInputs =
      listOf(
        AgpTestSuiteInputParameters.STATIC_FILES,
        AgpTestSuiteInputParameters.TEST_CLASSES,
        AgpTestSuiteInputParameters.TEST_CLASSPATH,
        AgpTestSuiteInputParameters.MERGED_MANIFEST,
        AgpTestSuiteInputParameters.RESOURCES_AP_ARCHIVE,
        AgpTestSuiteInputParameters.AAPT2_EXECUTABLE,
        AgpTestSuiteInputParameters.SDK_FONTS_DIR,
        AgpTestSuiteInputParameters.LAYOUTLIB_DATA_DIR,
        AgpTestSuiteInputParameters.LAYOUTLIB_CLASSPATH,
        AgpTestSuiteInputParameters.ANDROID_RES_DIRS,
        AgpTestSuiteInputParameters.R_CLASS_JARS,
        AgpTestSuiteInputParameters.MAIN_CLASSES,
        AgpTestSuiteInputParameters.MAIN_CLASSPATH,
      )
    assertThat(TestSuiteTestTask.runsOnDevices(engineInputs = hostOnlyInputs, hasTestApkSource = false, hasManagedDevices = false))
      .isFalse()
  }

  @Test
  fun runsOnDevices_deviceSuites_isTrue() {
    val deviceInputs =
      listOf(
        AgpTestSuiteInputParameters.TESTED_APKS,
        AgpTestSuiteInputParameters.TEST_APKS,
        AgpTestSuiteInputParameters.TEST_UTIL_APKS,
        AgpTestSuiteInputParameters.ANDROID_TEST_EXECUTION_MODE,
        AgpTestSuiteInputParameters.ADB_EXECUTABLE,
        AgpTestSuiteInputParameters.ANIMATIONS_DISABLED,
      )
    for (deviceInput in deviceInputs) {
      assertThat(TestSuiteTestTask.runsOnDevices(engineInputs = listOf(deviceInput), hasTestApkSource = false, hasManagedDevices = false))
        .isTrue()
    }
    assertThat(TestSuiteTestTask.runsOnDevices(emptyList(), hasTestApkSource = true, hasManagedDevices = false)).isTrue()
    assertThat(TestSuiteTestTask.runsOnDevices(emptyList(), hasTestApkSource = false, hasManagedDevices = true)).isTrue()
  }

  @Test
  fun configureOutputReuse_hostSuite_isUpToDateCapableAndCacheable() {
    val task = ProjectFactory.project.tasks.register("hostSuiteTestTask", NoOpTestSuiteTestTask::class.java).get()

    TestSuiteTestTask.configureOutputReuse(task, runsOnDevices = false)

    val outputs = task.outputs as TaskOutputsInternal
    assertThat(outputs.upToDateSpec.isSatisfiedBy(task as TaskInternal)).isTrue()
    assertThat(outputs.doNotCacheIfSpecs.map { it.displayName }).doesNotContain(TestSuiteTestTask.RUNS_ON_DEVICES_REASON)
  }

  @Test
  fun configureOutputReuse_deviceSuite_alwaysRunsAndIsNotCached() {
    val task = ProjectFactory.project.tasks.register("deviceSuiteTestTask", NoOpTestSuiteTestTask::class.java).get()

    TestSuiteTestTask.configureOutputReuse(task, runsOnDevices = true)

    val outputs = task.outputs as TaskOutputsInternal
    assertThat(outputs.upToDateSpec.isSatisfiedBy(task as TaskInternal)).isFalse()
    val doNotCacheIfSpec = outputs.doNotCacheIfSpecs.single { it.displayName == TestSuiteTestTask.RUNS_ON_DEVICES_REASON }
    assertThat(doNotCacheIfSpec.isSatisfiedBy(task)).isTrue()
  }

  @Test
  fun configureDeviceInputs_gatesSerialsAndShardCountOnRunsOnDevices() {
    val project = ProjectFactory.project
    val serials = project.providers.provider { listOf("emulator-5554", "emulator-5556") }

    val hostTask = project.tasks.register("hostSuiteDeviceInputsTask", NoOpTestSuiteTestTask::class.java).get()
    var shardPoolSizeRead = false
    TestSuiteTestTask.configureDeviceInputs(
      task = hostTask,
      providers = project.providers,
      runsOnDevices = false,
      deviceSerials = serials,
      shardPoolSizeProvider = {
        shardPoolSizeRead = true
        4
      },
    )
    assertThat(shardPoolSizeRead).isFalse()
    assertThat(hostTask.androidDeviceSerials.isPresent).isFalse()
    assertThat(hostTask.shardCount.isPresent).isFalse()
    assertFailsWith<IllegalStateException> { hostTask.androidDeviceSerials.set("emulator-5554") }
    assertFailsWith<IllegalStateException> { hostTask.shardCount.set(2) }

    val deviceTask = project.tasks.register("deviceSuiteDeviceInputsTask", NoOpTestSuiteTestTask::class.java).get()
    TestSuiteTestTask.configureDeviceInputs(
      task = deviceTask,
      providers = project.providers,
      runsOnDevices = true,
      deviceSerials = serials,
      shardPoolSizeProvider = { 4 },
    )
    assertThat(deviceTask.androidDeviceSerials.get()).isEqualTo("emulator-5554,emulator-5556")
    assertThat(deviceTask.shardCount.get()).isEqualTo(4)

    val defaultShardTask = project.tasks.register("deviceSuiteDefaultShardTask", NoOpTestSuiteTestTask::class.java).get()
    TestSuiteTestTask.configureDeviceInputs(
      task = defaultShardTask,
      providers = project.providers,
      runsOnDevices = true,
      deviceSerials = serials,
      shardPoolSizeProvider = { null },
    )
    assertThat(defaultShardTask.shardCount.get()).isEqualTo(1)
  }

  @Test
  fun metadataProperties_areInputsExceptRootProjectDir() {
    for (getter in listOf("getModulePath", "getTestedVariantName", "getTestSuiteName", "getTestSuiteTarget", "getRootProjectName")) {
      val method = TestSuiteTestTask::class.java.getMethod(getter)
      assertThat(method.getAnnotation(Input::class.java)).isNotNull()
      assertThat(method.getAnnotation(Optional::class.java)).isNotNull()
      assertThat(method.getAnnotation(Internal::class.java)).isNull()
    }
    val rootProjectDirGetter = TestSuiteTestTask::class.java.getMethod("getRootProjectDir")
    assertThat(rootProjectDirGetter.getAnnotation(Internal::class.java)).isNotNull()
    assertThat(rootProjectDirGetter.getAnnotation(Input::class.java)).isNull()
  }

  @Test
  fun agpTestSuiteInputParameter_usesClasspathNormalizationForClasspathTypes() {
    val paramClass = TestSuiteTestTask.AgpTestSuiteInputParameter::class.java
    assertThat(paramClass.getMethod("getType").getAnnotation(Input::class.java)).isNotNull()

    val fileCollectionGetter = paramClass.getMethod("getFileCollection")
    assertThat(fileCollectionGetter.getAnnotation(Internal::class.java)).isNotNull()
    assertThat(fileCollectionGetter.getAnnotation(InputFiles::class.java)).isNull()
    assertThat(fileCollectionGetter.getAnnotation(Classpath::class.java)).isNull()

    val classpathFilesGetter = paramClass.getMethod("getClasspathFiles")
    assertThat(classpathFilesGetter.getAnnotation(Classpath::class.java)).isNotNull()
    assertThat(classpathFilesGetter.getAnnotation(Optional::class.java)).isNotNull()
    assertThat(classpathFilesGetter.getAnnotation(PathSensitive::class.java)).isNull()

    val inputFilesGetter = paramClass.getMethod("getInputFiles")
    assertThat(inputFilesGetter.getAnnotation(InputFiles::class.java)).isNotNull()
    assertThat(inputFilesGetter.getAnnotation(Optional::class.java)).isNotNull()
    assertThat(inputFilesGetter.getAnnotation(PathSensitive::class.java).value).isEqualTo(PathSensitivity.RELATIVE)
    assertThat(inputFilesGetter.getAnnotation(Classpath::class.java)).isNull()

    val expectedClasspathTypes =
      setOf(
        AgpTestSuiteInputParameters.TEST_CLASSES,
        AgpTestSuiteInputParameters.TEST_CLASSPATH,
        AgpTestSuiteInputParameters.MAIN_CLASSES,
        AgpTestSuiteInputParameters.MAIN_CLASSPATH,
        AgpTestSuiteInputParameters.R_CLASS_JARS,
        AgpTestSuiteInputParameters.LAYOUTLIB_CLASSPATH,
      )
    assertThat(AgpTestSuiteInputParameters.values().filter(TestSuiteTestTask::isClasspathInputParameter))
      .containsExactlyElementsIn(expectedClasspathTypes)

    val project = ProjectFactory.project
    val files = project.files(folder.newFile("sample.jar"))
    for (type in AgpTestSuiteInputParameters.values()) {
      val parameter = TestSuiteTestTask.AgpTestSuiteInputParameter(type, files)
      assertThat(parameter.fileCollection).isSameInstanceAs(files)
      if (type in expectedClasspathTypes) {
        assertThat(parameter.classpathFiles).isSameInstanceAs(files)
        assertThat(parameter.inputFiles).isNull()
      } else {
        assertThat(parameter.classpathFiles).isNull()
        assertThat(parameter.inputFiles).isSameInstanceAs(files)
      }
    }
  }

  @Test
  fun testAdditionalInputsFileArgumentProvider() {
    val file = folder.newFile("additional_inputs.txt")

    val provider = AdditionalInputsFileArgumentProvider(file)

    assertThat(provider.asArguments()).containsExactly("-Dandroid.testSuite.testTaskAdditionalInputsFile=${file.absolutePath}")
    // Only the contents of the file are an input, not its location.
    val getter = AdditionalInputsFileArgumentProvider::class.java.getMethod("getAdditionalInputsFile")
    assertThat(getter.getAnnotation(InputFile::class.java)).isNotNull()
    assertThat(getter.getAnnotation(PathSensitive::class.java).value).isEqualTo(PathSensitivity.NONE)
  }

  @Test
  fun configureAdditionalInputsFile_resolvesRelativeAndAbsolutePathsAndIgnoresBlank() {
    val projectDir = folder.newFolder("additional-inputs-project")
    val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
    val relativeTarget = project.projectDir.resolve("config/additional_inputs.txt")
    val absoluteTarget = folder.newFile("absolute_additional_inputs.txt")

    val relativeTask = project.tasks.register("relativeAdditionalInputsTask", NoOpTestSuiteTestTask::class.java).get()
    TestSuiteTestTask.configureAdditionalInputsFile(relativeTask, project.layout.projectDirectory, "config/additional_inputs.txt")
    val relativeProvider = relativeTask.jvmArgumentProviders.filterIsInstance<AdditionalInputsFileArgumentProvider>().single()
    assertThat(relativeProvider.additionalInputsFile.absolutePath).isEqualTo(relativeTarget.absolutePath)
    assertThat(relativeProvider.asArguments())
      .containsExactly("-Dandroid.testSuite.testTaskAdditionalInputsFile=${relativeTarget.absolutePath}")

    val absoluteTask = project.tasks.register("absoluteAdditionalInputsTask", NoOpTestSuiteTestTask::class.java).get()
    TestSuiteTestTask.configureAdditionalInputsFile(absoluteTask, project.layout.projectDirectory, absoluteTarget.absolutePath)
    val absoluteProvider = absoluteTask.jvmArgumentProviders.filterIsInstance<AdditionalInputsFileArgumentProvider>().single()
    assertThat(absoluteProvider.additionalInputsFile.absolutePath).isEqualTo(absoluteTarget.absolutePath)

    val blankTask = project.tasks.register("blankAdditionalInputsTask", NoOpTestSuiteTestTask::class.java).get()
    TestSuiteTestTask.configureAdditionalInputsFile(blankTask, project.layout.projectDirectory, "   ")
    TestSuiteTestTask.configureAdditionalInputsFile(blankTask, project.layout.projectDirectory, null)
    assertThat(blankTask.jvmArgumentProviders.filterIsInstance<AdditionalInputsFileArgumentProvider>()).isEmpty()
  }

  @Test
  fun testJulConfigurationArgumentProvider() {
    val project = ProjectFactory.project
    val fileProvider = project.objects.fileProperty()
    val suppressProp = project.objects.property(Boolean::class.java)

    val provider = JulConfigurationArgumentProvider(fileProvider, suppressProp)
    // Unset julConfigurationFile is handled gracefully.
    assertThat(provider.asArguments()).isEmpty()

    val file = folder.newFile("logging.properties")
    fileProvider.fileValue(file)
    assertThat(provider.asArguments()).containsExactly("-Djava.util.logging.config.file=${file.absolutePath}")

    suppressProp.set(true)
    assertThat(provider.asArguments()).isEmpty()
  }

  @Test
  fun isJulConfigFileConfigured_respectsSystemPropertiesJvmArgsAndProviders() {
    val project = ProjectFactory.project
    val agpJulProvider =
      JulConfigurationArgumentProvider(
        project.objects.fileProperty().fileValue(folder.newFile("agp-logging.properties")),
        project.objects.property(Boolean::class.java),
      )
    val userJulProvider = CommandLineArgumentProvider { listOf("-Djava.util.logging.config.file=/custom/provider.properties") }

    assertThat(TestSuiteTestTask.isJulConfigFileConfigured(emptyMap(), emptyList(), listOf(agpJulProvider))).isFalse()
    assertThat(
        TestSuiteTestTask.isJulConfigFileConfigured(
          systemProperties = mapOf("java.util.logging.config.file" to "/custom/sysprop.properties"),
          jvmArgs = emptyList(),
          jvmArgumentProviders = listOf(agpJulProvider),
        )
      )
      .isTrue()
    assertThat(
        TestSuiteTestTask.isJulConfigFileConfigured(
          systemProperties = emptyMap(),
          jvmArgs = listOf("-Djava.util.logging.config.file=/custom/jvmarg.properties"),
          jvmArgumentProviders = listOf(agpJulProvider),
        )
      )
      .isTrue()
    assertThat(
        TestSuiteTestTask.isJulConfigFileConfigured(
          systemProperties = emptyMap(),
          jvmArgs = emptyList(),
          jvmArgumentProviders = listOf(agpJulProvider, userJulProvider),
        )
      )
      .isTrue()
  }

  @Test
  fun executeTests_userJvmArgJulConfig_suppressesDefaultAndCreatesLocalStateParentDir() {
    val coverageDir = folder.newFolder("jul-coverage")
    val reportDir = folder.newFolder("jul-report")
    val task = createConfiguredCoverageTask("userJvmArgJulConfigTask", coverageDir, reportDir)
    task.coverageEnabled.set(false)
    val nestedInputsFile = File(folder.newFolder("separate-local-state"), "nested/junit_inputs.txt")
    val julFile = File(folder.newFolder("unused-jul"), "logging.properties")
    task.engineInputPropertiesFiles.set(nestedInputsFile)
    task.julConfigurationFile.set(julFile)
    task.jvmArgs("-Djava.util.logging.config.file=/custom/logging.properties")

    task.executeTests()

    assertThat(nestedInputsFile.isFile).isTrue()
    assertThat(julFile.exists()).isFalse()
    assertThat(task.suppressDefaultJulConfiguration.get()).isTrue()
    assertThat(task.jvmArgumentProviders.filterIsInstance<JulConfigurationArgumentProvider>().single().asArguments()).isEmpty()
  }

  @Test
  fun testSuiteTestTask_passesJulConfigurationThroughArgumentProvider() {
    val task = ProjectFactory.project.tasks.register("julTestSuiteTestTask", NoOpTestSuiteTestTask::class.java).get()

    assertThat(task.jvmArgumentProviders.filterIsInstance<JulConfigurationArgumentProvider>()).hasSize(1)
    // The engine input properties and the logging configuration hold absolute paths, so they are local state rather than cached outputs.
    for (getter in listOf("getEngineInputPropertiesFiles", "getJulConfigurationFile")) {
      val method = TestSuiteTestTask::class.java.getMethod(getter)
      assertThat(method.getAnnotation(LocalState::class.java)).isNotNull()
      assertThat(method.getAnnotation(OutputFile::class.java)).isNull()
    }
  }

  @Test
  fun resolveConfiguredJunitReportingOutputDir_respectsUserOverridesAndJvmArgPrecedence() {
    val workDir = folder.newFolder("work")
    val absDir = folder.newFolder("custom-otr")

    assertThat(TestSuiteTestTask.resolveConfiguredJunitReportingOutputDir(emptyMap(), emptyList(), workDir)).isNull()
    assertThat(
        TestSuiteTestTask.resolveConfiguredJunitReportingOutputDir(
          mapOf("junit.platform.reporting.output.dir" to "   "),
          emptyList(),
          workDir,
        )
      )
      .isNull()

    assertThat(
        TestSuiteTestTask.resolveConfiguredJunitReportingOutputDir(
          mapOf("junit.platform.reporting.output.dir" to "build/otr"),
          emptyList(),
          workDir,
        )
      )
      .isEqualTo(workDir.resolve("build/otr"))

    assertThat(
        TestSuiteTestTask.resolveConfiguredJunitReportingOutputDir(
          mapOf("junit.platform.reporting.output.dir" to "build/ignored"),
          listOf("-Djunit.platform.reporting.output.dir=build/earlier", "-Djunit.platform.reporting.output.dir=${absDir.absolutePath}"),
          workDir,
        )
      )
      .isEqualTo(absDir)

    val project = ProjectFactory.project
    val agpDefaultDir = folder.newFolder("agp-default-attachments")
    val agpProvider =
      JunitAttachmentsArgumentProvider(
        project.objects.directoryProperty().fileValue(agpDefaultDir),
        project.objects.property(Boolean::class.java),
      )
    val userProvider = CommandLineArgumentProvider { listOf("-Djunit.platform.reporting.output.dir=build/user-provider-otr") }

    assertThat(
        TestSuiteTestTask.resolveConfiguredJunitReportingOutputDir(
          systemProperties = emptyMap(),
          jvmArgs = emptyList(),
          workingDir = workDir,
          jvmArgumentProviders = listOf(agpProvider),
        )
      )
      .isNull()

    assertThat(
        TestSuiteTestTask.resolveConfiguredJunitReportingOutputDir(
          systemProperties = mapOf("junit.platform.reporting.output.dir" to "build/from-sysprop"),
          jvmArgs = listOf("-Djunit.platform.reporting.output.dir=${absDir.absolutePath}"),
          workingDir = workDir,
          jvmArgumentProviders = listOf(agpProvider, userProvider),
        )
      )
      .isEqualTo(workDir.resolve("build/user-provider-otr"))
  }

  @Test
  fun buildTestsRegexFromFilter_translatesGradlePatterns() {
    fun matches(regex: String, testId: String): Boolean = Pattern.compile(regex).matcher(testId).find()

    assertThat(TestSuiteTestTask.buildTestsRegexFromFilter(emptySet(), emptySet(), emptySet())).isNull()
    assertThat(TestSuiteTestTask.buildTestsRegexFromFilter(setOf("*"), setOf("*"), emptySet())).isNull()

    val exactClass = TestSuiteTestTask.buildTestsRegexFromFilter(emptySet(), setOf("com.example.MyTest"), emptySet())!!
    assertThat(matches(exactClass, "com.example.MyTest#testOne")).isTrue()
    assertThat(matches(exactClass, "com.example.MyTestOther#testOne")).isFalse()

    val classAndMethod = TestSuiteTestTask.buildTestsRegexFromFilter(emptySet(), setOf("com.example.MyTest.testOne"), emptySet())!!
    assertThat(matches(classAndMethod, "com.example.MyTest#testOne")).isTrue()
    assertThat(matches(classAndMethod, "com.example.MyTest#testOne[alpha]")).isTrue()
    assertThat(matches(classAndMethod, "com.example.MyTest#testOneMore")).isFalse()

    val paramVariant = TestSuiteTestTask.buildTestsRegexFromFilter(emptySet(), setOf("com.example.MyTest.testOne[alpha]"), emptySet())!!
    assertThat(matches(paramVariant, "com.example.MyTest#testOne[alpha]")).isTrue()
    assertThat(matches(paramVariant, "com.example.MyTest#testOne[beta]")).isFalse()

    val simpleClass = TestSuiteTestTask.buildTestsRegexFromFilter(emptySet(), setOf("MyTest"), emptySet())!!
    assertThat(matches(simpleClass, "com.example.MyTest#testOne")).isTrue()
    assertThat(matches(simpleClass, "com.example.OtherMyTest#testOne")).isFalse()

    val simpleClassAndMethod = TestSuiteTestTask.buildTestsRegexFromFilter(emptySet(), setOf("MyTest.testOne"), emptySet())!!
    assertThat(matches(simpleClassAndMethod, "com.example.MyTest#testOne")).isTrue()

    val upperCaseMethod = TestSuiteTestTask.buildTestsRegexFromFilter(emptySet(), setOf("com.example.MyTest.Given_when_then"), emptySet())!!
    assertThat(matches(upperCaseMethod, "com.example.MyTest#Given_when_then")).isTrue()

    val wildcardClassAndMethod = TestSuiteTestTask.buildTestsRegexFromFilter(emptySet(), setOf("*MyTest.test*"), emptySet())!!
    assertThat(matches(wildcardClassAndMethod, "com.example.MyTest#testOne")).isTrue()
    assertThat(matches(wildcardClassAndMethod, "com.example.MyTest#other")).isFalse()

    val lowerCaseName = TestSuiteTestTask.buildTestsRegexFromFilter(emptySet(), setOf("testOne"), emptySet())!!
    assertThat(matches(lowerCaseName, "com.example.MyTest#testOne")).isFalse()

    val pkgWildcard = TestSuiteTestTask.buildTestsRegexFromFilter(emptySet(), setOf("com.example.*"), emptySet())!!
    assertThat(matches(pkgWildcard, "com.example.MyTest#testOne")).isTrue()
    assertThat(matches(pkgWildcard, "com.example.sub.MyTest#testOne")).isTrue()
    assertThat(matches(pkgWildcard, "com.other.MyTest#testOne")).isFalse()

    val nestedClass = TestSuiteTestTask.buildTestsRegexFromFilter(emptySet(), setOf("com.example.Outer\$Inner.testOne"), emptySet())!!
    assertThat(matches(nestedClass, "com.example.Outer\$Inner#testOne")).isTrue()

    val intersectedAndExcluded =
      TestSuiteTestTask.buildTestsRegexFromFilter(
        includePatterns = setOf("com.example.*"),
        commandLineIncludePatterns = setOf("*MyTest*"),
        excludePatterns = setOf("com.example.MyTest.flakyTest"),
      )!!
    assertThat(matches(intersectedAndExcluded, "com.example.MyTest#stableTest")).isTrue()
    assertThat(matches(intersectedAndExcluded, "com.example.MyTest#flakyTest")).isFalse()
    assertThat(matches(intersectedAndExcluded, "com.other.MyTest#stableTest")).isFalse()
  }

  @Test
  fun resolveTargetDevices_resolvesLocalDevicesAndGroupsAndDeduplicates() {
    val dslServices = createDslServices()
    val managedDevices = ManagedDevices(dslServices)
    val pixel6 = managedDevices.localDevices.create("pixel6") { it.device = "Pixel 6" }
    val pixel8 = managedDevices.localDevices.create("pixel8") { it.device = "Pixel 8" }
    managedDevices.groups.create("phones") {
      it.targetDevices.add(pixel6)
      it.targetDevices.add(pixel8)
    }

    val resolved = managedDevices.resolveTargetDevices(listOf("phones", "pixel6"))
    assertThat(resolved.map { it.name }).containsExactly("pixel6", "pixel8").inOrder()

    val missing = assertFailsWith<InvalidUserDataException> { managedDevices.resolveTargetDevices(listOf("unknownGroup")) }
    assertThat(missing.message).contains("Target device or device group 'unknownGroup' was not found")
  }

  @Test
  fun coverageReportPath_testSuite_isPerVariantAndTarget() {
    assertThat(TestSuiteTestTask.coverageReportPath("coverageRepro", "demoDebug", "host"))
      .isEqualTo("reports/coverage/testSuites/coverageRepro/demoDebug/host")
    assertThat(TestSuiteTestTask.coverageReportPath("coverageRepro", "prodDebug", "host"))
      .isEqualTo("reports/coverage/testSuites/coverageRepro/prodDebug/host")
    assertThat(TestSuiteTestTask.coverageReportPath("coverageRepro", "demoDebug", "device"))
      .isEqualTo("reports/coverage/testSuites/coverageRepro/demoDebug/device")
  }

  @Test
  fun coverageReportPath_builtInAndroidTest_isPerVariantAndTarget() {
    assertThat(TestSuiteTestTask.coverageReportPath(CONNECTED_TEST_TEST_SUITE_NAME, "debug", CONNECTED_TEST_TEST_SUITE_TARGET_NAME))
      .isEqualTo("reports/coverage/testSuites/androidTest/debug/connected")
    // The managed device tasks use the device name as target.
    assertThat(TestSuiteTestTask.coverageReportPath(CONNECTED_TEST_TEST_SUITE_NAME, "demoDebug", "pixel6"))
      .isEqualTo("reports/coverage/testSuites/androidTest/demoDebug/pixel6")
  }

  @Test
  fun coverageReportPath_differentTasks_neverShareDirectories() {
    val reportPaths =
      listOf(
        // A test suite on two variants and two targets.
        TestSuiteTestTask.coverageReportPath("coverageRepro", "demoDebug", "host"),
        TestSuiteTestTask.coverageReportPath("coverageRepro", "prodDebug", "host"),
        TestSuiteTestTask.coverageReportPath("coverageRepro", "demoDebug", "device"),
        TestSuiteTestTask.coverageReportPath("coverageRepro", "prodDebug", "device"),
        // Another test suite.
        TestSuiteTestTask.coverageReportPath("other", "demoDebug", "host"),
        // The built-in androidTest tasks, on connected devices and on a managed device.
        TestSuiteTestTask.coverageReportPath(CONNECTED_TEST_TEST_SUITE_NAME, "demoDebug", CONNECTED_TEST_TEST_SUITE_TARGET_NAME),
        TestSuiteTestTask.coverageReportPath(CONNECTED_TEST_TEST_SUITE_NAME, "prodDebug", CONNECTED_TEST_TEST_SUITE_TARGET_NAME),
        TestSuiteTestTask.coverageReportPath(CONNECTED_TEST_TEST_SUITE_NAME, "demoDebug", "pixel6"),
      )

    assertThat(reportPaths).containsNoDuplicates()
  }

  @Test
  fun coverageReportPath_neverOverlapsJacocoReportDirectories() {
    // The JaCoCo report tasks write to reports/coverage/<test component prefix>/..., for example
    // reports/coverage/androidTest/debug/connected, or reports/coverage/androidTest/connected in Kotlin Multiplatform modules.
    val jacocoReportRoots =
      listOf(ComponentType.UNIT_TEST_PREFIX, ComponentType.ANDROID_TEST_PREFIX, ComponentType.SCREENSHOT_TEST_PREFIX).map {
        "reports/coverage/$it"
      }
    val reportPaths =
      listOf(
        TestSuiteTestTask.coverageReportPath(CONNECTED_TEST_TEST_SUITE_NAME, "debug", CONNECTED_TEST_TEST_SUITE_TARGET_NAME),
        TestSuiteTestTask.coverageReportPath(CONNECTED_TEST_TEST_SUITE_NAME, "demoDebug", CONNECTED_TEST_TEST_SUITE_TARGET_NAME),
        TestSuiteTestTask.coverageReportPath(CONNECTED_TEST_TEST_SUITE_NAME, "debug", "pixel6"),
        TestSuiteTestTask.coverageReportPath("coverageRepro", "demoDebug", "host"),
        // Screenshot test suites are usually named like the screenshot test component.
        TestSuiteTestTask.coverageReportPath(ComponentType.SCREENSHOT_TEST_PREFIX, "debug", "host"),
      )

    val overlappingPaths = reportPaths.flatMap { path ->
      jacocoReportRoots.filter { root -> path.isSameOrInside(root) || root.isSameOrInside(path) }.map { "$path overlaps $it" }
    }
    assertThat(overlappingPaths).isEmpty()
  }

  /** Whether this directory path is [other] or a directory inside it. */
  private fun String.isSameOrInside(other: String) = this == other || startsWith("$other/")

  /** Records whether the connected devices were queried. */
  private class RecordingDeviceProvider : DeviceProvider() {
    var initCalled = false

    override fun getName() = "recording"

    override fun init() {
      initCalled = true
    }

    override fun terminate() {}

    override fun getDevices(): List<DeviceConnector> = emptyList()

    override fun getTimeoutInMs() = 0

    override fun isConfigured() = true
  }

  @Test
  fun buildSuiteEnvironmentProperties_resolvesManifestMetadataUnescapesLabelAndMergesExtraProperties() {
    val manifestFile = folder.newFile("AndroidManifest.xml")
    manifestFile.writeText(
      """
      <?xml version="1.0" encoding="utf-8"?>
      <manifest xmlns:android="http://schemas.android.com/apk/res/android"
          package="com.example.journalingapp"
          android:versionCode="12"
          android:versionName="1.2.0">
          <uses-sdk android:targetSdkVersion="33" />
          <application android:label="@string/app_name" />
      </manifest>
      """
        .trimIndent()
    )

    val debugRes = folder.newFolder("debugRes")
    val mainRes = folder.newFolder("mainRes")
    // Localized values-af in higher-priority overlay must NOT beat unqualified values/ in mainRes.
    debugRes.resolve("values-af").apply {
      mkdirs()
      resolve("strings.xml").writeText("<resources><string name=\"app_name\">VerkeerdeNaam</string></resources>")
    }
    mainRes.resolve("values").apply {
      mkdirs()
      resolve("strings.xml").writeText("<resources><string name=\"app_name\">\"User\\'s \\\"Journaling\\\" \\\\ App\"</string></resources>")
    }

    val genericProps =
      SuiteEnvironmentMetadataExtractor.buildSuiteEnvironmentProperties(
        suiteType = null,
        testedApplicationId = "com.example.journalingapp.debug",
        agpVersion = "9.6.0-dev",
        gradleVersion = "9.8.0",
        testLibraryVersion = null,
        runner = "junit-jupiter",
        manifestMetadata = SuiteEnvironmentMetadataExtractor.parseMergedManifest(manifestFile, emptyList()),
      )
    assertThat(genericProps).doesNotContainKey("suiteType")
    assertThat(genericProps).doesNotContainKey("allowBackup")
    assertThat(genericProps).doesNotContainKey("applicationName")
    assertThat(genericProps["targetSdkVersion"]).isEqualTo("33")

    val enrichedProps =
      SuiteEnvironmentMetadataExtractor.buildSuiteEnvironmentProperties(
        suiteType = "androidx.test.backup",
        testedApplicationId = "com.example.journalingapp.debug",
        agpVersion = "9.6.0-dev",
        gradleVersion = "9.8.0",
        testLibraryVersion = "1.0.0-alpha04",
        runner = "junit-jupiter",
        manifestMetadata = SuiteEnvironmentMetadataExtractor.parseMergedManifest(manifestFile, listOf(debugRes, mainRes)),
        extraProperties = mapOf("allowBackup" to "true", "blankIgnored" to "   "),
      )
    assertThat(enrichedProps["suiteType"]).isEqualTo("androidx.test.backup")
    assertThat(enrichedProps["applicationId"]).isEqualTo("com.example.journalingapp.debug")
    assertThat(enrichedProps["applicationName"]).isEqualTo("User's \"Journaling\" \\ App")
    assertThat(enrichedProps["versionName"]).isEqualTo("1.2.0")
    assertThat(enrichedProps["versionCode"]).isEqualTo("12")
    assertThat(enrichedProps["targetSdkVersion"]).isEqualTo("33")
    assertThat(enrichedProps["agpVersion"]).isEqualTo("9.6.0-dev")
    assertThat(enrichedProps["gradleVersion"]).isEqualTo("9.8.0")
    assertThat(enrichedProps["testLibraryVersion"]).isEqualTo("1.0.0-alpha04")
    assertThat(enrichedProps["runner"]).isEqualTo("junit-jupiter")
    assertThat(enrichedProps["allowBackup"]).isEqualTo("true")
    assertThat(enrichedProps).doesNotContainKey("blankIgnored")
  }

  @Test
  fun executeTests_coverageEnabledWithIncompleteOnDeviceFiles_cleansReportDirAndLogsWarning() {
    val staleReportDir = folder.newFolder("staleReport").apply { resolve("report.xml").writeText("<report/>") }
    val coverageDir = folder.newFolder("coverage").apply { resolve("stale.ec").writeText("stale") }
    val task = createConfiguredCoverageTask("testDeviceSuiteDebugTest", coverageDir, staleReportDir)
    task.onRun = { coverageDir.apply { mkdirs() }.resolve("coverage_hits.pb").writeText("partial") }

    task.executeTests()

    assertThat(staleReportDir.exists()).isFalse()
    val captor = argumentCaptor<String>()
    verify(task.testLogger).warn(captor.capture())
    assertThat(captor.allValues.single())
      .contains("No code coverage data was collected for test suite 'deviceSuite' (task ':testDeviceSuiteDebugTest'): Incomplete on-device")
  }

  @Test
  fun executeTests_nonDebuggablePackageWarning_doesNotLogDuplicateEmptyCoverageWarning() {
    val reportDir = folder.newFolder("report")
    val coverageDir = folder.newFolder("coverage")
    val task = createConfiguredCoverageTask("testNonDebuggableSuiteDebugTest", coverageDir, reportDir)
    task.onRun = { coverageDir.apply { mkdirs() }.resolve("coverage.ec").writeText("run-as: package not debuggable: com.example.app\n") }

    task.executeTests()

    val captor = argumentCaptor<String>()
    verify(task.testLogger).warn(captor.capture())
    assertThat(captor.allValues).containsExactly("Cannot collect code coverage because tested package 'com.example.app' is not debuggable.")
  }

  @Test
  fun executeTests_hybridSuiteWithIncompleteOnDevicePbFiles_warnsWhileSubmittingHostCoverage() {
    val reportDir = folder.newFolder("hybridReport")
    val coverageDir = folder.newFolder("hybridCoverage")
    val task = createConfiguredCoverageTask("testHybridSuiteDebugTest", coverageDir, reportDir)
    val workQueue = mock<WorkQueue>()
    whenever(task.workerExecutor.classLoaderIsolation(any())).thenReturn(workQueue)
    task.onRun = {
      coverageDir.mkdirs()
      coverageDir.resolve("testHybridSuiteDebugTest.exec").writeText("")
      coverageDir.resolve("coverage_hits.pb").writeText("partial")
    }

    task.executeTests()

    verify(workQueue).submit(any<Class<TestSuiteCoverageWorkAction>>(), any())
    val captor = argumentCaptor<String>()
    verify(task.testLogger).warn(captor.capture())
    assertThat(captor.allValues.single()).contains("partial on-device coverage was skipped")
  }

  @Test
  fun executeTests_jacocoCoverageOfSeveralDevices_reportsTheCoverageOfEveryDevice() {
    assertReportsCoverageOfEveryDevice("testJacocoDevicesSuiteDebugTest", "coverage.ec")
  }

  @Test
  fun executeTests_onDeviceCoverageOfSeveralDevices_reportsTheCoverageOfEveryDevice() {
    assertReportsCoverageOfEveryDevice("testOnDeviceDevicesSuiteDebugTest", "coverage_metadata.pb", "coverage_hits.pb")
  }

  /**
   * Asserts that the task reports the coverage of the files with [coverageFileNames] of every device of a run. The test engine gives each
   * device of a run a subdirectory of the coverage directory, which the device pulls its coverage files into.
   */
  private fun assertReportsCoverageOfEveryDevice(taskName: String, vararg coverageFileNames: String) {
    val coverageDir = folder.newFolder("coverage")
    val task = createConfiguredCoverageTask(taskName, coverageDir, folder.newFolder("report"))
    task.rootProjectName.set("root")
    val workQueue = mock<WorkQueue>()
    whenever(task.workerExecutor.classLoaderIsolation(any())).thenReturn(workQueue)
    val coverageFiles =
      listOf("device-1", "device-2").flatMap { device -> coverageFileNames.map { File(coverageDir, "$device/coverage_data/$it") } }
    // The task checks the header of JaCoCo's execution data files and doesn't read the files of the on-device agent, so the header is
    // enough for the files of both.
    val jacocoHeader = byteArrayOf(0x01, 0xC0.toByte(), 0xC0.toByte(), 0x10, 0x07)
    task.onRun = { coverageFiles.forEach { it.apply { parentFile.mkdirs() }.writeBytes(jacocoHeader) } }

    task.executeTests()

    val setParameters = argumentCaptor<Action<TestSuiteCoverageWorkParameters>>()
    verify(workQueue).submit(any<Class<TestSuiteCoverageWorkAction>>(), setParameters.capture())
    val parameters = ProjectFactory.project.objects.newInstance(TestSuiteCoverageWorkParameters::class.java)
    setParameters.firstValue.execute(parameters)
    assertThat(parameters.coverageFiles.files).containsExactlyElementsIn(coverageFiles)
  }

  @Test
  fun buildNoCoverageWarning_explainsConfigApiAndFallbackReasons() {
    assertThat(TestSuiteTestTask.containsInstrumentationArgKey("""foo=bar\\,tests_regex=.*""", "tests_regex")).isTrue()
    val task = ProjectFactory.project.tasks.register("testSuite", TestSuiteTestTask::class.java).get()
    task.testSuiteName.set("s")
    task.hasDeviceTests.set(true)
    val otf = mapOf("com.android.agp.test.COVERAGE_TYPE" to "ON_THE_FLY")
    val clear = mapOf("android-test.instrumentation-args" to "clearPackageData=false,clearPackageData=TRUE")
    val failIfQueried: () -> List<Int?> = { error("API level should not be queried") }
    assertThat(task.buildNoCoverageWarning(otf, { listOf(26) })).contains("runs API 26")
    assertThat(task.buildNoCoverageWarning(otf, { listOf(26, 34) })).doesNotContain("runs API")
    assertThat(task.buildNoCoverageWarning(otf, { listOf(26, null) })).doesNotContain("runs API")
    assertThat(task.buildNoCoverageWarning(emptyMap(), failIfQueried)).contains("no tests ran")
    task.executionMode.set("ANDROIDX_TEST_ORCHESTRATOR")
    assertThat(task.buildNoCoverageWarning(otf + clear, failIfQueried)).contains("clears the app data directory")
    assertThat(task.buildNoCoverageWarning(clear, failIfQueried)).contains("unless 'useTestStorageService=true' is enabled")
    assertThat(task.buildNoCoverageWarning(clear + ("android-test.use-test-storage-service" to "true"), failIfQueried))
      .contains("no tests ran")
    task.hasDeviceTests.set(false)
    assertThat(task.buildNoCoverageWarning(clear + ("android-test.use-test-storage-service" to "true"), failIfQueried))
      .contains("JaCoCo agent")
  }

  @Test
  fun extractCoverageWarningFromEngineLog_prioritizesCoverageErrors() {
    val log = folder.newFile("engine.log")
    log.writeText(
      """
      Nov 18, 2026 4:40:00 AM com.android.tools.androidtest.testengine.collector.AndroidAdditionalTestOutputCollector pullDirectory
      WARNING: Failed to list /sdcard/Android/media/com.example.coverage/additional_test_output
      Nov 18, 2026 4:40:01 AM com.android.tools.androidtest.testengine.collector.AndroidTestCoverageCollector removeClassList
      WARNING: Failed to remove the coverage class list from device.
      """
        .trimIndent()
    )
    assertThat(TestSuiteTestTask.extractCoverageWarningFromEngineLog(log)).isNull()

    log.writeText(
      """
      Nov 18, 2026 4:40:01 AM com.android.tools.androidtest.testengine.collector.CoverageAgentExtractor extractAgentIfNeeded
      WARNING: Cannot collect code coverage because tested package 'com.example.app' is not debuggable.
      Nov 18, 2026 4:40:02 AM com.android.tools.androidtest.testengine.collector.CoverageAgentExtractor extractAgentIfNeeded
      SEVERE: Extraction Failed - ${"\u001B"}[31mCould not resolve data directory via run-as.
      """
        .trimIndent()
    )
    assertThat(TestSuiteTestTask.extractCoverageWarningFromEngineLog(log))
      .isEqualTo("Extraction Failed -  [31mCould not resolve data directory via run-as.")
    log.writeText("WARNING: useTestStorageService is requested but TestStorageService is not installed on device.")
    assertThat(TestSuiteTestTask.extractCoverageWarningFromEngineLog(log)).contains("TestStorageService is not installed")
  }

  @Test
  fun configureJacocoAgent_collectsHostCoverage_instrumentsClassesWithoutACodeSource() {
    val jacoco = jacocoOfConfiguredTask(collectsHostCoverage = true)

    assertThat(jacoco.isEnabled).isTrue()
    // E.g. the tested classes that Robolectric defines.
    assertThat(jacoco.isIncludeNoLocationClasses).isTrue()
    assertThat(jacoco.excludes).containsExactly("jdk.internal.*")
  }

  @Test
  fun configureJacocoAgent_collectsHostCoverage_keepsTheExcludesOfTheBuild() {
    assertThat(jacocoOfConfiguredTask(collectsHostCoverage = true, excludes = listOf("com.example.Generated*")).excludes)
      .containsExactly("com.example.Generated*", "jdk.internal.*")
      .inOrder()
    assertThat(jacocoOfConfiguredTask(collectsHostCoverage = true, excludes = listOf("jdk.internal.*", "com.example.Generated*")).excludes)
      .containsExactly("jdk.internal.*", "com.example.Generated*")
      .inOrder()
  }

  @Test
  fun configureJacocoAgent_noHostCoverage_disablesTheAgent() {
    val jacoco = jacocoOfConfiguredTask(collectsHostCoverage = false)

    assertThat(jacoco.isEnabled).isFalse()
    assertThat(jacoco.isIncludeNoLocationClasses).isFalse()
    assertThat(jacoco.excludes).isEmpty()
  }

  @Test
  fun configureJacocoAgent_deferredJacocoPlugin_configuresOnceApplied() {
    val project = ProjectBuilder.builder().withProjectDir(folder.newFolder()).build()
    val task = project.tasks.register("testSuite", TestSuiteTestTask::class.java)

    TestSuiteTestTask.configureJacocoAgent(project, task, collectsHostCoverage = true)
    project.pluginManager.apply(JacocoPlugin::class.java)

    val jacoco = task.get().extensions.getByType(JacocoTaskExtension::class.java)
    assertThat(jacoco.isEnabled).isTrue()
    assertThat(jacoco.isIncludeNoLocationClasses).isTrue()
    assertThat(jacoco.excludes).containsExactly("jdk.internal.*")
  }

  @Test
  fun configureCoverageOfRenderedPreviews_wiresDumpDirLazilyAndTracksOverrides() {
    for (applyPluginFirst in listOf(true, false)) {
      val project = ProjectBuilder.builder().withProjectDir(folder.newFolder()).build()
      if (applyPluginFirst) {
        project.pluginManager.apply(JacocoPlugin::class.java)
      }
      val taskProvider = project.tasks.register("testScreenshot", TestSuiteTestTask::class.java)
      val defaultDumpDir = project.layout.buildDirectory.dir("intermediates/test_suite_coverage_class_dump/default")

      TestSuiteTestTask.configureCoverageOfRenderedPreviews(project, taskProvider, defaultDumpDir)
      if (!applyPluginFirst) {
        project.pluginManager.apply(JacocoPlugin::class.java)
      }

      val task = taskProvider.get()
      val jacoco = task.extensions.getByType(JacocoTaskExtension::class.java)
      assertThat(jacoco.classDumpDirectory.get().asFile).isEqualTo(defaultDumpDir.get().asFile)
      assertThat(task.coverageClassDumpDir.get().asFile).isEqualTo(defaultDumpDir.get().asFile)

      // A later build-script override on the JaCoCo extension stays in lockstep with coverageClassDumpDir.
      val customDumpDir = folder.newFolder()
      jacoco.classDumpDirectory.set(customDumpDir)
      assertThat(task.coverageClassDumpDir.get().asFile).isEqualTo(customDumpDir)

      // Direct mutation of coverageClassDumpDir is disallowed so jacoco.classDumpDirectory stays the single source of truth.
      assertFailsWith<IllegalStateException> { task.coverageClassDumpDir.set(folder.newFolder()) }
    }
  }

  @Test
  fun executeTests_clearsStaleCoverageClassDumpDirAndForwardsToWorkAction() {
    val reportDir = folder.newFolder("screenshotReport")
    val coverageDir = folder.newFolder("screenshotCoverage")
    val dumpDir = folder.newFolder("screenshotClassDump")
    val staleDump =
      File(dumpDir, "com/example/Stale.0000000000000001.class").apply {
        parentFile.mkdirs()
        writeText("stale")
      }
    val freshDump = File(dumpDir, "com/example/Fresh.0000000000000002.class")
    val task = createConfiguredCoverageTask("testScreenshotSuiteDebugTest", coverageDir, reportDir)
    task.rootProjectName.set("root")
    task.rootProjectDir.set(folder.newFolder("rootProject"))
    task.coverageClassDumpDir.set(dumpDir)
    val workQueue = mock<WorkQueue>()
    whenever(task.workerExecutor.classLoaderIsolation(any())).thenReturn(workQueue)
    task.onRun = {
      assertThat(staleDump.exists()).isFalse()
      coverageDir.mkdirs()
      coverageDir.resolve("testScreenshotSuiteDebugTest.exec").writeText("")
      freshDump.parentFile.mkdirs()
      freshDump.writeText("fresh")
    }

    task.executeTests()

    val actionCaptor = argumentCaptor<Action<TestSuiteCoverageWorkParameters>>()
    verify(workQueue).submit(any<Class<TestSuiteCoverageWorkAction>>(), actionCaptor.capture())
    val params = ProjectFactory.project.objects.newInstance(TestSuiteCoverageWorkParameters::class.java)
    actionCaptor.firstValue.execute(params)
    assertThat(params.classDumpDirs.files).containsExactly(dumpDir)
  }

  @Test
  fun writeCoverageMetadata_roundTripsThroughParseMetadata() {
    val coverageDir = File(folder.root, "nested/coverage")
    val metadataFile =
      TestSuiteTestTask.writeCoverageMetadata(
        directory = coverageDir,
        modulePath = ":app",
        testedVariantName = "debug",
        testSuiteName = CONNECTED_TEST_TEST_SUITE_NAME,
        testSuiteTarget = "pixel6",
        jacocoVersion = "0.8.14",
      )

    assertThat(metadataFile).isEqualTo(File(coverageDir, TestSuiteTestTask.TEST_SUITE_METADATA_FILE))
    assertThat(metadataFile.exists()).isTrue()
    assertThat(TestSuiteTestTask.parseMetadata(metadataFile))
      .containsExactlyEntriesIn(
        mapOf(
          TestSuiteTestTask.TEST_SUITE_METADATA_MODULE_KEY to ":app",
          TestSuiteTestTask.TEST_SUITE_METADATA_VARIANT_KEY to "debug",
          TestSuiteTestTask.TEST_SUITE_METADATA_SUITE_KEY to CONNECTED_TEST_TEST_SUITE_NAME,
          TestSuiteTestTask.TEST_SUITE_METADATA_TARGET_KEY to "pixel6",
        )
      )
    assertThat(metadataFile.readLines()).contains("${TestSuiteTestTask.TEST_SUITE_METADATA_JACOCO_VERSION_KEY}=0.8.14")
  }

  @Test
  fun parseCoverageMetadata_roundTripsWriteCoverageMetadata() {
    val coverageDir = File(folder.root, "nested/parsed")
    val metadataFile =
      TestSuiteTestTask.writeCoverageMetadata(
        directory = coverageDir,
        modulePath = ":app",
        testedVariantName = "debug",
        testSuiteName = CONNECTED_TEST_TEST_SUITE_NAME,
        testSuiteTarget = "pixel6",
        jacocoVersion = "0.8.14",
      )

    assertThat(TestSuiteTestTask.parseCoverageMetadata(metadataFile))
      .isEqualTo(
        TestSuiteTestTask.Companion.CoverageDataMetadata(
          modulePath = ":app",
          testedVariantName = "debug",
          testSuiteName = CONNECTED_TEST_TEST_SUITE_NAME,
          testTarget = "pixel6",
          jacocoVersion = "0.8.14",
        )
      )
  }

  @Test
  fun parseCoverageMetadata_defaultsMissingTargetAndAllowsBlankOrMissingJacocoVersion() {
    val metadataFile = folder.newFile("metadata-defaults.txt")
    metadataFile.writeText(
      """
      malformed-line-without-equals
       modulePath = :lib 
      testedVariantName=debug
      testSuiteName=UnitTest
      jacocoVersion=   
      """
        .trimIndent()
    )

    assertThat(TestSuiteTestTask.parseCoverageMetadata(metadataFile))
      .isEqualTo(
        TestSuiteTestTask.Companion.CoverageDataMetadata(
          modulePath = ":lib",
          testedVariantName = "debug",
          testSuiteName = "UnitTest",
          testTarget = "unknown_target",
          jacocoVersion = null,
        )
      )

    metadataFile.writeText("modulePath=:lib\ntestedVariantName=debug\ntestSuiteName=UnitTest\n")
    assertThat(TestSuiteTestTask.parseCoverageMetadata(metadataFile)?.jacocoVersion).isNull()
  }

  @Test
  fun parseCoverageMetadata_missingFileOrRequiredKeys_returnsNull() {
    assertThat(TestSuiteTestTask.parseCoverageMetadata(File(folder.root, "does-not-exist.txt"))).isNull()

    val missingSuite = folder.newFile("metadata-missing-suite.txt")
    missingSuite.writeText("modulePath=:app\ntestedVariantName=debug\n")
    assertThat(TestSuiteTestTask.parseCoverageMetadata(missingSuite)).isNull()

    val blankVariant = folder.newFile("metadata-blank-variant.txt")
    blankVariant.writeText("modulePath=:app\ntestedVariantName=  \ntestSuiteName=UnitTest\n")
    assertThat(TestSuiteTestTask.parseCoverageMetadata(blankVariant)).isNull()

    val missingModule = folder.newFile("metadata-missing-module.txt")
    missingModule.writeText("testedVariantName=debug\ntestSuiteName=UnitTest\n")
    assertThat(TestSuiteTestTask.parseCoverageMetadata(missingModule)).isNull()
  }

  @Test
  fun managedDeviceTestSuiteCreationAction_handleProvider_deviceTest_publishesCoverageToTestSuiteCodeCoverage() {
    val project = ProjectBuilder.builder().withProjectDir(folder.newFolder()).build()
    val mainVariantArtifacts = ArtifactsImpl(project, "debug")
    val deviceTestArtifacts = ArtifactsImpl(project, "debugAndroidTest")
    val deviceTestCreationConfig = mock<DeviceTestCreationConfig>(defaultAnswer = RETURNS_DEEP_STUBS)
    whenever(deviceTestCreationConfig.computeTaskNameInternal(any(), any())).thenReturn("device1DebugAndroidTest")
    whenever(deviceTestCreationConfig.artifacts).thenReturn(deviceTestArtifacts)
    whenever(deviceTestCreationConfig.mainVariant.artifacts).thenReturn(mainVariantArtifacts)
    whenever(deviceTestCreationConfig.codeCoverageEnabled).thenReturn(true)

    val coverageOutputDir = folder.newFolder("coverageOutputDir")
    val action =
      TestSuiteTestTask.ManagedDeviceTestSuiteCreationAction(
        creationConfig = deviceTestCreationConfig,
        device = ManagedVirtualDevice("device1"),
        testData = mock<TestData>(),
        testResultOutputDir = folder.newFolder("resultsDir"),
        testReportOutputDir = folder.newFolder("reportsDir"),
        additionalTestOutputDir = folder.newFolder("additionalTestOutputDir"),
        coverageOutputDir = coverageOutputDir,
      )

    val taskProvider = project.tasks.register(action.name, action.type)
    action.handleProvider(taskProvider)

    val expectedCoverageDir =
      project.layout.buildDirectory
        .dir("intermediates/test_suite_code_coverage/debug/device1DebugAndroidTest/testSuiteName/androidTest/testTarget/device1")
        .get()
        .asFile
    assertThat(mainVariantArtifacts.getAll(InternalMultipleArtifactType.TEST_SUITE_CODE_COVERAGE).get().map { it.asFile })
      .containsExactly(expectedCoverageDir)
    assertThat(deviceTestArtifacts.get(InternalArtifactType.MANAGED_DEVICE_CODE_COVERAGE).get().asFile).isEqualTo(expectedCoverageDir)
  }

  @Test
  fun managedDeviceTestSuiteCreationAction_handleProvider_separateTestModule_doesNotPublishToTestSuiteCodeCoverage() {
    val project = ProjectBuilder.builder().withProjectDir(folder.newFolder()).build()
    val testVariantArtifacts = ArtifactsImpl(project, "debug")
    val testVariantCreationConfig = mock<TestVariantCreationConfig>(defaultAnswer = RETURNS_DEEP_STUBS)
    whenever(testVariantCreationConfig.computeTaskNameInternal(any(), any())).thenReturn("device1DebugAndroidTest")
    whenever(testVariantCreationConfig.artifacts).thenReturn(testVariantArtifacts)

    val coverageOutputDir = folder.newFolder("coverageOutputDir")
    val action =
      TestSuiteTestTask.ManagedDeviceTestSuiteCreationAction(
        creationConfig = testVariantCreationConfig,
        device = ManagedVirtualDevice("device1"),
        testData = mock<TestData>(),
        testResultOutputDir = folder.newFolder("resultsDir"),
        testReportOutputDir = folder.newFolder("reportsDir"),
        additionalTestOutputDir = folder.newFolder("additionalTestOutputDir"),
        coverageOutputDir = coverageOutputDir,
      )

    val taskProvider = project.tasks.register(action.name, action.type)
    action.handleProvider(taskProvider)

    assertThat(testVariantArtifacts.getAll(InternalMultipleArtifactType.TEST_SUITE_CODE_COVERAGE).get()).isEmpty()
    assertThat(testVariantArtifacts.get(InternalArtifactType.MANAGED_DEVICE_CODE_COVERAGE).get().asFile).isEqualTo(coverageOutputDir)
  }

  /**
   * Returns the JaCoCo extension of a test suite task, after the build set its [excludes] and [TestSuiteTestTask.configureJacocoAgent]
   * configured it.
   */
  private fun jacocoOfConfiguredTask(collectsHostCoverage: Boolean, excludes: List<String> = emptyList()): JacocoTaskExtension {
    val project = ProjectBuilder.builder().withProjectDir(folder.newFolder()).build()
    project.pluginManager.apply(JacocoPlugin::class.java)
    val task = project.tasks.register("testSuite", TestSuiteTestTask::class.java)
    task.configure { it.extensions.getByType(JacocoTaskExtension::class.java).excludes = excludes.toMutableList() }

    TestSuiteTestTask.configureJacocoAgent(project, task, collectsHostCoverage)

    return task.get().extensions.getByType(JacocoTaskExtension::class.java)
  }

  private fun createConfiguredCoverageTask(taskName: String, coverageDir: File, reportDir: File): NoOpTestSuiteTestTask {
    val project = ProjectFactory.project
    return project.tasks.register(taskName, NoOpTestSuiteTestTask::class.java).get().also { task ->
      task.resultsDir.set(folder.newFolder())
      task.reports.html.outputLocation.set(folder.newFolder())
      task.coverageDir.set(coverageDir)
      task.coverageReportDir.set(reportDir)
      task.coverageEnabled.set(true)
      task.jacocoAntClasspath.from(folder.newFile())
      task.modulePath.set(":app")
      task.testedVariantName.set("debug")
      task.testSuiteName.set("deviceSuite")
      task.testSuiteTarget.set("device")
      task.engineInputPropertiesFiles.set(folder.newFile())
      task.julConfigurationFile.set(folder.newFile())
      task.logFile.set(folder.newFile())
      task.streamingOutputFile.set(folder.newFile())
      whenever(task.buildTools.adbExecutable()).thenReturn(project.layout.file(project.providers.provider { folder.newFile() }))
    }
  }

  abstract class NoOpTestSuiteTestTask : TestSuiteTestTask() {
    override val buildTools: BuildToolsExecutableInput = mock()
    override val workerExecutor: WorkerExecutor = mock()
    val testLogger: Logger = mock()
    var onRun: () -> Unit = {}

    override fun getLogger(): Logger = testLogger

    override fun runJUnitPlatformTests() = onRun()
  }

  /** Finds no device, as when none is connected. */
  private class NoDeviceProvider : DeviceProvider() {
    override fun getName() = "noDevice"

    override fun init(): Unit = throw DeviceException("No connected devices!")

    override fun terminate() {}

    override fun getDevices(): List<DeviceConnector> = emptyList()

    override fun getTimeoutInMs() = 0

    override fun isConfigured() = true
  }
}
