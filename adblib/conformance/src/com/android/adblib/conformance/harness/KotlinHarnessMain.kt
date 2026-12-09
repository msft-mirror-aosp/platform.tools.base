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
package com.android.adblib.conformance.harness

import com.android.adblib.AdbActivityManagerException
import com.android.adblib.AdbDeviceFailResponseException
import com.android.adblib.AdbHostFailResponseException
import com.android.adblib.AdbHostServices
import com.android.adblib.AdbIOTimeoutException
import com.android.adblib.AdbPackageManagerException
import com.android.adblib.AdbProtocolErrorException
import com.android.adblib.AdbServerChannelProvider
import com.android.adblib.AdbSession
import com.android.adblib.AdbSessionHost
import com.android.adblib.ClosedSessionException
import com.android.adblib.DeviceAddress
import com.android.adblib.DeviceConnectionType
import com.android.adblib.DeviceInfo
import com.android.adblib.DeviceList
import com.android.adblib.DeviceSelector
import com.android.adblib.DeviceState
import com.android.adblib.ErrorLine
import com.android.adblib.ForwardSocketInfo
import com.android.adblib.ForwardSocketList
import com.android.adblib.MdnsCheckResult
import com.android.adblib.MdnsServiceInfo
import com.android.adblib.MdnsServiceList
import com.android.adblib.MdnsServices
import com.android.adblib.MdnsStatus
import com.android.adblib.MdnsTrackServiceInfo
import com.android.adblib.PairResult
import com.android.adblib.ServerStatus
import com.android.adblib.SocketSpec
import com.android.adblib.WaitForState
import com.android.adblib.WaitForTransport
import com.android.adblib.availableFeatures
import com.android.adblib.conformance.proto.BoolResponse
import com.android.adblib.conformance.proto.CancelRequest
import com.android.adblib.conformance.proto.DeviceConnectionType as ProtoDeviceConnectionType
import com.android.adblib.conformance.proto.DeviceInfo as ProtoDeviceInfo
import com.android.adblib.conformance.proto.DeviceInfoFormat as ProtoDeviceInfoFormat
import com.android.adblib.conformance.proto.DeviceList as ProtoDeviceList
import com.android.adblib.conformance.proto.DeviceSelector as ProtoDeviceSelector
import com.android.adblib.conformance.proto.DeviceState as ProtoDeviceState
import com.android.adblib.conformance.proto.DeviceStateResponse
import com.android.adblib.conformance.proto.EmptyResponse
import com.android.adblib.conformance.proto.ErrorKind
import com.android.adblib.conformance.proto.ErrorLine as ProtoErrorLine
import com.android.adblib.conformance.proto.ForwardSocketInfo as ProtoForwardSocketInfo
import com.android.adblib.conformance.proto.ForwardSocketList as ProtoForwardSocketList
import com.android.adblib.conformance.proto.HarnessError
import com.android.adblib.conformance.proto.HarnessEvent
import com.android.adblib.conformance.proto.HarnessRequest
import com.android.adblib.conformance.proto.Int32Response
import com.android.adblib.conformance.proto.MdnsBackend as ProtoMdnsBackend
import com.android.adblib.conformance.proto.MdnsCheckResult as ProtoMdnsCheckResult
import com.android.adblib.conformance.proto.MdnsPairingService as ProtoMdnsPairingService
import com.android.adblib.conformance.proto.MdnsServiceInfo as ProtoMdnsServiceInfo
import com.android.adblib.conformance.proto.MdnsServiceList as ProtoMdnsServiceList
import com.android.adblib.conformance.proto.MdnsServices as ProtoMdnsServices
import com.android.adblib.conformance.proto.MdnsStatus as ProtoMdnsStatus
import com.android.adblib.conformance.proto.MdnsTcpService as ProtoMdnsTcpService
import com.android.adblib.conformance.proto.MdnsTlsService as ProtoMdnsTlsService
import com.android.adblib.conformance.proto.MdnsTrackServiceInfo as ProtoMdnsTrackServiceInfo
import com.android.adblib.conformance.proto.OkResponse
import com.android.adblib.conformance.proto.OpenSessionRequest
import com.android.adblib.conformance.proto.OpenSessionResponse
import com.android.adblib.conformance.proto.OptionalStringResponse
import com.android.adblib.conformance.proto.PairResult as ProtoPairResult
import com.android.adblib.conformance.proto.ServerStatus as ProtoServerStatus
import com.android.adblib.conformance.proto.ServiceInstanceName as ProtoServiceInstanceName
import com.android.adblib.conformance.proto.SocketSpec as ProtoSocketSpec
import com.android.adblib.conformance.proto.StreamEnd
import com.android.adblib.conformance.proto.StreamItem
import com.android.adblib.conformance.proto.StringListResponse
import com.android.adblib.conformance.proto.StringResponse
import com.android.adblib.conformance.proto.UsbBackend as ProtoUsbBackend
import com.android.adblib.conformance.proto.WaitForState as ProtoWaitForState
import com.android.adblib.conformance.proto.WaitForTransport as ProtoWaitForTransport
import com.android.adblib.hasAvailableFeature
import com.android.adblib.isKnownDevice
import com.android.fakeadbserver.daemon.ControlFraming
import com.google.protobuf.InvalidProtocolBufferException
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.InterruptedByTimeoutException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Minimal pass-through conformance harness wrapping Kotlin `adblib`.
 *
 * Strict pass-through rule: this binary performs no retries, fallbacks, defaults, or error rewriting. All library exceptions flow through a
 * single `when` expression into [HarnessError].
 */
object KotlinHarnessMain {

  private class SessionHandle(
    val host: AdbSessionHost,
    val session: AdbSession,
    val adbPort: AtomicInteger,
  ) : AutoCloseable {
    override fun close() {
      runCatching { session.close() }
      runCatching { host.close() }
    }
  }

  private data class ActiveJob(val sessionId: Long, val job: Job)

  private val nextSessionId = AtomicLong(1)
  private val sessions = ConcurrentHashMap<Long, SessionHandle>()
  private val closedSessionIds = ConcurrentHashMap.newKeySet<Long>()
  private val activeJobs = ConcurrentHashMap<Long, ActiveJob>()
  private val writeLock = Any()

  @JvmStatic
  fun main(args: Array<String>) {
    // Save raw binary stdout before redirecting System.out to System.err so stray prints never
    // corrupt length-prefixed Protobuf framing.
    val protoOut = BufferedOutputStream(System.out)
    val protoIn = BufferedInputStream(System.`in`)
    System.setOut(System.err)

    val harnessScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      while (true) {
        val frame = ControlFraming.readFrame(protoIn) ?: break
        val request = HarnessRequest.parseFrom(frame)
        dispatch(request, harnessScope, protoOut)
      }
    } finally {
      harnessScope.cancel()
      cleanupAllSessions()
    }
  }

  private fun cleanupAllSessions() {
    for ((_, handle) in sessions) {
      handle.close()
    }
    sessions.clear()
  }

  private fun emit(out: OutputStream, event: HarnessEvent) {
    val bytes = event.toByteArray()
    synchronized(writeLock) { ControlFraming.writeFrame(out, bytes) }
  }

  private fun emitOk(out: OutputStream, requestId: Long, ok: OkResponse) {
    emit(out, HarnessEvent.newBuilder().setRequestId(requestId).setOk(ok).build())
  }

  private fun emitError(
    out: OutputStream,
    requestId: Long,
    error: Throwable,
    fallbackSelector: ProtoDeviceSelector? = null,
  ) {
    emit(out, HarnessEvent.newBuilder().setRequestId(requestId).setError(mapError(error, fallbackSelector)).build())
  }

  private fun dispatch(request: HarnessRequest, scope: CoroutineScope, out: OutputStream) {
    val reqId = request.requestId
    when (request.opCase) {
      HarnessRequest.OpCase.OPEN_SESSION -> {
        try {
          val ok = handleOpenSession(request.openSession)
          emitOk(out, reqId, ok)
        } catch (t: Throwable) {
          emitError(out, reqId, t)
        }
      }
      HarnessRequest.OpCase.UPDATE_SESSION_PORT -> {
        try {
          requireSessionHandle(request.sessionId).adbPort.set(request.updateSessionPort.adbPort)
          emitOk(out, reqId, okEmpty())
        } catch (t: Throwable) {
          emitError(out, reqId, t)
        }
      }
      HarnessRequest.OpCase.CLOSE_SESSION -> {
        try {
          val jobs = cancelSessionJobs(request.sessionId)
          closedSessionIds.add(request.sessionId)
          val handle = sessions.remove(request.sessionId)
          handle?.close()
          runBlocking {
            withTimeoutOrNull(5_000L) {
              for (j in jobs) {
                j.join()
              }
              handle?.session?.scope?.coroutineContext?.get(Job)?.join()
            }
          }
          emitOk(out, reqId, okEmpty())
        } catch (t: Throwable) {
          emitError(out, reqId, t)
        }
      }
      HarnessRequest.OpCase.CANCEL -> {
        try {
          handleCancel(request.cancel)
          emitOk(out, reqId, okEmpty())
        } catch (t: Throwable) {
          emitError(out, reqId, t)
        }
      }
      else -> {
        val fallbackSelector = extractRequestSelector(request)
        val terminalEmitted = AtomicBoolean(false)
        val job =
          scope.launch(start = CoroutineStart.LAZY) {
            try {
              executeOperation(request, out)
              terminalEmitted.set(true)
            } catch (t: Throwable) {
              if (terminalEmitted.compareAndSet(false, true)) {
                emitError(out, reqId, t, fallbackSelector)
              }
            }
          }
        activeJobs[reqId] = ActiveJob(request.sessionId, job)
        job.invokeOnCompletion { cause ->
          activeJobs.remove(reqId)
          if (cause != null && terminalEmitted.compareAndSet(false, true)) {
            emitError(out, reqId, cause, fallbackSelector)
          }
        }
        job.start()
      }
    }
  }

  private fun cancelSessionJobs(sessionId: Long): List<Job> {
    if (sessionId <= 0L) return emptyList()
    val err = CancellationException("Session $sessionId closed")
    val cancelled = mutableListOf<Job>()
    for ((id, entry) in activeJobs) {
      if (entry.sessionId == sessionId) {
        entry.job.cancel(err)
        activeJobs.remove(id, entry)
        cancelled.add(entry.job)
      }
    }
    return cancelled
  }

  private fun extractRequestSelector(request: HarnessRequest): ProtoDeviceSelector? =
    when (request.opCase) {
      HarnessRequest.OpCase.HOST_DEVICE_FEATURES -> request.hostDeviceFeatures.device
      HarnessRequest.OpCase.HOST_AVAILABLE_FEATURES -> request.hostAvailableFeatures.device
      HarnessRequest.OpCase.HOST_HAS_AVAILABLE_FEATURE -> request.hostHasAvailableFeature.device
      HarnessRequest.OpCase.HOST_FORWARD -> request.hostForward.device
      HarnessRequest.OpCase.HOST_KILL_FORWARD -> request.hostKillForward.device
      HarnessRequest.OpCase.HOST_KILL_FORWARD_ALL -> request.hostKillForwardAll.device
      HarnessRequest.OpCase.HOST_GET_STATE -> request.hostGetState.device
      HarnessRequest.OpCase.HOST_GET_SERIAL_NO -> request.hostGetSerialNo.device
      HarnessRequest.OpCase.HOST_GET_DEV_PATH -> request.hostGetDevPath.device
      HarnessRequest.OpCase.HOST_WAIT_FOR -> request.hostWaitFor.device
      else -> null
    }

  private fun handleOpenSession(req: OpenSessionRequest): OkResponse {
    val host = AdbSessionHost()
    val portRef = AtomicInteger(req.adbPort)
    val channelProvider = AdbServerChannelProvider.createOpenLocalHost(host) { portRef.get() }
    val session =
      if (req.connectTimeoutMs > 0) {
        AdbSession.create(host, channelProvider, Duration.ofMillis(req.connectTimeoutMs))
      } else {
        AdbSession.create(host, channelProvider)
      }
    val id = nextSessionId.getAndIncrement()
    sessions[id] = SessionHandle(host, session, portRef)
    return OkResponse.newBuilder().setOpenSession(OpenSessionResponse.newBuilder().setSessionId(id)).build()
  }

  private fun handleCancel(req: CancelRequest) {
    activeJobs[req.targetRequestId]?.job?.cancel(CancellationException("Cancelled via harness"))
  }

  private fun requireSessionHandle(sessionId: Long): SessionHandle {
    sessions[sessionId]?.let { return it }
    if (sessionId in closedSessionIds) {
      throw ClosedSessionException("Session $sessionId has been closed")
    }
    throw IllegalArgumentException("Unknown session_id: $sessionId")
  }

  private suspend fun executeOperation(request: HarnessRequest, out: OutputStream) {
    val reqId = request.requestId
    val session = requireSessionHandle(request.sessionId).session
    val hostServices = session.hostServices

    when (request.opCase) {
      HarnessRequest.OpCase.HOST_VERSION -> {
        val version = hostServices.version()
        emitOk(
          out,
          reqId,
          OkResponse.newBuilder().setInt32Value(Int32Response.newBuilder().setValue(version)).build(),
        )
      }
      HarnessRequest.OpCase.HOST_FEATURES -> {
        val features = hostServices.hostFeatures()
        emitOk(out, reqId, okStringList(features))
      }
      HarnessRequest.OpCase.HOST_SERVER_STATUS -> {
        val status = hostServices.serverStatus()
        emitOk(out, reqId, OkResponse.newBuilder().setServerStatus(status.toProto()).build())
      }
      HarnessRequest.OpCase.HOST_DEVICES -> {
        val list = hostServices.devices(request.hostDevices.format.toAdblib())
        emitOk(out, reqId, OkResponse.newBuilder().setDeviceList(list.toProto()).build())
      }
      HarnessRequest.OpCase.HOST_TRACK_DEVICES -> {
        val req = request.hostTrackDevices
        val flow = hostServices.trackDevices(req.format.toAdblib())
        val maxItems = if (req.hasMaxItems() && req.maxItems > 0) req.maxItems else null
        collectStream(out, reqId, flow, maxItems) { list ->
          StreamItem.newBuilder().setDeviceList(list.toProto()).build()
        }
      }
      HarnessRequest.OpCase.HOST_KILL -> {
        hostServices.kill()
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.HOST_MDNS_CHECK -> {
        val res = hostServices.mdnsCheck()
        emitOk(out, reqId, OkResponse.newBuilder().setMdnsCheck(res.toProto()).build())
      }
      HarnessRequest.OpCase.HOST_MDNS_SERVICES -> {
        val list = hostServices.mdnsServices()
        emitOk(out, reqId, OkResponse.newBuilder().setMdnsServiceList(list.toProto()).build())
      }
      HarnessRequest.OpCase.HOST_TRACK_MDNS_SERVICES -> {
        val req = request.hostTrackMdnsServices
        val flow = hostServices.trackMdnsServices()
        val maxItems = if (req.hasMaxItems() && req.maxItems > 0) req.maxItems else null
        collectStream(out, reqId, flow, maxItems) { mdns ->
          StreamItem.newBuilder().setMdnsServices(mdns.toProto()).build()
        }
      }
      HarnessRequest.OpCase.HOST_PAIR -> {
        val req = request.hostPair
        val res = hostServices.pair(DeviceAddress(req.deviceAddress), req.pairingCode)
        emitOk(out, reqId, OkResponse.newBuilder().setPairResult(res.toProto()).build())
      }
      HarnessRequest.OpCase.HOST_GET_STATE -> {
        val state = hostServices.getState(request.hostGetState.device.toAdblib())
        emitOk(
          out,
          reqId,
          OkResponse.newBuilder().setDeviceState(DeviceStateResponse.newBuilder().setState(state.toProto())).build(),
        )
      }
      HarnessRequest.OpCase.HOST_GET_SERIAL_NO -> {
        val req = request.hostGetSerialNo
        val serial = hostServices.getSerialNo(req.device.toAdblib(), req.forceRoundTrip)
        emitOk(
          out,
          reqId,
          OkResponse.newBuilder().setStringValue(StringResponse.newBuilder().setValue(serial)).build(),
        )
      }
      HarnessRequest.OpCase.HOST_GET_DEV_PATH -> {
        val path = hostServices.getDevPath(request.hostGetDevPath.device.toAdblib())
        emitOk(
          out,
          reqId,
          OkResponse.newBuilder().setStringValue(StringResponse.newBuilder().setValue(path)).build(),
        )
      }
      HarnessRequest.OpCase.HOST_DEVICE_FEATURES -> {
        val features = hostServices.features(request.hostDeviceFeatures.device.toAdblib())
        emitOk(out, reqId, okStringList(features))
      }
      HarnessRequest.OpCase.HOST_AVAILABLE_FEATURES -> {
        val features = hostServices.availableFeatures(request.hostAvailableFeatures.device.toAdblib())
        emitOk(out, reqId, okStringList(features))
      }
      HarnessRequest.OpCase.HOST_HAS_AVAILABLE_FEATURE -> {
        val req = request.hostHasAvailableFeature
        val present = hostServices.hasAvailableFeature(req.device.toAdblib(), req.feature)
        emitOk(
          out,
          reqId,
          OkResponse.newBuilder().setBoolValue(BoolResponse.newBuilder().setValue(present)).build(),
        )
      }
      HarnessRequest.OpCase.HOST_IS_KNOWN_DEVICE -> {
        val known = hostServices.isKnownDevice(request.hostIsKnownDevice.serialNumber)
        emitOk(
          out,
          reqId,
          OkResponse.newBuilder().setBoolValue(BoolResponse.newBuilder().setValue(known)).build(),
        )
      }
      HarnessRequest.OpCase.HOST_LIST_FORWARD -> {
        val list = hostServices.listForward()
        emitOk(out, reqId, OkResponse.newBuilder().setForwardSocketList(list.toProto()).build())
      }
      HarnessRequest.OpCase.HOST_FORWARD -> {
        val req = request.hostForward
        val port =
          hostServices.forward(
            device = req.device.toAdblib(),
            local = req.local.toAdblib(),
            remote = req.remote.toAdblib(),
            rebind = req.rebind,
          )
        val builder = OptionalStringResponse.newBuilder()
        if (port != null) {
          builder.setValue(port)
        }
        emitOk(out, reqId, OkResponse.newBuilder().setOptionalString(builder).build())
      }
      HarnessRequest.OpCase.HOST_KILL_FORWARD -> {
        val req = request.hostKillForward
        hostServices.killForward(req.device.toAdblib(), req.local.toAdblib())
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.HOST_KILL_FORWARD_ALL -> {
        hostServices.killForwardAll(request.hostKillForwardAll.device.toAdblib())
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.HOST_CONNECT -> {
        hostServices.connect(DeviceAddress(request.hostConnect.deviceAddress))
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.HOST_DISCONNECT -> {
        hostServices.disconnect(DeviceAddress(request.hostDisconnect.deviceAddress))
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.HOST_WAIT_FOR -> {
        val req = request.hostWaitFor
        hostServices.waitFor(
          req.device.toAdblib(),
          req.state.toAdblib(),
          req.transport.toAdblib(),
        )
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.OP_NOT_SET,
      HarnessRequest.OpCase.OPEN_SESSION,
      HarnessRequest.OpCase.UPDATE_SESSION_PORT,
      HarnessRequest.OpCase.CLOSE_SESSION,
      HarnessRequest.OpCase.CANCEL,
      null -> throw IllegalArgumentException("Unexpected request op: ${request.opCase}")
    }
  }

  private suspend fun <T> collectStream(
    out: OutputStream,
    requestId: Long,
    flow: Flow<T>,
    maxItems: Int?,
    toItem: (T) -> StreamItem,
  ) {
    val bounded = if (maxItems != null) flow.take(maxItems) else flow
    bounded.collect { value ->
      emit(
        out,
        HarnessEvent.newBuilder().setRequestId(requestId).setStreamItem(toItem(value)).build(),
      )
    }
    emit(
      out,
      HarnessEvent.newBuilder().setRequestId(requestId).setStreamEnd(StreamEnd.getDefaultInstance()).build(),
    )
  }

  private fun okEmpty(): OkResponse = OkResponse.newBuilder().setEmpty(EmptyResponse.getDefaultInstance()).build()

  private fun okStringList(values: Collection<String>): OkResponse =
    OkResponse.newBuilder().setStringList(StringListResponse.newBuilder().addAllValues(values)).build()

  // Single mechanical error mapping expression. No retries, rewrites, or heuristics.
  private fun mapError(t: Throwable, fallbackSelector: ProtoDeviceSelector? = null): HarnessError {
    val b = HarnessError.newBuilder().setDebugMessage("${t.javaClass.simpleName}: ${t.message ?: ""}")
    return when (t) {
      is AdbHostFailResponseException ->
        b.setKind(ErrorKind.ERROR_KIND_HOST_FAIL).setService(t.service).setFailMessage(t.failMessage).build()
      is AdbDeviceFailResponseException ->
        b.setKind(ErrorKind.ERROR_KIND_DEVICE_FAIL)
          .setDevice(t.device.toProtoSafe(fallbackSelector))
          .setService(t.service)
          .setFailMessage(t.failMessage)
          .build()
      is AdbProtocolErrorException -> b.setKind(ErrorKind.ERROR_KIND_PROTOCOL).build()
      is AdbIOTimeoutException,
      is TimeoutCancellationException,
      is InterruptedByTimeoutException,
      is TimeoutException -> b.setKind(ErrorKind.ERROR_KIND_TIMEOUT).build()
      is ClosedSessionException -> b.setKind(ErrorKind.ERROR_KIND_CLOSED_SESSION).build()
      is CancellationException -> b.setKind(ErrorKind.ERROR_KIND_CANCELLED).build()
      is InvalidProtocolBufferException -> b.setKind(ErrorKind.ERROR_KIND_PROTO_DECODE).build()
      is IllegalArgumentException -> b.setKind(ErrorKind.ERROR_KIND_INVALID_ARGUMENT).build()
      is AdbActivityManagerException ->
        b.setKind(ErrorKind.ERROR_KIND_ACTIVITY_MANAGER)
          .setDevice(t.device.toProtoSafe(fallbackSelector))
          .setCommand(t.command)
          .setErrorOutput(t.errorOutput)
          .setIsCommandNotSupported(t.isCommandNotSupported)
          .build()
      is AdbPackageManagerException ->
        b.setKind(ErrorKind.ERROR_KIND_PACKAGE_MANAGER)
          .setDevice(t.device.toProtoSafe(fallbackSelector))
          .setCommand(t.command)
          .setErrorOutput(t.errorOutput)
          .setIsCommandNotSupported(t.isCommandNotSupported)
          .build()
      is IOException -> b.setKind(ErrorKind.ERROR_KIND_IO).build()
      else -> b.setKind(ErrorKind.ERROR_KIND_OTHER).build()
    }
  }
}

// --- Mechanical Proto <-> adblib value conversions ---

private fun ProtoDeviceSelector.toAdblib(): DeviceSelector {
  if (withTransportId) {
    val factory = DeviceSelector.factoryWithTransportId
    return when (kindCase) {
      ProtoDeviceSelector.KindCase.SERIAL_NUMBER -> factory.fromSerialNumber(serialNumber)
      ProtoDeviceSelector.KindCase.TRANSPORT_ID -> DeviceSelector.fromTransportId(transportId)
      ProtoDeviceSelector.KindCase.USB -> factory.usb()
      ProtoDeviceSelector.KindCase.LOCAL -> factory.local()
      ProtoDeviceSelector.KindCase.ANY -> factory.any()
      ProtoDeviceSelector.KindCase.KIND_NOT_SET,
      null -> throw IllegalArgumentException("DeviceSelector.kind is not set")
    }
  }
  return when (kindCase) {
    ProtoDeviceSelector.KindCase.SERIAL_NUMBER -> DeviceSelector.fromSerialNumber(serialNumber)
    ProtoDeviceSelector.KindCase.TRANSPORT_ID -> DeviceSelector.fromTransportId(transportId)
    ProtoDeviceSelector.KindCase.USB -> DeviceSelector.usb()
    ProtoDeviceSelector.KindCase.LOCAL -> DeviceSelector.local()
    ProtoDeviceSelector.KindCase.ANY -> DeviceSelector.any()
    ProtoDeviceSelector.KindCase.KIND_NOT_SET,
    null -> throw IllegalArgumentException("DeviceSelector.kind is not set")
  }
}

private fun DeviceSelector.toProtoSafe(fallback: ProtoDeviceSelector? = null): ProtoDeviceSelector {
  val text = toString()
  val b = ProtoDeviceSelector.newBuilder()
  val parsed =
    when {
      text.startsWith("serial-") -> b.setSerialNumber(text.removePrefix("serial-"))
      text.startsWith("transport-") -> {
        val tid = text.removePrefix("transport-").toLongOrNull()
        if (tid != null) b.setTransportId(tid) else return fallback ?: ProtoDeviceSelector.getDefaultInstance()
      }
      text == "usb" -> b.setUsb(true)
      text == "local" -> b.setLocal(true)
      text == "any" -> b.setAny(true)
      else -> return fallback ?: ProtoDeviceSelector.getDefaultInstance()
    }
  if (fallback != null && fallback.withTransportId && fallback.kindCase == parsed.kindCase) {
    parsed.setWithTransportId(true)
  }
  return parsed.build()
}

private fun ProtoSocketSpec.toAdblib(): SocketSpec =
  when (kindCase) {
    ProtoSocketSpec.KindCase.TCP_PORT -> SocketSpec.Tcp(tcpPort)
    ProtoSocketSpec.KindCase.LOCAL_PATH -> SocketSpec.Local(localPath)
    ProtoSocketSpec.KindCase.LOCAL_ABSTRACT -> SocketSpec.LocalAbstract(localAbstract)
    ProtoSocketSpec.KindCase.LOCAL_RESERVED -> SocketSpec.LocalReserved(localReserved)
    ProtoSocketSpec.KindCase.LOCAL_FILESYSTEM -> SocketSpec.LocalFileSystem(localFilesystem)
    ProtoSocketSpec.KindCase.JDWP_PID -> SocketSpec.Jdwp(jdwpPid)
    ProtoSocketSpec.KindCase.VSOCK -> SocketSpec.VSock(vsock.cid, vsock.port)
    ProtoSocketSpec.KindCase.ACCEPT_FD -> SocketSpec.AcceptFD(acceptFd)
    ProtoSocketSpec.KindCase.SERVICE -> SocketSpec.Service(service)
    ProtoSocketSpec.KindCase.PASS_THROUGH -> SocketSpec.PassThrough(passThrough)
    ProtoSocketSpec.KindCase.KIND_NOT_SET,
    null -> throw IllegalArgumentException("SocketSpec.kind is not set")
  }

private fun ProtoDeviceInfoFormat.toAdblib(): AdbHostServices.DeviceInfoFormat =
  when (this) {
    ProtoDeviceInfoFormat.DEVICE_INFO_FORMAT_SHORT -> AdbHostServices.DeviceInfoFormat.SHORT_FORMAT
    ProtoDeviceInfoFormat.DEVICE_INFO_FORMAT_LONG -> AdbHostServices.DeviceInfoFormat.LONG_FORMAT
    ProtoDeviceInfoFormat.DEVICE_INFO_FORMAT_BINARY_PROTO -> AdbHostServices.DeviceInfoFormat.BINARY_PROTO_FORMAT
    ProtoDeviceInfoFormat.DEVICE_INFO_FORMAT_UNSPECIFIED,
    ProtoDeviceInfoFormat.UNRECOGNIZED -> throw IllegalArgumentException("DeviceInfoFormat is not set: $this")
  }

private fun DeviceState.toProto(): ProtoDeviceState =
  when (this) {
    DeviceState.ONLINE -> ProtoDeviceState.DEVICE_STATE_ONLINE
    DeviceState.OFFLINE -> ProtoDeviceState.DEVICE_STATE_OFFLINE
    DeviceState.BOOTLOADER -> ProtoDeviceState.DEVICE_STATE_BOOTLOADER
    DeviceState.HOST -> ProtoDeviceState.DEVICE_STATE_HOST
    DeviceState.RECOVERY -> ProtoDeviceState.DEVICE_STATE_RECOVERY
    DeviceState.RESCUE -> ProtoDeviceState.DEVICE_STATE_RESCUE
    DeviceState.NO_PERMISSIONS -> ProtoDeviceState.DEVICE_STATE_NO_PERMISSIONS
    DeviceState.SIDELOAD -> ProtoDeviceState.DEVICE_STATE_SIDELOAD
    DeviceState.UNAUTHORIZED -> ProtoDeviceState.DEVICE_STATE_UNAUTHORIZED
    DeviceState.AUTHORIZING -> ProtoDeviceState.DEVICE_STATE_AUTHORIZING
    DeviceState.CONNECTING -> ProtoDeviceState.DEVICE_STATE_CONNECTING
    DeviceState.UNKNOWN -> ProtoDeviceState.DEVICE_STATE_UNKNOWN
    DeviceState.FASTBOOTD -> ProtoDeviceState.DEVICE_STATE_FASTBOOTD
    DeviceState.DETACHED -> ProtoDeviceState.DEVICE_STATE_DETACHED
    DeviceState.DISCONNECTED -> ProtoDeviceState.DEVICE_STATE_DISCONNECTED
  }

private fun ErrorLine.toProto(): ProtoErrorLine =
  ProtoErrorLine.newBuilder().setMessage(message).setLineIndex(lineIndex).setRawLineText(rawLineText).build()

private fun DeviceInfo.toProto(): ProtoDeviceInfo {
  val b =
    ProtoDeviceInfo.newBuilder()
      .setSerialNumber(serialNumber)
      .setDeviceState(deviceState.toProto())
      .putAllAdditionalFields(additionalFields)
  product?.let { b.setProduct(it) }
  model?.let { b.setModel(it) }
  device?.let { b.setDevice(it) }
  transportId?.let { b.setTransportId(it) }
  connectionType?.let {
    b.setConnectionType(
      when (it) {
        DeviceConnectionType.USB -> ProtoDeviceConnectionType.DEVICE_CONNECTION_TYPE_USB
        DeviceConnectionType.SOCKET -> ProtoDeviceConnectionType.DEVICE_CONNECTION_TYPE_SOCKET
      }
    )
  }
  negotiatedSpeed?.let { b.setNegotiatedSpeed(it) }
  maxSpeed?.let { b.setMaxSpeed(it) }
  return b.build()
}

private fun DeviceList.toProto(): ProtoDeviceList =
  ProtoDeviceList.newBuilder().addAllEntries(entries.map { it.toProto() }).addAllErrors(errors.map { it.toProto() }).build()

private fun ServerStatus.toProto(): ProtoServerStatus {
  val b =
    ProtoServerStatus.newBuilder()
      .setUsbBackend(
        when (usbBackend) {
          ServerStatus.UsbBackend.UNKNOWN -> ProtoUsbBackend.USB_BACKEND_UNKNOWN
          ServerStatus.UsbBackend.LIBUSB -> ProtoUsbBackend.USB_BACKEND_LIBUSB
          ServerStatus.UsbBackend.NATIVE -> ProtoUsbBackend.USB_BACKEND_NATIVE
          ServerStatus.UsbBackend.USB_DISABLED -> ProtoUsbBackend.USB_BACKEND_USB_DISABLED
          ServerStatus.UsbBackend.LIBADBUSB -> ProtoUsbBackend.USB_BACKEND_LIBADBUSB
        }
      )
      .setUsbBackendForced(usbBackendForced)
      .setMdnsBackend(
        when (mdnsBackEnd) {
          ServerStatus.MdnsBackend.UNKNOWN -> ProtoMdnsBackend.MDNS_BACKEND_UNKNOWN
          ServerStatus.MdnsBackend.BONJOUR -> ProtoMdnsBackend.MDNS_BACKEND_BONJOUR
          ServerStatus.MdnsBackend.OPENSCREEN -> ProtoMdnsBackend.MDNS_BACKEND_OPENSCREEN
          ServerStatus.MdnsBackend.LIBADBMDNS -> ProtoMdnsBackend.MDNS_BACKEND_LIBADBMDNS
          ServerStatus.MdnsBackend.MDNS_DISABLED -> ProtoMdnsBackend.MDNS_BACKEND_MDNS_DISABLED
        }
      )
      .setMdnsBackendForced(mdnsBackEndForced)
      .setVersion(version)
      .setBuild(build)
      .setAbsoluteLogPath(absoluteLogPath)
      .setAbsoluteExecutablePath(absoluteExecutablePath)
      .setOs(os)
  traceLevel?.let { b.setTraceLevel(it) }
  burstMode?.let { b.setBurstMode(it) }
  mdnsEnabled?.let { b.setMdnsEnabled(it) }
  keystorePath?.let { b.setKeystorePath(it) }
  knownHostsPath?.let { b.setKnownHostsPath(it) }
  return b.build()
}

private fun MdnsCheckResult.toProto(): ProtoMdnsCheckResult =
  ProtoMdnsCheckResult.newBuilder()
    .setStatus(
      when (status) {
        MdnsStatus.Enabled -> ProtoMdnsStatus.MDNS_STATUS_ENABLED
        MdnsStatus.Disabled -> ProtoMdnsStatus.MDNS_STATUS_DISABLED
      }
    )
    .setRawText(rawText)
    .build()

private fun MdnsServiceInfo.toProto(): ProtoMdnsServiceInfo =
  ProtoMdnsServiceInfo.newBuilder()
    .setInstanceName(instanceName)
    .setServiceName(serviceName)
    .setDeviceAddress(deviceAddress.address)
    .build()

private fun MdnsServiceList.toProto(): ProtoMdnsServiceList =
  ProtoMdnsServiceList.newBuilder().addAllEntries(entries.map { it.toProto() }).addAllErrors(errors.map { it.toProto() }).build()

private fun MdnsTrackServiceInfo.toProto(): ProtoMdnsTrackServiceInfo {
  val b =
    ProtoMdnsTrackServiceInfo.newBuilder()
      .setServiceInstanceName(
        ProtoServiceInstanceName.newBuilder()
          .setInstance(serviceInstanceName.instance)
          .setService(serviceInstanceName.service)
          .setDomain(serviceInstanceName.domain)
      )
      .setIpv4(ipv4)
      .addAllIpv6(ipv6)
      .setPort(port)
  deviceModel?.let { b.setDeviceModel(it) }
  buildVersionSdkFull?.let { b.setBuildVersionSdkFull(it) }
  givenName?.let { b.setGivenName(it) }
  serial?.let { b.setSerial(it) }
  mdnsServiceVersion?.let { b.setMdnsServiceVersion(it) }
  hostname?.let { b.setHostname(it) }
  return b.build()
}

private fun MdnsServices.toProto(): ProtoMdnsServices =
  ProtoMdnsServices.newBuilder()
    .addAllTcpMdnsServices(
      tcpMdnsServices.map {
        ProtoMdnsTcpService.newBuilder().setMdnsService(it.mdnsService.toProto()).build()
      }
    )
    .addAllTlsMdnsServices(
      tlsMdnsServices.map {
        ProtoMdnsTlsService.newBuilder().setService(it.service.toProto()).setKnownDevice(it.knownDevice).build()
      }
    )
    .addAllPairingMdnsServices(
      pairingMdnsServices.map {
        ProtoMdnsPairingService.newBuilder().setMdnsService(it.mdnsService.toProto()).build()
      }
    )
    .build()

private fun PairResult.toProto(): ProtoPairResult {
  val b = ProtoPairResult.newBuilder().setSuccess(success).setRawText(rawText)
  deviceAddress?.let { b.setDeviceAddress(it.address) }
  serviceGuid?.let { b.setServiceGuid(it) }
  return b.build()
}

private fun ForwardSocketInfo.toProto(): ProtoForwardSocketInfo =
  ProtoForwardSocketInfo.newBuilder()
    .setDeviceSerial(deviceSerial)
    .setLocal(local.toQueryString())
    .setRemote(remote.toQueryString())
    .build()

private fun ForwardSocketList.toProto(): ProtoForwardSocketList =
  ProtoForwardSocketList.newBuilder().addAllEntries(entries.map { it.toProto() }).addAllErrors(errors.map { it.toProto() }).build()

private fun ProtoWaitForState.toAdblib(): WaitForState =
  when (this) {
    ProtoWaitForState.WAIT_FOR_STATE_ONLINE -> WaitForState.ONLINE
    ProtoWaitForState.WAIT_FOR_STATE_RECOVERY -> WaitForState.RECOVERY
    ProtoWaitForState.WAIT_FOR_STATE_RESCUE -> WaitForState.RESCUE
    ProtoWaitForState.WAIT_FOR_STATE_SIDELOAD -> WaitForState.SIDELOAD
    ProtoWaitForState.WAIT_FOR_STATE_BOOTLOADER -> WaitForState.BOOTLOADER
    ProtoWaitForState.WAIT_FOR_STATE_ANY -> WaitForState.ANY
    ProtoWaitForState.WAIT_FOR_STATE_DISCONNECT -> WaitForState.DISCONNECT
    ProtoWaitForState.WAIT_FOR_STATE_UNSPECIFIED,
    ProtoWaitForState.UNRECOGNIZED -> throw IllegalArgumentException("WaitForState is not set: $this")
  }

private fun ProtoWaitForTransport.toAdblib(): WaitForTransport =
  when (this) {
    ProtoWaitForTransport.WAIT_FOR_TRANSPORT_USB -> WaitForTransport.USB
    ProtoWaitForTransport.WAIT_FOR_TRANSPORT_LOCAL -> WaitForTransport.LOCAL
    ProtoWaitForTransport.WAIT_FOR_TRANSPORT_ANY -> WaitForTransport.ANY
    ProtoWaitForTransport.WAIT_FOR_TRANSPORT_UNSPECIFIED,
    ProtoWaitForTransport.UNRECOGNIZED -> throw IllegalArgumentException("WaitForTransport is not set: $this")
  }
