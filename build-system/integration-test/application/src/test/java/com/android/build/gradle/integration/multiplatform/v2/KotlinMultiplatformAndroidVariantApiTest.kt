/*
 * Copyright (C) 2023 The Android Open Source Project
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

package com.android.build.gradle.integration.multiplatform.v2

import com.android.build.gradle.integration.common.fixture.GradleTestProjectBuilder
import com.android.build.gradle.integration.common.fixture.project.AarSelector
import com.android.build.gradle.integration.common.fixture.project.ApkSelector
import com.android.build.gradle.integration.common.truth.ScannerSubject
import com.android.build.gradle.integration.common.utils.TestFileUtils
import com.android.utils.FileUtils
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test

@Suppress("PathAsIterable")
class KotlinMultiplatformAndroidVariantApiTest {
  @get:Rule val project = GradleTestProjectBuilder().fromTestProject("kotlinMultiplatform").create()

  @Test
  fun testManifestPlaceholdersAreReplaced() {
    executor().run(":kmpFirstLib:packageAndroidDeviceTest")

    project.getSubproject("kmpFirstLib").assertApk(ApkSelector.ANDROIDTEST_NO_BUILD_TYPE) {
      manifest().contains("android:value=\"main\"")
      manifest().contains("android:value=\"device_test\"")
    }
  }

  @Ignore("b/481734567 - Logging failure after gradle upgrade")
  @Test
  fun testRegisteringCustomSourceDirs() {
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      androidComponents.registerSourceType("stableAidl")
      androidComponents {
          onVariants { variant ->
              println(variant.sources.getByName("stableAidl").all.get())
          }
      }
      """
        .trimIndent(),
    )

    val result = executor().run(":kmpFirstLib:assemble")

    result.assertOutputContains("kmpFirstLib${File.separator}src${File.separator}androidMain${File.separator}stableAidl")
  }

  @Test
  fun testAsmInstrumentationVariantApi() {
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      // language=kotlin
      """
      androidComponents {
          onVariants { variant ->
              val testVariant = (variant as? com.android.build.api.variant.HasUnitTest)?.unitTest ?: return@onVariants
              testVariant.instrumentation.transformClassesWith(
                  ClassVisitorFactory::class.java,
                          com.android.build.api.instrumentation.InstrumentationScope.ALL) {}

              testVariant.instrumentation.setAsmFramesComputationMode(com.android.build.api.instrumentation.FramesComputationMode.COMPUTE_FRAMES_FOR_INSTRUMENTED_METHODS)
          }
      }

      abstract class ClassVisitorFactory:
          com.android.build.api.instrumentation.AsmClassVisitorFactory<com.android.build.api.instrumentation.InstrumentationParameters.None> {
          override fun createClassVisitor(
              classContext: com.android.build.api.instrumentation.ClassContext,
              nextClassVisitor: org.objectweb.asm.ClassVisitor
          ): org.objectweb.asm.ClassVisitor {
              return object: org.objectweb.asm.ClassVisitor(instrumentationContext.apiVersion.get(), nextClassVisitor) {}
          }

          override fun isInstrumentable(classData: com.android.build.api.instrumentation.ClassData): Boolean {
              return true
          }
      }

      """
        .trimIndent(),
    )

    executor().run(":kmpFirstLib:assemble")
  }

  @Test
  fun testMainVariantAsmInstrumentation() {
    // Without any registered ASM visitors, no transform task should be created or executed.
    val baselineResult = executor().run(":kmpFirstLib:assemble")
    assertThat(baselineResult.tasks).doesNotContain(":kmpFirstLib:transformAndroidMainClassesWithAsm")

    val asmRegistrationSnippet =
      serializableAddingVisitorSnippet(
        extraConfig =
          """
          variant.instrumentation.excludes.add("com/example/kmpfirstlib/KmpAndroidActivity")
          """
            .trimIndent(),
        interfaceParameter = "java/io/Serializable",
        verifyHierarchyLookup = true,
      )

    TestFileUtils.appendToFile(project.getSubproject("kmpFirstLib").ktsBuildFile, asmRegistrationSnippet)
    TestFileUtils.appendToFile(project.getSubproject("kmpSecondLib").ktsBuildFile, serializableAddingVisitorSnippet())

    TestFileUtils.searchAndReplace(
      project.getSubproject("kmpFirstLib").file("src/androidHostTest/kotlin/com/example/kmpfirstlib/KmpAndroidFirstLibClassTest.kt"),
      "assert(x.callInternalFuncAndroidMain() == \"foobar\")",
      """
      assert(x.callInternalFuncAndroidMain() == "foobar")
      assert(java.io.Serializable::class.java.isAssignableFrom(x::class.java))
      """
        .trimIndent(),
    )

    val result =
      executor()
        .withConfigurationCaching(com.android.build.gradle.integration.common.fixture.BaseGradleExecutor.ConfigurationCaching.ON)
        .run(":kmpFirstLib:assemble", ":kmpSecondLib:assemble", ":app:assembleDebug", ":kmpFirstLib:testAndroidHostTest")
    assertThat(result.didWorkTasks)
      .containsAtLeast(":kmpFirstLib:transformAndroidMainClassesWithAsm", ":kmpSecondLib:transformAndroidMainClassesWithAsm")

    project.getSubproject("kmpFirstLib").assertAar(AarSelector.NO_BUILD_TYPE) {
      mainJar {
        classes().classDefinition("com/example/kmpfirstlib/KmpAndroidFirstLibClass").interfaces().contains("java/io/Serializable")
        classes().classDefinition("com/example/kmpfirstlib/KmpAndroidFirstLibJavaClass").interfaces().contains("java/io/Serializable")
        classes().classDefinition("com/example/kmpfirstlib/KmpAndroidActivity").interfaces().doesNotContain("java/io/Serializable")
        resources().contains("META-INF/Kotlin Multiplatform_kmpFirstLib.kotlin_module")
      }
    }
    project.getSubproject("kmpSecondLib").assertAar(AarSelector.NO_BUILD_TYPE) {
      mainJar {
        classes().classDefinition("com/example/kmpsecondlib/KmpAndroidSecondLibClass").interfaces().contains("java/io/Serializable")
      }
    }
    project.getSubproject("app").assertApk(ApkSelector.DEBUG) {
      classes().classDefinition("com/example/kmpfirstlib/KmpAndroidFirstLibClass").interfaces().contains("Ljava/io/Serializable;")
      classes().classDefinition("com/example/kmpfirstlib/KmpAndroidFirstLibJavaClass").interfaces().contains("Ljava/io/Serializable;")
      classes().classDefinition("com/example/kmpsecondlib/KmpAndroidSecondLibClass").interfaces().contains("Ljava/io/Serializable;")
    }

    // Re-running with no changes should be UP-TO-DATE (and reuse configuration cache).
    val upToDateResult =
      executor()
        .withConfigurationCaching(com.android.build.gradle.integration.common.fixture.BaseGradleExecutor.ConfigurationCaching.ON)
        .run(":kmpFirstLib:assemble", ":kmpSecondLib:assemble")
    assertThat(upToDateResult.upToDateTasks)
      .containsAtLeast(":kmpFirstLib:transformAndroidMainClassesWithAsm", ":kmpSecondLib:transformAndroidMainClassesWithAsm")

    // Incremental edit on a Kotlin and a Java source file should re-run transformAndroidMainClassesWithAsm
    // and keep instrumentation applied in the rebuilt AAR.
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").file("src/androidMain/kotlin/com/example/kmpfirstlib/KmpAndroidFirstLibClass.kt"),
      "\nclass KmpAndroidFirstLibAddedClass\n",
    )
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").file("src/androidMain/java/com/example/kmpfirstlib/KmpAndroidFirstLibJavaClass.java"),
      "\nclass KmpAndroidFirstLibAddedJavaClass {}\n",
    )
    val incrementalResult = executor().run(":kmpFirstLib:assemble")
    assertThat(incrementalResult.didWorkTasks).contains(":kmpFirstLib:transformAndroidMainClassesWithAsm")
    project.getSubproject("kmpFirstLib").assertAar(AarSelector.NO_BUILD_TYPE) {
      mainJar {
        classes().classDefinition("com/example/kmpfirstlib/KmpAndroidFirstLibAddedClass").interfaces().contains("java/io/Serializable")
        classes().classDefinition("com/example/kmpfirstlib/KmpAndroidFirstLibAddedJavaClass").interfaces().contains("java/io/Serializable")
      }
    }
  }

  @Test
  fun testMainVariantAsmInstrumentationWithComputeFramesForAllClassesAndJacoco() {
    val computeFramesConfig =
      """
      variant.instrumentation.setAsmFramesComputationMode(
          com.android.build.api.instrumentation.FramesComputationMode.COMPUTE_FRAMES_FOR_ALL_CLASSES
      )
      """
        .trimIndent()
    val asmRegistrationSnippet = serializableAddingVisitorSnippet(extraConfig = computeFramesConfig)

    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      $asmRegistrationSnippet
      kotlin.android.compilations.withType(
          com.android.build.api.dsl.KotlinMultiplatformAndroidDeviceTestCompilation::class.java
      ) {
          enableCoverage = true
      }
      """
        .trimIndent(),
    )
    TestFileUtils.appendToFile(
      project.getSubproject("kmpSecondLib").ktsBuildFile,
      """
      $asmRegistrationSnippet
      kotlin.android {
          withDeviceTest {}
          compilations.withType(
              com.android.build.api.dsl.KotlinMultiplatformAndroidDeviceTestCompilation::class.java
          ) {
              enableCoverage = true
          }
      }
      """
        .trimIndent(),
    )

    val result =
      executor()
        .run(
          ":kmpFirstLib:assemble",
          ":kmpSecondLib:assemble",
          ":kmpFirstLib:jacocoAndroidMain",
          ":kmpFirstLib:assembleDeviceTest",
          ":kmpSecondLib:jacocoAndroidMain",
          ":kmpSecondLib:assembleDeviceTest",
        )
    assertThat(result.didWorkTasks)
      .containsAtLeast(
        ":kmpFirstLib:transformAndroidMainClassesWithAsm",
        ":kmpFirstLib:fixInstrumentedAndroidMainClassesStackFrames",
        ":kmpFirstLib:jacocoAndroidMain",
        ":kmpSecondLib:transformAndroidMainClassesWithAsm",
        ":kmpSecondLib:fixInstrumentedAndroidMainClassesStackFrames",
        ":kmpSecondLib:jacocoAndroidMain",
      )

    // Verify JacocoTask's own output contains both ASM-added Serializable and Jacoco $jacocoInit,
    // proving ASM was registered before JacocoTask.toFork().
    val jacocoClassFile =
      project
        .getSubproject("kmpFirstLib")
        .getIntermediateFile(
          "classes",
          "androidMain",
          "jacocoAndroidMain",
          "dirs",
          "com",
          "example",
          "kmpfirstlib",
          "KmpAndroidFirstLibClass.class",
        )
    assertThat(jacocoClassFile.exists()).isTrue()
    val jacocoClassNode = org.objectweb.asm.tree.ClassNode()
    org.objectweb.asm.ClassReader(jacocoClassFile.readBytes()).accept(jacocoClassNode, 0)
    assertThat(jacocoClassNode.interfaces).contains("java/io/Serializable")
    assertThat(jacocoClassNode.methods.map { it.name }).contains("\$jacocoInit")

    project.getSubproject("kmpFirstLib").assertAar(AarSelector.NO_BUILD_TYPE) {
      mainJar {
        classes().classDefinition("com/example/kmpfirstlib/KmpAndroidFirstLibClass").interfaces().contains("java/io/Serializable")
      }
    }
    project.getSubproject("kmpSecondLib").assertAar(AarSelector.NO_BUILD_TYPE) {
      mainJar {
        classes().classDefinition("com/example/kmpsecondlib/KmpAndroidSecondLibClass").interfaces().contains("java/io/Serializable")
      }
    }
    // Verify Jacoco instrumented the post-ASM classes (both Serializable and $jacocoInit present).
    project.getSubproject("kmpFirstLib").assertApk(ApkSelector.ANDROIDTEST_NO_BUILD_TYPE) {
      classes().classDefinition("com/example/kmpfirstlib/KmpAndroidFirstLibClass") {
        interfaces().contains("Ljava/io/Serializable;")
        methods().contains("\$jacocoInit")
      }
    }
  }

  @Test
  fun testMainVariantAsmInstrumentationWithMinification() {
    FileUtils.writeToFile(
      project.getSubproject("kmpFirstLib").file("proguard-rules.pro"),
      """
      -keep public class com.example.kmpfirstlib.KmpAndroidFirstLibClass { *; }
      """
        .trimIndent(),
    )
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      kotlin.android {
          optimization {
              minify = true
              keepRules.file("proguard-rules.pro")
          }
      }
      ${serializableAddingVisitorSnippet()}
      """
        .trimIndent(),
    )

    FileUtils.writeToFile(
      project.getSubproject("kmpSecondLib").file("proguard-rules.pro"),
      """
      -keep public class com.example.kmpsecondlib.KmpAndroidSecondLibClass { *; }
      """
        .trimIndent(),
    )
    TestFileUtils.appendToFile(
      project.getSubproject("kmpSecondLib").ktsBuildFile,
      """
      kotlin.android {
          optimization {
              minify = true
              keepRules.file("proguard-rules.pro")
          }
      }
      ${serializableAddingVisitorSnippet()}
      """
        .trimIndent(),
    )

    val result = executor().run(":kmpFirstLib:assemble", ":kmpSecondLib:assemble")
    assertThat(result.didWorkTasks)
      .containsAtLeast(
        ":kmpFirstLib:transformAndroidMainClassesWithAsm",
        ":kmpFirstLib:minifyAndroidMainWithR8",
        ":kmpSecondLib:transformAndroidMainClassesWithAsm",
        ":kmpSecondLib:minifyAndroidMainWithR8",
      )

    project.getSubproject("kmpFirstLib").assertAar(AarSelector.NO_BUILD_TYPE) {
      mainJar {
        classes().classDefinition("com/example/kmpfirstlib/KmpAndroidFirstLibClass").interfaces().contains("java/io/Serializable")
      }
    }
    project.getSubproject("kmpSecondLib").assertAar(AarSelector.NO_BUILD_TYPE) {
      mainJar {
        classes().classDefinition("com/example/kmpsecondlib/KmpAndroidSecondLibClass").interfaces().contains("java/io/Serializable")
      }
    }
  }

  @Test
  fun testMainVariantAsmInstrumentationRejectsAllScope() {
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      serializableAddingVisitorSnippet(scope = "ALL"),
    )

    val failure = executor().expectFailure().run(":kmpFirstLib:assemble")
    failure.assertErrorContains(
      "Can't register Build_gradle\$SerializableAddingClassVisitorFactory to instrument library dependencies.\n" +
        "Instrumenting library dependencies will have no effect on library consumers, move the dependencies instrumentation to be done in the consuming app or test component."
    )
  }

  private fun serializableAddingVisitorSnippet(
    extraConfig: String = "",
    scope: String = "PROJECT",
    interfaceParameter: String = "java/io/Serializable",
    verifyHierarchyLookup: Boolean = false,
  ): String =
    // language=kotlin
    """
    androidComponents {
        onVariants { variant ->
            variant.instrumentation.transformClassesWith(
                SerializableAddingClassVisitorFactory::class.java,
                com.android.build.api.instrumentation.InstrumentationScope.$scope,
            ) { params ->
                params.interfaceInternalName.set("$interfaceParameter")
                params.verifyHierarchyLookup.set($verifyHierarchyLookup)
            }
            $extraConfig
        }
    }

    interface SerializableAddingParams : com.android.build.api.instrumentation.InstrumentationParameters {
        @get:org.gradle.api.tasks.Input
        val interfaceInternalName: org.gradle.api.provider.Property<String>

        @get:org.gradle.api.tasks.Input
        val verifyHierarchyLookup: org.gradle.api.provider.Property<Boolean>
    }

    abstract class SerializableAddingClassVisitorFactory :
        com.android.build.api.instrumentation.AsmClassVisitorFactory<SerializableAddingParams> {
        override fun createClassVisitor(
            classContext: com.android.build.api.instrumentation.ClassContext,
            nextClassVisitor: org.objectweb.asm.ClassVisitor,
        ): org.objectweb.asm.ClassVisitor {
            if (parameters.get().verifyHierarchyLookup.get() &&
                classContext.currentClassData.className == "com.example.kmpfirstlib.KmpAndroidFirstLibClass"
            ) {
                val activityClassData = classContext.loadClassData("com.example.kmpfirstlib.KmpAndroidActivity")
                check(activityClassData != null && activityClassData.superClasses.contains("android.app.Activity")) {
                    "Expected KmpAndroidActivity superClasses to contain android.app.Activity, got ${'$'}{activityClassData?.superClasses}"
                }
                check(classContext.loadClassData("android.app.Activity") != null) {
                    "Expected loadClassData(android.app.Activity) from bootClasspath to be non-null"
                }
                check(classContext.loadClassData("com.example.kmpsecondlib.KmpAndroidSecondLibClass") != null) {
                    "Expected loadClassData(com.example.kmpsecondlib.KmpAndroidSecondLibClass) from runtimeClasspath to be non-null"
                }
            }
            val addedInterface = parameters.get().interfaceInternalName.get()
            return object : org.objectweb.asm.ClassVisitor(instrumentationContext.apiVersion.get(), nextClassVisitor) {
                override fun visit(
                    version: Int,
                    access: Int,
                    name: String?,
                    signature: String?,
                    superName: String?,
                    interfaces: Array<out String>?,
                ) {
                    val isInterface = (access and org.objectweb.asm.Opcodes.ACC_INTERFACE) != 0
                    val updatedInterfaces =
                        if (isInterface) {
                            interfaces
                        } else {
                            (interfaces?.toList().orEmpty() + addedInterface).distinct().toTypedArray()
                        }
                    super.visit(version, access, name, signature, superName, updatedInterfaces)
                }
            }
        }

        override fun isInstrumentable(classData: com.android.build.api.instrumentation.ClassData): Boolean = true
    }
    """
      .trimIndent()

  @Ignore("b/481734567 - Logging failure after gradle upgrade")
  @Test
  fun testHostTestCreationConfigExists() {
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      androidComponents {
          onVariants {
             println(it.name + ":" + it.hostTests.size)
          }
      }
      """
        .trimIndent(),
    )

    val result = executor().run(":kmpFirstLib:assemble")

    result.assertOutputContains("androidMain:1")
  }

  @Ignore("b/481734567 - Logging failure after gradle upgrade")
  @Test
  fun testInstrumentedTestDependencySubstitution() {
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      """
      androidComponents {
          onVariants { variant ->
              variant.nestedComponents.forEach { component ->
                  println(variant.name + ":" + component.name)
              }
          }
      }
      """
        .trimIndent(),
    )

    val result = executor().run(":kmpFirstLib:assemble")

    result.assertOutputContains("androidMain:androidHostTest")
    result.assertOutputContains("androidMain:androidDeviceTest")
  }

  @Test
  fun testAddGeneratedAssets() {
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      // language=kotlin
      """
      kotlin.android {
          androidResources {
              enable = true
          }
      }

      abstract class CreateAssets: DefaultTask() {

          @get:OutputDirectory
          abstract val outputFolder: DirectoryProperty

          @TaskAction
          fun taskAction() {
              val outputFile = File(outputFolder.asFile.get(), "asset.txt")
              println(outputFile)
              outputFile.parentFile.mkdirs()
              outputFile.writeText("foo")
          }
      }

      androidComponents {
          onVariants { variant ->
              val createAssetsTaskProvider = project.tasks.register<CreateAssets>("${'$'}{variant.name}AddAssets") {
                  outputFolder.set(
                      File(project.layout.buildDirectory.asFile.get(), "assets/gen")
                  )
              }
              variant.sources
                  .assets
                  ?.addGeneratedSourceDirectory(
                      createAssetsTaskProvider,
                      CreateAssets::outputFolder
                  )

              variant.androidTest?.sources?.assets?.addGeneratedSourceDirectory(
                  createAssetsTaskProvider,
                  CreateAssets::outputFolder
              )
          }
      }
      """
        .trimIndent(),
    )

    executor().run(":kmpFirstLib:assembleAndroidMain")

    project.getSubproject("kmpFirstLib").assertAar(AarSelector.NO_BUILD_TYPE) { assets().containsExactly("asset.txt") }

    executor().run(":kmpFirstLib:assembleDeviceTest")

    project.getSubproject("kmpFirstLib").assertApk(ApkSelector.NO_BUILD_TYPE.forTestSuite("androidTest")) {
      assets().containsExactly("asset.txt")
    }
  }

  @Test
  fun testVariantApkOutput() {
    TestFileUtils.prependToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      // language=kotlin
      """
      import com.android.build.api.variant.ApkOutput
      import com.android.build.api.variant.DeviceSpec
      import org.gradle.api.DefaultTask
      import org.gradle.api.GradleException
      import org.gradle.api.tasks.Internal
      import org.gradle.api.tasks.TaskAction
      import org.gradle.api.provider.Property
      """
        .trimIndent(),
    )
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      // language=kotlin
      """
      abstract class FetchApkTask : DefaultTask() {

          @get:Internal
          abstract val apkOutput: Property<ApkOutput>

          @TaskAction
          fun execute() {
              val apkInstall = apkOutput.get().apkInstallGroups
              if (apkInstall.size != 1 || apkInstall[0].apks.size != 1) {
                  throw GradleException("Unexpected number of apks")
              }
              assert(apkInstall[0].apks.first().asFile.name.contains("kmpFirstLib-androidTest.apk"))
              assert(apkInstall[0].description.contains("Testing Apk"))
          }
      }
      val taskProvider = tasks.register("fetchApks", FetchApkTask::class.java)
      androidComponents {
          onVariants { variant ->
              variant.androidTest?.let {
              it.outputProviders.provideApkOutputToTask(
                  taskProvider,
                  FetchApkTask::apkOutput,
                  DeviceSpec.Builder()
                      .setName("testDevice")
                      .setApiLevel(34)
                      .setCodeName("")
                      .setAbis(listOf())
                      .build())
              }
          }
      }
      """
        .trimIndent(),
    )

    executor().run(":kmpFirstLib:fetchApks")
  }

  @Test
  fun testStaticAssets() {
    FileUtils.createFile(project.getSubproject("kmpFirstLib").file("src/assets/static.txt"), "foo")

    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      // language=kotlin
      """
      kotlin.android {
          androidResources {
              enable = true
          }
      }

      androidComponents {
          onVariants { variant ->
              variant.androidTest?.sources?.assets?.addStaticSourceDirectory("src/assets")
          }
      }
      """
        .trimIndent(),
    )

    executor().run(":kmpFirstLib:assembleDeviceTest")

    project.getSubproject("kmpFirstLib").assertApk(ApkSelector.NO_BUILD_TYPE.forTestSuite("androidTest")) {
      assets().containsExactly("static.txt", "asset.txt")
    }
  }

  @Test
  fun testSettingPropertiesInBeforeVariants() {
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      // language=kotlin
      """
      kotlin.android {
          minSdk = 22
      }

      androidComponents {
          beforeVariants { variant ->
              variant.minSdk = 23
          }
          onVariants { variant ->
              if (variant.minSdk.apiLevel != 23) {
                  throw RuntimeException("unexpected minSdk version " + variant.minSdk.apiLevel)
              }
          }
      }
      """
        .trimIndent(),
    )

    executor().run(":kmpFirstLib:assemble")
  }

  @Test
  fun testDisablingVariant() {
    TestFileUtils.appendToFile(
      project.getSubproject("kmpFirstLib").ktsBuildFile,
      // language=kotlin
      """
      androidComponents {
          beforeVariants { variant ->
              variant.enable = false
          }
      }
      """
        .trimIndent(),
    )

    val result = project.executor().expectFailure().run(":kmpFirstLib:assemble")

    ScannerSubject.assertThat(result.stderr)
      .contains("Android Kotlin multiplatform plugin has a single variant (androidMain). Disabling that variant is not permitted.")
  }

  private fun executor() = project.executor()
}
