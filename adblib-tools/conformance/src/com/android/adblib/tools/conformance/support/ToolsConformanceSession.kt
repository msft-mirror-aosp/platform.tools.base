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
package com.android.adblib.tools.conformance.support

import com.android.adblib.conformance.support.FakeAdbHandle
import com.android.adblib.conformance.support.RunNormalizer
import com.android.adblib.conformance.support.ServerDiffMode
import com.android.adblib.tools.conformance.proto.EmulatorAvdNameRequest
import com.android.adblib.tools.conformance.proto.EmulatorAvdPathRequest
import com.android.adblib.tools.conformance.proto.EmulatorCloseRequest
import com.android.adblib.tools.conformance.proto.EmulatorCommandResult
import com.android.adblib.tools.conformance.proto.EmulatorIsVmStoppedRequest
import com.android.adblib.tools.conformance.proto.EmulatorKillRequest
import com.android.adblib.tools.conformance.proto.EmulatorOpenRequest
import com.android.adblib.tools.conformance.proto.EmulatorSendCommandRequest
import com.android.adblib.tools.conformance.proto.EmulatorStartScreenRecordingRequest
import com.android.adblib.tools.conformance.proto.EmulatorStopScreenRecordingRequest
import com.android.adblib.tools.conformance.proto.ToolsCloseSessionRequest
import com.android.adblib.tools.conformance.proto.ToolsDeviceSelector
import com.android.adblib.tools.conformance.proto.ToolsEmptyResponse
import com.android.adblib.tools.conformance.proto.ToolsHarnessError
import com.android.adblib.tools.conformance.proto.ToolsHarnessEvent
import com.android.adblib.tools.conformance.proto.ToolsHarnessRequest
import com.android.adblib.tools.conformance.proto.ToolsInstallRequest
import com.android.adblib.tools.conformance.proto.ToolsOkResponse
import com.android.adblib.tools.conformance.proto.ToolsOpenSessionRequest
import com.android.adblib.tools.conformance.proto.ToolsScreenCapRequest
import com.android.adblib.tools.conformance.proto.ToolsScreenRecordRequest
import com.google.protobuf.ByteString
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import org.junit.Assert

sealed class ToolsOutcome<out T> {
  data class Ok<T>(val value: T) : ToolsOutcome<T>()

  data class Err(val error: ToolsHarnessError) : ToolsOutcome<Nothing>()

  fun expectOk(): T =
    when (this) {
      is Ok -> value
      is Err -> throw AssertionError("Expected Ok outcome, but got error ${error.kind} (${error.debugMessage})")
    }

  fun expectError(): ToolsHarnessError =
    when (this) {
      is Err -> error
      is Ok -> throw AssertionError("Expected Error outcome, but got Ok($value)")
    }
}

object ToolsSelectors {
  fun serial(serialNumber: String): ToolsDeviceSelector = ToolsDeviceSelector.newBuilder().setSerialNumber(serialNumber).build()
}

data class ToolsRecordedOp(
  val callIndex: Int,
  val opName: String,
  val rawEvents: MutableList<ToolsHarnessEvent> = CopyOnWriteArrayList(),
)

data class ToolsRunTranscript(
  val implLabel: String,
  val operations: Map<Int, ToolsRecordedOp>,
  val receivedRequests: List<String>,
  val checkpoints: List<Pair<String, String>>,
  val normalizer: RunNormalizer,
  val pathReplacements: Map<String, String>,
)

class ToolsConformanceContext(
  val implLabel: String,
  private val client: ToolsHarnessClient,
  val fakeAdb: FakeAdbHandle,
  connectTimeoutMs: Long = 0L,
) : AutoCloseable {

  val normalizer = RunNormalizer()
  private val pathReplacements = LinkedHashMap<String, String>()
  private var pathSeq = 0
  private val callCounter = AtomicInteger(0)
  private val operations = ConcurrentHashMap<Int, ToolsRecordedOp>()
  private val checkpoints = CopyOnWriteArrayList<Pair<String, String>>()
  private val sessionId: Long

  @Volatile private var sessionClosed = false

  init {
    normalizer.registerAdbPort(fakeAdb.port)
    val openReq = ToolsOpenSessionRequest.newBuilder().setAdbPort(fakeAdb.port).setConnectTimeoutMs(connectTimeoutMs)
    val openEv = client.callUnary(ToolsHarnessRequest.newBuilder().setOpenSession(openReq))
    if (openEv.payloadCase != ToolsHarnessEvent.PayloadCase.OK) {
      throw IllegalStateException("Tools OpenSession failed on $implLabel: $openEv")
    }
    sessionId = openEv.ok.openSession.sessionId
  }

  /** Registers a run-specific temporary path or token so canonical diffs replace it with a stable placeholder. */
  fun registerTempValue(raw: String, tag: String = "TEMP") {
    if (raw.isBlank()) return
    synchronized(pathReplacements) {
      if (!pathReplacements.containsKey(raw)) {
        pathSeq += 1
        pathReplacements[raw] = "<${tag}_$pathSeq>"
      }
    }
  }

  fun normalize(input: String): String {
    var result = input
    val entries = synchronized(pathReplacements) { pathReplacements.entries.sortedByDescending { it.key.length } }
    for ((raw, placeholder) in entries) {
      result = result.replace(raw, placeholder)
    }
    return normalizer.normalizeString(result)
  }

  fun recordCheckpoint(label: String, snapshot: String) {
    checkpoints.add(label to normalize(snapshot))
  }

  fun closeSession() {
    if (sessionClosed) return
    sessionClosed = true
    if (!client.isAlive()) return
    val ev =
      client.callUnary(
        ToolsHarnessRequest.newBuilder().setSessionId(sessionId).setCloseSession(ToolsCloseSessionRequest.getDefaultInstance())
      )
    if (ev.payloadCase != ToolsHarnessEvent.PayloadCase.OK) {
      throw IllegalStateException("Tools CloseSession failed on $implLabel: $ev")
    }
  }

  internal fun buildTranscript(receivedRequests: List<String>): ToolsRunTranscript =
    ToolsRunTranscript(
      implLabel = implLabel,
      operations = operations.toMap(),
      receivedRequests = receivedRequests,
      checkpoints = checkpoints.toList(),
      normalizer = normalizer,
      pathReplacements = synchronized(pathReplacements) { pathReplacements.toMap() },
    )

  // --- Installer ---

  fun install(
    device: ToolsDeviceSelector,
    apkPaths: List<String>,
    options: List<String> = emptyList(),
    timeoutMs: Long = 0L,
  ): ToolsOutcome<ToolsEmptyResponse> {
    val req = ToolsInstallRequest.newBuilder().setDevice(device).addAllApkPaths(apkPaths).addAllOptions(options).setTimeoutMs(timeoutMs)
    val effectiveInstallMs = if (timeoutMs > 0L) timeoutMs else 300_000L
    val rpcTimeoutMs = maxOf(ToolsHarnessClient.DEFAULT_RPC_TIMEOUT_MS, effectiveInstallMs + 5_000L)
    return callUnary("install", ToolsHarnessRequest.newBuilder().setInstall(req), rpcTimeoutMs = rpcTimeoutMs) { it.empty }
  }

  // --- Screenshot ---

  fun screenCap(
    device: ToolsDeviceSelector,
    physicalDisplayId: Long? = null,
    bufferSize: Int = 0,
  ): ToolsOutcome<ByteArray> {
    val req = ToolsScreenCapRequest.newBuilder().setDevice(device).setBufferSize(bufferSize)
    physicalDisplayId?.let { req.setPhysicalDisplayId(it) }
    return callUnary("screenCap", ToolsHarnessRequest.newBuilder().setScreenCap(req)) { it.screenCap.pngBytes.toByteArray() }
  }

  // --- ScreenRecord ---

  fun startScreenRecord(
    device: ToolsDeviceSelector,
    remotePath: String,
    videoWidth: Int? = null,
    videoHeight: Int? = null,
    bitRateMbps: Int? = null,
    physicalDisplayId: Long? = null,
    verbose: Boolean = false,
    bugreport: Boolean = false,
    timeLimitSec: Int? = null,
  ): ToolsPendingScreenRecord {
    val req = ToolsScreenRecordRequest.newBuilder().setDevice(device).setRemotePath(remotePath).setVerbose(verbose).setBugreport(bugreport)
    videoWidth?.let { req.setVideoWidth(it) }
    videoHeight?.let { req.setVideoHeight(it) }
    bitRateMbps?.let { req.setBitRateMbps(it) }
    physicalDisplayId?.let { req.setPhysicalDisplayId(it) }
    timeLimitSec?.let { req.setTimeLimitSec(it) }
    val idx = callCounter.incrementAndGet()
    val rec = ToolsRecordedOp(idx, "screenRecord($remotePath)")
    operations[idx] = rec
    val pending = client.send(ToolsHarnessRequest.newBuilder().setSessionId(sessionId).setScreenRecord(req))
    return ToolsPendingScreenRecord(client, pending, rec)
  }

  // --- EmulatorConsole ---

  fun emulatorOpen(port: Int): ToolsOutcome<Long> {
    normalizer.registerEphemeralPort(port.toString())
    return callUnary("emulatorOpen", ToolsHarnessRequest.newBuilder().setEmulatorOpen(EmulatorOpenRequest.newBuilder().setPort(port))) {
      it.emulatorHandle.handleId
    }
  }

  fun emulatorClose(handleId: Long): ToolsOutcome<ToolsEmptyResponse> =
    callUnary("emulatorClose", ToolsHarnessRequest.newBuilder().setEmulatorClose(EmulatorCloseRequest.newBuilder().setHandleId(handleId))) {
      it.empty
    }

  fun emulatorSendCommand(handleId: Long, command: String): ToolsOutcome<EmulatorCommandResult> =
    callUnary(
      "emulatorSendCommand($command)",
      ToolsHarnessRequest.newBuilder()
        .setEmulatorSendCommand(EmulatorSendCommandRequest.newBuilder().setHandleId(handleId).setCommand(command)),
    ) {
      it.emulatorCommandResult
    }

  fun emulatorAvdName(handleId: Long): ToolsOutcome<String> =
    callUnary(
      "emulatorAvdName",
      ToolsHarnessRequest.newBuilder().setEmulatorAvdName(EmulatorAvdNameRequest.newBuilder().setHandleId(handleId)),
    ) {
      it.stringValue.value
    }

  fun emulatorAvdPath(handleId: Long): ToolsOutcome<String> =
    callUnary(
      "emulatorAvdPath",
      ToolsHarnessRequest.newBuilder().setEmulatorAvdPath(EmulatorAvdPathRequest.newBuilder().setHandleId(handleId)),
    ) {
      it.stringValue.value
    }

  fun emulatorIsVmStopped(handleId: Long): ToolsOutcome<Boolean> =
    callUnary(
      "emulatorIsVmStopped",
      ToolsHarnessRequest.newBuilder().setEmulatorIsVmStopped(EmulatorIsVmStoppedRequest.newBuilder().setHandleId(handleId)),
    ) {
      it.boolValue.value
    }

  fun emulatorStartScreenRecording(handleId: Long, path: String, options: List<String> = emptyList()): ToolsOutcome<ToolsEmptyResponse> =
    callUnary(
      "emulatorStartScreenRecording",
      ToolsHarnessRequest.newBuilder()
        .setEmulatorStartScreenRecording(
          EmulatorStartScreenRecordingRequest.newBuilder().setHandleId(handleId).setPath(path).addAllOptions(options)
        ),
    ) {
      it.empty
    }

  fun emulatorStopScreenRecording(handleId: Long): ToolsOutcome<ToolsEmptyResponse> =
    callUnary(
      "emulatorStopScreenRecording",
      ToolsHarnessRequest.newBuilder()
        .setEmulatorStopScreenRecording(EmulatorStopScreenRecordingRequest.newBuilder().setHandleId(handleId)),
    ) {
      it.empty
    }

  fun emulatorKill(handleId: Long): ToolsOutcome<ToolsEmptyResponse> =
    callUnary(
      "emulatorKill",
      ToolsHarnessRequest.newBuilder().setEmulatorKill(EmulatorKillRequest.newBuilder().setHandleId(handleId)),
    ) {
      it.empty
    }

  private fun <T> callUnary(
    opName: String,
    builder: ToolsHarnessRequest.Builder,
    rpcTimeoutMs: Long = ToolsHarnessClient.DEFAULT_RPC_TIMEOUT_MS,
    extract: (ToolsOkResponse) -> T,
  ): ToolsOutcome<T> {
    val idx = callCounter.incrementAndGet()
    val rec = ToolsRecordedOp(idx, opName)
    operations[idx] = rec
    val ev = client.callUnary(builder.setSessionId(sessionId), timeoutMs = rpcTimeoutMs)
    rec.rawEvents.add(ev)
    return when (ev.payloadCase) {
      ToolsHarnessEvent.PayloadCase.OK -> ToolsOutcome.Ok(extract(ev.ok))
      ToolsHarnessEvent.PayloadCase.ERROR -> ToolsOutcome.Err(ev.error)
      else -> throw IllegalStateException("Unexpected event for $opName: $ev")
    }
  }

  override fun close() {
    runCatching { closeSession() }
  }
}

class ToolsPendingScreenRecord
internal constructor(
  private val client: ToolsHarnessClient,
  private val pending: ToolsHarnessClient.PendingCall,
  private val recorded: ToolsRecordedOp,
) {
  fun stop() {
    client.stopScreenRecord(pending.requestId)
  }

  fun cancel() {
    client.cancel(pending.requestId)
  }

  fun await(timeoutMs: Long = ToolsHarnessClient.DEFAULT_RPC_TIMEOUT_MS): ToolsOutcome<ToolsEmptyResponse> {
    val ev =
      pending.pollNext(timeoutMs)
        ?: run {
          pending.resetClient()
          throw TimeoutException("Timed out waiting for ${recorded.opName} (req=${pending.requestId})")
        }
    recorded.rawEvents.add(ev)
    return when (ev.payloadCase) {
      ToolsHarnessEvent.PayloadCase.OK -> ToolsOutcome.Ok(ev.ok.empty)
      ToolsHarnessEvent.PayloadCase.ERROR -> ToolsOutcome.Err(ev.error)
      else -> throw IllegalStateException("Unexpected event for ${recorded.opName}: $ev")
    }
  }
}

object ToolsConformanceRunner {
  const val IMPLS_PROPERTY = "adblib.tools.conformance.impls"

  fun configuredRuns(): List<Pair<String, ToolsHarnessImplementation>> {
    val raw = System.getProperty(IMPLS_PROPERTY)?.trim()
    val impls =
      if (raw.isNullOrEmpty()) {
        listOf(ToolsHarnessImplementation.KOTLIN)
      } else {
        raw.split(",").map { ToolsHarnessImplementation.valueOf(it.trim().uppercase()) }
      }
    return if (impls.size == 1 && impls[0] == ToolsHarnessImplementation.KOTLIN) {
      listOf("KOTLIN#1" to ToolsHarnessImplementation.KOTLIN, "KOTLIN#2" to ToolsHarnessImplementation.KOTLIN)
    } else {
      impls.map { it.name to it }
    }
  }

  fun run(
    serverDiffMode: ServerDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL,
    connectTimeoutMs: Long = 0L,
    scenario: (ToolsConformanceContext) -> Unit,
  ) {
    val runs = configuredRuns()
    val transcripts = ArrayList<ToolsRunTranscript>(runs.size)

    for ((label, impl) in runs) {
      val client = ToolsHarnessClient.shared(impl)
      FakeAdbHandle().use { fakeAdb ->
        val ctx = ToolsConformanceContext(label, client, fakeAdb, connectTimeoutMs)
        try {
          scenario(ctx)
          ctx.closeSession()
          transcripts.add(ctx.buildTranscript(fakeAdb.receivedRequests()))
        } catch (t: Throwable) {
          throw AssertionError("Tools conformance run [$label] failed: ${t.message}", t)
        } finally {
          ctx.close()
        }
      }
    }

    val ref = transcripts[0]
    for (i in 1 until transcripts.size) {
      diffTranscripts(ref, transcripts[i], serverDiffMode)
    }
  }

  private fun normalize(t: ToolsRunTranscript, s: String): String {
    var out = s
    for ((raw, placeholder) in t.pathReplacements.entries.sortedByDescending { it.key.length }) {
      out = out.replace(raw, placeholder)
    }
    return t.normalizer.normalizeString(out)
  }

  private fun canonicalizeEvent(t: ToolsRunTranscript, event: ToolsHarnessEvent): ToolsHarnessEvent {
    val b = event.toBuilder().setRequestId(0L)
    when (event.payloadCase) {
      ToolsHarnessEvent.PayloadCase.ERROR -> {
        val e = event.error
        b.setError(
          e.toBuilder()
            .setService(normalize(t, e.service))
            .setFailMessage(normalize(t, e.failMessage))
            .setCommand(normalize(t, e.command))
            .setErrorOutput(normalize(t, e.errorOutput))
            .setErrorCode(normalize(t, e.errorCode))
            .clearDebugMessage()
            .build()
        )
      }
      ToolsHarnessEvent.PayloadCase.OK -> {
        val ok = event.ok
        val okB = ok.toBuilder()
        when (ok.resultCase) {
          ToolsOkResponse.ResultCase.OPEN_SESSION -> okB.setOpenSession(ok.openSession.toBuilder().setSessionId(0L))
          ToolsOkResponse.ResultCase.EMULATOR_HANDLE -> okB.setEmulatorHandle(ok.emulatorHandle.toBuilder().setHandleId(0L))
          ToolsOkResponse.ResultCase.SCREEN_CAP -> {
            // Canonicalize PNG bytes to raw (width, height, ARGB pixels) so Kotlin's BufferedImage
            // PNG re-encode and Rust's raw PNG bytes compare strictly on decoded image content.
            val img =
              ImageIO.read(ByteArrayInputStream(ok.screenCap.pngBytes.toByteArray()))
                ?: throw AssertionError("Invalid PNG bytes returned by ${t.implLabel}")
            val buf = ByteBuffer.allocate(8 + img.width * img.height * 4)
            buf.putInt(img.width)
            buf.putInt(img.height)
            for (y in 0 until img.height) {
              for (x in 0 until img.width) {
                buf.putInt(img.getRGB(x, y))
              }
            }
            okB.setScreenCap(ok.screenCap.toBuilder().setPngBytes(ByteString.copyFrom(buf.array())))
          }
          ToolsOkResponse.ResultCase.STRING_VALUE -> {
            okB.setStringValue(ok.stringValue.toBuilder().setValue(normalize(t, ok.stringValue.value)))
          }
          ToolsOkResponse.ResultCase.EMULATOR_COMMAND_RESULT -> {
            val res = ok.emulatorCommandResult
            val resB = res.toBuilder().clearOutputLines().addAllOutputLines(res.outputLinesList.map { normalize(t, it) })
            if (res.hasError()) {
              resB.setError(normalize(t, res.error))
            }
            okB.setEmulatorCommandResult(resB)
          }
          else -> {}
        }
        b.setOk(okB)
      }
      else -> {}
    }
    return b.build()
  }

  private fun diffTranscripts(ref: ToolsRunTranscript, cand: ToolsRunTranscript, mode: ServerDiffMode) {
    Assert.assertEquals("Operation index set diverged", ref.operations.keys.sorted(), cand.operations.keys.sorted())
    for (idx in ref.operations.keys.sorted()) {
      val rOp = ref.operations.getValue(idx)
      val cOp = cand.operations.getValue(idx)
      Assert.assertEquals("Op #$idx name diverged", rOp.opName, cOp.opName)
      Assert.assertEquals(
        "Canonical transcript diverged for op #$idx (${rOp.opName})",
        rOp.rawEvents.map { canonicalizeEvent(ref, it) },
        cOp.rawEvents.map { canonicalizeEvent(cand, it) },
      )
    }
    Assert.assertEquals("Checkpoints diverged", ref.checkpoints, cand.checkpoints)

    val refReqs = ref.receivedRequests.map { normalize(ref, it) }
    val candReqs = cand.receivedRequests.map { normalize(cand, it) }
    when (mode) {
      ServerDiffMode.SKIP -> {}
      ServerDiffMode.ORDERED -> Assert.assertEquals("Server receivedRequests diverged (ORDERED)", refReqs, candReqs)
      ServerDiffMode.MULTISET_IGNORING_TRACK_DEVICES -> {
        val isTrack = { r: String -> r.startsWith("host:track-devices") }
        Assert.assertEquals(
          "Server receivedRequests diverged (MULTISET)",
          refReqs.filterNot(isTrack).sorted(),
          candReqs.filterNot(isTrack).sorted(),
        )
      }
      ServerDiffMode.CACHE_BACKED_DEVICE_CALL -> {
        // Background SessionDeviceTracker probes (`host:track-devices*` and `host:host-features`)
        // run asynchronously and can race with fast-failing foreground calls, so exclude them.
        val isBackground = { r: String -> r.startsWith("host:track-devices") || r == "host:host-features" }
        val isCacheableMetadata = { r: String ->
          r.endsWith(":get-serialno") ||
            r.endsWith(":features") ||
            r == "shell:getprop" ||
            r == "shell,v2:getprop" ||
            r == "exec:getprop" ||
            r.startsWith("shell:echo ") ||
            r.startsWith("shell,v2:echo ") ||
            r.startsWith("exec:echo ")
        }
        val refNoBg = refReqs.filterNot(isBackground)
        val candNoBg = candReqs.filterNot(isBackground)
        val isTransportSwitch = { r: String ->
          r.startsWith("host:transport:") ||
            r.startsWith("host:transport-id:") ||
            r == "host:transport-usb" ||
            r == "host:transport-local" ||
            r == "host:transport-any" ||
            r.startsWith("host:tport:")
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
        val (refMeta, refFg) = partition(refNoBg)
        val (candMeta, candFg) = partition(candNoBg)
        Assert.assertEquals("Cache-backed metadata requests diverged", refMeta, candMeta)
        Assert.assertEquals("Cache-backed foreground requests diverged", refFg, candFg)
      }
    }
  }
}

fun toolsConformanceTest(
  serverDiffMode: ServerDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL,
  connectTimeoutMs: Long = 0L,
  scenario: (ToolsConformanceContext) -> Unit,
) {
  ToolsConformanceRunner.run(serverDiffMode, connectTimeoutMs, scenario)
}
