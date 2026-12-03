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

import com.android.build.gradle.integration.common.fixture.buildAllRuntimeClasspaths
import com.android.build.gradle.integration.common.fixture.project.GradleBuild
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.CustomObjectInstance
import com.android.build.gradle.integration.common.fixture.project.builder.StringHandler
import com.android.build.gradle.internal.dsl.BackupAgpTestSuiteImpl
import com.android.build.gradle.options.BooleanOption
import com.android.builder.model.v2.ide.GraphItem
import com.android.builder.model.v2.ide.Library
import com.android.builder.model.v2.ide.LibraryType
import com.android.builder.model.v2.ide.SyncIssue
import com.android.builder.model.v2.models.ModelBuilderParameter
import com.android.builder.model.v2.models.SourceType
import com.android.builder.model.v2.models.VariantDependencies
import com.android.builder.model.v2.models.VariantDependenciesAdjacencyList
import com.android.testutils.TestInputsGenerator
import com.android.testutils.generateAarWithContent
import com.android.testutils.truth.PathSubject
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.gradle.tooling.BuildAction
import org.gradle.tooling.BuildController
import org.junit.Rule
import org.junit.Test

private const val BACKUP_TEST_VERSION = "${BackupAgpTestSuiteImpl.DEFAULT_BACKUP_VERSION}-modeltest"

/**
 * Integration tests verifying how test suite dependencies are modeled in both [VariantDependencies] and [VariantDependenciesAdjacencyList]
 * V2 tooling models.
 */
class TestSuiteDependenciesModelTest {

  private val sharedAarBytes =
    generateAarWithContent(
      packageName = "com.example.sharedaar",
      mainJar = TestInputsGenerator.jarWithEmptyClasses(listOf("com/example/sharedaar/SharedAarClass")),
      resources = mapOf("values/strings.xml" to """<resources><string name="shared_aar">Shared</string></resources>""".toByteArray()),
      lintJar = TestInputsGenerator.jarWithEmptyClasses(listOf("com/example/sharedaar/SharedLint")),
    )

  private val sharedAarSourcesJarBytes = TestInputsGenerator.jarWithEmptyEntries(listOf("com/example/sharedaar/SharedAarClass.java"))

  private val sharedAarJavadocJarBytes = TestInputsGenerator.jarWithEmptyEntries(listOf("com/example/sharedaar/SharedAarClass.html"))

  private val localAarBytes =
    generateAarWithContent(
      packageName = "com.example.localaar",
      mainJar = TestInputsGenerator.jarWithEmptyClasses(listOf("com/example/localaar/LocalAarClass")),
      resources = mapOf("values/strings.xml" to """<resources><string name="local_aar">Local</string></resources>""".toByteArray()),
    )

  @get:Rule
  val rule =
    GradleRule.configure()
      .withMavenRepository {
        aar("com.example", "suite-aar", "1.0")
          .setMainEmptyClasses("com/example/suiteaar/SuiteAarClass")
          .addResource("values/strings.xml", """<resources><string name="suite_aar">Suite</string></resources>""")
          .withLintJar { addEmptyClasses("com/example/suiteaar/SuiteLint") }
        jar("com.example:suite-jar:1.0").addEmptyClasses("com/example/suitejar/SuiteJarClass")
        aar("androidx.test.backup", "backup", BACKUP_TEST_VERSION)
          .setMainEmptyClasses("androidx/test/backup/BackupAction")
          .addResource("values/strings.xml", """<resources><string name="backup_lib">Backup</string></resources>""")
          .withLintJar { addEmptyClasses("androidx/test/backup/BackupLint") }
        jar("androidx.test.backup:backup-host:$BACKUP_TEST_VERSION").addEmptyClasses("androidx/test/backup/host/BackupHost")
      }
      .from {
        settings { addRepository("shared-repo") }
        gradleProperties { add(BooleanOption.TEST_SUITE_SUPPORT, true) }
        rootProject {
          files {
            add("shared-repo/com/example/shared-aar/1.0/shared-aar-1.0.aar", sharedAarBytes)
            add("shared-repo/com/example/shared-aar/1.0/shared-aar-1.0-sources.jar", sharedAarSourcesJarBytes)
            add("shared-repo/com/example/shared-aar/1.0/shared-aar-1.0-javadoc.jar", sharedAarJavadocJarBytes)
            add(
              "shared-repo/com/example/shared-aar/1.0/shared-aar-1.0.pom",
              """
              <?xml version="1.0" encoding="UTF-8"?>
              <project xmlns="http://maven.apache.org/POM/4.0.0">
                <modelVersion>4.0.0</modelVersion>
                <groupId>com.example</groupId>
                <artifactId>shared-aar</artifactId>
                <version>1.0</version>
                <packaging>aar</packaging>
              </project>
              """
                .trimIndent(),
            )
          }
        }
        androidApplication(":app") {
          android { namespace = "com.example.app" }
        }
        androidLibrary(":androidLib") {
          android { namespace = "com.example.androidlib" }
        }
        javaLibrary(":javaLib") {}
      }

  @Test
  fun testSuiteExternalAarAndJarDependencies() {
    val build = rule.build {
      androidApplication(":app") {
        android {
          testOptions.customSuites.create("deviceSuite") {
            it.useJunitEngine.includeEngines.add("junit-jupiter")
            it.testApk {
              dependencies.implementation.add("com.example:suite-aar:1.0")
              dependencies.implementation.add("com.example:suite-jar:1.0")
            }
            it.targetVariants.add("debug")
            it.targets.create("device") {}
          }
          testOptions.customSuites.create("hostSuiteNoRes") {
            it.useJunitEngine.includeEngines.add("junit-jupiter")
            it.hostJar {
              enableAndroidResources = false
              dependencies.implementation.add("com.example:suite-aar:1.0")
              dependencies.implementation.add("com.example:suite-jar:1.0")
            }
            it.targetVariants.add("debug")
            it.targets.create("jvm") {}
          }
          testOptions.customSuites.create("hostSuiteWithRes") {
            it.useJunitEngine.includeEngines.add("junit-jupiter")
            it.hostJar {
              enableAndroidResources = true
              dependencies.implementation.add("com.example:suite-aar:1.0")
            }
            it.targetVariants.add("debug")
            it.targets.create("jvm") {}
          }
        }
      }
    }

    for (model in fetchBothVariantDependencyModels(build)) {
      for (suiteName in listOf("deviceSuite", "hostSuiteNoRes", "hostSuiteWithRes")) {
        val source = model.suiteSources(suiteName).single()
        val suiteAar =
          source.compileLibraries(model).singleOrNull {
            it.libraryInfo?.group == "com.example" && it.libraryInfo?.name == "suite-aar"
          }
        assertWithMessage("${model.label} $suiteName suite-aar").that(suiteAar).isNotNull()
        assertAndroidLibraryExploded(model.label, suiteAar!!, expectLintJar = true)
      }

      for (suiteName in listOf("deviceSuite", "hostSuiteNoRes")) {
        val source = model.suiteSources(suiteName).single()
        val suiteJar =
          source.compileLibraries(model).singleOrNull {
            it.libraryInfo?.group == "com.example" && it.libraryInfo?.name == "suite-jar"
          }
        assertWithMessage("${model.label} $suiteName suite-jar").that(suiteJar).isNotNull()
        assertThat(suiteJar!!.type).isEqualTo(LibraryType.JAVA_LIBRARY)
        assertThat(suiteJar.androidLibraryData).isNull()
        PathSubject.assertThat(suiteJar.artifact?.toPath()).exists()
      }
    }
  }

  @Test
  fun testSuiteLocalAarDependency() {
    val build = rule.build {
      androidApplication(":app") {
        files { add("libs/local.aar", localAarBytes) }
        android {
          testOptions.customSuites.create("localAarSuite") {
            it.useJunitEngine.includeEngines.add("junit-jupiter")
            it.testApk {
              dependencies.implementation.add(FilesDependencyNotation("libs/local.aar"))
            }
            it.targetVariants.add("debug")
            it.targets.create("device") {}
          }
        }
      }
    }

    for (model in fetchBothVariantDependencyModels(build)) {
      val source = model.suiteSources("localAarSuite").single()
      val localAar =
        source.compileLibraries(model).singleOrNull {
          it.libraryInfo?.group == "__local_aars__" && it.artifact?.name == "local.aar"
        }
      assertWithMessage("${model.label} local.aar library").that(localAar).isNotNull()
      assertAndroidLibraryExploded(model.label, localAar!!, expectLintJar = false)
    }
  }

  @Test
  fun testSuiteSubprojectDependencies() {
    val build = rule.build {
      androidApplication(":app") {
        android {
          testOptions.customSuites.create("projectDepsSuite") {
            it.useJunitEngine.includeEngines.add("junit-jupiter")
            it.testApk {
              dependencies.implementation.add(ProjectDependencyNotation(":androidLib"))
              dependencies.implementation.add(ProjectDependencyNotation(":javaLib"))
            }
            it.targetVariants.add("debug")
            it.targets.create("device") {}
          }
        }
      }
    }

    for (model in fetchBothVariantDependencyModels(build)) {
      val source = model.suiteSources("projectDepsSuite").single()
      val compileLibraries = source.compileLibraries(model)

      val androidLibEntries = model.libraries.values.filter { it.projectInfo?.projectPath == ":androidLib" }
      assertWithMessage("${model.label} :androidLib entries").that(androidLibEntries).hasSize(1)
      val androidLib = androidLibEntries.single()
      assertThat(androidLib.type).isEqualTo(LibraryType.PROJECT)
      assertThat(androidLib.artifact).isNull()
      assertThat(compileLibraries.map { it.key }).contains(androidLib.key)

      val javaLib = compileLibraries.singleOrNull { it.projectInfo?.projectPath == ":javaLib" }
      assertWithMessage("${model.label} :javaLib entry").that(javaLib).isNotNull()
      assertThat(javaLib!!.type).isEqualTo(LibraryType.PROJECT)
      assertThat(javaLib.artifact).isNotNull()
      assertThat(javaLib.artifact!!.name).endsWith(".jar")

      // Tested :app self-dependency should match androidTest/unitTest's java-api PROJECT entry without a secondary jar variant.
      val appApiEntries =
        model.libraries.values.filter {
          it.projectInfo?.projectPath == ":app" && it.projectInfo?.attributes?.get("org.gradle.usage") == "java-api"
        }
      assertWithMessage("${model.label} :app java-api entries").that(appApiEntries).hasSize(1)
      val appApi = appApiEntries.single()
      assertThat(appApi.type).isEqualTo(LibraryType.PROJECT)
      assertThat(appApi.artifact).isNull()
      assertThat(appApi.projectInfo?.attributes).doesNotContainKey("org.gradle.libraryelements")
      assertThat(compileLibraries.map { it.key }).contains(appApi.key)
    }
  }

  @Test
  fun testSharedAarWithMainCompileOnlyPreservesAndroidLibraryAndSources() {
    val build = rule.build {
      androidApplication(":app") {
        dependencies { compileOnly("com.example:shared-aar:1.0") }
        android {
          testOptions.customSuites.create("sharedSuite") {
            it.useJunitEngine.includeEngines.add("junit-jupiter")
            it.testApk { dependencies.implementation.add("com.example:shared-aar:1.0") }
            it.targetVariants.add("debug")
            it.targets.create("device") {}
          }
        }
      }
    }

    for (model in fetchBothVariantDependencyModels(build)) {
      val sharedEntries = model.libraries.values.filter { it.libraryInfo?.group == "com.example" && it.libraryInfo?.name == "shared-aar" }
      assertWithMessage("${model.label} shared-aar library entries").that(sharedEntries).hasSize(1)

      val sharedAar = sharedEntries.single()
      assertAndroidLibraryExploded(model.label, sharedAar, expectLintJar = true)
      assertWithMessage("${model.label} mainArtifact references shared-aar").that(model.mainCompileKeys).contains(sharedAar.key)
      assertWithMessage("${model.label} testSuite references shared-aar")
        .that(model.suiteSources("sharedSuite").single().compileKeys)
        .contains(sharedAar.key)
      assertWithMessage("${model.label} main srcJars preserved").that(sharedAar.srcJars).hasSize(1)
      PathSubject.assertThat(sharedAar.srcJars.single().toPath()).exists()
      assertThat(sharedAar.srcJars.single().name).isEqualTo("shared-aar-1.0-sources.jar")
      assertWithMessage("${model.label} main docJar preserved").that(sharedAar.docJar).isNotNull()
      PathSubject.assertThat(sharedAar.docJar!!.toPath()).exists()
      assertThat(sharedAar.docJar!!.name).isEqualTo("shared-aar-1.0-javadoc.jar")
    }
  }

  @Test
  fun testSuiteOnlyAarDoesNotPoisonCrossProjectAdditionalArtifacts() {
    val build = rule.build {
      androidLibrary(":androidLib") {
        android {
          testOptions.customSuites.create("libSuite") {
            it.useJunitEngine.includeEngines.add("junit-jupiter")
            it.testApk { dependencies.implementation.add("com.example:shared-aar:1.0") }
            it.targetVariants.add("debug")
            it.targets.create("device") {}
          }
        }
      }
      androidApplication(":app") {
        dependencies { implementation("com.example:shared-aar:1.0") }
      }
    }

    val modelPairs =
      listOf(
        build.modelBuilder
          .buildModelV2(
            GetTwoProjectsVariantDependenciesAction(
              firstProjectPath = ":androidLib",
              secondProjectPath = ":app",
              variantName = "debug",
              additionalArtifactsInModel = true,
              modelType = VariantDependencies::class.java,
            )
          )
          .first
          .let { (libModel, appModel) -> libModel.toView() to appModel.toView() },
        build.modelBuilder
          .buildModelV2(
            GetTwoProjectsVariantDependenciesAction(
              firstProjectPath = ":androidLib",
              secondProjectPath = ":app",
              variantName = "debug",
              additionalArtifactsInModel = true,
              modelType = VariantDependenciesAdjacencyList::class.java,
            )
          )
          .first
          .let { (libModel, appModel) -> libModel.toView() to appModel.toView() },
      )

    for ((libModel, appModel) in modelPairs) {
      val libSuiteSharedAar =
        libModel.suiteSources("libSuite").single().compileLibraries(libModel).singleOrNull {
          it.libraryInfo?.group == "com.example" && it.libraryInfo?.name == "shared-aar"
        }
      assertWithMessage("${libModel.label} :androidLib libSuite shared-aar").that(libSuiteSharedAar).isNotNull()
      assertWithMessage("${libModel.label} :androidLib mainArtifact should not depend on shared-aar")
        .that(libModel.mainCompileKeys)
        .doesNotContain(libSuiteSharedAar!!.key)
      assertAndroidLibraryExploded(libModel.label, libSuiteSharedAar, expectLintJar = true)
      assertWithMessage("${libModel.label} :androidLib libSuite srcJars").that(libSuiteSharedAar.srcJars).hasSize(1)
      assertThat(libSuiteSharedAar.srcJars.single().name).isEqualTo("shared-aar-1.0-sources.jar")
      assertWithMessage("${libModel.label} :androidLib libSuite docJar").that(libSuiteSharedAar.docJar).isNotNull()
      assertThat(libSuiteSharedAar.docJar!!.name).isEqualTo("shared-aar-1.0-javadoc.jar")

      val appCompileSharedAar =
        appModel.mainCompileKeys
          .mapNotNull { appModel.libraries[it] }
          .singleOrNull { it.libraryInfo?.group == "com.example" && it.libraryInfo?.name == "shared-aar" }
      assertWithMessage("${appModel.label} :app main compile shared-aar").that(appCompileSharedAar).isNotNull()
      assertAndroidLibraryExploded(appModel.label, appCompileSharedAar!!, expectLintJar = true)
      assertWithMessage("${appModel.label} :app main srcJars preserved").that(appCompileSharedAar.srcJars).hasSize(1)
      PathSubject.assertThat(appCompileSharedAar.srcJars.single().toPath()).exists()
      assertThat(appCompileSharedAar.srcJars.single().name).isEqualTo("shared-aar-1.0-sources.jar")
      assertWithMessage("${appModel.label} :app main docJar preserved").that(appCompileSharedAar.docJar).isNotNull()
      PathSubject.assertThat(appCompileSharedAar.docJar!!.toPath()).exists()
      assertThat(appCompileSharedAar.docJar!!.name).isEqualTo("shared-aar-1.0-javadoc.jar")
    }
  }

  @Test
  fun testSuiteOmitsAdditionalArtifactsWhenDisabled() {
    val build = rule.build {
      androidApplication(":app") {
        android {
          testOptions.customSuites.create("noAdditionalArtifactsSuite") {
            it.useJunitEngine.includeEngines.add("junit-jupiter")
            it.testApk { dependencies.implementation.add("com.example:shared-aar:1.0") }
            it.targetVariants.add("debug")
            it.targets.create("device") {}
          }
        }
      }
    }

    val models =
      listOf(
        build.modelBuilder
          .buildModelV2(
            GetVariantDependenciesAction(
              projectPath = ":app",
              variantName = "debug",
              additionalArtifactsInModel = false,
              modelType = VariantDependencies::class.java,
            )
          )
          .first
          .toView(),
        build.modelBuilder
          .buildModelV2(
            GetVariantDependenciesAction(
              projectPath = ":app",
              variantName = "debug",
              additionalArtifactsInModel = false,
              modelType = VariantDependenciesAdjacencyList::class.java,
            )
          )
          .first
          .toView(),
      )

    for (model in models) {
      val sharedAar =
        model.suiteSources("noAdditionalArtifactsSuite").single().compileLibraries(model).singleOrNull {
          it.libraryInfo?.group == "com.example" && it.libraryInfo?.name == "shared-aar"
        }
      assertWithMessage("${model.label} shared-aar").that(sharedAar).isNotNull()
      assertAndroidLibraryExploded(model.label, sharedAar!!, expectLintJar = true)
      assertWithMessage("${model.label} srcJars omitted when disabled").that(sharedAar.srcJars).isEmpty()
      assertWithMessage("${model.label} docJar omitted when disabled").that(sharedAar.docJar).isNull()
    }
  }

  @Test
  fun testUnresolvedTestSuiteDependencyIsReportedLeniently() {
    val missingCoordinate = "com.example.missing:does-not-exist:9.9.9"
    val build = rule.build {
      androidApplication(":app") {
        android {
          testOptions.customSuites.create("brokenSuite") {
            it.useJunitEngine.includeEngines.add("junit-jupiter")
            it.testApk { dependencies.implementation.add(missingCoordinate) }
            it.targetVariants.add("debug")
            it.targets.create("device") {}
          }
        }
      }
    }

    for (model in fetchBothVariantDependencyModels(build, ignoreSyncErrors = true)) {
      val source = model.suiteSources("brokenSuite").single()
      assertWithMessage("${model.label} unresolvedDependencies").that(source.unresolvedNames).contains(missingCoordinate)
    }
  }

  @Test
  fun testBackupTestSuiteResolvesBackupAarAndBackupHostJar() {
    val build = rule.build {
      gradleProperties { add(BooleanOption.ENABLE_BACKUP_TEST, true) }
      androidApplication(":app") {
        android {
          testOptions.backupTests.create("myBackup") {
            it.backupTestLibraryVersion = BACKUP_TEST_VERSION
            it.targetVariants.add("debug")
          }
        }
      }
    }

    for (model in fetchBothVariantDependencyModels(build)) {
      val sources = model.suiteSources("myBackup")
      val testApkSource = sources.single { it.type == SourceType.TEST_APK }
      val hostJarSource = sources.single { it.type == SourceType.HOST_JAR }

      val backupAar =
        testApkSource.compileLibraries(model).singleOrNull {
          it.libraryInfo?.group == "androidx.test.backup" && it.libraryInfo?.name == "backup"
        }
      assertWithMessage("${model.label} androidx.test.backup:backup").that(backupAar).isNotNull()
      assertAndroidLibraryExploded(model.label, backupAar!!, expectLintJar = true)

      val backupHostJar =
        hostJarSource.compileLibraries(model).singleOrNull {
          it.libraryInfo?.group == "androidx.test.backup" && it.libraryInfo?.name == "backup-host"
        }
      assertWithMessage("${model.label} androidx.test.backup:backup-host").that(backupHostJar).isNotNull()
      assertThat(backupHostJar!!.type).isEqualTo(LibraryType.JAVA_LIBRARY)
      assertThat(backupHostJar.androidLibraryData).isNull()
      PathSubject.assertThat(backupHostJar.artifact?.toPath()).exists()
    }
  }

  private fun assertAndroidLibraryExploded(modelLabel: String, library: Library, expectLintJar: Boolean) {
    assertWithMessage("$modelLabel ${library.key} type").that(library.type).isEqualTo(LibraryType.ANDROID_LIBRARY)
    val androidData = checkNotNull(library.androidLibraryData) { "$modelLabel ${library.key} androidLibraryData was null" }
    assertWithMessage("$modelLabel ${library.key} compileJarFiles").that(androidData.compileJarFiles).isNotEmpty()
    val classesJar = androidData.compileJarFiles.singleOrNull { it.name == "classes.jar" }
    assertWithMessage("$modelLabel ${library.key} classes.jar in ${androidData.compileJarFiles}").that(classesJar).isNotNull()
    PathSubject.assertThat(classesJar!!.toPath()).exists()
    assertThat(classesJar.parentFile.name).isEqualTo("jars")
    PathSubject.assertThat(androidData.manifest.toPath()).exists()
    PathSubject.assertThat(androidData.resFolder.toPath()).exists()
    if (expectLintJar) {
      assertWithMessage("$modelLabel ${library.key} lintJar").that(library.lintJar).isNotNull()
      PathSubject.assertThat(library.lintJar!!.toPath()).exists()
    } else {
      assertWithMessage("$modelLabel ${library.key} lintJar").that(library.lintJar).isNull()
    }
  }

  private fun fetchBothVariantDependencyModels(
    build: GradleBuild,
    ignoreSyncErrors: Boolean = false,
  ): List<VariantDepsView> {
    val severity = if (ignoreSyncErrors) SyncIssue.SEVERITY_ERROR else SyncIssue.SEVERITY_WARNING
    val standardModel =
      checkNotNull(
        build.modelBuilder.ignoreSyncIssues(severity).fetchModels(variantName = "debug").container.getProject(":app").variantDependencies
      )
    val adjacencyModel =
      build.modelBuilder
        .buildModelV2(
          GetVariantDependenciesAction(
            projectPath = ":app",
            variantName = "debug",
            additionalArtifactsInModel = true,
            modelType = VariantDependenciesAdjacencyList::class.java,
          )
        )
        .first

    return listOf(standardModel.toView(), adjacencyModel.toView())
  }

  private data class SourceDepsView(
    val name: String,
    val type: SourceType,
    val compileKeys: Set<String>,
    val unresolvedNames: List<String>,
  ) {
    fun compileLibraries(model: VariantDepsView): List<Library> = compileKeys.mapNotNull { model.libraries[it] }
  }

  private data class VariantDepsView(
    val label: String,
    val libraries: Map<String, Library>,
    val mainCompileKeys: Set<String>,
    val suites: Map<String, List<SourceDepsView>>,
  ) {
    fun suiteSources(suiteName: String): List<SourceDepsView> =
      checkNotNull(suites[suiteName]) { "$label missing suite '$suiteName' in ${suites.keys}" }
  }

  private fun VariantDependencies.toView(): VariantDepsView =
    VariantDepsView(
      label = "VariantDependencies",
      libraries = libraries,
      mainCompileKeys = collectKeys(mainArtifact.compileDependencies),
      suites =
        testSuiteArtifacts.mapValues { (_, suiteDeps) ->
          suiteDeps.sourcesDependencies.map { source ->
            SourceDepsView(
              name = source.name,
              type = source.type,
              compileKeys = collectKeys(source.artifactDependencies.compileDependencies),
              unresolvedNames = source.artifactDependencies.unresolvedDependencies.map { it.name },
            )
          }
        },
    )

  private fun VariantDependenciesAdjacencyList.toView(): VariantDepsView =
    VariantDepsView(
      label = "VariantDependenciesAdjacencyList",
      libraries = libraries,
      mainCompileKeys = mainArtifact.compileDependencies.flatMapTo(LinkedHashSet()) { listOf(it.from, it.to) },
      suites =
        testSuiteArtifacts.mapValues { (_, suiteDeps) ->
          suiteDeps.sourcesDependencies.map { source ->
            SourceDepsView(
              name = source.name,
              type = source.type,
              compileKeys = source.artifactDependencies.compileDependencies.flatMapTo(LinkedHashSet()) { listOf(it.from, it.to) },
              unresolvedNames = source.artifactDependencies.unresolvedDependencies.map { it.name },
            )
          }
        },
    )

  private fun collectKeys(items: List<GraphItem>): Set<String> {
    val keys = LinkedHashSet<String>()
    fun visit(item: GraphItem) {
      if (keys.add(item.key)) {
        item.dependencies.forEach(::visit)
      }
    }
    items.forEach(::visit)
    return keys
  }

  private class ProjectDependencyNotation(private val path: String) : CharSequence by path, CustomObjectInstance {
    override fun toString(handler: StringHandler) = "project.dependencyFactory.createProjectDependency(${handler.quoteString(path)})"
  }

  private class FilesDependencyNotation(private val path: String) : CharSequence by path, CustomObjectInstance {
    override fun toString(handler: StringHandler) = "project.dependencyFactory.create(project.files(${handler.quoteString(path)}))"
  }
}

private class GetVariantDependenciesAction<T : Any>(
  private val projectPath: String,
  private val variantName: String,
  private val additionalArtifactsInModel: Boolean,
  private val modelType: Class<T>,
) : BuildAction<T> {
  override fun execute(controller: BuildController): T {
    val project = controller.buildModel.projects.single { it.path == projectPath }
    return checkNotNull(
      controller.findModel(project, modelType, ModelBuilderParameter::class.java) {
        it.variantName = variantName
        it.buildAllRuntimeClasspaths()
        it.additionalArtifactsInModel = additionalArtifactsInModel
      }
    ) {
      "No ${modelType.simpleName} model for $projectPath ($variantName)"
    }
  }
}

private class GetTwoProjectsVariantDependenciesAction<T : Any>(
  private val firstProjectPath: String,
  private val secondProjectPath: String,
  private val variantName: String,
  private val additionalArtifactsInModel: Boolean,
  private val modelType: Class<T>,
) : BuildAction<Pair<T, T>> {
  override fun execute(controller: BuildController): Pair<T, T> {
    val firstProject = controller.buildModel.projects.single { it.path == firstProjectPath }
    val secondProject = controller.buildModel.projects.single { it.path == secondProjectPath }
    val first =
      checkNotNull(
        controller.findModel(firstProject, modelType, ModelBuilderParameter::class.java) {
          it.variantName = variantName
          it.buildAllRuntimeClasspaths()
          it.additionalArtifactsInModel = additionalArtifactsInModel
        }
      ) {
        "No ${modelType.simpleName} model for $firstProjectPath ($variantName)"
      }
    val second =
      checkNotNull(
        controller.findModel(secondProject, modelType, ModelBuilderParameter::class.java) {
          it.variantName = variantName
          it.buildAllRuntimeClasspaths()
          it.additionalArtifactsInModel = additionalArtifactsInModel
        }
      ) {
        "No ${modelType.simpleName} model for $secondProjectPath ($variantName)"
      }
    return first to second
  }
}
