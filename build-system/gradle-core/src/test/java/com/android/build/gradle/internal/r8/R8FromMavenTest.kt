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

package com.android.build.gradle.internal.r8

import com.android.build.gradle.internal.dependency.ShrinkerVersion
import com.android.build.gradle.internal.dependency.configDirMatchesVersion
import com.android.build.gradle.internal.fixtures.FakeProviderFactory
import com.android.build.gradle.internal.fixtures.ProjectFactory
import com.android.build.gradle.internal.services.RunOnceBuildServiceImpl
import com.android.build.gradle.options.BooleanOption
import com.android.build.gradle.options.ProjectOptions
import com.android.build.gradle.options.StringOption
import com.android.builder.dexing.R8Version
import com.android.ide.common.gradle.Version
import com.google.common.truth.Truth.assertThat
import org.gradle.api.InvalidUserDataException
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

/** Unit tests for [R8FromMaven]. */
class R8FromMavenTest {

  private val shippedMajor = Version.parse(ShrinkerVersion.R8.asString()).major
  private lateinit var project: Project

  @Before
  fun setUp() {
    project = ProjectFactory.project
  }

  @Test
  fun testDefaultR8VersionResolution() {
    val r8FromMaven = R8FromMaven.create(project) { null }

    assertThat(r8FromMaven.version).isEqualTo(R8Version.VERSION_AGP_WAS_SHIPPED_WITH)
    assertThat(r8FromMaven.r8Classpath).isNotNull()

    val configuration = r8FromMaven.r8Classpath as Configuration
    assertThat(configuration.isCanBeResolved).isTrue()
    assertThat(configuration.isCanBeConsumed).isFalse()
    assertThat(configuration.isTransitive).isTrue()

    val dependencies = configuration.dependencies
    assertThat(dependencies).hasSize(1)
    val dependency = dependencies.first()
    assertThat(dependency.group).isEqualTo("com.android.tools")
    assertThat(dependency.name).isEqualTo("r8")
    assertThat(dependency.version).isEqualTo(R8Version.VERSION_AGP_WAS_SHIPPED_WITH)
  }

  @Test
  fun testR8VersionOverrideViaStringOption() {
    val customVersion = "$shippedMajor.99.0"
    val r8FromMaven = R8FromMaven.create(project) { option -> if (option == StringOption.R8_VERSION_OVERRIDE) customVersion else null }

    assertThat(r8FromMaven.version).isEqualTo(customVersion)
    val configuration = r8FromMaven.r8Classpath as Configuration
    val dependency = configuration.dependencies.first()
    assertThat(dependency.group).isEqualTo("com.android.tools")
    assertThat(dependency.name).isEqualTo("r8")
    assertThat(dependency.version).isEqualTo(customVersion)
  }

  @Test
  fun testR8VersionOverrideViaProjectOptions() {
    val customVersion = "$shippedMajor.99.0-override"
    val providerFactory =
      FakeProviderFactory(FakeProviderFactory.factory, mapOf(StringOption.R8_VERSION_OVERRIDE.propertyName to customVersion))
    val projectOptions = ProjectOptions(providerFactory)

    val r8FromMaven = R8FromMaven.create(project, projectOptions)
    assertThat(r8FromMaven.version).isEqualTo(customVersion)
    val configuration = r8FromMaven.r8Classpath as Configuration
    val dependency = configuration.dependencies.first()
    assertThat(dependency.group).isEqualTo("com.android.tools")
    assertThat(dependency.name).isEqualTo("r8")
    assertThat(dependency.version).isEqualTo(customVersion)
  }

  @Test
  fun testR8VersionOverrideViaSettings() {
    val settingsVersion = "$shippedMajor.99.0-settings"
    val r8FromMaven = R8FromMaven.create(project, { null }, settingsVersion, false)

    assertThat(r8FromMaven.version).isEqualTo(settingsVersion)
    val configuration = r8FromMaven.r8Classpath as Configuration
    val dependency = configuration.dependencies.first()
    assertThat(dependency.group).isEqualTo("com.android.tools")
    assertThat(dependency.name).isEqualTo("r8")
    assertThat(dependency.version).isEqualTo(settingsVersion)
  }

  @Test
  fun testConfigurationIsDetached() {
    val r8FromMaven = R8FromMaven.create(project) { null }
    val configuration = r8FromMaven.r8Classpath as Configuration
    assertThat(project.configurations.contains(configuration)).isFalse()
  }

  @Test
  fun testDifferentMajorVersionOverrideViaGradlePropertyFails() {
    val olderException =
      assertThrows(InvalidUserDataException::class.java) {
        R8FromMaven.create(project) { option -> if (option == StringOption.R8_VERSION_OVERRIDE) "1.0.0" else null }
      }
    assertThat(olderException)
      .hasMessageThat()
      .isEqualTo(
        "Gradle property android.r8.versionOverride=1.0.0 uses R8 major version 1, which is older than R8 " +
          "${R8Version.VERSION_AGP_WAS_SHIPPED_WITH} (major version $shippedMajor) that this version of the Android Gradle Plugin was " +
          "compiled against. Only $shippedMajor.x versions are binary compatible; remove the override, use an R8 $shippedMajor.x " +
          "version (${R8Version.VERSION_AGP_WAS_SHIPPED_WITH} or newer for tested compatibility), or set Gradle property " +
          "android.r8.ignoreVersionCompatibilityCheck=true (which may fail at execution time)."
      )

    val newerException =
      assertThrows(InvalidUserDataException::class.java) {
        R8FromMaven.create(project) { option -> if (option == StringOption.R8_VERSION_OVERRIDE) "99.0.0" else null }
      }
    assertThat(newerException)
      .hasMessageThat()
      .isEqualTo(
        "Gradle property android.r8.versionOverride=99.0.0 uses R8 major version 99, which is newer than R8 " +
          "${R8Version.VERSION_AGP_WAS_SHIPPED_WITH} (major version $shippedMajor) that this version of the Android Gradle Plugin was " +
          "compiled against. Only $shippedMajor.x versions are binary compatible; remove the override, use an R8 $shippedMajor.x " +
          "version (${R8Version.VERSION_AGP_WAS_SHIPPED_WITH} or newer for tested compatibility), or set Gradle property " +
          "android.r8.ignoreVersionCompatibilityCheck=true (which may fail at execution time)."
      )

    val mainException =
      assertThrows(InvalidUserDataException::class.java) {
        R8FromMaven.create(project) { option -> if (option == StringOption.R8_VERSION_OVERRIDE) "main (build 1234567)" else null }
      }
    assertThat(mainException)
      .hasMessageThat()
      .contains("uses R8 major version 9999, which is newer than R8 ${R8Version.VERSION_AGP_WAS_SHIPPED_WITH}")
  }

  @Test
  fun testDifferentMajorVersionOverrideViaSettingsFails() {
    val olderException = assertThrows(InvalidUserDataException::class.java) { R8FromMaven.create(project, { null }, "1.0.0", false) }
    assertThat(olderException)
      .hasMessageThat()
      .isEqualTo(
        "android { r8 { version = \"1.0.0\" } } in settings.gradle uses R8 major version 1, which is older than " +
          "R8 ${R8Version.VERSION_AGP_WAS_SHIPPED_WITH} (major version $shippedMajor) that this version of the Android Gradle Plugin was " +
          "compiled against. Only $shippedMajor.x versions are binary compatible; remove the override, use an R8 $shippedMajor.x " +
          "version (${R8Version.VERSION_AGP_WAS_SHIPPED_WITH} or newer for tested compatibility), or set Gradle property " +
          "android.r8.ignoreVersionCompatibilityCheck=true (which may fail at execution time)."
      )

    val newerException = assertThrows(InvalidUserDataException::class.java) { R8FromMaven.create(project, { null }, "99.0.0", false) }
    assertThat(newerException)
      .hasMessageThat()
      .isEqualTo(
        "android { r8 { version = \"99.0.0\" } } in settings.gradle uses R8 major version 99, which is newer than " +
          "R8 ${R8Version.VERSION_AGP_WAS_SHIPPED_WITH} (major version $shippedMajor) that this version of the Android Gradle Plugin was " +
          "compiled against. Only $shippedMajor.x versions are binary compatible; remove the override, use an R8 $shippedMajor.x " +
          "version (${R8Version.VERSION_AGP_WAS_SHIPPED_WITH} or newer for tested compatibility), or set Gradle property " +
          "android.r8.ignoreVersionCompatibilityCheck=true (which may fail at execution time)."
      )
  }

  @Test
  fun testSameMajorVersionOverridesAreAllowed() {
    for (version in listOf("$shippedMajor.0.0", R8Version.VERSION_AGP_WAS_SHIPPED_WITH, "$shippedMajor.99.0")) {
      val result = R8FromMaven.create(project) { option -> if (option == StringOption.R8_VERSION_OVERRIDE) version else null }
      assertThat(result.version).isEqualTo(version)
    }
  }

  @Test
  fun testDifferentMajorVersionOverrideAllowedWhenCompatibilityCheckIgnored() {
    val bypassedPropertyOptions =
      ProjectOptions(
        FakeProviderFactory(
          FakeProviderFactory.factory,
          mapOf(
            StringOption.R8_VERSION_OVERRIDE.propertyName to "1.0.0",
            BooleanOption.R8_IGNORE_VERSION_COMPATIBILITY_CHECK.propertyName to true,
          ),
        )
      )
    assertThat(R8FromMaven.create(project, bypassedPropertyOptions).version).isEqualTo("1.0.0")

    val bypassedSettingsOptions =
      ProjectOptions(
        FakeProviderFactory(
          FakeProviderFactory.factory,
          mapOf(BooleanOption.R8_IGNORE_VERSION_COMPATIBILITY_CHECK.propertyName to true),
        )
      )
    assertThat(R8FromMaven.create(project, bypassedSettingsOptions, "99.0.0").version).isEqualTo("99.0.0")
  }

  @Test
  fun testSettingsVersionTakesPrecedenceOverGradleProperty() {
    val settingsVersion = "$shippedMajor.99.0-settings"
    val propertyVersion = "$shippedMajor.99.0-override"

    val r8FromMaven =
      R8FromMaven.create(
        project,
        { option -> if (option == StringOption.R8_VERSION_OVERRIDE) propertyVersion else null },
        settingsVersion,
        false,
      )

    assertThat(r8FromMaven.version).isEqualTo(settingsVersion)
    val configuration = r8FromMaven.r8Classpath as Configuration
    assertThat(configuration.dependencies.single().version).isEqualTo(settingsVersion)
  }

  @Test
  fun testWithDefaultVersion() {
    val r8FromMaven = R8FromMaven.withDefaultVersion(project)

    assertThat(r8FromMaven.version).isEqualTo(R8Version.VERSION_AGP_WAS_SHIPPED_WITH)
    val configuration = r8FromMaven.r8Classpath as Configuration
    assertThat(configuration.dependencies.single().version).isEqualTo(R8Version.VERSION_AGP_WAS_SHIPPED_WITH)
  }

  @Test
  fun testBlankSettingsVersionIsNotSet() {
    val propertyVersion = "$shippedMajor.99.0-override"
    val settingsVersion = "$shippedMajor.99.0-settings"

    assertThat(R8FromMaven.create(project, { null }, " ", false).version).isEqualTo(R8Version.VERSION_AGP_WAS_SHIPPED_WITH)
    assertThat(
        R8FromMaven.create(project, { option -> if (option == StringOption.R8_VERSION_OVERRIDE) propertyVersion else null }, "", false)
          .version
      )
      .isEqualTo(propertyVersion)
    // Surrounding whitespace isn't part of the version.
    assertThat(R8FromMaven.create(project, { null }, " $settingsVersion ", false).version).isEqualTo(settingsVersion)
  }

  @Test
  fun testOnlyTheVersionInUseIsCheckedWhenBothAreSet() {
    val olderVersion = "1.0.0"
    val sameMajorVersion = R8Version.VERSION_AGP_WAS_SHIPPED_WITH

    // An old Gradle property doesn't matter when settings.gradle sets a same-major version.
    R8FromMaven.create(
      project,
      { option -> if (option == StringOption.R8_VERSION_OVERRIDE) olderVersion else null },
      sameMajorVersion,
      false,
    )

    // When settings.gradle sets an older major version, the error names settings.gradle rather than the Gradle property.
    val exception =
      assertThrows(InvalidUserDataException::class.java) {
        R8FromMaven.create(
          project,
          { option -> if (option == StringOption.R8_VERSION_OVERRIDE) sameMajorVersion else null },
          olderVersion,
          false,
        )
      }
    assertThat(exception).hasMessageThat().startsWith("android { r8 { version = \"1.0.0\" } } in settings.gradle uses R8 major version 1")
  }

  @Test
  fun testOnlyCustomVersionIsLoggedOncePerBuild() {
    // A new project, so that no other test has logged a version in its build.
    val project = ProjectBuilder.builder().build()
    val customVersion = "$shippedMajor.99.0"

    R8FromMaven.create(project) { null }
    R8FromMaven.create(project) { option -> if (option == StringOption.R8_VERSION_OVERRIDE) customVersion else null }

    // Logging marks the version as done in the build-wide RunOnceBuildService, so other projects in the build don't log it again.
    val runOnce = RunOnceBuildServiceImpl.RegistrationAction(project).execute().get()
    assertThat(runOnce.getOrSetActionPerformed(customVersion, R8FromMaven::class.java.name)).isTrue()
    assertThat(runOnce.getOrSetActionPerformed(R8Version.VERSION_AGP_WAS_SHIPPED_WITH, R8FromMaven::class.java.name)).isFalse()
  }

  @Test
  fun testVersionOverrideEqualToMinimumIsAccepted() {
    val r8FromMaven =
      R8FromMaven.create(project) { option ->
        if (option == StringOption.R8_VERSION_OVERRIDE) R8Version.VERSION_AGP_WAS_SHIPPED_WITH else null
      }

    assertThat(r8FromMaven.version).isEqualTo(R8Version.VERSION_AGP_WAS_SHIPPED_WITH)
  }

  @Test
  fun testBlankVersionOverrideFallsBackToDefault() {
    val r8FromMaven = R8FromMaven.create(project) { option -> if (option == StringOption.R8_VERSION_OVERRIDE) " " else null }

    assertThat(r8FromMaven.version).isEqualTo(R8Version.VERSION_AGP_WAS_SHIPPED_WITH)
  }

  @Test
  fun testEffectiveShrinkerVersionForRuleFiltering() {
    fun resolveShrinkerVersion(override: String?): ShrinkerVersion {
      val options = if (override != null) mapOf(StringOption.R8_VERSION_OVERRIDE.propertyName to override) else emptyMap()
      val projectOptions = ProjectOptions(FakeProviderFactory(FakeProviderFactory.factory, options))
      val r8FromMaven = R8FromMaven.create(project, projectOptions)
      return effectiveShrinkerVersion(r8FromMaven)
    }

    val newerSameMajor = "$shippedMajor.99.0"

    val defaultShrinkerVersion = resolveShrinkerVersion(null)
    assertThat(defaultShrinkerVersion).isEqualTo(ShrinkerVersion.R8)
    assertThat(configDirMatchesVersion("r8-upto-$newerSameMajor", defaultShrinkerVersion)).isTrue() // NOTYPO
    assertThat(configDirMatchesVersion("r8-from-$newerSameMajor", defaultShrinkerVersion)).isFalse()

    val overriddenShrinkerVersion = resolveShrinkerVersion(newerSameMajor)
    assertThat(overriddenShrinkerVersion).isEqualTo(ShrinkerVersion.parse(newerSameMajor))
    assertThat(configDirMatchesVersion("r8-upto-$newerSameMajor", overriddenShrinkerVersion)).isFalse() // NOTYPO
    assertThat(configDirMatchesVersion("r8-from-$newerSameMajor", overriddenShrinkerVersion)).isTrue()

    // Unparseable version overrides fall back to ShrinkerVersion.R8.
    assertThat(resolveShrinkerVersion("latest")).isEqualTo(ShrinkerVersion.R8)
  }
}
