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

package com.android.build.gradle.internal.test.tasks

import com.android.build.gradle.internal.coverage.JacocoConfigurations
import com.android.build.gradle.internal.tasks.factory.TaskFactoryImpl
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlin.test.assertFailsWith
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CollectJacocoClasspathTaskTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private lateinit var project: Project
  private lateinit var task: TestableCollectJacocoClasspathTask
  private lateinit var outputDir: File

  abstract class TestableCollectJacocoClasspathTask : CollectJacocoClasspathTask() {
    fun runTaskAction() {
      doTaskAction()
    }
  }

  @Before
  fun setUp() {
    project = ProjectBuilder.builder().withProjectDir(temporaryFolder.newFolder("project")).build()
    task = project.tasks.register("collectJacocoAntClasspath0_8_16", TestableCollectJacocoClasspathTask::class.java).get()
    outputDir = temporaryFolder.newFolder("output")
    task.outputDir.set(outputDir)
  }

  @Test
  fun doTaskAction_writesVersionFileAndStagesJars() {
    val jar1 = temporaryFolder.newFile("org.jacoco.ant-0.8.16.jar").apply { writeText("ant") }
    val jar2 = temporaryFolder.newFile("org.jacoco.core-0.8.16.jar").apply { writeText("core") }
    task.jacocoVersion.set("0.8.16")
    task.jacocoAntClasspath.from(jar1, jar2)

    task.runTaskAction()

    val parsed = CollectJacocoClasspathTask.readClasspathDirectory(outputDir)
    assertThat(parsed).isNotNull()
    assertThat(parsed!!.first).isEqualTo("0.8.16")
    assertThat(parsed.second.map { it.name }).containsExactly("org.jacoco.ant-0.8.16.jar", "org.jacoco.core-0.8.16.jar").inOrder()
  }

  @Test
  fun doTaskAction_disambiguatesDuplicateJarNames() {
    val dirA = temporaryFolder.newFolder("a")
    val dirB = temporaryFolder.newFolder("b")
    val jarA = File(dirA, "shared.jar").apply { writeText("a") }
    val jarB = File(dirB, "shared.jar").apply { writeText("b") }
    task.jacocoVersion.set("0.8.14")
    task.jacocoAntClasspath.from(jarA, jarB)

    task.runTaskAction()

    val parsed = CollectJacocoClasspathTask.readClasspathDirectory(outputDir)!!
    assertThat(parsed.first).isEqualTo("0.8.14")
    assertThat(parsed.second.map { it.name }).containsExactly("shared.jar", "shared_1.jar")
  }

  @Test
  fun readClasspathDirectory_returnsNullWhenVersionFileMissing() {
    assertThat(CollectJacocoClasspathTask.readClasspathDirectory(temporaryFolder.newFolder("empty"))).isNull()
  }

  @Test
  fun registerOrGet_returnsSameTaskPerVersionAndDistinctPerDifferentVersion() {
    val taskFactory = TaskFactoryImpl(project.tasks)
    val first = CollectJacocoClasspathTask.registerOrGet(project, taskFactory, "0.8.14")
    val second = CollectJacocoClasspathTask.registerOrGet(project, taskFactory, "0.8.14")
    val other = CollectJacocoClasspathTask.registerOrGet(project, taskFactory, "0.8.15")

    assertThat(first.name).isEqualTo("collectJacocoAntClasspath0_8_14")
    assertThat(second.name).isEqualTo(first.name)
    assertThat(other.name).isEqualTo("collectJacocoAntClasspath0_8_15")
  }

  @Test
  fun sanitizeVersion_isCollisionFreeAndRejectsBlank() {
    assertThat(JacocoConfigurations.sanitizeVersion("0.8.16")).isEqualTo("0_8_16")
    assertThat(JacocoConfigurations.sanitizeVersion("0.8.16-a")).isNotEqualTo(JacocoConfigurations.sanitizeVersion("0.8.16.a"))
    assertFailsWith<IllegalArgumentException> { JacocoConfigurations.sanitizeVersion("   ") }
  }

  @Test
  fun doTaskAction_disambiguatesExtensionlessFilesDeterministically() {
    val dirA = temporaryFolder.newFolder("extA")
    val dirB = temporaryFolder.newFolder("extB")
    val fileA = File(dirA, "marker").apply { writeText("fromA") }
    val fileB = File(dirB, "marker").apply { writeText("fromB") }
    task.jacocoVersion.set("0.8.16")
    task.jacocoAntClasspath.from(fileB, fileA)

    task.runTaskAction()

    assertThat(outputDir.resolve("marker").readText()).isEqualTo("fromA")
    assertThat(outputDir.resolve("marker_1").readText()).isEqualTo("fromB")
  }
}
