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

import com.android.adblib.conformance.proto.AbbProtocolChoice
import com.android.adblib.conformance.proto.AmCapabilitiesRequest
import com.android.adblib.conformance.proto.AmCapabilitiesResult
import com.android.adblib.conformance.proto.AmCrashRequest
import com.android.adblib.conformance.proto.AmForceStopRequest
import com.android.adblib.conformance.proto.AmGcRequest
import com.android.adblib.conformance.proto.AppProcessList
import com.android.adblib.conformance.proto.CloseSessionRequest
import com.android.adblib.conformance.proto.ConnectedDeviceAmOp
import com.android.adblib.conformance.proto.ConnectedDeviceAmRequest
import com.android.adblib.conformance.proto.ConnectedDeviceAvailableFeaturesRequest
import com.android.adblib.conformance.proto.ConnectedDeviceHandleResponse
import com.android.adblib.conformance.proto.ConnectedDeviceInfoRequest
import com.android.adblib.conformance.proto.ConnectedDeviceInfoStreamRequest
import com.android.adblib.conformance.proto.ConnectedDeviceIsRootRequest
import com.android.adblib.conformance.proto.ConnectedDevicePmOp
import com.android.adblib.conformance.proto.ConnectedDevicePmRequest
import com.android.adblib.conformance.proto.ConnectedDevicePropertiesOp
import com.android.adblib.conformance.proto.ConnectedDevicePropertiesRequest
import com.android.adblib.conformance.proto.ConnectedDeviceReverseForwardOp
import com.android.adblib.conformance.proto.ConnectedDeviceReverseForwardRequest
import com.android.adblib.conformance.proto.ConnectedDeviceShellTextRequest
import com.android.adblib.conformance.proto.ConnectedDeviceStateResponse
import com.android.adblib.conformance.proto.ConnectedDeviceWaitUntilStateRequest
import com.android.adblib.conformance.proto.DeviceAbbCommandRequest
import com.android.adblib.conformance.proto.DeviceAbbExecRequest
import com.android.adblib.conformance.proto.DeviceAbbRequest
import com.android.adblib.conformance.proto.DeviceExecRequest
import com.android.adblib.conformance.proto.DeviceInfo
import com.android.adblib.conformance.proto.DeviceInfoFormat
import com.android.adblib.conformance.proto.DeviceList
import com.android.adblib.conformance.proto.DevicePropertiesAllReadonlyRequest
import com.android.adblib.conformance.proto.DevicePropertiesAllRequest
import com.android.adblib.conformance.proto.DevicePropertiesApiRequest
import com.android.adblib.conformance.proto.DevicePropertyList
import com.android.adblib.conformance.proto.DeviceRawExecRequest
import com.android.adblib.conformance.proto.DeviceReverseForwardRequest
import com.android.adblib.conformance.proto.DeviceReverseKillForwardAllRequest
import com.android.adblib.conformance.proto.DeviceReverseKillForwardRequest
import com.android.adblib.conformance.proto.DeviceReverseListForwardRequest
import com.android.adblib.conformance.proto.DeviceRootAndWaitRequest
import com.android.adblib.conformance.proto.DeviceRootRequest
import com.android.adblib.conformance.proto.DeviceSelector
import com.android.adblib.conformance.proto.DeviceShellCommandRequest
import com.android.adblib.conformance.proto.DeviceShellRequest
import com.android.adblib.conformance.proto.DeviceShellStreamRequest
import com.android.adblib.conformance.proto.DeviceShellV2Request
import com.android.adblib.conformance.proto.DeviceState
import com.android.adblib.conformance.proto.DeviceTrackAppRequest
import com.android.adblib.conformance.proto.DeviceUnRootAndWaitRequest
import com.android.adblib.conformance.proto.DeviceUnRootRequest
import com.android.adblib.conformance.proto.DirectoryEntryList
import com.android.adblib.conformance.proto.DirectoryEntryV2List
import com.android.adblib.conformance.proto.EmptyResponse
import com.android.adblib.conformance.proto.FileStatV2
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
import com.android.adblib.conformance.proto.PmClearRequest
import com.android.adblib.conformance.proto.PmUninstallRequest
import com.android.adblib.conformance.proto.ReverseSocketList
import com.android.adblib.conformance.proto.RootResult
import com.android.adblib.conformance.proto.SendV2Compression
import com.android.adblib.conformance.proto.ServerStatus
import com.android.adblib.conformance.proto.SessionTrackDeviceInfoRequest
import com.android.adblib.conformance.proto.SessionTrackDevicesRequest
import com.android.adblib.conformance.proto.ShellCommandResult
import com.android.adblib.conformance.proto.ShellLineEvent
import com.android.adblib.conformance.proto.ShellOptions
import com.android.adblib.conformance.proto.ShellOutput
import com.android.adblib.conformance.proto.ShellProtocolChoice
import com.android.adblib.conformance.proto.SocketSpec
import com.android.adblib.conformance.proto.StreamItem
import com.android.adblib.conformance.proto.SyncListRequest
import com.android.adblib.conformance.proto.SyncListV2Request
import com.android.adblib.conformance.proto.SyncOpenRequest
import com.android.adblib.conformance.proto.SyncRecvRequest
import com.android.adblib.conformance.proto.SyncRecvResult
import com.android.adblib.conformance.proto.SyncSendRequest
import com.android.adblib.conformance.proto.SyncSendV2Request
import com.android.adblib.conformance.proto.SyncShutdownRequest
import com.android.adblib.conformance.proto.SyncStatRequest
import com.android.adblib.conformance.proto.SyncStatResult
import com.android.adblib.conformance.proto.SyncStatV2Request
import com.android.adblib.conformance.proto.SyncTransferResult
import com.android.adblib.conformance.proto.TrackedDeviceListSnapshot
import com.android.adblib.conformance.proto.TrackerDevicesRequest
import com.android.adblib.conformance.proto.TrackerSnapshot
import com.android.adblib.conformance.proto.TrackerSubscribeRequest
import com.android.adblib.conformance.proto.TrackerWaitForDeviceRequest
import com.android.adblib.conformance.proto.UpdateSessionPortRequest
import com.android.adblib.conformance.proto.WaitForState
import com.android.adblib.conformance.proto.WaitForTransport
import com.google.protobuf.ByteString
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
  options: ConformanceOptions = ConformanceOptions(),
) : AutoCloseable {

  val normalizer = RunNormalizer()
  private val callCounter = AtomicInteger(0)
  private val operations = ConcurrentHashMap<Int, RecordedOperation>()
  private val checkpoints = CopyOnWriteArrayList<Pair<String, String>>()
  private val sessionId: Long

  @Volatile private var sessionClosed = false

  init {
    normalizer.registerAdbPort(fakeAdb.port)
    val openReq =
      OpenSessionRequest.newBuilder()
        .setAdbPort(fakeAdb.port)
        .setConnectTimeoutMs(options.connectTimeoutMs)
        .setTrackDevicesRetryDelayMs(options.trackDevicesRetryDelayMs)
        .setAmServiceTimeoutMs(options.amServiceTimeoutMs)
        .setAmServiceRetryDelayMs(options.amServiceRetryDelayMs)
        .setPmServiceTimeoutMs(options.pmServiceTimeoutMs)
        .setPmServiceRetryDelayMs(options.pmServiceRetryDelayMs)
    options.overrideUtcNowEpochSecs?.let { openReq.setOverrideUtcNowEpochSecs(it) }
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

  /** Closes the underlying AdbSession in place while keeping the harness session entry inspectable. */
  fun closeSessionEarly() {
    val ev =
      client.callUnary(
        HarnessRequest.newBuilder().setSessionId(sessionId).setCloseSession(CloseSessionRequest.newBuilder().setKeepHandle(true))
      )
    if (ev.payloadCase != HarnessEvent.PayloadCase.OK) {
      throw IllegalStateException("CloseSession(keepHandle=true) failed on $implLabel: $ev")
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

  // --- Shell, Exec & ABB RPC helpers ---

  fun deviceShell(
    device: DeviceSelector,
    command: String,
    stdin: ByteArray? = null,
    commandTimeoutMs: Long = 0L,
    bufferSize: Int = 0,
    shutdownOutput: Boolean? = null,
    stripCrLf: Boolean = false,
    shellOptions: ShellOptions? = null,
  ): HarnessOutcome<ByteArray> {
    val req =
      DeviceShellRequest.newBuilder()
        .setDevice(device)
        .setCommand(command)
        .setCommandTimeoutMs(commandTimeoutMs)
        .setBufferSize(bufferSize)
        .setStripCrLf(stripCrLf)
    stdin?.let { req.setStdin(ByteString.copyFrom(it)) }
    shutdownOutput?.let { req.setShutdownOutput(it) }
    shellOptions?.let { req.setShellOptions(it) }
    return callUnary("deviceShell", HarnessRequest.newBuilder().setDeviceShell(req)) {
      it.bytesValue.data.toByteArray()
    }
  }

  fun deviceExec(
    device: DeviceSelector,
    command: String,
    stdin: ByteArray? = null,
    commandTimeoutMs: Long = 0L,
    bufferSize: Int = 0,
    shutdownOutput: Boolean? = null,
  ): HarnessOutcome<ByteArray> {
    val req =
      DeviceExecRequest.newBuilder().setDevice(device).setCommand(command).setCommandTimeoutMs(commandTimeoutMs).setBufferSize(bufferSize)
    stdin?.let { req.setStdin(ByteString.copyFrom(it)) }
    shutdownOutput?.let { req.setShutdownOutput(it) }
    return callUnary("deviceExec", HarnessRequest.newBuilder().setDeviceExec(req)) {
      it.bytesValue.data.toByteArray()
    }
  }

  fun deviceRawExec(
    device: DeviceSelector,
    command: String,
    stdin: ByteArray? = null,
  ): HarnessOutcome<ByteArray> {
    val req = DeviceRawExecRequest.newBuilder().setDevice(device).setCommand(command)
    stdin?.let { req.setStdin(ByteString.copyFrom(it)) }
    return callUnary("deviceRawExec", HarnessRequest.newBuilder().setDeviceRawExec(req)) {
      it.bytesValue.data.toByteArray()
    }
  }

  fun deviceShellV2(
    device: DeviceSelector,
    command: String,
    stdin: ByteArray? = null,
    commandTimeoutMs: Long = 0L,
    bufferSize: Int = 0,
    shellOptions: ShellOptions? = null,
  ): HarnessOutcome<ShellOutput> {
    val req =
      DeviceShellV2Request.newBuilder()
        .setDevice(device)
        .setCommand(command)
        .setCommandTimeoutMs(commandTimeoutMs)
        .setBufferSize(bufferSize)
    stdin?.let { req.setStdin(ByteString.copyFrom(it)) }
    shellOptions?.let { req.setShellOptions(it) }
    return callUnary("deviceShellV2", HarnessRequest.newBuilder().setDeviceShellV2(req)) {
      it.shellOutput
    }
  }

  fun deviceShellCommand(
    device: DeviceSelector,
    command: String,
    stdin: ByteArray? = null,
    commandTimeoutMs: Long = 0L,
    commandOutputTimeoutMs: Long = 0L,
    bufferSize: Int = 0,
    allowShellV2: Boolean? = null,
    allowLegacyExec: Boolean? = null,
    allowLegacyShell: Boolean? = null,
    forceProtocol: ShellProtocolChoice = ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_UNSPECIFIED,
    shutdownOutputForLegacyShell: Boolean? = null,
    allowStripCrLfForLegacyShell: Boolean? = null,
    collectLines: Boolean = false,
    legacyCollector: Boolean = false,
    shellOptions: ShellOptions? = null,
  ): HarnessOutcome<ShellCommandResult> {
    val req =
      DeviceShellCommandRequest.newBuilder()
        .setDevice(device)
        .setCommand(command)
        .setCommandTimeoutMs(commandTimeoutMs)
        .setCommandOutputTimeoutMs(commandOutputTimeoutMs)
        .setBufferSize(bufferSize)
        .setForceProtocol(forceProtocol)
        .setCollectLines(collectLines)
        .setLegacyCollector(legacyCollector)
    stdin?.let { req.setStdin(ByteString.copyFrom(it)) }
    allowShellV2?.let { req.setAllowShellV2(it) }
    allowLegacyExec?.let { req.setAllowLegacyExec(it) }
    allowLegacyShell?.let { req.setAllowLegacyShell(it) }
    shutdownOutputForLegacyShell?.let { req.setShutdownOutputForLegacyShell(it) }
    allowStripCrLfForLegacyShell?.let { req.setAllowStripCrLfForLegacyShell(it) }
    shellOptions?.let { req.setShellOptions(it) }
    return callUnary("deviceShellCommand", HarnessRequest.newBuilder().setDeviceShellCommand(req)) {
      it.shellCommandResult
    }
  }

  fun startDeviceShellStream(
    device: DeviceSelector,
    command: String,
    maxItems: Int? = null,
    bufferSize: Int = 0,
    forceProtocol: ShellProtocolChoice = ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_UNSPECIFIED,
  ): StreamHandle<ShellLineEvent> {
    val req =
      DeviceShellStreamRequest.newBuilder().setDevice(device).setCommand(command).setBufferSize(bufferSize).setForceProtocol(forceProtocol)
    if (maxItems != null) {
      req.setMaxItems(maxItems)
    }
    return startStream("deviceShellStream", HarnessRequest.newBuilder().setDeviceShellStream(req)) {
      it.shellLine
    }
  }

  fun deviceAbbExec(
    device: DeviceSelector,
    args: List<String>,
    stdin: ByteArray? = null,
    commandTimeoutMs: Long = 0L,
    bufferSize: Int = 0,
    shutdownOutput: Boolean? = null,
  ): HarnessOutcome<ByteArray> {
    val req =
      DeviceAbbExecRequest.newBuilder().setDevice(device).addAllArgs(args).setCommandTimeoutMs(commandTimeoutMs).setBufferSize(bufferSize)
    stdin?.let { req.setStdin(ByteString.copyFrom(it)) }
    shutdownOutput?.let { req.setShutdownOutput(it) }
    return callUnary("deviceAbbExec", HarnessRequest.newBuilder().setDeviceAbbExec(req)) {
      it.bytesValue.data.toByteArray()
    }
  }

  fun deviceAbb(
    device: DeviceSelector,
    args: List<String>,
    stdin: ByteArray? = null,
    commandTimeoutMs: Long = 0L,
    bufferSize: Int = 0,
  ): HarnessOutcome<ShellOutput> {
    val req =
      DeviceAbbRequest.newBuilder().setDevice(device).addAllArgs(args).setCommandTimeoutMs(commandTimeoutMs).setBufferSize(bufferSize)
    stdin?.let { req.setStdin(ByteString.copyFrom(it)) }
    return callUnary("deviceAbb", HarnessRequest.newBuilder().setDeviceAbb(req)) { it.shellOutput }
  }

  fun deviceAbbCommand(
    device: DeviceSelector,
    args: List<String>,
    stdin: ByteArray? = null,
    commandTimeoutMs: Long = 0L,
    commandOutputTimeoutMs: Long = 0L,
    bufferSize: Int = 0,
    allowShellV2Protocol: Boolean? = null,
    allowExecProtocol: Boolean? = null,
    forceProtocol: AbbProtocolChoice = AbbProtocolChoice.ABB_PROTOCOL_CHOICE_UNSPECIFIED,
    shutdownOutputForExecProtocol: Boolean? = null,
    legacyCollector: Boolean = false,
  ): HarnessOutcome<ShellOutput> {
    val req =
      DeviceAbbCommandRequest.newBuilder()
        .setDevice(device)
        .addAllArgs(args)
        .setCommandTimeoutMs(commandTimeoutMs)
        .setCommandOutputTimeoutMs(commandOutputTimeoutMs)
        .setBufferSize(bufferSize)
        .setForceProtocol(forceProtocol)
        .setLegacyCollector(legacyCollector)
    stdin?.let { req.setStdin(ByteString.copyFrom(it)) }
    allowShellV2Protocol?.let { req.setAllowShellV2Protocol(it) }
    allowExecProtocol?.let { req.setAllowExecProtocol(it) }
    shutdownOutputForExecProtocol?.let { req.setShutdownOutputForExecProtocol(it) }
    return callUnary("deviceAbbCommand", HarnessRequest.newBuilder().setDeviceAbbCommand(req)) {
      it.shellOutput
    }
  }

  // --- Reverse forward, Root, TrackApp & DeviceProperties RPC helpers ---

  fun deviceReverseForward(
    device: DeviceSelector,
    remote: SocketSpec,
    local: SocketSpec,
    rebind: Boolean = false,
  ): HarnessOutcome<String?> {
    val outcome =
      callUnary(
        opName = "deviceReverseForward(rebind=$rebind)",
        builder =
          HarnessRequest.newBuilder()
            .setDeviceReverseForward(
              DeviceReverseForwardRequest.newBuilder().setDevice(device).setRemote(remote).setLocal(local).setRebind(rebind)
            ),
      ) {
        if (it.optionalString.hasValue()) it.optionalString.value else null
      }
    if (outcome is HarnessOutcome.Ok && outcome.value != null && remote.kindCase == SocketSpec.KindCase.TCP_PORT && remote.tcpPort == 0) {
      normalizer.registerEphemeralPort(outcome.value)
    }
    return outcome
  }

  fun deviceReverseKillForward(device: DeviceSelector, remote: SocketSpec): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "deviceReverseKillForward",
      builder =
        HarnessRequest.newBuilder()
          .setDeviceReverseKillForward(DeviceReverseKillForwardRequest.newBuilder().setDevice(device).setRemote(remote)),
    ) {
      it.empty
    }

  fun deviceReverseKillForwardAll(device: DeviceSelector): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "deviceReverseKillForwardAll",
      builder =
        HarnessRequest.newBuilder().setDeviceReverseKillForwardAll(DeviceReverseKillForwardAllRequest.newBuilder().setDevice(device)),
    ) {
      it.empty
    }

  fun deviceReverseListForward(device: DeviceSelector): HarnessOutcome<ReverseSocketList> =
    callUnary(
      opName = "deviceReverseListForward",
      builder = HarnessRequest.newBuilder().setDeviceReverseListForward(DeviceReverseListForwardRequest.newBuilder().setDevice(device)),
    ) {
      it.reverseSocketList
    }

  fun deviceRoot(device: DeviceSelector): HarnessOutcome<RootResult> =
    callUnary(
      opName = "deviceRoot",
      builder = HarnessRequest.newBuilder().setDeviceRoot(DeviceRootRequest.newBuilder().setDevice(device)),
    ) {
      it.rootResult
    }

  fun deviceUnRoot(device: DeviceSelector): HarnessOutcome<RootResult> =
    callUnary(
      opName = "deviceUnRoot",
      builder = HarnessRequest.newBuilder().setDeviceUnRoot(DeviceUnRootRequest.newBuilder().setDevice(device)),
    ) {
      it.rootResult
    }

  fun deviceRootAndWait(device: DeviceSelector): HarnessOutcome<RootResult> =
    callUnary(
      opName = "deviceRootAndWait",
      builder = HarnessRequest.newBuilder().setDeviceRootAndWait(DeviceRootAndWaitRequest.newBuilder().setDevice(device)),
    ) {
      it.rootResult
    }

  fun deviceUnRootAndWait(device: DeviceSelector): HarnessOutcome<RootResult> =
    callUnary(
      opName = "deviceUnRootAndWait",
      builder = HarnessRequest.newBuilder().setDeviceUnRootAndWait(DeviceUnRootAndWaitRequest.newBuilder().setDevice(device)),
    ) {
      it.rootResult
    }

  fun startDeviceTrackApp(device: DeviceSelector, maxItems: Int? = null): StreamHandle<AppProcessList> {
    val req = DeviceTrackAppRequest.newBuilder().setDevice(device)
    if (maxItems != null) {
      req.setMaxItems(maxItems)
    }
    return startStream(
      opName = "deviceTrackApp(max=$maxItems)",
      builder = HarnessRequest.newBuilder().setDeviceTrackApp(req),
    ) {
      it.appProcessList
    }
  }

  fun devicePropertiesAll(device: DeviceSelector): HarnessOutcome<DevicePropertyList> =
    callUnary(
      opName = "devicePropertiesAll",
      builder = HarnessRequest.newBuilder().setDevicePropertiesAll(DevicePropertiesAllRequest.newBuilder().setDevice(device)),
    ) {
      it.devicePropertyList
    }

  fun devicePropertiesAllReadonly(device: DeviceSelector): HarnessOutcome<Map<String, String>> =
    callUnary(
      opName = "devicePropertiesAllReadonly",
      builder =
        HarnessRequest.newBuilder().setDevicePropertiesAllReadonly(DevicePropertiesAllReadonlyRequest.newBuilder().setDevice(device)),
    ) {
      it.stringMap.entriesMap
    }

  fun devicePropertiesApi(device: DeviceSelector, defaultValue: Int? = null): HarnessOutcome<Int> {
    val req = DevicePropertiesApiRequest.newBuilder().setDevice(device)
    defaultValue?.let { req.setDefaultValue(it) }
    return callUnary(
      opName = "devicePropertiesApi",
      builder = HarnessRequest.newBuilder().setDevicePropertiesApi(req),
    ) {
      it.int32Value.value
    }
  }

  // --- ActivityManager & PackageManager RPC helpers ---

  fun amForceStop(device: DeviceSelector, packageName: String): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "amForceStop($packageName)",
      builder = HarnessRequest.newBuilder().setAmForceStop(AmForceStopRequest.newBuilder().setDevice(device).setPackageName(packageName)),
    ) {
      it.empty
    }

  fun amCrash(device: DeviceSelector, packageName: String): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "amCrash($packageName)",
      builder = HarnessRequest.newBuilder().setAmCrash(AmCrashRequest.newBuilder().setDevice(device).setPackageName(packageName)),
    ) {
      it.empty
    }

  fun amGc(device: DeviceSelector, pid: Int): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "amGc($pid)",
      builder = HarnessRequest.newBuilder().setAmGc(AmGcRequest.newBuilder().setDevice(device).setPid(pid)),
    ) {
      it.empty
    }

  fun amCapabilities(device: DeviceSelector): HarnessOutcome<AmCapabilitiesResult> =
    callUnary(
      opName = "amCapabilities",
      builder = HarnessRequest.newBuilder().setAmCapabilities(AmCapabilitiesRequest.newBuilder().setDevice(device)),
    ) {
      it.amCapabilities
    }

  fun pmUninstall(device: DeviceSelector, packageName: String): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "pmUninstall($packageName)",
      builder = HarnessRequest.newBuilder().setPmUninstall(PmUninstallRequest.newBuilder().setDevice(device).setPackageName(packageName)),
    ) {
      it.empty
    }

  fun pmClear(device: DeviceSelector, packageName: String): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "pmClear($packageName)",
      builder = HarnessRequest.newBuilder().setPmClear(PmClearRequest.newBuilder().setDevice(device).setPackageName(packageName)),
    ) {
      it.empty
    }

  // --- ConnectedDevicesTracker, AdbSession tracking & ConnectedDevice RPC helpers ---

  fun trackerDevices(): HarnessOutcome<TrackerSnapshot> =
    callUnary(
      opName = "trackerDevices",
      builder = HarnessRequest.newBuilder().setTrackerDevices(TrackerDevicesRequest.getDefaultInstance()),
    ) {
      it.trackerSnapshot
    }

  fun startTrackerSubscribe(maxItems: Int? = null): StreamHandle<TrackerSnapshot> {
    val req = TrackerSubscribeRequest.newBuilder()
    maxItems?.let { req.setMaxItems(it) }
    return startStream(
      opName = "trackerSubscribe(max=$maxItems)",
      builder = HarnessRequest.newBuilder().setTrackerSubscribe(req),
    ) {
      it.trackerSnapshot
    }
  }

  fun trackerWaitForDevice(serialNumber: String): HarnessOutcome<ConnectedDeviceHandleResponse> =
    callUnary(
      opName = "trackerWaitForDevice($serialNumber)",
      builder = HarnessRequest.newBuilder().setTrackerWaitForDevice(TrackerWaitForDeviceRequest.newBuilder().setSerialNumber(serialNumber)),
    ) {
      it.connectedDeviceHandle
    }

  fun startSessionTrackDevices(retryDelayMs: Long = 0L, maxItems: Int? = null): StreamHandle<TrackedDeviceListSnapshot> {
    val req = SessionTrackDevicesRequest.newBuilder().setRetryDelayMs(retryDelayMs)
    maxItems?.let { req.setMaxItems(it) }
    return startStream(
      opName = "sessionTrackDevices(retry=$retryDelayMs,max=$maxItems)",
      builder = HarnessRequest.newBuilder().setSessionTrackDevices(req),
    ) {
      it.trackedDeviceList
    }
  }

  fun startSessionTrackDeviceInfo(device: DeviceSelector, maxItems: Int? = null): StreamHandle<DeviceInfo> {
    val req = SessionTrackDeviceInfoRequest.newBuilder().setDevice(device)
    maxItems?.let { req.setMaxItems(it) }
    return startStream(
      opName = "sessionTrackDeviceInfo(max=$maxItems)",
      builder = HarnessRequest.newBuilder().setSessionTrackDeviceInfo(req),
    ) {
      it.deviceInfo
    }
  }

  fun connectedDeviceInfo(handleId: Long): HarnessOutcome<ConnectedDeviceStateResponse> =
    callUnary(
      opName = "connectedDeviceInfo",
      builder = HarnessRequest.newBuilder().setConnectedDeviceInfo(ConnectedDeviceInfoRequest.newBuilder().setHandleId(handleId)),
    ) {
      it.connectedDeviceState
    }

  fun startConnectedDeviceInfoStream(handleId: Long, maxItems: Int? = null): StreamHandle<DeviceInfo> {
    val req = ConnectedDeviceInfoStreamRequest.newBuilder().setHandleId(handleId)
    maxItems?.let { req.setMaxItems(it) }
    return startStream(
      opName = "connectedDeviceInfoStream(max=$maxItems)",
      builder = HarnessRequest.newBuilder().setConnectedDeviceInfoStream(req),
    ) {
      it.deviceInfo
    }
  }

  fun startConnectedDeviceWaitUntilState(handleId: Long, targetState: DeviceState): PendingOp<EmptyResponse> =
    startUnary(
      opName = "connectedDeviceWaitUntilState($targetState)",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceWaitUntilState(
            ConnectedDeviceWaitUntilStateRequest.newBuilder().setHandleId(handleId).setTargetState(targetState)
          ),
    ) {
      it.empty
    }

  fun connectedDeviceWaitUntilState(handleId: Long, targetState: DeviceState): HarnessOutcome<EmptyResponse> =
    startConnectedDeviceWaitUntilState(handleId, targetState).await()

  fun connectedDeviceIsRoot(handleId: Long): HarnessOutcome<Boolean> =
    callUnary(
      opName = "connectedDeviceIsRoot",
      builder = HarnessRequest.newBuilder().setConnectedDeviceIsRoot(ConnectedDeviceIsRootRequest.newBuilder().setHandleId(handleId)),
    ) {
      it.boolValue.value
    }

  fun connectedDeviceAvailableFeatures(handleId: Long): HarnessOutcome<List<String>> =
    callUnary(
      opName = "connectedDeviceAvailableFeatures",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceAvailableFeatures(ConnectedDeviceAvailableFeaturesRequest.newBuilder().setHandleId(handleId)),
      sortStringList = true,
    ) {
      it.stringList.valuesList
    }

  fun connectedDeviceHasAvailableFeature(handleId: Long, feature: String): HarnessOutcome<Boolean> =
    callUnary(
      opName = "connectedDeviceHasAvailableFeature($feature)",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceAvailableFeatures(
            ConnectedDeviceAvailableFeaturesRequest.newBuilder().setHandleId(handleId).setCheckFeature(feature)
          ),
    ) {
      it.boolValue.value
    }

  fun connectedDevicePropertiesAll(handleId: Long): HarnessOutcome<DevicePropertyList> =
    callUnary(
      opName = "connectedDevicePropertiesAll",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceProperties(
            ConnectedDevicePropertiesRequest.newBuilder()
              .setHandleId(handleId)
              .setOp(ConnectedDevicePropertiesOp.CONNECTED_DEVICE_PROPERTIES_OP_ALL)
          ),
    ) {
      it.devicePropertyList
    }

  fun connectedDevicePropertiesAllReadonly(handleId: Long): HarnessOutcome<Map<String, String>> =
    callUnary(
      opName = "connectedDevicePropertiesAllReadonly",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceProperties(
            ConnectedDevicePropertiesRequest.newBuilder()
              .setHandleId(handleId)
              .setOp(ConnectedDevicePropertiesOp.CONNECTED_DEVICE_PROPERTIES_OP_ALL_READONLY)
          ),
    ) {
      it.stringMap.entriesMap
    }

  fun connectedDevicePropertiesApi(handleId: Long, defaultApi: Int? = null): HarnessOutcome<Int> {
    val req =
      ConnectedDevicePropertiesRequest.newBuilder()
        .setHandleId(handleId)
        .setOp(ConnectedDevicePropertiesOp.CONNECTED_DEVICE_PROPERTIES_OP_API)
    defaultApi?.let { req.setDefaultApi(it) }
    return callUnary("connectedDevicePropertiesApi", HarnessRequest.newBuilder().setConnectedDeviceProperties(req)) {
      it.int32Value.value
    }
  }

  fun connectedDeviceShellText(
    handleId: Long,
    command: String,
    stdin: ByteArray? = null,
    commandTimeoutMs: Long = 0L,
  ): HarnessOutcome<ShellOutput> {
    val req = ConnectedDeviceShellTextRequest.newBuilder().setHandleId(handleId).setCommand(command).setCommandTimeoutMs(commandTimeoutMs)
    stdin?.let { req.setStdin(ByteString.copyFrom(it)) }
    return callUnary("connectedDeviceShellText", HarnessRequest.newBuilder().setConnectedDeviceShellText(req)) {
      it.shellOutput
    }
  }

  fun connectedDeviceReverseForwardAdd(
    handleId: Long,
    remote: SocketSpec,
    local: SocketSpec,
    rebind: Boolean = false,
  ): HarnessOutcome<String?> {
    val outcome =
      callUnary(
        opName = "connectedDeviceReverseForwardAdd(rebind=$rebind)",
        builder =
          HarnessRequest.newBuilder()
            .setConnectedDeviceReverseForward(
              ConnectedDeviceReverseForwardRequest.newBuilder()
                .setHandleId(handleId)
                .setOp(ConnectedDeviceReverseForwardOp.CONNECTED_DEVICE_REVERSE_FORWARD_OP_ADD)
                .setRemote(remote)
                .setLocal(local)
                .setRebind(rebind)
            ),
      ) {
        if (it.optionalString.hasValue()) it.optionalString.value else null
      }
    if (outcome is HarnessOutcome.Ok && outcome.value != null && remote.kindCase == SocketSpec.KindCase.TCP_PORT && remote.tcpPort == 0) {
      normalizer.registerEphemeralPort(outcome.value)
    }
    return outcome
  }

  fun connectedDeviceReverseForwardKill(handleId: Long, remote: SocketSpec): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "connectedDeviceReverseForwardKill",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceReverseForward(
            ConnectedDeviceReverseForwardRequest.newBuilder()
              .setHandleId(handleId)
              .setOp(ConnectedDeviceReverseForwardOp.CONNECTED_DEVICE_REVERSE_FORWARD_OP_KILL)
              .setRemote(remote)
          ),
    ) {
      it.empty
    }

  fun connectedDeviceReverseForwardKillAll(handleId: Long): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "connectedDeviceReverseForwardKillAll",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceReverseForward(
            ConnectedDeviceReverseForwardRequest.newBuilder()
              .setHandleId(handleId)
              .setOp(ConnectedDeviceReverseForwardOp.CONNECTED_DEVICE_REVERSE_FORWARD_OP_KILL_ALL)
          ),
    ) {
      it.empty
    }

  fun connectedDeviceReverseForwardList(handleId: Long): HarnessOutcome<ReverseSocketList> =
    callUnary(
      opName = "connectedDeviceReverseForwardList",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceReverseForward(
            ConnectedDeviceReverseForwardRequest.newBuilder()
              .setHandleId(handleId)
              .setOp(ConnectedDeviceReverseForwardOp.CONNECTED_DEVICE_REVERSE_FORWARD_OP_LIST)
          ),
    ) {
      it.reverseSocketList
    }

  fun startConnectedDeviceAmCapabilities(handleId: Long): PendingOp<AmCapabilitiesResult> =
    startUnary(
      opName = "connectedDeviceAmCapabilities",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceAm(
            ConnectedDeviceAmRequest.newBuilder().setHandleId(handleId).setOp(ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_CAPABILITIES)
          ),
    ) {
      it.amCapabilities
    }

  fun connectedDeviceAmCapabilities(handleId: Long): HarnessOutcome<AmCapabilitiesResult> =
    startConnectedDeviceAmCapabilities(handleId).await()

  fun connectedDeviceAmForceStop(handleId: Long, packageName: String): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "connectedDeviceAmForceStop($packageName)",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceAm(
            ConnectedDeviceAmRequest.newBuilder()
              .setHandleId(handleId)
              .setOp(ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_FORCE_STOP)
              .setPackageName(packageName)
          ),
    ) {
      it.empty
    }

  fun connectedDeviceAmCrash(handleId: Long, packageName: String): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "connectedDeviceAmCrash($packageName)",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceAm(
            ConnectedDeviceAmRequest.newBuilder()
              .setHandleId(handleId)
              .setOp(ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_CRASH)
              .setPackageName(packageName)
          ),
    ) {
      it.empty
    }

  fun connectedDeviceAmGc(handleId: Long, pid: Int): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "connectedDeviceAmGc($pid)",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceAm(
            ConnectedDeviceAmRequest.newBuilder().setHandleId(handleId).setOp(ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_GC).setPid(pid)
          ),
    ) {
      it.empty
    }

  fun connectedDeviceAmIsCapabilitiesSupported(handleId: Long): HarnessOutcome<Boolean> =
    callUnary(
      opName = "connectedDeviceAmIsCapabilitiesSupported",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceAm(
            ConnectedDeviceAmRequest.newBuilder()
              .setHandleId(handleId)
              .setOp(ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_IS_CAPABILITIES_SUPPORTED)
          ),
    ) {
      it.boolValue.value
    }

  fun connectedDeviceAmIsCrashSupported(handleId: Long): HarnessOutcome<Boolean> =
    callUnary(
      opName = "connectedDeviceAmIsCrashSupported",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceAm(
            ConnectedDeviceAmRequest.newBuilder().setHandleId(handleId).setOp(ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_IS_CRASH_SUPPORTED)
          ),
    ) {
      it.boolValue.value
    }

  fun connectedDeviceAmIsGcSupported(handleId: Long): HarnessOutcome<Boolean> =
    callUnary(
      opName = "connectedDeviceAmIsGcSupported",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDeviceAm(
            ConnectedDeviceAmRequest.newBuilder().setHandleId(handleId).setOp(ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_IS_GC_SUPPORTED)
          ),
    ) {
      it.boolValue.value
    }

  fun startConnectedDevicePmUninstall(handleId: Long, packageName: String): PendingOp<EmptyResponse> =
    startUnary(
      opName = "connectedDevicePmUninstall($packageName)",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDevicePm(
            ConnectedDevicePmRequest.newBuilder()
              .setHandleId(handleId)
              .setOp(ConnectedDevicePmOp.CONNECTED_DEVICE_PM_OP_UNINSTALL)
              .setPackageName(packageName)
          ),
    ) {
      it.empty
    }

  fun connectedDevicePmUninstall(handleId: Long, packageName: String): HarnessOutcome<EmptyResponse> =
    startConnectedDevicePmUninstall(handleId, packageName).await()

  fun connectedDevicePmClear(handleId: Long, packageName: String): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "connectedDevicePmClear($packageName)",
      builder =
        HarnessRequest.newBuilder()
          .setConnectedDevicePm(
            ConnectedDevicePmRequest.newBuilder()
              .setHandleId(handleId)
              .setOp(ConnectedDevicePmOp.CONNECTED_DEVICE_PM_OP_CLEAR)
              .setPackageName(packageName)
          ),
    ) {
      it.empty
    }

  // --- Sync v1/v2 RPC helpers ---

  fun syncOpen(device: DeviceSelector): HarnessOutcome<Long> =
    callUnary(
      opName = "syncOpen",
      builder = HarnessRequest.newBuilder().setSyncOpen(SyncOpenRequest.newBuilder().setDevice(device)),
    ) {
      it.syncHandle.syncHandleId
    }

  fun syncShutdown(syncHandleId: Long, keepClosedHandle: Boolean = false): HarnessOutcome<EmptyResponse> =
    callUnary(
      opName = "syncShutdown(keepClosed=$keepClosedHandle)",
      builder =
        HarnessRequest.newBuilder()
          .setSyncShutdown(SyncShutdownRequest.newBuilder().setSyncHandleId(syncHandleId).setKeepClosedHandle(keepClosedHandle)),
    ) {
      it.empty
    }

  fun syncSend(
    device: DeviceSelector? = null,
    syncHandleId: Long = 0L,
    remoteFilePath: String,
    remoteFileModeBits: Int,
    remoteFileTimeEpochSecs: Long? = null,
    data: ByteArray = ByteArray(0),
    localFilePath: String? = null,
    bufferSize: Int = 0,
    recordProgress: Boolean = false,
  ): HarnessOutcome<SyncTransferResult> {
    val req =
      SyncSendRequest.newBuilder()
        .setSyncHandleId(syncHandleId)
        .setRemoteFilePath(remoteFilePath)
        .setRemoteFileModeBits(remoteFileModeBits)
        .setData(ByteString.copyFrom(data))
        .setBufferSize(bufferSize)
        .setRecordProgress(recordProgress)
    device?.let { req.setDevice(it) }
    remoteFileTimeEpochSecs?.let { req.setRemoteFileTimeEpochSecs(it) }
    localFilePath?.let { req.setLocalFilePath(it) }
    return callUnary("syncSend($remoteFilePath)", HarnessRequest.newBuilder().setSyncSend(req)) { it.syncTransfer }
  }

  fun syncSendV2(
    device: DeviceSelector? = null,
    syncHandleId: Long = 0L,
    remoteFilePath: String,
    remoteFileModeBits: Int,
    remoteFileTimeEpochSecs: Long? = null,
    data: ByteArray = ByteArray(0),
    localFilePath: String? = null,
    bufferSize: Int = 0,
    recordProgress: Boolean = false,
    compression: SendV2Compression = SendV2Compression.SEND_V2_COMPRESSION_AUTO,
    fallbackToSendV1: Boolean? = null,
    allowErrorKinds: AllowedErrorKinds? = null,
  ): HarnessOutcome<SyncTransferResult> {
    val req =
      SyncSendV2Request.newBuilder()
        .setSyncHandleId(syncHandleId)
        .setRemoteFilePath(remoteFilePath)
        .setRemoteFileModeBits(remoteFileModeBits)
        .setData(ByteString.copyFrom(data))
        .setBufferSize(bufferSize)
        .setRecordProgress(recordProgress)
        .setCompression(compression)
    device?.let { req.setDevice(it) }
    remoteFileTimeEpochSecs?.let { req.setRemoteFileTimeEpochSecs(it) }
    localFilePath?.let { req.setLocalFilePath(it) }
    fallbackToSendV1?.let { req.setFallbackToSendV1(it) }
    return callUnary(
      opName = "syncSendV2($remoteFilePath)",
      builder = HarnessRequest.newBuilder().setSyncSendV2(req),
      allowErrorKinds = allowErrorKinds,
    ) {
      it.syncTransfer
    }
  }

  fun syncRecv(
    device: DeviceSelector? = null,
    syncHandleId: Long = 0L,
    remoteFilePath: String,
    localFilePath: String? = null,
    bufferSize: Int = 0,
    recordProgress: Boolean = false,
  ): HarnessOutcome<SyncRecvResult> {
    val req =
      SyncRecvRequest.newBuilder()
        .setSyncHandleId(syncHandleId)
        .setRemoteFilePath(remoteFilePath)
        .setBufferSize(bufferSize)
        .setRecordProgress(recordProgress)
    device?.let { req.setDevice(it) }
    localFilePath?.let { req.setLocalFilePath(it) }
    return callUnary("syncRecv($remoteFilePath)", HarnessRequest.newBuilder().setSyncRecv(req)) { it.syncRecv }
  }

  fun syncStat(device: DeviceSelector? = null, syncHandleId: Long = 0L, remoteFilePath: String): HarnessOutcome<SyncStatResult> {
    val req = SyncStatRequest.newBuilder().setSyncHandleId(syncHandleId).setRemoteFilePath(remoteFilePath)
    device?.let { req.setDevice(it) }
    return callUnary("syncStat($remoteFilePath)", HarnessRequest.newBuilder().setSyncStat(req)) { it.syncStat }
  }

  fun syncStatV2(
    device: DeviceSelector? = null,
    syncHandleId: Long = 0L,
    remoteFilePath: String,
    fallbackToStatV1: Boolean? = null,
  ): HarnessOutcome<FileStatV2> {
    val req = SyncStatV2Request.newBuilder().setSyncHandleId(syncHandleId).setRemoteFilePath(remoteFilePath)
    device?.let { req.setDevice(it) }
    fallbackToStatV1?.let { req.setFallbackToStatV1(it) }
    return callUnary("syncStatV2($remoteFilePath)", HarnessRequest.newBuilder().setSyncStatV2(req)) { it.syncStatV2 }
  }

  fun syncList(
    device: DeviceSelector? = null,
    syncHandleId: Long = 0L,
    remoteFilePath: String,
    skipDotEntries: Boolean? = null,
  ): HarnessOutcome<DirectoryEntryList> {
    val req = SyncListRequest.newBuilder().setSyncHandleId(syncHandleId).setRemoteFilePath(remoteFilePath)
    device?.let { req.setDevice(it) }
    skipDotEntries?.let { req.setSkipDotEntries(it) }
    return callUnary("syncList($remoteFilePath)", HarnessRequest.newBuilder().setSyncList(req)) { it.syncList }
  }

  fun syncListV2(
    device: DeviceSelector? = null,
    syncHandleId: Long = 0L,
    remoteFilePath: String,
    skipDotEntries: Boolean? = null,
    skipErrorEntries: Boolean? = null,
    fallbackToListV1: Boolean? = null,
  ): HarnessOutcome<DirectoryEntryV2List> {
    val req = SyncListV2Request.newBuilder().setSyncHandleId(syncHandleId).setRemoteFilePath(remoteFilePath)
    device?.let { req.setDevice(it) }
    skipDotEntries?.let { req.setSkipDotEntries(it) }
    skipErrorEntries?.let { req.setSkipErrorEntries(it) }
    fallbackToListV1?.let { req.setFallbackToListV1(it) }
    return callUnary("syncListV2($remoteFilePath)", HarnessRequest.newBuilder().setSyncListV2(req)) { it.syncListV2 }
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
