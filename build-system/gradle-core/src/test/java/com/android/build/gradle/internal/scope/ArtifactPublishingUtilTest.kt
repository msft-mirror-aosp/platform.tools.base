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

package com.android.build.gradle.internal.scope

import com.android.build.gradle.internal.publishing.AndroidArtifacts.ArtifactType
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Test

class ArtifactPublishingUtilTest {

  private val project = ProjectBuilder.builder().build()

  @Test
  fun directoryArtifactCoordinatesDoNotQueryTheFile() {
    val configuration = project.configurations.create("elements")
    val file = project.provider<File> { throw AssertionError("The artifact file was queried") }

    publishArtifactToConfiguration(configuration, file, ArtifactType.LINT_MODEL, isDirectory = true)

    val artifact = configuration.outgoing.variants.single().artifacts.single()
    assertThat(artifact.type).isEqualTo(ArtifactType.LINT_MODEL.type)
    assertThat(artifact.name).isEqualTo(ArtifactType.LINT_MODEL.type)
    assertThat(artifact.extension).isEqualTo(ArtifactType.LINT_MODEL.type)
    assertThat(artifact.classifier).isNull()
  }

  @Test
  fun fileArtifactCoordinatesWithKnownExtensionDoNotQueryTheFile() {
    val configuration = project.configurations.create("elements")
    val file = project.provider<File> { throw AssertionError("The artifact file was queried") }

    publishArtifactToConfiguration(configuration, file, ArtifactType.LINT)

    val artifact = configuration.outgoing.variants.single().artifacts.single()
    assertThat(artifact.type).isEqualTo(ArtifactType.LINT.type)
    assertThat(artifact.name).isEqualTo(ArtifactType.LINT.type)
    assertThat(artifact.extension).isEqualTo("jar")
    assertThat(artifact.classifier).isNull()
  }

  @Test
  fun fileArtifactWithUnknownExtensionKeepsDerivedCoordinates() {
    val configuration = project.configurations.create("elements")
    val file = project.provider { File("output.txt") }

    publishArtifactToConfiguration(configuration, file, ArtifactType.NAVIGATION_XML)

    val artifact = configuration.outgoing.variants.single().artifacts.single()
    assertThat(artifact.name).isEqualTo("output")
    assertThat(artifact.extension).isEqualTo("txt")
  }
}
