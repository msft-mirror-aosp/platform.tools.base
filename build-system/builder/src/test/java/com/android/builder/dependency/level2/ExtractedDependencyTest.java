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

package com.android.builder.dependency.level2;

import static com.google.common.truth.Truth.assertThat;

import com.android.annotations.NonNull;
import com.android.annotations.Nullable;
import com.android.builder.dependency.MavenCoordinatesImpl;
import com.android.builder.model.MavenCoordinates;

import com.google.common.collect.ImmutableList;

import nl.jqno.equalsverifier.EqualsVerifier;
import nl.jqno.equalsverifier.Warning;

import org.junit.Test;

import java.io.File;
import java.util.List;

public class ExtractedDependencyTest {

    private static final MavenCoordinates COORDINATES =
            MavenCoordinatesImpl.create(string -> string, "com.example", "lib", "1.0");
    private static final File EXTRACTED_FOLDER = new File("extracted");

    @Test
    public void getAddress_withVariant_isProjectPathAndVariant() {
        assertThat(new TestDependency(":lib", "debug").getAddress()).isEqualTo(":lib::debug");
    }

    @Test
    public void getAddress_withoutVariant_isProjectPath() {
        assertThat(new TestDependency(":lib", null).getAddress()).isEqualTo(":lib");
    }

    @Test
    public void getAddress_withoutVariantOrProjectPath_isCoordinates() {
        assertThat(new TestDependency(null, null).getAddress()).isEqualTo(COORDINATES);
    }

    @Test
    public void getExtractedFolder() {
        assertThat(new TestDependency(null, null).getExtractedFolder()).isEqualTo(EXTRACTED_FOLDER);
    }

    @Test
    public void getVariant() {
        assertThat(new TestDependency(":lib", "debug").getVariant()).isEqualTo("debug");
    }

    @Test
    public void getManifest_isAndroidManifestInExtractedFolder() {
        assertThat(new TestDependency(null, null).getManifest())
                .isEqualTo(new File(EXTRACTED_FOLDER, "AndroidManifest.xml"));
    }

    @Test
    public void getResFolder_isResInExtractedFolder() {
        assertThat(new TestDependency(null, null).getResFolder())
                .isEqualTo(new File(EXTRACTED_FOLDER, "res"));
    }

    @Test
    public void getAssetsFolder_isAssetsInExtractedFolder() {
        assertThat(new TestDependency(null, null).getAssetsFolder())
                .isEqualTo(new File(EXTRACTED_FOLDER, "assets"));
    }

    @Test
    public void getClasspathFile_isJarFile() {
        TestDependency dependency = new TestDependency(null, null);
        assertThat(dependency.getClasspathFile()).isEqualTo(dependency.getJarFile());
    }

    @Test
    public void equals() {
        EqualsVerifier.forClass(TestDependency.class)
                .withRedefinedSuperclass()
                .withIgnoredFields("manifestFile") // pre-computed from extractedFolder.
                .suppress(Warning.NULL_FIELDS)
                .verify();
    }

    /** Minimal concrete subclass, so that the abstract class can be tested on its own. */
    static final class TestDependency extends ExtractedDependency {

        TestDependency(@Nullable String projectPath, @Nullable String variant) {
            super(null, COORDINATES, "lib", projectPath, EXTRACTED_FOLDER, variant);
        }

        @NonNull
        @Override
        public File getJarFile() {
            return new File(getExtractedFolder(), "classes.jar");
        }

        @Nullable
        @Override
        public List<File> getAdditionalClasspath() {
            return ImmutableList.of();
        }
    }
}
