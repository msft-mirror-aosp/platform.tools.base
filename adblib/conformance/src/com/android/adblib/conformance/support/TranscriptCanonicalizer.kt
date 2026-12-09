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

import com.android.adblib.conformance.proto.AppProcessList
import com.android.adblib.conformance.proto.DeviceList
import com.android.adblib.conformance.proto.DevicePropertyList
import com.android.adblib.conformance.proto.DirectoryEntryList
import com.android.adblib.conformance.proto.DirectoryEntryV2List
import com.android.adblib.conformance.proto.ErrorKind
import com.android.adblib.conformance.proto.ErrorLine
import com.android.adblib.conformance.proto.ForwardSocketList
import com.android.adblib.conformance.proto.HarnessError
import com.android.adblib.conformance.proto.HarnessEvent
import com.android.adblib.conformance.proto.MdnsServiceList
import com.android.adblib.conformance.proto.MdnsServices
import com.android.adblib.conformance.proto.OkResponse
import com.android.adblib.conformance.proto.OptionalStringResponse
import com.android.adblib.conformance.proto.ReverseSocketList
import com.android.adblib.conformance.proto.StreamItem
import com.android.adblib.conformance.proto.StringListResponse
import com.android.adblib.conformance.proto.TrackedDeviceListSnapshot
import com.android.adblib.conformance.proto.TrackerSnapshot
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert

/** Policy for diffing server-side `FakeAdbServer.receivedRequests` between runs. */
enum class ServerDiffMode {
  /** Exact ordered sequence match (default for sequential tests). */
  ORDERED,

  /** Multiset comparison after ignoring `host:track-devices*` keepalives (for concurrent or tracker-backed tests). */
  MULTISET_IGNORING_TRACK_DEVICES,

  /**
   * Centralized rule for cache-backed device calls (`availableFeatures`, `deviceProperties`, etc.): ignores asynchronous
   * `host:track-devices*` tracker probes, compares cacheable metadata queries (`:get-serialno`, `:features`, `getprop`, CR/LF probe) by
   * distinct set, and compares all foreground service requests by exact multiset multiplicity.
   */
  CACHE_BACKED_DEVICE_CALL,

  /** Skips `receivedRequests` diffing (use only when server state is unavailable). */
  SKIP,
}

/** Explicit opt-in for genuine ADB wire races where multiple [ErrorKind]s are valid. */
data class AllowedErrorKinds(val kinds: Set<ErrorKind>, val reason: String) {
  init {
    require(kinds.isNotEmpty()) { "AllowedErrorKinds.kinds must not be empty" }
    require(reason.isNotBlank()) { "AllowedErrorKinds.reason must be documented" }
  }
}

data class ConformanceOptions(
  val serverDiffMode: ServerDiffMode = ServerDiffMode.ORDERED,
  val connectTimeoutMs: Long = 0L,
  val trackDevicesRetryDelayMs: Long = 0L,
  val amServiceTimeoutMs: Long = 0L,
  val amServiceRetryDelayMs: Long = 0L,
  val pmServiceTimeoutMs: Long = 0L,
  val pmServiceRetryDelayMs: Long = 0L,
  val overrideUtcNowEpochSecs: Long? = null,
)

/**
 * Per-run normalizer replacing run-specific ephemeral values (ports, session IDs) with stable placeholders (`<EPHEMERAL_PORT_1>`,
 * `<ADB_PORT_1>`, etc.).
 */
class RunNormalizer {
  private val lock = Any()
  private var ephemeralPortSeq = 0
  private var adbPortSeq = 0
  private var pairGuidSeq = 0

  private val adbPorts = LinkedHashMap<String, String>()
  private val ephemeralPorts = LinkedHashMap<String, String>()
  private val pairGuids = LinkedHashMap<String, String>()

  fun registerAdbPort(port: Int) {
    if (port <= 0) return
    synchronized(lock) {
      val key = port.toString()
      if (!adbPorts.containsKey(key)) {
        adbPortSeq += 1
        adbPorts[key] = "<ADB_PORT_$adbPortSeq>"
      }
    }
  }

  fun registerEphemeralPort(port: String) {
    if (port.isBlank()) return
    synchronized(lock) {
      if (!ephemeralPorts.containsKey(port)) {
        ephemeralPortSeq += 1
        ephemeralPorts[port] = "<EPHEMERAL_PORT_$ephemeralPortSeq>"
      }
    }
  }

  fun registerPairGuid(guid: String) {
    if (guid.isBlank()) return
    synchronized(lock) {
      if (!pairGuids.containsKey(guid)) {
        pairGuidSeq += 1
        pairGuids[guid] = "<PAIR_GUID_$pairGuidSeq>"
      }
    }
  }

  fun normalizeString(input: String): String {
    if (input.isEmpty()) return input
    val combined =
      synchronized(lock) {
        // Keep adbPorts taking precedence over ephemeralPorts on accidental numerical collision;
        // pairGuids are 36-char strings so longest-first single-pass matching avoids corrupting them.
        val map = LinkedHashMap<String, String>()
        map.putAll(ephemeralPorts)
        map.putAll(adbPorts)
        map.putAll(pairGuids)
        map
      }
    if (combined.isEmpty()) return input
    val pattern =
      combined.keys
        .sortedByDescending { it.length }
        .joinToString("|") { key ->
          if (key.all { it.isDigit() }) {
            "(?<![0-9])${Regex.escape(key)}(?![0-9])"
          } else {
            Regex.escape(key)
          }
        }
    return Regex(pattern).replace(input) { match -> combined[match.value] ?: match.value }
  }
}

/**
 * Per-request canonical trace recorded during a single conformance run.
 *
 * Transcripts are partitioned by [callIndex] so concurrent request completion order does not cause spurious diffs.
 */
data class RecordedOperation(
  val callIndex: Int,
  val opName: String,
  val sortStringList: Boolean = false,
  val allowErrorKinds: AllowedErrorKinds? = null,
  val rawEvents: MutableList<HarnessEvent> = CopyOnWriteArrayList(),
)

data class RunTranscript(
  val implLabel: String,
  val operations: Map<Int, RecordedOperation>,
  val receivedRequests: List<String>,
  val checkpoints: List<Pair<String, String>>,
  val normalizer: RunNormalizer,
)

object TranscriptCanonicalizer {

  fun canonicalizeError(err: HarnessError, normalizer: RunNormalizer): HarnessError {
    // Strip diagnostic-only debug_message; preserve kind and all structured domain fields strictly.
    return err
      .toBuilder()
      .setService(normalizer.normalizeString(err.service))
      .setFailMessage(normalizer.normalizeString(err.failMessage))
      .setCommand(normalizer.normalizeString(err.command))
      .setErrorOutput(normalizer.normalizeString(err.errorOutput))
      .clearDebugMessage()
      .build()
  }

  fun canonicalizeEvent(
    event: HarnessEvent,
    sortStringList: Boolean,
    normalizer: RunNormalizer,
  ): HarnessEvent {
    val builder = event.toBuilder().setRequestId(0L)
    when (event.payloadCase) {
      HarnessEvent.PayloadCase.ERROR -> {
        builder.setError(canonicalizeError(event.error, normalizer))
      }
      HarnessEvent.PayloadCase.OK -> {
        builder.setOk(canonicalizeOk(event.ok, sortStringList, normalizer))
      }
      HarnessEvent.PayloadCase.STREAM_ITEM -> {
        builder.setStreamItem(canonicalizeStreamItem(event.streamItem, normalizer))
      }
      HarnessEvent.PayloadCase.STREAM_END,
      HarnessEvent.PayloadCase.PAYLOAD_NOT_SET,
      null -> {}
    }
    return builder.build()
  }

  private fun canonicalizeOk(
    ok: OkResponse,
    sortStringList: Boolean,
    normalizer: RunNormalizer,
  ): OkResponse {
    val b = ok.toBuilder()
    when (ok.resultCase) {
      OkResponse.ResultCase.OPEN_SESSION -> {
        // Session IDs are harness-internal counters; normalize to 0.
        b.setOpenSession(ok.openSession.toBuilder().setSessionId(0L))
      }
      OkResponse.ResultCase.STRING_VALUE -> {
        b.setStringValue(ok.stringValue.toBuilder().setValue(normalizer.normalizeString(ok.stringValue.value)))
      }
      OkResponse.ResultCase.OPTIONAL_STRING -> {
        if (ok.optionalString.hasValue()) {
          b.setOptionalString(OptionalStringResponse.newBuilder().setValue(normalizer.normalizeString(ok.optionalString.value)))
        }
      }
      OkResponse.ResultCase.STRING_LIST -> {
        val values = ok.stringList.valuesList.map { normalizer.normalizeString(it) }.let { if (sortStringList) it.sorted() else it }
        b.setStringList(StringListResponse.newBuilder().addAllValues(values))
      }
      OkResponse.ResultCase.DEVICE_LIST -> {
        b.setDeviceList(canonicalizeDeviceList(ok.deviceList, normalizer))
      }
      OkResponse.ResultCase.MDNS_SERVICE_LIST -> {
        b.setMdnsServiceList(canonicalizeMdnsServiceList(ok.mdnsServiceList, normalizer))
      }
      OkResponse.ResultCase.FORWARD_SOCKET_LIST -> {
        b.setForwardSocketList(canonicalizeForwardSocketList(ok.forwardSocketList, normalizer))
      }
      OkResponse.ResultCase.REVERSE_SOCKET_LIST -> {
        b.setReverseSocketList(canonicalizeReverseSocketList(ok.reverseSocketList, normalizer))
      }
      OkResponse.ResultCase.DEVICE_PROPERTY_LIST -> {
        b.setDevicePropertyList(canonicalizeDevicePropertyList(ok.devicePropertyList))
      }
      OkResponse.ResultCase.TRACKER_SNAPSHOT -> {
        b.setTrackerSnapshot(canonicalizeTrackerSnapshot(ok.trackerSnapshot))
      }
      OkResponse.ResultCase.CONNECTED_DEVICE_HANDLE -> {
        // Handle IDs are harness-internal counters; normalize to 0.
        b.setConnectedDeviceHandle(ok.connectedDeviceHandle.toBuilder().setHandleId(0L))
      }
      OkResponse.ResultCase.SYNC_HANDLE -> {
        b.setSyncHandle(ok.syncHandle.toBuilder().setSyncHandleId(0L))
      }
      OkResponse.ResultCase.SYNC_LIST -> {
        val sorted = ok.syncList.entriesList.sortedBy { it.fileName }
        b.setSyncList(DirectoryEntryList.newBuilder().addAllEntries(sorted))
      }
      OkResponse.ResultCase.SYNC_LIST_V2 -> {
        val sorted = ok.syncListV2.entriesList.sortedBy { it.fileName }
        b.setSyncListV2(DirectoryEntryV2List.newBuilder().addAllEntries(sorted))
      }
      OkResponse.ResultCase.PAIR_RESULT -> {
        val pair = ok.pairResult
        if (pair.hasServiceGuid()) {
          normalizer.registerPairGuid(pair.serviceGuid)
        }
        val pairBuilder = pair.toBuilder().setRawText(normalizer.normalizeString(pair.rawText))
        if (pair.hasServiceGuid()) {
          pairBuilder.setServiceGuid(normalizer.normalizeString(pair.serviceGuid))
        }
        if (pair.hasDeviceAddress()) {
          pairBuilder.setDeviceAddress(normalizer.normalizeString(pair.deviceAddress))
        }
        b.setPairResult(pairBuilder)
      }
      else -> {}
    }
    return b.build()
  }

  private fun canonicalizeStreamItem(item: StreamItem, normalizer: RunNormalizer): StreamItem {
    val b = item.toBuilder()
    when (item.itemCase) {
      StreamItem.ItemCase.DEVICE_LIST -> {
        b.setDeviceList(canonicalizeDeviceList(item.deviceList, normalizer))
      }
      StreamItem.ItemCase.MDNS_SERVICES -> {
        b.setMdnsServices(canonicalizeMdnsServices(item.mdnsServices))
      }
      StreamItem.ItemCase.APP_PROCESS_LIST -> {
        b.setAppProcessList(canonicalizeAppProcessList(item.appProcessList))
      }
      StreamItem.ItemCase.TRACKER_SNAPSHOT -> {
        b.setTrackerSnapshot(canonicalizeTrackerSnapshot(item.trackerSnapshot))
      }
      StreamItem.ItemCase.TRACKED_DEVICE_LIST -> {
        b.setTrackedDeviceList(canonicalizeTrackedDeviceList(item.trackedDeviceList))
      }
      StreamItem.ItemCase.DEVICE_INFO,
      StreamItem.ItemCase.SHELL_LINE,
      StreamItem.ItemCase.ITEM_NOT_SET,
      null -> {}
    }
    return b.build()
  }

  private fun canonicalizeErrorLines(lines: List<ErrorLine>): List<ErrorLine> {
    // Strip locally generated error message prose; keep exact line_index and raw_line_text.
    return lines.map { it.toBuilder().clearMessage().build() }.sortedWith(compareBy<ErrorLine> { it.lineIndex }.thenBy { it.rawLineText })
  }

  fun canonicalizeDeviceList(list: DeviceList, normalizer: RunNormalizer = RunNormalizer()): DeviceList {
    val sortedEntries =
      list.entriesList
        .map { it.toBuilder().setSerialNumber(normalizer.normalizeString(it.serialNumber)).build() }
        .sortedWith(compareBy<com.android.adblib.conformance.proto.DeviceInfo> { it.serialNumber }.thenBy { it.transportId })
    return DeviceList.newBuilder().addAllEntries(sortedEntries).addAllErrors(canonicalizeErrorLines(list.errorsList)).build()
  }

  private fun canonicalizeMdnsServiceList(list: MdnsServiceList, normalizer: RunNormalizer): MdnsServiceList {
    val sortedEntries =
      list.entriesList
        .map {
          it.toBuilder()
            .setInstanceName(normalizer.normalizeString(it.instanceName))
            .setServiceName(normalizer.normalizeString(it.serviceName))
            .setDeviceAddress(normalizer.normalizeString(it.deviceAddress))
            .build()
        }
        .sortedWith(
          compareBy<com.android.adblib.conformance.proto.MdnsServiceInfo> { it.instanceName }
            .thenBy { it.serviceName }
            .thenBy { it.deviceAddress }
        )
    return MdnsServiceList.newBuilder().addAllEntries(sortedEntries).addAllErrors(canonicalizeErrorLines(list.errorsList)).build()
  }

  fun canonicalizeMdnsServices(services: MdnsServices): MdnsServices {
    val tcp =
      services.tcpMdnsServicesList.sortedWith(
        compareBy(
          { it.mdnsService.serviceInstanceName.instance },
          { it.mdnsService.serviceInstanceName.service },
          { it.mdnsService.ipv4 },
          { it.mdnsService.port },
        )
      )
    val tls =
      services.tlsMdnsServicesList.sortedWith(
        compareBy(
          { it.service.serviceInstanceName.instance },
          { it.service.serviceInstanceName.service },
          { it.service.ipv4 },
          { it.service.port },
        )
      )
    val pairing =
      services.pairingMdnsServicesList.sortedWith(
        compareBy(
          { it.mdnsService.serviceInstanceName.instance },
          { it.mdnsService.serviceInstanceName.service },
          { it.mdnsService.ipv4 },
          { it.mdnsService.port },
        )
      )
    return MdnsServices.newBuilder().addAllTcpMdnsServices(tcp).addAllTlsMdnsServices(tls).addAllPairingMdnsServices(pairing).build()
  }

  private fun canonicalizeForwardSocketList(
    list: ForwardSocketList,
    normalizer: RunNormalizer,
  ): ForwardSocketList {
    val entries =
      list.entriesList
        .map {
          it.toBuilder().setLocal(normalizer.normalizeString(it.local)).setRemote(normalizer.normalizeString(it.remote)).build()
        }
        .sortedWith(compareBy({ it.deviceSerial }, { it.local }, { it.remote }))
    return ForwardSocketList.newBuilder().addAllEntries(entries).addAllErrors(canonicalizeErrorLines(list.errorsList)).build()
  }

  private fun canonicalizeReverseSocketList(
    list: ReverseSocketList,
    normalizer: RunNormalizer,
  ): ReverseSocketList {
    val entries =
      list.entriesList
        .map {
          it.toBuilder().setRemote(normalizer.normalizeString(it.remote)).setLocal(normalizer.normalizeString(it.local)).build()
        }
        .sortedWith(compareBy({ it.transportName }, { it.remote }, { it.local }))
    return ReverseSocketList.newBuilder().addAllEntries(entries).addAllErrors(canonicalizeErrorLines(list.errorsList)).build()
  }

  private fun canonicalizeDevicePropertyList(list: DevicePropertyList): DevicePropertyList {
    val entries = list.entriesList.sortedWith(compareBy({ it.name }, { it.value }))
    return DevicePropertyList.newBuilder().addAllEntries(entries).build()
  }

  fun canonicalizeAppProcessList(list: AppProcessList): AppProcessList {
    val entries = list.entriesList.sortedBy { it.pid }
    return AppProcessList.newBuilder().addAllEntries(entries).build()
  }

  private fun canonicalizeTrackerSnapshot(snapshot: TrackerSnapshot): TrackerSnapshot {
    val sorted =
      snapshot.devicesList.sortedWith(
        compareBy<com.android.adblib.conformance.proto.DeviceInfo> { it.serialNumber }.thenBy { it.transportId }
      )
    return snapshot.toBuilder().clearDevices().addAllDevices(sorted).build()
  }

  private fun canonicalizeTrackedDeviceList(snapshot: TrackedDeviceListSnapshot): TrackedDeviceListSnapshot {
    // Normalize connection_id to 0 because retry attempt count during server restart can vary by 1.
    return snapshot.toBuilder().setDeviceList(canonicalizeDeviceList(snapshot.deviceList)).setConnectionId(0).build()
  }
}

/** Differential oracle comparing two [RunTranscript]s (Kotlin-vs-Kotlin or Kotlin-vs-Rust). */
object ConformanceDiff {

  fun assertEquivalent(
    reference: RunTranscript,
    candidate: RunTranscript,
    options: ConformanceOptions,
  ) {
    Assert.assertEquals(
      "Operation index set diverged between ${reference.implLabel} and ${candidate.implLabel}",
      reference.operations.keys.sorted(),
      candidate.operations.keys.sorted(),
    )

    for (callIndex in reference.operations.keys.sorted()) {
      val refOp = reference.operations.getValue(callIndex)
      val candOp = candidate.operations.getValue(callIndex)
      Assert.assertEquals(
        "Operation #$callIndex name diverged between ${reference.implLabel} and ${candidate.implLabel}",
        refOp.opName,
        candOp.opName,
      )
      diffOperationEvents(reference, candidate, refOp, candOp)
    }

    Assert.assertEquals(
      "Checkpoints diverged between ${reference.implLabel} and ${candidate.implLabel}",
      reference.checkpoints,
      candidate.checkpoints,
    )

    diffServerRequests(reference, candidate, options.serverDiffMode)
  }

  private fun diffOperationEvents(
    reference: RunTranscript,
    candidate: RunTranscript,
    refOp: RecordedOperation,
    candOp: RecordedOperation,
  ) {
    val refCanonical =
      refOp.rawEvents.map {
        TranscriptCanonicalizer.canonicalizeEvent(it, refOp.sortStringList, reference.normalizer)
      }
    val candCanonical =
      candOp.rawEvents.map {
        TranscriptCanonicalizer.canonicalizeEvent(it, candOp.sortStringList, candidate.normalizer)
      }

    // Handle narrow explicit allowErrorKinds opt-in on unary/terminal errors.
    val allowed = refOp.allowErrorKinds ?: candOp.allowErrorKinds
    if (
      allowed != null &&
        refCanonical.size == 1 &&
        candCanonical.size == 1 &&
        refCanonical[0].payloadCase == HarnessEvent.PayloadCase.ERROR &&
        candCanonical[0].payloadCase == HarnessEvent.PayloadCase.ERROR
    ) {
      val refKind = refCanonical[0].error.kind
      val candKind = candCanonical[0].error.kind
      Assert.assertTrue(
        "Op #${refOp.callIndex} (${refOp.opName}) ${reference.implLabel} returned $refKind " +
          "not in allowed ${allowed.kinds} (${allowed.reason})",
        refKind in allowed.kinds,
      )
      Assert.assertTrue(
        "Op #${candOp.callIndex} (${candOp.opName}) ${candidate.implLabel} returned $candKind " +
          "not in allowed ${allowed.kinds} (${allowed.reason})",
        candKind in allowed.kinds,
      )
      if (refKind == candKind) {
        val refNoKind = refCanonical[0].error.toBuilder().clearKind().build()
        val candNoKind = candCanonical[0].error.toBuilder().clearKind().build()
        Assert.assertEquals(
          "Structured HarnessError fields diverged for op #${refOp.callIndex} (${refOp.opName}) " +
            "between ${reference.implLabel} and ${candidate.implLabel}",
          refNoKind,
          candNoKind,
        )
      }
      return
    }

    Assert.assertEquals(
      "Canonical transcript diverged for op #${refOp.callIndex} (${refOp.opName}) " +
        "between ${reference.implLabel} and ${candidate.implLabel}.\n" +
        "${reference.implLabel} raw: ${refOp.rawEvents}\n" +
        "${candidate.implLabel} raw: ${candOp.rawEvents}",
      refCanonical,
      candCanonical,
    )
  }

  private fun diffServerRequests(
    reference: RunTranscript,
    candidate: RunTranscript,
    mode: ServerDiffMode,
  ) {
    val refReqs = reference.receivedRequests.map { reference.normalizer.normalizeString(it) }
    val candReqs = candidate.receivedRequests.map { candidate.normalizer.normalizeString(it) }

    when (mode) {
      ServerDiffMode.SKIP -> return
      ServerDiffMode.ORDERED -> {
        Assert.assertEquals(
          "Server receivedRequests diverged (ORDERED) between ${reference.implLabel} and ${candidate.implLabel}",
          refReqs,
          candReqs,
        )
      }
      ServerDiffMode.MULTISET_IGNORING_TRACK_DEVICES -> {
        val isTrackDevices = { req: String -> req.startsWith("host:track-devices") }
        val refFiltered = refReqs.filterNot(isTrackDevices).sorted()
        val candFiltered = candReqs.filterNot(isTrackDevices).sorted()
        Assert.assertEquals(
          "Server receivedRequests diverged (MULTISET) between ${reference.implLabel} and ${candidate.implLabel}",
          refFiltered,
          candFiltered,
        )
      }
      ServerDiffMode.CACHE_BACKED_DEVICE_CALL -> {
        val isTrack = { req: String -> req.startsWith("host:track-devices") }
        val isCacheableMetadata = { req: String ->
          req.endsWith(":get-serialno") ||
            req.endsWith(":features") ||
            req == "host:host-features" ||
            req == "shell:getprop" ||
            req == "shell,v2:getprop" ||
            req == "exec:getprop" ||
            req.startsWith("shell:echo ") ||
            req.startsWith("shell,v2:echo ") ||
            req.startsWith("exec:echo ")
        }
        val refNoTrack = refReqs.filterNot(isTrack)
        val candNoTrack = candReqs.filterNot(isTrack)
        val isTransportSwitch = { req: String ->
          req.startsWith("host:transport:") ||
            req.startsWith("host:transport-id:") ||
            req == "host:transport-usb" ||
            req == "host:transport-local" ||
            req == "host:transport-any" ||
            req.startsWith("host:tport:")
        }
        fun partition(reqs: List<String>): Pair<List<String>, List<String>> {
          val meta = mutableListOf<String>()
          val fg = mutableListOf<String>()
          var i = 0
          while (i < reqs.size) {
            val req = reqs[i]
            if (isTransportSwitch(req) && i + 1 < reqs.size && isCacheableMetadata(reqs[i + 1])) {
              meta.add(req)
              meta.add(reqs[i + 1])
              i += 2
            } else if (isCacheableMetadata(req)) {
              meta.add(req)
              i += 1
            } else {
              fg.add(req)
              i += 1
            }
          }
          return meta.distinct().sorted() to fg.sorted()
        }
        val (refMeta, refFg) = partition(refNoTrack)
        val (candMeta, candFg) = partition(candNoTrack)
        // Cacheable metadata queries (and their immediately paired transport switches) may be satisfied from cache; compare distinct sets.
        Assert.assertEquals(
          "Cache-backed metadata requests diverged between ${reference.implLabel} and ${candidate.implLabel}",
          refMeta,
          candMeta,
        )
        // Non-cacheable foreground service requests (and their transport switches) must match with exact multiset multiplicity.
        Assert.assertEquals(
          "Cache-backed foreground requests diverged between ${reference.implLabel} and ${candidate.implLabel}",
          refFg,
          candFg,
        )
      }
    }
  }
}
