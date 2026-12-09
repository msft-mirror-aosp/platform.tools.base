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
package com.android.adblib.conformance

import com.android.adblib.conformance.proto.ErrorKind
import com.android.adblib.conformance.proto.HarnessError
import com.android.adblib.conformance.proto.HarnessEvent
import com.android.adblib.conformance.proto.Int32Response
import com.android.adblib.conformance.proto.OkResponse
import com.android.adblib.conformance.proto.OptionalStringResponse
import com.android.adblib.conformance.proto.PairResult
import com.android.adblib.conformance.support.AllowedErrorKinds
import com.android.adblib.conformance.support.ConformanceDiff
import com.android.adblib.conformance.support.ConformanceOptions
import com.android.adblib.conformance.support.RecordedOperation
import com.android.adblib.conformance.support.RunNormalizer
import com.android.adblib.conformance.support.RunTranscript
import com.android.adblib.conformance.support.ServerDiffMode
import org.junit.Assert.fail
import org.junit.Test

/** Unit tests verifying [ConformanceDiff] catches genuine divergences and normalizes noise. */
class ConformanceSupportTest {

  @Test
  fun ephemeralPortsAndDebugMessagesNormalizeCleanly() {
    val normA = RunNormalizer().apply { registerEphemeralPort("51001") }
    val normB = RunNormalizer().apply { registerEphemeralPort("52999") }

    val opA =
      RecordedOperation(
        callIndex = 1,
        opName = "hostForward",
        rawEvents =
          mutableListOf(
            HarnessEvent.newBuilder()
              .setRequestId(10)
              .setOk(OkResponse.newBuilder().setOptionalString(OptionalStringResponse.newBuilder().setValue("51001")))
              .build()
          ),
      )
    val opB =
      RecordedOperation(
        callIndex = 1,
        opName = "hostForward",
        rawEvents =
          mutableListOf(
            HarnessEvent.newBuilder()
              .setRequestId(99)
              .setOk(OkResponse.newBuilder().setOptionalString(OptionalStringResponse.newBuilder().setValue("52999")))
              .build()
          ),
      )

    val errA =
      RecordedOperation(
        callIndex = 2,
        opName = "hostVersion",
        rawEvents =
          mutableListOf(
            HarnessEvent.newBuilder()
              .setError(
                HarnessError.newBuilder().setKind(ErrorKind.ERROR_KIND_IO).setDebugMessage("ConnectException: Connection refused (linux)")
              )
              .build()
          ),
      )
    val errB =
      RecordedOperation(
        callIndex = 2,
        opName = "hostVersion",
        rawEvents =
          mutableListOf(
            HarnessEvent.newBuilder()
              .setError(
                HarnessError.newBuilder()
                  .setKind(ErrorKind.ERROR_KIND_IO)
                  .setDebugMessage("std::io::Error: connection refused (os error 111)")
              )
              .build()
          ),
      )

    val tA =
      RunTranscript(
        implLabel = "KOTLIN",
        operations = mapOf(1 to opA, 2 to errA),
        receivedRequests = listOf("host:forward:tcp:0;tcp:4000", "host:killforward:tcp:51001"),
        checkpoints = emptyList(),
        normalizer = normA,
      )
    val tB =
      RunTranscript(
        implLabel = "RUST",
        operations = mapOf(1 to opB, 2 to errB),
        receivedRequests = listOf("host:forward:tcp:0;tcp:4000", "host:killforward:tcp:52999"),
        checkpoints = emptyList(),
        normalizer = normB,
      )

    ConformanceDiff.assertEquivalent(tA, tB, ConformanceOptions())
  }

  @Test
  fun structuredErrorFieldMismatchFailsDiff() {
    val tA =
      RunTranscript(
        implLabel = "KOTLIN",
        operations =
          mapOf(
            1 to
              RecordedOperation(
                1,
                "hostVersion",
                rawEvents =
                  mutableListOf(
                    HarnessEvent.newBuilder()
                      .setError(
                        HarnessError.newBuilder().setKind(ErrorKind.ERROR_KIND_HOST_FAIL).setService("host:version").setFailMessage("boom")
                      )
                      .build()
                  ),
              )
          ),
        receivedRequests = listOf("host:version"),
        checkpoints = emptyList(),
        normalizer = RunNormalizer(),
      )
    val tB =
      RunTranscript(
        implLabel = "RUST",
        operations =
          mapOf(
            1 to
              RecordedOperation(
                1,
                "hostVersion",
                rawEvents =
                  mutableListOf(
                    HarnessEvent.newBuilder()
                      .setError(
                        HarnessError.newBuilder()
                          .setKind(ErrorKind.ERROR_KIND_HOST_FAIL)
                          .setService("host:version")
                          .setFailMessage("different-boom")
                      )
                      .build()
                  ),
              )
          ),
        receivedRequests = listOf("host:version"),
        checkpoints = emptyList(),
        normalizer = RunNormalizer(),
      )

    try {
      ConformanceDiff.assertEquivalent(tA, tB, ConformanceOptions())
      fail("Expected AssertionError when failMessage diverges")
    } catch (_: AssertionError) {
      // Expected
    }
  }

  @Test
  fun serverReceivedRequestsOrderMismatchFailsDiff() {
    val okOp =
      RecordedOperation(
        1,
        "hostVersion",
        rawEvents =
          mutableListOf(
            HarnessEvent.newBuilder().setOk(OkResponse.newBuilder().setInt32Value(Int32Response.newBuilder().setValue(40))).build()
          ),
      )
    val tA = RunTranscript("KOTLIN", mapOf(1 to okOp), listOf("host:version"), emptyList(), RunNormalizer())
    val tB =
      RunTranscript(
        "RUST",
        mapOf(1 to okOp),
        listOf("host:version", "host:version"),
        emptyList(),
        RunNormalizer(),
      )

    try {
      ConformanceDiff.assertEquivalent(tA, tB, ConformanceOptions(ServerDiffMode.ORDERED))
      fail("Expected AssertionError when receivedRequests diverge")
    } catch (_: AssertionError) {
      // Expected
    }
  }

  @Test
  fun allowErrorKindsPermitsDeclaredWireRace() {
    val allowed =
      AllowedErrorKinds(
        kinds = setOf(ErrorKind.ERROR_KIND_DEVICE_FAIL, ErrorKind.ERROR_KIND_IO),
        reason = "SND2 rejection may close socket mid-write",
      )
    val opA =
      RecordedOperation(
        1,
        "syncSendV2",
        allowErrorKinds = allowed,
        rawEvents =
          mutableListOf(HarnessEvent.newBuilder().setError(HarnessError.newBuilder().setKind(ErrorKind.ERROR_KIND_DEVICE_FAIL)).build()),
      )
    val opB =
      RecordedOperation(
        1,
        "syncSendV2",
        allowErrorKinds = allowed,
        rawEvents = mutableListOf(HarnessEvent.newBuilder().setError(HarnessError.newBuilder().setKind(ErrorKind.ERROR_KIND_IO)).build()),
      )

    ConformanceDiff.assertEquivalent(
      RunTranscript("KOTLIN", mapOf(1 to opA), emptyList(), emptyList(), RunNormalizer()),
      RunTranscript("RUST", mapOf(1 to opB), emptyList(), emptyList(), RunNormalizer()),
      ConformanceOptions(),
    )
  }

  @Test
  fun pairGuidNormalizesWhileValidatingParsingConsistency() {
    val pairEvent = { guid: String, rawGuid: String ->
      HarnessEvent.newBuilder()
        .setOk(
          OkResponse.newBuilder()
            .setPairResult(
              PairResult.newBuilder()
                .setSuccess(true)
                .setDeviceAddress("foo:11")
                .setServiceGuid(guid)
                .setRawText("Successfully paired to foo:11 [guid=$rawGuid]\n")
            )
        )
        .build()
    }

    val okA =
      RunTranscript(
        "KOTLIN",
        mapOf(1 to RecordedOperation(1, "hostPair", rawEvents = mutableListOf(pairEvent("uuid-1", "uuid-1")))),
        emptyList(),
        emptyList(),
        RunNormalizer(),
      )
    val okB =
      RunTranscript(
        "RUST",
        mapOf(1 to RecordedOperation(1, "hostPair", rawEvents = mutableListOf(pairEvent("uuid-2", "uuid-2")))),
        emptyList(),
        emptyList(),
        RunNormalizer(),
      )
    ConformanceDiff.assertEquivalent(okA, okB, ConformanceOptions())

    // If an implementation mis-parses the guid from raw_text, canonicalization must still fail.
    val badB =
      RunTranscript(
        "RUST",
        mapOf(1 to RecordedOperation(1, "hostPair", rawEvents = mutableListOf(pairEvent("wrong", "uuid-2")))),
        emptyList(),
        emptyList(),
        RunNormalizer(),
      )
    try {
      ConformanceDiff.assertEquivalent(okA, badB, ConformanceOptions())
      fail("Expected AssertionError when parsed service_guid does not match raw_text guid")
    } catch (_: AssertionError) {
      // Expected
    }
  }
}
