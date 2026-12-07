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

package com.android.tools.screenshot.blame

import com.android.tools.render.common.ComponentBounds
import com.android.tools.render.common.ComponentSourceLocation
import com.android.tools.render.common.ComponentTreeNode
import com.android.tools.render.common.PreviewComponentTree
import com.android.tools.screenshot.PreviewScreenshotTestEngineInput.RendererInput
import java.io.File
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.absoluteValue

/** Classification tier for a Composable node's [ComponentSourceLocation]. */
internal enum class AttributionTier {
  /** Current module or `@Preview` package. */
  USER_PROJECT,

  /** Local sibling project module on the test classpath (external Maven/Gradle cache dependencies are excluded as external/framework). */
  NON_FRAMEWORK,

  /** Compose / Material / Android / JDK framework or external dependency internals, or missing source information. */
  FRAMEWORK_OR_UNKNOWN,
}

/** Resolved developer-facing Composable identity carried from the owning user node down to its framework children. */
internal data class ResolvedCulprit(
  val name: String,
  val fileName: String?,
  val lineNumber: Int?,
  val tier: AttributionTier,
  val depth: Int,
  val bounds: ComponentBounds,
) {
  fun formatLabel(): String {
    val file = fileName?.takeIf { it.isNotBlank() } ?: return name
    return if (lineNumber != null && lineNumber > 0) {
      "$name ($file:$lineNumber)"
    } else {
      "$name ($file)"
    }
  }
}

/** A [ComponentTreeNode] annotated with its depth and effective [ResolvedCulprit]. */
internal data class AnnotatedComponentNode(
  val node: ComponentTreeNode,
  val depth: Int,
  val culprit: ResolvedCulprit,
)

/**
 * Index of Compose package name hashes built lazily from classpath directory and `.jar` entry paths (no bytecode parsing).
 *
 * Scoped to a single [com.android.tools.screenshot.PreviewScreenshotExecutionContext] so it is never pinned in a static singleton.
 */
internal class ClasspathPackageIndex(
  val projectPackageHashes: Set<Int>,
  val nonFrameworkPackageHashes: Set<Int>,
) {
  companion object {
    val EMPTY = ClasspathPackageIndex(emptySet(), emptySet())

    private val FRAMEWORK_PACKAGE_PREFIXES =
      listOf(
        "androidx",
        "com.google.android.material",
        "org.jetbrains.compose",
        "kotlin",
        "kotlinx",
        "java",
        "javax",
        "android",
      )

    /** Builds an index from the active [RendererInput] classpaths. */
    fun fromRendererInput(): ClasspathPackageIndex {
      val projectEntries = RendererInput.mainProjectClassPath + RendererInput.screenshotProjectClassPath
      val allEntries = RendererInput.mainAllClassPath + RendererInput.screenshotAllClassPath
      return fromClasspath(projectEntries, allEntries)
    }

    /** Builds an index by scanning directory paths and `.jar` ZIP central directories only (deduplicating repeated classpath entries). */
    fun fromClasspath(projectEntries: List<File>, allEntries: List<File>): ClasspathPackageIndex {
      val seenProject = HashSet<String>()
      val projectHashes = HashSet<Int>()
      for (entry in projectEntries) {
        val key = normalizedEntryKey(entry)
        if (seenProject.add(key)) {
          scanEntry(entry, excludeFramework = false, out = projectHashes)
        }
      }

      // Skip entries already scanned as projectEntries (classify checks projectPackageHashes first),
      // skip external Maven/Gradle dependency cache entries so third-party libraries do not shadow
      // user call sites, and deduplicate overlapping mainAllClassPath / screenshotAllClassPath JARs.
      val seenAll = HashSet<String>(seenProject)
      val nonFrameworkHashes = HashSet<Int>()
      for (entry in allEntries) {
        if (isExternalDependencyCache(entry)) continue
        val key = normalizedEntryKey(entry)
        if (seenAll.add(key)) {
          scanEntry(entry, excludeFramework = true, out = nonFrameworkHashes)
        }
      }

      return ClasspathPackageIndex(projectHashes, nonFrameworkHashes)
    }

    /**
     * Returns `true` when [entry] points inside a Gradle, Maven, or Ivy external dependency cache so third-party UI libraries (such as
     * Coil, Lottie, or Maps Compose) classify as [AttributionTier.FRAMEWORK_OR_UNKNOWN] rather than shadowing user call sites.
     */
    internal fun isExternalDependencyCache(entry: File): Boolean {
      val segments = normalizedLowercaseSegments(entry)
      for (i in 0 until segments.size - 1) {
        val current = segments[i]
        val next = segments[i + 1]
        when {
          current == ".gradle" && next == "caches" -> return true
          current == "caches" && next == "modules-2" -> return true
          current == "caches" && isVersionedTransformsSegment(next) -> return true
          current == "caches" &&
            i + 2 < segments.size &&
            next.firstOrNull()?.let { it in '0'..'9' } == true &&
            segments[i + 2] == "transforms" -> return true
          current == ".m2" && next == "repository" -> return true
          current == ".ivy2" && next == "cache" -> return true
        }
      }
      return false
    }

    private fun normalizedLowercaseSegments(entry: File): List<String> {
      val rawPath = normalizedEntryKey(entry).replace('\\', '/')
      val resolved = ArrayList<String>()
      for (segment in rawPath.split('/')) {
        if (segment.isEmpty() || segment == ".") continue
        if (segment == ".." && resolved.isNotEmpty() && resolved.last() != "..") {
          resolved.removeAt(resolved.lastIndex)
        } else {
          resolved.add(segment.lowercase(Locale.ROOT))
        }
      }
      return resolved
    }

    private fun isVersionedTransformsSegment(segment: String): Boolean {
      val prefix = "transforms-"
      if (!segment.startsWith(prefix) || segment.length == prefix.length) return false
      for (i in prefix.length until segment.length) {
        if (segment[i] !in '0'..'9') return false
      }
      return true
    }

    private fun normalizedEntryKey(entry: File): String =
      try {
        entry.absoluteFile.toPath().normalize().toString()
      } catch (_: InvalidPathException) {
        entry.absolutePath
      }

    /** Compose compiler package hash formula matching Android Studio (`SourceLocationWithVirtualFile`) and `uicheck` (`UserCodeFilter`). */
    fun packageNameHash(packageName: String): Int = packageName.fold(0) { hash, char -> hash * 31 + char.code }.absoluteValue

    /**
     * Extracts the package name from a preview method FQN (e.g. `"com.example.ScreenKt.MyPreview"` -> `"com.example"`,
     * `"com.example.Outer$Inner.MyPreview"` -> `"com.example"`), or `null` if [methodFqn] is in the default package or has no class/method
     * separator.
     */
    fun previewPackageName(methodFqn: String?): String? {
      if (methodFqn.isNullOrBlank()) return null
      val methodDot = methodFqn.lastIndexOf('.')
      if (methodDot <= 0) return null
      val classFqn = methodFqn.substring(0, methodDot)
      val pkgDot = classFqn.lastIndexOf('.')
      return if (pkgDot <= 0) null else classFqn.substring(0, pkgDot)
    }

    internal fun isFrameworkPackage(packageName: String): Boolean {
      if (packageName.isEmpty()) return false
      return FRAMEWORK_PACKAGE_PREFIXES.any { prefix ->
        packageName == prefix || packageName.startsWith("$prefix.")
      }
    }

    private fun scanEntry(
      entry: File,
      excludeFramework: Boolean,
      out: MutableSet<Int>,
    ) {
      if (!entry.exists()) return
      try {
        if (entry.isDirectory) {
          scanDirectory(entry, excludeFramework, out)
        } else if (entry.isFile && entry.name.endsWith(".jar", ignoreCase = true)) {
          scanJar(entry, excludeFramework, out)
        }
      } catch (t: Throwable) {
        rethrowIfFatalOrInterrupted(t)
        // Ignore malformed/unreadable classpath entries so blame degrades cleanly.
      }
    }

    private fun scanDirectory(
      root: File,
      excludeFramework: Boolean,
      out: MutableSet<Int>,
    ) {
      val visitedDirs = HashSet<Path>()
      val rootRealPath = tryRealPath(root) ?: return
      visitedDirs.add(rootRealPath)
      val stack = ArrayDeque<Pair<File, String>>()
      stack.addLast(root to "")
      while (stack.isNotEmpty()) {
        val (dir, pkg) = stack.removeLast()
        val children = dir.listFiles() ?: continue
        var sawClassInDir = false
        for (child in children) {
          val name = child.name
          if (child.isDirectory) {
            if (pkg.isEmpty() && name == "META-INF") continue
            val childPkg = if (pkg.isEmpty()) name else "$pkg.$name"
            if (excludeFramework && isFrameworkPackage(childPkg)) continue
            val childRealPath = tryRealPath(child) ?: continue
            if (visitedDirs.add(childRealPath)) {
              stack.addLast(child to childPkg)
            }
          } else if (!sawClassInDir && name.endsWith(".class") && name != "module-info.class" && !isGeneratedResourceClass(name)) {
            sawClassInDir = true
            recordPackage(pkg, excludeFramework, out)
          }
        }
      }
    }

    private fun tryRealPath(file: File): Path? =
      try {
        file.toPath().toRealPath()
      } catch (t: Throwable) {
        rethrowIfFatalOrInterrupted(t)
        null
      }

    private fun scanJar(
      jarFile: File,
      excludeFramework: Boolean,
      out: MutableSet<Int>,
    ) {
      ZipFile(jarFile).use { zip ->
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
          val name = entries.nextElement().name
          if (!name.endsWith(".class") || name.startsWith("META-INF/")) continue
          val lastSlash = name.lastIndexOf('/')
          val simpleName = if (lastSlash < 0) name else name.substring(lastSlash + 1)
          if (simpleName == "module-info.class" || isGeneratedResourceClass(simpleName)) continue
          val pkg = if (lastSlash < 0) "" else name.substring(0, lastSlash).replace('/', '.')
          recordPackage(pkg, excludeFramework, out)
        }
      }
    }

    private fun isGeneratedResourceClass(simpleName: String): Boolean =
      simpleName == "R.class" || simpleName.startsWith("R$") || simpleName == "BuildConfig.class"

    private fun recordPackage(
      packageName: String,
      excludeFramework: Boolean,
      out: MutableSet<Int>,
    ) {
      if (packageName.isEmpty()) return
      if (excludeFramework && isFrameworkPackage(packageName)) return
      out.add(packageNameHash(packageName))
    }
  }
}

/**
 * Classifies [PreviewComponentTree] nodes into user-owned vs. framework-internal call sites and propagates each owning user Composable
 * downward so changed pixels inside Material 3 / Foundation leaf nodes blame the developer's call site.
 */
internal class UserSourceLocationResolver(
  private val packageIndex: ClasspathPackageIndex,
  previewMethodFqn: String? = null,
) {
  private val previewPackageHash: Int? =
    ClasspathPackageIndex.previewPackageName(previewMethodFqn)?.let(ClasspathPackageIndex::packageNameHash)

  fun classify(location: ComponentSourceLocation?): AttributionTier {
    if (location == null || location.fileName.isBlank() || location.lineNumber < 0) {
      return AttributionTier.FRAMEWORK_OR_UNKNOWN
    }
    val hash = location.packageHash ?: return AttributionTier.FRAMEWORK_OR_UNKNOWN
    if (hash == previewPackageHash || hash in packageIndex.projectPackageHashes) {
      return AttributionTier.USER_PROJECT
    }
    if (hash in packageIndex.nonFrameworkPackageHashes) {
      return AttributionTier.NON_FRAMEWORK
    }
    return AttributionTier.FRAMEWORK_OR_UNKNOWN
  }

  /**
   * Walks [tree] top-down without recursion, annotating every node with its resolved [ResolvedCulprit].
   *
   * Framework descendants inherit the nearest non-framework ancestor (`USER_PROJECT` or `NON_FRAMEWORK`) along with that ancestor's
   * resolved depth and bounds.
   */
  fun annotateTree(tree: PreviewComponentTree): List<AnnotatedComponentNode> {
    if (tree.components.isEmpty()) return emptyList()

    data class Frame(
      val node: ComponentTreeNode,
      val depth: Int,
      val inheritedNonFramework: ResolvedCulprit?,
    )

    val result = ArrayList<AnnotatedComponentNode>()
    val stack = ArrayDeque<Frame>()
    for (i in tree.components.lastIndex downTo 0) {
      stack.addLast(Frame(tree.components[i], depth = 0, inheritedNonFramework = null))
    }

    while (stack.isNotEmpty()) {
      val (node, depth, inherited) = stack.removeLast()
      val loc = node.sourceLocation
      val ownTier = classify(loc)
      val culprit: ResolvedCulprit
      val nextInherited: ResolvedCulprit?

      if (ownTier != AttributionTier.FRAMEWORK_OR_UNKNOWN && loc != null) {
        culprit =
          ResolvedCulprit(
            name = node.name,
            fileName = loc.fileName,
            lineNumber = loc.lineNumber.takeIf { it > 0 },
            tier = ownTier,
            depth = depth,
            bounds = node.bounds,
          )
        nextInherited = culprit
      } else if (inherited != null) {
        culprit = inherited
        nextInherited = inherited
      } else {
        culprit =
          ResolvedCulprit(
            name = node.name,
            fileName = null,
            lineNumber = null,
            tier = AttributionTier.FRAMEWORK_OR_UNKNOWN,
            depth = depth,
            bounds = node.bounds,
          )
        nextInherited = null
      }

      result.add(AnnotatedComponentNode(node, depth, culprit))

      val children = node.children
      if (!children.isNullOrEmpty()) {
        for (i in children.lastIndex downTo 0) {
          stack.addLast(Frame(children[i], depth = depth + 1, inheritedNonFramework = nextInherited))
        }
      }
    }

    return result
  }
}
