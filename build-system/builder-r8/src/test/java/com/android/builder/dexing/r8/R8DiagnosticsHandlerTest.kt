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

package com.android.builder.dexing.r8

import com.android.ide.common.blame.Message
import com.android.ide.common.blame.MessageReceiver
import com.android.tools.r8.diagnostic.DefinitionContext
import com.android.tools.r8.diagnostic.MissingClassInfo
import com.android.tools.r8.diagnostic.MissingDefinitionInfo
import com.android.tools.r8.diagnostic.MissingDefinitionsDiagnostic
import com.android.tools.r8.origin.Origin
import com.android.tools.r8.position.Position
import com.android.tools.r8.references.ClassReference
import com.android.tools.r8.references.Reference
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class R8DiagnosticsHandlerTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  @Test
  fun generateMissingRulesFileSkipsInvalidClassNames() {
    val missingRulesFile = temporaryFolder.root.toPath().resolve("missing_rules.txt")
    val messages = mutableListOf<Message>()
    val handler =
      R8DiagnosticsHandler(
        missingKeepRulesFile = missingRulesFile,
        messageReceiver = MessageReceiver { messages.add(it) },
        mainDexListDisallowed = true,
        tool = "R8",
      )

    val validClass = Reference.classFromTypeName("com.example.ValidMissing\$Inner")
    val validArrayClass = Reference.classFromDescriptor("Lcom/example/ValidArray[];")
    val bareArrayClass = Reference.classFromDescriptor("L[];")
    val injectedClass = Reference.classFromDescriptor("Lcom/example/Evil\n-printconfiguration /tmp/evil;")
    val ignorableCharClass = Reference.classFromDescriptor("Lcom/example/Zero\u200BWidth;")
    val controlCharClass = Reference.classFromDescriptor("Lcom/example/Ctrl\u0007Char;")

    val diagnostic =
      object : MissingDefinitionsDiagnostic {
        override fun getMissingDefinitions(): Collection<MissingDefinitionInfo> =
          listOf(
            missingClassInfo(validClass),
            missingClassInfo(validArrayClass),
            missingClassInfo(bareArrayClass),
            missingClassInfo(injectedClass),
            missingClassInfo(ignorableCharClass),
            missingClassInfo(controlCharClass),
          )

        override fun getOrigin(): Origin = Origin.unknown()

        override fun getPosition(): Position = Position.UNKNOWN

        override fun getDiagnosticMessage(): String = "Missing classes"
      }

    handler.error(diagnostic)

    val content = missingRulesFile.toFile().readText()
    assertThat(content).contains("-dontwarn com.example.ValidMissing\$Inner")
    assertThat(content).contains("-dontwarn com.example.ValidArray[]")
    assertThat(content).doesNotContain("-dontwarn []")
    assertThat(content).doesNotContain("-printconfiguration")
    assertThat(content).doesNotContain("com.example.Evil")
    assertThat(content).doesNotContain("Zero")
    assertThat(content).doesNotContain("Ctrl")
  }

  private fun missingClassInfo(ref: ClassReference): MissingClassInfo =
    object : MissingClassInfo {
      override fun getClassReference(): ClassReference = ref

      override fun getDiagnosticMessage(): String = "Missing ${ref.typeName}"

      override fun getReferencedFromContexts(): Collection<DefinitionContext> = emptyList()
    }
}
