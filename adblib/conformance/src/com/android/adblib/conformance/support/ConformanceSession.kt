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

import com.android.adblib.conformance.proto.CloseSessionRequest
import com.android.adblib.conformance.proto.DeviceInfoFormat
import com.android.adblib.conformance.proto.DeviceList
import com.android.adblib.conformance.proto.DeviceSelector
import com.android.adblib.conformance.proto.DeviceState
import com.android.adblib.conformance.proto.EmptyResponse
import com.android.adblib.conformance.proto.ForwardSocketList
import com.android.adblib.conformance.proto.HarnessError
import com.android.adblib.conformance.proto.HarnessEvent
import com.android.adblib.conformance.proto.HarnessRequest
import com.android.adblib.conformance.proto.HostAvailableFeaturesRequest
import com.android.adblib.conformance.proto.HostConnectRequest
import com.android.adblib.conformance.proto.HostDeviceFeaturesRequest
import com.android.adblib.conformance.proto.HostDevicesRequest
import com.android.adblib.conformance.proto.HostDisconnectRequest
import com.android.adblib.conformance.proto.HostFeaturesRequest
import com.android.adblib.conformance.proto.HostForwardRequest
import com.android.adblib.conformance.proto.HostGetDevPathRequest
import com.android.adblib.conformance.proto.HostGetSerialNoRequest
import com.android.adblib.conformance.proto.HostGetStateRequest
import com.android.adblib.conformance.proto.HostHasAvailableFeatureRequest
import com.android.adblib.conformance.proto.HostIsKnownDeviceRequest
import com.android.adblib.conformance.proto.HostKillForwardAllRequest
import com.android.adblib.conformance.proto.HostKillForwardRequest
import com.android.adblib.conformance.proto.HostKillRequest
import com.android.adblib.conformance.proto.HostListForwardRequest
import com.android.adblib.conformance.proto.HostMdnsCheckRequest
import com.android.adblib.conformance.proto.HostMdnsServicesRequest
import com.android.adblib.conformance.proto.HostPairRequest
import com.android.adblib.conformance.proto.HostServerStatusRequest
import com.android.adblib.conformance.proto.HostTrackDevicesRequest
import com.android.adblib.conformance.proto.HostTrackMdnsServicesRequest
import com.android.adblib.conformance.proto.HostVersionRequest
import com.android.adblib.conformance.proto.HostWaitForRequest
import com.android.adblib.conformance.proto.MdnsCheckResult
import com.android.adblib.conformance.proto.MdnsServiceList
import com.android.adblib.conformance.proto.MdnsServices
import com.android.adblib.conformance.proto.OkResponse
import com.android.adblib.conformance.proto.OpenSessionRequest
import com.android.adblib.conformance.proto.PairResult
import com.android.adblib.conformance.proto.ServerStatus
import com.android.adblib.conformance.proto.SocketSpec
import com.android.adblib.conformance.proto.StreamItem
import com.android.adblib.conformance.proto.UpdateSessionPortRequest
import com.android.adblib.conformance.proto.WaitForState
import com.android.adblib.conformance.proto.WaitForTransport
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

sealed class HarnessOutcome<out T> {
  data class Ok<T>(val value: T) : HarnessOutcome<T>()

  data class Err(val error: HarnessError) : HarnessOutcome<Nothing>()

  fun expectOk(): T =
    when (this) {
      is Ok -> value
      is Err -> throw AssertionError("Expected Ok outcome, but got error ${error.kind} (${error.debugMessage})")
    }

  fun expectError(): HarnessError =
    when (this) {
      is Err -> error
      is Ok -> throw AssertionError("Expected Error outcome, but got Ok($value)")
    }
}

/** Concise builders for proto [DeviceSelector]s. */
object Selectors {
  fun serial(serialNumber: String, withTransportId: Boolean = false): DeviceSelector =
    DeviceSelector.newBuilder().setSerialNumber(serialNumber).setWithTransportId(withTransportId).build()

  fun transportId(id: Long): DeviceSelector = DeviceSelector.newBuilder().setTransportId(id).build()

  fun usb(withTransportId: Boolean = false): DeviceSelector =
    DeviceSelector.newBuilder().setUsb(true).setWithTransportId(withTransportId).build()

  fun local(withTransportId: Boolean = false): DeviceSelector =
    DeviceSelector.newBuilder().setLocal(true).setWithTransportId(withTransportId).build()

  fun any(withTransportId: Boolean = false): DeviceSelector =
    DeviceSelector.newBuilder().setAny(true).setWithTransportId(withTransportId).build()
}

/** Concise builders for proto [SocketSpec]s. */
object Specs {
  fun tcp(port: Int = 0): SocketSpec = SocketSpec.newBuilder().setTcpPort(port).build()

  fun local(path: String): SocketSpec = SocketSpec.newBuilder().setLocalPath(path).build()

  fun localAbstract(name: String): SocketSpec = SocketSpec.newBuilder().setLocalAbstract(name).build()

  fun localReserved(name: String): SocketSpec = SocketSpec.newBuilder().setLocalReserved(name).build()

  fun localFileSystem(name: String): SocketSpec = SocketSpec.newBuilder().setLocalFilesystem(name).build()

  fun jdwp(pid: Int): SocketSpec = SocketSpec.newBuilder().setJdwpPid(pid).build()
}

/**
 * Per-run conformance context pairing a fresh [FakeAdbHandle] with an open session on a [HarnessClient], automatically recording
 * canonicalizable transcripts.
 */
class ConformanceContext(
  val implLabel: String,
  private val client: HarnessClient,
  val fakeAdb: FakeAdbHandle,
  connectTimeoutMs: Long = 0L,
) : AutoCloseable {

  val normalizer = RunNormalizer()
  private val callCounter = AtomicInteger(0)
  private val operations = ConcurrentHashMap<Int, RecordedOperation>()
  private val checkpoints = CopyOnWriteArrayList<Pair<String, String>>()
  private val sessionId: Long

  @Volatile private var sessionClosed = false

  init {
    normalizer.registerAdbPort(fakeAdb.port)
    val openReq = OpenSessionRequest.newBuilder().setAdbPort(fakeAdb.port).setConnectTimeoutMs(connectTimeoutMs)
    val openEvent = client.callUnary(HarnessRequest.newBuilder().setOpenSession(openReq))
    if (openEvent.payloadCase != HarnessEvent.PayloadCase.OK) {
      throw IllegalStateException("OpenSession failed on $implLabel: $openEvent")
    }
    sessionId = openEvent.ok.openSession.sessionId
  }

  /** Updates the harness session port (e.g. after [FakeAdbHandle.restart]). */
  fun updateSessionPort(newPort: Int) {
    normalizer.registerAdbPort(newPort)
    val ev =
      client.callUnary(
        HarnessRequest.newBuilder().setSessionId(sessionId).setUpdateSessionPort(UpdateSessionPortRequest.newBuilder().setAdbPort(newPort))
      )
    if (ev.payloadCase != HarnessEvent.PayloadCase.OK) {
      throw IllegalStateException("UpdateSessionPort failed on $implLabel: $ev")
    }
  }

  fun closeSession() {
    if (sessionClosed) return
    sessionClosed = true
    if (!client.isAlive()) return
    val ev = client.callUnary(HarnessRequest.newBuilder().setSessionId(sessionId).setCloseSession(CloseSessionRequest.getDefaultInstance()))
    if (ev.payloadCase != HarnessEvent.PayloadCase.OK) {
      throw IllegalStateException("CloseSession failed on $implLabel: $ev")
    }
  }

  fun recordCheckpoint(label: String, snapshot: String) {
    checkpoints.add(label to normalizer.normalizeString(snapshot))
  }

  internal fun buildTranscript(receivedRequests: List<String>): RunTranscript {
    return RunTranscript(
      implLabel = implLabel,
      operations = operations.toMap(),
      receivedRequests = receivedRequests,
      checkpoints = checkpoints.toList(),
      normalizer = normalizer,
    )
  }

  // --- AdbHostServices RPC helpers ---

  fun hostVersion(allowErrorKinds: AllowedErrorKinds? = null): HarnessOutcome<Int> =
    callUnary(
      opName = "hostVersion",
      builder = HarnessRequest.newBuilder().setHostVersion(HostVersionRequest.getDefaultInstance()),
      allowErrorKinds = allowErrorKinds,
    ) {
      it.int32Value.value
    }

  fun hostFeatures(): HarnessOutcome<List<String>> =
    callUnary(
      opName = "hostFeatures",
      builder = HarnessRequest.newBuilder().setHostFeatures(HostFeaturesRequest.getDefaultInstance()),
      sortStringList = true,
    ) {
      it.stringList.valuesList
    }

  fun hostServerStatus(): HarnessOutcome<ServerStatus> =
    callUnary(
      opName = "hostServerStatus",
      builder = HarnessRequest.newBuilder().setHostServerStatus(HostServerStatusRequest.getDefaultInstance()),
    ) {
      it.serverStatus
    }

  fun hostDevices(format: DeviceInfoFormat = DeviceInfoFormat.DEVICE_INFO_FORMAT_SHORT): HarnessOutcome<DeviceList> =
    callUnary(
      opName = "hostDevices($format)",
      builder = HarnessRequest.newBuilder().setHostDevices(HostDevicesRequest.newBuilder().setFormat(format)),
    ) {
      it.deviceList
    }

  fun startTrackDevices(
    format: DeviceInfoFormat = DeviceInfoFormat.DEVICE_INFO_FORMAT_LONG,
    maxItems: Int? = null,
  ): StreamHandle<DeviceList> {
    val req = HostTrackDevicesRequest.newBuilder().setFormat(format)
    if (maxItems != null) {
      req.setMaxItems(maxItems)
    }
    return startStream(
      opName = "hostTrackDevices($format,max=$maxItems)",
      builder = HarnessRequest.newBuilder().setHostTrackDevices(req),
    ) {
      it.deviceList
    }
  }

  fun hostKill(): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "hostKill",
      builder = HarnessRequest.newBuilder().setHostKill(HostKillRequest.getDefaultInstance()),
    ) {
      it.empty
    }

  fun hostMdnsCheck(): HarnessOutcome<MdnsCheckResult> =
    callUnary(
      opName = "hostMdnsCheck",
      builder = HarnessRequest.newBuilder().setHostMdnsCheck(HostMdnsCheckRequest.getDefaultInstance()),
    ) {
      it.mdnsCheck
    }

  fun hostMdnsServices(): HarnessOutcome<MdnsServiceList> =
    callUnary(
      opName = "hostMdnsServices",
      builder = HarnessRequest.newBuilder().setHostMdnsServices(HostMdnsServicesRequest.getDefaultInstance()),
    ) {
      it.mdnsServiceList
    }

  fun startTrackMdnsServices(maxItems: Int? = null): StreamHandle<MdnsServices> {
    val req = HostTrackMdnsServicesRequest.newBuilder()
    if (maxItems != null) {
      req.setMaxItems(maxItems)
    }
    return startStream(
      opName = "hostTrackMdnsServices(max=$maxItems)",
      builder = HarnessRequest.newBuilder().setHostTrackMdnsServices(req),
    ) {
      it.mdnsServices
    }
  }

  fun hostPair(deviceAddress: String, pairingCode: String): HarnessOutcome<PairResult> {
    val outcome =
      callUnary(
        opName = "hostPair",
        builder =
          HarnessRequest.newBuilder().setHostPair(HostPairRequest.newBuilder().setDeviceAddress(deviceAddress).setPairingCode(pairingCode)),
      ) {
        it.pairResult
      }
    if (outcome is HarnessOutcome.Ok && outcome.value.hasServiceGuid()) {
      normalizer.registerPairGuid(outcome.value.serviceGuid)
    }
    return outcome
  }

  fun hostGetState(device: DeviceSelector): HarnessOutcome<DeviceState> =
    callUnary(
      opName = "hostGetState",
      builder = HarnessRequest.newBuilder().setHostGetState(HostGetStateRequest.newBuilder().setDevice(device)),
    ) {
      it.deviceState.state
    }

  fun hostGetSerialNo(
    device: DeviceSelector,
    forceRoundTrip: Boolean = false,
  ): HarnessOutcome<String> =
    callUnary(
      opName = "hostGetSerialNo(force=$forceRoundTrip)",
      builder =
        HarnessRequest.newBuilder()
          .setHostGetSerialNo(HostGetSerialNoRequest.newBuilder().setDevice(device).setForceRoundTrip(forceRoundTrip)),
    ) {
      it.stringValue.value
    }

  fun hostGetDevPath(device: DeviceSelector): HarnessOutcome<String> =
    callUnary(
      opName = "hostGetDevPath",
      builder = HarnessRequest.newBuilder().setHostGetDevPath(HostGetDevPathRequest.newBuilder().setDevice(device)),
    ) {
      it.stringValue.value
    }

  fun hostDeviceFeatures(device: DeviceSelector): HarnessOutcome<List<String>> =
    callUnary(
      opName = "hostDeviceFeatures",
      builder = HarnessRequest.newBuilder().setHostDeviceFeatures(HostDeviceFeaturesRequest.newBuilder().setDevice(device)),
      sortStringList = true,
    ) {
      it.stringList.valuesList
    }

  fun hostAvailableFeatures(device: DeviceSelector): HarnessOutcome<List<String>> =
    callUnary(
      opName = "hostAvailableFeatures",
      builder = HarnessRequest.newBuilder().setHostAvailableFeatures(HostAvailableFeaturesRequest.newBuilder().setDevice(device)),
      sortStringList = true,
    ) {
      it.stringList.valuesList
    }

  fun hostHasAvailableFeature(device: DeviceSelector, feature: String): HarnessOutcome<Boolean> =
    callUnary(
      opName = "hostHasAvailableFeature($feature)",
      builder =
        HarnessRequest.newBuilder()
          .setHostHasAvailableFeature(HostHasAvailableFeatureRequest.newBuilder().setDevice(device).setFeature(feature)),
    ) {
      it.boolValue.value
    }

  fun hostIsKnownDevice(serialNumber: String): HarnessOutcome<Boolean> =
    callUnary(
      opName = "hostIsKnownDevice($serialNumber)",
      builder = HarnessRequest.newBuilder().setHostIsKnownDevice(HostIsKnownDeviceRequest.newBuilder().setSerialNumber(serialNumber)),
    ) {
      it.boolValue.value
    }

  fun hostListForward(): HarnessOutcome<ForwardSocketList> =
    callUnary(
      opName = "hostListForward",
      builder = HarnessRequest.newBuilder().setHostListForward(HostListForwardRequest.getDefaultInstance()),
    ) {
      it.forwardSocketList
    }

  fun hostForward(
    device: DeviceSelector,
    local: SocketSpec,
    remote: SocketSpec,
    rebind: Boolean = false,
  ): HarnessOutcome<String?> {
    val outcome =
      callUnary(
        opName = "hostForward(rebind=$rebind)",
        builder =
          HarnessRequest.newBuilder()
            .setHostForward(HostForwardRequest.newBuilder().setDevice(device).setLocal(local).setRemote(remote).setRebind(rebind)),
      ) {
        if (it.optionalString.hasValue()) it.optionalString.value else null
      }
    // Register dynamically assigned ephemeral port when local is tcp:0.
    if (outcome is HarnessOutcome.Ok && outcome.value != null && local.kindCase == SocketSpec.KindCase.TCP_PORT && local.tcpPort == 0) {
      normalizer.registerEphemeralPort(outcome.value)
    }
    return outcome
  }

  fun hostKillForward(device: DeviceSelector, local: SocketSpec): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "hostKillForward",
      builder = HarnessRequest.newBuilder().setHostKillForward(HostKillForwardRequest.newBuilder().setDevice(device).setLocal(local)),
    ) {
      it.empty
    }

  fun hostKillForwardAll(device: DeviceSelector): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "hostKillForwardAll",
      builder = HarnessRequest.newBuilder().setHostKillForwardAll(HostKillForwardAllRequest.newBuilder().setDevice(device)),
    ) {
      it.empty
    }

  fun hostConnect(deviceAddress: String): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "hostConnect",
      builder = HarnessRequest.newBuilder().setHostConnect(HostConnectRequest.newBuilder().setDeviceAddress(deviceAddress)),
    ) {
      it.empty
    }

  fun hostDisconnect(deviceAddress: String): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "hostDisconnect",
      builder = HarnessRequest.newBuilder().setHostDisconnect(HostDisconnectRequest.newBuilder().setDeviceAddress(deviceAddress)),
    ) {
      it.empty
    }

  fun startHostWaitFor(
    device: DeviceSelector,
    state: WaitForState,
    transport: WaitForTransport = WaitForTransport.WAIT_FOR_TRANSPORT_ANY,
  ): PendingOp<EmptyResponse> =
    startUnary(
      opName = "hostWaitFor($state,$transport)",
      builder =
        HarnessRequest.newBuilder()
          .setHostWaitFor(HostWaitForRequest.newBuilder().setDevice(device).setState(state).setTransport(transport)),
    ) {
      it.empty
    }

  // --- Generic multiplexed primitives ---

  private fun <T> callUnary(
    opName: String,
    builder: HarnessRequest.Builder,
    sortStringList: Boolean = false,
    allowErrorKinds: AllowedErrorKinds? = null,
    extract: (OkResponse) -> T,
  ): HarnessOutcome<T> {
    return startUnary(opName, builder, sortStringList, allowErrorKinds, extract).await()
  }

  private fun <T> startUnary(
    opName: String,
    builder: HarnessRequest.Builder,
    sortStringList: Boolean = false,
    allowErrorKinds: AllowedErrorKinds? = null,
    extract: (OkResponse) -> T,
  ): PendingOp<T> {
    val idx = callCounter.incrementAndGet()
    val rec = RecordedOperation(idx, opName, sortStringList, allowErrorKinds)
    operations[idx] = rec
    val pending = client.send(builder.setSessionId(sessionId))
    return PendingOp(client, pending, rec, extract)
  }

  private fun <T> startStream(
    opName: String,
    builder: HarnessRequest.Builder,
    extract: (StreamItem) -> T,
  ): StreamHandle<T> {
    val idx = callCounter.incrementAndGet()
    val rec = RecordedOperation(idx, opName)
    operations[idx] = rec
    val pending = client.send(builder.setSessionId(sessionId))
    return StreamHandle(client, pending, rec, extract)
  }

  override fun close() {
    runCatching { closeSession() }
  }
}

class PendingOp<T>
internal constructor(
  private val client: HarnessClient,
  private val pending: HarnessClient.PendingCall,
  private val recorded: RecordedOperation,
  private val extract: (OkResponse) -> T,
) {
  fun await(timeoutMs: Long = HarnessClient.DEFAULT_RPC_TIMEOUT_MS): HarnessOutcome<T> {
    val event =
      pending.pollNext(timeoutMs)
        ?: run {
          pending.resetClient()
          throw TimeoutException("Timed out after ${timeoutMs}ms waiting for ${recorded.opName} (req=${pending.requestId})")
        }
    recorded.rawEvents.add(event)
    return when (event.payloadCase) {
      HarnessEvent.PayloadCase.OK -> HarnessOutcome.Ok(extract(event.ok))
      HarnessEvent.PayloadCase.ERROR -> HarnessOutcome.Err(event.error)
      else -> throw IllegalStateException("Unexpected event for unary ${recorded.opName}: $event")
    }
  }

  fun isDone(): Boolean = pending.isTerminated()

  fun cancel() {
    client.cancel(pending.requestId)
  }
}

sealed class StreamNext<out T> {
  data class Item<T>(val value: T) : StreamNext<T>()

  data object End : StreamNext<Nothing>()

  data class Err(val error: HarnessError) : StreamNext<Nothing>()
}

class StreamHandle<T>
internal constructor(
  private val client: HarnessClient,
  private val pending: HarnessClient.PendingCall,
  private val recorded: RecordedOperation,
  private val extract: (StreamItem) -> T,
) {
  private fun pollEvent(timeoutMs: Long): HarnessEvent {
    return pending.pollNext(timeoutMs)
      ?: run {
        pending.resetClient()
        throw TimeoutException("Timed out after ${timeoutMs}ms waiting for stream item of ${recorded.opName}")
      }
  }

  fun awaitNext(timeoutMs: Long = HarnessClient.DEFAULT_RPC_TIMEOUT_MS): StreamNext<T> {
    val event = pollEvent(timeoutMs)
    recorded.rawEvents.add(event)
    return decodeEvent(event)
  }

  /**
   * Drains stream items until [predicate] matches and records only the converged snapshot into the canonical transcript (ignoring transient
   * intermediate snapshots).
   */
  fun awaitUntil(
    timeoutMs: Long = HarnessClient.DEFAULT_RPC_TIMEOUT_MS,
    predicate: (T) -> Boolean,
  ): T {
    val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
    while (true) {
      val remainingMs = (deadlineNs - System.nanoTime()) / 1_000_000L
      if (remainingMs <= 0L) {
        pending.resetClient()
        throw TimeoutException("Timed out after ${timeoutMs}ms waiting for predicate on ${recorded.opName}")
      }
      val event = pollEvent(remainingMs)
      when (val decoded = decodeEvent(event)) {
        is StreamNext.Item -> {
          if (predicate(decoded.value)) {
            recorded.rawEvents.add(event)
            return decoded.value
          }
        }
        is StreamNext.End -> {
          recorded.rawEvents.add(event)
          throw AssertionError("Stream ${recorded.opName} ended before predicate matched")
        }
        is StreamNext.Err -> {
          recorded.rawEvents.add(event)
          throw AssertionError("Stream ${recorded.opName} failed with ${decoded.error.kind} (${decoded.error.debugMessage})")
        }
      }
    }
  }

  fun cancel() {
    client.cancel(pending.requestId)
  }

  /** Drains any remaining items until the terminal [StreamEnd] or [HarnessError] arrives. */
  fun awaitTerminal(timeoutMs: Long = HarnessClient.DEFAULT_RPC_TIMEOUT_MS): StreamNext<T> {
    val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
    while (true) {
      val remainingMs = (deadlineNs - System.nanoTime()) / 1_000_000L
      if (remainingMs <= 0L) {
        pending.resetClient()
        throw TimeoutException("Timed out after ${timeoutMs}ms waiting for terminal event on ${recorded.opName}")
      }
      val event = pollEvent(remainingMs)
      when (val decoded = decodeEvent(event)) {
        is StreamNext.Item -> {
          if (System.nanoTime() >= deadlineNs) {
            pending.resetClient()
            throw TimeoutException("Timed out after ${timeoutMs}ms waiting for terminal event on ${recorded.opName}")
          }
        }
        is StreamNext.End,
        is StreamNext.Err -> {
          recorded.rawEvents.add(event)
          return decoded
        }
      }
    }
  }

  private fun decodeEvent(event: HarnessEvent): StreamNext<T> =
    when (event.payloadCase) {
      HarnessEvent.PayloadCase.STREAM_ITEM -> StreamNext.Item(extract(event.streamItem))
      HarnessEvent.PayloadCase.STREAM_END -> StreamNext.End
      HarnessEvent.PayloadCase.ERROR -> StreamNext.Err(event.error)
      else -> throw IllegalStateException("Unexpected event for stream ${recorded.opName}: $event")
    }
}
