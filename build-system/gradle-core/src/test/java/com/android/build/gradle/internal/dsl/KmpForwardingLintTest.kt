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

package com.android.build.gradle.internal.dsl

import com.android.build.api.dsl.Lint
import com.android.build.api.dsl.TargetSdkSpec
import com.android.build.gradle.internal.dsl.decorator.androidPluginDslDecorator
import com.android.build.gradle.internal.services.createDslServices
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.gradle.api.Action
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainSpec
import org.gradle.jvm.toolchain.JvmImplementation
import org.gradle.jvm.toolchain.JvmVendorSpec
import org.junit.Assert.assertThrows
import org.junit.Test

@Suppress("DEPRECATION")
class KmpForwardingLintTest {

  private val dslServices = createDslServices()

  private fun createKmpForwardingLint(targetProvider: () -> Lint?): KmpForwardingLint =
    dslServices.newInstance(KmpForwardingLint::class.java, dslServices, targetProvider)

  @Test
  fun `forwards mutations to target Lint while keeping local read state isolated`() {
    val topLevelLint = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    val topLevelConfig = File("buildSrc/lint/lint.xml")
    topLevelLint.abortOnError = false
    topLevelLint.disable += "TopLevelIssue"
    topLevelLint.lintConfig = topLevelConfig
    val forwardingLint = createKmpForwardingLint { topLevelLint }

    // Local read state stays isolated from top-level Lint (e.g. convention plugins that guard
    // `if (lint.lintConfig != null)` when configuring both top-level and legacy nested lint).
    assertThat(forwardingLint.lintConfig).isNull()

    forwardingLint.disable += "NewApi"
    forwardingLint.targetSdk = 31
    forwardingLint.enable += "ByteOrderMark"
    forwardingLint.lintConfig = topLevelConfig

    assertThat(forwardingLint.lintConfig).isEqualTo(topLevelConfig)
    assertThat(topLevelLint.disable).containsExactly("TopLevelIssue", "NewApi")
    assertThat(topLevelLint.enable).containsExactly("ByteOrderMark")
    assertThat(topLevelLint.targetSdk).isEqualTo(31)
    assertThat(topLevelLint.abortOnError).isFalse()
    assertThat(topLevelLint.lintConfig).isEqualTo(topLevelConfig)
  }

  @Test
  fun `forwards cross-property side effects and helper setters`() {
    val topLevelLint = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    val forwardingLint = createKmpForwardingLint { topLevelLint }

    forwardingLint.ignoreTestSources = true
    assertThat(topLevelLint.ignoreTestSources).isTrue()
    assertThat(topLevelLint.checkTestSources).isFalse()

    forwardingLint.checkTestSources = true
    assertThat(topLevelLint.checkTestSources).isTrue()
    assertThat(topLevelLint.ignoreTestSources).isFalse()

    val reportFile = File("reports/lint.txt")
    forwardingLint.textReport = false
    forwardingLint.textOutput = reportFile
    assertThat(topLevelLint.textOutput).isEqualTo(reportFile)
    assertThat(topLevelLint.textReport).isTrue()

    forwardingLint.setBaseline("lint-baseline.xml")
    assertThat(topLevelLint.baseline).isEqualTo(dslServices.file("lint-baseline.xml"))

    forwardingLint.ignore("IgnoredIssue")
    assertThat(topLevelLint.disable).containsExactly("IgnoredIssue")
    forwardingLint.setIgnore(listOf("ReplacedIgnored"))
    assertThat(topLevelLint.disable).containsExactly("ReplacedIgnored")

    forwardingLint.informational("InfoIssue")
    forwardingLint.setInformational(forwardingLint.informational + "InfoIssue2")
    forwardingLint.warning("WarnIssue")
    forwardingLint.setWarning(forwardingLint.warning + "WarnIssue2")
    forwardingLint.error("ErrorIssue")
    forwardingLint.setError(forwardingLint.error + "ErrorIssue2")
    forwardingLint.fatal("FatalIssue")
    forwardingLint.setFatal(forwardingLint.fatal + "FatalIssue2")

    assertThat(topLevelLint.informational).containsExactly("InfoIssue", "InfoIssue2")
    assertThat(topLevelLint.warning).containsExactly("WarnIssue", "WarnIssue2")
    assertThat(topLevelLint.error).containsExactly("ErrorIssue", "ErrorIssue2")
    assertThat(topLevelLint.fatal).containsExactly("FatalIssue", "FatalIssue2")
  }

  @Test
  fun `replays queued mutations once when target Lint becomes available`() {
    var topLevelLint: Lint? = null
    val forwardingLint = createKmpForwardingLint { topLevelLint }

    forwardingLint.disable += "NewApi"
    forwardingLint.targetSdk { version = release(31) }
    forwardingLint.enable += "ByteOrderMark"
    forwardingLint.warningsAsErrors = true
    val iterator = forwardingLint.disable.iterator()
    assertThat(iterator.next()).isEqualTo("NewApi")
    iterator.remove()
    forwardingLint.disable += "MissingPermission"

    val createdLint = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    createdLint.abortOnError = false
    topLevelLint = createdLint
    forwardingLint.applyPendingActions(createdLint)

    assertThat(createdLint.disable).containsExactly("MissingPermission")
    assertThat(createdLint.enable).containsExactly("ByteOrderMark")
    assertThat(createdLint.targetSdk).isEqualTo(31)
    assertThat(createdLint.warningsAsErrors).isTrue()
    assertThat(createdLint.abortOnError).isFalse()

    // Calling applyPendingActions again must not re-apply previously drained writes
    createdLint.warningsAsErrors = false
    forwardingLint.applyPendingActions(createdLint)
    assertThat(createdLint.warningsAsErrors).isFalse()

    // Subsequent mutations write through immediately
    forwardingLint.disable += "ObsoleteSdkInt"
    assertThat(createdLint.disable).containsExactly("MissingPermission", "ObsoleteSdkInt")
  }

  @Test
  fun `drains queued mutations before subsequent direct writes`() {
    var topLevelLint: Lint? = null
    val forwardingLint = createKmpForwardingLint { topLevelLint }

    forwardingLint.abortOnError = false

    // Target becomes available before applyPendingActions is explicitly called
    val createdLint = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    topLevelLint = createdLint

    // Direct mutation drains pendingActions first, so true wins over queued false
    forwardingLint.abortOnError = true
    forwardingLint.applyPendingActions(createdLint)

    assertThat(createdLint.abortOnError).isTrue()
  }

  @Test
  fun `snapshots pre-plugin toolchain without clobbering defaults or creating live bindings`() {
    var topLevelLint: Lint? = null
    val forwardingLint = createKmpForwardingLint { topLevelLint }

    val capturedLocalToolchain = forwardingLint.toolchain
    forwardingLint.toolchain {
      languageVersion.set(JavaLanguageVersion.of(17))
      nativeImageCapable.set(true)
    }

    val createdLint = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    createdLint.toolchain.vendor.set(JvmVendorSpec.ADOPTIUM)
    createdLint.toolchain.implementation.set(JvmImplementation.J9)
    topLevelLint = createdLint
    forwardingLint.applyPendingActions(createdLint)

    // Only explicitly mutated properties were copied; untouched target defaults/settings survive
    assertThat(createdLint.toolchain.languageVersion.get()).isEqualTo(JavaLanguageVersion.of(17))
    assertThat(createdLint.toolchain.nativeImageCapable.get()).isTrue()
    assertThat(createdLint.toolchain.vendor.get()).isEqualTo(JvmVendorSpec.ADOPTIUM)
    assertThat(createdLint.toolchain.implementation.get()).isEqualTo(JvmImplementation.J9)

    // Mutating the previously captured local toolchain must not propagate via live Provider binding
    capturedLocalToolchain.languageVersion.set(JavaLanguageVersion.of(21))
    assertThat(createdLint.toolchain.languageVersion.get()).isEqualTo(JavaLanguageVersion.of(17))

    // Post-plugin toolchain(Action) mutates target directly
    forwardingLint.toolchain(Action<JavaToolchainSpec> { it.languageVersion.set(JavaLanguageVersion.of(21)) })
    assertThat(createdLint.toolchain.languageVersion.get()).isEqualTo(JavaLanguageVersion.of(21))
  }

  @Test
  fun `supports explicit set removals while clear and retainAll preserve top-level entries`() {
    val topLevelLint = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    topLevelLint.disable += listOf("TopOnly1", "TopOnly2", "Shared")
    val forwardingLint = createKmpForwardingLint { topLevelLint }

    // Explicit removeAll forwards by ID even when localSet is empty
    forwardingLint.disable.removeAll(listOf("TopOnly1"))
    assertThat(topLevelLint.disable).containsExactly("TopOnly2", "Shared")

    forwardingLint.disable += listOf("LocalA", "LocalB", "LocalC")
    // Iterator remove removes the specific element from both local and target
    val iterator = forwardingLint.disable.iterator()
    while (iterator.hasNext()) {
      if (iterator.next() == "LocalB") {
        iterator.remove()
      }
    }
    assertThat(topLevelLint.disable).containsExactly("TopOnly2", "Shared", "LocalA", "LocalC")

    // retainAll removes only local entries not in the retained set, preserving TopOnly2/Shared
    forwardingLint.disable.retainAll(listOf("LocalA"))
    assertThat(topLevelLint.disable).containsExactly("TopOnly2", "Shared", "LocalA")

    // clear() removes only local entries, preserving TopOnly2/Shared
    forwardingLint.disable.clear()
    assertThat(forwardingLint.disable).isEmpty()
    assertThat(topLevelLint.disable).containsExactly("TopOnly2", "Shared")
  }

  @Test
  fun `forwards targetSdk Action and preview setters without overwriting on no-op block`() {
    val topLevelLint = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    topLevelLint.targetSdk = 35
    val forwardingLint = createKmpForwardingLint { topLevelLint }

    forwardingLint.targetSdk {
      // No version assigned (e.g., conditional that evaluated to false)
    }
    assertThat(topLevelLint.targetSdk).isEqualTo(35)

    forwardingLint.targetSdk(Action<TargetSdkSpec> { it.version = it.preview("Baklava") })
    assertThat(topLevelLint.targetSdkPreview).isEqualTo("Baklava")

    forwardingLint.targetSdkPreview = "CinnamonBun"
    assertThat(topLevelLint.targetSdkPreview).isEqualTo("CinnamonBun")

    forwardingLint.targetSdkPreview = null
    assertThat(topLevelLint.targetSdkPreview).isNull()
    assertThat(topLevelLint.targetSdk).isNull()

    forwardingLint.targetSdk = 34
    assertThat(topLevelLint.targetSdk).isEqualTo(34)
    forwardingLint.targetSdk { version = null }
    assertThat(topLevelLint.targetSdk).isNull()
  }

  @Test
  fun `Groovy set setters merge deltas without wiping top-level entries or flipping severities`() {
    val topLevelLint = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    topLevelLint.disable += "SettingsRule"
    topLevelLint.checkOnly += "OldIssue"
    val forwardingLint = createKmpForwardingLint { topLevelLint }

    // Simulates Groovy `disable += ['LocalRule']` -> setDisable(getDisable() + ['LocalRule'])
    forwardingLint.setDisable(forwardingLint.disable + "LocalRule")
    assertThat(topLevelLint.disable).containsExactly("SettingsRule", "LocalRule")

    // Simulates Groovy `disable -= ['LocalRule']` -> setDisable(getDisable() - ['LocalRule'])
    forwardingLint.setDisable(forwardingLint.disable - "LocalRule")
    assertThat(topLevelLint.disable).containsExactly("SettingsRule")

    // setCheckOnly merges with top-level entries rather than wiping them
    forwardingLint.setCheckOnly(listOf("NewApi"))
    assertThat(topLevelLint.checkOnly).containsExactly("OldIssue", "NewApi")

    // SeverityOverrideSet interaction: top-level overrides a previously-set nested severity, then a
    // no-op Groovy `-=` on the nested set must NOT re-send unchanged items and flip severity back.
    forwardingLint.error("IssueX")
    topLevelLint.disable += "IssueX"
    assertThat(topLevelLint.disable).contains("IssueX")
    assertThat(topLevelLint.error).doesNotContain("IssueX")

    forwardingLint.setError(forwardingLint.error - "NonExistent")
    assertThat(topLevelLint.disable).contains("IssueX")
    assertThat(topLevelLint.error).doesNotContain("IssueX")
  }

  @Test
  fun `enforces Lockable on scalars and sets and preserves remaining queue on drain failure`() {
    val topLevelLint = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    val forwardingLint = createKmpForwardingLint { topLevelLint }

    (topLevelLint as Lockable).lock()
    val targetLockedException = assertThrows(AgpDslLockedException::class.java) { forwardingLint.abortOnError = false }
    assertThat(targetLockedException)
      .hasMessageThat()
      .isEqualTo(
        "It is too late to set abortOnError\n" +
          "It has already been read to configure this project.\n" +
          "Consider either moving this call to be during evaluation,\n" +
          "or using the variant API."
      )
    assertThat(forwardingLint.abortOnError).isTrue()

    val unlockedTarget = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    val lockableForwarding = createKmpForwardingLint { unlockedTarget }
    lockableForwarding.disable += "BeforeLock"
    lockableForwarding.lock()

    val scalarLockedException = assertThrows(AgpDslLockedException::class.java) { lockableForwarding.abortOnError = false }
    assertThat(scalarLockedException)
      .hasMessageThat()
      .isEqualTo(
        "It is too late to set abortOnError\n" +
          "It has already been read to configure this project.\n" +
          "Consider either moving this call to be during evaluation,\n" +
          "or using the variant API."
      )

    val setAddLockedException = assertThrows(AgpDslLockedException::class.java) { lockableForwarding.disable += "AfterLock" }
    assertThat(setAddLockedException)
      .hasMessageThat()
      .isEqualTo(
        "It is too late to modify disable\n" +
          "It has already been read to configure this project.\n" +
          "Consider either moving this call to be during evaluation,\n" +
          "or using the variant API."
      )

    val setSetterLockedException = assertThrows(AgpDslLockedException::class.java) { lockableForwarding.setDisable(listOf("AfterLock")) }
    assertThat(setSetterLockedException)
      .hasMessageThat()
      .isEqualTo(
        "It is too late to modify disable\n" +
          "It has already been read to configure this project.\n" +
          "Consider either moving this call to be during evaluation,\n" +
          "or using the variant API."
      )

    val iterator = lockableForwarding.disable.iterator()
    assertThat(iterator.next()).isEqualTo("BeforeLock")
    val iteratorLockedException = assertThrows(AgpDslLockedException::class.java) { iterator.remove() }
    assertThat(iteratorLockedException)
      .hasMessageThat()
      .isEqualTo(
        "It is too late to modify disable\n" +
          "It has already been read to configure this project.\n" +
          "Consider either moving this call to be during evaluation,\n" +
          "or using the variant API."
      )
    assertThat(unlockedTarget.abortOnError).isTrue()
    assertThat(unlockedTarget.disable).containsExactly("BeforeLock")

    // Drain failure into a locked target does not silently discard queued actions
    var deferredTarget: Lint? = null
    val queuedForwarding = createKmpForwardingLint { deferredTarget }
    queuedForwarding.abortOnError = false
    queuedForwarding.quiet = true
    val lockedTarget = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    (lockedTarget as Lockable).lock()
    assertThrows(AgpDslLockedException::class.java) { queuedForwarding.applyPendingActions(lockedTarget) }

    // Replaying against an unlocked target still executes the preserved queue
    val freshTarget = dslServices.newDecoratedInstance(LintImpl::class.java, dslServices)
    queuedForwarding.applyPendingActions(freshTarget)
    assertThat(freshTarget.abortOnError).isFalse()
    assertThat(freshTarget.quiet).isTrue()
  }

  @Test
  fun `exposes all public DSL method signatures of decorated LintImpl`() {
    val decoratedLintClass = androidPluginDslDecorator.decorate(LintImpl::class.java)
    val objectSignatures = Any::class.java.methods.map { "${it.name}(${it.parameterTypes.joinToString(",") { t -> t.name }})" }.toSet()

    fun Class<*>.dslMethodSignatures(): Set<String> =
      methods
        .filterNot { it.isSynthetic || it.isBridge || it.name.contains('$') || it.name.startsWith("set_") }
        .map { "${it.name}(${it.parameterTypes.joinToString(",") { t -> t.name }})" }
        .filterNot { it in objectSignatures }
        .toSet()

    assertThat(KmpForwardingLint::class.java.dslMethodSignatures()).containsAtLeastElementsIn(decoratedLintClass.dslMethodSignatures())
  }
}
