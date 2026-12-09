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

import com.android.adblib.conformance.proto.CancelRequest
import com.android.adblib.conformance.proto.HarnessEvent
import com.android.adblib.conformance.proto.HarnessRequest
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

enum class HarnessImplementation(
  val rlocationProperty: String,
  val binEnvVar: String,
  val logPrefix: String,
) {
  KOTLIN(
    rlocationProperty = "adblib.conformance.kotlin_harness.rlocation",
    binEnvVar = "ADBLIB_KOTLIN_HARNESS_BIN",
    logPrefix = "kotlin_harness",
  ),
  RUST(
    rlocationProperty = "adblib.conformance.rust_harness.rlocation",
    binEnvVar = "ADBLIB_RUST_HARNESS_BIN",
    logPrefix = "rust_harness",
  ),
}

/**
 * Thread-safe client for a persistent `kotlin_harness` or `rust_harness` subprocess communicating over length-prefixed Protobuf stdio.
 *
 * Supports concurrent multiplexed requests, streaming responses, and automatic kill/respawn if a harness crashes or times out.
 */
class HarnessClient(
  private val impl: HarnessImplementation,
  private val binaryPath: File = resolveHarnessBinary(impl),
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
    val events: BlockingQueue<HarnessEvent> = LinkedBlockingQueue()
    val terminal = AtomicBoolean(false)
  }

  fun isAlive(): Boolean {
    val current = state
    return !closed && current != null && current.process.isAlive && current.fatalError == null && current.readerAlive
  }

  private fun ensureStarted(): ProcessState {
    val current = state
    if (!closed && current != null && current.process.isAlive && current.fatalError == null && current.readerAlive) return current
    return synchronized(lifecycleLock) {
      check(!closed) { "HarnessClient(${impl.name}) is closed" }
      val existing = state
      if (existing != null && existing.process.isAlive && existing.fatalError == null && existing.readerAlive) return@synchronized existing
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

    // Drain stderr continuously so subprocess stderr buffers never deadlock on any OS.
    thread(isDaemon = true, name = "${impl.logPrefix}-stderr") {
      try {
        proc.errorStream.bufferedReader().useLines { lines ->
          lines.forEach { line -> System.err.println("[${impl.logPrefix}] $line") }
        }
      } catch (_: IOException) {
        // Process terminated.
      }
    }

    // Read multiplexed HarnessEvent frames from stdout and route by request_id.
    thread(isDaemon = true, name = "${impl.logPrefix}-stdout") {
      try {
        inStream.use { stream ->
          while (true) {
            val frame = ControlFraming.readFrame(stream) ?: break
            val event = HarnessEvent.parseFrom(frame)
            val slot = procState.pendingSlots[event.requestId] ?: continue
            val isTerminal =
              event.payloadCase == HarnessEvent.PayloadCase.OK ||
                event.payloadCase == HarnessEvent.PayloadCase.ERROR ||
                event.payloadCase == HarnessEvent.PayloadCase.STREAM_END
            if (isTerminal) {
              if (slot.terminal.compareAndSet(false, true)) {
                slot.events.put(event)
              }
              procState.pendingSlots.remove(event.requestId)
            } else {
              slot.events.put(event)
            }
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
      HarnessEvent.newBuilder()
        .setError(
          com.android.adblib.conformance.proto.HarnessError.newBuilder()
            .setKind(com.android.adblib.conformance.proto.ErrorKind.ERROR_KIND_OTHER)
            .setDebugMessage("Harness transport failure: ${cause.message}")
        )
        .build()
    for ((id, slot) in procState.pendingSlots) {
      if (slot.terminal.compareAndSet(false, true)) {
        slot.events.offer(errEvent.toBuilder().setRequestId(id).build())
      }
      procState.pendingSlots.remove(id)
    }
  }

  /** Sends a request and returns a [PendingCall] to collect unary or streaming events. */
  fun send(builder: HarnessRequest.Builder): PendingCall {
    val procState = ensureStarted()
    val requestId = nextRequestId.getAndIncrement()
    val req = builder.setRequestId(requestId).build()
    val slot = RequestSlot()
    procState.pendingSlots[requestId] = slot
    if (!procState.readerAlive) {
      procState.pendingSlots.remove(requestId)
      val cause = procState.fatalError ?: IOException("${impl.logPrefix} exited unexpectedly")
      resetIfSame(procState)
      throw IOException("Harness ${impl.logPrefix} reader already terminated before request $requestId", cause)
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

  /** Convenience helper for unary requests with a timeout. */
  fun callUnary(
    builder: HarnessRequest.Builder,
    timeoutMs: Long = DEFAULT_RPC_TIMEOUT_MS,
  ): HarnessEvent {
    val pending = send(builder)
    return pending.pollNext(timeoutMs)
      ?: run {
        resetIfSame(pending.procState)
        throw TimeoutException("${impl.logPrefix} timed out after ${timeoutMs}ms waiting for request ${pending.requestId}")
      }
  }

  /** Sends a CancelRequest targeting an in-flight request id. */
  fun cancel(targetRequestId: Long, timeoutMs: Long = DEFAULT_RPC_TIMEOUT_MS) {
    callUnary(
      HarnessRequest.newBuilder().setCancel(CancelRequest.newBuilder().setTargetRequestId(targetRequestId)),
      timeoutMs,
    )
  }

  /** Kills the underlying subprocess so the next request spawns a clean instance. */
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
    fun pollNext(timeoutMs: Long = DEFAULT_RPC_TIMEOUT_MS): HarnessEvent? {
      return slot.events.poll(timeoutMs, TimeUnit.MILLISECONDS)
    }

    fun isTerminated(): Boolean = slot.terminal.get()

    fun resetClient() {
      resetIfSame(procState)
    }
  }

  companion object {
    const val DEFAULT_RPC_TIMEOUT_MS = 30_000L

    private val sharedClients = ConcurrentHashMap<HarnessImplementation, HarnessClient>()

    fun shared(impl: HarnessImplementation): HarnessClient {
      return sharedClients.computeIfAbsent(impl) { target ->
        HarnessClient(target).also { client ->
          Runtime.getRuntime().addShutdownHook(Thread({ client.close() }, "${target.logPrefix}-shutdown"))
        }
      }
    }

    fun resolveHarnessBinary(impl: HarnessImplementation): File {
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
      val resolved =
        runfiles.rlocation(rlocation)
          ?: throw IllegalStateException("Could not resolve ${impl.logPrefix} binary from rlocation '$rlocation' (rlocation returned null)")
      val candidate = File(resolved)
      if (candidate.isFile) return candidate
      val exeCandidate = File("${candidate.path}.exe")
      if (exeCandidate.isFile) return exeCandidate
      throw IllegalStateException(
        "Could not resolve ${impl.logPrefix} binary from rlocation '$rlocation' " +
          "(checked '${candidate.path}' and '${exeCandidate.path}')"
      )
    }
  }
}
