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

package com.android.build.gradle.integration.application

import com.android.build.gradle.integration.common.fixture.GradleTaskExecutor
import com.android.build.gradle.integration.common.fixture.project.AndroidApplicationProject
import com.android.build.gradle.integration.common.fixture.project.ApkSelector.Companion.ANDROIDTEST_DEBUG
import com.android.build.gradle.integration.common.fixture.project.ApkSelector.Companion.DEBUG
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.truth.ScannerSubject
import com.android.build.gradle.internal.scope.InternalArtifactType.COMPILE_BUILD_CONFIG_JAR
import com.android.build.gradle.internal.scope.InternalArtifactType.JAVAC
import com.android.build.gradle.options.BooleanOption
import com.android.testutils.truth.PathSubject.assertThat
import com.android.testutils.truth.ZipFileSubject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * This class provides test coverage for using custom values for namespace, testNamespace, applicationId, testApplicationId, and various
 * combinations of these.
 */
@RunWith(Parameterized::class)
class NamespaceAndApplicationIdTest(private val enableBuildConfigAsBytecode: Boolean) {

  companion object {
    @JvmStatic @Parameterized.Parameters(name = "enableBuildConfigAsBytecode={0}") fun data() = listOf(true, false)
  }

  @get:Rule
  val rule = GradleRule.from {
    androidApplication {
      android {
        namespace = "com.example.app"
        buildFeatures { buildConfig = true }
      }
      files {
        add(
          "src/main/res/values/values.xml",
          // language=xml
          """
          <resources>
              <string name="app_string">hello</string>
          </resources>
          """
            .trimIndent(),
        )
        add(
          "src/main/java/com/example/app/MyClass.java",
          // language=java
          """
          package com.example.app;

          import com.example.app.BuildConfig;

          public class MyClass {
              void test() {
                  int r = R.string.app_string;
              }
          }
          """
            .trimIndent(),
        )
        add(
          "src/androidTest/res/values/values.xml",
          // language=xml
          """
          <resources>
              <string name="test_string">hi</string>
          </resources>
          """
            .trimIndent(),
        )
        add(
          "src/androidTest/java/com/example/app/test/MyTestClass.java",
          // language=java
          """
          |                        package com.example.app.test;
          |
          |                        import com.example.app.BuildConfig;
          |
          |                        public class MyTestClass {
          |                            void test() {
          |                                int app_r = com.example.app.R.string.app_string;
          |                                int test_r = com.example.app.test.R.string.test_string;
          |                            }
          |                        }
          """
            .trimMargin(),
        )
      }
    }
    androidTest {
      android {
        namespace = "com.example.test"
        targetProjectPath = ":app"
        buildFeatures { buildConfig = true }
      }
      files {
        add(
          "src/main/res/values/values.xml",
          // language=xml
          """
          <resources>
              <string name="app_string">hello</string>
          </resources>
          """
            .trimIndent(),
        )
        add(
          "src/main/java/com/example/test/MyClass.java",
          // language=java
          """
          package com.example.test;

          import com.example.test.BuildConfig;

          public class MyClass {
              void test() {
                  int r = R.string.app_string;
              }
          }
          """
            .trimIndent(),
        )
      }
    }
  }

  @Test
  fun testDefault() {
    val build = rule.build
    val app = build.androidApplication()

    executor().run("app:assembleDebug", "app:assembleAndroidTest")

    app.assertApk(DEBUG) { applicationId().isEqualTo("com.example.app") }
    app.assertApk(ANDROIDTEST_DEBUG) { applicationId().isEqualTo("com.example.app.test") }
    assertAndroidTestBuildConfigClass(app, "com/example/app/test")
  }

  @Test
  fun testDefaultForTestModule() {
    val build = rule.build
    executor().run(":test:assembleDebug")
    build.androidTest().assertApk(DEBUG) { applicationId().isEqualTo("com.example.test") }
  }

  @Test
  fun testCustomApplicationId() {
    val build = rule.build { androidApplication { android.defaultConfig.applicationId = "com.example.applicationId" } }
    val app = build.androidApplication()

    executor().run(":app:assembleDebug", ":app:assembleAndroidTest")

    app.assertApk(DEBUG) { applicationId().isEqualTo("com.example.applicationId") }
    app.assertApk(ANDROIDTEST_DEBUG) { applicationId().isEqualTo("com.example.applicationId.test") }
    assertAndroidTestBuildConfigClass(app, "com/example/app/test")
  }

  @Test
  fun testCustomTestApplicationId() {
    val build = rule.build { androidApplication { android.defaultConfig.testApplicationId = "com.example.testApplicationId" } }
    val app = build.androidApplication()

    executor().run(":app:assembleDebug", ":app:assembleAndroidTest")

    app.assertApk(DEBUG) { applicationId().isEqualTo("com.example.app") }
    app.assertApk(ANDROIDTEST_DEBUG) { applicationId().isEqualTo("com.example.testApplicationId") }
    assertAndroidTestBuildConfigClass(app, "com/example/app/test")
  }

  @Test
  fun testCustomApplicationIdAndTestApplicationId() {
    val build = rule.build {
      androidApplication {
        android {
          defaultConfig {
            applicationId = "com.example.applicationId"
            testApplicationId = "com.example.testApplicationId"
          }
        }
      }
    }
    val app = build.androidApplication()

    executor().run(":app:assembleDebug", ":app:assembleAndroidTest")

    app.assertApk(DEBUG) { applicationId().isEqualTo("com.example.applicationId") }
    app.assertApk(ANDROIDTEST_DEBUG) { applicationId().isEqualTo("com.example.testApplicationId") }

    assertAndroidTestBuildConfigClass(app, "com/example/app/test")
  }

  @Test
  fun testCustomNamespace() {
    val build = rule.build {
      androidApplication {
        android.namespace = "com.example.namespace"
        files {
          // Update the R and BuildConfig class namespaces in MyClass.java and MyTestClass.java
          update("src/main/java/com/example/app/MyClass.java")
            .searchAndReplace("R", "com.example.namespace.R")
            .searchAndReplace("com.example.app.BuildConfig", "com.example.namespace.BuildConfig")
          update("src/androidTest/java/com/example/app/test/MyTestClass.java")
            .searchAndReplace("com.example.app.R", "com.example.namespace.R")
            .searchAndReplace("com.example.app.test.R", "com.example.namespace.test.R")
            .searchAndReplace("com.example.app.BuildConfig", "com.example.namespace.BuildConfig")
        }
      }
    }
    val app = build.androidApplication()

    executor().run(":app:assembleDebug", ":app:assembleAndroidTest")

    app.assertApk(DEBUG) { applicationId().isEqualTo("com.example.namespace") }
    app.assertApk(ANDROIDTEST_DEBUG) { applicationId().isEqualTo("com.example.namespace.test") }
    assertAndroidTestBuildConfigClass(app, "com/example/namespace/test")
  }

  @Test
  fun testCustomNamespaceForTestModule() {
    val build = rule.build {
      androidTest {
        android.namespace = "com.example.namespace"
        files {
          // Update the R and BuildConfig class namespaces in MyClass.java
          update("src/main/java/com/example/test/MyClass.java")
            .searchAndReplace("R", "com.example.namespace.R")
            .searchAndReplace("com.example.test.BuildConfig", "com.example.namespace.BuildConfig")
        }
      }
    }

    executor().run(":test:assembleDebug")
    build.androidTest().assertApk(DEBUG) { applicationId().isEqualTo("com.example.namespace") }
  }

  @Test
  fun testCustomTestNamespace() {
    val build = rule.build {
      androidApplication {
        android.testNamespace = "com.example.testNamespace"
        files {
          // Update the test R class namespaces in MyTestClass.java
          update("src/androidTest/java/com/example/app/test/MyTestClass.java")
            .searchAndReplace("com.example.app.test.R", "com.example.testNamespace.R")
        }
      }
    }
    val app = build.androidApplication()

    executor().run(":app:assembleDebug", ":app:assembleAndroidTest")

    app.assertApk(DEBUG) { applicationId().isEqualTo("com.example.app") }
    app.assertApk(ANDROIDTEST_DEBUG) { applicationId().isEqualTo("com.example.app.test") }
    assertAndroidTestBuildConfigClass(app, "com/example/testNamespace")
  }

  @Test
  fun testCustomNamespaceAndTestNamespace() {
    val build = rule.build {
      androidApplication {
        android {
          namespace = "com.example.namespace"
          testNamespace = "com.example.testNamespace"
        }
        files {
          // Update the R and BuildConfig class namespaces in MyClass.java and MyTestClass.java
          update("src/main/java/com/example/app/MyClass.java")
            .searchAndReplace("R", "com.example.namespace.R")
            .searchAndReplace("com.example.app.BuildConfig", "com.example.namespace.BuildConfig")

          update("src/androidTest/java/com/example/app/test/MyTestClass.java")
            .searchAndReplace("com.example.app.R", "com.example.namespace.R")
            .searchAndReplace("com.example.app.test.R", "com.example.testNamespace.R")
            .searchAndReplace("com.example.app.BuildConfig", "com.example.namespace.BuildConfig")
        }
      }
    }
    val app = build.androidApplication()

    executor().run(":app:assembleDebug", ":app:assembleAndroidTest")

    app.assertApk(DEBUG) { applicationId().isEqualTo("com.example.namespace") }
    app.assertApk(ANDROIDTEST_DEBUG) { applicationId().isEqualTo("com.example.namespace.test") }
    assertAndroidTestBuildConfigClass(app, "com/example/testNamespace")
  }

  @Test
  fun testCustomEverything() {
    val build = rule.build {
      androidApplication {
        android {
          namespace = "com.example.namespace"
          testNamespace = "com.example.testNamespace"
          defaultConfig {
            applicationId = "com.example.applicationId"
            testApplicationId = "com.example.testApplicationId"
          }
        }
        files {
          // Update the R and BuildConfig class namespaces in MyClass.java and MyTestClass.java
          update("src/main/java/com/example/app/MyClass.java")
            .searchAndReplace("R", "com.example.namespace.R")
            .searchAndReplace("com.example.app.BuildConfig", "com.example.namespace.BuildConfig")

          update("src/androidTest/java/com/example/app/test/MyTestClass.java")
            .searchAndReplace("com.example.app.R", "com.example.namespace.R")
            .searchAndReplace("com.example.app.test.R", "com.example.testNamespace.R")
            .searchAndReplace("com.example.app.BuildConfig", "com.example.namespace.BuildConfig")
        }
      }
    }

    val app = build.androidApplication()

    executor().run(":app:assembleDebug", ":app:assembleAndroidTest")

    app.assertApk(DEBUG) { applicationId().isEqualTo("com.example.applicationId") }
    app.assertApk(ANDROIDTEST_DEBUG) { applicationId().isEqualTo("com.example.testApplicationId") }
    assertAndroidTestBuildConfigClass(app, "com/example/testNamespace")
  }

  @Test
  fun testErrorWhenTestNamespaceEqualsNamespace() {
    rule.build {
      androidApplication {
        android {
          namespace = "com.example.app"
          testNamespace = "com.example.app"
        }
      }
    }

    // We don't expect an error if not building a test component
    executor().run(":app:assembleDebug")
    val result = executor().expectFailure().run(":app:assembleAndroidTest")
    ScannerSubject.assertThat(result.stderr)
      .contains("namespace and testNamespace have the same value (\"com.example.app\"), which is not allowed.")
  }

  /** Asserts that the BuildConfig class of the android test component of [app] was generated in the package at [packagePath]. */
  private fun assertAndroidTestBuildConfigClass(app: AndroidApplicationProject, packagePath: String) {
    if (enableBuildConfigAsBytecode) {
      ZipFileSubject.assertThat(
        app.resolve(COMPILE_BUILD_CONFIG_JAR).resolve("debugAndroidTest/generateDebugAndroidTestBuildConfig/BuildConfig.jar")
      ) {
        it.contains("$packagePath/BuildConfig.class")
      }
    } else {
      assertThat(app.resolve(JAVAC).resolve("debugAndroidTest/compileDebugAndroidTestJavaWithJavac/classes/$packagePath/BuildConfig.class"))
        .isFile()
    }
  }

  private fun executor(): GradleTaskExecutor =
    rule.build.executor.with(BooleanOption.ENABLE_BUILD_CONFIG_AS_BYTECODE, enableBuildConfigAsBytecode)
}
