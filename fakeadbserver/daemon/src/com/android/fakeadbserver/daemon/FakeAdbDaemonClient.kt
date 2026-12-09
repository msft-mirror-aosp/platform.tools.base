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
package com.android.fakeadbserver.daemon

import com.android.fakeadbserver.daemon.proto.ControlRequest
import com.android.fakeadbserver.daemon.proto.ControlResponse
import com.android.fakeadbserver.daemon.proto.OkResponse
import com.google.devtools.build.runfiles.Runfiles
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe JVM client for `fakeadbserver_daemon`.
 *
 * Keeps a single daemon subprocess alive across tests (amortizing JVM startup) while each test creates and destroys isolated
 * `FakeAdbServer` / `FakeEmulatorConsole` instances via RPCs.
 */
class FakeAdbDaemonClient(private val daemonExecutable: File = resolveDaemonExecutable()) : AutoCloseable {

  private val lock = Any()
  private val nextRequestId = AtomicLong(1)

  private var process: Process? = null
  private var stdin: BufferedOutputStream? = null
  private var stdout: BufferedInputStream? = null
  private var stderrThread: Thread? = null

  private fun ensureStarted() {
    val existing = process
    if (existing != null && existing.isAlive) {
      return
    }
    killProcessLocked()
    val pb = ProcessBuilder(daemonExecutable.absolutePath)
    // Forward daemon diagnostics to stderr on a background pump thread so stderr buffer never fills.
    val p = pb.start()
    process = p
    stdin = BufferedOutputStream(p.outputStream)
    stdout = BufferedInputStream(p.inputStream)
    stderrThread =
      Thread(
          {
            runCatching {
              p.errorStream.bufferedReader().useLines { lines ->
                lines.forEach { System.err.println("[fakeadbserver_daemon] $it") }
              }
            }
          },
          "fakeadbserver-daemon-stderr",
        )
        .apply {
          isDaemon = true
          start()
        }
  }

  /** Sends a unary [ControlRequest] and returns its [OkResponse], throwing on RPC or I/O errors. */
  fun call(requestBuilder: ControlRequest.Builder): OkResponse {
    val requestId = nextRequestId.getAndIncrement()
    val request = requestBuilder.setRequestId(requestId).build()
    val response =
      synchronized(lock) {
        ensureStarted()
        try {
          ControlFraming.writeFrame(stdin!!, request.toByteArray())
          val frame = ControlFraming.readFrame(stdout!!) ?: throw IOException("fakeadbserver_daemon exited unexpectedly")
          val parsed = ControlResponse.parseFrom(frame)
          if (parsed.requestId != requestId) {
            throw IOException("Mismatched request_id from fakeadbserver_daemon: expected $requestId, got ${parsed.requestId}")
          }
          if (parsed.payloadCase == ControlResponse.PayloadCase.PAYLOAD_NOT_SET) {
            throw IOException("Empty response payload from fakeadbserver_daemon")
          }
          parsed
        } catch (t: Throwable) {
          killProcessLocked()
          throw t
        }
      }
    return when (response.payloadCase) {
      ControlResponse.PayloadCase.OK -> response.ok
      ControlResponse.PayloadCase.ERROR -> throw FakeAdbDaemonException(response.error.message, response.error.stackTrace)
      else -> throw IOException("Empty response payload from fakeadbserver_daemon")
    }
  }

  private fun killProcessLocked() {
    val p = process
    try {
      runCatching { stdin?.close() }
      runCatching { stdout?.close() }
      if (p != null) {
        var interrupted = false
        try {
          if (!p.waitFor(2, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            p.waitFor(2, TimeUnit.SECONDS)
          }
        } catch (_: InterruptedException) {
          interrupted = true
          p.destroyForcibly()
        } finally {
          if (p.isAlive) {
            p.destroyForcibly()
          }
          if (interrupted) {
            Thread.currentThread().interrupt()
          }
        }
      }
    } finally {
      process = null
      stdin = null
      stdout = null
      stderrThread = null
    }
  }

  override fun close() {
    synchronized(lock) { killProcessLocked() }
  }

  companion object {
    const val DAEMON_RLOCATION_PROP = "fakeadbserver.daemon.rlocation"
    const val DAEMON_BIN_ENV = "FAKE_ADB_DAEMON_BIN"
    private const val DEFAULT_RLOCATION = "_main/tools/base/fakeadbserver/daemon/fakeadbserver_daemon"

    private val sharedLock = Any()
    private var sharedInstance: FakeAdbDaemonClient? = null

    /** Returns a process-wide shared daemon client with a JVM shutdown hook for clean teardown. */
    fun shared(): FakeAdbDaemonClient =
      synchronized(sharedLock) {
        sharedInstance
          ?: FakeAdbDaemonClient().also { client ->
            sharedInstance = client
            Runtime.getRuntime().addShutdownHook(Thread({ runCatching { client.close() } }, "fakeadb-daemon-shutdown"))
          }
      }

    fun resolveDaemonExecutable(): File {
      val envOverride = System.getenv(DAEMON_BIN_ENV)
      if (!envOverride.isNullOrBlank()) {
        val file = File(envOverride)
        require(file.exists()) { "$DAEMON_BIN_ENV does not exist: $envOverride" }
        return file
      }
      val rlocation = System.getProperty(DAEMON_RLOCATION_PROP, DEFAULT_RLOCATION)
      val runfiles = Runfiles.preload().unmapped()
      val resolved = runfiles.rlocation(rlocation)
      if (resolved != null) {
        val candidate = File(resolved)
        if (candidate.exists()) return candidate
        val exeCandidate = File("$resolved.exe")
        if (exeCandidate.exists()) return exeCandidate
      }
      throw IllegalStateException(
        "Could not locate fakeadbserver_daemon via rlocation '$rlocation' (resolved='$resolved'). " +
          "Ensure //tools/base/fakeadbserver/daemon:fakeadbserver_daemon is in Bazel `data`."
      )
    }
  }
}

class FakeAdbDaemonException(message: String, val remoteStackTrace: String) :
  RuntimeException("$message\n--- fakeadbserver_daemon stack trace ---\n$remoteStackTrace")
