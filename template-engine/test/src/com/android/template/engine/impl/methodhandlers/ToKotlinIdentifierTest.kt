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
import com.android.template.engine.impl.StringInterpolationToken
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ToKotlinIdentifierTest {

  @Test
  fun testEvaluate() {
    val handler = ToKotlinIdentifier()
    assertThat(handler.name).isEqualTo("toKotlinIdentifier")
    assertThat(handler.argCount).isEqualTo(0)

    val dummyToken = StringInterpolationToken(StringInterpolationToken.TokenType.IDENTIFIER, "toKotlinIdentifier", 0, 0)
    val methodCall = MethodCallNode(dummyToken, dummyToken, "toKotlinIdentifier", emptyList())
    val result = handler.evaluate("com.example.in.app", methodCall, evaluateArgument = { "" })
    assertThat(result).isEqualTo("com.example.`in`.app")
  }

  @Test
  fun testStringToKotlinIdentifier() {
    assertThat(ToKotlinIdentifier.stringToKotlinIdentifier("com.example.myapp")).isEqualTo("com.example.myapp")
    assertThat(ToKotlinIdentifier.stringToKotlinIdentifier("com.example.in")).isEqualTo("com.example.`in`")
    assertThat(ToKotlinIdentifier.stringToKotlinIdentifier("com.val.for.app")).isEqualTo("com.`val`.`for`.app")
    assertThat(ToKotlinIdentifier.stringToKotlinIdentifier("com.example.In")).isEqualTo("com.example.In")
    assertThat(ToKotlinIdentifier.stringToKotlinIdentifier("")).isEqualTo("")

    val hardKeywords =
      listOf(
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
    for (keyword in hardKeywords) {
      assertThat(ToKotlinIdentifier.stringToKotlinIdentifier(keyword)).isEqualTo("`$keyword`")
      assertThat(ToKotlinIdentifier.stringToKotlinIdentifier("com.$keyword.app")).isEqualTo("com.`$keyword`.app")
    }
  }
}
