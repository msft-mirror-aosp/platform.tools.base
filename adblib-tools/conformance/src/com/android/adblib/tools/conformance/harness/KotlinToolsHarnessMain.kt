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
package com.android.adblib.tools.conformance.harness

import com.android.adblib.AdbDeviceFailResponseException
import com.android.adblib.AdbHostFailResponseException
import com.android.adblib.AdbIOTimeoutException
import com.android.adblib.AdbProtocolErrorException
import com.android.adblib.AdbServerChannelProvider
import com.android.adblib.AdbSession
import com.android.adblib.AdbSessionHost
import com.android.adblib.ClosedSessionException
import com.android.adblib.DeviceSelector
import com.android.adblib.tools.AdbScreenRecordException
import com.android.adblib.tools.EmulatorCommandException
import com.android.adblib.tools.EmulatorConsole
import com.android.adblib.tools.InstallException
import com.android.adblib.tools.ScreenRecordOptions
import com.android.adblib.tools.conformance.proto.EmulatorCommandResult as ProtoEmulatorCommandResult
import com.android.adblib.tools.conformance.proto.EmulatorHandleResponse
import com.android.adblib.tools.conformance.proto.ToolsBoolResponse
import com.android.adblib.tools.conformance.proto.ToolsCancelRequest
import com.android.adblib.tools.conformance.proto.ToolsDeviceSelector
import com.android.adblib.tools.conformance.proto.ToolsEmptyResponse
import com.android.adblib.tools.conformance.proto.ToolsErrorKind
import com.android.adblib.tools.conformance.proto.ToolsHarnessError
import com.android.adblib.tools.conformance.proto.ToolsHarnessEvent
import com.android.adblib.tools.conformance.proto.ToolsHarnessRequest
import com.android.adblib.tools.conformance.proto.ToolsOkResponse
import com.android.adblib.tools.conformance.proto.ToolsOpenSessionRequest
import com.android.adblib.tools.conformance.proto.ToolsOpenSessionResponse
import com.android.adblib.tools.conformance.proto.ToolsScreenCapResponse
import com.android.adblib.tools.conformance.proto.ToolsStringResponse
import com.android.adblib.tools.install
import com.android.adblib.tools.localConsoleAddress
import com.android.adblib.tools.openEmulatorConsole
import com.android.adblib.tools.screenCapAsBufferedImage
import com.android.adblib.tools.screenRecord
import com.android.fakeadbserver.daemon.ControlFraming
import com.google.protobuf.ByteString
import java.awt.Dimension
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.InterruptedByTimeoutException
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.ImageIO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Minimal pass-through conformance harness wrapping Kotlin `adblib-tools`.
 *
 * Strict pass-through rule: no retries, fallbacks, defaults, or error rewriting. All library exceptions flow through a single `when`
 * expression into [ToolsHarnessError].
 */
object KotlinToolsHarnessMain {

  private class SessionHandle(
    val host: AdbSessionHost,
    val session: AdbSession,
  ) : AutoCloseable {
    private val lock = Any()
    private var closed = false
    val nextConsoleId = AtomicLong(1)
    val consoles = ConcurrentHashMap<Long, EmulatorConsole>()

    fun registerConsole(console: EmulatorConsole): Long {
      synchronized(lock) {
        if (closed) {
          runCatching { console.close() }
          throw ClosedSessionException("Session is closed")
        }
        val id = nextConsoleId.getAndIncrement()
        consoles[id] = console
        return id
      }
    }

    fun requireConsole(id: Long): EmulatorConsole {
      return consoles[id] ?: throw IllegalArgumentException("Unknown emulator console handle_id: $id")
    }

    override fun close() {
      val toClose =
        synchronized(lock) {
          closed = true
          val snapshot = consoles.values.toList()
          consoles.clear()
          snapshot
        }
      for (console in toClose) {
        runCatching { console.close() }
      }
      runCatching { session.close() }
      runCatching { host.close() }
    }
  }

  private data class ActiveJob(val sessionId: Long, val job: Job)

  private data class ActiveScreenRecordStop(val sessionId: Long, val deferred: CompletableDeferred<Unit>)

  private val nextSessionId = AtomicLong(1)
  private val sessions = ConcurrentHashMap<Long, SessionHandle>()
  private val activeJobs = ConcurrentHashMap<Long, ActiveJob>()
  private val screenRecordStops = ConcurrentHashMap<Long, ActiveScreenRecordStop>()
  private val writeLock = Any()

  @JvmStatic
  fun main(args: Array<String>) {
    val protoOut = BufferedOutputStream(FileOutputStream(FileDescriptor.out))
    val protoIn = BufferedInputStream(System.`in`)
    System.setOut(System.err)

    val harnessScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      while (true) {
        val frame = ControlFraming.readFrame(protoIn) ?: break
        val request = ToolsHarnessRequest.parseFrom(frame)
        dispatch(request, harnessScope, protoOut)
      }
    } finally {
      harnessScope.cancel()
      for ((_, handle) in sessions) {
        handle.close()
      }
      sessions.clear()
    }
  }

  private fun emit(out: OutputStream, event: ToolsHarnessEvent) {
    val bytes = event.toByteArray()
    synchronized(writeLock) { ControlFraming.writeFrame(out, bytes) }
  }

  private fun emitOk(out: OutputStream, requestId: Long, ok: ToolsOkResponse) {
    emit(out, ToolsHarnessEvent.newBuilder().setRequestId(requestId).setOk(ok).build())
  }

  private fun emitError(out: OutputStream, requestId: Long, error: Throwable) {
    emit(out, ToolsHarnessEvent.newBuilder().setRequestId(requestId).setError(mapError(error)).build())
  }

  private fun dispatch(request: ToolsHarnessRequest, scope: CoroutineScope, out: OutputStream) {
    val reqId = request.requestId
    when (request.opCase) {
      ToolsHarnessRequest.OpCase.OPEN_SESSION -> {
        try {
          emitOk(out, reqId, handleOpenSession(request.openSession))
        } catch (t: Throwable) {
          emitError(out, reqId, t)
        }
      }
      ToolsHarnessRequest.OpCase.CLOSE_SESSION -> {
        try {
          val jobs = cancelSessionJobs(request.sessionId)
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
      ToolsHarnessRequest.OpCase.CANCEL -> {
        try {
          handleCancel(request.cancel)
          emitOk(out, reqId, okEmpty())
        } catch (t: Throwable) {
          emitError(out, reqId, t)
        }
      }
      ToolsHarnessRequest.OpCase.SCREEN_RECORD_STOP -> {
        try {
          val targetId = request.screenRecordStop.targetRequestId
          screenRecordStops[targetId]?.deferred?.complete(Unit)
          emitOk(out, reqId, okEmpty())
        } catch (t: Throwable) {
          emitError(out, reqId, t)
        }
      }
      else -> {
        if (request.opCase == ToolsHarnessRequest.OpCase.SCREEN_RECORD) {
          screenRecordStops[reqId] = ActiveScreenRecordStop(request.sessionId, CompletableDeferred())
        }
        val terminalEmitted = AtomicBoolean(false)
        val job =
          scope.launch(start = CoroutineStart.LAZY) {
            try {
              executeOperation(request, out, terminalEmitted)
            } catch (t: Throwable) {
              if (terminalEmitted.compareAndSet(false, true)) {
                emitError(out, reqId, t)
              }
            }
          }
        val active = ActiveJob(request.sessionId, job)
        activeJobs[reqId] = active
        job.invokeOnCompletion { cause ->
          activeJobs.remove(reqId, active)
          screenRecordStops.remove(reqId)
          if (terminalEmitted.compareAndSet(false, true)) {
            emitError(out, reqId, cause ?: CancellationException("Cancelled before execution"))
          }
        }
        job.start()
      }
    }
  }

  private fun cancelSessionJobs(sessionId: Long): List<Job> {
    if (sessionId <= 0L) return emptyList()
    val err = CancellationException("Session $sessionId closed")
    for ((id, stop) in screenRecordStops) {
      if (stop.sessionId == sessionId) {
        stop.deferred.cancel(err)
        screenRecordStops.remove(id, stop)
      }
    }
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

  private fun handleOpenSession(req: ToolsOpenSessionRequest): ToolsOkResponse {
    val host = AdbSessionHost()
    val channelProvider = AdbServerChannelProvider.createOpenLocalHost(host) { req.adbPort }
    val session =
      if (req.connectTimeoutMs > 0) {
        AdbSession.create(host, channelProvider, Duration.ofMillis(req.connectTimeoutMs))
      } else {
        AdbSession.create(host, channelProvider)
      }
    val id = nextSessionId.getAndIncrement()
    sessions[id] = SessionHandle(host, session)
    return ToolsOkResponse.newBuilder().setOpenSession(ToolsOpenSessionResponse.newBuilder().setSessionId(id)).build()
  }

  private fun handleCancel(req: ToolsCancelRequest) {
    screenRecordStops[req.targetRequestId]?.deferred?.cancel(CancellationException("Cancelled via harness"))
    activeJobs[req.targetRequestId]?.job?.cancel(CancellationException("Cancelled via harness"))
  }

  private fun requireSessionHandle(sessionId: Long): SessionHandle {
    return sessions[sessionId] ?: throw IllegalArgumentException("Unknown session_id: $sessionId")
  }

  private suspend fun executeOperation(request: ToolsHarnessRequest, out: OutputStream, terminalEmitted: AtomicBoolean) {
    val reqId = request.requestId
    val handle = requireSessionHandle(request.sessionId)
    val session = handle.session

    fun emitOkOnce(ok: ToolsOkResponse) {
      if (terminalEmitted.compareAndSet(false, true)) {
        emitOk(out, reqId, ok)
      }
    }

    when (request.opCase) {
      ToolsHarnessRequest.OpCase.INSTALL -> {
        val req = request.install
        val apks = req.apkPathsList.map { Path.of(it) }
        val timeout = if (req.timeoutMs > 0) Duration.ofMillis(req.timeoutMs) else Duration.ofMinutes(5)
        session.deviceServices.install(
          device = req.device.toAdblib(),
          apks = apks,
          options = req.optionsList,
          timeout = timeout,
        )
        emitOkOnce(okEmpty())
      }
      ToolsHarnessRequest.OpCase.SCREEN_CAP -> {
        val req = request.screenCap
        val displayId = if (req.hasPhysicalDisplayId()) req.physicalDisplayId else null
        val image =
          if (req.bufferSize > 0) {
            session.deviceServices.screenCapAsBufferedImage(req.device.toAdblib(), displayId, req.bufferSize)
          } else {
            session.deviceServices.screenCapAsBufferedImage(req.device.toAdblib(), displayId)
          }
        val baos = ByteArrayOutputStream()
        ImageIO.write(image, "png", baos)
        emitOkOnce(
          ToolsOkResponse.newBuilder()
            .setScreenCap(ToolsScreenCapResponse.newBuilder().setPngBytes(ByteString.copyFrom(baos.toByteArray())))
            .build()
        )
      }
      ToolsHarnessRequest.OpCase.SCREEN_RECORD -> {
        val req = request.screenRecord
        val stopSignal =
          screenRecordStops.computeIfAbsent(reqId) { ActiveScreenRecordStop(request.sessionId, CompletableDeferred()) }.deferred
        val dim =
          if (req.hasVideoWidth() && req.hasVideoHeight()) {
            Dimension(req.videoWidth, req.videoHeight)
          } else {
            null
          }
        val options =
          ScreenRecordOptions(
            videoSize = dim,
            bitRateMbps = if (req.hasBitRateMbps()) req.bitRateMbps else null,
            physicalDisplayId = if (req.hasPhysicalDisplayId()) req.physicalDisplayId else null,
            verbose = req.verbose,
            bugreport = req.bugreport,
            timeLimitSec = if (req.hasTimeLimitSec()) req.timeLimitSec else null,
          )
        session.deviceServices.screenRecord(
          device = req.device.toAdblib(),
          remotePath = req.remotePath,
          options = options,
          stopRecordingSignal = stopSignal,
        )
        emitOkOnce(okEmpty())
      }
      ToolsHarnessRequest.OpCase.EMULATOR_OPEN -> {
        val console = session.openEmulatorConsole(localConsoleAddress(request.emulatorOpen.port))
        val id = handle.registerConsole(console)
        emitOkOnce(
          ToolsOkResponse.newBuilder().setEmulatorHandle(EmulatorHandleResponse.newBuilder().setHandleId(id)).build()
        )
      }
      ToolsHarnessRequest.OpCase.EMULATOR_CLOSE -> {
        handle.consoles.remove(request.emulatorClose.handleId)?.close()
        emitOkOnce(okEmpty())
      }
      ToolsHarnessRequest.OpCase.EMULATOR_SEND_COMMAND -> {
        val req = request.emulatorSendCommand
        val res = handle.requireConsole(req.handleId).sendCommand(req.command)
        val b = ProtoEmulatorCommandResult.newBuilder().addAllOutputLines(res.outputLines)
        res.error?.let { b.setError(it) }
        emitOkOnce(ToolsOkResponse.newBuilder().setEmulatorCommandResult(b).build())
      }
      ToolsHarnessRequest.OpCase.EMULATOR_AVD_NAME -> {
        val name = handle.requireConsole(request.emulatorAvdName.handleId).avdName()
        emitOkOnce(ToolsOkResponse.newBuilder().setStringValue(ToolsStringResponse.newBuilder().setValue(name)).build())
      }
      ToolsHarnessRequest.OpCase.EMULATOR_AVD_PATH -> {
        val path = handle.requireConsole(request.emulatorAvdPath.handleId).avdPath().toString().replace('\\', '/')
        emitOkOnce(ToolsOkResponse.newBuilder().setStringValue(ToolsStringResponse.newBuilder().setValue(path)).build())
      }
      ToolsHarnessRequest.OpCase.EMULATOR_IS_VM_STOPPED -> {
        val stopped = handle.requireConsole(request.emulatorIsVmStopped.handleId).isVmStopped()
        emitOkOnce(ToolsOkResponse.newBuilder().setBoolValue(ToolsBoolResponse.newBuilder().setValue(stopped)).build())
      }
      ToolsHarnessRequest.OpCase.EMULATOR_START_SCREEN_RECORDING -> {
        val req = request.emulatorStartScreenRecording
        handle.requireConsole(req.handleId).startScreenRecording(Path.of(req.path), *req.optionsList.toTypedArray())
        emitOkOnce(okEmpty())
      }
      ToolsHarnessRequest.OpCase.EMULATOR_STOP_SCREEN_RECORDING -> {
        handle.requireConsole(request.emulatorStopScreenRecording.handleId).stopScreenRecording()
        emitOkOnce(okEmpty())
      }
      ToolsHarnessRequest.OpCase.EMULATOR_KILL -> {
        handle.requireConsole(request.emulatorKill.handleId).kill()
        emitOkOnce(okEmpty())
      }
      ToolsHarnessRequest.OpCase.OP_NOT_SET,
      ToolsHarnessRequest.OpCase.OPEN_SESSION,
      ToolsHarnessRequest.OpCase.CLOSE_SESSION,
      ToolsHarnessRequest.OpCase.CANCEL,
      ToolsHarnessRequest.OpCase.SCREEN_RECORD_STOP,
      null -> throw IllegalArgumentException("Unexpected request op: ${request.opCase}")
    }
  }

  private fun okEmpty(): ToolsOkResponse = ToolsOkResponse.newBuilder().setEmpty(ToolsEmptyResponse.getDefaultInstance()).build()

  private fun mapError(t: Throwable): ToolsHarnessError {
    val b = ToolsHarnessError.newBuilder().setDebugMessage("${t.javaClass.simpleName}: ${t.message ?: ""}")
    return when (t) {
      is AdbHostFailResponseException ->
        b.setKind(ToolsErrorKind.TOOLS_ERROR_KIND_HOST_FAIL).setService(t.service).setFailMessage(t.failMessage).build()
      is AdbDeviceFailResponseException ->
        b.setKind(ToolsErrorKind.TOOLS_ERROR_KIND_DEVICE_FAIL)
          .setDevice(t.device.toToolsProto())
          .setService(t.service)
          .setFailMessage(t.failMessage)
          .build()
      is AdbProtocolErrorException -> b.setKind(ToolsErrorKind.TOOLS_ERROR_KIND_PROTOCOL).build()
      is AdbIOTimeoutException,
      is InterruptedByTimeoutException,
      is TimeoutException -> b.setKind(ToolsErrorKind.TOOLS_ERROR_KIND_TIMEOUT).build()
      is ClosedSessionException -> b.setKind(ToolsErrorKind.TOOLS_ERROR_KIND_CLOSED_SESSION).build()
      is CancellationException -> b.setKind(ToolsErrorKind.TOOLS_ERROR_KIND_CANCELLED).build()
      is IllegalArgumentException -> b.setKind(ToolsErrorKind.TOOLS_ERROR_KIND_INVALID_ARGUMENT).build()
      is IllegalStateException -> b.setKind(ToolsErrorKind.TOOLS_ERROR_KIND_ILLEGAL_STATE).build()
      is InstallException ->
        b.setKind(ToolsErrorKind.TOOLS_ERROR_KIND_INSTALL).setErrorCode(t.errorCode).setErrorOutput(t.errorMessage).build()
      is AdbScreenRecordException ->
        b.setKind(ToolsErrorKind.TOOLS_ERROR_KIND_SCREEN_RECORD)
          .setCommand(t.command)
          .setErrorOutput(t.commandError ?: "")
          .setExitCode(t.exitCode)
          .build()
      is EmulatorCommandException -> b.setKind(ToolsErrorKind.TOOLS_ERROR_KIND_EMULATOR_CONSOLE).setErrorOutput(t.message ?: "").build()
      is IOException -> b.setKind(ToolsErrorKind.TOOLS_ERROR_KIND_IO).build()
      else -> b.setKind(ToolsErrorKind.TOOLS_ERROR_KIND_OTHER).build()
    }
  }
}

private fun ToolsDeviceSelector.toAdblib(): DeviceSelector =
  when (kindCase) {
    ToolsDeviceSelector.KindCase.SERIAL_NUMBER -> DeviceSelector.fromSerialNumber(serialNumber)
    ToolsDeviceSelector.KindCase.TRANSPORT_ID -> DeviceSelector.fromTransportId(transportId)
    ToolsDeviceSelector.KindCase.USB -> DeviceSelector.usb()
    ToolsDeviceSelector.KindCase.LOCAL -> DeviceSelector.local()
    ToolsDeviceSelector.KindCase.ANY -> DeviceSelector.any()
    ToolsDeviceSelector.KindCase.KIND_NOT_SET,
    null -> throw IllegalArgumentException("ToolsDeviceSelector.kind is not set")
  }

private fun DeviceSelector.toToolsProto(): ToolsDeviceSelector {
  val text = toString()
  val b = ToolsDeviceSelector.newBuilder()
  return when {
    text.startsWith("serial-") -> b.setSerialNumber(text.removePrefix("serial-")).build()
    text.startsWith("transport-") -> b.setTransportId(text.removePrefix("transport-").toLong()).build()
    text == "usb" -> b.setUsb(true).build()
    text == "local" -> b.setLocal(true).build()
    text == "any" -> b.setAny(true).build()
    else -> throw IllegalArgumentException("Unsupported DeviceSelector string: $text")
  }
}
