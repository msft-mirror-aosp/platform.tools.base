/*
 * Copyright (C) 2021 The Android Open Source Project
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

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.artifact.impl.ArtifactsImpl
import com.android.build.api.dsl.Lint
import com.android.build.api.variant.impl.AndroidVersionImpl
import com.android.build.gradle.internal.component.KmpCreationConfig
import com.android.build.gradle.internal.dependency.VariantDependencies
import com.android.build.gradle.internal.dsl.LintImpl
import com.android.build.gradle.internal.fixtures.FakeSyncIssueReporter
import com.android.build.gradle.internal.plugins.BasePlugin
import com.android.build.gradle.internal.profile.NoOpAnalyticsService
import com.android.build.gradle.internal.services.AndroidLocationsBuildService
import com.android.build.gradle.internal.services.LintClassLoaderBuildService
import com.android.build.gradle.internal.services.createDslServices
import com.android.build.gradle.internal.services.createProjectServices
import com.android.build.gradle.internal.services.createTaskCreationServices
import com.android.build.gradle.internal.tasks.factory.GlobalTaskCreationConfig
import com.android.build.gradle.options.ProjectOptions
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.gradle.api.GradleException
import org.gradle.api.JavaVersion
import org.gradle.api.NamedDomainObjectCollection
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainSpec
import org.gradle.jvm.toolchain.JvmVendorSpec
import org.gradle.testfixtures.ProjectBuilder
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.KotlinTarget
import org.junit.Assert.assertThrows
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class AndroidLintInputsTest {

  @get:Rule val temporaryFolder = TemporaryFolder()
  private val project: Project by lazy { ProjectBuilder.builder().withProjectDir(temporaryFolder.newFolder()).build() }

  @Test
  fun `check default when override is not set`() {
    val issueReporter = FakeSyncIssueReporter(throwOnError = false)
    val lintVersion =
      getLintMavenArtifactVersion(
        versionOverride = null,
        reporter = issueReporter,
        defaultVersion = "30.0.0-rc01",
        agpVersion = "7.0.0-rc01",
      )
    assertThat(lintVersion).isEqualTo("30.0.0-rc01")
    assertThat(issueReporter.errors).hasSize(0)
    assertThat(issueReporter.warnings).hasSize(0)
  }

  @Test
  fun `check lint version can be overridden with a valid newer version`() {
    val issueReporter = FakeSyncIssueReporter(throwOnError = false)
    val lintVersion =
      getLintMavenArtifactVersion(
        versionOverride = "7.1.0-alpha04",
        reporter = issueReporter,
        defaultVersion = "30.0.0-rc01",
        agpVersion = "7.0.0-rc01",
      )
    assertThat(lintVersion).isEqualTo("30.1.0-alpha04")
    assertThat(issueReporter.errors).hasSize(0)
    assertThat(issueReporter.warnings).hasSize(0)
  }

  @Test
  fun `check lint version override with invalid version`() {
    val issueReporter = FakeSyncIssueReporter(throwOnError = false)
    val lintVersion =
      getLintMavenArtifactVersion(
        versionOverride = "+",
        reporter = issueReporter,
        defaultVersion = "30.0.0-rc01",
        agpVersion = "7.0.0-rc01",
      )
    assertThat(lintVersion).isEqualTo("30.0.0-rc01")
    assertThat(issueReporter.errors).hasSize(1)
    assertThat(issueReporter.warnings).hasSize(0)
    assertThat(issueReporter.errors.single())
      .isEqualTo(
        """
        Could not parse lint version override '+'
        Recommendation: Remove or update the gradle property android.experimental.lint.version to be at least 7.0.0-rc01
        """
          .trimIndent()
      )
  }

  @Test
  fun `check lint version override with outdated version`() {
    val issueReporter = FakeSyncIssueReporter(throwOnError = false)

    val lintVersion =
      getLintMavenArtifactVersion(
        versionOverride = "7.0.0-alpha05",
        reporter = issueReporter,
        defaultVersion = "30.0.0-alpha06",
        agpVersion = "7.0.0-alpha06",
      )
    assertThat(lintVersion).isEqualTo("30.0.0-alpha06")
    assertThat(issueReporter.errors).hasSize(1)
    assertThat(issueReporter.warnings).hasSize(0)
    assertThat(issueReporter.errors.single())
      .isEqualTo(
        """
        Lint must be at least version 7.0.0-alpha06
        Recommendation: Remove or update the gradle property android.experimental.lint.version to be at least 7.0.0-alpha06
        """
          .trimIndent()
      )
  }

  @Test
  fun `check java version initialization`() {
    val systemPropertyInputs = project.objects.newInstance(SystemPropertyInputs::class.java)
    systemPropertyInputs.initialize(project.providers, LintMode.ANALYSIS)

    // Verify that the lint input gets populated with the current JVM's major version
    assertThat(systemPropertyInputs.javaVersion.get()).isEqualTo(JavaVersion.current().majorVersion)
  }

  @Test
  fun `check java version normalization expectations`() {
    // Since we now rely on Gradle's JavaVersion to parse the system property,
    // we verify that Gradle correctly normalizes these expected version strings.
    fun check(javaVersion: String, expectedMajorVersion: String) {
      assertThat(JavaVersion.toVersion(javaVersion).majorVersion).isEqualTo(expectedMajorVersion)
    }

    check("1.8.0_292", "8")
    check("11.0.1", "11")
    check("17", "17")
    check("17.0.17+10-LTS", "17")
    check("17+35-LTS-2724", "17")
  }

  @Test
  fun `check isLintRunInProcess logic`() {
    // When no toolchain spec is provided, runInProcess respects its parameter
    assertThat(isLintRunInProcess(runInProcess = true)).isTrue()
    assertThat(isLintRunInProcess(runInProcess = false)).isFalse()

    // When toolchain spec is present, runInProcess is always forced to false
    assertThat(isLintRunInProcess(runInProcess = true, hasToolchainSpec = true)).isFalse()
    assertThat(isLintRunInProcess(runInProcess = false, hasToolchainSpec = true)).isFalse()
  }

  @Test
  fun `check androidLint configuration is accessible and configurable`() {
    val repoDir = temporaryFolder.newFolder("repo")
    project.repositories.maven { it.url = repoDir.toURI() }

    createMavenArtifact(repoDir, "org.ow2.asm", "asm", "9.0")
    createMavenArtifact(repoDir, "org.ow2.asm", "asm", "9.1")

    project.configurations.create("androidLintTool") { config ->
      config.resolutionStrategy.eachDependency {
        if (it.requested.group == "org.ow2.asm") {
          it.useVersion("9.1")
        }
      }
    }

    val issueReporter = FakeSyncIssueReporter(throwOnError = false)
    val projectOptions = ProjectOptions(project.providers)

    val lintFromMaven = LintFromMaven.from(project, projectOptions, issueReporter)
    val config = lintFromMaven.files as Configuration

    assertThat(config.name).isEqualTo("androidLintTool")
    assertThat(project.configurations.findByName("androidLintTool")).isNotNull()

    config.dependencies.clear()
    config.dependencies.add(project.dependencies.create("org.ow2.asm:asm:9.0"))

    val resolved = config.resolvedConfiguration.firstLevelModuleDependencies
    assertThat(resolved).hasSize(1)
    assertThat(resolved.first().moduleGroup).isEqualTo("org.ow2.asm")
    assertThat(resolved.first().moduleName).isEqualTo("asm")
    assertThat(resolved.first().moduleVersion).isEqualTo("9.1")
  }

  @Test
  fun `check custom lint checks configurations`() {
    val lintChecks = BasePlugin.createCustomLintChecksConfig(project)
    assertThat(lintChecks.name).isEqualTo(VariantDependencies.CONFIG_NAME_LINTCHECKS)
    assertThat(lintChecks.isCanBeConsumed).isFalse()
    assertThat(lintChecks.description).isEqualTo("Configuration to apply external lint check jar")

    val compileClasspath = project.configurations.create("compileClasspath")
    val runtimeClasspath = project.configurations.create("runtimeClasspath")
    val lintChecksClasspath =
      maybeCreateLintChecksClasspath(
        project,
        "debug",
        compileClasspath,
        runtimeClasspath,
      )
    assertThat(lintChecksClasspath.name).isEqualTo("debugLintChecksClasspath")
    assertThat(lintChecksClasspath.isCanBeConsumed).isFalse()
    assertThat(lintChecksClasspath.description).isEqualTo("Resolved configuration for lint check compilation for variant: debug")
  }

  @Test
  fun `test baseline convention with DSL baseline set`() {
    checkBaselineConvention(
      setup = { projectDir, lintOptions ->
        val dslBaseline = File(projectDir, "dsl-baseline.xml")
        dslBaseline.createNewFile()
        lintOptions.baseline = dslBaseline
        dslBaseline
      },
      useBaselineConvention = true,
      expectedDefaultBaseline = false,
    )
  }

  @Test
  fun `test baseline convention with default file exists`() {
    checkBaselineConvention(
      setup = { projectDir, _ ->
        val defaultBaseline = File(projectDir, "lint-baseline.xml")
        defaultBaseline.createNewFile()
        defaultBaseline
      },
      useBaselineConvention = true,
      expectedDefaultBaseline = true,
    )
  }

  @Test
  fun `test baseline convention with default file does not exist, not updating`() {
    checkBaselineConvention(
      setup = { projectDir, _ -> File(projectDir, "lint-baseline.xml") },
      useBaselineConvention = true,
      expectedDefaultBaseline = true,
    )
  }

  @Test
  fun `test baseline convention with default file does not exist, updating`() {
    checkBaselineConvention(
      setup = { projectDir, _ -> File(projectDir, "lint-baseline.xml") },
      mode = LintMode.UPDATE_BASELINE,
      useBaselineConvention = true,
      expectedDefaultBaseline = true,
    )
  }

  @Test
  fun `test baseline convention disabled by property`() {
    checkBaselineConvention(
      setup = { projectDir, _ ->
        val defaultBaseline = File(projectDir, "lint-baseline.xml")
        defaultBaseline.createNewFile()
        null
      },
      useBaselineConvention = false,
      expectedDefaultBaseline = false,
    )
  }

  @Test
  fun `test target baseline convention disabled when useBaselineConvention is false`() {
    checkBaselineConvention(
      setup = { projectDir, _ ->
        val targetBaseline = File(projectDir, LINT_BASELINE_ANDROID_FILE_NAME)
        targetBaseline.createNewFile()
        val legacyBaseline = File(projectDir, LINT_BASELINE_FILE_NAME)
        legacyBaseline.createNewFile()
        null
      },
      useBaselineConvention = false,
      defaultBaselineFileName = LINT_BASELINE_ANDROID_FILE_NAME,
      expectedDefaultBaseline = false,
    )
  }

  @Test
  fun `test target baseline convention with target file exists`() {
    checkBaselineConvention(
      setup = { projectDir, _ ->
        val targetBaseline = File(projectDir, LINT_BASELINE_ANDROID_FILE_NAME)
        targetBaseline.createNewFile()
        targetBaseline
      },
      useBaselineConvention = true,
      defaultBaselineFileName = LINT_BASELINE_ANDROID_FILE_NAME,
      expectedDefaultBaseline = true,
    )
  }

  @Test
  fun `test target baseline convention with target file missing, legacy exists, reporting mode`() {
    checkBaselineConvention(
      setup = { projectDir, _ ->
        val legacyBaseline = File(projectDir, LINT_BASELINE_FILE_NAME)
        legacyBaseline.createNewFile()
        legacyBaseline
      },
      mode = LintMode.REPORTING,
      useBaselineConvention = true,
      defaultBaselineFileName = LINT_BASELINE_ANDROID_FILE_NAME,
      expectedDefaultBaseline = true,
    )
  }

  @Test
  fun `test target baseline convention with target file missing, legacy exists, updating mode`() {
    checkBaselineConvention(
      setup = { projectDir, _ ->
        val legacyBaseline = File(projectDir, LINT_BASELINE_FILE_NAME)
        legacyBaseline.createNewFile()
        File(projectDir, LINT_BASELINE_ANDROID_FILE_NAME)
      },
      mode = LintMode.UPDATE_BASELINE,
      useBaselineConvention = true,
      defaultBaselineFileName = LINT_BASELINE_ANDROID_FILE_NAME,
      expectedDefaultBaseline = true,
    )
  }

  @Test
  fun `test target baseline convention with both target and legacy files exist, reporting mode`() {
    checkBaselineConvention(
      setup = { projectDir, _ ->
        val legacyBaseline = File(projectDir, LINT_BASELINE_FILE_NAME)
        legacyBaseline.createNewFile()
        val targetBaseline = File(projectDir, LINT_BASELINE_JVM_FILE_NAME)
        targetBaseline.createNewFile()
        targetBaseline
      },
      mode = LintMode.REPORTING,
      useBaselineConvention = true,
      defaultBaselineFileName = LINT_BASELINE_JVM_FILE_NAME,
      expectedDefaultBaseline = true,
    )
  }

  @Test
  fun `test target baseline convention with target file missing, other target exists, legacy exists`() {
    checkBaselineConvention(
      setup = { projectDir, _ ->
        val legacyBaseline = File(projectDir, LINT_BASELINE_FILE_NAME)
        legacyBaseline.createNewFile()
        val otherTargetBaseline = File(projectDir, LINT_BASELINE_JVM_FILE_NAME)
        otherTargetBaseline.createNewFile()
        File(projectDir, LINT_BASELINE_ANDROID_FILE_NAME)
      },
      mode = LintMode.REPORTING,
      useBaselineConvention = true,
      defaultBaselineFileName = LINT_BASELINE_ANDROID_FILE_NAME,
      expectedDefaultBaseline = true,
    )
  }

  @Test
  fun `test explicit baseline in DSL overrides target baseline convention`() {
    checkBaselineConvention(
      setup = { projectDir, lintOptions ->
        val explicitBaseline = File(projectDir, "custom-baseline.xml")
        explicitBaseline.createNewFile()
        lintOptions.baseline = explicitBaseline
        explicitBaseline
      },
      useBaselineConvention = true,
      defaultBaselineFileName = LINT_BASELINE_ANDROID_FILE_NAME,
      expectedDefaultBaseline = false,
    )
  }

  @Test
  fun `test getResolvedBaseline does not throw when lintMode is uninitialized`() {
    val lintOptionsInput = project.objects.newInstance(LintOptionsInput::class.java)
    assertThat(lintOptionsInput.getResolvedBaseline()).isNull()
  }

  private fun checkBaselineConvention(
    setup: (File, LintImpl) -> File?,
    mode: LintMode = LintMode.REPORTING,
    useBaselineConvention: Boolean,
    expectedDefaultBaseline: Boolean,
    defaultBaselineFileName: String = LINT_BASELINE_FILE_NAME,
  ) {
    val projectDir = temporaryFolder.newFolder()
    val projectDirectory = project.layout.projectDirectory.dir(projectDir.absolutePath)
    val lintOptionsInput = project.objects.newInstance(LintOptionsInput::class.java)
    val dslServices = createDslServices()
    val lintOptions = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)

    val expectedBaselineFile = setup(projectDir, lintOptions)

    lintOptionsInput.initialize(
      lintOptions,
      mode,
      projectDirectory,
      useBaselineConvention,
      defaultBaselineFileName = defaultBaselineFileName,
    )

    assertThat(lintOptionsInput.toLintModel().baselineFile?.absolutePath).isEqualTo(expectedBaselineFile?.absolutePath)
    assertThat(lintOptionsInput.defaultBaseline.get()).isEqualTo(expectedDefaultBaseline)
    val expectedLegacyBaselineFile =
      if (
        mode != LintMode.UPDATE_BASELINE &&
          useBaselineConvention &&
          defaultBaselineFileName != LINT_BASELINE_FILE_NAME &&
          lintOptions.baseline == null
      ) {
        File(projectDir, LINT_BASELINE_FILE_NAME)
      } else {
        null
      }
    if (expectedLegacyBaselineFile != null) {
      assertThat(lintOptionsInput.legacyBaseline.orNull?.asFile).isEqualTo(expectedLegacyBaselineFile)
    } else {
      assertThat(lintOptionsInput.legacyBaseline.orNull).isNull()
    }
  }

  private fun createMavenArtifact(repoDir: File, group: String, artifact: String, version: String) {
    val dir = File(repoDir, "${group.replace('.', '/')}/$artifact/$version")
    dir.mkdirs()
    File(dir, "$artifact-$version.pom")
      .writeText(
        "<project><modelVersion>4.0.0</modelVersion><groupId>$group</groupId><artifactId>$artifact</artifactId><version>$version</version></project>"
      )
    File(dir, "$artifact-$version.jar").writeText("foo-bar")
  }

  @Test
  fun `check getLintJavaLauncherProvider with valid toolchain spec`() {
    project.pluginManager.apply("jvm-toolchains")
    val dslServices = createDslServices()
    val lintOptions = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    val currentJavaVersion = JavaVersion.current().majorVersion.toInt()
    lintOptions.toolchain { languageVersion.set(JavaLanguageVersion.of(currentJavaVersion)) }

    val launcherProvider = getLintJavaLauncherProvider(project, lintOptions, JavaVersion.VERSION_17)
    assertThat(launcherProvider.isPresent).isTrue()
  }

  @Test
  fun `check getLintJavaLauncherProvider below baseline throws GradleException`() {
    project.pluginManager.apply("jvm-toolchains")
    val dslServices = createDslServices()
    val lintOptions = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    lintOptions.toolchain { languageVersion.set(JavaLanguageVersion.of(11)) }

    val exception =
      assertThrows(GradleException::class.java) { getLintJavaLauncherProvider(project, lintOptions, JavaVersion.VERSION_11).get() }
    assertThat(exception.message).contains("below AGP's minimum required JDK (17)")
  }

  @Test
  fun `check getLintJavaLauncherProvider below bytecode compatibility throws GradleException`() {
    project.pluginManager.apply("jvm-toolchains")
    val dslServices = createDslServices()
    val lintOptions = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    lintOptions.toolchain { languageVersion.set(JavaLanguageVersion.of(17)) }

    val exception =
      assertThrows(GradleException::class.java) { getLintJavaLauncherProvider(project, lintOptions, JavaVersion.VERSION_21).get() }
    assertThat(exception.message).contains("cannot analyze project code compiled for Java 21")
  }

  @Test
  fun `check getLintRunInProcessProvider with toolchain spec forces out of process`() {
    val dslServices = createDslServices()
    val lintOptions = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    lintOptions.toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }

    val runInProcess = getLintRunInProcessProvider(ProjectOptions(project.providers), lintOptions).get()
    assertThat(runInProcess).isFalse()
  }

  @Test
  fun `check getLintJavaLauncherProvider without toolchain below bytecode compatibility throws GradleException`() {
    val dslServices = createDslServices()
    val lintOptions = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    // No toolchain specified

    val currentJava = JavaVersion.current()
    val availableVersions = JavaVersion.values()

    // Skip the test if we are already on the highest known Java version
    Assume.assumeTrue("Test requires a higher known Java version to be available", currentJava < availableVersions.last())

    val higherJavaVersion = availableVersions.first { it > currentJava }

    val exception = assertThrows(GradleException::class.java) { getLintJavaLauncherProvider(project, lintOptions, higherJavaVersion).get() }
    assertThat(exception.message).contains("The Gradle daemon is running on Java")
    assertThat(exception.message).contains("but the project is compiled for Java")
    assertThat(exception.message).contains("Please run Gradle on a newer JVM or configure a toolchain for Lint")
  }

  @Test
  fun `check getLintJavaLauncherProvider and getLintRunInProcessProvider evaluate toolchain spec lazily`() {
    project.pluginManager.apply("jvm-toolchains")
    val dslServices = createDslServices()
    val lintOptions = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)

    // Obtain providers BEFORE configuring toolchain
    val runInProcessProvider = getLintRunInProcessProvider(ProjectOptions(project.providers), lintOptions)
    val launcherProvider = getLintJavaLauncherProvider(project, lintOptions, JavaVersion.VERSION_17)

    // Initially toolchain is empty, so runInProcess is true and launcher is null
    assertThat(runInProcessProvider.get()).isTrue()
    assertThat(launcherProvider.orNull).isNull()

    // Configure toolchain AFTER provider creation
    val currentJavaVersion = JavaVersion.current().majorVersion.toInt()
    lintOptions.toolchain { languageVersion.set(JavaLanguageVersion.of(currentJavaVersion)) }

    // After configuring, providers lazily reflect the new toolchain configuration
    assertThat(runInProcessProvider.get()).isFalse()
    assertThat(launcherProvider.orNull).isNotNull()
  }

  @Test
  fun `check custom Lint implementation toolchainSpec support`() {
    project.pluginManager.apply("jvm-toolchains")
    val dslServices = createDslServices()
    val currentJavaVersion = JavaVersion.current().majorVersion.toInt()
    val toolchainSpec = dslServices.newInstance(JavaToolchainSpec::class.java)
    toolchainSpec.languageVersion.set(JavaLanguageVersion.of(currentJavaVersion))

    val customLint = mock<Lint>()
    whenever(customLint.toolchain).thenReturn(toolchainSpec)

    val runInProcess = getLintRunInProcessProvider(ProjectOptions(project.providers), customLint).get()
    assertThat(runInProcess).isFalse()

    val launcherProvider = getLintJavaLauncherProvider(project, customLint, JavaVersion.VERSION_17)
    assertThat(launcherProvider.isPresent).isTrue()
  }

  @Test
  fun `check getLintJavaLauncherProvider with vendor specified without languageVersion`() {
    project.pluginManager.apply("jvm-toolchains")
    val dslServices = createDslServices()
    val lintOptions = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    lintOptions.toolchain { vendor.set(JvmVendorSpec.ADOPTIUM) }

    val runInProcess = getLintRunInProcessProvider(ProjectOptions(project.providers), lintOptions).get()
    assertThat(runInProcess).isFalse()

    val launcherProvider = getLintJavaLauncherProvider(project, lintOptions, JavaVersion.VERSION_17)
    val exception = assertThrows(GradleException::class.java) { launcherProvider.get() }
    assertThat(exception.message).contains("must specify a 'languageVersion'")
  }

  @Test
  fun `resolveTargetSdkVersion for KMP respects lint targetSdk and targetSdkPreview with minSdk fallback`() {
    val dslServices = createDslServices()
    val lintOptions = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    val globalConfig = mock<GlobalTaskCreationConfig>()
    whenever(globalConfig.lintOptions).thenReturn(lintOptions)
    val kmpVariant = mock<KmpCreationConfig>()
    whenever(kmpVariant.global).thenReturn(globalConfig)
    whenever(kmpVariant.minSdk).thenReturn(AndroidVersionImpl(22))

    // Default: falls back to minSdk when neither lint.targetSdk nor lint.targetSdkPreview is set.
    val defaultTarget = resolveTargetSdkVersion(kmpVariant)
    assertThat(defaultTarget?.apiLevel).isEqualTo(22)
    assertThat(defaultTarget?.codename).isNull()

    // Explicit lint.targetSdk
    lintOptions.targetSdk = 34
    val explicitRelease = resolveTargetSdkVersion(kmpVariant)
    assertThat(explicitRelease?.apiLevel).isEqualTo(34)
    assertThat(explicitRelease?.codename).isNull()

    // Explicit lint.targetSdk { version = release(...) }
    lintOptions.targetSdk { version = release(35) }
    val specRelease = resolveTargetSdkVersion(kmpVariant)
    assertThat(specRelease?.apiLevel).isEqualTo(35)
    assertThat(specRelease?.codename).isNull()

    // Explicit lint.targetSdkPreview
    lintOptions.targetSdkPreview = "Tiramisu"
    val explicitPreview = resolveTargetSdkVersion(kmpVariant)
    assertThat(explicitPreview?.apiLevel).isEqualTo(32)
    assertThat(explicitPreview?.codename).isEqualTo("Tiramisu")

    // Explicit lint.targetSdk { version = preview(...) }
    lintOptions.targetSdk { version = preview("UPSIDE_DOWN_CAKE") }
    val specPreview = resolveTargetSdkVersion(kmpVariant)
    assertThat(specPreview?.apiLevel).isEqualTo(33)
    assertThat(specPreview?.codename).isEqualTo("UPSIDE_DOWN_CAKE")
  }

  @Test
  fun `findMainJvmDependencyConfigurations returns runtime and compile configs for multiple JVM targets`() {
    val desktopCompile = project.configurations.create("desktopCompileClasspath")
    val desktopRuntime = project.configurations.create("desktopRuntimeClasspath")
    val serverCompile = project.configurations.create("serverCompileClasspath")

    val desktopMain = mock<KotlinCompilation<Any>>()
    whenever(desktopMain.compileDependencyConfigurationName).thenReturn(desktopCompile.name)
    whenever(desktopMain.runtimeDependencyConfigurationName).thenReturn(desktopRuntime.name)
    val desktopCompilations = mock<NamedDomainObjectContainer<KotlinCompilation<Any>>>()
    whenever(desktopCompilations.findByName("main")).thenReturn(desktopMain)
    val desktopTarget = mock<KotlinTarget>()
    whenever(desktopTarget.compilations).thenReturn(desktopCompilations)

    val serverMain = mock<KotlinCompilation<Any>>()
    whenever(serverMain.compileDependencyConfigurationName).thenReturn(serverCompile.name)
    whenever(serverMain.runtimeDependencyConfigurationName).thenReturn(null)
    val serverCompilations = mock<NamedDomainObjectContainer<KotlinCompilation<Any>>>()
    whenever(serverCompilations.findByName("main")).thenReturn(serverMain)
    val serverTarget = mock<KotlinTarget>()
    whenever(serverTarget.compilations).thenReturn(serverCompilations)

    val noMainCompilations = mock<NamedDomainObjectContainer<KotlinCompilation<Any>>>()
    whenever(noMainCompilations.findByName("main")).thenReturn(null)
    val noMainTarget = mock<KotlinTarget>()
    whenever(noMainTarget.compilations).thenReturn(noMainCompilations)

    val targets = mock<NamedDomainObjectCollection<KotlinTarget>>()
    whenever(targets.findByName("desktop")).thenReturn(desktopTarget)
    whenever(targets.findByName("server")).thenReturn(serverTarget)
    whenever(targets.findByName("noMain")).thenReturn(noMainTarget)
    whenever(targets.findByName("missing")).thenReturn(null)

    val kotlinExtension = mock<KotlinMultiplatformExtension>()
    whenever(kotlinExtension.targets).thenReturn(targets)

    val configs =
      KotlinMultiplatformExtensionWrapper(kotlinExtension)
        .findMainJvmDependencyConfigurations(project, listOf("desktop", "server", "noMain", "missing"))
    assertThat(configs).containsExactly(desktopRuntime, desktopCompile, serverCompile).inOrder()
  }

  @Test
  fun `configureForStandalone wires dependency lint inputs without creating lintChecksClasspath`() {
    project.pluginManager.apply("java-library")
    NoOpAnalyticsService.RegistrationAction(project).execute()
    AndroidLocationsBuildService.RegistrationAction(project).execute()
    LintClassLoaderBuildService.RegistrationAction(project).execute()
    val javaExtension = project.extensions.getByType(JavaPluginExtension::class.java)
    val projectServices = createProjectServices(project = project)
    (projectServices.lintFromMaven.files as ConfigurableFileCollection).from(temporaryFolder.newFile("lint.jar"))
    val taskCreationServices = createTaskCreationServices(projectServices = projectServices)
    val dslServices = createDslServices(projectServices = projectServices)
    val lintOptions = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)

    val task = project.tasks.register("lintReportJvm", AndroidLintTask::class.java).get()
    task.configureForStandalone(
      taskCreationServices = taskCreationServices,
      javaPluginExtension = javaExtension,
      kotlinExtensionWrapper = null,
      jvmTargetNames = listOf("jvm"),
      isPerComponentLintAnalysis = true,
      customLintChecksConfig = project.files(),
      lintOptions = lintOptions,
      partialResults = project.provider { emptyList() },
      lintModels = project.provider { emptyList() },
      unitTestPartialResults = null,
      unitTestLintModel = null,
      lintMode = LintMode.REPORTING,
      uastReferenceKotlinCompileTaskName = "compileKotlin",
    )

    assertThat(task.android.get()).isFalse()
    assertThat(task.topLevelLintDsl.get()).isTrue()
    assertThat(project.configurations.names.filter { it.endsWith("LintChecksClasspath") }).isEmpty()
    assertThrows(IllegalStateException::class.java) { task.mainDependencyLintModels.from(project.files()) }
    assertThrows(IllegalStateException::class.java) { task.dependencyPartialResults.from(project.files()) }
    assertThrows(IllegalStateException::class.java) { task.dynamicFeatureLintModels.from(project.files()) }
  }

  @Test
  fun `configureForStandalone applies checkDependenciesOverride, useHtmlV2, and treatMissingBaselineAsEmpty`() {
    project.pluginManager.apply("java-library")
    NoOpAnalyticsService.RegistrationAction(project).execute()
    AndroidLocationsBuildService.RegistrationAction(project).execute()
    LintClassLoaderBuildService.RegistrationAction(project).execute()
    val javaExtension = project.extensions.getByType(JavaPluginExtension::class.java)
    val projectServices = createProjectServices(project = project)
    (projectServices.lintFromMaven.files as ConfigurableFileCollection).from(temporaryFolder.newFile("lint.jar"))
    val taskCreationServices = createTaskCreationServices(projectServices = projectServices)
    val dslServices = createDslServices(projectServices = projectServices)
    val missingBaseline = File(project.projectDir, "explicit-baseline.xml")

    fun configureArgs(
      name: String,
      dslCheckDeps: Boolean = false,
      checkDepsOverride: Boolean? = null,
      useHtmlV2: Boolean = false,
      baselineFile: File? = null,
      treatMissingAsEmpty: Boolean = false,
    ): List<String> {
      val lintOptions =
        dslServices.newDecoratedInstance(LintImpl::class.java, dslServices).apply {
          checkDependencies = dslCheckDeps
          baseline = baselineFile
          htmlReport = true
          xmlReport = false
          sarifReport = false
        }
      val taskProvider =
        project.tasks.register(name, AndroidLintTask::class.java) { task ->
          task.configureForStandalone(
            taskCreationServices,
            javaExtension,
            null,
            listOf("jvm"),
            true,
            project.files(),
            lintOptions,
            project.provider { emptyList() },
            project.provider { emptyList() },
            null,
            null,
            LintMode.REPORTING,
            "compileKotlin",
            checkDependenciesOverride = checkDepsOverride,
            useHtmlV2 = useHtmlV2,
            treatMissingBaselineAsEmpty = treatMissingAsEmpty,
          )
        }
      AndroidLintTask.VariantCreationAction.registerLintReportArtifacts(
        taskProvider,
        ArtifactsImpl(project, name),
        null,
        project.layout.buildDirectory.dir("reports"),
        name,
        SingleArtifact.LINT_TEXT_REPORT,
        SingleArtifact.LINT_HTML_REPORT,
        SingleArtifact.LINT_XML_REPORT,
        SingleArtifact.LINT_SARIF_REPORT,
      )
      return taskProvider.get().generateCommandLineArguments()
    }

    assertThat(configureArgs("local", dslCheckDeps = true, checkDepsOverride = false, useHtmlV2 = true, baselineFile = missingBaseline))
      .apply {
        containsAtLeast("--no-check-dependencies", "--html-v2")
        containsNoneOf("--check-dependencies", "--html", "--baseline", "--missing-baseline-is-empty-baseline")
      }
    assertThat(configureArgs("agg", checkDepsOverride = true, useHtmlV2 = true, baselineFile = missingBaseline, treatMissingAsEmpty = true))
      .apply {
        containsAtLeast(
          "--check-dependencies",
          "--html-v2",
          "--baseline",
          missingBaseline.absolutePath,
          "--missing-baseline-is-empty-baseline",
        )
        containsNoneOf("--no-check-dependencies", "--html")
      }
    assertThat(configureArgs("legacy", dslCheckDeps = true)).apply {
      containsAtLeast("--check-dependencies", "--html")
      doesNotContain("--html-v2")
    }
  }
}
