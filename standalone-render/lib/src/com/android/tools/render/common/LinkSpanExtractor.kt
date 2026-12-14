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

import com.android.tools.render.common.ComponentTreeExtractor.findOneArgMethod
import com.android.tools.render.common.ComponentTreeExtractor.invokeGetter
import com.android.tools.render.rethrowIfFatalOrCancelled
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.logging.Level
import java.util.logging.Logger

/** Cached `AnnotatedString` link-annotation lookup methods for a single class. */
private class AnnotatedStringLinkMethods(val getUrlAnnotations: Method?, val getLinkAnnotations: Method?)

/** Cached `android.text.Spanned` span-inspection methods for a single class. */
private class SpannedMethods(val getSpans: Method?, val getSpanStart: Method?, val getSpanEnd: Method?)

/**
 * Extracts exact inline clickable link text substrings from Compose `LayoutNode`s (`LinkAnnotation` / `UrlAnnotation`) and classic Android
 * `View`s (`ClickableSpan` / `URLSpan`) via reflection.
 */
internal object LinkSpanExtractor {
  private val logger = Logger.getLogger(LinkSpanExtractor::class.java.name)

  private const val SPANNED_INTERFACE_NAME = "android.text.Spanned"
  private const val NO_COPY_SPAN_INTERFACE_NAME = "android.text.NoCopySpan"
  private const val CLICKABLE_SPAN_CLASS_NAME = "android.text.style.ClickableSpan"

  private val annotatedStringLinkMethodsCache =
    object : ClassValue<AnnotatedStringLinkMethods>() {
      /** Looks up `getUrlAnnotations(int, int)` and `getLinkAnnotations(int, int)` on [type]. */
      override fun computeValue(type: Class<*>): AnnotatedStringLinkMethods =
        AnnotatedStringLinkMethods(
          getUrlAnnotations = findTwoIntArgMethod(type, "getUrlAnnotations"),
          getLinkAnnotations = findTwoIntArgMethod(type, "getLinkAnnotations"),
        )
    }

  private val spannedMethodsCache =
    object : ClassValue<SpannedMethods>() {
      /** Looks up `getSpans(int, int, Class)`, `getSpanStart(Object)`, and `getSpanEnd(Object)` on [type]. */
      override fun computeValue(type: Class<*>): SpannedMethods =
        SpannedMethods(
          getSpans = findGetSpansMethod(type),
          getSpanStart = findOneArgMethod(type, "getSpanStart", Any::class.java),
          getSpanEnd = findOneArgMethod(type, "getSpanEnd", Any::class.java),
        )
    }

  private val isSpannedCache =
    object : ClassValue<Boolean>() {
      /** Returns true if [type] implements `android.text.Spanned`, checked by name so Layoutlib is not needed at compile time. */
      override fun computeValue(type: Class<*>): Boolean = hasTypeInHierarchy(type, SPANNED_INTERFACE_NAME)
    }

  private val isNoCopySpanCache =
    object : ClassValue<Boolean>() {
      /** Returns true if [type] implements `android.text.NoCopySpan`. */
      override fun computeValue(type: Class<*>): Boolean = hasTypeInHierarchy(type, NO_COPY_SPAN_INTERFACE_NAME)
    }

  private val isClickableSpanCache =
    object : ClassValue<Boolean>() {
      /** Returns true if [type] extends `android.text.style.ClickableSpan` (including `URLSpan`). */
      override fun computeValue(type: Class<*>): Boolean =
        generateSequence(type) { it.superclass }.any { it.name == CLICKABLE_SPAN_CLASS_NAME }
    }

  /**
   * Extracts exact inline link text substrings from a Compose `LayoutNode`'s `EditableText` or `Text` `AnnotatedString`, matching
   * `AndroidComposeViewAccessibilityDelegateCompat.getInfoText` and `AndroidAccessibilitySpannableString_androidKt`.
   *
   * Reads both `UrlAnnotation` (Compose 1.5+) and `LinkAnnotation` (Compose 1.7+, skipping zero-length ranges to match 1.7.5+). Returns
   * null when the node has no inline links.
   */
  fun extractLinkSpans(layoutNode: Any?): List<String>? {
    if (layoutNode == null) return null
    return try {
      val annotatedString = findComposeInfoAnnotatedString(layoutNode) ?: return null
      extractAnnotatedStringLinkSpans(annotatedString)
    } catch (e: Exception) {
      rethrowIfFatalOrCancelled((e as? InvocationTargetException)?.targetException ?: e)
      logger.log(Level.FINE, "Failed to extract Compose link spans", e)
      null
    } catch (e: LinkageError) {
      rethrowIfFatalOrCancelled(e)
      logger.log(Level.FINE, "Linkage error extracting Compose link spans", e)
      null
    }
  }

  /**
   * Extracts exact inline link text substrings from a classic Android `View`'s `Spanned` text (`ClickableSpan` and `URLSpan` subclasses,
   * excluding `NoCopySpan`), matching ATF's `SpannableStringAndroid.getSpansAndroid`. Returns null when the view has no clickable spans.
   */
  fun extractViewLinkSpans(view: Any?): List<String>? {
    if (view == null) return null
    return try {
      val text = invokeGetter(view, "text") as? CharSequence ?: return null
      if (text.isEmpty() || !isSpannedCache.get(text.javaClass)) return null
      val methods = spannedMethodsCache.get(text.javaClass)
      val getSpans = methods.getSpans ?: return null
      val getSpanStart = methods.getSpanStart ?: return null
      val getSpanEnd = methods.getSpanEnd ?: return null
      // Match ATF SpannableStringAndroid.getSpansAndroid (4.1.1 and HEAD pass length - 1), which drops trailing 1-char spans
      // [length - 1, length) when length >= 2 and zero-length spans at [length, length) in Android's Spanned.getSpans.
      val spans = getSpans.invoke(text, 0, text.length - 1, Any::class.java) as? Array<*> ?: return null
      val result = buildList {
        for (span in spans) {
          if (span == null || isNoCopySpanCache.get(span.javaClass) || !isClickableSpanCache.get(span.javaClass)) continue
          val start = getSpanStart.invoke(text, span) as? Int ?: continue
          val end = getSpanEnd.invoke(text, span) as? Int ?: continue
          if (start in 0..text.length && end in start..text.length) {
            add(text.subSequence(start, end).toString())
          }
        }
      }
      result.ifEmpty { null }
    } catch (e: Exception) {
      rethrowIfFatalOrCancelled((e as? InvocationTargetException)?.targetException ?: e)
      logger.log(Level.FINE, "Failed to extract View link spans", e)
      null
    } catch (e: LinkageError) {
      rethrowIfFatalOrCancelled(e)
      logger.log(Level.FINE, "Linkage error extracting View link spans", e)
      null
    }
  }

  /**
   * Finds the `AnnotatedString` that Compose's accessibility delegate converts to a `SpannableString` for [layoutNode]: `EditableText` if
   * present, otherwise the first entry of `Text`.
   */
  private fun findComposeInfoAnnotatedString(layoutNode: Any): Any? {
    val getConfig = ComposeSemanticsExtractor.findSemanticsConfigMethod(layoutNode.javaClass) ?: return null
    val config = getConfig.invoke(layoutNode) as? Iterable<*> ?: return null
    var editableText: Any? = null
    var text: Any? = null
    for (rawEntry in config) {
      val entry = rawEntry as? Map.Entry<*, *> ?: continue
      val key = entry.key ?: continue
      val value = entry.value ?: continue
      when (ComposeSemanticsExtractor.semanticsKeyName(key)) {
        "EditableText" -> editableText = if (value is List<*>) value.firstOrNull() else value
        "Text" -> if (text == null) text = if (value is List<*>) value.firstOrNull() else value
      }
    }
    return editableText ?: text
  }

  /** Reads `UrlAnnotation` and non-empty `LinkAnnotation` substrings from a Compose [annotatedString]. */
  private fun extractAnnotatedStringLinkSpans(annotatedString: Any): List<String>? {
    val rawText = invokeGetter(annotatedString, "text") as? String ?: return null
    if (rawText.isEmpty()) return null
    val methods = annotatedStringLinkMethodsCache.get(annotatedString.javaClass)
    val urlSpans =
      methods.getUrlAnnotations?.let { method ->
        extractRangeSubstrings(rawText, method.invoke(annotatedString, 0, rawText.length) as? List<*>, skipEmpty = false)
      } ?: emptyList()
    val linkSpans =
      methods.getLinkAnnotations?.let { method ->
        extractRangeSubstrings(rawText, method.invoke(annotatedString, 0, rawText.length) as? List<*>, skipEmpty = true)
      } ?: emptyList()
    return (urlSpans + linkSpans).ifEmpty { null }
  }

  /** Returns valid substrings of [rawText] for each `AnnotatedString.Range` in [ranges]. */
  private fun extractRangeSubstrings(rawText: String, ranges: List<*>?, skipEmpty: Boolean): List<String> {
    if (ranges.isNullOrEmpty()) return emptyList()
    return ranges.mapNotNull { range ->
      if (range == null) return@mapNotNull null
      val start = invokeGetter(range, "start") as? Int ?: return@mapNotNull null
      val end = invokeGetter(range, "end") as? Int ?: return@mapNotNull null
      if (skipEmpty && start == end) return@mapNotNull null
      // Mirror ATF SpannableStringAndroid.getSpansAndroid querying SpannableString.getSpans(0, length - 1): drops [length, length) and,
      // when length >= 2, trailing 1-char spans [length - 1, length) while keeping [0, 1) when length == 1.
      if (start !in 0 until rawText.length || end !in start..rawText.length) return@mapNotNull null
      if (rawText.length >= 2 && start == rawText.length - 1 && end == rawText.length) return@mapNotNull null
      rawText.substring(start, end)
    }
  }

  /** Returns the public [methodName] on [clazz] taking two `Int` parameters, or null if absent. */
  private fun findTwoIntArgMethod(clazz: Class<*>, methodName: String): Method? =
    try {
      val intType = Int::class.javaPrimitiveType!!
      clazz.getMethod(methodName, intType, intType).apply { isAccessible = true }
    } catch (_: NoSuchMethodException) {
      null
    }

  /** Returns the public `getSpans(int, int, Class)` method on [clazz], or null if absent. */
  private fun findGetSpansMethod(clazz: Class<*>): Method? =
    try {
      val intType = Int::class.javaPrimitiveType!!
      clazz.getMethod("getSpans", intType, intType, Class::class.java).apply { isAccessible = true }
    } catch (_: NoSuchMethodException) {
      null
    }

  /** Returns true if [type] or any of its superclasses or implemented interfaces has binary name [targetName]. */
  private fun hasTypeInHierarchy(type: Class<*>, targetName: String): Boolean {
    val queue = ArrayDeque<Class<*>>(listOf(type))
    val visited = HashSet<Class<*>>()
    while (queue.isNotEmpty()) {
      val current = queue.removeFirst()
      if (!visited.add(current)) continue
      if (current.name == targetName) return true
      current.superclass?.let(queue::addLast)
      current.interfaces.forEach(queue::addLast)
    }
    return false
  }
}
