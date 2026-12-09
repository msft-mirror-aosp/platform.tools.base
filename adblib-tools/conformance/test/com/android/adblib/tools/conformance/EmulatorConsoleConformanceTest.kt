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
package com.android.adblib.tools.conformance

import com.android.adblib.conformance.support.ServerDiffMode
import com.android.adblib.tools.conformance.proto.ToolsErrorKind
import com.android.adblib.tools.conformance.support.toolsConformanceTest
import com.android.fakeadbserver.daemon.FakeAdbDaemonClient
import com.android.fakeadbserver.daemon.proto.ControlRequest
import com.android.fakeadbserver.daemon.proto.GetEmulatorConsoleCommandsRequest
import com.android.fakeadbserver.daemon.proto.StartEmulatorConsoleRequest
import com.android.fakeadbserver.daemon.proto.StopEmulatorConsoleRequest
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Conformance tests for `adblib-tools` `EmulatorConsole` (`openEmulatorConsole`, auth handshake, command execution, AVD queries, VM status,
 * screen recording, and kill).
 */
class EmulatorConsoleConformanceTest {

  /**
   * Minimal loopback TCP server emulating an Android Emulator console for black-box wire-level conformance testing across Kotlin and Rust
   * harnesses.
   */
  private class ScriptedEmulatorServer(
    private val greeting: String,
    private val onCommand: (String) -> String? = { "OK\r\n" },
  ) : AutoCloseable {
    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    val port: Int = server.localPort
    val receivedCommands = CopyOnWriteArrayList<String>()
    val connectionClosed = CountDownLatch(1)
    @Volatile private var clientSocket: Socket? = null

    private val worker =
      thread(isDaemon = true, name = "scripted-emu-$port") {
        try {
          val sock = server.accept()
          clientSocket = sock
          val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
          val writer = OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8)
          writer.write(greeting)
          writer.flush()
          while (true) {
            val line = reader.readLine() ?: break
            receivedCommands.add(line)
            val reply = onCommand(line) ?: break
            writer.write(reply)
            writer.flush()
          }
        } catch (_: IOException) {
          // Expected when client or test closes the socket.
        } finally {
          runCatching { clientSocket?.close() }
          connectionClosed.countDown()
        }
      }

    override fun close() {
      runCatching { clientSocket?.close() }
      runCatching { server.close() }
      worker.join(3_000)
    }
  }

  private fun authPrompt(authTokenPath: String): String =
    "Android Console: Authentication required\r\n" +
      "Android Console: you can find your <auth_token> in \r\n" +
      "'$authTokenPath'\r\n" +
      "OK\r\n"

  @Test
  fun emulatorConsoleViaFakeAdbDaemon() =
    toolsConformanceTest(ServerDiffMode.ORDERED) { ctx ->
      val daemon = FakeAdbDaemonClient.shared()
      val started =
        daemon
          .call(
            ControlRequest.newBuilder()
              .setStartEmulatorConsole(
                StartEmulatorConsoleRequest.newBuilder()
                  .setAvdName("Pixel_8_API_35")
                  .setAvdPath("/home/user/.android/avd/Pixel_8_API_35.avd")
                  .setAuthRequired(false)
              )
          )
          .startEmulatorConsole
      try {
        val handle = ctx.emulatorOpen(started.port).expectOk()
        assertEquals("Pixel_8_API_35", ctx.emulatorAvdName(handle).expectOk())
        assertEquals(
          "/home/user/.android/avd/Pixel_8_API_35.avd",
          ctx.emulatorAvdPath(handle).expectOk(),
        )

        val pingRes = ctx.emulatorSendCommand(handle, "ping").expectOk()
        assertFalse(pingRes.hasError())
        assertEquals(listOf("I am alive!"), pingRes.outputLinesList)

        val helpRes = ctx.emulatorSendCommand(handle, "help").expectOk()
        assertFalse(helpRes.hasError())
        assertEquals(emptyList<String>(), helpRes.outputLinesList)

        val unknownRes = ctx.emulatorSendCommand(handle, "xyzzy").expectOk()
        assertTrue(unknownRes.hasError())
        assertEquals("unknown command", unknownRes.error)
        assertEquals(emptyList<String>(), unknownRes.outputLinesList)

        ctx.emulatorClose(handle).expectOk()

        val cmds =
          daemon
            .call(
              ControlRequest.newBuilder()
                .setGetEmulatorConsoleCommands(GetEmulatorConsoleCommandsRequest.newBuilder().setConsoleId(started.consoleId))
            )
            .stringList
            .valuesList
        assertEquals(listOf("avd name", "avd path", "ping", "help", "xyzzy"), cmds)
        ctx.recordCheckpoint("commands", cmds.joinToString("\n"))
      } finally {
        daemon.call(
          ControlRequest.newBuilder().setStopEmulatorConsole(StopEmulatorConsoleRequest.newBuilder().setConsoleId(started.consoleId))
        )
      }
    }

  @Test
  fun emulatorConsoleAuthRequiredWithoutTokenLocationFails() =
    toolsConformanceTest(ServerDiffMode.ORDERED) { ctx ->
      val daemon = FakeAdbDaemonClient.shared()
      val started =
        daemon
          .call(
            ControlRequest.newBuilder()
              .setStartEmulatorConsole(
                StartEmulatorConsoleRequest.newBuilder().setAvdName("AuthAvd").setAvdPath("/avd/auth").setAuthRequired(true)
              )
          )
          .startEmulatorConsole
      try {
        val err = ctx.emulatorOpen(started.port).expectError()
        assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_EMULATOR_CONSOLE, err.kind)
        assertTrue(
          "Unexpected errorOutput: ${err.errorOutput}",
          err.errorOutput.contains("auth token location not provided"),
        )
      } finally {
        daemon.call(
          ControlRequest.newBuilder().setStopEmulatorConsole(StopEmulatorConsoleRequest.newBuilder().setConsoleId(started.consoleId))
        )
      }
    }

  @Test
  fun emulatorConsoleIsVmStopped() =
    toolsConformanceTest(ServerDiffMode.ORDERED) { ctx ->
      var call = 0
      ScriptedEmulatorServer(
          greeting = "Hello\r\nOK\r\n",
          onCommand = { _ ->
            call += 1
            if (call == 1) "virtual device is running\r\nOK\r\n" else "virtual device is stopped\r\nOK\r\n"
          },
        )
        .use { server ->
          val handle = ctx.emulatorOpen(server.port).expectOk()
          assertFalse(ctx.emulatorIsVmStopped(handle).expectOk())
          assertTrue(ctx.emulatorIsVmStopped(handle).expectOk())
          ctx.emulatorClose(handle).expectOk()
          assertTrue(server.connectionClosed.await(5, TimeUnit.SECONDS))
          assertEquals(listOf("avd status", "avd status"), server.receivedCommands)
          ctx.recordCheckpoint("commands", server.receivedCommands.joinToString("\n"))
        }
    }

  @Test
  fun emulatorConsoleScreenRecordingAndWhitespaceValidation() =
    toolsConformanceTest(ServerDiffMode.ORDERED) { ctx ->
      ScriptedEmulatorServer(greeting = "Hello\r\nOK\r\n", onCommand = { "OK\r\n" }).use { server ->
        val handle = ctx.emulatorOpen(server.port).expectOk()

        // Path containing whitespace must fail locally before sending anything to the emulator.
        val err = ctx.emulatorStartScreenRecording(handle, "/tmp/bad path.webm").expectError()
        assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_EMULATOR_CONSOLE, err.kind)
        assertEquals("Whitespace not allowed in path string", err.errorOutput)
        assertEquals(emptyList<String>(), server.receivedCommands)

        ctx.emulatorStartScreenRecording(handle, "test.webm", listOf("--size 800x600")).expectOk()
        ctx.emulatorStopScreenRecording(handle).expectOk()
        ctx.emulatorClose(handle).expectOk()

        assertTrue(server.connectionClosed.await(5, TimeUnit.SECONDS))
        assertEquals(
          listOf("screenrecord start --size 800x600 test.webm", "screenrecord stop"),
          server.receivedCommands,
        )
        ctx.recordCheckpoint("commands", server.receivedCommands.joinToString("\n"))
      }
    }

  @Test
  fun emulatorConsoleKillToleratesSocketClose() =
    toolsConformanceTest(ServerDiffMode.ORDERED) { ctx ->
      ScriptedEmulatorServer(
          greeting = "Hello\r\nOK\r\n",
          onCommand = { cmd ->
            if (cmd == "kill") {
              null // Simulate emulator exiting and closing the socket without sending OK
            } else {
              "OK\r\n"
            }
          },
        )
        .use { server ->
          val handle = ctx.emulatorOpen(server.port).expectOk()
          ctx.emulatorKill(handle).expectOk()
          ctx.emulatorClose(handle).expectOk()
          assertTrue(server.connectionClosed.await(5, TimeUnit.SECONDS))
          assertEquals(listOf("kill"), server.receivedCommands)
          ctx.recordCheckpoint("commands", server.receivedCommands.joinToString("\n"))
        }
    }

  @Test
  fun emulatorConsoleAuthTokenSuccess() =
    toolsConformanceTest(ServerDiffMode.ORDERED) { ctx ->
      val dir = Files.createTempDirectory("adblib-tools-emu-auth-")
      ctx.registerTempValue(dir.toAbsolutePath().toString(), "AUTH_DIR")
      try {
        val tokenFile = dir.resolve(".emulator_console_auth_token")
        Files.writeString(tokenFile, "my secret token\n", StandardCharsets.UTF_8)

        ScriptedEmulatorServer(
            greeting = authPrompt(tokenFile.toAbsolutePath().toString()),
            onCommand = { cmd ->
              when (cmd) {
                "auth my secret token" -> "OK\r\n"
                "avd name" -> "AuthedAvd\r\nOK\r\n"
                else -> "KO: unexpected $cmd\r\n"
              }
            },
          )
          .use { server ->
            val handle = ctx.emulatorOpen(server.port).expectOk()
            assertEquals("AuthedAvd", ctx.emulatorAvdName(handle).expectOk())
            ctx.emulatorClose(handle).expectOk()
            assertTrue(server.connectionClosed.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("auth my secret token", "avd name"), server.receivedCommands)
            ctx.recordCheckpoint("commands", server.receivedCommands.joinToString("\n"))
          }
      } finally {
        Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
      }
    }

  @Test
  fun emulatorConsoleAuthMissingTokenFileClosesSocketAndFails() =
    toolsConformanceTest(ServerDiffMode.ORDERED) { ctx ->
      val dir = Files.createTempDirectory("adblib-tools-emu-noauth-")
      ctx.registerTempValue(dir.toAbsolutePath().toString(), "AUTH_DIR")
      try {
        val missingToken = dir.resolve("does_not_exist.txt")
        ScriptedEmulatorServer(greeting = authPrompt(missingToken.toAbsolutePath().toString())).use { server ->
          val err = ctx.emulatorOpen(server.port).expectError()
          assertEquals(ToolsErrorKind.TOOLS_ERROR_KIND_IO, err.kind)
          assertTrue(
            "Emulator console socket must be closed when auth token file is missing",
            server.connectionClosed.await(5, TimeUnit.SECONDS),
          )
        }
      } finally {
        Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
      }
    }
}
