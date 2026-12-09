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
import com.android.adblib.AdbDeviceSyncServices
import com.android.adblib.AdbHostFailResponseException
import com.android.adblib.AdbHostServices
import com.android.adblib.AdbIOTimeoutException
import com.android.adblib.AdbOutputChannel
import com.android.adblib.AdbPackageManagerException
import com.android.adblib.AdbProtocolErrorException
import com.android.adblib.AdbServerChannelProvider
import com.android.adblib.AdbSession
import com.android.adblib.AdbSessionHost
import com.android.adblib.AmCapabilitiesResult
import com.android.adblib.AppProcessEntry
import com.android.adblib.ByteBufferAdbInputChannel
import com.android.adblib.ClosedSessionException
import com.android.adblib.ConnectedDevice
import com.android.adblib.ConnectedDeviceList
import com.android.adblib.DeviceAddress
import com.android.adblib.DeviceConnectionType
import com.android.adblib.DeviceInfo
import com.android.adblib.DeviceList
import com.android.adblib.DeviceProperty
import com.android.adblib.DeviceSelector
import com.android.adblib.DeviceState
import com.android.adblib.DirectoryEntry
import com.android.adblib.DirectoryEntryV2
import com.android.adblib.ErrorLine
import com.android.adblib.FileStat
import com.android.adblib.FileStatV2
import com.android.adblib.ForwardSocketInfo
import com.android.adblib.ForwardSocketList
import com.android.adblib.INFINITE_DURATION
import com.android.adblib.MdnsCheckResult
import com.android.adblib.MdnsServiceInfo
import com.android.adblib.MdnsServiceList
import com.android.adblib.MdnsServices
import com.android.adblib.MdnsStatus
import com.android.adblib.MdnsTrackServiceInfo
import com.android.adblib.PairResult
import com.android.adblib.RemoteFileMode
import com.android.adblib.ReverseSocketInfo
import com.android.adblib.ReverseSocketList
import com.android.adblib.RootResult
import com.android.adblib.SYNC_DATA_MAX
import com.android.adblib.ServerStatus
import com.android.adblib.ShellCollector
import com.android.adblib.ShellCommand
import com.android.adblib.ShellCommandOutputElement
import com.android.adblib.ShellOptions
import com.android.adblib.ShellV2Collector
import com.android.adblib.SocketSpec
import com.android.adblib.StateFlowStatus
import com.android.adblib.SyncProgress
import com.android.adblib.TrackedDeviceList
import com.android.adblib.WaitForState
import com.android.adblib.WaitForTransport
import com.android.adblib.abbCommand
import com.android.adblib.activityManager
import com.android.adblib.activityManagerServices
import com.android.adblib.availableFeatures
import com.android.adblib.conformance.proto.AbbProtocolChoice
import com.android.adblib.conformance.proto.AmCapabilitiesResult as ProtoAmCapabilitiesResult
import com.android.adblib.conformance.proto.AmVmInfo
import com.android.adblib.conformance.proto.AppProcessEntry as ProtoAppProcessEntry
import com.android.adblib.conformance.proto.AppProcessList
import com.android.adblib.conformance.proto.BoolResponse
import com.android.adblib.conformance.proto.BytesResponse
import com.android.adblib.conformance.proto.CancelRequest
import com.android.adblib.conformance.proto.ConnectedDeviceAmOp
import com.android.adblib.conformance.proto.ConnectedDeviceHandleResponse
import com.android.adblib.conformance.proto.ConnectedDevicePmOp
import com.android.adblib.conformance.proto.ConnectedDevicePropertiesOp
import com.android.adblib.conformance.proto.ConnectedDeviceReverseForwardOp
import com.android.adblib.conformance.proto.ConnectedDeviceStateResponse
import com.android.adblib.conformance.proto.DeviceConnectionType as ProtoDeviceConnectionType
import com.android.adblib.conformance.proto.DeviceInfo as ProtoDeviceInfo
import com.android.adblib.conformance.proto.DeviceInfoFormat as ProtoDeviceInfoFormat
import com.android.adblib.conformance.proto.DeviceList as ProtoDeviceList
import com.android.adblib.conformance.proto.DeviceProperty as ProtoDeviceProperty
import com.android.adblib.conformance.proto.DevicePropertyList
import com.android.adblib.conformance.proto.DeviceSelector as ProtoDeviceSelector
import com.android.adblib.conformance.proto.DeviceState as ProtoDeviceState
import com.android.adblib.conformance.proto.DeviceStateResponse
import com.android.adblib.conformance.proto.DirectoryEntry as ProtoDirectoryEntry
import com.android.adblib.conformance.proto.DirectoryEntryList
import com.android.adblib.conformance.proto.DirectoryEntryV2 as ProtoDirectoryEntryV2
import com.android.adblib.conformance.proto.DirectoryEntryV2List
import com.android.adblib.conformance.proto.EmptyResponse
import com.android.adblib.conformance.proto.ErrorKind
import com.android.adblib.conformance.proto.ErrorLine as ProtoErrorLine
import com.android.adblib.conformance.proto.FileStat as ProtoFileStat
import com.android.adblib.conformance.proto.FileStatV2 as ProtoFileStatV2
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
import com.android.adblib.conformance.proto.ReverseSocketInfo as ProtoReverseSocketInfo
import com.android.adblib.conformance.proto.ReverseSocketList as ProtoReverseSocketList
import com.android.adblib.conformance.proto.RootResult as ProtoRootResult
import com.android.adblib.conformance.proto.SendV2Compression as ProtoSendV2Compression
import com.android.adblib.conformance.proto.ServerStatus as ProtoServerStatus
import com.android.adblib.conformance.proto.ServiceInstanceName as ProtoServiceInstanceName
import com.android.adblib.conformance.proto.ShellCommandResult
import com.android.adblib.conformance.proto.ShellLineEvent
import com.android.adblib.conformance.proto.ShellOptions as ProtoShellOptions
import com.android.adblib.conformance.proto.ShellOutput
import com.android.adblib.conformance.proto.ShellProtocolChoice
import com.android.adblib.conformance.proto.ShellTerminalType
import com.android.adblib.conformance.proto.SocketSpec as ProtoSocketSpec
import com.android.adblib.conformance.proto.StateFlowStatusKind
import com.android.adblib.conformance.proto.StreamEnd
import com.android.adblib.conformance.proto.StreamItem
import com.android.adblib.conformance.proto.StringListResponse
import com.android.adblib.conformance.proto.StringMapResponse
import com.android.adblib.conformance.proto.StringResponse
import com.android.adblib.conformance.proto.SyncHandleResponse
import com.android.adblib.conformance.proto.SyncProgressSummary
import com.android.adblib.conformance.proto.SyncRecvResult
import com.android.adblib.conformance.proto.SyncStatResult
import com.android.adblib.conformance.proto.SyncTransferResult
import com.android.adblib.conformance.proto.TrackedDeviceListSnapshot
import com.android.adblib.conformance.proto.TrackerSnapshot
import com.android.adblib.conformance.proto.UsbBackend as ProtoUsbBackend
import com.android.adblib.conformance.proto.WaitForState as ProtoWaitForState
import com.android.adblib.conformance.proto.WaitForTransport as ProtoWaitForTransport
import com.android.adblib.connectedDevicesTracker
import com.android.adblib.deviceInfo
import com.android.adblib.deviceProperties
import com.android.adblib.hasAvailableFeature
import com.android.adblib.isCapabilitiesSupported
import com.android.adblib.isCrashSupported
import com.android.adblib.isGcSupported
import com.android.adblib.isKnownDevice
import com.android.adblib.isOnline
import com.android.adblib.isRoot
import com.android.adblib.packageManager
import com.android.adblib.packageManagerServices
import com.android.adblib.reverseForward
import com.android.adblib.rootAndWait
import com.android.adblib.shell
import com.android.adblib.shellCommand
import com.android.adblib.syncRecv
import com.android.adblib.syncSend
import com.android.adblib.syncSendV2
import com.android.adblib.trackDeviceInfo
import com.android.adblib.trackDevices
import com.android.adblib.unRootAndWait
import com.android.adblib.waitForDevice
import com.android.adblib.waitUntilState
import com.android.adblib.withLineCollector
import com.android.adblib.withSyncServices
import com.android.fakeadbserver.daemon.ControlFraming
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.InterruptedByTimeoutException
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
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
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Minimal pass-through conformance harness wrapping Kotlin `adblib`.
 *
 * Strict pass-through rule: this binary performs no retries, fallbacks, defaults, or error rewriting. All library exceptions flow through a
 * single `when` expression into [HarnessError].
 */
object KotlinHarnessMain {

  private class SyncSessionEntry(val sync: AdbDeviceSyncServices, val mutex: Mutex = Mutex())

  private class SessionHandle(
    val host: AdbSessionHost,
    val session: AdbSession,
    val adbPort: AtomicInteger,
  ) : AutoCloseable {
    val nextDeviceHandleId = AtomicLong(1)
    val connectedDevices = ConcurrentHashMap<Long, ConnectedDevice>()
    val nextSyncHandleId = AtomicLong(1)
    private val syncLock = Any()
    private var closed = false
    val syncSessions = ConcurrentHashMap<Long, SyncSessionEntry>()

    fun requireConnectedDevice(handleId: Long): ConnectedDevice {
      return connectedDevices[handleId] ?: throw IllegalArgumentException("Unknown connected_device handle_id: $handleId")
    }

    fun registerSyncSession(sync: AdbDeviceSyncServices): Long {
      synchronized(syncLock) {
        if (closed) {
          runCatching { sync.close() }
          throw ClosedSessionException("Session has been closed")
        }
        val syncId = nextSyncHandleId.getAndIncrement()
        syncSessions[syncId] = SyncSessionEntry(sync)
        return syncId
      }
    }

    fun requireSyncSession(syncHandleId: Long): SyncSessionEntry {
      return syncSessions[syncHandleId] ?: throw IllegalArgumentException("Unknown sync_handle_id: $syncHandleId")
    }

    fun closeSessionOnly() {
      runCatching { session.close() }
    }

    override fun close() {
      val toClose: List<SyncSessionEntry>
      synchronized(syncLock) {
        closed = true
        toClose = syncSessions.values.toList()
        syncSessions.clear()
      }
      for (entry in toClose) {
        runCatching { entry.sync.close() }
      }
      runCatching { session.close() }
      runCatching { host.close() }
      connectedDevices.clear()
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
    // corrupt length-prefixed Protobuf framing. Use FileDescriptor.out directly so I/O errors
    // throw instead of being swallowed by PrintStream.
    val protoOut = BufferedOutputStream(FileOutputStream(FileDescriptor.out))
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
          if (request.closeSession.keepHandle) {
            sessions[request.sessionId]?.closeSessionOnly()
          } else {
            val jobs = cancelSessionJobs(request.sessionId)
            val handle = sessions.remove(request.sessionId)
            if (handle != null) {
              closedSessionIds.add(request.sessionId)
              handle.close()
            }
            runBlocking {
              withTimeoutOrNull(5_000L) {
                for (j in jobs) {
                  j.join()
                }
                handle?.session?.scope?.coroutineContext?.get(Job)?.join()
              }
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
      HarnessRequest.OpCase.DEVICE_SHELL -> request.deviceShell.device
      HarnessRequest.OpCase.DEVICE_EXEC -> request.deviceExec.device
      HarnessRequest.OpCase.DEVICE_RAW_EXEC -> request.deviceRawExec.device
      HarnessRequest.OpCase.DEVICE_SHELL_V2 -> request.deviceShellV2.device
      HarnessRequest.OpCase.DEVICE_SHELL_COMMAND -> request.deviceShellCommand.device
      HarnessRequest.OpCase.DEVICE_SHELL_STREAM -> request.deviceShellStream.device
      HarnessRequest.OpCase.DEVICE_ABB_EXEC -> request.deviceAbbExec.device
      HarnessRequest.OpCase.DEVICE_ABB -> request.deviceAbb.device
      HarnessRequest.OpCase.DEVICE_ABB_COMMAND -> request.deviceAbbCommand.device
      HarnessRequest.OpCase.DEVICE_REVERSE_FORWARD -> request.deviceReverseForward.device
      HarnessRequest.OpCase.DEVICE_REVERSE_KILL_FORWARD -> request.deviceReverseKillForward.device
      HarnessRequest.OpCase.DEVICE_REVERSE_KILL_FORWARD_ALL -> request.deviceReverseKillForwardAll.device
      HarnessRequest.OpCase.DEVICE_REVERSE_LIST_FORWARD -> request.deviceReverseListForward.device
      HarnessRequest.OpCase.DEVICE_ROOT -> request.deviceRoot.device
      HarnessRequest.OpCase.DEVICE_UN_ROOT -> request.deviceUnRoot.device
      HarnessRequest.OpCase.DEVICE_ROOT_AND_WAIT -> request.deviceRootAndWait.device
      HarnessRequest.OpCase.DEVICE_UN_ROOT_AND_WAIT -> request.deviceUnRootAndWait.device
      HarnessRequest.OpCase.DEVICE_TRACK_APP -> request.deviceTrackApp.device
      HarnessRequest.OpCase.DEVICE_PROPERTIES_ALL -> request.devicePropertiesAll.device
      HarnessRequest.OpCase.DEVICE_PROPERTIES_ALL_READONLY -> request.devicePropertiesAllReadonly.device
      HarnessRequest.OpCase.DEVICE_PROPERTIES_API -> request.devicePropertiesApi.device
      HarnessRequest.OpCase.SYNC_OPEN -> request.syncOpen.device
      HarnessRequest.OpCase.SYNC_SEND -> if (request.syncSend.syncHandleId == 0L) request.syncSend.device else null
      HarnessRequest.OpCase.SYNC_SEND_V2 -> if (request.syncSendV2.syncHandleId == 0L) request.syncSendV2.device else null
      HarnessRequest.OpCase.SYNC_RECV -> if (request.syncRecv.syncHandleId == 0L) request.syncRecv.device else null
      HarnessRequest.OpCase.SYNC_STAT -> if (request.syncStat.syncHandleId == 0L) request.syncStat.device else null
      HarnessRequest.OpCase.SYNC_STAT_V2 -> if (request.syncStatV2.syncHandleId == 0L) request.syncStatV2.device else null
      HarnessRequest.OpCase.SYNC_LIST -> if (request.syncList.syncHandleId == 0L) request.syncList.device else null
      HarnessRequest.OpCase.SYNC_LIST_V2 -> if (request.syncListV2.syncHandleId == 0L) request.syncListV2.device else null
      else -> null
    }

  private fun handleOpenSession(req: OpenSessionRequest): OkResponse {
    val propOverrides = HashMap<String, String>()
    if (req.trackDevicesRetryDelayMs > 0) {
      propOverrides["com.android.adblib.track.devices.retry.delay"] = Duration.ofMillis(req.trackDevicesRetryDelayMs).toString()
    }
    if (req.amServiceTimeoutMs > 0) {
      propOverrides["com.android.adblib.am.service.timeout"] = Duration.ofMillis(req.amServiceTimeoutMs).toString()
    }
    if (req.amServiceRetryDelayMs > 0) {
      propOverrides["com.android.adblib.am.service.retry.delay"] = Duration.ofMillis(req.amServiceRetryDelayMs).toString()
    }
    if (req.pmServiceTimeoutMs > 0) {
      propOverrides["com.android.adblib.pm.service.timeout"] = Duration.ofMillis(req.pmServiceTimeoutMs).toString()
    }
    if (req.pmServiceRetryDelayMs > 0) {
      propOverrides["com.android.adblib.pm.service.retry.delay"] = Duration.ofMillis(req.pmServiceRetryDelayMs).toString()
    }
    val overrideUtcNow = if (req.hasOverrideUtcNowEpochSecs()) Instant.ofEpochSecond(req.overrideUtcNowEpochSecs) else null
    val host =
      if (propOverrides.isEmpty() && overrideUtcNow == null) {
        AdbSessionHost()
      } else {
        object : AdbSessionHost() {
          override fun getSystemProperty(name: String): String? = propOverrides[name] ?: super.getSystemProperty(name)

          override fun utcNow(): Instant = overrideUtcNow ?: super.utcNow()
        }
      }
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
    val handle = requireSessionHandle(request.sessionId)
    val session = handle.session
    val hostServices by lazy { session.hostServices }
    val deviceServices by lazy { session.deviceServices }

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
      HarnessRequest.OpCase.DEVICE_SHELL -> {
        val req = request.deviceShell
        val stdin = if (req.hasStdin()) ByteBufferAdbInputChannel(ByteBuffer.wrap(req.stdin.toByteArray())) else null
        val timeout = if (req.commandTimeoutMs > 0) Duration.ofMillis(req.commandTimeoutMs) else INFINITE_DURATION
        val shutdown = if (req.hasShutdownOutput()) req.shutdownOutput else true
        val options = if (req.hasShellOptions()) req.shellOptions.toAdblib() else null
        val bytes =
          if (req.bufferSize > 0) {
            deviceServices
              .shell(
                device = req.device.toAdblib(),
                command = req.command,
                shellCollector = BytesShellCollector(),
                shellOptions = options,
                stdinChannel = stdin,
                commandTimeout = timeout,
                bufferSize = req.bufferSize,
                shutdownOutput = shutdown,
                stripCrLf = req.stripCrLf,
              )
              .first()
          } else {
            deviceServices
              .shell(
                device = req.device.toAdblib(),
                command = req.command,
                shellCollector = BytesShellCollector(),
                shellOptions = options,
                stdinChannel = stdin,
                commandTimeout = timeout,
                shutdownOutput = shutdown,
                stripCrLf = req.stripCrLf,
              )
              .first()
          }
        emitOk(out, reqId, okBytes(bytes))
      }
      HarnessRequest.OpCase.DEVICE_EXEC -> {
        val req = request.deviceExec
        val stdin = if (req.hasStdin()) ByteBufferAdbInputChannel(ByteBuffer.wrap(req.stdin.toByteArray())) else null
        val timeout = if (req.commandTimeoutMs > 0) Duration.ofMillis(req.commandTimeoutMs) else INFINITE_DURATION
        val shutdown = if (req.hasShutdownOutput()) req.shutdownOutput else true
        val bytes =
          if (req.bufferSize > 0) {
            deviceServices
              .exec(
                device = req.device.toAdblib(),
                command = req.command,
                shellCollector = BytesShellCollector(),
                stdinChannel = stdin,
                commandTimeout = timeout,
                bufferSize = req.bufferSize,
                shutdownOutput = shutdown,
              )
              .first()
          } else {
            deviceServices
              .exec(
                device = req.device.toAdblib(),
                command = req.command,
                shellCollector = BytesShellCollector(),
                stdinChannel = stdin,
                commandTimeout = timeout,
                shutdownOutput = shutdown,
              )
              .first()
          }
        emitOk(out, reqId, okBytes(bytes))
      }
      HarnessRequest.OpCase.DEVICE_RAW_EXEC -> {
        val req = request.deviceRawExec
        val outBytes = ByteArrayOutputStream()
        deviceServices.rawExec(req.device.toAdblib(), req.command).use { channel ->
          kotlinx.coroutines.coroutineScope {
            val writerJob =
              if (req.hasStdin()) {
                launch {
                  val buf = ByteBuffer.wrap(req.stdin.toByteArray())
                  channel.writeExactly(buf)
                  channel.shutdownOutput()
                }
              } else {
                null
              }
            val readBuf = ByteBuffer.allocate(8192)
            while (true) {
              readBuf.clear()
              channel.readBuffer(readBuf)
              val n = readBuf.position()
              if (n == 0) break
              outBytes.write(readBuf.array(), 0, n)
            }
            writerJob?.join()
          }
        }
        emitOk(out, reqId, okBytes(outBytes.toByteArray()))
      }
      HarnessRequest.OpCase.DEVICE_SHELL_V2 -> {
        val req = request.deviceShellV2
        val stdin = if (req.hasStdin()) ByteBufferAdbInputChannel(ByteBuffer.wrap(req.stdin.toByteArray())) else null
        val timeout = if (req.commandTimeoutMs > 0) Duration.ofMillis(req.commandTimeoutMs) else INFINITE_DURATION
        val options = if (req.hasShellOptions()) req.shellOptions.toAdblib() else null
        val result =
          if (req.bufferSize > 0) {
            deviceServices
              .shellV2(
                device = req.device.toAdblib(),
                command = req.command,
                shellCollector = BytesShellV2Collector(),
                shellOptions = options,
                stdinChannel = stdin,
                commandTimeout = timeout,
                bufferSize = req.bufferSize,
              )
              .first()
          } else {
            deviceServices
              .shellV2(
                device = req.device.toAdblib(),
                command = req.command,
                shellCollector = BytesShellV2Collector(),
                shellOptions = options,
                stdinChannel = stdin,
                commandTimeout = timeout,
              )
              .first()
          }
        emitOk(out, reqId, OkResponse.newBuilder().setShellOutput(result.toProto()).build())
      }
      HarnessRequest.OpCase.DEVICE_SHELL_COMMAND -> {
        val req = request.deviceShellCommand
        var selectedProtocol = ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_UNSPECIFIED
        var base: ShellCommand<*> = deviceServices.shellCommand(req.device.toAdblib(), req.command)
        if (req.hasStdin()) {
          base = base.withStdin(ByteBufferAdbInputChannel(ByteBuffer.wrap(req.stdin.toByteArray())))
        }
        if (req.commandTimeoutMs > 0) {
          base = base.withCommandTimeout(Duration.ofMillis(req.commandTimeoutMs))
        }
        if (req.commandOutputTimeoutMs > 0) {
          base = base.withCommandOutputTimeout(Duration.ofMillis(req.commandOutputTimeoutMs))
        }
        if (req.bufferSize > 0) {
          base = base.withBufferSize(req.bufferSize)
        }
        if (req.hasAllowShellV2()) {
          base = base.allowShellV2(req.allowShellV2)
        }
        if (req.hasAllowLegacyExec()) {
          base = base.allowLegacyExec(req.allowLegacyExec)
        }
        if (req.hasAllowLegacyShell()) {
          base = base.allowLegacyShell(req.allowLegacyShell)
        }
        when (req.forceProtocol) {
          ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL_V2 -> base = base.forceShellV2()
          ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_EXEC -> base = base.forceLegacyExec()
          ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL -> base = base.forceLegacyShell()
          else -> {}
        }
        if (req.hasShutdownOutputForLegacyShell()) {
          base = base.shutdownOutputForLegacyShell(req.shutdownOutputForLegacyShell)
        }
        if (req.hasAllowStripCrLfForLegacyShell()) {
          base = base.allowStripCrLfForLegacyShell(req.allowStripCrLfForLegacyShell)
        }
        if (req.hasShellOptions()) {
          base = base.withShellOptions(req.shellOptions.toAdblib())
        }
        base = base.withCommandOverride { command, protocol ->
          selectedProtocol = protocol.toProto()
          command
        }

        val resBuilder = ShellCommandResult.newBuilder()
        when {
          req.collectLines -> {
            val events = base.withLineCollector().execute().toList()
            resBuilder.setSelectedProtocol(selectedProtocol)
            for (ev in events) {
              resBuilder.addLines(ev.toProto())
            }
          }
          req.legacyCollector -> {
            val bytes = base.withLegacyCollector(BytesShellCollector()).execute().first()
            resBuilder.setSelectedProtocol(selectedProtocol).setStdout(ByteString.copyFrom(bytes)).setExitCode(0)
          }
          else -> {
            val output = base.withCollector(BytesShellV2Collector()).execute().first()
            resBuilder
              .setSelectedProtocol(selectedProtocol)
              .setStdout(ByteString.copyFrom(output.stdout))
              .setStderr(ByteString.copyFrom(output.stderr))
              .setExitCode(output.exitCode)
          }
        }
        emitOk(out, reqId, OkResponse.newBuilder().setShellCommandResult(resBuilder).build())
      }
      HarnessRequest.OpCase.DEVICE_SHELL_STREAM -> {
        val req = request.deviceShellStream
        var cmd = deviceServices.shellCommand(req.device.toAdblib(), req.command).withLineCollector()
        if (req.bufferSize > 0) {
          cmd = cmd.withBufferSize(req.bufferSize)
        }
        when (req.forceProtocol) {
          ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL_V2 -> cmd = cmd.forceShellV2()
          ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_EXEC -> cmd = cmd.forceLegacyExec()
          ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL -> cmd = cmd.forceLegacyShell()
          else -> {}
        }
        val maxItems = if (req.hasMaxItems() && req.maxItems > 0) req.maxItems else null
        collectStream(out, reqId, cmd.execute(), maxItems) { ev ->
          StreamItem.newBuilder().setShellLine(ev.toProto()).build()
        }
      }
      HarnessRequest.OpCase.DEVICE_ABB_EXEC -> {
        val req = request.deviceAbbExec
        val stdin = if (req.hasStdin()) ByteBufferAdbInputChannel(ByteBuffer.wrap(req.stdin.toByteArray())) else null
        val timeout = if (req.commandTimeoutMs > 0) Duration.ofMillis(req.commandTimeoutMs) else INFINITE_DURATION
        val shutdown = if (req.hasShutdownOutput()) req.shutdownOutput else true
        val bytes =
          if (req.bufferSize > 0) {
            deviceServices
              .abb_exec(
                device = req.device.toAdblib(),
                args = req.argsList,
                shellCollector = BytesShellCollector(),
                stdinChannel = stdin,
                commandTimeout = timeout,
                bufferSize = req.bufferSize,
                shutdownOutput = shutdown,
              )
              .first()
          } else {
            deviceServices
              .abb_exec(
                device = req.device.toAdblib(),
                args = req.argsList,
                shellCollector = BytesShellCollector(),
                stdinChannel = stdin,
                commandTimeout = timeout,
                shutdownOutput = shutdown,
              )
              .first()
          }
        emitOk(out, reqId, okBytes(bytes))
      }
      HarnessRequest.OpCase.DEVICE_ABB -> {
        val req = request.deviceAbb
        val stdin = if (req.hasStdin()) ByteBufferAdbInputChannel(ByteBuffer.wrap(req.stdin.toByteArray())) else null
        val timeout = if (req.commandTimeoutMs > 0) Duration.ofMillis(req.commandTimeoutMs) else INFINITE_DURATION
        val result =
          if (req.bufferSize > 0) {
            deviceServices
              .abb(
                device = req.device.toAdblib(),
                args = req.argsList,
                shellCollector = BytesShellV2Collector(),
                stdinChannel = stdin,
                commandTimeout = timeout,
                bufferSize = req.bufferSize,
              )
              .first()
          } else {
            deviceServices
              .abb(
                device = req.device.toAdblib(),
                args = req.argsList,
                shellCollector = BytesShellV2Collector(),
                stdinChannel = stdin,
                commandTimeout = timeout,
              )
              .first()
          }
        emitOk(out, reqId, OkResponse.newBuilder().setShellOutput(result.toProto()).build())
      }
      HarnessRequest.OpCase.DEVICE_ABB_COMMAND -> {
        val req = request.deviceAbbCommand
        var base = deviceServices.abbCommand(req.device.toAdblib(), req.argsList)
        if (req.hasStdin()) {
          base = base.withStdin(ByteBufferAdbInputChannel(ByteBuffer.wrap(req.stdin.toByteArray())))
        }
        if (req.commandTimeoutMs > 0) {
          base = base.withCommandTimeout(Duration.ofMillis(req.commandTimeoutMs))
        }
        if (req.commandOutputTimeoutMs > 0) {
          base = base.withCommandOutputTimeout(Duration.ofMillis(req.commandOutputTimeoutMs))
        }
        if (req.bufferSize > 0) {
          base = base.withBufferSize(req.bufferSize)
        }
        if (req.hasAllowShellV2Protocol()) {
          base = base.allowShellV2Protocol(req.allowShellV2Protocol)
        }
        if (req.hasAllowExecProtocol()) {
          base = base.allowExecProtocol(req.allowExecProtocol)
        }
        when (req.forceProtocol) {
          AbbProtocolChoice.ABB_PROTOCOL_CHOICE_ABB -> base = base.forceShellV2Protocol()
          AbbProtocolChoice.ABB_PROTOCOL_CHOICE_ABB_EXEC -> base = base.forceExecProtocol()
          else -> {}
        }
        if (req.hasShutdownOutputForExecProtocol()) {
          base = base.shutdownOutputForExecProtocol(req.shutdownOutputForExecProtocol)
        }
        val output =
          if (req.legacyCollector) {
            val bytes = base.withLegacyCollector(BytesShellCollector()).execute().first()
            RawShellV2Output(bytes, ByteArray(0), 0)
          } else {
            base.withCollector(BytesShellV2Collector()).execute().first()
          }
        emitOk(out, reqId, OkResponse.newBuilder().setShellOutput(output.toProto()).build())
      }
      HarnessRequest.OpCase.DEVICE_REVERSE_FORWARD -> {
        val req = request.deviceReverseForward
        val port =
          deviceServices.reverseForward(
            device = req.device.toAdblib(),
            remote = req.remote.toAdblib(),
            local = req.local.toAdblib(),
            rebind = req.rebind,
          )
        val builder = OptionalStringResponse.newBuilder()
        if (port != null) {
          builder.setValue(port)
        }
        emitOk(out, reqId, OkResponse.newBuilder().setOptionalString(builder).build())
      }
      HarnessRequest.OpCase.DEVICE_REVERSE_KILL_FORWARD -> {
        val req = request.deviceReverseKillForward
        deviceServices.reverseKillForward(req.device.toAdblib(), req.remote.toAdblib())
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.DEVICE_REVERSE_KILL_FORWARD_ALL -> {
        deviceServices.reverseKillForwardAll(request.deviceReverseKillForwardAll.device.toAdblib())
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.DEVICE_REVERSE_LIST_FORWARD -> {
        val list = deviceServices.reverseListForward(request.deviceReverseListForward.device.toAdblib())
        emitOk(out, reqId, OkResponse.newBuilder().setReverseSocketList(list.toProto()).build())
      }
      HarnessRequest.OpCase.DEVICE_ROOT -> {
        val res = deviceServices.root(request.deviceRoot.device.toAdblib())
        emitOk(out, reqId, OkResponse.newBuilder().setRootResult(res.toProto()).build())
      }
      HarnessRequest.OpCase.DEVICE_UN_ROOT -> {
        val res = deviceServices.unRoot(request.deviceUnRoot.device.toAdblib())
        emitOk(out, reqId, OkResponse.newBuilder().setRootResult(res.toProto()).build())
      }
      HarnessRequest.OpCase.DEVICE_ROOT_AND_WAIT -> {
        val res = deviceServices.rootAndWait(request.deviceRootAndWait.device.toAdblib())
        emitOk(out, reqId, OkResponse.newBuilder().setRootResult(res.toProto()).build())
      }
      HarnessRequest.OpCase.DEVICE_UN_ROOT_AND_WAIT -> {
        val res = deviceServices.unRootAndWait(request.deviceUnRootAndWait.device.toAdblib())
        emitOk(out, reqId, OkResponse.newBuilder().setRootResult(res.toProto()).build())
      }
      HarnessRequest.OpCase.DEVICE_TRACK_APP -> {
        val req = request.deviceTrackApp
        val flow = deviceServices.trackApp(req.device.toAdblib())
        val maxItems = if (req.hasMaxItems() && req.maxItems > 0) req.maxItems else null
        collectStream(out, reqId, flow, maxItems) { entries ->
          StreamItem.newBuilder().setAppProcessList(AppProcessList.newBuilder().addAllEntries(entries.map { it.toProto() })).build()
        }
      }
      HarnessRequest.OpCase.DEVICE_PROPERTIES_ALL -> {
        val props = deviceServices.deviceProperties(request.devicePropertiesAll.device.toAdblib()).all()
        emitOk(
          out,
          reqId,
          OkResponse.newBuilder().setDevicePropertyList(DevicePropertyList.newBuilder().addAllEntries(props.map { it.toProto() })).build(),
        )
      }
      HarnessRequest.OpCase.DEVICE_PROPERTIES_ALL_READONLY -> {
        val props = deviceServices.deviceProperties(request.devicePropertiesAllReadonly.device.toAdblib()).allReadonly()
        emitOk(
          out,
          reqId,
          OkResponse.newBuilder().setStringMap(StringMapResponse.newBuilder().putAllEntries(props)).build(),
        )
      }
      HarnessRequest.OpCase.DEVICE_PROPERTIES_API -> {
        val req = request.devicePropertiesApi
        val dp = deviceServices.deviceProperties(req.device.toAdblib())
        val api = if (req.hasDefaultValue()) dp.api(req.defaultValue) else dp.api()
        emitOk(
          out,
          reqId,
          OkResponse.newBuilder().setInt32Value(Int32Response.newBuilder().setValue(api)).build(),
        )
      }
      HarnessRequest.OpCase.AM_FORCE_STOP -> {
        val req = request.amForceStop
        session.activityManagerServices.forceStop(req.device.toAdblib(), req.packageName)
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.AM_CRASH -> {
        val req = request.amCrash
        session.activityManagerServices.crash(req.device.toAdblib(), req.packageName)
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.AM_GC -> {
        val req = request.amGc
        session.activityManagerServices.gc(req.device.toAdblib(), req.pid)
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.AM_CAPABILITIES -> {
        val res = session.activityManagerServices.capabilities(request.amCapabilities.device.toAdblib())
        emitOk(out, reqId, OkResponse.newBuilder().setAmCapabilities(res.toProto()).build())
      }
      HarnessRequest.OpCase.PM_UNINSTALL -> {
        val req = request.pmUninstall
        session.packageManagerServices.uninstall(req.device.toAdblib(), req.packageName)
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.PM_CLEAR -> {
        val req = request.pmClear
        session.packageManagerServices.clear(req.device.toAdblib(), req.packageName)
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.TRACKER_DEVICES -> {
        val list = session.connectedDevicesTracker.connectedDevices.value
        emitOk(out, reqId, OkResponse.newBuilder().setTrackerSnapshot(list.toProto()).build())
      }
      HarnessRequest.OpCase.TRACKER_SUBSCRIBE -> {
        val req = request.trackerSubscribe
        val maxItems = if (req.hasMaxItems() && req.maxItems > 0) req.maxItems else null
        collectStream(out, reqId, session.connectedDevicesTracker.connectedDevices, maxItems) { list ->
          StreamItem.newBuilder().setTrackerSnapshot(list.toProto()).build()
        }
      }
      HarnessRequest.OpCase.TRACKER_WAIT_FOR_DEVICE -> {
        val device = session.connectedDevicesTracker.waitForDevice(request.trackerWaitForDevice.serialNumber)
        val deviceHandleId = handle.nextDeviceHandleId.getAndIncrement()
        handle.connectedDevices[deviceHandleId] = device
        emitOk(
          out,
          reqId,
          OkResponse.newBuilder()
            .setConnectedDeviceHandle(
              ConnectedDeviceHandleResponse.newBuilder().setHandleId(deviceHandleId).setDeviceInfo(device.deviceInfo.toProto())
            )
            .build(),
        )
      }
      HarnessRequest.OpCase.SESSION_TRACK_DEVICES -> {
        val req = request.sessionTrackDevices
        val flow =
          if (req.retryDelayMs > 0) {
            session.trackDevices(Duration.ofMillis(req.retryDelayMs))
          } else {
            session.trackDevices()
          }
        val maxItems = if (req.hasMaxItems() && req.maxItems > 0) req.maxItems else null
        collectStream(out, reqId, flow, maxItems) { tracked ->
          StreamItem.newBuilder().setTrackedDeviceList(tracked.toProto()).build()
        }
      }
      HarnessRequest.OpCase.SESSION_TRACK_DEVICE_INFO -> {
        val req = request.sessionTrackDeviceInfo
        val maxItems = if (req.hasMaxItems() && req.maxItems > 0) req.maxItems else null
        collectStream(out, reqId, session.trackDeviceInfo(req.device.toAdblib()), maxItems) { info ->
          StreamItem.newBuilder().setDeviceInfo(info.toProto()).build()
        }
      }
      HarnessRequest.OpCase.CONNECTED_DEVICE_INFO -> {
        val device = handle.requireConnectedDevice(request.connectedDeviceInfo.handleId)
        emitOk(
          out,
          reqId,
          OkResponse.newBuilder()
            .setConnectedDeviceState(
              ConnectedDeviceStateResponse.newBuilder().setDeviceInfo(device.deviceInfo.toProto()).setIsOnline(device.isOnline)
            )
            .build(),
        )
      }
      HarnessRequest.OpCase.CONNECTED_DEVICE_INFO_STREAM -> {
        val req = request.connectedDeviceInfoStream
        val device = handle.requireConnectedDevice(req.handleId)
        val maxItems = if (req.hasMaxItems() && req.maxItems > 0) req.maxItems else null
        collectStream(out, reqId, device.deviceInfoFlow, maxItems) { info ->
          StreamItem.newBuilder().setDeviceInfo(info.toProto()).build()
        }
      }
      HarnessRequest.OpCase.CONNECTED_DEVICE_WAIT_UNTIL_STATE -> {
        val req = request.connectedDeviceWaitUntilState
        val device = handle.requireConnectedDevice(req.handleId)
        device.waitUntilState(req.targetState.toAdblib())
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.CONNECTED_DEVICE_IS_ROOT -> {
        val device = handle.requireConnectedDevice(request.connectedDeviceIsRoot.handleId)
        val root = device.isRoot()
        emitOk(out, reqId, OkResponse.newBuilder().setBoolValue(BoolResponse.newBuilder().setValue(root)).build())
      }
      HarnessRequest.OpCase.CONNECTED_DEVICE_AVAILABLE_FEATURES -> {
        val req = request.connectedDeviceAvailableFeatures
        val device = handle.requireConnectedDevice(req.handleId)
        if (req.hasCheckFeature()) {
          val present = device.hasAvailableFeature(req.checkFeature)
          emitOk(out, reqId, OkResponse.newBuilder().setBoolValue(BoolResponse.newBuilder().setValue(present)).build())
        } else {
          val features = device.availableFeatures()
          emitOk(out, reqId, okStringList(features))
        }
      }
      HarnessRequest.OpCase.CONNECTED_DEVICE_PROPERTIES -> {
        val req = request.connectedDeviceProperties
        val device = handle.requireConnectedDevice(req.handleId)
        when (req.op) {
          ConnectedDevicePropertiesOp.CONNECTED_DEVICE_PROPERTIES_OP_ALL -> {
            val props = device.deviceProperties().all()
            emitOk(
              out,
              reqId,
              OkResponse.newBuilder()
                .setDevicePropertyList(DevicePropertyList.newBuilder().addAllEntries(props.map { it.toProto() }))
                .build(),
            )
          }
          ConnectedDevicePropertiesOp.CONNECTED_DEVICE_PROPERTIES_OP_ALL_READONLY -> {
            val props = device.deviceProperties().allReadonly()
            emitOk(out, reqId, OkResponse.newBuilder().setStringMap(StringMapResponse.newBuilder().putAllEntries(props)).build())
          }
          ConnectedDevicePropertiesOp.CONNECTED_DEVICE_PROPERTIES_OP_API -> {
            val api = if (req.hasDefaultApi()) device.deviceProperties().api(req.defaultApi) else device.deviceProperties().api()
            emitOk(out, reqId, OkResponse.newBuilder().setInt32Value(Int32Response.newBuilder().setValue(api)).build())
          }
          else -> throw IllegalArgumentException("Unsupported ConnectedDevicePropertiesOp: ${req.op}")
        }
      }
      HarnessRequest.OpCase.CONNECTED_DEVICE_SHELL_TEXT -> {
        val req = request.connectedDeviceShellText
        val device = handle.requireConnectedDevice(req.handleId)
        val stdin = if (req.hasStdin()) ByteBufferAdbInputChannel(ByteBuffer.wrap(req.stdin.toByteArray())) else null
        val timeout = if (req.commandTimeoutMs > 0) Duration.ofMillis(req.commandTimeoutMs) else INFINITE_DURATION
        val res = device.shell.executeAsText(req.command, stdinChannel = stdin, commandTimeout = timeout)
        val outProto =
          ShellOutput.newBuilder()
            .setStdout(ByteString.copyFromUtf8(res.stdout))
            .setStderr(ByteString.copyFromUtf8(res.stderr))
            .setExitCode(res.exitCode)
            .build()
        emitOk(out, reqId, OkResponse.newBuilder().setShellOutput(outProto).build())
      }
      HarnessRequest.OpCase.CONNECTED_DEVICE_REVERSE_FORWARD -> {
        val req = request.connectedDeviceReverseForward
        val device = handle.requireConnectedDevice(req.handleId)
        when (req.op) {
          ConnectedDeviceReverseForwardOp.CONNECTED_DEVICE_REVERSE_FORWARD_OP_ADD -> {
            val port = device.reverseForward.add(req.remote.toAdblib(), req.local.toAdblib(), req.rebind)
            val b = OptionalStringResponse.newBuilder()
            if (port != null) b.setValue(port)
            emitOk(out, reqId, OkResponse.newBuilder().setOptionalString(b).build())
          }
          ConnectedDeviceReverseForwardOp.CONNECTED_DEVICE_REVERSE_FORWARD_OP_KILL -> {
            device.reverseForward.kill(req.remote.toAdblib())
            emitOk(out, reqId, okEmpty())
          }
          ConnectedDeviceReverseForwardOp.CONNECTED_DEVICE_REVERSE_FORWARD_OP_KILL_ALL -> {
            device.reverseForward.killAll()
            emitOk(out, reqId, okEmpty())
          }
          ConnectedDeviceReverseForwardOp.CONNECTED_DEVICE_REVERSE_FORWARD_OP_LIST -> {
            val list = device.reverseForward.list()
            emitOk(out, reqId, OkResponse.newBuilder().setReverseSocketList(list.toProto()).build())
          }
          else -> throw IllegalArgumentException("Unsupported ConnectedDeviceReverseForwardOp: ${req.op}")
        }
      }
      HarnessRequest.OpCase.CONNECTED_DEVICE_AM -> {
        val req = request.connectedDeviceAm
        val device = handle.requireConnectedDevice(req.handleId)
        when (req.op) {
          ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_CAPABILITIES -> {
            val res = device.activityManager.capabilities()
            emitOk(out, reqId, OkResponse.newBuilder().setAmCapabilities(res.toProto()).build())
          }
          ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_FORCE_STOP -> {
            device.activityManager.forceStop(req.packageName)
            emitOk(out, reqId, okEmpty())
          }
          ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_CRASH -> {
            device.activityManager.crash(req.packageName)
            emitOk(out, reqId, okEmpty())
          }
          ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_GC -> {
            device.activityManager.gc(req.pid)
            emitOk(out, reqId, okEmpty())
          }
          ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_IS_CAPABILITIES_SUPPORTED -> {
            val v = device.activityManager.isCapabilitiesSupported()
            emitOk(out, reqId, OkResponse.newBuilder().setBoolValue(BoolResponse.newBuilder().setValue(v)).build())
          }
          ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_IS_CRASH_SUPPORTED -> {
            val v = device.activityManager.isCrashSupported()
            emitOk(out, reqId, OkResponse.newBuilder().setBoolValue(BoolResponse.newBuilder().setValue(v)).build())
          }
          ConnectedDeviceAmOp.CONNECTED_DEVICE_AM_OP_IS_GC_SUPPORTED -> {
            val v = device.activityManager.isGcSupported()
            emitOk(out, reqId, OkResponse.newBuilder().setBoolValue(BoolResponse.newBuilder().setValue(v)).build())
          }
          else -> throw IllegalArgumentException("Unsupported ConnectedDeviceAmOp: ${req.op}")
        }
      }
      HarnessRequest.OpCase.CONNECTED_DEVICE_PM -> {
        val req = request.connectedDevicePm
        val device = handle.requireConnectedDevice(req.handleId)
        when (req.op) {
          ConnectedDevicePmOp.CONNECTED_DEVICE_PM_OP_UNINSTALL -> {
            device.packageManager.uninstall(req.packageName)
            emitOk(out, reqId, okEmpty())
          }
          ConnectedDevicePmOp.CONNECTED_DEVICE_PM_OP_CLEAR -> {
            device.packageManager.clear(req.packageName)
            emitOk(out, reqId, okEmpty())
          }
          else -> throw IllegalArgumentException("Unsupported ConnectedDevicePmOp: ${req.op}")
        }
      }
      HarnessRequest.OpCase.SYNC_OPEN -> {
        val sync = deviceServices.sync(request.syncOpen.device.toAdblib())
        val syncId = handle.registerSyncSession(sync)
        emitOk(out, reqId, OkResponse.newBuilder().setSyncHandle(SyncHandleResponse.newBuilder().setSyncHandleId(syncId)).build())
      }
      HarnessRequest.OpCase.SYNC_SHUTDOWN -> {
        val req = request.syncShutdown
        val entry =
          if (req.keepClosedHandle) {
            handle.requireSyncSession(req.syncHandleId)
          } else {
            handle.syncSessions.remove(req.syncHandleId) ?: throw IllegalArgumentException("Unknown sync_handle_id: ${req.syncHandleId}")
          }
        try {
          entry.mutex.withLock { entry.sync.shutdown() }
        } finally {
          runCatching { entry.sync.close() }
        }
        emitOk(out, reqId, okEmpty())
      }
      HarnessRequest.OpCase.SYNC_SEND -> {
        val req = request.syncSend
        val mode = RemoteFileMode.fromModeBits(req.remoteFileModeBits)
        val fileTime = if (req.hasRemoteFileTimeEpochSecs()) FileTime.from(req.remoteFileTimeEpochSecs, TimeUnit.SECONDS) else null
        val bufferSize = if (req.bufferSize > 0) req.bufferSize else SYNC_DATA_MAX
        val progress = if (req.recordProgress) RecordingSyncProgress() else null
        if (req.syncHandleId > 0) {
          val entry = handle.requireSyncSession(req.syncHandleId)
          entry.mutex.withLock {
            if (req.hasLocalFilePath()) {
              session.channelFactory.openFile(Path.of(req.localFilePath)).use { source ->
                entry.sync.send(source, req.remoteFilePath, mode, fileTime, progress, bufferSize)
              }
            } else {
              val source = ByteBufferAdbInputChannel(ByteBuffer.wrap(req.data.toByteArray()))
              entry.sync.send(source, req.remoteFilePath, mode, fileTime, progress, bufferSize)
            }
          }
        } else if (req.hasLocalFilePath()) {
          deviceServices.syncSend(
            req.device.toAdblib(),
            Path.of(req.localFilePath),
            req.remoteFilePath,
            mode,
            fileTime,
            progress,
            bufferSize,
          )
        } else {
          val source = ByteBufferAdbInputChannel(ByteBuffer.wrap(req.data.toByteArray()))
          deviceServices.syncSend(req.device.toAdblib(), source, req.remoteFilePath, mode, fileTime, progress, bufferSize)
        }
        val res = SyncTransferResult.newBuilder()
        progress?.let { res.setProgress(it.toProto()) }
        emitOk(out, reqId, OkResponse.newBuilder().setSyncTransfer(res).build())
      }
      HarnessRequest.OpCase.SYNC_SEND_V2 -> {
        val req = request.syncSendV2
        val mode = RemoteFileMode.fromModeBits(req.remoteFileModeBits)
        val fileTime = if (req.hasRemoteFileTimeEpochSecs()) FileTime.from(req.remoteFileTimeEpochSecs, TimeUnit.SECONDS) else null
        val bufferSize = if (req.bufferSize > 0) req.bufferSize else SYNC_DATA_MAX
        val progress = if (req.recordProgress) RecordingSyncProgress() else null
        val compression =
          when (req.compression) {
            ProtoSendV2Compression.SEND_V2_COMPRESSION_NONE -> AdbDeviceSyncServices.SendV2Compression.NONE
            ProtoSendV2Compression.SEND_V2_COMPRESSION_LZ4 -> AdbDeviceSyncServices.SendV2Compression.LZ4
            else -> AdbDeviceSyncServices.SendV2Compression.AUTO
          }
        val fallback = if (req.hasFallbackToSendV1()) req.fallbackToSendV1 else true
        val options = AdbDeviceSyncServices.SendV2Options(compression = compression, fallbackToSendV1 = fallback)
        if (req.syncHandleId > 0) {
          val entry = handle.requireSyncSession(req.syncHandleId)
          entry.mutex.withLock {
            if (req.hasLocalFilePath()) {
              session.channelFactory.openFile(Path.of(req.localFilePath)).use { source ->
                entry.sync.sendV2(source, req.remoteFilePath, mode, fileTime, progress, bufferSize, options)
              }
            } else {
              val source = ByteBufferAdbInputChannel(ByteBuffer.wrap(req.data.toByteArray()))
              entry.sync.sendV2(source, req.remoteFilePath, mode, fileTime, progress, bufferSize, options)
            }
          }
        } else if (req.hasLocalFilePath()) {
          deviceServices.syncSendV2(
            req.device.toAdblib(),
            Path.of(req.localFilePath),
            req.remoteFilePath,
            mode,
            fileTime,
            progress,
            bufferSize,
            options,
          )
        } else {
          val source = ByteBufferAdbInputChannel(ByteBuffer.wrap(req.data.toByteArray()))
          deviceServices.syncSendV2(req.device.toAdblib(), source, req.remoteFilePath, mode, fileTime, progress, bufferSize, options)
        }
        val res = SyncTransferResult.newBuilder()
        progress?.let { res.setProgress(it.toProto()) }
        emitOk(out, reqId, OkResponse.newBuilder().setSyncTransfer(res).build())
      }
      HarnessRequest.OpCase.SYNC_RECV -> {
        val req = request.syncRecv
        val bufferSize = if (req.bufferSize > 0) req.bufferSize else SYNC_DATA_MAX
        val progress = if (req.recordProgress) RecordingSyncProgress() else null
        val resBuilder = SyncRecvResult.newBuilder()
        if (req.hasLocalFilePath()) {
          if (req.syncHandleId > 0) {
            val entry = handle.requireSyncSession(req.syncHandleId)
            entry.mutex.withLock {
              session.channelFactory.createFile(Path.of(req.localFilePath)).use { dest ->
                entry.sync.recv(req.remoteFilePath, dest, progress, bufferSize)
              }
            }
          } else {
            deviceServices.syncRecv(req.device.toAdblib(), req.remoteFilePath, Path.of(req.localFilePath), progress, bufferSize)
          }
        } else {
          val dest = ByteArrayAdbOutputChannel()
          if (req.syncHandleId > 0) {
            val entry = handle.requireSyncSession(req.syncHandleId)
            entry.mutex.withLock { entry.sync.recv(req.remoteFilePath, dest, progress, bufferSize) }
          } else {
            deviceServices.syncRecv(req.device.toAdblib(), req.remoteFilePath, dest, progress, bufferSize)
          }
          resBuilder.setData(ByteString.copyFrom(dest.toByteArray()))
        }
        progress?.let { resBuilder.setProgress(it.toProto()) }
        emitOk(out, reqId, OkResponse.newBuilder().setSyncRecv(resBuilder).build())
      }
      HarnessRequest.OpCase.SYNC_STAT -> {
        val req = request.syncStat
        val stat =
          if (req.syncHandleId > 0) {
            val entry = handle.requireSyncSession(req.syncHandleId)
            entry.mutex.withLock { entry.sync.stat(req.remoteFilePath) }
          } else {
            deviceServices.withSyncServices(req.device.toAdblib()) { it.stat(req.remoteFilePath) }
          }
        val b = SyncStatResult.newBuilder()
        stat?.let { b.setStat(it.toProto()) }
        emitOk(out, reqId, OkResponse.newBuilder().setSyncStat(b).build())
      }
      HarnessRequest.OpCase.SYNC_STAT_V2 -> {
        val req = request.syncStatV2
        val options = AdbDeviceSyncServices.StatV2Options(fallbackToStatV1 = if (req.hasFallbackToStatV1()) req.fallbackToStatV1 else true)
        val stat =
          if (req.syncHandleId > 0) {
            val entry = handle.requireSyncSession(req.syncHandleId)
            entry.mutex.withLock { entry.sync.statV2(req.remoteFilePath, options) }
          } else {
            deviceServices.withSyncServices(req.device.toAdblib()) { it.statV2(req.remoteFilePath, options) }
          }
        emitOk(out, reqId, OkResponse.newBuilder().setSyncStatV2(stat.toProto()).build())
      }
      HarnessRequest.OpCase.SYNC_LIST -> {
        val req = request.syncList
        val options = AdbDeviceSyncServices.ListOptions(skipDotEntries = if (req.hasSkipDotEntries()) req.skipDotEntries else true)
        val entries =
          if (req.syncHandleId > 0) {
            val entry = handle.requireSyncSession(req.syncHandleId)
            entry.mutex.withLock { entry.sync.list(req.remoteFilePath, options).toList() }
          } else {
            deviceServices.withSyncServices(req.device.toAdblib()) { it.list(req.remoteFilePath, options).toList() }
          }
        emitOk(
          out,
          reqId,
          OkResponse.newBuilder().setSyncList(DirectoryEntryList.newBuilder().addAllEntries(entries.map { it.toProto() })).build(),
        )
      }
      HarnessRequest.OpCase.SYNC_LIST_V2 -> {
        val req = request.syncListV2
        val options =
          AdbDeviceSyncServices.ListV2Options(
            skipDotEntries = if (req.hasSkipDotEntries()) req.skipDotEntries else true,
            skipErrorEntries = if (req.hasSkipErrorEntries()) req.skipErrorEntries else true,
            fallbackToListV1 = if (req.hasFallbackToListV1()) req.fallbackToListV1 else true,
          )
        val entries =
          if (req.syncHandleId > 0) {
            val entry = handle.requireSyncSession(req.syncHandleId)
            entry.mutex.withLock { entry.sync.listV2(req.remoteFilePath, options).toList() }
          } else {
            deviceServices.withSyncServices(req.device.toAdblib()) { it.listV2(req.remoteFilePath, options).toList() }
          }
        emitOk(
          out,
          reqId,
          OkResponse.newBuilder().setSyncListV2(DirectoryEntryV2List.newBuilder().addAllEntries(entries.map { it.toProto() })).build(),
        )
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

  private fun okBytes(bytes: ByteArray): OkResponse =
    OkResponse.newBuilder().setBytesValue(BytesResponse.newBuilder().setData(ByteString.copyFrom(bytes))).build()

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

private fun ProtoDeviceState.toAdblib(): DeviceState =
  when (this) {
    ProtoDeviceState.DEVICE_STATE_ONLINE -> DeviceState.ONLINE
    ProtoDeviceState.DEVICE_STATE_OFFLINE -> DeviceState.OFFLINE
    ProtoDeviceState.DEVICE_STATE_BOOTLOADER -> DeviceState.BOOTLOADER
    ProtoDeviceState.DEVICE_STATE_HOST -> DeviceState.HOST
    ProtoDeviceState.DEVICE_STATE_RECOVERY -> DeviceState.RECOVERY
    ProtoDeviceState.DEVICE_STATE_RESCUE -> DeviceState.RESCUE
    ProtoDeviceState.DEVICE_STATE_NO_PERMISSIONS -> DeviceState.NO_PERMISSIONS
    ProtoDeviceState.DEVICE_STATE_SIDELOAD -> DeviceState.SIDELOAD
    ProtoDeviceState.DEVICE_STATE_UNAUTHORIZED -> DeviceState.UNAUTHORIZED
    ProtoDeviceState.DEVICE_STATE_AUTHORIZING -> DeviceState.AUTHORIZING
    ProtoDeviceState.DEVICE_STATE_CONNECTING -> DeviceState.CONNECTING
    ProtoDeviceState.DEVICE_STATE_UNKNOWN -> DeviceState.UNKNOWN
    ProtoDeviceState.DEVICE_STATE_FASTBOOTD -> DeviceState.FASTBOOTD
    ProtoDeviceState.DEVICE_STATE_DETACHED -> DeviceState.DETACHED
    ProtoDeviceState.DEVICE_STATE_DISCONNECTED -> DeviceState.DISCONNECTED
    ProtoDeviceState.DEVICE_STATE_UNSPECIFIED,
    ProtoDeviceState.UNRECOGNIZED -> throw IllegalArgumentException("DeviceState is not set: $this")
  }

private fun StateFlowStatus.toProtoKind(): StateFlowStatusKind =
  when (valueKind) {
    StateFlowStatus.ValueKind.START_OF_FLOW -> StateFlowStatusKind.STATE_FLOW_STATUS_KIND_START_OF_FLOW
    StateFlowStatus.ValueKind.ACTIVE -> StateFlowStatusKind.STATE_FLOW_STATUS_KIND_ACTIVE
    StateFlowStatus.ValueKind.IS_RETRYING -> StateFlowStatusKind.STATE_FLOW_STATUS_KIND_RETRYING
    StateFlowStatus.ValueKind.END_OF_FLOW -> StateFlowStatusKind.STATE_FLOW_STATUS_KIND_END_OF_FLOW
  }

private fun ConnectedDeviceList.toProto(): TrackerSnapshot =
  TrackerSnapshot.newBuilder()
    .addAllDevices(map { it.deviceInfo.toProto() })
    .setFlowStatus(flowStatus.toProtoKind())
    .setHasError(flowStatus.currentError != null)
    .build()

private fun TrackedDeviceList.toProto(): TrackedDeviceListSnapshot =
  TrackedDeviceListSnapshot.newBuilder()
    .setDeviceList(ProtoDeviceList.newBuilder().addAllEntries(map { it.toProto() }).addAllErrors(errors.map { it.toProto() }))
    .setFlowStatus(flowStatus.toProtoKind())
    .setHasError(flowStatus.currentError != null)
    .setConnectionId(connectionId)
    .build()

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

private fun ReverseSocketInfo.toProto(): ProtoReverseSocketInfo =
  ProtoReverseSocketInfo.newBuilder()
    .setTransportName(transportName)
    .setRemote(remote.toQueryString())
    .setLocal(local.toQueryString())
    .build()

private fun ReverseSocketList.toProto(): ProtoReverseSocketList =
  ProtoReverseSocketList.newBuilder().addAllEntries(entries.map { it.toProto() }).addAllErrors(errors.map { it.toProto() }).build()

private fun RootResult.toProto(): ProtoRootResult =
  ProtoRootResult.newBuilder().setRawStatus(rawStatus).setStatus(status).setRestarting(restarting).build()

private fun AppProcessEntry.toProto(): ProtoAppProcessEntry {
  val b =
    ProtoAppProcessEntry.newBuilder()
      .setPid(pid)
      .setDebuggable(debuggable)
      .setProfileable(profileable)
      .setInstructionSet(instructionSet.text)
  userId?.let { b.setUserId(it) }
  processName?.let { b.setProcessName(it) }
  if (packageNames != null) {
    b.setHasPackageNames(true).addAllPackageNames(packageNames)
  }
  waitingForDebugger?.let { b.setWaitingForDebugger(it) }
  uid?.let { b.setUid(it) }
  return b.build()
}

private fun DeviceProperty.toProto(): ProtoDeviceProperty = ProtoDeviceProperty.newBuilder().setName(name).setValue(value).build()

private fun AmCapabilitiesResult.toProto(): ProtoAmCapabilitiesResult {
  val b =
    ProtoAmCapabilitiesResult.newBuilder()
      .addAllCapabilities(capabilities)
      .addAllVmCapabilities(vmCapabilities)
      .addAllFrameworkCapabilities(frameworkCapabilities)
  vmInfo?.let { b.setVmInfo(AmVmInfo.newBuilder().setName(it.name).setVersion(it.version)) }
  return b.build()
}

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

private fun ProtoShellOptions.toAdblib(): ShellOptions {
  val type =
    when (terminalType) {
      ShellTerminalType.SHELL_TERMINAL_TYPE_PTY -> ShellOptions.ShellTerminalType.Pty
      ShellTerminalType.SHELL_TERMINAL_TYPE_RAW -> ShellOptions.ShellTerminalType.Raw
      else -> null
    }
  val term = if (hasTermEnv()) termEnv else null
  return ShellOptions(terminalType = type, termEnvironmentVariable = term)
}

private fun ShellCommand.Protocol.toProto(): ShellProtocolChoice =
  when (this) {
    ShellCommand.Protocol.SHELL_V2 -> ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL_V2
    ShellCommand.Protocol.EXEC -> ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_EXEC
    ShellCommand.Protocol.SHELL -> ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL
  }

private fun ShellCommandOutputElement.toProto(): ShellLineEvent =
  when (this) {
    is ShellCommandOutputElement.StdoutLine -> ShellLineEvent.newBuilder().setStdoutLine(contents).build()
    is ShellCommandOutputElement.StderrLine -> ShellLineEvent.newBuilder().setStderrLine(contents).build()
    is ShellCommandOutputElement.ExitCode -> ShellLineEvent.newBuilder().setExitCode(exitCode).build()
  }

private class RawShellV2Output(val stdout: ByteArray, val stderr: ByteArray, val exitCode: Int) {
  fun toProto(): ShellOutput =
    ShellOutput.newBuilder().setStdout(ByteString.copyFrom(stdout)).setStderr(ByteString.copyFrom(stderr)).setExitCode(exitCode).build()
}

private class BytesShellCollector : ShellCollector<ByteArray> {
  private val buffer = ByteArrayOutputStream()

  override suspend fun start(collector: FlowCollector<ByteArray>) {}

  override suspend fun collect(collector: FlowCollector<ByteArray>, stdout: ByteBuffer) {
    val chunk = ByteArray(stdout.remaining())
    stdout.get(chunk)
    buffer.write(chunk)
  }

  override suspend fun end(collector: FlowCollector<ByteArray>) {
    collector.emit(buffer.toByteArray())
  }
}

private class BytesShellV2Collector : ShellV2Collector<RawShellV2Output> {
  private val stdoutBuf = ByteArrayOutputStream()
  private val stderrBuf = ByteArrayOutputStream()

  override suspend fun start(collector: FlowCollector<RawShellV2Output>) {}

  override suspend fun collectStdout(collector: FlowCollector<RawShellV2Output>, stdout: ByteBuffer) {
    val chunk = ByteArray(stdout.remaining())
    stdout.get(chunk)
    stdoutBuf.write(chunk)
  }

  override suspend fun collectStderr(collector: FlowCollector<RawShellV2Output>, stderr: ByteBuffer) {
    val chunk = ByteArray(stderr.remaining())
    stderr.get(chunk)
    stderrBuf.write(chunk)
  }

  override suspend fun end(collector: FlowCollector<RawShellV2Output>, exitCode: Int) {
    collector.emit(RawShellV2Output(stdoutBuf.toByteArray(), stderrBuf.toByteArray(), exitCode))
  }
}

private fun FileStat.toProto(): ProtoFileStat =
  ProtoFileStat.newBuilder()
    .setModeBits(remoteFileMode.modeBits)
    .setPosixString(remoteFileMode.posixString)
    .setSize(size)
    .setLastModifiedEpochSecs(lastModified.toInstant().epochSecond)
    .build()

private fun FileStatV2.toProto(): ProtoFileStatV2 =
  ProtoFileStatV2.newBuilder()
    .setErrno(errno)
    .setModeBits(mode.modeBits)
    .setPosixString(mode.posixString)
    .setSize(size)
    .setLastModifiedEpochSecs(lastModifiedTime.toInstant().epochSecond)
    .setLastAccessEpochSecs(lastAccessTime.toInstant().epochSecond)
    .setCreationEpochSecs(creationTime.toInstant().epochSecond)
    .setDev(dev)
    .setInode(inode)
    .setNlink(nlink)
    .setUid(uid)
    .setGid(gid)
    .build()

private fun DirectoryEntry.toProto(): ProtoDirectoryEntry =
  ProtoDirectoryEntry.newBuilder().setFileName(fileName).setFileStat(fileStat.toProto()).build()

private fun DirectoryEntryV2.toProto(): ProtoDirectoryEntryV2 =
  ProtoDirectoryEntryV2.newBuilder().setFileName(fileName).setFileStat(fileStat.toProto()).build()

private class ByteArrayAdbOutputChannel : AdbOutputChannel {
  private val output = ByteArrayOutputStream()

  override suspend fun writeBuffer(buffer: ByteBuffer, timeout: Long, unit: TimeUnit) {
    val chunk = ByteArray(buffer.remaining())
    buffer.get(chunk)
    output.write(chunk)
  }

  override fun close() {}

  fun toByteArray(): ByteArray = output.toByteArray()
}

private class RecordingSyncProgress : SyncProgress {
  private var started = false
  private var startedPath = ""
  private var hasProgress = false
  private var progressMonotonic = true
  private var lastProgressBytes = 0L
  private var done = false
  private var doneTotalBytes = 0L

  override suspend fun transferStarted(remotePath: String) {
    started = true
    startedPath = remotePath
  }

  override suspend fun transferProgress(remotePath: String, totalBytesSoFar: Long) {
    if (hasProgress && totalBytesSoFar < lastProgressBytes) {
      progressMonotonic = false
    }
    hasProgress = true
    lastProgressBytes = totalBytesSoFar
  }

  override suspend fun transferDone(remotePath: String, totalBytes: Long) {
    done = true
    doneTotalBytes = totalBytes
  }

  fun toProto(): SyncProgressSummary =
    SyncProgressSummary.newBuilder()
      .setStarted(started)
      .setStartedPath(startedPath)
      .setHasProgress(hasProgress)
      .setProgressMonotonic(progressMonotonic)
      .setLastProgressBytes(lastProgressBytes)
      .setDone(done)
      .setDoneTotalBytes(doneTotalBytes)
      .build()
}
