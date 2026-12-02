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

package com.android.build.gradle.internal.lint

import com.android.SdkConstants
import com.android.build.gradle.internal.attributes.VariantAttr
import com.android.build.gradle.internal.fixtures.FakeArtifactCollection
import com.android.build.gradle.internal.fixtures.FakeBuildIdentifier
import com.android.build.gradle.internal.fixtures.FakeLogger
import com.android.build.gradle.internal.fixtures.FakeObjectFactory
import com.android.build.gradle.internal.fixtures.FakeProjectComponentIdentifier
import com.android.build.gradle.internal.fixtures.FakeResolvedVariantResult
import com.android.build.gradle.internal.ide.dependencies.MavenCoordinatesCacheBuildService
import com.android.build.gradle.internal.ide.dependencies.ResolvedArtifact
import com.android.build.gradle.internal.services.StringCachingBuildService
import com.android.ide.common.caching.CreatingCache
import com.android.tools.lint.model.DefaultLintModelAndroidLibrary
import com.android.tools.lint.model.DefaultLintModelMavenName
import com.android.tools.lint.model.DefaultLintModelModuleLibrary
import com.android.tools.lint.model.LintModelLibrary
import com.android.utils.FileUtils
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.gradle.api.artifacts.ArtifactCollection
import org.gradle.api.artifacts.component.ComponentArtifactIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.attributes.AttributeContainer
import org.gradle.api.capabilities.Capability
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

class CheckDependenciesLintModelArtifactHandlerTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  // FakeLogger.warn(String) records to traces instead of warnings.
  private val logger =
    object : FakeLogger() {
      override fun warn(message: String) {
        warnings.add(message)
      }
    }

  private val mavenCoordinatesCache: MavenCoordinatesCacheBuildService by lazy {
    val project = ProjectBuilder.builder().withProjectDir(temporaryFolder.newFolder()).build()
    val stringCache = StringCachingBuildService.RegistrationAction(project).execute()
    MavenCoordinatesCacheBuildService.RegistrationAction(project, stringCache).execute().get()
  }

  @Test
  fun `android module with lint model returns module library without warning`() {
    val lintModelDir = temporaryFolder.newFolder("lib-lint-model")
    val lintJar = File(temporaryFolder.root, "lib-lint.jar")
    val componentId = projectComponentId(":lib")
    val handler = createHandler(runtimeLintModels = projectArtifacts(componentId, "debug", lintModelDir))

    val library = handler.handleAndroid(componentId, "debug", isProvided = true, lintJar = lintJar)

    assertModuleLibrary(library, ":lib", ":@@:lib::debug", lintJar, provided = true)
    assertThat(logger.warnings).isEmpty()
  }

  @Test
  fun `self android module returns module library without warning`() {
    val library = createHandler().handleAndroid(projectComponentId(":app"), "debug")

    assertModuleLibrary(library, ":app", ":@@:app::debug", lintJar = null, provided = false)
    assertThat(logger.warnings).isEmpty()
  }

  @Test
  fun `android module without lint model warns and falls back to exploded aar`() {
    val explodedAarDir = temporaryFolder.newFolder("kmpLib-exploded-aar")
    val localLibJar = File(explodedAarDir, "libs/local.jar")
    val componentId = projectComponentId(":kmpLib")
    val handler =
      createHandler(
        localJarsByFolder = mapOf(explodedAarDir to listOf(localLibJar)),
        runtimeExplodedAars = projectArtifacts(componentId, "androidMain", explodedAarDir),
      )

    val library = handler.handleAndroid(componentId, "androidMain")

    assertThat(logger.warnings)
      .containsExactly(
        "Warning: Lint will treat :kmpLib as an external dependency and not analyze it.\n" +
          " * Recommended Action: Apply the 'com.android.lint' plugin to project :kmpLib " +
          "(for Kotlin Multiplatform Android libraries) or ensure lint is enabled for its variant " +
          "to enable lint to analyze those sources.\n"
      )
    assertThat(library).isInstanceOf(DefaultLintModelAndroidLibrary::class.java)
    with(library as DefaultLintModelAndroidLibrary) {
      assertThat(identifier).isEqualTo(":@@:kmpLib::androidMain")
      assertThat(folder).isEqualTo(explodedAarDir)
      assertThat(jarFiles)
        .containsExactly(FileUtils.join(explodedAarDir, SdkConstants.FD_JARS, SdkConstants.FN_CLASSES_JAR), localLibJar)
        .inOrder()
      assertThat(manifest).isEqualTo(File(explodedAarDir, SdkConstants.FN_ANDROID_MANIFEST_XML))
      assertThat(resFolder).isEqualTo(File(explodedAarDir, SdkConstants.FD_RES))
      assertThat(assetsFolder).isEqualTo(File(explodedAarDir, SdkConstants.FD_ASSETS))
      assertThat(lintJar).isEqualTo(File(explodedAarDir, SdkConstants.FN_LINT_JAR))
      assertThat(publicResources).isEqualTo(File(explodedAarDir, SdkConstants.FN_PUBLIC_TXT))
      assertThat(symbolFile).isEqualTo(File(explodedAarDir, SdkConstants.FN_RESOURCE_TEXT))
      assertThat(externalAnnotations).isEqualTo(File(explodedAarDir, SdkConstants.FN_ANNOTATIONS_ZIP))
      assertThat(proguardRules).isEqualTo(File(explodedAarDir, SdkConstants.FN_PROGUARD_TXT))
      assertThat(provided).isFalse()
      assertThat(resolvedCoordinates).isEqualTo(DefaultLintModelMavenName("artifacts", ":kmpLib", "unspecified"))
      assertThat(partialResultsDir).isNull()
    }
  }

  @Test
  fun `android module without lint model suppresses warning when warn flag is false and uses compile exploded aar`() {
    val explodedAarDir = temporaryFolder.newFolder("kmpLib-compile-exploded-aar")
    val customLintJar = File(temporaryFolder.root, "custom-lint.jar")
    val componentId = projectComponentId(":kmpLib")
    val handler = createHandler(compileExplodedAars = projectArtifacts(componentId, "androidMain", explodedAarDir), warn = false)

    val library = handler.handleAndroid(componentId, "androidMain", isProvided = true, lintJar = customLintJar)

    assertThat(logger.warnings).isEmpty()
    assertThat(library).isInstanceOf(DefaultLintModelAndroidLibrary::class.java)
    with(library as DefaultLintModelAndroidLibrary) {
      assertThat(folder).isEqualTo(explodedAarDir)
      assertThat(lintJar).isEqualTo(customLintJar)
      assertThat(provided).isTrue()
    }
  }

  @Test
  fun `android module without lint model or exploded aar returns module library without warning`() {
    val lintJar = File(temporaryFolder.root, "lib-lint.jar")
    val library = createHandler().handleAndroid(projectComponentId(":kmpLib"), "androidMain", lintJar = lintJar)

    assertThat(logger.warnings).isEmpty()
    assertModuleLibrary(library, ":kmpLib", ":@@:kmpLib::androidMain", lintJar, provided = false)
  }

  @Test
  fun `android module and test fixtures without lint model warn only once`() {
    val mainExplodedAar = temporaryFolder.newFolder("lib-exploded-aar")
    val testFixturesExplodedAar = temporaryFolder.newFolder("lib-testFixtures-exploded-aar")
    val componentId = projectComponentId(":lib")
    val handler =
      createHandler(
        runtimeExplodedAars =
          FakeArtifactCollection(
            mutableSetOf(
              projectArtifact(componentId, "debug", mainExplodedAar),
              projectArtifact(componentId, "debug", testFixturesExplodedAar, isTestFixtures = true),
            )
          )
      )

    val mainLib = handler.handleAndroid(componentId, "debug")
    val fixturesLib = handler.handleAndroid(componentId, "debug", isTestFixtures = true)

    assertThat((mainLib as DefaultLintModelAndroidLibrary).folder).isEqualTo(mainExplodedAar)
    assertThat((fixturesLib as DefaultLintModelAndroidLibrary).folder).isEqualTo(testFixturesExplodedAar)
    assertThat(logger.warnings)
      .containsExactly(
        "Warning: Lint will treat :lib as an external dependency and not analyze it.\n" +
          " * Recommended Action: Apply the 'com.android.lint' plugin to project :lib " +
          "(for Kotlin Multiplatform Android libraries) or ensure lint is enabled for its variant " +
          "to enable lint to analyze those sources.\n"
      )
  }

  private fun createHandler(
    localJarsByFolder: Map<File, List<File>> = emptyMap(),
    runtimeLintModels: ArtifactCollection = FakeArtifactCollection(mutableSetOf()),
    runtimeExplodedAars: ArtifactCollection? = FakeArtifactCollection(mutableSetOf()),
    compileExplodedAars: ArtifactCollection? = FakeArtifactCollection(mutableSetOf()),
    warn: Boolean = true,
  ) =
    CheckDependenciesLintModelArtifactHandler(
      dependencyCaches = DependencyCaches(CreatingCache { localJarsByFolder[it] ?: emptyList() }, mavenCoordinatesCache),
      thisProject = ProjectKey(":", ":app", "debug"),
      projectRuntimeLintModels = runtimeLintModels,
      projectCompileLintModels = FakeArtifactCollection(mutableSetOf()),
      projectRuntimeExplodedAars = runtimeExplodedAars,
      projectCompileExplodedAars = compileExplodedAars,
      compileProjectJars = FakeArtifactCollection(mutableSetOf()),
      runtimeProjectJars = FakeArtifactCollection(mutableSetOf()),
      warnIfProjectTreatedAsExternalDependency = warn,
      logger = logger,
    )

  private fun CheckDependenciesLintModelArtifactHandler.handleAndroid(
    componentId: ProjectComponentIdentifier,
    variantName: String,
    isProvided: Boolean = false,
    lintJar: File? = null,
    isTestFixtures: Boolean = false,
  ): LintModelLibrary =
    handleArtifact(
      ResolvedArtifact(
        componentIdentifier = componentId,
        variant = FakeResolvedVariantResult(),
        variantName = variantName,
        artifactFile = null,
        isTestFixturesArtifact = isTestFixtures,
        extractedFolder = null,
        publishedLintJar = null,
        dependencyType = ResolvedArtifact.DependencyType.ANDROID,
        isWrappedModule = false,
      ),
      isProvided = isProvided,
      lintJarMap = lintJar?.let { mapOf(componentId to it) },
    )

  private fun assertModuleLibrary(library: LintModelLibrary, projectPath: String, identifier: String, lintJar: File?, provided: Boolean) {
    assertThat(library).isInstanceOf(DefaultLintModelModuleLibrary::class.java)
    with(library as DefaultLintModelModuleLibrary) {
      assertThat(this.projectPath).isEqualTo(projectPath)
      assertThat(this.identifier).isEqualTo(identifier)
      assertThat(this.lintJar).isEqualTo(lintJar)
      assertThat(this.provided).isEqualTo(provided)
    }
  }

  private fun projectComponentId(path: String): ProjectComponentIdentifier =
    object : ProjectComponentIdentifier by FakeProjectComponentIdentifier(projectPath = path, buildIdentifier = FakeBuildIdentifier(":")) {
      override fun getBuildTreePath(): String = path
    }

  private fun projectArtifacts(componentId: ProjectComponentIdentifier, variantName: String, artifactFile: File): ArtifactCollection =
    FakeArtifactCollection(mutableSetOf(projectArtifact(componentId, variantName, artifactFile)))

  private fun projectArtifact(
    componentId: ProjectComponentIdentifier,
    variantName: String,
    artifactFile: File,
    isTestFixtures: Boolean = false,
  ): ResolvedArtifactResult {
    val artifactId = mock<ComponentArtifactIdentifier> { on { componentIdentifier } doReturn componentId }
    val attrs =
      mock<AttributeContainer> {
        on { getAttribute(VariantAttr.ATTRIBUTE) } doReturn FakeObjectFactory.factory.named(VariantAttr::class.java, variantName)
      }
    val capabilities =
      if (isTestFixtures) {
        mutableListOf(mock<Capability> { on { name } doReturn "${componentId.projectName}-test-fixtures" })
      } else {
        mutableListOf()
      }
    val resolvedVariant = FakeResolvedVariantResult(attributes = attrs, capabilities = capabilities)
    return mock<ResolvedArtifactResult> {
      on { id } doReturn artifactId
      on { variant } doReturn resolvedVariant
      on { file } doReturn artifactFile
    }
  }
}
