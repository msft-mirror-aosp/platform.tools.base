/*
 * Copyright (C) 2019 The Android Open Source Project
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
package com.android;

import static junit.framework.TestCase.assertTrue;

import static org.junit.Assert.assertFalse;

import com.android.testutils.TestUtils;

import com.google.common.truth.Truth;

import org.junit.Test;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.regex.Pattern;

public class SdkConstantsTest {

    @Test
    public void testRegexClassesDex() {
        Pattern pattern = Pattern.compile(SdkConstants.REGEX_APK_CLASSES_DEX);

        assertTrue(pattern.matcher("classes.dex").matches());
        assertTrue(pattern.matcher("classes0.dex").matches());
        assertTrue(pattern.matcher("classes101.dex").matches());
        assertFalse(pattern.matcher("classesA.dex").matches());
    }

    // Ensure the AGP versions are the same version set in the supported-version.properties
    // file for consistency.
    @Test
    public void testAGPVersionAlignmentWithSupportVersionProperties() throws Exception {
        Path dir = TestUtils.resolveWorkspacePath("tools/base/build-system");
        // Loading the property file to compare with AGP versions
        Properties property = new Properties();
        try (FileInputStream inputStream =
                new FileInputStream(dir.resolve("supported-versions.properties").toFile())) {
            property.load(inputStream);
        } catch (IOException e) {
            throw new Exception("Error loading properties file: " + e.getMessage());
        }
        String gradleMinimum = property.getProperty("gradle_minimum");
        String buildToolsMinimum = property.getProperty("build_tools_minimum");
        String ndkDefault = property.getProperty("ndk_default");
        String maxSupportedAndroidVersion = property.getProperty("max_supported_android_version");
        String kgpMinimum = property.getProperty("kgp_minimum");
        String kgpDefault = property.getProperty("kgp_default");
        String r8Default = property.getProperty("r8_default");

        Path propertyFilePath = dir.resolve("supported-versions.properties");

        assertVersionConsistency(
                gradleMinimum,
                SdkConstants.GRADLE_LATEST_VERSION,
                property.get("gradle_name"),
                propertyFilePath);
        assertVersionConsistency(
                buildToolsMinimum,
                SdkConstants.CURRENT_BUILD_TOOLS_VERSION,
                property.get("build_tools_name"),
                propertyFilePath);
        assertVersionConsistency(
                ndkDefault,
                SdkConstants.NDK_DEFAULT_VERSION,
                property.get("ndk_name"),
                propertyFilePath);
        if (SdkConstants.MAX_SUPPORTED_ANDROID_PLATFORM_VERSION.getCodename() != null) {
            assertVersionConsistency(
                    maxSupportedAndroidVersion,
                    String.valueOf(SdkConstants.MAX_SUPPORTED_ANDROID_PLATFORM_VERSION),
                    property.get("max_supported_android_version"),
                    propertyFilePath);
        } else {
            assertVersionConsistency(
                    maxSupportedAndroidVersion,
                    String.valueOf(
                            SdkConstants.MAX_SUPPORTED_ANDROID_PLATFORM_VERSION.getApiLevel()),
                    property.get("max_supported_android_version"),
                    propertyFilePath);
        }
        assertVersionConsistency(
                kgpMinimum,
                TestUtils.MINIMUM_BUILT_IN_KOTLIN_VERSION,
                "kgp_minimum",
                propertyFilePath);
        assertVersionConsistency(
                kgpDefault, TestUtils.BUILT_IN_KOTLIN_VERSION, "kgp_default", propertyFilePath);
        Truth.assertThat(property.getProperty("kgp_name")).isEqualTo("Kotlin Gradle plugin (KGP)");
        Truth.assertThat(property.getProperty("kgp_notes")).isNotEmpty();
        Truth.assertThat(r8Default).matches("[0-9]+\\..*");
        Truth.assertThat(property.getProperty("r8_name")).isEqualTo("R8");
        Truth.assertThat(property.getProperty("r8_notes")).isNotEmpty();
        Truth.assertThat(Files.readString(propertyFilePath, StandardCharsets.ISO_8859_1))
                .doesNotContain("\\");
    }

    // Ensure tools/base/common/release_version.bzl remains parseable by java.util.Properties
    // as required by tools/buildSrc/base/version.gradle and settings-real.gradle.
    @Test
    public void testReleaseVersionBzlPropertiesCompatibility() throws Exception {
        Path releaseVersionBzl =
                TestUtils.resolveWorkspacePath("tools/base/common/release_version.bzl");
        Properties properties = new Properties();
        try (FileInputStream inputStream = new FileInputStream(releaseVersionBzl.toFile())) {
            properties.load(inputStream);
        }
        String rawBuildVersion = properties.getProperty("BUILD_VERSION");
        Truth.assertThat(rawBuildVersion).isNotNull();
        String buildVersion = rawBuildVersion.replace("\"", "");
        String expectedDevMajorMinor =
                buildVersion.split("-")[0].split("\\.")[0]
                        + "."
                        + buildVersion.split("-")[0].split("\\.")[1];
        Truth.assertThat(SdkConstants.AGP_DEV_MAJOR_MINOR_VERSION).isEqualTo(expectedDevMajorMinor);
        String rawGradleLatestVersion = properties.getProperty("GRADLE_LATEST_VERSION");
        Truth.assertThat(rawGradleLatestVersion).isNotNull();
        Truth.assertWithMessage(
                        "SdkConstants.GRADLE_LATEST_VERSION must match GRADLE_LATEST_VERSION in"
                                + " tools/base/common/release_version.bzl")
                .that(SdkConstants.GRADLE_LATEST_VERSION)
                .isEqualTo(rawGradleLatestVersion.replace("\"", ""));
        Truth.assertThat(
                        SdkConstants.AGP_COMPATIBLE_GRADLE_VERSIONS.get(
                                SdkConstants.AGP_DEV_MAJOR_MINOR_VERSION))
                .isEqualTo(SdkConstants.GRADLE_LATEST_VERSION);
    }

    private void assertVersionConsistency(
            String actual, String expected, Object propertyName, Path propertiesFile) {
        String updatePropertiesMsg =
                String.format(
                        " The version of the %s property in '%s' (a version source for"
                                + " developers.android.com) is not consistent. The version in the"
                                + " property file is %s, has been changed to %s elsewhere. Consider"
                                + " updating the %s to %s, if this change is intended.",
                        propertyName, propertiesFile, expected, actual, propertyName, actual);
        Truth.assertWithMessage(updatePropertiesMsg).that(actual).isEqualTo(expected);
    }
}
