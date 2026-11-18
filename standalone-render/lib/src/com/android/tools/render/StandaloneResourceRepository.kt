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
import com.android.ide.common.resources.AbstractResourceRepository
import com.android.ide.common.resources.ResourceItem
import com.android.ide.common.resources.ResourceVisitor
import com.android.ide.common.resources.configuration.FolderConfiguration
import com.android.resources.ResourceType
import com.android.sdklib.AndroidApiLevel
import com.android.tools.res.CacheableResourceRepository
import com.android.tools.res.FolderResourceRepository
import com.google.common.collect.ArrayListMultimap
import com.google.common.collect.ListMultimap
import java.io.File

class StandaloneResourceRepository(
  private val resourceDirs: List<String>,
  private val apkResourcesRepo: com.android.ide.common.resources.ResourceRepository,
) : AbstractResourceRepository(), CacheableResourceRepository {

  private val folders: List<com.android.ide.common.resources.ResourceRepository> = resourceDirs.map { FolderResourceRepository(File(it)) }
  private val children = folders + listOf(apkResourcesRepo)

  override val modificationCount: Long
    get() = children.sumOf { if (it is CacheableResourceRepository) it.modificationCount else 0L }

  override fun getNamespaces(): Set<ResourceNamespace> {
    return children.flatMapTo(mutableSetOf()) { it.namespaces }
  }

  /**
   * Returns resources for the given namespace and type.
   *
   * Shadowing behavior: children are searched in order ([folders] followed by [apkResourcesRepo]). For each `(name, configuration)` pair,
   * the first child containing a matching item wins (except [ResourceType.ID] and [ResourceType.STYLEABLE], which merge across sources), so
   * live XML edits and variant overrides in [folders] shadow stale entries in [apkResourcesRepo] without dropping non-overridden qualifier
   * variants (such as `layout-land` or `values-night`) from lower-priority folders or [apkResourcesRepo].
   *
   * For [apkResourcesRepo] specifically, AAPT2 auto-versioning (`StyleVersioner` / `XmlVersioner`) and implicit qualifier versions (e.g.
   * `round-v23`, `highdr-v26`) can synthesize `-v<N>` APK entries absent from raw [folders]. Any [apkResourcesRepo] entry with a
   * `VersionQualifier` whose non-version qualifiers match a [folders] entry of the same name at an equal or lower API level (including
   * unversioned) is therefore also shadowed so stale APK copies cannot outrank raw XML in [folders]. (Trade-off: if an app folder overrides
   * a library resource at an unversioned or lower-API config, any library-only higher `-v<N>` variant of that same base config is also
   * shadowed, matching the prior key-level shadowing behavior.)
   */
  override fun getResourcesInternal(namespace: ResourceNamespace, resourceType: ResourceType): ListMultimap<String, ResourceItem> {
    val result = ArrayListMultimap.create<String, ResourceItem>()
    val mergeSameConfig = resourceType == ResourceType.STYLEABLE || resourceType == ResourceType.ID
    if (mergeSameConfig) {
      for (child in children) {
        if (namespace in child.namespaces) {
          val map = child.getResources(namespace, resourceType)
          for (key in map.keySet()) {
            result.putAll(key, map.get(key))
          }
        }
      }
      return result
    }

    val seenConfigsByKey = mutableMapOf<String, MutableSet<FolderConfiguration>>()
    val folderMinVersionByKey = mutableMapOf<String, MutableMap<FolderConfiguration, AndroidApiLevel>>()
    for (folder in folders) {
      if (namespace !in folder.namespaces) continue
      val map = folder.getResources(namespace, resourceType)
      for (key in map.keySet()) {
        val seenConfigs = seenConfigsByKey.computeIfAbsent(key) { mutableSetOf() }
        val minVersionByBase = folderMinVersionByKey.computeIfAbsent(key) { mutableMapOf() }
        val existing = result.get(key)
        for (item in map.get(key)) {
          val config = item.configuration
          if (seenConfigs.add(config)) {
            existing.add(item)
            val baseConfig = withoutVersion(config)
            val apiLevel = config.versionQualifier?.androidApiLevel ?: UNVERSIONED_API_LEVEL
            minVersionByBase.merge(baseConfig, apiLevel) { a, b -> minOf(a, b) }
          }
        }
      }
    }

    if (namespace in apkResourcesRepo.namespaces) {
      val map = apkResourcesRepo.getResources(namespace, resourceType)
      for (key in map.keySet()) {
        val seenConfigs = seenConfigsByKey[key]
        val minVersionByBase = folderMinVersionByKey[key]
        val existing = result.get(key)
        for (item in map.get(key)) {
          val config = item.configuration
          if (seenConfigs != null && config in seenConfigs) continue
          val apkApiLevel = config.versionQualifier?.androidApiLevel
          if (apkApiLevel != null && minVersionByBase != null) {
            val minFolderVersion = minVersionByBase[withoutVersion(config)]
            if (minFolderVersion != null && minFolderVersion <= apkApiLevel) continue
          }
          existing.add(item)
        }
      }
    }
    return result
  }

  private fun withoutVersion(config: FolderConfiguration): FolderConfiguration =
    if (config.versionQualifier == null) config else FolderConfiguration.copyOf(config).apply { versionQualifier = null }

  override fun accept(visitor: ResourceVisitor): ResourceVisitor.VisitResult {
    for (child in children) {
      if (child.accept(visitor) == ResourceVisitor.VisitResult.ABORT) {
        return ResourceVisitor.VisitResult.ABORT
      }
    }
    return ResourceVisitor.VisitResult.CONTINUE
  }

  override fun getPublicResources(namespace: ResourceNamespace, type: ResourceType): Collection<ResourceItem> {
    val result = mutableListOf<ResourceItem>()
    children.forEach { if (namespace in it.namespaces) result.addAll(it.getPublicResources(namespace, type)) }
    return result
  }

  override fun getLeafResourceRepositories(): Collection<com.android.ide.common.resources.SingleNamespaceResourceRepository> {
    return children.flatMapTo(mutableListOf()) { it.leafResourceRepositories }
  }

  private companion object {
    val UNVERSIONED_API_LEVEL = AndroidApiLevel(0)
  }
}
