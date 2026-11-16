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
package com.android.backup

import com.android.adblib.ShellCommandOutputElement
import com.android.adblib.ShellCommandOutputElement.ExitCode
import com.android.adblib.ShellCommandOutputElement.StderrLine
import com.android.adblib.ShellCommandOutputElement.StdoutLine
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Tests for [AdbServicesImpl] */
class AdbServicesImplTest {

  @Test
  fun collectUntil_lastLine(): Unit = runTest {
    var exited = false
    val command = flow {
      emit(StdoutLine("Initializing transports: {transport}"))
      emit(StderrLine("warning"))
      emit(StdoutLine("Initialization result: 0"))
      emit(StdoutLine("more output"))
      delay(1.seconds)
      exited = true
      emit(ExitCode(1))
    }

    val output = command.collectUntil("Initialization result: -?\\d+".toRegex(), Duration.ZERO)

    assertThat(output.stdout).isEqualTo("Initializing transports: {transport}\nInitialization result: 0")
    assertThat(output.stderr).isEqualTo("warning")
    assertThat(output.exitCode).isEqualTo(0)
    assertThat(exited).isFalse()
  }

  @Test
  fun collectUntil_lastLine_settleTime(): Unit = runTest {
    val command = flow {
      emit(StdoutLine("restoreFinished: 0"))
      emit(StdoutLine("done"))
      delay(90.milliseconds)
      emit(StdoutLine("=> Event{1}"))
      delay(90.milliseconds)
      emit(StderrLine("warning"))
      delay(90.milliseconds)
      emit(StdoutLine("=> Event{2}"))
      delay(110.milliseconds)
      emit(StdoutLine("=> Event{3}"))
      delay(1.seconds)
      emit(ExitCode(1))
    }

    val output = command.collectUntil("done".toRegex(), 100.milliseconds)

    assertThat(output.stdout).isEqualTo("restoreFinished: 0\ndone\n=> Event{1}\n=> Event{2}")
    assertThat(output.stderr).isEqualTo("warning")
    assertThat(output.exitCode).isEqualTo(0)
  }

  @Test
  fun collectUntil_noLastLine(): Unit = runTest {
    val command = flow {
      // Has the last line in it, but is not the last line
      emit(StdoutLine("Scheduling restore: done"))
      delay(10.seconds)
      emit(StderrLine("Error: Could not access the Backup Manager.  Is the system running?"))
      // What ends the output of a command whose last lines end with a newline
      emit(StdoutLine(""))
      emit(StderrLine(""))
      emit(ExitCode(1))
    }

    val output = command.collectUntil("done".toRegex(), 100.milliseconds)

    assertThat(output.stdout).isEqualTo("Scheduling restore: done\n")
    assertThat(output.stderr).isEqualTo("Error: Could not access the Backup Manager.  Is the system running?\n")
    assertThat(output.exitCode).isEqualTo(1)
  }

  @Test
  fun collectUntil_commandFails(): Unit = runTest {
    val command =
      flow<ShellCommandOutputElement> {
        emit(StdoutLine("output"))
        throw IOException("Fake failure")
      }

    val result = runCatching { command.collectUntil("done".toRegex(), 100.milliseconds) }

    assertThat(result.exceptionOrNull()).isInstanceOf(IOException::class.java)
    assertThat(result.exceptionOrNull()).hasMessageThat().isEqualTo("Fake failure")
  }

  @Test
  fun collectUntil_commandCancelled(): Unit = runTest {
    val command =
      flow<ShellCommandOutputElement> {
        emit(StdoutLine("output"))
        throw CancellationException("Fake cancellation")
      }

    val result = runCatching { command.collectUntil("done".toRegex(), 100.milliseconds) }

    assertThat(result.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
  }

  @Test
  fun contentCommand_systemUser() {
    assertThat(contentCommand("read", "content://authority/file", "0")).isEqualTo("content read --user 0 --uri content://authority/file")
    assertThat(contentCommand("write", "content://authority/file", "0")).isEqualTo("content write --user 0 --uri content://authority/file")
  }

  @Test
  fun contentCommand_nonSystemUser() {
    assertThat(contentCommand("read", "content://authority/file", "10")).isEqualTo("content read --user 10 --uri content://authority/file")
    assertThat(contentCommand("write", "content://authority/file", "10"))
      .isEqualTo("content write --user 10 --uri content://authority/file")
  }
}
