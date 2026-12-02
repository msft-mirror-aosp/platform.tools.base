/*
 * Copyright (C) 2023 The Android Open Source Project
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

package com.android.build.gradle.integration.dexing

import com.android.build.gradle.integration.common.fixture.BaseGradleExecutor
import com.android.build.gradle.integration.common.fixture.project.GradleRule
import com.android.build.gradle.integration.common.fixture.project.builder.GradleBuildDefinition
import com.android.build.gradle.options.IntegerOption
import com.android.testutils.MavenRepoGenerator
import com.android.testutils.TestClassesGenerator
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CacheableDexingTransformTest {

  @get:Rule val buildCacheDir = TemporaryFolder()

  @get:Rule
  val rule1 =
    GradleRule.configure()
      .withMavenRepository { library(MavenRepoGenerator.Library(LIB_COORDINATE, createLibJarBytes())) }
      .from(folderName = "projectCopy1") { createProject() }

  @get:Rule val rule2 = GradleRule.from(folderName = "projectCopy2") { createProject() }

  private fun GradleBuildDefinition.createProject() {
    androidApplication {
      android { defaultConfig.minSdk = 24 }
      dependencies { implementation(project(":lib")) }
    }
    androidLibrary {
      files.add(
        "src/main/java/com/example/lib/JavaClassWithNestedClass.java",
        // language=java
        """
        package com.example.lib;
        public class JavaClassWithNestedClass {
            public class NestedClass {
                // This line will be changed later
            }
        }
        """
          .trimIndent(),
      )
    }
  }

  @Test
  fun `Bug 266599585 - test incremental build after cache hit`() {
    val build1 = rule1.build {
      // this must be done here, otherwise the temporary folder has not been prepared
      settings { enableLocalCache(buildCacheDir.root.toPath()) }
    }
    build1.executor.withArgument("--build-cache").run(":app:mergeLibDexDebug").apply {
      assertTask(":app:mergeLibDexDebug").didWork()
      assertOutputContains("Running dexing transform non-incrementally")
    }

    // Building the same project from a different location should get a cache hit
    val build2 = rule2.build {
      // this must be done here, otherwise the temporary folder has not been prepared
      settings { enableLocalCache(buildCacheDir.root.toPath()) }
    }
    val result2 =
      build2.executor.withArgument("--build-cache").run(":app:mergeLibDexDebug").apply {
        assertTask(":app:mergeLibDexDebug").wasFromCache()
        assertOutputDoesNotContain("Running dexing transform")
      }

    // Make a change to a nested class (regression test for bug 266599585)
    build2
      .androidLibrary()
      .files
      .update("src/main/java/com/example/lib/JavaClassWithNestedClass.java")
      .searchAndReplace("// This line will be changed later", "public void newMethodInNestedClass() { }")

    // The next build after cache hit should be incremental
    build2.executor.withArgument("--build-cache").run(":app:mergeLibDexDebug").apply {
      assertTask(":app:mergeLibDexDebug").didWork()
      assertOutputContains("Running dexing transform incrementally")
    }
  }

  @Test
  fun testDexingTransformUsesSharedThreadPoolWithIsolatedProjectsAndTransformCache() {
    val build1 = rule1.build {
      androidApplication { dependencies { implementation(LIB_COORDINATE) } }
    }
    build1.androidApplication().files.update("build.gradle") {
      append(
        """

        tasks.register("checkThreadPoolRegistered") {
            def serviceName = com.android.build.gradle.internal.services.BuildServicesKt.getBuildServiceName(
                com.android.build.gradle.internal.services.R8D8ThreadPoolBuildService.class
            )
            def registered = gradle.sharedServices.registrations.findByName(serviceName) != null
            doLast { println("r8D8ThreadPoolRegistered=" + registered) }
        }
        """
          .trimIndent()
      )
    }

    // Standalone task with no R8/D8 task realized must still see R8D8ThreadPoolBuildService registered.
    build1.executor
      .withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.PROJECT_ISOLATION)
      .run(":app:checkThreadPoolRegistered")
      .apply { assertOutputContains("r8D8ThreadPoolRegistered=true") }

    // Cold run on an external jar with Isolated Projects + Configuration Cache.
    // With CC, Gradle executes from the deserialized graph on run 1, so seeing the log line proves
    // the build service survives CC/IP serialization and reaches BaseDexingTransform at runtime.
    build1.executor
      .withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.PROJECT_ISOLATION)
      .with(IntegerOption.R8_THREAD_POOL_SIZE, 2)
      .run(":app:mergeExtDexDebug")
      .apply {
        assertTask(":app:mergeExtDexDebug").didWork()
        assertOutputContains("Running dexing transform non-incrementally")
        assertOutputContains("on the shared R8/D8 thread pool")
      }

    // Re-running with the same inputs reuses the Configuration Cache entry cleanly.
    build1.executor
      .withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.PROJECT_ISOLATION)
      .with(IntegerOption.R8_THREAD_POOL_SIZE, 2)
      .run(":app:mergeExtDexDebug")
      .apply { assertOutputContains("Configuration cache entry reused.") }

    // Cleaning and re-running :app:mergeExtDexDebug (without build cache) with a different
    // android.r8.threadPoolSize forces Gradle to resolve the transform outputs from the
    // Gradle User Home transform workspace. Not re-running DexingTransform proves that the
    // @Internal r8D8ThreadPoolBuildService property is not part of the transform cache key.
    build1.executor
      .withConfigurationCaching(BaseGradleExecutor.ConfigurationCaching.PROJECT_ISOLATION)
      .with(IntegerOption.R8_THREAD_POOL_SIZE, 4)
      .run(":app:clean", ":app:mergeExtDexDebug")
      .apply {
        assertTask(":app:mergeExtDexDebug").didWork()
        assertOutputDoesNotContain("Running dexing transform")
        assertOutputDoesNotContain("on the shared R8/D8 thread pool")
      }
  }

  companion object {
    private const val LIB_COORDINATE = "com.example:lib:1.0"

    private fun createLibJarBytes(): ByteArray {
      val out = ByteArrayOutputStream()
      ZipOutputStream(out).use { zip ->
        zip.putNextEntry(ZipEntry("test/Lib.class"))
        zip.write(TestClassesGenerator.classWithEmptyMethods("Lib", "run:()V"))
        zip.closeEntry()
      }
      return out.toByteArray()
    }
  }
}
