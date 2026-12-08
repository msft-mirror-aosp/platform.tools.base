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

package com.android.build.gradle.integration.common.fixture.project.builder;

import static com.google.common.truth.Truth.assertThat;

import com.android.build.gradle.integration.common.fixture.project.plugins.GenericCallback;

import org.gradle.api.Project;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Tests plugin callbacks nested in a Java test class, whose JVM nest contains the test class
 * itself, unlike Kotlin classes.
 */
public class PluginCallbackValidationJavaTest {

    @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void nestedJavaCallbackIsAcceptedWithoutCopyingTheTestClass() throws Exception {
        Path jar = temporaryFolder.getRoot().toPath().resolve("build-logic.jar");
        try (CustomBuildLogicHandler handler = new CustomBuildLogicHandler(jar)) {
            handler.addCallback(NestedCallback.class);
        }

        List<String> entries;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            entries =
                    Collections.list(zip.entries()).stream()
                            .map(ZipEntry::getName)
                            .collect(Collectors.toList());
        }

        String prefix =
                "com/android/build/gradle/integration/common/fixture/project/builder/PluginCallbackValidationJavaTest";
        assertThat(entries).contains(prefix + "$NestedCallback.class");
        assertThat(entries).contains(prefix + "$NestedCallback$Helper.class");
        assertThat(entries).doesNotContain(prefix + ".class");
        assertThat(entries).doesNotContain(prefix + "$UnrelatedNestedClass.class");
    }

    public static class NestedCallback implements GenericCallback {
        @Override
        public void handleProject(Project project) {}

        /** A class nested in the callback, which must be copied with it. */
        public static class Helper {}
    }

    public static class UnrelatedNestedClass {}
}
