/*
 * Copyright (C) 2024 The Android Open Source Project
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
package com.android.build.api.variant.impl

import com.android.build.gradle.internal.scope.ProjectInfo
import com.android.build.gradle.internal.services.VariantServices
import com.google.common.truth.Truth
import kotlin.test.fail
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Provider
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito
import org.mockito.junit.MockitoJUnit
import org.mockito.junit.MockitoRule
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

class FlatSourceDirectoriesImplTest {

  @get:Rule val rule: MockitoRule = MockitoJUnit.rule().strictness(Strictness.STRICT_STUBS)

  @get:Rule val temporaryFolder = TemporaryFolder()

  private val variantServices: VariantServices = mock()

  @Test
  fun testAddingGeneratedEntryUsingStaticMethod() {
    val projectInfo: ProjectInfo = mock()
    Mockito.`when`(variantServices.projectInfo).thenReturn(projectInfo)
    Mockito.`when`(variantServices.newListPropertyForInternalUse(Directory::class.java))
      .thenReturn(Mockito.mock(ListProperty::class.java) as ListProperty<Directory>)
    Mockito.`when`(variantServices.directoryProperty()).thenReturn(Mockito.mock(DirectoryProperty::class.java) as DirectoryProperty)
    val testTarget = FlatSourceDirectoriesImpl("_for_test", variantServices, null)

    try {
      @Suppress("UNCHECKED_CAST")
      testTarget.addStaticSource(TaskProviderBasedDirectoryEntryImpl("Generated", mock<Provider<Directory>>(), isGenerated = true))
    } catch (e: IllegalArgumentException) {
      Truth.assertThat(e.message).contains("The task Generated is generating code and should not be added as a Static source")
      return
    }
    fail("Expected Exception not generated")
  }

  @Test
  fun testGetStaticSourceDirectoriesIsLazyAndFiltersGenerated() {
    val project = ProjectBuilder.builder().withProjectDir(temporaryFolder.newFolder()).build()
    val projectInfo: ProjectInfo = mock()
    whenever(variantServices.projectInfo).thenReturn(projectInfo)
    whenever(projectInfo.projectDirectory).thenReturn(project.layout.projectDirectory)
    whenever(variantServices.newListPropertyForInternalUse(DirectoryEntry::class.java)).thenAnswer {
      project.objects.listProperty(DirectoryEntry::class.java)
    }
    whenever(variantServices.newListPropertyForInternalUse(Directory::class.java)).thenAnswer {
      project.objects.listProperty(Directory::class.java)
    }

    val testTarget = FlatSourceDirectoriesImpl("_for_test", variantServices, null)
    val dir1 = temporaryFolder.newFolder("dir1")
    val dir2 = temporaryFolder.newFolder("dir2")
    val generatedDir = temporaryFolder.newFolder("generated")

    testTarget.addStaticSource(FileBasedDirectoryEntryImpl("dir1", dir1))
    testTarget.addSource(
      TaskProviderBasedDirectoryEntryImpl(
        "generated",
        project.provider { project.layout.projectDirectory.dir(generatedDir.absolutePath) },
        isGenerated = true,
      )
    )

    // Obtain the lazy provider BEFORE adding dir2.
    val staticDirsProvider = testTarget.getStaticSourceDirectories()

    testTarget.addStaticSource(FileBasedDirectoryEntryImpl("dir2", dir2))

    // Both initial and repeated evaluations should include dir1 and dir2 in order, without generatedDir.
    Truth.assertThat(staticDirsProvider.get().map { it.asFile }).containsExactly(dir1, dir2).inOrder()
    Truth.assertThat(staticDirsProvider.get().map { it.asFile }).containsExactly(dir1, dir2).inOrder()
  }
}
