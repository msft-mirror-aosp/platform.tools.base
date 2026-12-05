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

package com.android.builder.internal.compiler;

import static com.android.SdkConstants.FD_SHADER_TOOLS;
import static com.android.SdkConstants.FN_GLSLC;
import static com.android.SdkConstants.PLATFORM_DARWIN;
import static com.android.SdkConstants.PLATFORM_LINUX;
import static com.android.SdkConstants.PLATFORM_WINDOWS;

import static com.google.common.truth.Truth.assertThat;

import static org.junit.Assert.assertThrows;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

public class ShaderProcessorTest {

    @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private File ndkRoot;

    @Before
    public void setUp() throws IOException {
        ndkRoot = temporaryFolder.newFolder("ndk");
    }

    @Test
    public void testLinuxArm64UsesNativeGlslc() throws IOException {
        File expected = createGlslc("linux-arm64");

        File actual = ShaderProcessor.getGlslcLocation(ndkRoot, null, PLATFORM_LINUX, "aarch64");
        assertThat(actual).isEqualTo(expected);

        File actualAlias = ShaderProcessor.getGlslcLocation(ndkRoot, null, PLATFORM_LINUX, "arm64");
        assertThat(actualAlias).isEqualTo(expected);
    }

    @Test
    public void testLinuxArm64PrefersArm64WhenBothExist() throws IOException {
        File arm64 = createGlslc("linux-arm64");
        createGlslc("linux-x86_64");

        File actual = ShaderProcessor.getGlslcLocation(ndkRoot, null, PLATFORM_LINUX, "aarch64");
        assertThat(actual).isEqualTo(arm64);
    }

    @Test
    public void testLinuxArm64FallsBackToX8664ForOlderNdk() throws IOException {
        File x8664 = createGlslc("linux-x86_64");

        File actual = ShaderProcessor.getGlslcLocation(ndkRoot, null, PLATFORM_LINUX, "aarch64");
        assertThat(actual).isEqualTo(x8664);
    }

    @Test
    public void testLinuxArm64MissingSubfolderReportsLinuxArm64() {
        IllegalStateException exception =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                ShaderProcessor.getGlslcLocation(
                                        ndkRoot, null, PLATFORM_LINUX, "aarch64"));
        assertThat(exception).hasMessageThat().contains("linux-arm64");
    }

    @Test
    public void testLinuxX8664UsesX8664() throws IOException {
        createGlslc("linux-arm64");
        File x8664 = createGlslc("linux-x86_64");

        File actual = ShaderProcessor.getGlslcLocation(ndkRoot, null, PLATFORM_LINUX, "amd64");
        assertThat(actual).isEqualTo(x8664);
    }

    @Test
    public void testDarwinUsesDarwinX8664() throws IOException {
        File darwin = createGlslc("darwin-x86_64");

        File actual = ShaderProcessor.getGlslcLocation(ndkRoot, null, PLATFORM_DARWIN, "aarch64");
        assertThat(actual).isEqualTo(darwin);
    }

    @Test
    public void testWindowsUsesWindowsX8664() throws IOException {
        File windows = createGlslc("windows-x86_64");

        File actual = ShaderProcessor.getGlslcLocation(ndkRoot, null, PLATFORM_WINDOWS, "amd64");
        assertThat(actual).isEqualTo(windows);
    }

    @Test
    public void testCustomGlslcDirTakesPriorityOverNdk() throws IOException {
        createGlslc("linux-arm64");
        File customDir = temporaryFolder.newFolder("custom-glslc");
        File customGlslc = new File(customDir, FN_GLSLC);
        assertThat(customGlslc.createNewFile()).isTrue();

        File actual =
                ShaderProcessor.getGlslcLocation(ndkRoot, customDir, PLATFORM_LINUX, "aarch64");
        assertThat(actual).isEqualTo(customGlslc);

        File emptyCustomDir = temporaryFolder.newFolder("empty-custom-glslc");
        IllegalStateException exception =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                ShaderProcessor.getGlslcLocation(
                                        ndkRoot, emptyCustomDir, PLATFORM_LINUX, "aarch64"));
        assertThat(exception).hasMessageThat().contains("Custom `glslc.dir`");
    }

    private File createGlslc(String hostTag) throws IOException {
        File folder = new File(new File(ndkRoot, FD_SHADER_TOOLS), hostTag);
        assertThat(folder.mkdirs()).isTrue();
        File glslc = new File(folder, FN_GLSLC);
        assertThat(glslc.createNewFile()).isTrue();
        return glslc;
    }
}
