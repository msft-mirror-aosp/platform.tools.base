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

package com.android.tools.render

import com.android.ide.common.rendering.api.ResourceNamespace
import com.android.ide.common.rendering.api.ResourceValue
import com.android.ide.common.rendering.api.ResourceValueImpl
import com.android.ide.common.resources.AbstractResourceRepository
import com.android.ide.common.resources.ResourceItem
import com.android.ide.common.resources.ResourceVisitor
import com.android.ide.common.resources.SingleNamespaceResourceRepository
import com.android.ide.common.resources.configuration.FolderConfiguration
import com.android.ide.common.util.PathString
import com.android.resources.ResourceType
import com.android.tools.res.FolderResourceRepository
import com.google.common.collect.ArrayListMultimap
import com.google.common.collect.ImmutableListMultimap
import com.google.common.collect.ListMultimap
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StandaloneResourceRepositoryTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  @Test
  fun testGetNamespaces_includesApkNamespaces() {
    val resDir = temporaryFolder.newFolder("res")
    val apkRepo =
      object : AbstractResourceRepository(), SingleNamespaceResourceRepository {
        override fun getNamespace() = ResourceNamespace.ANDROID

        override fun getPackageName(): String? = "android"

        override fun getResourcesInternal(namespace: ResourceNamespace, resourceType: ResourceType): ListMultimap<String, ResourceItem> =
          ImmutableListMultimap.of()

        override fun accept(visitor: ResourceVisitor) = ResourceVisitor.VisitResult.CONTINUE

        override fun getPublicResources(namespace: ResourceNamespace, type: ResourceType): Collection<ResourceItem> = emptyList()
      }
    val repo = StandaloneResourceRepository(listOf(resDir.absolutePath), apkRepo)

    assertEquals(setOf(ResourceNamespace.RES_AUTO, ResourceNamespace.ANDROID), repo.namespaces)
  }

  @Test
  fun testGetResources_folderResourcesTakePrecedenceOverApkResources() {
    val liveResDir = temporaryFolder.newFolder("live_res")
    File(liveResDir, "values")
      .apply { mkdirs() }
      .resolve("strings.xml")
      .writeText(
        """
        <resources>
            <string name="greeting">Live Greeting</string>
            <string name="live_only">Live Only</string>
        </resources>
        """
          .trimIndent()
      )

    val staleApkResDir = temporaryFolder.newFolder("stale_apk_res")
    File(staleApkResDir, "values")
      .apply { mkdirs() }
      .resolve("strings.xml")
      .writeText(
        """
        <resources>
            <string name="greeting">Stale APK Greeting</string>
            <string name="apk_only">APK Only</string>
        </resources>
        """
          .trimIndent()
      )

    val apkRepo = FolderResourceRepository(staleApkResDir)
    val repo = StandaloneResourceRepository(listOf(liveResDir.absolutePath), apkRepo)

    val greetingItems = repo.getResources(ResourceNamespace.RES_AUTO, ResourceType.STRING, "greeting")
    assertEquals(1, greetingItems.size)
    assertEquals("Live Greeting", greetingItems.single().resourceValue?.value)

    val liveOnlyItems = repo.getResources(ResourceNamespace.RES_AUTO, ResourceType.STRING, "live_only")
    assertEquals(1, liveOnlyItems.size)
    assertEquals("Live Only", liveOnlyItems.single().resourceValue?.value)

    val apkOnlyItems = repo.getResources(ResourceNamespace.RES_AUTO, ResourceType.STRING, "apk_only")
    assertEquals(1, apkOnlyItems.size)
    assertEquals("APK Only", apkOnlyItems.single().resourceValue?.value)
  }

  @Test
  fun testGetResources_shadowsPerConfigurationWithoutDroppingOtherQualifiers() {
    val debugResDir = temporaryFolder.newFolder("debug_res")
    File(debugResDir, "layout-land")
      .apply { mkdirs() }
      .resolve("main.xml")
      .writeText("""<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android" android:id="@+id/shared_id" />""")
    File(debugResDir, "values")
      .apply { mkdirs() }
      .resolve("strings.xml")
      .writeText("""<resources><string name="greeting">Debug Default</string></resources>""")

    val mainResDir = temporaryFolder.newFolder("main_res")
    File(mainResDir, "layout")
      .apply { mkdirs() }
      .resolve("main.xml")
      .writeText("""<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android" android:id="@+id/shared_id" />""")
    File(mainResDir, "values")
      .apply { mkdirs() }
      .resolve("strings.xml")
      .writeText("""<resources><string name="greeting">Main Default</string></resources>""")

    val apkResDir = temporaryFolder.newFolder("apk_res")
    File(apkResDir, "values-fr")
      .apply { mkdirs() }
      .resolve("strings.xml")
      .writeText("""<resources><string name="greeting">Bonjour</string></resources>""")

    val repo = StandaloneResourceRepository(listOf(debugResDir.absolutePath, mainResDir.absolutePath), FolderResourceRepository(apkResDir))

    val layouts = repo.getResources(ResourceNamespace.RES_AUTO, ResourceType.LAYOUT, "main")
    assertEquals(2, layouts.size)
    assertEquals(setOf("layout-land", "layout"), layouts.map { it.source.parentFileName }.toSet())

    val greetings = repo.getResources(ResourceNamespace.RES_AUTO, ResourceType.STRING, "greeting")
    assertEquals(2, greetings.size)
    assertEquals(
      mapOf("" to "Debug Default", "fr" to "Bonjour"),
      greetings.associate { it.configuration.qualifierString to it.resourceValue?.value },
    )

    val ids = repo.getResources(ResourceNamespace.RES_AUTO, ResourceType.ID, "shared_id")
    assertEquals(2, ids.size)
  }

  @Test
  fun testGetResources_mergesSameConfigIdsAndStyleablesAcrossFolders() {
    val debugResDir = temporaryFolder.newFolder("merge_debug_res")
    File(debugResDir, "values")
      .apply { mkdirs() }
      .resolve("attrs.xml")
      .writeText(
        """
        <resources>
            <item type="id" name="same_config_id" />
            <declare-styleable name="CustomWidget">
                <attr name="debugAttr" format="string" />
            </declare-styleable>
        </resources>
        """
          .trimIndent()
      )

    val mainResDir = temporaryFolder.newFolder("merge_main_res")
    File(mainResDir, "values")
      .apply { mkdirs() }
      .resolve("attrs.xml")
      .writeText(
        """
        <resources>
            <item type="id" name="same_config_id" />
            <declare-styleable name="CustomWidget">
                <attr name="mainAttr" format="integer" />
            </declare-styleable>
        </resources>
        """
          .trimIndent()
      )

    val emptyApkDir = temporaryFolder.newFolder("merge_apk_res")
    val repo =
      StandaloneResourceRepository(listOf(debugResDir.absolutePath, mainResDir.absolutePath), FolderResourceRepository(emptyApkDir))

    val ids = repo.getResources(ResourceNamespace.RES_AUTO, ResourceType.ID, "same_config_id")
    assertEquals(2, ids.size)

    val styleables = repo.getResources(ResourceNamespace.RES_AUTO, ResourceType.STYLEABLE, "CustomWidget")
    assertEquals(2, styleables.size)
  }

  @Test
  fun testGetResources_shadowsAapt2AutoVersionedApkEntries() {
    val liveResDir = temporaryFolder.newFolder("version_live_res")
    File(liveResDir, "values")
      .apply { mkdirs() }
      .resolve("strings.xml")
      .writeText("""<resources><string name="app_title">Live Unversioned</string></resources>""")
    File(liveResDir, "values-round")
      .apply { mkdirs() }
      .resolve("strings.xml")
      .writeText("""<resources><string name="round_label">Live Round</string></resources>""")
    File(liveResDir, "values-v31")
      .apply { mkdirs() }
      .resolve("strings.xml")
      .writeText("""<resources><string name="v31_only_override">Live V31</string></resources>""")
    File(liveResDir, "values-v36.1")
      .apply { mkdirs() }
      .resolve("strings.xml")
      .writeText("""<resources><string name="v36_1_only_override">Live V36.1</string></resources>""")

    // Unlike FolderResourceRepository (which strips redundant versions like round-v23), ApkResourceRepository parses qualifiers via
    // FolderConfiguration.getConfigForQualifierString without normalization.
    val apkRepo =
      fakeApkStringRepo(
        Triple("app_title", "", "Stale APK Base"),
        Triple("app_title", "v27", "Stale APK Auto-V27"),
        Triple("round_label", "round-v23", "Stale APK Round-V23"),
        Triple("round_label", "notround-v23", "APK NotRound-V23"),
        Triple("v31_only_override", "", "APK Base Fallback"),
        Triple("v31_only_override", "v27", "APK V27 Fallback"),
        Triple("v36_1_only_override", "v36", "APK V36 Fallback"),
        Triple("v36_1_only_override", "v36.1", "Stale APK V36.1"),
        Triple("v36_1_only_override", "v37", "Stale APK V37"),
        Triple("lib_only", "", "Lib Base"),
        Triple("lib_only", "v31", "Lib V31"),
      )

    val repo = StandaloneResourceRepository(listOf(liveResDir.absolutePath), apkRepo)

    val appTitle = repo.getResources(ResourceNamespace.RES_AUTO, ResourceType.STRING, "app_title")
    assertEquals(mapOf("" to "Live Unversioned"), appTitle.associate { it.configuration.qualifierString to it.resourceValue?.value })

    val roundLabel = repo.getResources(ResourceNamespace.RES_AUTO, ResourceType.STRING, "round_label")
    assertEquals(
      mapOf("round" to "Live Round", "notround-v23" to "APK NotRound-V23"),
      roundLabel.associate { it.configuration.qualifierString to it.resourceValue?.value },
    )

    val v31Override = repo.getResources(ResourceNamespace.RES_AUTO, ResourceType.STRING, "v31_only_override")
    assertEquals(
      mapOf("v31" to "Live V31", "" to "APK Base Fallback", "v27" to "APK V27 Fallback"),
      v31Override.associate { it.configuration.qualifierString to it.resourceValue?.value },
    )

    val v361Override = repo.getResources(ResourceNamespace.RES_AUTO, ResourceType.STRING, "v36_1_only_override")
    assertEquals(
      mapOf("v36.1" to "Live V36.1", "v36" to "APK V36 Fallback"),
      v361Override.associate { it.configuration.qualifierString to it.resourceValue?.value },
    )

    val libOnly = repo.getResources(ResourceNamespace.RES_AUTO, ResourceType.STRING, "lib_only")
    assertEquals(
      mapOf("" to "Lib Base", "v31" to "Lib V31"),
      libOnly.associate { it.configuration.qualifierString to it.resourceValue?.value },
    )
  }

  private fun fakeApkStringRepo(vararg entries: Triple<String, String, String>) =
    object : AbstractResourceRepository(), SingleNamespaceResourceRepository {
      private val items: ListMultimap<String, ResourceItem> =
        ArrayListMultimap.create<String, ResourceItem>().apply {
          for ((name, qualifier, value) in entries) {
            val config = requireNotNull(FolderConfiguration.getConfigForQualifierString(qualifier))
            val resValue = ResourceValueImpl(ResourceNamespace.RES_AUTO, ResourceType.STRING, name, value)
            put(
              name,
              object : ResourceItem {
                override fun getConfiguration(): FolderConfiguration = config

                override fun getName(): String = name

                override fun getType(): ResourceType = ResourceType.STRING

                override fun getNamespace(): ResourceNamespace = ResourceNamespace.RES_AUTO

                override fun getLibraryName(): String? = null

                override fun getResourceValue(): ResourceValue = resValue

                override fun getSource(): PathString? = null

                override fun isFileBased(): Boolean = false
              },
            )
          }
        }

      override fun getNamespace() = ResourceNamespace.RES_AUTO

      override fun getPackageName(): String? = null

      override fun getResourcesInternal(namespace: ResourceNamespace, resourceType: ResourceType): ListMultimap<String, ResourceItem> =
        if (namespace == ResourceNamespace.RES_AUTO && resourceType == ResourceType.STRING) items else ImmutableListMultimap.of()

      override fun accept(visitor: ResourceVisitor) = ResourceVisitor.VisitResult.CONTINUE

      override fun getPublicResources(namespace: ResourceNamespace, type: ResourceType): Collection<ResourceItem> = emptyList()
    }
}
