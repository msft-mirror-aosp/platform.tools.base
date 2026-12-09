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

import com.android.adblib.tools.conformance.proto.ToolsCancelRequest
import com.android.adblib.tools.conformance.proto.ToolsErrorKind
import com.android.adblib.tools.conformance.proto.ToolsHarnessError
import com.android.adblib.tools.conformance.proto.ToolsHarnessEvent
import com.android.adblib.tools.conformance.proto.ToolsHarnessRequest
import com.android.adblib.tools.conformance.proto.ToolsScreenRecordStopRequest
import com.android.fakeadbserver.daemon.ControlFraming
import com.google.devtools.build.runfiles.Runfiles
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

enum class ToolsHarnessImplementation(
  val rlocationProperty: String,
  val binEnvVar: String,
  val logPrefix: String,
) {
  KOTLIN(
    rlocationProperty = "adblib.tools.conformance.kotlin_harness.rlocation",
    binEnvVar = "ADBLIB_TOOLS_KOTLIN_HARNESS_BIN",
    logPrefix = "kotlin_tools_harness",
  ),
  RUST(
    rlocationProperty = "adblib.tools.conformance.rust_harness.rlocation",
    binEnvVar = "ADBLIB_TOOLS_RUST_HARNESS_BIN",
    logPrefix = "rust_tools_harness",
  ),
}

/** Persistent subprocess client for `kotlin_tools_harness` and `rust_tools_harness`. */
class ToolsHarnessClient(
  private val impl: ToolsHarnessImplementation,
  private val binaryPath: File = resolveBinary(impl),
) : AutoCloseable {

  private val lifecycleLock = Any()
  private val writeLock = Any()
  private val nextRequestId = AtomicLong(1)

  internal class ProcessState(
    val process: Process,
    val stdin: BufferedOutputStream,
    val pendingSlots: ConcurrentHashMap<Long, RequestSlot> = ConcurrentHashMap(),
    @Volatile var fatalError: Throwable? = null,
    @Volatile var readerAlive: Boolean = true,
  )

  @Volatile private var state: ProcessState? = null
  @Volatile private var closed = false

  internal class RequestSlot {
    val events: BlockingQueue<ToolsHarnessEvent> = LinkedBlockingQueue()
    val terminal = AtomicBoolean(false)
  }

  fun isAlive(): Boolean {
    val current = state ?: return false
    return !closed && current.process.isAlive && current.fatalError == null && current.readerAlive
  }

  private fun ensureStarted(): ProcessState {
    val current = state
    if (!closed && current != null && current.process.isAlive && current.fatalError == null && current.readerAlive) return current
    return synchronized(lifecycleLock) {
      check(!closed) { "ToolsHarnessClient(${impl.name}) is closed" }
      val existing = state
      if (existing != null && existing.process.isAlive && existing.fatalError == null && existing.readerAlive) {
        return@synchronized existing
      }
      if (existing != null) {
        stopProcessLocked()
      }
      startProcessLocked()
    }
  }

  private fun startProcessLocked(): ProcessState {
    val proc = ProcessBuilder(binaryPath.absolutePath).redirectErrorStream(false).start()
    val outStream = BufferedOutputStream(proc.outputStream)
    val inStream = BufferedInputStream(proc.inputStream)
    val procState = ProcessState(proc, outStream)

    thread(isDaemon = true, name = "${impl.logPrefix}-stderr") {
      try {
        proc.errorStream.bufferedReader().useLines { lines ->
          lines.forEach { line -> System.err.println("[${impl.logPrefix}] $line") }
        }
      } catch (_: IOException) {}
    }

    thread(isDaemon = true, name = "${impl.logPrefix}-stdout") {
      try {
        inStream.use { stream ->
          while (true) {
            val frame = ControlFraming.readFrame(stream) ?: break
            val event = ToolsHarnessEvent.parseFrom(frame)
            val slot = procState.pendingSlots.remove(event.requestId) ?: continue
            slot.terminal.set(true)
            slot.events.put(event)
          }
        }
      } catch (t: Throwable) {
        procState.fatalError = t
      } finally {
        procState.readerAlive = false
        val cause = procState.fatalError ?: IOException("${impl.logPrefix} exited unexpectedly")
        failAllPending(procState, cause)
      }
    }

    state = procState
    return procState
  }

  private fun failAllPending(procState: ProcessState, cause: Throwable) {
    val errEvent =
      ToolsHarnessEvent.newBuilder()
        .setError(
          ToolsHarnessError.newBuilder()
            .setKind(ToolsErrorKind.TOOLS_ERROR_KIND_OTHER)
            .setDebugMessage("Tools harness transport failure: ${cause.message}")
        )
        .build()
    for ((id, slot) in procState.pendingSlots) {
      if (slot.terminal.compareAndSet(false, true)) {
        slot.events.offer(errEvent.toBuilder().setRequestId(id).build())
      }
      procState.pendingSlots.remove(id)
    }
  }

  fun send(builder: ToolsHarnessRequest.Builder): PendingCall {
    val procState = ensureStarted()
    val requestId = nextRequestId.getAndIncrement()
    val req = builder.setRequestId(requestId).build()
    val slot = RequestSlot()
    procState.pendingSlots[requestId] = slot
    if (!procState.readerAlive) {
      procState.pendingSlots.remove(requestId)
      val cause = procState.fatalError ?: IOException("${impl.logPrefix} exited unexpectedly")
      resetIfSame(procState)
      throw IOException("Tools harness ${impl.logPrefix} reader already terminated before request $requestId", cause)
    }
    val bytes = req.toByteArray()
    try {
      synchronized(writeLock) { ControlFraming.writeFrame(procState.stdin, bytes) }
    } catch (t: Throwable) {
      procState.pendingSlots.remove(requestId)
      resetIfSame(procState)
      throw IOException("Failed to write request $requestId to ${impl.logPrefix}", t)
    }
    return PendingCall(requestId, slot, procState)
  }

  fun callUnary(builder: ToolsHarnessRequest.Builder, timeoutMs: Long = DEFAULT_RPC_TIMEOUT_MS): ToolsHarnessEvent {
    val pending = send(builder)
    return pending.pollNext(timeoutMs)
      ?: run {
        resetIfSame(pending.procState)
        throw TimeoutException("${impl.logPrefix} timed out after ${timeoutMs}ms waiting for request ${pending.requestId}")
      }
  }

  fun cancel(targetRequestId: Long, timeoutMs: Long = DEFAULT_RPC_TIMEOUT_MS) {
    callUnary(
      ToolsHarnessRequest.newBuilder().setCancel(ToolsCancelRequest.newBuilder().setTargetRequestId(targetRequestId)),
      timeoutMs,
    )
  }

  fun stopScreenRecord(targetRequestId: Long, timeoutMs: Long = DEFAULT_RPC_TIMEOUT_MS) {
    callUnary(
      ToolsHarnessRequest.newBuilder().setScreenRecordStop(ToolsScreenRecordStopRequest.newBuilder().setTargetRequestId(targetRequestId)),
      timeoutMs,
    )
  }

  fun reset() {
    synchronized(lifecycleLock) { stopProcessLocked() }
  }

  private fun resetIfSame(expected: ProcessState) {
    synchronized(lifecycleLock) {
      if (state === expected) {
        stopProcessLocked()
      }
    }
  }

  private fun stopProcessLocked() {
    val procState = state ?: return
    state = null
    try {
      synchronized(writeLock) {
        try {
          procState.stdin.close()
        } catch (_: IOException) {}
      }
      var interrupted = false
      try {
        if (!procState.process.waitFor(3, TimeUnit.SECONDS)) {
          procState.process.destroyForcibly()
          procState.process.waitFor(3, TimeUnit.SECONDS)
        }
      } catch (_: InterruptedException) {
        interrupted = true
        procState.process.destroyForcibly()
      } finally {
        if (procState.process.isAlive) {
          procState.process.destroyForcibly()
        }
        runCatching { procState.process.inputStream.close() }
        runCatching { procState.process.errorStream.close() }
        if (interrupted) {
          Thread.currentThread().interrupt()
        }
      }
    } finally {
      failAllPending(procState, IOException("${impl.logPrefix} was reset"))
    }
  }

  override fun close() {
    synchronized(lifecycleLock) {
      closed = true
      stopProcessLocked()
    }
  }

  inner class PendingCall internal constructor(
    val requestId: Long,
    private val slot: RequestSlot,
    internal val procState: ProcessState,
  ) {
    fun pollNext(timeoutMs: Long = DEFAULT_RPC_TIMEOUT_MS): ToolsHarnessEvent? = slot.events.poll(timeoutMs, TimeUnit.MILLISECONDS)

    fun isTerminated(): Boolean = slot.terminal.get()

    fun resetClient() {
      resetIfSame(procState)
    }
  }

  companion object {
    const val DEFAULT_RPC_TIMEOUT_MS = 30_000L

    private val sharedClients = ConcurrentHashMap<ToolsHarnessImplementation, ToolsHarnessClient>()

    fun shared(impl: ToolsHarnessImplementation): ToolsHarnessClient =
      sharedClients.computeIfAbsent(impl) { target ->
        ToolsHarnessClient(target).also { client ->
          Runtime.getRuntime().addShutdownHook(Thread({ client.close() }, "${target.logPrefix}-shutdown"))
        }
      }

    private fun resolveBinary(impl: ToolsHarnessImplementation): File {
      val envPath = System.getenv(impl.binEnvVar)
      if (!envPath.isNullOrBlank()) {
        val f = File(envPath)
        require(f.isFile) { "${impl.binEnvVar} does not exist: $envPath" }
        return f
      }
      val rlocation =
        System.getProperty(impl.rlocationProperty)
          ?: throw IllegalStateException("Missing system property -D${impl.rlocationProperty} (or ${impl.binEnvVar} env var)")
      val runfiles = Runfiles.preload().unmapped()
      val candidate = File(runfiles.rlocation(rlocation))
      if (candidate.isFile) return candidate
      val exeCandidate = File("${candidate.path}.exe")
      if (exeCandidate.isFile) return exeCandidate
      throw IllegalStateException("Could not resolve ${impl.logPrefix} binary from rlocation '$rlocation'")
    }
  }
}
