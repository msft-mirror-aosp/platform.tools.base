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

package com.android.tools.render.common

import org.objectweb.asm.Opcodes

/**
 * Computes the project classes the image of a preview may depend on, starting from the classes whose code ran while it rendered.
 *
 * All the previews of a render batch share one project classloader, so a class initialized by the first preview that uses it (for example a
 * top-level `val` computed by a helper) is not initialized again by the next previews, whose recorded classes then miss what its static
 * initializer ran. Annotations and inlined functions do not run either. So the closure of the recorded classes adds, transitively:
 * - the supertypes and the outer class of every class;
 * - the code reachable from the static initializer of every class: the classes it uses, the methods it calls (dispatching virtual calls,
 *   including calls of library methods like `Runnable.run`, to the subclasses it instantiates), and the code of the lambdas it creates,
 *   which may run later (for example `lazy { ... }`) unless the class is a `ComposableSingletons` class, whose lambdas run, and are
 *   recorded, in every composition that uses them;
 * - the classes of the annotations of every class and of its fields, and of the annotations of the preview method and of its parameters
 *   (for example a `@PreviewParameter` provider or a multi-preview annotation), with their own annotations;
 * - the classes whose `inline` functions were inlined in every class.
 *
 * It does not follow the other methods of the classes, so that the previews of one file do not depend on each other's code. Code that runs
 * on other threads after the render (for example a coroutine on `Dispatchers.Default`) is not recorded, and does not change the image.
 *
 * Single use: [compute] may be called once per instance, followed by [expand] calls to include additional roots.
 */
internal class ProjectClassClosure(
  private val classFiles: ProjectClassFiles,
  private val summaries: ClassSummaryCache,
  private val maxClasses: Int = DEFAULT_MAX_CLASSES,
) {
  /**
   * A method to walk; [inComposableSingletons] when it is reached from the static initializer of a `ComposableSingletons` class, and
   * [dispatchedFrom] when it is a virtual call made on that type and dispatched to an instantiated subclass
   * ([ClassSummary.MethodRef.owner]).
   */
  private data class PendingMethod(
    val method: ClassSummary.MethodRef,
    val inComposableSingletons: Boolean,
    val dispatchedFrom: String? = null,
  )

  private var computed = false
  private var failed = false

  private val classes = LinkedHashSet<String>()
  private val _missingClasses = LinkedHashSet<String>()
  private val pendingClasses = ArrayDeque<String>()

  /** The referenced internal class names skipped because no project classpath entry contained them. */
  val missingClasses: Set<String>
    get() = _missingClasses

  private val walkedMethods = HashSet<PendingMethod>()
  private val pendingMethods = ArrayDeque<PendingMethod>()
  private val instantiated = HashSet<String>()
  /** The instantiated classes by supertype (direct or not, including `java/lang/Object`), to dispatch virtual calls to. */
  private val instantiatedBySupertype = HashMap<String, MutableList<String>>()
  private val virtualCalls = HashSet<PendingMethod>()
  /** The virtual calls by the class they are made on, to dispatch to the classes instantiated later. */
  private val virtualCallsByOwner = HashMap<String, MutableList<PendingMethod>>()
  /** The supertypes of classes, direct or not, including `java/lang/Object`. */
  private val supertypes = HashMap<String, Set<String>>()

  /**
   * The closure of [roots] (internal class names, which may be absent from the project) and of the annotations of the methods named
   * [previewMethodName] in [previewClass], or `null` if it has more than [maxClasses] classes or a class cannot be read.
   */
  fun compute(roots: Collection<String>, previewClass: String?, previewMethodName: String?): Set<String>? {
    check(!computed) { "A ProjectClassClosure computes a single closure" }
    computed = true
    roots.forEach(::addClass)
    if (previewClass != null && previewMethodName != null) {
      val summary = summaryOf(normalizeClassName(previewClass))
      if (summary == null) {
        failed = true
        return null
      }
      summary.methods.values.filter { it.name == previewMethodName }.forEach { method -> method.annotationTypes.forEach(::addClass) }
    }
    return drain()
  }

  /**
   * Expands the previously computed closure with [extraRoots] without re-walking classes already reached by [compute], or `null` if the
   * expanded closure exceeds [maxClasses] classes or a class cannot be read.
   */
  fun expand(extraRoots: Collection<String>): Set<String>? {
    check(computed && !failed) { "expand requires a successful compute call" }
    extraRoots.forEach(::addClass)
    return drain()
  }

  private fun drain(): Set<String>? {
    while (pendingClasses.isNotEmpty() || pendingMethods.isNotEmpty()) {
      if (classes.size > maxClasses) {
        failed = true
        return null
      }
      val className = pendingClasses.removeFirstOrNull()
      if (className != null) {
        val summary = summaryOf(className)
        if (summary == null) {
          failed = true
          return null
        }
        summary.superTypes.forEach(::addClass)
        summary.outerClass?.let(::addClass)
        summary.annotationTypes.forEach(::addClass)
        summary.inlinedClasses.forEach(::addClass)
        enqueue(ClassSummary.MethodRef(Opcodes.INVOKESTATIC, className, "<clinit>", "()V"), isComposableSingletons(className))
      } else if (!walk(pendingMethods.removeFirst())) {
        failed = true
        return null
      }
    }
    return classes.toSet()
  }

  private fun addClass(internalName: String) {
    val name = normalizeClassName(internalName)
    if (name in classes || !isProjectClass(name)) return
    classes.add(name)
    pendingClasses.addLast(name)
  }

  private fun isProjectClass(internalName: String): Boolean {
    if (classFiles.contains(internalName)) return true
    _missingClasses.add(internalName)
    return false
  }

  private fun enqueue(method: ClassSummary.MethodRef, inComposableSingletons: Boolean, dispatchedFrom: String? = null) {
    val pending = PendingMethod(method, inComposableSingletons, dispatchedFrom)
    // Calls of methods of library types, like `Runnable.run`, are dispatched too, to the project classes that implement them.
    if (dispatchedFrom == null && method.isVirtual && virtualCalls.add(pending)) {
      // Dispatch to the classes instantiated so far; the ones instantiated later are dispatched to when they are. Dispatching does not add
      // instantiated classes nor virtual calls.
      virtualCallsByOwner.getOrPut(method.owner) { ArrayList() }.add(pending)
      instantiatedBySupertype[method.owner]?.forEach { dispatch(pending, it) }
    }
    if (!isProjectClass(method.owner)) return
    if (walkedMethods.add(pending)) pendingMethods.addLast(pending)
  }

  /** Dispatches [call] to [instantiatedClass], a subclass of the class it is made on. */
  private fun dispatch(call: PendingMethod, instantiatedClass: String) {
    // The call is already dispatched to all the instantiated subclasses.
    enqueue(call.method.copy(owner = instantiatedClass), call.inComposableSingletons, dispatchedFrom = call.method.owner)
  }

  private class ResolvedMethod(val owner: String, val summary: ClassSummary.MethodSummary)

  private sealed interface ChainResolution {
    data object NotFound : ChainResolution

    /** Resolved to a private method on the static receiver (never dispatched) or an abstract method (stopping interface fallback). */
    data object Stop : ChainResolution

    data class Found(val method: ResolvedMethod) : ChainResolution
  }

  /**
   * Walks the body of the pending method, or of the method it inherits from a superclass or, as a default method, from an interface;
   * returns `false` if a class cannot be read.
   */
  private fun walk(pending: PendingMethod): Boolean {
    val resolved = mutableListOf<ResolvedMethod>()
    if (!resolveMethod(pending.method, pending.dispatchedFrom, resolved)) return false
    for (target in resolved) {
      walkBody(target.owner, target.summary, pending.inComposableSingletons)
    }
    return true
  }

  /**
   * Resolves the body (or bodies) that [method] runs following JVM method resolution: an inherited concrete method on
   * [ClassSummary.MethodRef.owner] or its superclass chain wins over interface default methods, and a sub-interface overrides its
   * super-interfaces. When [dispatchedFrom] is non-null, [method] was virtually dispatched from static receiver [dispatchedFrom] to its
   * subclass [ClassSummary.MethodRef.owner], so private methods of [dispatchedFrom] are not dispatched and package-private overrides are
   * matched against the declaring package of the resolved base method. Appends the resolved project method(s) to [out], or returns `false`
   * if a project class cannot be read.
   */
  private fun resolveMethod(method: ClassSummary.MethodRef, dispatchedFrom: String?, out: MutableList<ResolvedMethod>): Boolean {
    val key = method.name + method.descriptor
    val isStaticCall = method.isStatic
    if (method.name == "<init>" || method.name == "<clinit>") {
      if (!isProjectClass(method.owner)) return true
      val classSummary = summaryOf(method.owner) ?: return false
      val declared = classSummary.methods[key]
      if (declared != null && declared.hasCode && declared.isStatic == isStaticCall) {
        out.add(ResolvedMethod(method.owner, declared))
      }
      return true
    }
    val chain = mutableListOf<Pair<String, ClassSummary>>()
    val visitedClasses = HashSet<String>()
    val pendingInterfaces = ArrayDeque<String>()
    var currentClass: String? = method.owner
    while (currentClass != null && visitedClasses.add(currentClass) && isProjectClass(currentClass)) {
      val classSummary = summaryOf(currentClass) ?: return false
      chain.add(currentClass to classSummary)
      if (!isStaticCall) pendingInterfaces.addAll(classSummary.interfaces)
      currentClass = classSummary.superName
    }
    val topLibrarySuper = if (currentClass != null && !isProjectClass(currentClass)) currentClass else null
    val resolvedFromChain =
      if (dispatchedFrom == null) {
        resolveDirectFromChain(method.owner, key, isStaticCall, chain)
      } else {
        resolveDispatchedFromChain(method.opcode, dispatchedFrom, key, chain, topLibrarySuper)
      }
    when (resolvedFromChain) {
      ChainResolution.Stop -> return true
      is ChainResolution.Found -> {
        out.add(resolvedFromChain.method)
        return true
      }
      ChainResolution.NotFound -> Unit
    }
    if (isStaticCall) return true
    val visitedInterfaces = HashSet<String>()
    val declaringInterfaces = LinkedHashMap<String, ClassSummary.MethodSummary>()
    while (pendingInterfaces.isNotEmpty()) {
      val iface = pendingInterfaces.removeFirst()
      if (!visitedInterfaces.add(iface) || !isProjectClass(iface)) continue
      val ifaceSummary = summaryOf(iface) ?: return false
      ifaceSummary.methods[key]?.takeIf { !it.isPrivate && !it.isStatic }?.let { declaringInterfaces[iface] = it }
      pendingInterfaces.addAll(ifaceSummary.interfaces)
    }
    for ((iface, summary) in declaringInterfaces) {
      if (summary.hasCode && declaringInterfaces.keys.none { other -> other != iface && isSubtypeOf(other, iface) }) {
        out.add(ResolvedMethod(iface, summary))
      }
    }
    return true
  }

  private fun resolveDirectFromChain(
    owner: String,
    key: String,
    isStaticCall: Boolean,
    chain: List<Pair<String, ClassSummary>>,
  ): ChainResolution {
    for ((index, entry) in chain.withIndex()) {
      val (className, classSummary) = entry
      val declared = classSummary.methods[key] ?: continue
      if (declared.isStatic != isStaticCall) continue
      // A package-private method of a superclass in another package is not accessible from the class the method was called on.
      if (index == 0 || (!declared.isPrivate && (!declared.isPackagePrivate || packageOf(className) == packageOf(owner)))) {
        return if (declared.hasCode) ChainResolution.Found(ResolvedMethod(className, declared)) else ChainResolution.Stop
      }
    }
    return ChainResolution.NotFound
  }

  private fun resolveDispatchedFromChain(
    opcode: Int,
    dispatchedFrom: String,
    key: String,
    chain: List<Pair<String, ClassSummary>>,
    topLibrarySuper: String?,
  ): ChainResolution {
    val startIndex = chain.indexOfFirst { it.first == dispatchedFrom }
    var selectedOwner: String? = null
    var selectedMethod: ClassSummary.MethodSummary? = null
    val overrideStartIndex: Int
    if (startIndex >= 0) {
      var resolvedIndex = -1
      for (i in startIndex until chain.size) {
        val (className, classSummary) = chain[i]
        val declared = classSummary.methods[key] ?: continue
        if (declared.isStatic) continue
        if (declared.isPrivate) {
          if (i == startIndex) return ChainResolution.Stop
          continue
        }
        if (!declared.isPackagePrivate || packageOf(className) == packageOf(dispatchedFrom)) {
          resolvedIndex = i
          selectedOwner = className
          selectedMethod = declared
          break
        }
      }
      overrideStartIndex = if (resolvedIndex >= 0) resolvedIndex - 1 else startIndex - 1
    } else {
      overrideStartIndex = chain.lastIndex
    }

    val isInterfaceCall = opcode == Opcodes.INVOKEINTERFACE || opcode == Opcodes.H_INVOKEINTERFACE
    val fallbackPackage =
      when {
        isInterfaceCall -> null
        startIndex < 0 -> packageOf(dispatchedFrom)
        topLibrarySuper != null && packageOf(topLibrarySuper) == packageOf(dispatchedFrom) -> packageOf(topLibrarySuper)
        else -> null
      }
    for (i in overrideStartIndex downTo 0) {
      val (className, classSummary) = chain[i]
      val declared = classSummary.methods[key] ?: continue
      if (declared.isStatic || declared.isPrivate) continue
      val canOverride =
        if (selectedMethod != null) {
          !selectedMethod.isPackagePrivate || packageOf(className) == packageOf(selectedOwner!!)
        } else {
          !declared.isPackagePrivate || packageOf(className) == fallbackPackage
        }
      if (canOverride) {
        selectedOwner = className
        selectedMethod = declared
      }
    }

    return when {
      selectedMethod == null -> ChainResolution.NotFound
      selectedMethod.hasCode -> ChainResolution.Found(ResolvedMethod(selectedOwner!!, selectedMethod))
      else -> ChainResolution.Stop
    }
  }

  private fun walkBody(owner: String, summary: ClassSummary.MethodSummary, inheritedComposableSingletons: Boolean) {
    // The lambdas created by the static initializer of a ComposableSingletons class are composable content: their code runs, and is
    // recorded, in every composition that uses them, so it is not walked from here.
    val inComposableSingletons = inheritedComposableSingletons || isComposableSingletons(owner)
    addClass(owner)
    summary.types.forEach(::addClass)
    for (type in summary.instantiated) {
      if (!isProjectClass(type)) continue
      addClass(type)
      val lambda = summaryOf(type)?.takeIf { it.isLambda }
      // Nor are the calls of other static initializers, like `Function2.invoke`, dispatched to the lambdas of a ComposableSingletons class.
      if (lambda != null && inComposableSingletons) continue
      if (!instantiated.add(type)) continue
      for (supertype in supertypesOf(type)) {
        instantiatedBySupertype.getOrPut(supertype) { ArrayList() }.add(type)
        virtualCallsByOwner[supertype]?.forEach { dispatch(it, type) }
      }
      // A lambda created here may run later, and its result be reused by the next previews (for example `lazy { ... }`, whose lambda may
      // also be a singleton created by the static initializer of its own class).
      for (method in lambda?.methods?.values.orEmpty()) {
        if (method.name == "<clinit>") continue
        val opcode =
          when {
            method.isStatic -> Opcodes.INVOKESTATIC
            method.name == "<init>" -> Opcodes.INVOKESPECIAL
            else -> Opcodes.INVOKEVIRTUAL
          }
        enqueue(ClassSummary.MethodRef(opcode, type, method.name, method.descriptor), false)
      }
    }
    for (call in summary.calls) {
      if (call.opcode in LAMBDA_IMPLEMENTATION_TAGS && inComposableSingletons) {
        addClass(call.owner)
      } else {
        enqueue(call, inComposableSingletons)
      }
    }
  }

  private fun isSubtypeOf(className: String, superType: String): Boolean = className == superType || superType in supertypesOf(className)

  private fun supertypesOf(className: String): Set<String> =
    supertypes.getOrPut(className) {
      // Every class is a `java/lang/Object`, even the ones whose superclass is a library class, whose supertypes cannot be read.
      val result = linkedSetOf("java/lang/Object")
      val pending = ArrayDeque(directSupertypesOf(className))
      while (pending.isNotEmpty()) {
        val current = pending.removeFirst()
        if (current != className && result.add(current)) pending.addAll(directSupertypesOf(current))
      }
      result
    }

  private fun directSupertypesOf(className: String): List<String> =
    if (isProjectClass(className)) summaryOf(className)?.superTypes.orEmpty() else emptyList()

  private fun summaryOf(internalName: String): ClassSummary? {
    val resolved = classFiles.resolve(internalName) ?: return null
    return summaries.summaryOf(resolved)
  }

  companion object {
    const val DEFAULT_MAX_CLASSES = 20_000

    /** The `invokedynamic` handle tags of lambda implementation methods. */
    private val LAMBDA_IMPLEMENTATION_TAGS =
      setOf(Opcodes.H_INVOKESTATIC, Opcodes.H_INVOKEVIRTUAL, Opcodes.H_INVOKESPECIAL, Opcodes.H_INVOKEINTERFACE, Opcodes.H_NEWINVOKESPECIAL)

    private const val INTERNAL_PACKAGE_PATH = "_layoutlib_/_internal_/"

    private fun isComposableSingletons(internalName: String): Boolean =
      internalName.substringAfterLast('/').startsWith("ComposableSingletons$")

    private fun packageOf(internalName: String): String = internalName.substringBeforeLast('/', "")

    /** Maps a class name recorded by the classloader (repackaged, or with `.` separators) to its internal name on disk. */
    fun normalizeClassName(name: String): String = name.replace('.', '/').removePrefix(INTERNAL_PACKAGE_PATH)
  }
}
