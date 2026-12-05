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

package com.android.repository.impl.meta;

import static com.google.common.truth.Truth.assertThat;

import com.android.annotations.NonNull;
import com.android.annotations.Nullable;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class ArchiveHostConfigTest {

    private Archive.HostConfig originalHostConfig;

    @Before
    public void setUp() {
        originalHostConfig = Archive.sHostConfig;
    }

    @After
    public void tearDown() {
        Archive.sHostConfig = originalHostConfig;
    }

    @Test
    public void testLinuxArm64MatchesAarch64AndUnspecified() {
        Archive.sHostConfig = new Archive.HostConfig("linux", "aarch64");

        assertThat(new FakeArchive("linux", "aarch64").isCompatible()).isTrue();
        assertThat(new FakeArchive("linux", null).isCompatible()).isTrue();
        assertThat(new FakeArchive("linux", "x64").isCompatible()).isFalse();
        assertThat(new FakeArchive("macosx", "aarch64").isCompatible()).isFalse();
    }

    @Test
    public void testLinuxX64MatchesX64AndRejectsAarch64() {
        Archive.sHostConfig = new Archive.HostConfig("linux", "x64");

        assertThat(new FakeArchive("linux", "x64").isCompatible()).isTrue();
        assertThat(new FakeArchive("linux", null).isCompatible()).isTrue();
        assertThat(new FakeArchive("linux", "aarch64").isCompatible()).isFalse();
    }

    @Test
    public void testHostArchAliasesAreNormalized() {
        Archive.sHostConfig = new Archive.HostConfig("linux", "arm64");
        assertThat(new FakeArchive("linux", "aarch64").isCompatible()).isTrue();
        assertThat(new FakeArchive("linux", "x64").isCompatible()).isFalse();

        Archive.sHostConfig = new Archive.HostConfig("linux", "x86_64");
        assertThat(new FakeArchive("linux", "x64").isCompatible()).isTrue();
        assertThat(new FakeArchive("linux", "aarch64").isCompatible()).isFalse();

        assertThat(Archive.HostConfig.normalizeHostArch("amd64")).isEqualTo("x64");
        assertThat(Archive.HostConfig.normalizeHostArch("x86")).isEqualTo("x86");
        assertThat(Archive.HostConfig.normalizeHostArch("i386")).isEqualTo("x86");
        assertThat(Archive.HostConfig.normalizeHostArch("i686")).isEqualTo("x86");
        assertThat(Archive.HostConfig.normalizeHostArch("AARCH64")).isEqualTo("aarch64");
    }

    @Test
    public void testNullOrBlankHostArchRejectsArchSpecificArchives() {
        for (String arch : new String[] {null, "", "   "}) {
            Archive.sHostConfig = new Archive.HostConfig("linux", arch);

            assertThat(new FakeArchive("linux", null).isCompatible()).isTrue();
            assertThat(new FakeArchive("linux", "aarch64").isCompatible()).isFalse();
            assertThat(new FakeArchive("linux", "x64").isCompatible()).isFalse();
        }

        Archive.sHostConfig = new Archive.HostConfig("linux", " arm64 ");
        assertThat(new FakeArchive("linux", "aarch64").isCompatible()).isTrue();
        assertThat(new FakeArchive("linux", "x64").isCompatible()).isFalse();
    }

    @Test
    public void testResolveHostArchUsesOverrideOrFallsBackToDetectedArch() {
        assertThat(Archive.HostConfig.resolveHostArch("arm64", "x64")).isEqualTo("aarch64");
        assertThat(Archive.HostConfig.resolveHostArch(" amd64 ", "aarch64")).isEqualTo("x64");
        assertThat(Archive.HostConfig.resolveHostArch("", "x64")).isEqualTo("x64");
        assertThat(Archive.HostConfig.resolveHostArch("   ", "aarch64")).isEqualTo("aarch64");
        assertThat(Archive.HostConfig.resolveHostArch(null, "x86")).isEqualTo("x86");
        assertThat(Archive.HostConfig.resolveHostArch(null, null)).isNull();
    }

    private static final class FakeArchive extends Archive {
        @Nullable private final String mHostOs;
        @Nullable private final String mHostArch;

        FakeArchive(@Nullable String hostOs, @Nullable String hostArch) {
            mHostOs = hostOs;
            mHostArch = hostArch;
        }

        @Nullable
        @Override
        public String getHostOs() {
            return mHostOs;
        }

        @Nullable
        @Override
        public String getHostArch() {
            return mHostArch;
        }

        @NonNull
        @Override
        public CompleteType getComplete() {
            throw new UnsupportedOperationException();
        }

        @NonNull
        @Override
        public CommonFactory createFactory() {
            throw new UnsupportedOperationException();
        }
    }
}
