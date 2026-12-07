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

package com.android.build.gradle.internal.lint

import com.android.build.api.variant.InternalSources
import com.android.build.api.variant.impl.DirectoryEntries
import com.android.build.api.variant.impl.DirectoryEntry
import com.android.build.api.variant.impl.FileBasedDirectoryEntryImpl
import com.android.build.api.variant.impl.KotlinMultiplatformFlatSourceDirectoriesImpl
import com.android.build.api.variant.impl.LayeredSourceDirectoriesImpl
import com.android.build.api.variant.impl.ProviderBasedDirectoryEntryImpl
import com.android.build.api.variant.impl.TaskProviderBasedDirectoryEntryImpl
import com.android.build.gradle.internal.scope.ProjectInfo
import com.android.build.gradle.internal.services.VariantServices
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * Tests that [SourceProviderInput] resolves source directories lazily, so that lint tasks configured at different times observe the same
 * source directory list (see b/508053779).
 */
class SourceProviderInputTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private lateinit var project: Project
  private val variantServices: VariantServices = mock()
  private val sources: InternalSources = mock()

  @Before
  fun setUp() {
    project = ProjectBuilder.builder().withProjectDir(temporaryFolder.newFolder("project")).build()
    val projectInfo: ProjectInfo = mock()
    whenever(variantServices.projectInfo).thenReturn(projectInfo)
    whenever(projectInfo.projectDirectory).thenReturn(project.layout.projectDirectory)
    whenever(variantServices.newListPropertyForInternalUse(DirectoryEntry::class.java)).thenAnswer {
      project.objects.listProperty(DirectoryEntry::class.java)
    }
    whenever(variantServices.newListPropertyForInternalUse(DirectoryEntries::class.java)).thenAnswer {
      project.objects.listProperty(DirectoryEntries::class.java)
    }
    whenever(variantServices.newListPropertyForInternalUse(Directory::class.java)).thenAnswer {
      project.objects.listProperty(Directory::class.java)
    }
    whenever(variantServices.newListPropertyForInternalUse(Collection::class.java)).thenAnswer {
      project.objects.listProperty(Collection::class.java)
    }
    whenever(sources.manifestFile).thenReturn(File(project.projectDir, "src/main/AndroidManifest.xml"))
    whenever(sources.manifestOverlayFiles).thenReturn(project.provider { emptyList() })
  }

  @Test
  fun `kmp source directories added after initialize are included, in order`() {
    val main = File(project.projectDir, "src/androidMain/kotlin")
    val common = File(project.projectDir, "src/commonMain/kotlin")
    val extra = File(project.projectDir, "src/extra/kotlin")
    val generated = File(project.projectDir, "build/generated/kotlin")

    // Mimics KMP, where kotlin source directories are backed by a lazy provider over the compilation's source sets, which may still change
    // after a lint task has been configured.
    val kmpSourceDirectories = mutableListOf<File>(common)
    val kotlin = KotlinMultiplatformFlatSourceDirectoriesImpl("kotlin", variantServices, null)
    kotlin.addStaticSource(FileBasedDirectoryEntryImpl("main", main))
    @Suppress("DEPRECATION")
    kotlin.addStaticSources(
      project.provider {
        listOf(
          ProviderBasedDirectoryEntryImpl(
            name = "kmp",
            elements = project.provider { kmpSourceDirectories.map { project.layout.projectDirectory.dir(it.absolutePath) } },
            filter = null,
            isGenerated = false,
          )
        )
      }
    )
    kotlin.addSource(
      TaskProviderBasedDirectoryEntryImpl("generated", project.provider { project.layout.projectDirectory.dir(generated.absolutePath) })
    )
    whenever(sources.kotlin).thenReturn(kotlin)

    val analysisInput = newSourceProviderInput().initialize(sources, LintMode.ANALYSIS)
    val modelInput = newSourceProviderInput().initialize(sources, LintMode.MODEL_WRITING)

    kmpSourceDirectories.add(extra)

    assertThat(analysisInput.javaDirectories.files.toList()).containsExactly(main, common, extra).inOrder()
    assertThat(analysisInput.javaDirectoryInputs.get().map { it.directory }).containsExactly(main, common, extra).inOrder()
    assertThat(modelInput.javaDirectories.files.toList()).containsExactly(main, common, extra).inOrder()
    assertThat(modelInput.javaDirectoryPaths.get()).containsExactly(main.path, common.path, extra.path).inOrder()
  }

  @Test
  fun `layered source directories added after initialize are included, in order`() {
    val res1 = File(project.projectDir, "src/main/res")
    val res2 = File(project.projectDir, "src/debug/res")
    val generated = File(project.projectDir, "build/generated/res")

    val res = LayeredSourceDirectoriesImpl("res", variantServices, null)
    res.addStaticSources(DirectoryEntries("main", mutableListOf(FileBasedDirectoryEntryImpl("main", res1))))
    res.addSource(
      TaskProviderBasedDirectoryEntryImpl("generated", project.provider { project.layout.projectDirectory.dir(generated.absolutePath) })
    )
    whenever(sources.res).thenReturn(res)

    val input = newSourceProviderInput().initialize(sources, LintMode.MODEL_WRITING)

    res.addStaticSources(DirectoryEntries("debug", mutableListOf(FileBasedDirectoryEntryImpl("debug", res2))))

    assertThat(input.resDirectories.files.toList()).containsExactly(res1, res2).inOrder()
    assertThat(input.resDirectoryPaths.get()).containsExactly(res1.path, res2.path).inOrder()
  }

  private fun newSourceProviderInput(): SourceProviderInput = project.objects.newInstance(SourceProviderInput::class.java)
}
