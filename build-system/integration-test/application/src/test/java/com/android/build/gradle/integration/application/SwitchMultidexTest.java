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

package com.android.build.gradle.integration.application;

import static com.android.build.gradle.integration.common.fixture.GradleTestProject.ApkType.DEBUG;
import static com.android.build.gradle.integration.common.truth.TruthHelper.assertThat;
import static com.android.testutils.truth.DexSubject.assertThat;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.android.build.gradle.integration.common.fixture.GradleTestProject;
import com.android.build.gradle.integration.common.fixture.app.HelloWorldApp;
import com.android.build.gradle.integration.common.utils.TestFileUtils;
import com.android.build.gradle.options.BooleanOption;
import com.android.testutils.apk.Apk;
import com.android.testutils.apk.Dex;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.Sets;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Assemble tests for multiDex. */
@RunWith(Parameterized.class)
public class SwitchMultidexTest {

    @Parameterized.Parameters(name = "enableBuildConfigAsBytecode={0}")
    public static Collection<Boolean> data() {
        return Arrays.asList(true, false);
    }

    @Parameterized.Parameter public boolean enableBuildConfigAsBytecode;

    @Rule
    public GradleTestProject project =
            GradleTestProject.builder()
                    .fromTestApp(HelloWorldApp.forPlugin("com.android.application"))
                    .create();

    @Before
    public void injectMultiDex() throws IOException {
        TestFileUtils.appendToFile(
                project.getBuildFile(),
                "android {\n"
                        + "    defaultConfig {\n"
                        + "        minSdkVersion Integer.parseInt(property('inject.minsdk')) \n"
                        + "        multiDexEnabled = Boolean.valueOf(property('inject.multidex'))\n"
                        + "        multiDexKeepFile = project.file('keep.txt')\n"
                        + "    }\n"
                        + "    buildFeatures {\n"
                        + "        buildConfig = true\n"
                        + "    }\n"
                        + "}\n"
                        + "\n");
        Files.write(
                project.file("keep.txt").toPath(),
                ImmutableList.of("com/example/helloworld/HelloWorld.class"));
    }

    @Before
    public void addClasses() throws IOException {
        ImmutableList.Builder<String> methodsBuilder = ImmutableList.builder();
        for (int i = 0; i < 65536 / 2 - 1; i++) {
            methodsBuilder.add("    public void m" + i + "() {}");
        }
        ImmutableList<String> methods = methodsBuilder.build();

        for (int i = 0; i < 2; i++) {
            ImmutableList.Builder<String> lines = ImmutableList.builder();
            lines.add("package com.example.helloworld;", "", "public class A" + i + " {");
            lines.addAll(methods);
            lines.add("}");

            Files.write(
                    project.file("src/main/java/com/example/helloworld/A" + i + ".java").toPath(),
                    lines.build());
        }
    }

    @Test
    public void testSwitchingMultidexModes() throws Exception {
        nativeMultidex();
        legacyMultidex();
        nativeMultidex();
    }

    private void legacyMultidex() throws Exception {
        project.executor()
                .withProperty("inject.minsdk", "19")
                .withProperty("inject.multidex", "true")
                .with(BooleanOption.ENABLE_BUILD_CONFIG_AS_BYTECODE, enableBuildConfigAsBytecode)
                .run("assembleDebug");
        Apk debug = project.getApk("debug");
        assertTrue(debug.getMainDexFile().isPresent());
        List<String> mainDexClasses =
                debug.getMainDexFile().get().getClasses().keySet().stream()
                        .filter(
                                c ->
                                        !c.startsWith("Lcom/android/tools/r8/")
                                                && !c.startsWith("Ljava/lang/invoke/")
                                                && !c.startsWith("Lkotlin/")
                                                && !c.startsWith("Landroid/")
                                                && !c.startsWith("Ljava/")
                                                && !c.startsWith("Ldalvik/")
                                                && !c.startsWith("Lorg/jetbrains/")
                                                && !c.startsWith("Lorg/intellij/"))
                        .collect(java.util.stream.Collectors.toList());
        assertThat(mainDexClasses)
                .containsExactly(
                        "Landroidx/multidex/MultiDex$V19;",
                        "Landroidx/multidex/MultiDex;",
                        "Landroidx/multidex/MultiDexApplication;",
                        "Landroidx/multidex/MultiDexExtractor$1;",
                        "Landroidx/multidex/MultiDexExtractor$ExtractedDex;",
                        "Landroidx/multidex/MultiDexExtractor;",
                        "Landroidx/multidex/ZipUtil$CentralDirectory;",
                        "Landroidx/multidex/ZipUtil;",
                        "Lcom/example/helloworld/HelloWorld;");

        Set<String> secondaryClasses = Sets.newHashSet();
        for (Dex dex : debug.getSecondaryDexFiles()) {
            for (String c : dex.getClasses().keySet()) {
                if (!secondaryClasses.add(c)) {
                    fail("Duplicate classes found in secondary dex files.");
                }
            }
        }

        Set<String> filteredSecondaryClasses =
                secondaryClasses.stream()
                        .filter(
                                c ->
                                        !c.startsWith("Lcom/android/tools/r8/")
                                                && !c.startsWith("Ljava/lang/invoke/")
                                                && !c.startsWith("Lkotlin/")
                                                && !c.startsWith("Landroid/")
                                                && !c.startsWith("Ljava/")
                                                && !c.startsWith("Ldalvik/")
                                                && !c.startsWith("Lorg/jetbrains/")
                                                && !c.startsWith("Lorg/intellij/"))
                        .collect(java.util.stream.Collectors.toSet());

        if (enableBuildConfigAsBytecode) {
            assertThat(filteredSecondaryClasses)
                    .containsExactly(
                            "Landroidx/multidex/R;",
                            "Landroidx/multidex/BuildConfig;",
                            "Landroidx/multidex/MultiDex$V14;",
                            "Landroidx/multidex/MultiDex$V4;",
                            "Landroidx/multidex/MultiDex$V14$JBMR2ElementConstructor;",
                            "Landroidx/multidex/MultiDex$V14$ICSElementConstructor;",
                            "Landroidx/multidex/MultiDex$V14$ElementConstructor;",
                            "Landroidx/multidex/MultiDex$V14$JBMR11ElementConstructor;",
                            "Lcom/example/helloworld/A0;",
                            "Lcom/example/helloworld/A1;",
                            "Lcom/example/helloworld/R$id;",
                            "Lcom/example/helloworld/R$layout;",
                            "Lcom/example/helloworld/R$string;",
                            "Lcom/example/helloworld/R;");
        } else {
            assertThat(filteredSecondaryClasses)
                    .containsExactly(
                            "Landroidx/multidex/R;",
                            "Landroidx/multidex/BuildConfig;",
                            "Landroidx/multidex/MultiDex$V14;",
                            "Landroidx/multidex/MultiDex$V4;",
                            "Landroidx/multidex/MultiDex$V14$JBMR2ElementConstructor;",
                            "Landroidx/multidex/MultiDex$V14$ICSElementConstructor;",
                            "Landroidx/multidex/MultiDex$V14$ElementConstructor;",
                            "Landroidx/multidex/MultiDex$V14$JBMR11ElementConstructor;",
                            "Lcom/example/helloworld/A0;",
                            "Lcom/example/helloworld/A1;",
                            "Lcom/example/helloworld/BuildConfig;",
                            "Lcom/example/helloworld/R$id;",
                            "Lcom/example/helloworld/R$layout;",
                            "Lcom/example/helloworld/R$string;",
                            "Lcom/example/helloworld/R;");
        }
    }

    private void nativeMultidex() throws IOException, InterruptedException {
        project.executor()
                .withProperty("inject.minsdk", "21")
                .withProperty("inject.multidex", "true")
                .with(BooleanOption.ENABLE_BUILD_CONFIG_AS_BYTECODE, enableBuildConfigAsBytecode)
                .run("assembleDebug");

        // Check no duplicate classes across the dex files
        Map<String, Dex> classToDexMap = new HashMap<>();
        for (Dex dex : project.getApk(DEBUG).getAllDexes()) {
            for (String className : dex.getClasses().keySet()) {
                Dex previousDex = classToDexMap.put(className, dex);
                if (previousDex != null) {
                    fail(
                            String.format(
                                    "Class %s is found in both %s and %s",
                                    className, previousDex.toString(), dex.toString()));
                }
            }
        }

        Set<String> filteredClassToDexMapKeys =
                classToDexMap.keySet().stream()
                        .filter(
                                c ->
                                        !c.startsWith("Lcom/android/tools/r8/")
                                                && !c.startsWith("Ljava/lang/invoke/")
                                                && !c.startsWith("Lkotlin/")
                                                && !c.startsWith("Landroid/")
                                                && !c.startsWith("Ljava/")
                                                && !c.startsWith("Ldalvik/")
                                                && !c.startsWith("Lorg/jetbrains/")
                                                && !c.startsWith("Lorg/intellij/"))
                        .collect(java.util.stream.Collectors.toSet());

        if (enableBuildConfigAsBytecode) {
            assertThat(filteredClassToDexMapKeys)
                    .containsExactly(
                            "Lcom/example/helloworld/A0;",
                            "Lcom/example/helloworld/A1;",
                            "Lcom/example/helloworld/HelloWorld;",
                            "Lcom/example/helloworld/R$id;",
                            "Lcom/example/helloworld/R$layout;",
                            "Lcom/example/helloworld/R$string;",
                            "Lcom/example/helloworld/R;");
        } else {
            assertThat(filteredClassToDexMapKeys)
                    .containsExactly(
                            "Lcom/example/helloworld/A0;",
                            "Lcom/example/helloworld/A1;",
                            "Lcom/example/helloworld/BuildConfig;",
                            "Lcom/example/helloworld/HelloWorld;",
                            "Lcom/example/helloworld/R$id;",
                            "Lcom/example/helloworld/R$layout;",
                            "Lcom/example/helloworld/R$string;",
                            "Lcom/example/helloworld/R;");
        }
    }
}
