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
package com.android.adblib.conformance.support

/**
 * Runs a conformance scenario across all configured implementations and diffs their canonical transcripts and server-side received
 * requests.
 *
 * When only `KOTLIN` is configured (Step 2), the test executes twice (`KOTLIN#1` vs `KOTLIN#2`) to verify canonicalization and server diff
 * determinism before any Rust code exists. When `RUST` is enabled alongside `KOTLIN` (Step 3), it executes `[KOTLIN, RUST]` and diffs Rust
 * against Kotlin.
 */
object ConformanceRunner {

  const val IMPLS_PROPERTY = "adblib.conformance.impls"
  const val IMPLS_ENV_VAR = "ADBLIB_CONFORMANCE_IMPLS"

  fun configuredRuns(): List<Pair<String, HarnessImplementation>> {
    val raw = System.getenv(IMPLS_ENV_VAR)?.trim()?.takeIf { it.isNotEmpty() } ?: System.getProperty(IMPLS_PROPERTY)?.trim()
    val impls =
      if (raw.isNullOrEmpty()) {
        listOf(HarnessImplementation.KOTLIN)
      } else {
        raw.split(",").map { token ->
          HarnessImplementation.valueOf(token.trim().uppercase())
        }
      }
    require(impls.isNotEmpty()) { "$IMPLS_PROPERTY must specify at least one implementation" }
    return if (impls.size == 1 && impls[0] == HarnessImplementation.KOTLIN) {
      // Kotlin-vs-Kotlin self-check proves canonicalization determinism in Step 2.
      listOf("KOTLIN#1" to HarnessImplementation.KOTLIN, "KOTLIN#2" to HarnessImplementation.KOTLIN)
    } else {
      impls.map { it.name to it }
    }
  }

  fun run(
    options: ConformanceOptions = ConformanceOptions(),
    scenario: (ConformanceContext) -> Unit,
  ) {
    val runs = configuredRuns()
    val transcripts = ArrayList<RunTranscript>(runs.size)

    for ((label, impl) in runs) {
      val client = HarnessClient.shared(impl)
      var ctxRef: ConformanceContext? = null
      FakeAdbHandle(onPortChanged = { newPort -> ctxRef?.updateSessionPort(newPort) }).use { fakeAdb ->
        val ctx = ConformanceContext(label, client, fakeAdb, options)
        ctxRef = ctx
        try {
          scenario(ctx)
          // Close session first so any in-flight teardown completes before reading server logs.
          ctx.closeSession()
          val received = fakeAdb.receivedRequests()
          transcripts.add(ctx.buildTranscript(received))
        } catch (t: Throwable) {
          throw AssertionError("Conformance run [$label] failed: ${t.message}", t)
        } finally {
          ctx.close()
        }
      }
    }

    val reference = transcripts[0]
    for (i in 1 until transcripts.size) {
      ConformanceDiff.assertEquivalent(reference, transcripts[i], options)
    }
  }
}

/** Top-level helper for conformance test methods. */
fun conformanceTest(
  serverDiffMode: ServerDiffMode = ServerDiffMode.ORDERED,
  connectTimeoutMs: Long = 0L,
  trackDevicesRetryDelayMs: Long = 0L,
  amServiceTimeoutMs: Long = 0L,
  amServiceRetryDelayMs: Long = 0L,
  pmServiceTimeoutMs: Long = 0L,
  pmServiceRetryDelayMs: Long = 0L,
  overrideUtcNowEpochSecs: Long? = null,
  scenario: (ConformanceContext) -> Unit,
) {
  ConformanceRunner.run(
    ConformanceOptions(
      serverDiffMode = serverDiffMode,
      connectTimeoutMs = connectTimeoutMs,
      trackDevicesRetryDelayMs = trackDevicesRetryDelayMs,
      amServiceTimeoutMs = amServiceTimeoutMs,
      amServiceRetryDelayMs = amServiceRetryDelayMs,
      pmServiceTimeoutMs = pmServiceTimeoutMs,
      pmServiceRetryDelayMs = pmServiceRetryDelayMs,
      overrideUtcNowEpochSecs = overrideUtcNowEpochSecs,
    ),
    scenario,
  )
}
