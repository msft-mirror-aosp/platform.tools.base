/*
 * Copyright (C) 2017 The Android Open Source Project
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

package com.android.tools.lint;

import static com.android.SdkConstants.ANDROID_URI;
import static com.android.SdkConstants.ATTR_EXTRACT_NATIVE_LIBS;
import static com.android.SdkConstants.ATTR_MIN_SDK_VERSION;
import static com.android.SdkConstants.ATTR_NAME;
import static com.android.SdkConstants.ATTR_TARGET_SDK_VERSION;
import static com.android.SdkConstants.TAG_APPLICATION;
import static com.android.SdkConstants.TAG_USES_PERMISSION;
import static com.android.SdkConstants.TAG_USES_SDK;

import static com.google.common.truth.Truth.assertThat;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import static java.io.File.separator;

import com.android.annotations.NonNull;
import com.android.sdklib.AndroidVersion;
import com.android.sdklib.IAndroidTarget;
import com.android.tools.lint.checks.AbstractCheckTest;
import com.android.tools.lint.checks.HardcodedValuesDetector;
import com.android.tools.lint.checks.SdCardDetector;
import com.android.tools.lint.checks.infrastructure.ProjectDescription;
import com.android.tools.lint.checks.infrastructure.TestFile;
import com.android.tools.lint.checks.infrastructure.TestLintTask;
import com.android.tools.lint.client.api.LintClient;
import com.android.tools.lint.client.api.LintClient.CompileSdkResult;
import com.android.tools.lint.detector.api.Category;
import com.android.tools.lint.detector.api.Context;
import com.android.tools.lint.detector.api.Detector;
import com.android.tools.lint.detector.api.Implementation;
import com.android.tools.lint.detector.api.Issue;
import com.android.tools.lint.detector.api.LintModelModuleJavaLibraryProject;
import com.android.tools.lint.detector.api.Location;
import com.android.tools.lint.detector.api.Project;
import com.android.tools.lint.detector.api.Scope;
import com.android.tools.lint.detector.api.Severity;
import com.android.tools.lint.detector.api.XmlScanner;
import com.android.tools.lint.model.LintModelJavaLibrary;
import com.android.tools.lint.model.LintModelSourceProvider;
import com.android.tools.lint.model.LintModelVariant;
import com.android.utils.FileUtils;

import com.intellij.codeInsight.CustomExceptionHandler;

import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class LintCliClientTest extends AbstractCheckTest {
    public void testUnknownId() {
        lint().files(
                        gradle(
                                ""
                                        + "\n"
                                        + "android {\n"
                                        + "    lintOptions {\n"
                                        + "        // Let's disable UnknownLintId\n"
                                        + "        /* Let's disable UnknownLintId */\n"
                                        + "        disable 'HardcodedText', 'UnknownLintId'\n"
                                        + "        enable 'HardcodedTxt', 'sdcardpath'\n"
                                        + "    }\n"
                                        + "}\n"))
                .issues(HardcodedValuesDetector.ISSUE, SdCardDetector.ISSUE)
                .allowSystemErrors(true)
                .run()
                .expect(
                        "build.gradle:6: Warning: Unknown issue id \"UnknownLintId\""
                            + " [UnknownIssueId]\n"
                            + "        disable 'HardcodedText', 'UnknownLintId'\n"
                            + "                                  ~~~~~~~~~~~~~\n"
                            + "build.gradle:7: Warning: Unknown issue id \"HardcodedTxt\". Did you"
                            + " mean 'HardcodedText' (Hardcoded text) ? [UnknownIssueId]\n"
                            + "        enable 'HardcodedTxt', 'sdcardpath'\n"
                            + "                ~~~~~~~~~~~~\n"
                            + "build.gradle:7: Warning: Unknown issue id \"sdcardpath\". Did you"
                            + " mean 'SdCardPath' (Hardcoded reference to /sdcard) ?"
                            + " [UnknownIssueId]\n"
                            + "        enable 'HardcodedTxt', 'sdcardpath'\n"
                            + "                                ~~~~~~~~~~\n"
                            + "0 errors, 3 warnings");
    }

    public void testUnknownIdSuppressed() {
        lint().files(
                        gradle(
                                ""
                                        + "\n"
                                        + "android {\n"
                                        + "    lintOptions {\n"
                                        + "        // Let's disable UnknownLintId\n"
                                        + "        /* Let's disable UnknownLintId */\n"
                                        + "        check 'HardcodedText', 'UnknownLintId'\n"
                                        + "        disable 'UnknownIssueId'\n"
                                        + "    }\n"
                                        + "}\n"))
                .issues(HardcodedValuesDetector.ISSUE)
                .allowSystemErrors(true)
                .run()
                .expectClean();
    }

    public void testMissingExtensionPoints() {
        // Regression test for 37817771
        UastEnvironment env = UastEnvironment.create(UastEnvironment.Configuration.create());
        CustomExceptionHandler.KEY.getExtensionList();
        env.dispose();
    }

    /** Test to ensure that LintCliClient throws an exception when it encounters a relative path. */
    public void testRelativeOverrides() {
        File tempDir = getTempDir();
        File binFile = new File(tempDir, mGetterTest2.targetRelativePath);
        try {
            binFile = mGetterTest2.createFile(tempDir);
        } catch (IOException ignore) {

        }

        File projectDir = new File(tempDir, "test_project");
        if (!projectDir.exists()) {
            assertTrue(projectDir.mkdirs());
        }

        LintCliFlags flags = new LintCliFlags();
        flags.setClassesOverride(Arrays.asList(new File(mGetterTest2.targetRelativePath)));

        TestLintTask.ClientFactory factory =
                new TestLintTask.ClientFactory() {
                    @NonNull
                    @Override
                    public com.android.tools.lint.checks.infrastructure.TestLintClient create() {
                        return new com.android.tools.lint.checks.infrastructure.TestLintClient(
                                flags);
                    }
                };

        ProjectDescription project = new ProjectDescription(mGetterTest);
        project.setType(ProjectDescription.Type.LIBRARY);

        lint().projects(project)
                .rootDirectory(projectDir)
                .clientFactory(factory)
                .run()
                .expect(
                        "Relative Path found: bin"
                                + separator
                                + "classes.jar. All paths should be absolute.",
                        IllegalArgumentException.class);

        projectDir.delete();
        binFile.delete();
    }

    public void testOffline() throws IOException {
        LintCliClient client = new LintCliClient(LintClient.CLIENT_UNIT_TESTS);
        URL url = mock(URL.class);
        when(url.getProtocol()).thenReturn("http");
        URLConnection urlConnection = mock(URLConnection.class);
        when(url.openConnection()).thenReturn(urlConnection);

        // Offline
        client.getFlags().setOffline(true);
        client.openConnection(url, 100);
        verify(url, never()).openConnection();

        // Offline, but file protocol -- *should* call network
        client.getFlags().setOffline(false);
        when(url.getProtocol()).thenReturn("file");
        client.openConnection(url, 100);
        verify(url, times(1)).openConnection();

        // Online, with network: complain
        when(url.getProtocol()).thenReturn("http");
        client.openConnection(url, 100);
        verify(url, times(2)).openConnection();

        // Offline, JAR URL pointing to network: don't connect
        client.getFlags().setOffline(true);
        when(url.getProtocol()).thenReturn("jar");
        when(url.getPath()).thenReturn("http://www.example.com/foo/bar.jar!/com/example/data.text");
        client.openConnection(url, 100);
        verify(url, times(2)).openConnection(); // 2: same as above, so wasn't called again
        // JAR URL with file resource is okay
        when(url.getPath()).thenReturn("file:/foo/bar.jar!/com/example/data.text");
        client.openConnection(url, 100);
        verify(url, times(3)).openConnection();
    }

    private IAndroidTarget createMockTarget(int version) {
        IAndroidTarget target = mock(IAndroidTarget.class);
        when(target.getVersion()).thenReturn(new AndroidVersion(version, null));
        return target;
    }

    private Project createMockProject(
            boolean isAndroid, boolean explicitlySpecifiedBuildTarget, IAndroidTarget buildTarget) {
        Project project = mock(Project.class);
        when(project.isAndroidProject()).thenReturn(isAndroid);
        when(project.getBuildTarget()).thenReturn(buildTarget);
        when(project.getCompileSdkResult())
                .thenReturn(new CompileSdkResult(explicitlySpecifiedBuildTarget, buildTarget));
        return project;
    }

    public void testPickBuildTarget() {
        IAndroidTarget target28 = createMockTarget(28);
        IAndroidTarget target30 = createMockTarget(30);
        IAndroidTarget target31 = createMockTarget(31);

        LintCliClient client = new LintCliClient(LintClient.CLIENT_UNIT_TESTS);

        Project project1WithTargetSet = createMockProject(true, true, target28);
        Project project2WithTargetSet = createMockProject(true, true, target30);
        Project projectWithNoTargetSet = createMockProject(true, false, target31);
        Project nonAndroidProject = createMockProject(false, true, target31);

        List<Project> projects =
                Arrays.asList(
                        project1WithTargetSet,
                        project2WithTargetSet,
                        projectWithNoTargetSet,
                        nonAndroidProject);
        IAndroidTarget pickedTarget = client.pickBuildTarget(projects);

        assertThat(pickedTarget).isEqualTo(target30);
    }

    public void testPickBuildTargetWithJavaLibraryProject() {
        LintCliClient client = new LintCliClient(LintClient.CLIENT_UNIT_TESTS);

        LintModelJavaLibrary javaLibrary = mock(LintModelJavaLibrary.class);
        LintModelModuleJavaLibraryProject javaLibraryProject =
                new LintModelModuleJavaLibraryProject(
                        client, new File(""), new File(""), null, javaLibrary);

        assertThat(javaLibraryProject.isAndroidProject()).isFalse();
        assertThat(client.pickBuildTarget(Arrays.asList(javaLibraryProject))).isNull();
    }

    public void testPickBuildTargetDefault() {
        IAndroidTarget target31 = createMockTarget(31);

        LintCliClient client = new LintCliClient(LintClient.CLIENT_UNIT_TESTS);

        Project projectWithNoBuildTargetExplicitlySet = createMockProject(true, false, target31);
        List<Project> projects = Arrays.asList(projectWithNoBuildTargetExplicitlySet);
        IAndroidTarget pickedTarget = client.pickBuildTarget(projects);
        assertThat(pickedTarget).isEqualTo(target31);
    }

    public void testMergedManifestPreservesOverlayApplicationNameAndBackupAgent() {
        ProjectDescription lib =
                project(
                                manifest(
                                        "src/main/AndroidManifest.xml",
                                        "<manifest xmlns:android="
                                            + "\"http://schemas.android.com/apk/res/android\""
                                            + " package=\"com.example.lib\">\n"
                                            + "    <application\n"
                                            + "        android:name=\"com.example.lib.LibApp\"\n"
                                            + "       "
                                            + " android:backupAgent=\"com.example.lib.LibBackup\""
                                            + " />\n"
                                            + "</manifest>"),
                                gradle("apply plugin: 'com.android.library'\n"))
                        .name("lib");

        ProjectDescription app =
                project(
                                manifest(
                                        "src/main/AndroidManifest.xml",
                                        "<manifest xmlns:android="
                                                + "\"http://schemas.android.com/apk/res/android\""
                                                + " package=\"com.example.app\">\n"
                                                + "    <application />\n"
                                                + "</manifest>"),
                                manifest(
                                        "src/debug/AndroidManifest.xml",
                                        "<manifest xmlns:android="
                                            + "\"http://schemas.android.com/apk/res/android\""
                                            + " package=\"com.example.app\">\n"
                                            + "    <application\n"
                                            + "        android:name=\".DebugApp\"\n"
                                            + "        android:backupAgent=\".DebugBackup\" />\n"
                                            + "</manifest>"),
                                gradle(
                                        "apply plugin: 'com.android.application'\n"
                                                + "android {\n"
                                                + "    compileSdkVersion 34\n"
                                                + "    defaultConfig {\n"
                                                + "        minSdkVersion 21\n"
                                                + "        targetSdkVersion 34\n"
                                                + "    }\n"
                                                + "}\n"))
                        .name("app")
                        .dependsOn(lib);

        lint().projects(lib, app)
                .issues(MergedApplicationNameAndBackupAgentDetector.ISSUE)
                .run()
                .expect(
                        "src/main/AndroidManifest.xml: Warning: "
                                + "name=com.example.app.DebugApp, "
                                + "backupAgent=com.example.app.DebugBackup "
                                + "[_MergedAppNameAndBackupAgent]\n"
                                + "0 errors, 1 warnings");
    }

    public void testMergedManifestIgnoresLibraryApplicationNameAndBackupAgent() {
        ProjectDescription lib =
                project(
                                manifest(
                                        "src/main/AndroidManifest.xml",
                                        "<manifest xmlns:android="
                                            + "\"http://schemas.android.com/apk/res/android\""
                                            + " package=\"com.example.lib\">\n"
                                            + "    <application\n"
                                            + "        android:name=\"com.example.lib.LibApp\"\n"
                                            + "       "
                                            + " android:backupAgent=\"com.example.lib.LibBackup\""
                                            + " />\n"
                                            + "</manifest>"),
                                gradle("apply plugin: 'com.android.library'\n"))
                        .name("lib");

        ProjectDescription app =
                project(
                                manifest(
                                        "src/main/AndroidManifest.xml",
                                        "<manifest xmlns:android="
                                                + "\"http://schemas.android.com/apk/res/android\""
                                                + " package=\"com.example.app\">\n"
                                                + "    <application />\n"
                                                + "</manifest>"),
                                gradle(
                                        "apply plugin: 'com.android.application'\n"
                                                + "android {\n"
                                                + "    compileSdkVersion 34\n"
                                                + "}\n"))
                        .name("app")
                        .dependsOn(lib);

        lint().projects(lib, app)
                .issues(MergedApplicationNameAndBackupAgentDetector.ISSUE)
                .run()
                .expect(
                        "src/main/AndroidManifest.xml: Warning: "
                                + "name=, backupAgent= [_MergedAppNameAndBackupAgent]\n"
                                + "0 errors, 1 warnings");
    }

    public void testMergedManifestMainAndOverlaysMultiProvider() throws IOException {
        File tempDir = Files.createTempDirectory("lint-cli-merged-manifest").toFile();
        try {
            File mainManifest =
                    writeManifest(
                            tempDir,
                            "src/main/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.app\">\n"
                                + "    <application android:name=\".MainApp\" />\n"
                                + "</manifest>\n");
            File flavorManifest =
                    writeManifest(
                            tempDir,
                            "src/free/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    xmlns:tools=\"http://schemas.android.com/tools\">\n"
                                + "    <application\n"
                                + "        android:name=\".FlavorApp\"\n"
                                + "        android:extractNativeLibs=\"false\"\n"
                                + "        tools:replace=\"android:name\" />\n"
                                + "</manifest>\n");
            File debugManifest =
                    writeManifest(
                            tempDir,
                            "src/debug/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    xmlns:tools=\"http://schemas.android.com/tools\">\n"
                                + "    <application\n"
                                + "        android:name=\".DebugApp\"\n"
                                + "        tools:replace=\"android:name\" />\n"
                                + "</manifest>\n");
            File libManifest =
                    writeManifest(
                            tempDir,
                            "lib/src/main/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.lib\">\n"
                                + "    <application android:extractNativeLibs=\"true\" />\n"
                                + "</manifest>\n");

            Project libProject = mock(Project.class);
            when(libProject.getManifestFiles()).thenReturn(Collections.singletonList(libManifest));

            Document merged =
                    mergeWithProviders(
                            Arrays.asList(
                                    mockProvider(mainManifest),
                                    mockProvider(flavorManifest),
                                    mockProvider(debugManifest)),
                            false,
                            Collections.singletonList(libProject));
            Element application = getApplication(merged);
            assertThat(application.getAttributeNS(ANDROID_URI, ATTR_NAME)).isEqualTo(".DebugApp");
            // extractNativeLibs is MAIN/OVERLAY-only: overlay value is preserved.
            assertThat(application.getAttributeNS(ANDROID_URI, ATTR_EXTRACT_NATIVE_LIBS))
                    .isEqualTo("false");
        } finally {
            FileUtils.deleteRecursivelyIfExists(tempDir);
        }
    }

    public void testMergedManifestIgnoresLibraryOnlyExtractNativeLibs() throws IOException {
        File tempDir = Files.createTempDirectory("lint-cli-merged-manifest").toFile();
        try {
            File mainManifest =
                    writeManifest(
                            tempDir,
                            "src/main/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.app\">\n"
                                + "    <application />\n"
                                + "</manifest>\n");
            File libManifest =
                    writeManifest(
                            tempDir,
                            "lib/src/main/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.lib\">\n"
                                + "    <application android:extractNativeLibs=\"true\" />\n"
                                + "</manifest>\n");

            Project libProject = mock(Project.class);
            when(libProject.getManifestFiles()).thenReturn(Collections.singletonList(libManifest));

            Document merged =
                    mergeWithProviders(
                            Collections.singletonList(mockProvider(mainManifest)),
                            false,
                            Collections.singletonList(libProject));
            Element application = getApplication(merged);
            assertThat(application.hasAttributeNS(ANDROID_URI, ATTR_EXTRACT_NATIVE_LIBS)).isFalse();
        } finally {
            FileUtils.deleteRecursivelyIfExists(tempDir);
        }
    }

    public void testMergedManifestMainAndOverlaysFlattenedAgpProvider() throws IOException {
        File tempDir = Files.createTempDirectory("lint-cli-merged-manifest").toFile();
        try {
            File mainManifest =
                    writeManifest(
                            tempDir,
                            "src/main/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.app\">\n"
                                + "    <application android:name=\".MainApp\" />\n"
                                + "</manifest>\n");
            File debugManifest =
                    writeManifest(
                            tempDir,
                            "src/debug/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    xmlns:tools=\"http://schemas.android.com/tools\">\n"
                                + "    <application\n"
                                + "        android:name=\".DebugApp\"\n"
                                + "        tools:replace=\"android:name\" />\n"
                                + "</manifest>\n");
            File flavorManifest =
                    writeManifest(
                            tempDir,
                            "src/free/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    xmlns:tools=\"http://schemas.android.com/tools\">\n"
                                + "    <application\n"
                                + "        android:name=\".FlavorApp\"\n"
                                + "        android:extractNativeLibs=\"false\"\n"
                                + "        tools:replace=\"android:name\" />\n"
                                + "</manifest>\n");

            // Flattened AGP SourceProviderInput shape: index 0 is main, followed by overlays in
            // highest-to-lowest priority order.
            List<LintModelSourceProvider> providers =
                    Collections.singletonList(
                            mockProvider(mainManifest, debugManifest, flavorManifest));
            LintModelVariant variant = mock(LintModelVariant.class);
            when(variant.getSourceProviders()).thenReturn(providers);

            Project project = mock(Project.class);
            when(project.isLibrary()).thenReturn(false);
            when(project.getAllLibraries()).thenReturn(Collections.emptyList());
            when(project.getBuildVariant()).thenReturn(variant);

            RecordingLintCliClient client = new RecordingLintCliClient();
            Document merged = client.getMergedManifest(project);
            assertThat(client.loggedMessages).isEmpty();
            assertThat(merged).isNotNull();
            Element application = (Element) merged.getElementsByTagName(TAG_APPLICATION).item(0);
            assertThat(application).isNotNull();
            assertThat(application.getAttributeNS(ANDROID_URI, ATTR_NAME)).isEqualTo(".DebugApp");
            assertThat(application.getAttributeNS(ANDROID_URI, ATTR_EXTRACT_NATIVE_LIBS))
                    .isEqualTo("false");
        } finally {
            FileUtils.deleteRecursivelyIfExists(tempDir);
        }
    }

    public void testMergedManifestOverlayPrecedenceWithoutMainManifest() throws IOException {
        File tempDir = Files.createTempDirectory("lint-cli-merged-manifest").toFile();
        try {
            File missingMain = new File(tempDir, "src/main/AndroidManifest.xml");
            File flavorManifest =
                    writeManifest(
                            tempDir,
                            "src/free/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.app\">\n"
                                + "    <application\n"
                                + "        android:name=\".FlavorApp\"\n"
                                + "        android:backupAgent=\".FlavorBackup\" />\n"
                                + "</manifest>\n");
            File debugManifest =
                    writeManifest(
                            tempDir,
                            "src/debug/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    xmlns:tools=\"http://schemas.android.com/tools\">\n"
                                + "    <application\n"
                                + "        android:name=\".DebugApp\"\n"
                                + "        tools:replace=\"android:name\" />\n"
                                + "</manifest>\n");

            List<LintModelSourceProvider> providers =
                    Arrays.asList(
                            mockProvider(missingMain),
                            mockProvider(flavorManifest),
                            mockProvider(debugManifest));
            LintModelVariant variant = mock(LintModelVariant.class);
            when(variant.getSourceProviders()).thenReturn(providers);

            Project project = mock(Project.class);
            when(project.isLibrary()).thenReturn(false);
            when(project.getAllLibraries()).thenReturn(Collections.emptyList());
            when(project.getBuildVariant()).thenReturn(variant);

            RecordingLintCliClient client = new RecordingLintCliClient();
            Document merged = client.getMergedManifest(project);
            assertThat(client.loggedMessages).isEmpty();
            assertThat(merged).isNotNull();
            Element application = (Element) merged.getElementsByTagName(TAG_APPLICATION).item(0);
            assertThat(application).isNotNull();
            assertThat(application.getAttributeNS(ANDROID_URI, ATTR_NAME)).isEqualTo(".DebugApp");
            assertThat(application.getAttributeNS(ANDROID_URI, "backupAgent"))
                    .isEqualTo("com.example.app.FlavorBackup");
        } finally {
            FileUtils.deleteRecursivelyIfExists(tempDir);
        }
    }

    public void testMergedManifestSingleOverlayWithoutMainManifest() throws IOException {
        File tempDir = Files.createTempDirectory("lint-cli-merged-manifest").toFile();
        try {
            File missingMain = new File(tempDir, "src/main/AndroidManifest.xml");
            File debugManifest =
                    writeManifest(
                            tempDir,
                            "src/debug/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.app\">\n"
                                + "    <application android:name=\".DebugApp\" />\n"
                                + "</manifest>\n");

            List<LintModelSourceProvider> providers =
                    Arrays.asList(mockProvider(missingMain), mockProvider(debugManifest));
            LintModelVariant variant = mock(LintModelVariant.class);
            when(variant.getSourceProviders()).thenReturn(providers);

            Project project = mock(Project.class);
            when(project.isLibrary()).thenReturn(false);
            when(project.getAllLibraries()).thenReturn(Collections.emptyList());
            when(project.getBuildVariant()).thenReturn(variant);

            RecordingLintCliClient client = new RecordingLintCliClient();
            Document merged = client.getMergedManifest(project);
            assertThat(client.loggedMessages).isEmpty();
            assertThat(merged).isNotNull();
            Element application = (Element) merged.getElementsByTagName(TAG_APPLICATION).item(0);
            assertThat(application).isNotNull();
            assertThat(application.getAttributeNS(ANDROID_URI, ATTR_NAME))
                    .isEqualTo("com.example.app.DebugApp");
        } finally {
            FileUtils.deleteRecursivelyIfExists(tempDir);
        }
    }

    public void testMergedManifestLibraryProjectIgnoresDependencyManifests() throws IOException {
        File tempDir = Files.createTempDirectory("lint-cli-merged-manifest").toFile();
        try {
            File mainManifest =
                    writeManifest(
                            tempDir,
                            "src/main/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.lib\">\n"
                                + "    <application />\n"
                                + "</manifest>\n");
            File debugManifest =
                    writeManifest(
                            tempDir,
                            "src/debug/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                                + "    <application android:extractNativeLibs=\"false\" />\n"
                                + "</manifest>\n");
            File depManifest =
                    writeManifest(
                            tempDir,
                            "dep/src/main/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.dep\">\n"
                                + "    <uses-permission"
                                + " android:name=\"android.permission.INTERNET\" />\n"
                                + "</manifest>\n");

            Project depProject = mock(Project.class);
            when(depProject.getManifestFiles()).thenReturn(Collections.singletonList(depManifest));

            // Regression guard: ManifestMerger2 throws IllegalStateException if library dependency
            // manifests are passed when MergeType is LIBRARY.
            Document merged =
                    mergeWithProviders(
                            Arrays.asList(mockProvider(mainManifest), mockProvider(debugManifest)),
                            true,
                            Collections.singletonList(depProject));
            Element application = getApplication(merged);
            assertThat(application.getAttributeNS(ANDROID_URI, ATTR_EXTRACT_NATIVE_LIBS))
                    .isEqualTo("false");
            assertThat(merged.getElementsByTagName(TAG_USES_PERMISSION).getLength()).isEqualTo(0);
        } finally {
            FileUtils.deleteRecursivelyIfExists(tempDir);
        }
    }

    public void testMergedManifestInjectedSdkOutranksFlavorUsesSdk() throws IOException {
        File tempDir = Files.createTempDirectory("lint-cli-merged-manifest").toFile();
        try {
            File mainManifest =
                    writeManifest(
                            tempDir,
                            "src/main/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.app\">\n"
                                + "    <application />\n"
                                + "</manifest>\n");
            File flavorManifest =
                    writeManifest(
                            tempDir,
                            "src/free/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                                + "    <uses-sdk\n"
                                + "        android:minSdkVersion=\"21\"\n"
                                + "        android:targetSdkVersion=\"30\" />\n"
                                + "</manifest>\n");

            List<LintModelSourceProvider> providers =
                    Arrays.asList(mockProvider(mainManifest), mockProvider(flavorManifest));
            LintModelVariant variant = mock(LintModelVariant.class);
            when(variant.getMinSdkVersion()).thenReturn(new AndroidVersion(24));
            when(variant.getTargetSdkVersion()).thenReturn(new AndroidVersion(34));
            when(variant.getSourceProviders()).thenReturn(providers);

            Project project = mock(Project.class);
            when(project.isLibrary()).thenReturn(false);
            when(project.getAllLibraries()).thenReturn(Collections.emptyList());
            when(project.getBuildVariant()).thenReturn(variant);

            RecordingLintCliClient client = new RecordingLintCliClient();
            Document merged = client.getMergedManifest(project);
            assertThat(client.loggedMessages).isEmpty();
            assertThat(merged).isNotNull();
            Element usesSdk = (Element) merged.getElementsByTagName(TAG_USES_SDK).item(0);
            assertThat(usesSdk).isNotNull();
            assertThat(usesSdk.getAttributeNS(ANDROID_URI, ATTR_MIN_SDK_VERSION)).isEqualTo("24");
            assertThat(usesSdk.getAttributeNS(ANDROID_URI, ATTR_TARGET_SDK_VERSION))
                    .isEqualTo("34");
        } finally {
            FileUtils.deleteRecursivelyIfExists(tempDir);
        }
    }

    public void testMergedManifestOverlayWithDifferentPackageStillMergesWhenMainHasNoPackage()
            throws IOException {
        File tempDir = Files.createTempDirectory("lint-cli-merged-manifest").toFile();
        try {
            File mainManifest =
                    writeManifest(
                            tempDir,
                            "src/main/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                                + "    <application />\n"
                                + "</manifest>\n");
            File debugManifest =
                    writeManifest(
                            tempDir,
                            "src/debug/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.app.debug\">\n"
                                + "    <application android:extractNativeLibs=\"false\" />\n"
                                + "</manifest>\n");

            List<LintModelSourceProvider> providers =
                    Arrays.asList(mockProvider(mainManifest), mockProvider(debugManifest));
            LintModelVariant variant = mock(LintModelVariant.class);
            when(variant.getPackage()).thenReturn("com.example.app");
            when(variant.getSourceProviders()).thenReturn(providers);

            Project project = mock(Project.class);
            when(project.isLibrary()).thenReturn(false);
            when(project.getAllLibraries()).thenReturn(Collections.emptyList());
            when(project.getBuildVariant()).thenReturn(variant);

            RecordingLintCliClient client = new RecordingLintCliClient();
            Document merged = client.getMergedManifest(project);
            assertThat(client.loggedMessages).isEmpty();
            assertThat(merged).isNotNull();
            Element application = (Element) merged.getElementsByTagName(TAG_APPLICATION).item(0);
            assertThat(application).isNotNull();
            assertThat(application.getAttributeNS(ANDROID_URI, ATTR_EXTRACT_NATIVE_LIBS))
                    .isEqualTo("false");
        } finally {
            FileUtils.deleteRecursivelyIfExists(tempDir);
        }
    }

    public void testMergedManifestWithoutBuildVariantPassesOverlaysInReverseOrder()
            throws IOException {
        File tempDir = Files.createTempDirectory("lint-cli-merged-manifest").toFile();
        try {
            File mainManifest =
                    writeManifest(
                            tempDir,
                            "src/main/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    package=\"com.example.app\">\n"
                                + "    <application android:name=\".MainApp\" />\n"
                                + "</manifest>\n");
            File flavorManifest =
                    writeManifest(
                            tempDir,
                            "src/free/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    xmlns:tools=\"http://schemas.android.com/tools\">\n"
                                + "    <application\n"
                                + "        android:name=\".FlavorApp\"\n"
                                + "        android:extractNativeLibs=\"false\"\n"
                                + "        tools:replace=\"android:name\" />\n"
                                + "</manifest>\n");
            File debugManifest =
                    writeManifest(
                            tempDir,
                            "src/debug/AndroidManifest.xml",
                            "<manifest"
                                + " xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                                + "    xmlns:tools=\"http://schemas.android.com/tools\">\n"
                                + "    <application\n"
                                + "        android:name=\".DebugApp\"\n"
                                + "        tools:replace=\"android:name\" />\n"
                                + "</manifest>\n");

            // Project.getManifestFiles() orders main first, then flavor, then build type.
            Project appProject = mock(Project.class);
            when(appProject.isLibrary()).thenReturn(false);
            when(appProject.getAllLibraries()).thenReturn(Collections.emptyList());
            when(appProject.getBuildVariant()).thenReturn(null);
            when(appProject.getManifestFiles())
                    .thenReturn(Arrays.asList(mainManifest, flavorManifest, debugManifest));

            RecordingLintCliClient client = new RecordingLintCliClient();
            Document merged = client.getMergedManifest(appProject);
            assertThat(client.loggedMessages).isEmpty();
            assertThat(merged).isNotNull();
            Element application = getApplication(merged);
            assertThat(application.getAttributeNS(ANDROID_URI, ATTR_NAME)).isEqualTo(".DebugApp");
            assertThat(application.getAttributeNS(ANDROID_URI, ATTR_EXTRACT_NATIVE_LIBS))
                    .isEqualTo("false");

            // Non-variant library projects should also merge flavor/build-type overlays.
            Project libProject = mock(Project.class);
            when(libProject.isLibrary()).thenReturn(true);
            when(libProject.getAllLibraries()).thenReturn(Collections.emptyList());
            when(libProject.getBuildVariant()).thenReturn(null);
            when(libProject.getManifestFiles())
                    .thenReturn(Arrays.asList(mainManifest, flavorManifest, debugManifest));

            RecordingLintCliClient libClient = new RecordingLintCliClient();
            Document libMerged = libClient.getMergedManifest(libProject);
            assertThat(libClient.loggedMessages).isEmpty();
            assertThat(libMerged).isNotNull();
            Element libApplication = getApplication(libMerged);
            assertThat(libApplication.getAttributeNS(ANDROID_URI, ATTR_NAME))
                    .isEqualTo(".DebugApp");
            assertThat(libApplication.getAttributeNS(ANDROID_URI, ATTR_EXTRACT_NATIVE_LIBS))
                    .isEqualTo("false");
        } finally {
            FileUtils.deleteRecursivelyIfExists(tempDir);
        }
    }

    private static Document mergeWithProviders(
            List<LintModelSourceProvider> providers, boolean isLibrary, List<Project> deps) {
        LintModelVariant variant = mock(LintModelVariant.class);
        when(variant.getSourceProviders()).thenReturn(providers);

        Project project = mock(Project.class);
        when(project.isLibrary()).thenReturn(isLibrary);
        when(project.getAllLibraries()).thenReturn(deps);
        when(project.getBuildVariant()).thenReturn(variant);

        RecordingLintCliClient client = new RecordingLintCliClient();
        Document merged = client.getMergedManifest(project);
        assertThat(client.loggedMessages).isEmpty();
        assertThat(merged).isNotNull();
        return merged;
    }

    private static Element getApplication(Document merged) {
        Element application = (Element) merged.getElementsByTagName(TAG_APPLICATION).item(0);
        assertThat(application).isNotNull();
        return application;
    }

    private static File writeManifest(File root, String relativePath, String content)
            throws IOException {
        File file = new File(root, relativePath);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            assertThat(parent.mkdirs()).isTrue();
        }
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private static LintModelSourceProvider mockProvider(File... manifests) {
        LintModelSourceProvider provider = mock(LintModelSourceProvider.class);
        when(provider.getManifestFiles()).thenReturn(Arrays.asList(manifests));
        return provider;
    }

    private static class RecordingLintCliClient extends LintCliClient {
        final List<String> loggedMessages = new ArrayList<>();

        RecordingLintCliClient() {
            super(LintClient.CLIENT_UNIT_TESTS);
            setThrowOnManifestMergerFail(true);
        }

        @Override
        public void log(
                @NonNull Severity severity,
                Throwable exception,
                String format,
                Object... args) {
            loggedMessages.add(
                    severity + ": " + (format != null ? String.format(format, args) : ""));
        }
    }

    public static class MergedApplicationNameAndBackupAgentDetector extends Detector
            implements XmlScanner {
        public static final Issue ISSUE =
                Issue.create(
                        "_MergedAppNameAndBackupAgent",
                        "Test issue",
                        "Test issue",
                        Category.SECURITY,
                        5,
                        Severity.WARNING,
                        new Implementation(
                                MergedApplicationNameAndBackupAgentDetector.class,
                                Scope.MANIFEST_SCOPE));

        @Override
        public void checkMergedProject(@NonNull Context context) {
            Document merged = context.getMainProject().getMergedManifest();
            assertThat(merged).isNotNull();
            Element app = (Element) merged.getElementsByTagName(TAG_APPLICATION).item(0);
            assertThat(app).isNotNull();
            String summary =
                    "`name`="
                            + app.getAttributeNS(ANDROID_URI, ATTR_NAME)
                            + ", `backupAgent`="
                            + app.getAttributeNS(ANDROID_URI, "backupAgent");
            context.report(
                    ISSUE,
                    Location.create(context.getMainProject().getManifestFiles().get(0)),
                    summary);
        }
    }

    @Override
    protected Detector getDetector() {
        return new HardcodedValuesDetector();
    }

    @SuppressWarnings("all") // Sample code
    private TestFile mGetterTest =
            java(
                    ""
                            + "package test.bytecode;\n"
                            + "\n"
                            + "public class GetterTest {\n"
                            + "\tprivate int mFoo1;\n"
                            + "\tprivate String mFoo2;\n"
                            + "\tprivate int mBar1;\n"
                            + "\tprivate static int sFoo4;\n"
                            + "\n"
                            + "\tpublic int getFoo1() {\n"
                            + "\t\treturn mFoo1;\n"
                            + "\t}\n"
                            + "\n"
                            + "\tpublic String getFoo2() {\n"
                            + "\t\treturn mFoo2;\n"
                            + "\t}\n"
                            + "\n"
                            + "\tpublic int isBar1() {\n"
                            + "\t\treturn mBar1;\n"
                            + "\t}\n"
                            + "\n"
                            + "\t// Not \"plain\" getters:\n"
                            + "\n"
                            + "\tpublic String getFoo3() {\n"
                            + "\t\t// NOT a plain getter\n"
                            + "\t\tif (mFoo2 == null) {\n"
                            + "\t\t\tmFoo2 = \"\";\n"
                            + "\t\t}\n"
                            + "\t\treturn mFoo2;\n"
                            + "\t}\n"
                            + "\n"
                            + "\tpublic int getFoo4() {\n"
                            + "\t\t// NOT a plain getter (using static)\n"
                            + "\t\treturn sFoo4;\n"
                            + "\t}\n"
                            + "\n"
                            + "\tpublic int getFoo5(int x) {\n"
                            + "\t\t// NOT a plain getter (has extra argument)\n"
                            + "\t\treturn sFoo4;\n"
                            + "\t}\n"
                            + "\n"
                            + "\tpublic int isBar2(String s) {\n"
                            + "\t\t// NOT a plain getter (has extra argument)\n"
                            + "\t\treturn mFoo1;\n"
                            + "\t}\n"
                            + "\n"
                            + "\tpublic void test() {\n"
                            + "\t\tgetFoo1();\n"
                            + "\t\tgetFoo2();\n"
                            + "\t\tgetFoo3();\n"
                            + "\t\tgetFoo4();\n"
                            + "\t\tgetFoo5(42);\n"
                            + "\t\tisBar1();\n"
                            + "\t\tisBar2(\"foo\");\n"
                            + "\t\tthis.getFoo1();\n"
                            + "\t\tthis.getFoo2();\n"
                            + "\t\tthis.getFoo3();\n"
                            + "\t\tthis.getFoo4();\n"
                            + "\t}\n"
                            + "}\n");

    @SuppressWarnings("all") // Sample code
    private TestFile mGetterTest2 =
            base64gzip(
                    "bin/classes.jar",
                    ""
                            + "H4sIAAAAAAAAAAvwZmYRYeAAQoFoOwcGJMDJwMLg6xriqOvp56b/7xQDAzND"
                            + "gDc7B0iKCaokAKdmESCGa/Z19PN0cw0O0fN1++x75rSPt67eRV5vXa1zZ85v"
                            + "DjK4YvzgaZGel6+Op+/F0lUsnDNeSh6RjtTKsBATebJEq+KZ6uvMT0UfixjB"
                            + "tk83XmlkAzTbBmo7F8Q6NNtZgbgktbhEH7cSPpiSpMqS1OT8lFR9hGfQ1cph"
                            + "qHVPLSlJLQoBiukl5yQWF5cGxeYLOYrYMuf8LODq2LJty62krYdWLV16wak7"
                            + "d5EnL+dVdp/KuIKja3WzE7K/5P+wrglYbPrxYLhw/ZSP9xJ3q26onbmz+L3t"
                            + "83mWxvX///7iXdDx14CJqbjPsoDrbX/fzY3xM1vTlz2e8Xf6FG5llQk2Zvek"
                            + "W4UXX9fdkyE/W9bdwdp2w1texsDyx4scVhXevF7yK2z97tNH1d3mS21lNJ3K"
                            + "siwr7HzRN5amnX8mOrzQPNut2NFyxNSj0eXwq5nnz/vdNrmfMX+GT3Z5z2Tl"
                            + "xfkfb/q2zTG/5qBweYeXRS9fuW/6iklpVxcL7NBcmHhq9YRnJXr2K2dFi6sc"
                            + "6pgQl31A/MGV3M4XHFXGTWsYni6f3XexsjpjT/HWnV+Fkt95HnEzSA2at/r5"
                            + "SZOPD5tmh5x5oua6Yhnj/Sl5wsqrTDtN0iyips84bOPu2rk0MWRShGTYdpWw"
                            + "wvmLu44opSndUGSPu222PEuo8gXTxmW1197PYBfj9ou5te2Y1YSl5xRq+wWY"
                            + "ciRcGcuc3waW9n3cmvHc+tLujdwlWhf8pjlcrlf6F7pVPXNu0EmFdZe12nk9"
                            + "HrLdsNl1ieWHdZp9f2PyvoSig+xzfhqx9f1uEq9Vvy81f84nVv3Kyfwro79+"
                            + "fGLf8WrlU/kTMSc4tJbtKCqeZ3NGIK2wxfCp0b3AvUmzJmnPW2caHv5C+l3f"
                            + "6VN9E1psIr980NvmVP2A682qQ+f4XutNWzxnFfc/RT3vq6kfayezK5vMcl8c"
                            + "aLcoQ67q/6PJrwN97Y8vFtNljTOruJnz0vPWKZn87V9Cvsrs1t2/7fT7EJW4"
                            + "OhPe11/0zSYs8JGaHeHAeVpjMmu0SfVsLdGuVTeOnuuIND2/5nhX4Xt7UEY4"
                            + "ZPg5Pw+YD7lZQRmBkUmEATUjwrIoKBejApQ8ja4VOX+JoGizxZGjQSZwMeDO"
                            + "hwiwG5ErcWvhQ9FyD0suRTgYpBc5HORQ9HIxEsq1Ad6sbBBnsjJYAFUfYQbx"
                            + "AFJZ3LASBQAA");
}
