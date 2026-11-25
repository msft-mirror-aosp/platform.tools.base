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

package com.android.tools.render

import com.android.tools.rendering.classloading.ClassTransform
import com.android.tools.rendering.classloading.ModuleClassLoader
import com.android.tools.rendering.classloading.ModuleClassLoaderDiagnosticsRead
import com.android.tools.rendering.classloading.NopModuleClassLoadedDiagnostics
import com.android.tools.rendering.classloading.loaders.MultiLoader
import com.android.tools.rendering.classloading.loaders.RecyclerViewAdapterLoader
import java.net.URL
import java.util.Enumeration
import java.util.concurrent.ConcurrentHashMap

/** Default implementation of [ModuleClassLoader] for standalone rendering. */
class DefaultModuleClassLoader private constructor(parent: ClassLoader?, private val loader: DefaultLoader) :
  ModuleClassLoader(parent, MultiLoader(loader, RecyclerViewAdapterLoader())) {
  internal constructor(
    warmDepsParent: WarmDepsClassLoader,
    projectClassPath: List<String>,
    classesTrackerKey: String? = null,
    transformedClassCache: TransformedClassCache? = null,
  ) : this(warmDepsParent, DefaultLoader(warmDepsParent, projectClassPath, classesTrackerKey, transformedClassCache))

  constructor(
    parent: ClassLoader?,
    classPath: List<String>,
    projectClassPath: List<String>,
  ) : this(parent, DefaultLoader(parent, classPath, projectClassPath))

  override fun getResource(name: String): URL? {
    return loader.getResource(name) ?: super.getResource(name)
  }

  override fun getResources(name: String): Enumeration<URL> {
    val localRes = loader.getResources(name).toList()
    val parentRes = super.getResources(name).toList()
    return java.util.Collections.enumeration((localRes + parentRes).distinctBy { it.toString() })
  }

  private val loadedClasses: MutableSet<String> = ConcurrentHashMap.newKeySet()
  override val stats: ModuleClassLoaderDiagnosticsRead = NopModuleClassLoadedDiagnostics
  override val isUserCodeUpToDate: Boolean = true

  override fun hasLoadedClass(fqcn: String): Boolean =
    loadedClasses.contains(fqcn) || (parent as? WarmDepsClassLoader)?.hasLoadedOnDiskClass(fqcn) == true

  internal fun hasLoadedOwnClass(fqcn: String): Boolean = loadedClasses.contains(fqcn)

  override val projectLoadedClasses: Set<String> = emptySet()
  override val nonProjectLoadedClasses: Set<String>
    get() = loadedClasses

  override val projectClassesTransform: ClassTransform = ClassTransform.identity
  override val nonProjectClassesTransform: ClassTransform = ClassTransform.identity

  @Volatile private var _isDisposed: Boolean = false
  override val isDisposed: Boolean
    get() = _isDisposed

  override fun dispose() {
    _isDisposed = true
    loader.close()
  }

  override fun isCompatibleParentClassLoader(parent: ClassLoader?): Boolean = true

  override fun areDependenciesUpToDate(): Boolean = true

  override fun onAfterLoadClass(fqcn: String, loaded: Boolean, durationNs: Long) {
    if (loaded) {
      loadedClasses.add(fqcn)
    }
  }

  val classesToPaths: Map<String, String>
    get() = loader.classesToPaths

  /** Whether library R-class fields loaded by this class loader have already been assigned resource IDs. */
  @Volatile var rClassesInitialized: Boolean = false
}
