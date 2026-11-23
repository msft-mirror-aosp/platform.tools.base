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
package com.android.template.engine.impl.methodhandlers

import com.android.template.engine.impl.MethodCallNode
import com.android.template.engine.impl.StringInterpolationMethodHandler
import com.android.template.engine.impl.StringInterpolationNode

/** Escapes any Kotlin hard keyword segments in a dot-separated identifier with backticks. */
internal class ToKotlinIdentifier : StringInterpolationMethodHandler {
  override val name: String
    get() = "toKotlinIdentifier"

  override val argCount: Int
    get() = 0

  override fun evaluate(target: String, methodCall: MethodCallNode, evaluateArgument: (StringInterpolationNode) -> String): String {
    return stringToKotlinIdentifier(target)
  }

  companion object {
    // Kotlin hard keywords from org.jetbrains.kotlin.renderer.KeywordStringsGenerated
    private val KOTLIN_HARD_KEYWORDS =
      setOf(
        "package",
        "as",
        "typealias",
        "class",
        "this",
        "super",
        "val",
        "var",
        "fun",
        "for",
        "null",
        "true",
        "false",
        "is",
        "in",
        "throw",
        "return",
        "break",
        "continue",
        "object",
        "if",
        "try",
        "else",
        "while",
        "do",
        "when",
        "interface",
        "typeof",
      )

    fun stringToKotlinIdentifier(identifier: String): String =
      identifier.split(".").joinToString(".") { if (it in KOTLIN_HARD_KEYWORDS) "`$it`" else it }
  }
}
