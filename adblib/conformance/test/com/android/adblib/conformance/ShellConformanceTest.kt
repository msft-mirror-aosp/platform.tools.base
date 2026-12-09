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
package com.android.adblib.conformance

import com.android.adblib.conformance.proto.AbbProtocolChoice
import com.android.adblib.conformance.proto.ErrorKind
import com.android.adblib.conformance.proto.ShellLineEvent
import com.android.adblib.conformance.proto.ShellOptions
import com.android.adblib.conformance.proto.ShellProtocolChoice
import com.android.adblib.conformance.proto.ShellTerminalType
import com.android.adblib.conformance.support.Selectors
import com.android.adblib.conformance.support.ServerDiffMode
import com.android.adblib.conformance.support.StreamNext
import com.android.adblib.conformance.support.conformanceTest
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dual-binary conformance tests for `AdbDeviceServices` shell, exec, rawExec, shellV2, shellCommand, abb, abbExec, and abbCommand (ported
 * from `AdbDeviceServicesTest.kt`).
 */
class ShellConformanceTest {

  private fun expectedGetprop(sdk: Int = 30): String =
    """
    # This is some build info
    # This is more build info

    [ro.build.version.release]: [model]
    [ro.build.version.sdk]: [$sdk]
    [ro.product.cpu.abi]: [x86_64]
    [ro.product.manufacturer]: [test1]
    [ro.product.model]: [test2]
    [ro.serialno]: [1234]

    """
      .trimIndent()

  // --- Low-level shell / exec / rawExec / shellV2 ---

  @Test
  fun shellBasic() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val bytes = ctx.deviceShell(Selectors.serial("1234"), "getprop").expectOk()
    assertEquals(expectedGetprop(30), bytes.toString(StandardCharsets.UTF_8))
  }

  @Test
  fun shellAllowsNonAscii() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val bytes = ctx.deviceShell(Selectors.serial("1234"), "echo sh -c 'test -e Аудиокнига'").expectOk()
    assertEquals("sh -c 'test -e Аудиокнига'\n", bytes.toString(StandardCharsets.UTF_8))
  }

  @Test
  fun shellCanStripCrLf() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 23)
    val bytes = ctx.deviceShell(Selectors.serial("1234"), "getprop", stripCrLf = true).expectOk()
    assertEquals(expectedGetprop(23), bytes.toString(StandardCharsets.UTF_8))
  }

  @Test
  fun shellCanKeepCrLf() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 23)
    val bytes = ctx.deviceShell(Selectors.serial("1234"), "getprop", stripCrLf = false).expectOk()
    assertEquals(
      expectedGetprop(23).replace("\n", "\r\n"),
      bytes.toString(StandardCharsets.UTF_8),
    )
  }

  @Test
  fun shellWithArguments() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val bytes = ctx.deviceShell(Selectors.serial("1234"), "cmd package install-create").expectOk()
    assertEquals("Success: created install session [1234]", bytes.toString(StandardCharsets.UTF_8))
  }

  @Test
  fun shellWithTimeout() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val err = ctx.deviceShell(Selectors.serial("1234"), "write-no-stop", commandTimeoutMs = 100).expectError()
    assertEquals(ErrorKind.ERROR_KIND_TIMEOUT, err.kind)
  }

  @Test
  fun shellWithNoShutdownOutputTimesOut() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val err =
      ctx
        .deviceShell(
          Selectors.serial("1234"),
          "cat",
          stdin = "foo".toByteArray(StandardCharsets.UTF_8),
          commandTimeoutMs = 500,
          shutdownOutput = false,
        )
        .expectError()
    assertEquals(ErrorKind.ERROR_KIND_TIMEOUT, err.kind)
  }

  @Test
  fun execBasic() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val bytes = ctx.deviceExec(Selectors.serial("1234"), "getprop").expectOk()
    assertEquals(expectedGetprop(30), bytes.toString(StandardCharsets.UTF_8))
  }

  @Test
  fun rawExecBasic() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val bytes = ctx.deviceRawExec(Selectors.serial("1234"), "getprop").expectOk()
    assertEquals(expectedGetprop(30), bytes.toString(StandardCharsets.UTF_8))
  }

  @Test
  fun shellV2Basic() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val out = ctx.deviceShellV2(Selectors.serial("1234"), "getprop").expectOk()
    assertEquals(expectedGetprop(30), out.stdout.toStringUtf8())
    assertEquals("", out.stderr.toStringUtf8())
    assertEquals(0, out.exitCode)
  }

  @Test
  fun shellV2SplitsStdoutStderrAndExitCode() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val input =
      """
      stdout: This is some text with
      stdout: split in multiple lines
      stderr: and containing non-ascii
      stdout: characters such as
      stderr: - ඒ (SINHALA LETTER EEYANNA (U+0D92))
      stdout: - ⿉ (KANGXI RADICAL MILLET (U+2FC9))
      exit: 10
      """
        .trimIndent()

    val out =
      ctx
        .deviceShellV2(
          Selectors.serial("1234"),
          "shell-protocol-echo",
          stdin = input.toByteArray(StandardCharsets.UTF_8),
        )
        .expectOk()

    val expectedStdout =
      """
      This is some text with
      split in multiple lines
      characters such as
      - ⿉ (KANGXI RADICAL MILLET (U+2FC9))

      """
        .trimIndent()
    val expectedStderr =
      """
      and containing non-ascii
      - ඒ (SINHALA LETTER EEYANNA (U+0D92))

      """
        .trimIndent()
    assertEquals(expectedStdout, out.stdout.toStringUtf8())
    assertEquals(expectedStderr, out.stderr.toStringUtf8())
    assertEquals(10, out.exitCode)
  }

  // --- ShellCommand builder ---

  @Test
  fun shellCommandToText() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val res = ctx.deviceShellCommand(Selectors.serial("1234"), "getprop --foreground").expectOk()
      assertEquals(ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL_V2, res.selectedProtocol)
      assertEquals(expectedGetprop(30), res.stdout.toStringUtf8())
      assertEquals("", res.stderr.toStringUtf8())
      assertEquals(0, res.exitCode)
    }

  @Test
  fun shellCommandToLinesWithSmallBuffer() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val res =
        ctx
          .deviceShellCommand(
            Selectors.serial("1234"),
            "getprop --foreground",
            bufferSize = 10,
            collectLines = true,
          )
          .expectOk()
      val stdoutLines = res.linesList.filter { it.kindCase == ShellLineEvent.KindCase.STDOUT_LINE }.map { it.stdoutLine }
      assertEquals(expectedGetprop(30).lines(), stdoutLines)
    }

  @Test
  fun shellCommandV2AsLinesSplitsStdoutStderrExitCode() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val input =
        """
        stdout: line1
        stderr: err1
        stdout: line2
        stderr: err2
        exit: 7
        """
          .trimIndent()
      val res =
        ctx
          .deviceShellCommand(
            Selectors.serial("1234"),
            "shell-protocol-echo",
            stdin = input.toByteArray(StandardCharsets.UTF_8),
            collectLines = true,
          )
          .expectOk()
      val stdoutLines = res.linesList.filter { it.kindCase == ShellLineEvent.KindCase.STDOUT_LINE }.map { it.stdoutLine }
      val stderrLines = res.linesList.filter { it.kindCase == ShellLineEvent.KindCase.STDERR_LINE }.map { it.stderrLine }
      val exitCodes = res.linesList.filter { it.kindCase == ShellLineEvent.KindCase.EXIT_CODE }.map { it.exitCode }
      assertEquals(listOf("line1", "line2", ""), stdoutLines)
      assertEquals(listOf("err1", "err2", ""), stderrLines)
      assertEquals(listOf(7), exitCodes)
    }

  @Test
  fun shellCommandWithStdinUnicode() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val input =
        """
        This is some text with
        split in multiple lines
        and containing non-ascii
        - ඒ (SINHALA LETTER EEYANNA (U+0D92))
        - ⿉ (KANGXI RADICAL MILLET (U+2FC9))

        """
          .trimIndent()
      val res =
        ctx
          .deviceShellCommand(
            Selectors.serial("1234"),
            "cat",
            stdin = input.toByteArray(StandardCharsets.UTF_8),
          )
          .expectOk()
      assertEquals(input, res.stdout.toStringUtf8())
      assertEquals("", res.stderr.toStringUtf8())
      assertEquals(0, res.exitCode)
    }

  @Test
  fun shellCommandWithLargeStdinOver1MbFullDuplex() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      // Full-duplex >1MB stdin echoed back over shell_v2 catches single-threaded TCP deadlocks.
      // Periodic newlines ensure FakeAdbServer's cat streams stdout concurrently while stdin is written.
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val payload = ByteArray(1_200_000) { i -> if (i % 1024 == 1023) '\n'.code.toByte() else ((i % 95) + 32).toByte() }
      val res = ctx.deviceShellCommand(Selectors.serial("1234"), "cat", stdin = payload).expectOk()
      assertArrayEquals(payload, res.stdout.toByteArray())
      assertEquals("", res.stderr.toStringUtf8())
      assertEquals(0, res.exitCode)
    }

  @Test
  fun shellCommandWithLargeInputAndSmallBuffer() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val input = "line with unicode ඒ ⿉\n".repeat(150)
      val res =
        ctx
          .deviceShellCommand(
            Selectors.serial("1234"),
            "cat",
            stdin = input.toByteArray(StandardCharsets.UTF_8),
            bufferSize = 15,
          )
          .expectOk()
      assertEquals(input, res.stdout.toStringUtf8())
      assertEquals(0, res.exitCode)
    }

  @Test
  fun shellCommandUsesLegacyExecIfSupported() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 21)
      val res = ctx.deviceShellCommand(Selectors.serial("1234"), "getprop --foreground", allowLegacyExec = true).expectOk()
      assertEquals(ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_EXEC, res.selectedProtocol)
    }

  @Test
  fun shellCommandLegacyExecDefaultsToFalse() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 21)
      val res = ctx.deviceShellCommand(Selectors.serial("1234"), "getprop --foreground").expectOk()
      assertEquals(ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL, res.selectedProtocol)
    }

  @Test
  fun shellCommandUsesLegacyShellOnApi19() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 19)
      val res = ctx.deviceShellCommand(Selectors.serial("1234"), "getprop --foreground").expectOk()
      assertEquals(ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL, res.selectedProtocol)
      assertEquals(expectedGetprop(19), res.stdout.toStringUtf8())
    }

  @Test
  fun shellCommandAllowsCrLfOnOldDevicesWhenDisabled() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 19)
      val res =
        ctx
          .deviceShellCommand(
            Selectors.serial("1234"),
            "getprop --foreground",
            allowStripCrLfForLegacyShell = false,
          )
          .expectOk()
      assertEquals(expectedGetprop(19).replace("\n", "\r\n"), res.stdout.toStringUtf8())
    }

  @Test
  fun shellCommandThrowsIfLegacyShellDisallowedOnOldDevice() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 19)
      val err = ctx.deviceShellCommand(Selectors.serial("1234"), "getprop --foreground", allowLegacyShell = false).expectError()
      assertEquals(ErrorKind.ERROR_KIND_INVALID_ARGUMENT, err.kind)
    }

  @Test
  fun shellCommandForceProtocols() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val v2 =
        ctx
          .deviceShellCommand(
            Selectors.serial("1234"),
            "getprop --foreground",
            forceProtocol = ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL_V2,
          )
          .expectOk()
      assertEquals(ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL_V2, v2.selectedProtocol)

      val exec =
        ctx
          .deviceShellCommand(
            Selectors.serial("1234"),
            "getprop --foreground",
            forceProtocol = ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_EXEC,
          )
          .expectOk()
      assertEquals(ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_EXEC, exec.selectedProtocol)

      val legacy =
        ctx
          .deviceShellCommand(
            Selectors.serial("1234"),
            "getprop --foreground",
            forceProtocol = ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL,
          )
          .expectOk()
      assertEquals(ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL, legacy.selectedProtocol)
    }

  @Test
  fun shellCommandForceShellV2ThrowsWhenUnsupported() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 21)
      val err =
        ctx
          .deviceShellCommand(
            Selectors.serial("1234"),
            "getprop --foreground",
            forceProtocol = ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL_V2,
          )
          .expectError()
      assertEquals(ErrorKind.ERROR_KIND_INVALID_ARGUMENT, err.kind)
    }

  @Test
  fun shellCommandForceLegacyExecThrowsWhenUnsupported() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 19)
      val err =
        ctx
          .deviceShellCommand(
            Selectors.serial("1234"),
            "getprop --foreground",
            forceProtocol = ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_EXEC,
          )
          .expectError()
      assertEquals(ErrorKind.ERROR_KIND_INVALID_ARGUMENT, err.kind)
    }

  @Test
  fun shellCommandWithOutputTimeoutUsesLegacyProtocols() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "dev21", sdkMajor = 21)
      val exec =
        ctx
          .deviceShellCommand(
            Selectors.serial("dev21"),
            "getprop --foreground",
            allowLegacyExec = true,
            commandOutputTimeoutMs = 2_000,
          )
          .expectOk()
      assertEquals(ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_EXEC, exec.selectedProtocol)

      ctx.fakeAdb.connectDevice(serial = "dev19", sdkMajor = 19)
      val legacy =
        ctx
          .deviceShellCommand(
            Selectors.serial("dev19"),
            "getprop --foreground",
            commandOutputTimeoutMs = 2_000,
          )
          .expectOk()
      assertEquals(ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL, legacy.selectedProtocol)
    }

  @Test
  fun shellTerminalSessionBasic() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val stdin = "ping\rcat unknown_file\rgetprop\recho hello\r"
      val res =
        ctx
          .deviceShellCommand(
            Selectors.serial("1234"),
            command = "",
            stdin = stdin.toByteArray(StandardCharsets.UTF_8),
            shellOptions =
              ShellOptions.newBuilder().setTerminalType(ShellTerminalType.SHELL_TERMINAL_TYPE_PTY).setTermEnv("xterm-256color").build(),
          )
          .expectOk()
      assertTrue(res.stdout.toStringUtf8().contains("pong"))
      assertTrue(res.stdout.toStringUtf8().contains("hello"))
      assertEquals("No such file or directory\n", res.stderr.toStringUtf8())
      assertEquals(0, res.exitCode)
    }

  @Test
  fun shellStreamMidStreamCancel() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val stream =
        ctx.startDeviceShellStream(
          Selectors.serial("1234"),
          "write-no-stop",
          forceProtocol = ShellProtocolChoice.SHELL_PROTOCOL_CHOICE_SHELL,
        )
      val firstLine = stream.awaitUntil { it.kindCase == ShellLineEvent.KindCase.STDOUT_LINE }
      assertTrue(firstLine.stdoutLine.isNotEmpty())
      stream.cancel()
      val terminal = stream.awaitTerminal()
      assertTrue(
        "Expected Cancelled error after stream cancel, got $terminal",
        terminal is StreamNext.Err && terminal.error.kind == ErrorKind.ERROR_KIND_CANCELLED,
      )
    }

  // --- ABB & ABB_EXEC ---

  @Test
  fun abbExecBasic() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val bytes = ctx.deviceAbbExec(Selectors.serial("1234"), listOf("package", "path", "com.foo.bar.app")).expectOk()
    assertEquals("/data/app/com.foo.bar.app/base.apk", bytes.toString(StandardCharsets.UTF_8))
  }

  @Test
  fun abbBasic() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val out = ctx.deviceAbb(Selectors.serial("1234"), listOf("package", "path", "com.foo.bar.app")).expectOk()
    assertEquals("/data/app/com.foo.bar.app/base.apk", out.stdout.toStringUtf8())
    assertEquals("", out.stderr.toStringUtf8())
    assertEquals(0, out.exitCode)
  }

  @Test
  fun abbProvidesStderrAndExitCode() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val out = ctx.deviceAbb(Selectors.serial("1234"), listOf("invalid_service_name")).expectOk()
    assertEquals("", out.stdout.toStringUtf8())
    assertEquals("Error: Service 'invalid_service_name' is not supported", out.stderr.toStringUtf8())
    assertEquals(5, out.exitCode)
  }

  @Test
  fun abbWith1MbStdin() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val dataToSend = ByteArray(1_000_000) { i -> (i and 0xff).toByte() }
    val createOut = ctx.deviceAbb(Selectors.serial("1234"), listOf("package", "install-create")).expectOk()
    val sessionId = extractSessionId(createOut.stdout.toStringUtf8())

    val writeOut =
      ctx
        .deviceAbb(
          Selectors.serial("1234"),
          listOf("package", "install-write", "-S", dataToSend.size.toString(), sessionId, "-"),
          stdin = dataToSend,
        )
        .expectOk()
    assertEquals("Success: streamed ${dataToSend.size} bytes\n", writeOut.stdout.toStringUtf8())
    assertEquals("", writeOut.stderr.toStringUtf8())
    assertEquals(0, writeOut.exitCode)
  }

  @Test
  fun abbCommandThrowsWhenUnsupported() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 19)
      val err = ctx.deviceAbbCommand(Selectors.serial("1234"), listOf("package", "path", "com.foo.bar.app")).expectError()
      assertEquals(ErrorKind.ERROR_KIND_INVALID_ARGUMENT, err.kind)
    }

  @Test
  fun abbCommandWith1MbStdin() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val dataToSend = ByteArray(1_000_000) { i -> (i and 0xff).toByte() }
      val createOut = ctx.deviceAbbCommand(Selectors.serial("1234"), listOf("package", "install-create")).expectOk()
      val sessionId = extractSessionId(createOut.stdout.toStringUtf8())

      val writeOut =
        ctx
          .deviceAbbCommand(
            Selectors.serial("1234"),
            listOf("package", "install-write", "-S", dataToSend.size.toString(), sessionId, "-"),
            stdin = dataToSend,
          )
          .expectOk()
      assertEquals("Success: streamed ${dataToSend.size} bytes\n", writeOut.stdout.toStringUtf8())
      assertEquals("", writeOut.stderr.toStringUtf8())
      assertEquals(0, writeOut.exitCode)
    }

  @Test
  fun abbCommandDetectsInactiveTimeout() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val dev = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      // Delay must be smaller than the 10s default session socket timeout (FeaturesCommandHandler
      // also sleeps delayStdout), yet comfortably larger than commandOutputTimeoutMs.
      dev.setDelayStdout(2_000)
      val err =
        ctx
          .deviceAbbCommand(
            Selectors.serial("1234"),
            listOf("package", "-l"),
            forceProtocol = AbbProtocolChoice.ABB_PROTOCOL_CHOICE_ABB,
            commandOutputTimeoutMs = 200,
            legacyCollector = true,
          )
          .expectError()
      assertEquals(ErrorKind.ERROR_KIND_TIMEOUT, err.kind)
    }

  @Test
  fun abbExecCommandDetectsInactiveTimeout() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val dev = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      dev.setDelayStdout(2_000)
      val err =
        ctx
          .deviceAbbCommand(
            Selectors.serial("1234"),
            listOf("package", "-l"),
            forceProtocol = AbbProtocolChoice.ABB_PROTOCOL_CHOICE_ABB_EXEC,
            commandOutputTimeoutMs = 200,
            legacyCollector = true,
          )
          .expectError()
      assertEquals(ErrorKind.ERROR_KIND_TIMEOUT, err.kind)
    }

  @Test
  fun abbAndAbbExecSucceedWithinOutputTimeout() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val dev = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      dev.setDelayStdout(10)
      val abbOut =
        ctx
          .deviceAbbCommand(
            Selectors.serial("1234"),
            listOf("package", "-l"),
            forceProtocol = AbbProtocolChoice.ABB_PROTOCOL_CHOICE_ABB,
            commandOutputTimeoutMs = 2_000,
            legacyCollector = true,
          )
          .expectOk()
      assertEquals("package:one\npackage:two\npackage:three\n", abbOut.stdout.toStringUtf8())

      val abbExecOut =
        ctx
          .deviceAbbCommand(
            Selectors.serial("1234"),
            listOf("package", "-l"),
            forceProtocol = AbbProtocolChoice.ABB_PROTOCOL_CHOICE_ABB_EXEC,
            commandOutputTimeoutMs = 2_000,
            legacyCollector = true,
          )
          .expectOk()
      assertEquals("package:one\npackage:two\npackage:three\n", abbExecOut.stdout.toStringUtf8())
    }

  private fun extractSessionId(output: String): String {
    val matcher = SESSION_PATTERN.matcher(output.trim())
    require(matcher.matches()) { "Unexpected session ID message: '$output'" }
    return matcher.group(1)
  }

  companion object {
    private val SESSION_PATTERN = Pattern.compile("""Success: .*\[(\d*)].*""")
  }
}
