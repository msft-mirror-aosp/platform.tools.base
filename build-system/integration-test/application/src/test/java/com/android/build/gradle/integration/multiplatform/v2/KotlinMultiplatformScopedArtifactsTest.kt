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

package com.android.build.gradle.integration.multiplatform.v2

import com.android.build.api.artifact.MultipleArtifact
import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.Component
import com.android.build.api.variant.KotlinMultiplatformAndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import com.android.build.api.variant.impl.capitalizeFirstChar
import com.android.build.gradle.integration.common.fixture.project.AarSelector
import com.android.build.gradle.integration.common.fixture.project.ApkSelector
import com.android.build.gradle.integration.common.fixture.project.GeneratesApkDelegate
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.GradleBuildDefinition.Companion.DEFAULT_COMPILE_SDK_VERSION
import com.android.build.gradle.integration.common.fixture.project.plugins.AndroidKotlinMultiplatformLibraryComponentCallback
import com.google.common.truth.Truth.assertThat
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.compile.JavaCompile
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

@RunWith(Parameterized::class)
class KotlinMultiplatformScopedArtifactsTest(private val withJava: Boolean) {

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "withJava={0}")
    fun parameters(): Collection<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
  }

  @get:Rule
  val rule = GradleRule.from {
    androidKotlinMultiplatformLibrary(":kmpLib", createMinimumProject = false) {
      android {
        namespace = "com.example.kmp"
        compileSdk = DEFAULT_COMPILE_SDK_VERSION
        if (withJava) {
          withJava()
        }
        withHostTest {}
        withDeviceTest {}
      }

      dependencies { add("androidHostTestImplementation", "junit:junit:4.12") }

      files {
        add(
          "src/androidMain/kotlin/com/example/kmp/MainKotlinClass.kt",
          // language=kotlin
          """
          package com.example.kmp

          class MainKotlinClass
          """
            .trimIndent(),
        )
        add(
          "src/androidHostTest/kotlin/com/example/kmp/HostTestKotlinClass.kt",
          // language=kotlin
          """
          package com.example.kmp

          import org.junit.Assert.assertNotNull
          import org.junit.Test

          class HostTestKotlinClass {
            @Test
            fun generatedClassesAreOnTestClasspath() {
              assertNotNull(Class.forName("com.example.generated.GeneratedForAndroidMain"))
              assertNotNull(Class.forName("com.example.generated.GeneratedForAndroidHostTest"))
            }
          }
          """
            .trimIndent(),
        )
        add(
          "src/androidDeviceTest/kotlin/com/example/kmp/DeviceTestKotlinClass.kt",
          // language=kotlin
          """
          package com.example.kmp

          class DeviceTestKotlinClass
          """
            .trimIndent(),
        )
        if (withJava) {
          add(
            "src/androidMain/java/com/example/kmp/MainJavaClass.java",
            // language=java
            """
            package com.example.kmp;

            public class MainJavaClass {}
            """
              .trimIndent(),
          )
          add(
            "src/androidHostTest/java/com/example/kmp/HostTestJavaClass.java",
            // language=java
            """
            package com.example.kmp;

            public class HostTestJavaClass {}
            """
              .trimIndent(),
          )
          add(
            "src/androidDeviceTest/java/com/example/kmp/DeviceTestJavaClass.java",
            // language=java
            """
            package com.example.kmp;

            public class DeviceTestJavaClass {}
            """
              .trimIndent(),
          )
        }
      }
    }
  }

  class ScopedArtifactsCallback : AndroidKotlinMultiplatformLibraryComponentCallback {
    override fun handleExtension(project: Project, extension: KotlinMultiplatformAndroidComponentsExtension) {
      extension.onVariants { variant ->
        val allComponents: List<Component> = listOf(variant) + variant.hostTests.values + variant.deviceTests.values
        allComponents.forEach { component ->
          val capName = component.name.capitalizeFirstChar()

          val preCompileTask =
            project.tasks.register("generatePreCompile$capName", GenerateClassTask::class.java) { task ->
              task.generatedClassName.set("com/example/pre/PreCompiledFor$capName")
            }
          component.artifacts
            .use(preCompileTask)
            .wiredWith(GenerateClassTask::outputDir)
            .toAppendTo(MultipleArtifact.PRE_COMPILATION_CLASSES)

          val collectTask =
            project.tasks.register("collectPostCompilation$capName", RecordClassesTask::class.java) { task ->
              task.reportFile.set(project.layout.buildDirectory.file("reports/scoped/${component.name}/post_compilation_classes.txt"))
            }
          component.artifacts
            .forScope(ScopedArtifacts.Scope.PROJECT)
            .use(collectTask)
            .toGet(
              type = ScopedArtifact.POST_COMPILATION_CLASSES,
              inputJars = RecordClassesTask::inputJars,
              inputDirectories = RecordClassesTask::inputDirectories,
            )

          val appendTask =
            project.tasks.register("appendGeneratedClasses$capName", AppendGeneratedClassTask::class.java) { task ->
              task.collectedClassesReport.set(collectTask.flatMap(RecordClassesTask::reportFile))
              task.generatedClassName.set("com/example/generated/GeneratedFor$capName")
            }
          component.artifacts
            .forScope(ScopedArtifacts.Scope.PROJECT)
            .use(appendTask)
            .toAppend(ScopedArtifact.CLASSES, AppendGeneratedClassTask::outputDir)

          val appendJarTask =
            project.tasks.register("appendGeneratedJar$capName", GenerateJarTask::class.java) { task ->
              task.generatedClassName.set("com/example/generated/GeneratedJarFor$capName")
            }
          component.artifacts
            .forScope(ScopedArtifacts.Scope.PROJECT)
            .use(appendJarTask)
            .toAppend(ScopedArtifact.CLASSES, GenerateJarTask::outputJar)

          val verifyClassesTask =
            project.tasks.register("verifyClasses$capName", RecordClassesTask::class.java) { task ->
              task.reportFile.set(project.layout.buildDirectory.file("reports/scoped/${component.name}/classes.txt"))
            }
          component.artifacts
            .forScope(ScopedArtifacts.Scope.PROJECT)
            .use(verifyClassesTask)
            .toGet(
              type = ScopedArtifact.CLASSES,
              inputJars = RecordClassesTask::inputJars,
              inputDirectories = RecordClassesTask::inputDirectories,
            )

          if (component != variant) {
            val verifyAllPostCompilationTask =
              project.tasks.register("verifyAllScopePostCompilation$capName", RecordClassesTask::class.java) { task ->
                task.reportFile.set(project.layout.buildDirectory.file("reports/scoped/${component.name}/all_post_compilation_classes.txt"))
              }
            component.artifacts
              .forScope(ScopedArtifacts.Scope.ALL)
              .use(verifyAllPostCompilationTask)
              .toGet(
                type = ScopedArtifact.POST_COMPILATION_CLASSES,
                inputJars = RecordClassesTask::inputJars,
                inputDirectories = RecordClassesTask::inputDirectories,
              )

            val verifyAllClassesTask =
              project.tasks.register("verifyAllScopeClasses$capName", RecordClassesTask::class.java) { task ->
                task.reportFile.set(project.layout.buildDirectory.file("reports/scoped/${component.name}/all_classes.txt"))
              }
            component.artifacts
              .forScope(ScopedArtifacts.Scope.ALL)
              .use(verifyAllClassesTask)
              .toGet(
                type = ScopedArtifact.CLASSES,
                inputJars = RecordClassesTask::inputJars,
                inputDirectories = RecordClassesTask::inputDirectories,
              )
          }
        }
      }
    }
  }

  class TransformAndJavaCompileCallback : AndroidKotlinMultiplatformLibraryComponentCallback {
    override fun handleExtension(project: Project, extension: KotlinMultiplatformAndroidComponentsExtension) {
      extension.onVariants { variant ->
        val componentKotlinClasses =
          mapOf(
            variant to "com.example.kmp.MainKotlinClass",
            *variant.hostTests.values.map { it to "com.example.kmp.HostTestKotlinClass" }.toTypedArray(),
            *variant.deviceTests.values.map { it to "com.example.kmp.DeviceTestKotlinClass" }.toTypedArray(),
          )

        componentKotlinClasses.forEach { (component, expectedKotlinClass) ->
          val capName = component.name.capitalizeFirstChar()

          val collectAndGenTask =
            project.tasks.register("collectAndGenJava$capName", GenerateJavaFromPostCompilationTask::class.java) { task ->
              task.generatedSimpleClassName.set("JavaCompiledFor$capName")
              task.referencedKotlinClass.set(expectedKotlinClass)
              task.reportFile.set(project.layout.buildDirectory.file("reports/scoped/${component.name}/post_compilation_classes.txt"))
              task.generatedSourcesDir.set(project.layout.buildDirectory.dir("generated/post_compile_java/${component.name}"))
            }
          component.artifacts
            .forScope(ScopedArtifacts.Scope.PROJECT)
            .use(collectAndGenTask)
            .toGet(
              type = ScopedArtifact.POST_COMPILATION_CLASSES,
              inputJars = GenerateJavaFromPostCompilationTask::inputJars,
              inputDirectories = GenerateJavaFromPostCompilationTask::inputDirectories,
            )

          val genCompileTask =
            project.tasks.register("compileGeneratedJava$capName", JavaCompile::class.java) { task ->
              task.source(collectAndGenTask.flatMap(GenerateJavaFromPostCompilationTask::generatedSourcesDir))
              task.classpath =
                project.files(
                  collectAndGenTask.flatMap(GenerateJavaFromPostCompilationTask::inputDirectories),
                  collectAndGenTask.flatMap(GenerateJavaFromPostCompilationTask::inputJars),
                  component.compileClasspath,
                  extension.sdkComponents.bootClasspath,
                )
              task.sourceCompatibility = "17"
              task.targetCompatibility = "17"
            }
          component.artifacts
            .forScope(ScopedArtifacts.Scope.PROJECT)
            .use(genCompileTask)
            .toAppend(ScopedArtifact.CLASSES, JavaCompile::getDestinationDirectory)

          val allScopeAppendTask =
            project.tasks.register("appendAllScopeClasses$capName", GenerateClassTask::class.java) { task ->
              task.generatedClassName.set("com/example/allscope/AllScopeAppendedFor$capName")
            }
          component.artifacts
            .forScope(ScopedArtifacts.Scope.ALL)
            .use(allScopeAppendTask)
            .toAppend(ScopedArtifact.CLASSES, GenerateClassTask::outputDir)

          val transformTask =
            project.tasks.register("transformClasses$capName", TransformClassesTask::class.java) { task ->
              task.markerClassName.set("com/example/transformed/TransformedFor$capName")
              task.inputsReportFile.set(project.layout.buildDirectory.file("reports/scoped/${component.name}/transform_inputs.txt"))
            }
          component.artifacts
            .forScope(ScopedArtifacts.Scope.PROJECT)
            .use(transformTask)
            .toTransform(
              type = ScopedArtifact.CLASSES,
              inputJars = TransformClassesTask::inputJars,
              inputDirectories = TransformClassesTask::inputDirectories,
              into = TransformClassesTask::outputJar,
            )

          val verifyClassesTask =
            project.tasks.register("verifyClasses$capName", RecordClassesTask::class.java) { task ->
              task.reportFile.set(project.layout.buildDirectory.file("reports/scoped/${component.name}/classes.txt"))
            }
          component.artifacts
            .forScope(ScopedArtifacts.Scope.PROJECT)
            .use(verifyClassesTask)
            .toGet(
              type = ScopedArtifact.CLASSES,
              inputJars = RecordClassesTask::inputJars,
              inputDirectories = RecordClassesTask::inputDirectories,
            )
        }
      }
    }
  }

  @Test
  fun testPostCompilationClassesAndAppendedClasses() {
    val build = rule.build {
      androidKotlinMultiplatformLibrary(":kmpLib") {
        android { androidResources { enable = true } }
        files {
          add(
            "src/androidMain/kotlin/com/example/kmp/PreCompiledRefMain.kt",
            // language=kotlin
            """
            package com.example.kmp

            import com.example.pre.PreCompiledForAndroidMain

            class PreCompiledRefMain {
              fun create(): PreCompiledForAndroidMain = PreCompiledForAndroidMain()
            }
            """
              .trimIndent(),
          )
          add(
            "src/androidHostTest/kotlin/com/example/kmp/PreCompiledRefHostTest.kt",
            // language=kotlin
            """
            package com.example.kmp

            import com.example.pre.PreCompiledForAndroidHostTest
            import org.junit.Assert.assertNotNull
            import org.junit.Test

            class PreCompiledRefHostTest {
              @Test
              fun canInstantiatePreCompiledClass() {
                assertNotNull(PreCompiledForAndroidHostTest())
              }
            }
            """
              .trimIndent(),
          )
          add(
            "src/androidDeviceTest/kotlin/com/example/kmp/PreCompiledRefDeviceTest.kt",
            // language=kotlin
            """
            package com.example.kmp

            import com.example.pre.PreCompiledForAndroidDeviceTest

            class PreCompiledRefDeviceTest {
              fun create(): PreCompiledForAndroidDeviceTest = PreCompiledForAndroidDeviceTest()
            }
            """
              .trimIndent(),
          )
          if (withJava) {
            add(
              "src/androidMain/java/com/example/kmp/PreCompiledRefMainJava.java",
              // language=java
              """
              package com.example.kmp;

              import com.example.pre.PreCompiledForAndroidMain;

              public class PreCompiledRefMainJava {
                public PreCompiledForAndroidMain create() {
                  return new PreCompiledForAndroidMain();
                }
              }
              """
                .trimIndent(),
            )
          }
        }
        pluginCallbacks += ScopedArtifactsCallback::class.java
      }
    }
    val tasksToRun =
      arrayOf(
        ":kmpLib:assembleAndroidMain",
        ":kmpLib:verifyClassesAndroidMain",
        ":kmpLib:assembleAndroidHostTest",
        ":kmpLib:verifyClassesAndroidHostTest",
        ":kmpLib:verifyAllScopePostCompilationAndroidHostTest",
        ":kmpLib:verifyAllScopeClassesAndroidHostTest",
        ":kmpLib:testAndroidHostTest",
        ":kmpLib:assembleAndroidDeviceTest",
        ":kmpLib:verifyClassesAndroidDeviceTest",
        ":kmpLib:verifyAllScopePostCompilationAndroidDeviceTest",
        ":kmpLib:verifyAllScopeClassesAndroidDeviceTest",
      )
    val result =
      build.executor
        .withConfigurationCaching(com.android.build.gradle.integration.common.fixture.BaseGradleExecutor.ConfigurationCaching.ON)
        .run(*tasksToRun)
    assertThat(result.failedTasks).isEmpty()

    val kmpLib = build.kotlinMultiplatformLibrary(":kmpLib")

    fun readReport(componentName: String, reportName: String): List<String> {
      val reportFile = kmpLib.buildDir.resolve("reports/scoped/$componentName/$reportName").toFile()
      assertThat(reportFile.exists()).isTrue()
      return reportFile.readLines().filter { it.isNotBlank() }
    }

    // 1. androidMain
    val mainPostCompilation = readReport("androidMain", "post_compilation_classes.txt")
    assertThat(mainPostCompilation).containsAtLeast("com/example/kmp/MainKotlinClass", "com/example/kmp/PreCompiledRefMain")
    assertThat(mainPostCompilation).contains("com/example/pre/PreCompiledForAndroidMain")
    if (withJava) {
      assertThat(mainPostCompilation).containsAtLeast("com/example/kmp/MainJavaClass", "com/example/kmp/PreCompiledRefMainJava")
    }
    assertThat(mainPostCompilation).doesNotContain("com/example/generated/GeneratedForAndroidMain")
    assertThat(mainPostCompilation).doesNotContain("com/example/generated/GeneratedJarForAndroidMain")

    val mainClasses = readReport("androidMain", "classes.txt")
    assertThat(mainClasses).containsAtLeast("com/example/kmp/MainKotlinClass", "com/example/kmp/PreCompiledRefMain")
    assertThat(mainClasses).contains("com/example/pre/PreCompiledForAndroidMain")
    assertThat(mainClasses).contains("com/example/generated/GeneratedForAndroidMain")
    assertThat(mainClasses).contains("com/example/generated/GeneratedJarForAndroidMain")
    if (withJava) {
      assertThat(mainClasses).containsAtLeast("com/example/kmp/MainJavaClass", "com/example/kmp/PreCompiledRefMainJava")
    }

    kmpLib.assertAar(AarSelector.NO_BUILD_TYPE) {
      mainJar {
        classes()
          .containsAtLeast(
            "com/example/kmp/MainKotlinClass",
            "com/example/kmp/PreCompiledRefMain",
            "com/example/pre/PreCompiledForAndroidMain",
            "com/example/generated/GeneratedForAndroidMain",
            "com/example/generated/GeneratedJarForAndroidMain",
          )
        if (withJava) {
          classes().containsAtLeast("com/example/kmp/MainJavaClass", "com/example/kmp/PreCompiledRefMainJava")
        }
      }
    }

    // 2. androidHostTest
    val hostTestPostCompilation = readReport("androidHostTest", "post_compilation_classes.txt")
    assertThat(hostTestPostCompilation).containsAtLeast("com/example/kmp/HostTestKotlinClass", "com/example/kmp/PreCompiledRefHostTest")
    assertThat(hostTestPostCompilation).contains("com/example/pre/PreCompiledForAndroidHostTest")
    if (withJava) {
      assertThat(hostTestPostCompilation).contains("com/example/kmp/HostTestJavaClass")
    }
    assertThat(hostTestPostCompilation).doesNotContain("com/example/generated/GeneratedForAndroidHostTest")
    assertThat(hostTestPostCompilation).doesNotContain("com/example/generated/GeneratedJarForAndroidHostTest")

    val hostTestClasses = readReport("androidHostTest", "classes.txt")
    assertThat(hostTestClasses).containsAtLeast("com/example/kmp/HostTestKotlinClass", "com/example/kmp/PreCompiledRefHostTest")
    assertThat(hostTestClasses).contains("com/example/pre/PreCompiledForAndroidHostTest")
    assertThat(hostTestClasses).contains("com/example/generated/GeneratedForAndroidHostTest")
    assertThat(hostTestClasses).contains("com/example/generated/GeneratedJarForAndroidHostTest")
    if (withJava) {
      assertThat(hostTestClasses).contains("com/example/kmp/HostTestJavaClass")
    }

    val hostTestAllPostCompilation = readReport("androidHostTest", "all_post_compilation_classes.txt")
    assertThat(hostTestAllPostCompilation).containsAtLeast("com/example/kmp/HostTestKotlinClass", "org/junit/Test")
    assertThat(hostTestAllPostCompilation).doesNotContain("com/example/generated/GeneratedForAndroidHostTest")

    val hostTestAllClasses = readReport("androidHostTest", "all_classes.txt")
    assertThat(hostTestAllClasses)
      .containsAtLeast(
        "com/example/kmp/HostTestKotlinClass",
        "com/example/generated/GeneratedForAndroidHostTest",
        "com/example/generated/GeneratedJarForAndroidHostTest",
        "org/junit/Test",
      )

    // 3. androidDeviceTest
    val deviceTestPostCompilation = readReport("androidDeviceTest", "post_compilation_classes.txt")
    assertThat(deviceTestPostCompilation)
      .containsAtLeast("com/example/kmp/DeviceTestKotlinClass", "com/example/kmp/PreCompiledRefDeviceTest")
    assertThat(deviceTestPostCompilation).contains("com/example/pre/PreCompiledForAndroidDeviceTest")
    if (withJava) {
      assertThat(deviceTestPostCompilation).contains("com/example/kmp/DeviceTestJavaClass")
    }
    assertThat(deviceTestPostCompilation).doesNotContain("com/example/generated/GeneratedForAndroidDeviceTest")
    assertThat(deviceTestPostCompilation).doesNotContain("com/example/generated/GeneratedJarForAndroidDeviceTest")

    val deviceTestClasses = readReport("androidDeviceTest", "classes.txt")
    assertThat(deviceTestClasses).containsAtLeast("com/example/kmp/DeviceTestKotlinClass", "com/example/kmp/PreCompiledRefDeviceTest")
    assertThat(deviceTestClasses).contains("com/example/pre/PreCompiledForAndroidDeviceTest")
    assertThat(deviceTestClasses).contains("com/example/generated/GeneratedForAndroidDeviceTest")
    assertThat(deviceTestClasses).contains("com/example/generated/GeneratedJarForAndroidDeviceTest")
    if (withJava) {
      assertThat(deviceTestClasses).contains("com/example/kmp/DeviceTestJavaClass")
    }

    val deviceTestAllPostCompilation = readReport("androidDeviceTest", "all_post_compilation_classes.txt")
    assertThat(deviceTestAllPostCompilation).contains("com/example/kmp/DeviceTestKotlinClass")
    assertThat(deviceTestAllPostCompilation).doesNotContain("com/example/generated/GeneratedForAndroidDeviceTest")

    val deviceTestAllClasses = readReport("androidDeviceTest", "all_classes.txt")
    assertThat(deviceTestAllClasses)
      .containsAtLeast(
        "com/example/kmp/DeviceTestKotlinClass",
        "com/example/generated/GeneratedForAndroidDeviceTest",
        "com/example/generated/GeneratedJarForAndroidDeviceTest",
      )

    GeneratesApkDelegate(":kmpLib", kmpLib.buildDir.parent).assertApk(ApkSelector.NO_BUILD_TYPE.forTestSuite("androidTest")) {
      classes()
        .containsAtLeast(
          "com/example/kmp/DeviceTestKotlinClass",
          "com/example/kmp/PreCompiledRefDeviceTest",
          "com/example/pre/PreCompiledForAndroidDeviceTest",
          "com/example/generated/GeneratedForAndroidDeviceTest",
          "com/example/generated/GeneratedJarForAndroidDeviceTest",
          "com/example/generated/GeneratedForAndroidMain",
          "com/example/generated/GeneratedJarForAndroidMain",
        )
      if (withJava) {
        classes().contains("com/example/kmp/DeviceTestJavaClass")
      }
    }

    // Verify configuration cache reuse and UP-TO-DATE behavior on rerun.
    val ccRerunResult =
      build.executor
        .withConfigurationCaching(com.android.build.gradle.integration.common.fixture.BaseGradleExecutor.ConfigurationCaching.ON)
        .run(*tasksToRun)
    assertThat(ccRerunResult.upToDateTasks)
      .containsAtLeast(":kmpLib:verifyClassesAndroidMain", ":kmpLib:verifyAllScopeClassesAndroidHostTest")
  }

  @Test
  fun testJavaCompileAppendAllScopeAppendAndTransform() {
    val build = rule.build {
      androidKotlinMultiplatformLibrary(":kmpLib") { pluginCallbacks += TransformAndJavaCompileCallback::class.java }
    }
    val result =
      build.executor.run(
        ":kmpLib:assembleAndroidMain",
        ":kmpLib:verifyClassesAndroidMain",
        ":kmpLib:assembleAndroidHostTest",
        ":kmpLib:verifyClassesAndroidHostTest",
        ":kmpLib:assembleAndroidDeviceTest",
        ":kmpLib:verifyClassesAndroidDeviceTest",
      )
    assertThat(result.failedTasks).isEmpty()

    val kmpLib = build.kotlinMultiplatformLibrary(":kmpLib")

    fun readReport(componentName: String, reportName: String): List<String> {
      val reportFile = kmpLib.buildDir.resolve("reports/scoped/$componentName/$reportName").toFile()
      assertThat(reportFile.exists()).isTrue()
      return reportFile.readLines().filter { it.isNotBlank() }
    }

    val expectedByComponent =
      listOf(
        Triple("androidMain", "MainKotlinClass", "MainJavaClass"),
        Triple("androidHostTest", "HostTestKotlinClass", "HostTestJavaClass"),
        Triple("androidDeviceTest", "DeviceTestKotlinClass", "DeviceTestJavaClass"),
      )

    expectedByComponent.forEach { (componentName, kotlinClass, javaClass) ->
      val capName = componentName.capitalizeFirstChar()
      val postCompilation = readReport(componentName, "post_compilation_classes.txt")
      assertThat(postCompilation).contains("com/example/kmp/$kotlinClass")
      if (withJava) {
        assertThat(postCompilation).contains("com/example/kmp/$javaClass")
      }
      assertThat(postCompilation).doesNotContain("com/example/generated/JavaCompiledFor$capName")
      assertThat(postCompilation).doesNotContain("com/example/allscope/AllScopeAppendedFor$capName")
      assertThat(postCompilation).doesNotContain("com/example/transformed/TransformedFor$capName")

      val transformInputs = readReport(componentName, "transform_inputs.txt")
      assertThat(transformInputs).contains("com/example/kmp/$kotlinClass")
      assertThat(transformInputs).contains("com/example/generated/JavaCompiledFor$capName")
      assertThat(transformInputs).contains("com/example/allscope/AllScopeAppendedFor$capName")
      if (withJava) {
        assertThat(transformInputs).contains("com/example/kmp/$javaClass")
      }

      val finalClasses = readReport(componentName, "classes.txt")
      assertThat(finalClasses).contains("com/example/kmp/$kotlinClass")
      assertThat(finalClasses).contains("com/example/generated/JavaCompiledFor$capName")
      assertThat(finalClasses).contains("com/example/allscope/AllScopeAppendedFor$capName")
      assertThat(finalClasses).contains("com/example/transformed/TransformedFor$capName")
      if (withJava) {
        assertThat(finalClasses).contains("com/example/kmp/$javaClass")
      }
    }

    kmpLib.assertAar(AarSelector.NO_BUILD_TYPE) {
      mainJar {
        classes()
          .containsAtLeast(
            "com/example/kmp/MainKotlinClass",
            "com/example/generated/JavaCompiledForAndroidMain",
            "com/example/allscope/AllScopeAppendedForAndroidMain",
            "com/example/transformed/TransformedForAndroidMain",
          )
        if (withJava) {
          classes().contains("com/example/kmp/MainJavaClass")
        }
      }
    }

    GeneratesApkDelegate(":kmpLib", kmpLib.buildDir.parent).assertApk(ApkSelector.NO_BUILD_TYPE.forTestSuite("androidTest")) {
      classes()
        .containsAtLeast(
          "com/example/kmp/DeviceTestKotlinClass",
          "com/example/generated/JavaCompiledForAndroidDeviceTest",
          "com/example/allscope/AllScopeAppendedForAndroidDeviceTest",
          "com/example/transformed/TransformedForAndroidDeviceTest",
          "com/example/generated/JavaCompiledForAndroidMain",
          "com/example/allscope/AllScopeAppendedForAndroidMain",
          "com/example/transformed/TransformedForAndroidMain",
        )
      if (withJava) {
        classes().contains("com/example/kmp/DeviceTestJavaClass")
      }
    }
  }
}

abstract class GenerateJavaFromPostCompilationTask : DefaultTask() {

  @get:InputFiles @get:Classpath abstract val inputJars: ListProperty<RegularFile>

  @get:InputFiles @get:Classpath abstract val inputDirectories: ListProperty<Directory>

  @get:Input abstract val generatedSimpleClassName: Property<String>

  @get:Input abstract val referencedKotlinClass: Property<String>

  @get:OutputFile abstract val reportFile: RegularFileProperty

  @get:OutputDirectory abstract val generatedSourcesDir: DirectoryProperty

  @TaskAction
  fun execute() {
    val discoveredClasses = collectClassNames(inputDirectories.get(), inputJars.get())
    val outReport = reportFile.get().asFile
    outReport.parentFile.mkdirs()
    outReport.writeText(discoveredClasses.joinToString("\n"))

    val simpleName = generatedSimpleClassName.get()
    val referenced = referencedKotlinClass.get()
    val sourceFile = File(generatedSourcesDir.get().asFile, "com/example/generated/$simpleName.java")
    sourceFile.parentFile.mkdirs()
    sourceFile.writeText(
      """
      package com.example.generated;

      public final class $simpleName {
        public static Class<?> referenced() {
          return $referenced.class;
        }
      }
      """
        .trimIndent()
    )
  }
}

abstract class TransformClassesTask : DefaultTask() {

  @get:InputFiles @get:Classpath abstract val inputJars: ListProperty<RegularFile>

  @get:InputFiles @get:Classpath abstract val inputDirectories: ListProperty<Directory>

  @get:Input abstract val markerClassName: Property<String>

  @get:OutputFile abstract val inputsReportFile: RegularFileProperty

  @get:OutputFile abstract val outputJar: RegularFileProperty

  @TaskAction
  fun execute() {
    val discoveredClasses = collectClassNames(inputDirectories.get(), inputJars.get())
    val report = inputsReportFile.get().asFile
    report.parentFile.mkdirs()
    report.writeText(discoveredClasses.joinToString("\n"))

    val jarFile = outputJar.get().asFile
    jarFile.parentFile.mkdirs()
    val writtenEntries = mutableSetOf<String>()
    ZipOutputStream(BufferedOutputStream(FileOutputStream(jarFile))).use { zos ->
      inputDirectories.get().forEach { dir ->
        val root = dir.asFile
        if (root.exists()) {
          root
            .walkTopDown()
            .filter { it.isFile }
            .forEach { file ->
              val entryName = file.relativeTo(root).invariantSeparatorsPath
              if (writtenEntries.add(entryName)) {
                zos.putNextEntry(ZipEntry(entryName))
                zos.write(file.readBytes())
                zos.closeEntry()
              }
            }
        }
      }
      inputJars.get().forEach { inputJar ->
        val file = inputJar.asFile
        if (file.exists()) {
          ZipFile(file).use { zip ->
            zip
              .entries()
              .asSequence()
              .filter { !it.isDirectory }
              .forEach { entry ->
                if (writtenEntries.add(entry.name)) {
                  zos.putNextEntry(ZipEntry(entry.name))
                  zip.getInputStream(entry).use { it.copyTo(zos) }
                  zos.closeEntry()
                }
              }
          }
        }
      }
      val markerEntry = "${markerClassName.get()}.class"
      if (writtenEntries.add(markerEntry)) {
        zos.putNextEntry(ZipEntry(markerEntry))
        zos.write(createEmptyClassBytes(markerClassName.get()))
        zos.closeEntry()
      }
    }
  }
}

abstract class GenerateClassTask : DefaultTask() {

  @get:Input abstract val generatedClassName: Property<String>

  @get:OutputDirectory abstract val outputDir: DirectoryProperty

  @TaskAction
  fun execute() {
    writeEmptyClass(outputDir.get().asFile, generatedClassName.get())
  }
}

abstract class GenerateJarTask : DefaultTask() {

  @get:Input abstract val generatedClassName: Property<String>

  @get:OutputFile abstract val outputJar: RegularFileProperty

  @TaskAction
  fun execute() {
    val jarFile = outputJar.get().asFile
    jarFile.parentFile.mkdirs()
    ZipOutputStream(BufferedOutputStream(FileOutputStream(jarFile))).use { zos ->
      val internalName = generatedClassName.get()
      zos.putNextEntry(ZipEntry("$internalName.class"))
      zos.write(createEmptyClassBytes(internalName))
      zos.closeEntry()
    }
  }
}

abstract class AppendGeneratedClassTask : DefaultTask() {

  @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val collectedClassesReport: RegularFileProperty

  @get:Input abstract val generatedClassName: Property<String>

  @get:OutputDirectory abstract val outputDir: DirectoryProperty

  @TaskAction
  fun execute() {
    check(collectedClassesReport.get().asFile.exists()) { "Expected collected classes report to exist" }
    writeEmptyClass(outputDir.get().asFile, generatedClassName.get())
  }
}

abstract class RecordClassesTask : DefaultTask() {

  @get:InputFiles @get:Classpath abstract val inputJars: ListProperty<RegularFile>

  @get:InputFiles @get:Classpath abstract val inputDirectories: ListProperty<Directory>

  @get:OutputFile abstract val reportFile: RegularFileProperty

  @TaskAction
  fun execute() {
    val discoveredClasses = collectClassNames(inputDirectories.get(), inputJars.get())
    val outReport = reportFile.get().asFile
    outReport.parentFile.mkdirs()
    outReport.writeText(discoveredClasses.joinToString("\n"))
  }
}

private fun collectClassNames(directories: List<Directory>, jars: List<RegularFile>): List<String> {
  val classes = sortedSetOf<String>()
  directories.forEach { dir ->
    val root = dir.asFile
    if (root.exists()) {
      root
        .walkTopDown()
        .filter { it.isFile && it.extension == "class" }
        .forEach { classFile ->
          classes.add(classFile.relativeTo(root).invariantSeparatorsPath.removeSuffix(".class"))
        }
    }
  }
  jars.forEach { jar ->
    val jarFile = jar.asFile
    if (jarFile.exists()) {
      ZipFile(jarFile).use { zip ->
        zip
          .entries()
          .asSequence()
          .filter { !it.isDirectory && it.name.endsWith(".class") }
          .forEach { entry ->
            classes.add(entry.name.removeSuffix(".class"))
          }
      }
    }
  }
  return classes.toList()
}

private fun createEmptyClassBytes(internalName: String): ByteArray {
  val cw = ClassWriter(0)
  cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null)
  val mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null)
  mv.visitCode()
  mv.visitVarInsn(Opcodes.ALOAD, 0)
  mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
  mv.visitInsn(Opcodes.RETURN)
  mv.visitMaxs(1, 1)
  mv.visitEnd()
  cw.visitEnd()
  return cw.toByteArray()
}

private fun writeEmptyClass(outputRoot: File, internalName: String) {
  val classFile = File(outputRoot, "$internalName.class")
  classFile.parentFile.mkdirs()
  classFile.writeBytes(createEmptyClassBytes(internalName))
}
