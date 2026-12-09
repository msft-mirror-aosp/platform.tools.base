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

package com.android.tools.ui.inspector.client

import com.android.tools.ui.inspector.common.FramingProtocol
import com.android.tools.ui.inspector.protocol.UiInspectorProtocol
import com.android.tools.ui.inspector.protocol.UiInspectorProtocol.AgentMessage
import com.android.tools.ui.inspector.protocol.UiInspectorProtocol.Command
import com.android.tools.ui.inspector.protocol.UiInspectorProtocol.InspectorMessageResponse
import com.android.tools.ui.inspector.protocol.UiInspectorProtocol.Response
import com.android.tools.ui.inspector.protocol.UiInspectorProtocol.ShutdownCommand
import com.google.common.truth.Truth.assertThat
import com.google.protobuf.ByteString
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Test

/**
 * Tests that send a command on the test dispatcher and wait for its response use runBlocking. Under runTest, the response timeout would run
 * on the virtual clock, which jumps ahead while a test waits for real socket I/O, and fire at once.
 */
class CommandSenderTest {

  private val executor = Executors.newSingleThreadExecutor()
  private val dispatcher = executor.asCoroutineDispatcher()

  @After
  fun tearDown() {
    executor.shutdown()
  }

  @Test
  fun testConnect_enablesTcpNoDelay() = runTest {
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort
    val connectionAccepted = CompletableDeferred<Unit>()

    coroutineScope {
      val serverTask =
        async(dispatcher) {
          try {
            serverSocket.accept().use { clientSocket ->
              connectionAccepted.complete(Unit)
              // Keep the connection open until the client closes so readerJob does not close the socket before the assertion.
              clientSocket.getInputStream().read()
            }
          } catch (e: Exception) {
            connectionAccepted.completeExceptionally(e)
          }
        }

      try {
        CommandSender.connect("127.0.0.1", port, this).use { sender ->
          connectionAccepted.await()
          assertThat(sender.tcpNoDelay).isTrue()
        }
        serverTask.await()
      } finally {
        serverSocket.close()
      }
    }
  }

  @Test
  fun testSendMessage(): Unit = runBlocking {
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort

    coroutineScope {
      val serverTask =
        async(dispatcher) {
          try {
            serverSocket.accept().use { clientSocket ->
              val input = clientSocket.getInputStream()
              val output = clientSocket.getOutputStream()

              val requestBytes = FramingProtocol.readMessage(input)
              val request = Command.parseFrom(requestBytes)

              val response = Response.newBuilder().setCommandId(request.commandId).setStatus(Response.Status.SUCCESS).build()
              val agentMessage = AgentMessage.newBuilder().setResponse(response).build()

              FramingProtocol.writeMessage(output, agentMessage.toByteArray())
            }
          } catch (e: Exception) {
            // Silence socket exceptions during close/cancellation
          }
        }

      try {
        CommandSender.connect("127.0.0.1", port, this).use { sender ->
          val command = Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build()
          val response = sender.sendMessage(command)

          assertThat(response.status).isEqualTo(Response.Status.SUCCESS)
          assertThat(response.commandId).isEqualTo(1) // First command should have ID 1
        }

        serverTask.await()
      } finally {
        serverSocket.close()
      }
    }
  }

  @Test
  fun testSendMessage_Concurrent(): Unit = runBlocking {
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort

    coroutineScope {
      val serverTask =
        async(dispatcher) {
          try {
            serverSocket.accept().use { clientSocket ->
              val input = clientSocket.getInputStream()
              val output = clientSocket.getOutputStream()

              // Read 3 requests
              val req1 = Command.parseFrom(FramingProtocol.readMessage(input))
              val req2 = Command.parseFrom(FramingProtocol.readMessage(input))
              val req3 = Command.parseFrom(FramingProtocol.readMessage(input))

              // Respond in reverse order: 3, 2, 1
              val resp3 = Response.newBuilder().setCommandId(req3.commandId).setStatus(Response.Status.SUCCESS).build()
              val resp2 = Response.newBuilder().setCommandId(req2.commandId).setStatus(Response.Status.SUCCESS).build()
              val resp1 = Response.newBuilder().setCommandId(req1.commandId).setStatus(Response.Status.SUCCESS).build()

              FramingProtocol.writeMessage(output, AgentMessage.newBuilder().setResponse(resp3).build().toByteArray())
              FramingProtocol.writeMessage(output, AgentMessage.newBuilder().setResponse(resp2).build().toByteArray())
              FramingProtocol.writeMessage(output, AgentMessage.newBuilder().setResponse(resp1).build().toByteArray())
            }
          } catch (e: Exception) {
            // Silence socket exceptions during close/cancellation
          }
        }

      try {
        CommandSender.connect("127.0.0.1", port, this).use { sender ->
          val cmd = Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build()

          val deferred1 = async { sender.sendMessage(cmd) }
          val deferred2 = async { sender.sendMessage(cmd) }
          val deferred3 = async { sender.sendMessage(cmd) }

          val r1 = deferred1.await()
          val r2 = deferred2.await()
          val r3 = deferred3.await()

          assertThat(r1.commandId).isEqualTo(1)
          assertThat(r2.commandId).isEqualTo(2)
          assertThat(r3.commandId).isEqualTo(3)
        }
        serverTask.await()
      } finally {
        serverSocket.close()
      }
    }
  }

  @Test
  fun testEvents(): Unit = runBlocking {
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort

    coroutineScope {
      val serverTask =
        async(dispatcher) {
          try {
            serverSocket.accept().use { clientSocket ->
              val input = clientSocket.getInputStream()
              val output = clientSocket.getOutputStream()

              val req = Command.parseFrom(FramingProtocol.readMessage(input))

              // Send an event first
              val inspectorEvent =
                UiInspectorProtocol.InspectorMessageEvent.newBuilder()
                  .setInspectorId("test-inspector")
                  .setPayload(ByteString.copyFromUtf8("event-payload"))
                  .build()
              val event = UiInspectorProtocol.Event.newBuilder().setInspectorMessage(inspectorEvent).build()
              FramingProtocol.writeMessage(output, AgentMessage.newBuilder().setEvent(event).build().toByteArray())

              // Then send the response
              val resp = Response.newBuilder().setCommandId(req.commandId).setStatus(Response.Status.SUCCESS).build()
              FramingProtocol.writeMessage(output, AgentMessage.newBuilder().setResponse(resp).build().toByteArray())
            }
          } catch (e: Exception) {
            // Silence socket exceptions during close/cancellation
          }
        }

      try {
        CommandSender.connect("127.0.0.1", port, this).use { sender ->
          val eventDeferred = CompletableDeferred<UiInspectorProtocol.Event>()
          // Undispatched, so that the collector subscribes before the server sends the event: the flow does not replay it.
          val collectJob = launch(start = CoroutineStart.UNDISPATCHED) { sender.events.collect { eventDeferred.complete(it) } }

          val cmd = Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build()
          val response = sender.sendMessage(cmd)

          assertThat(response.status).isEqualTo(Response.Status.SUCCESS)

          // Reactively wait for the event to be collected
          val recEvent = eventDeferred.await()
          collectJob.cancel()

          assertThat(recEvent.inspectorMessage.inspectorId).isEqualTo("test-inspector")
          assertThat(recEvent.inspectorMessage.payload.toStringUtf8()).isEqualTo("event-payload")
        }
        serverTask.await()
      } finally {
        serverSocket.close()
      }
    }
  }

  @Test
  fun testAgentCrash(): Unit = runBlocking {
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort

    coroutineScope {
      val serverTask =
        async(dispatcher) {
          try {
            serverSocket.accept().use { clientSocket ->
              val input = clientSocket.getInputStream()
              val output = clientSocket.getOutputStream()

              Command.parseFrom(FramingProtocol.readMessage(input))

              // Send crash event
              val crash =
                UiInspectorProtocol.CrashEvent.newBuilder().setErrorMessage("Agent exploded").setStackTrace("at some.Class.method").build()
              val event = UiInspectorProtocol.Event.newBuilder().setCrash(crash).build()
              FramingProtocol.writeMessage(output, AgentMessage.newBuilder().setEvent(event).build().toByteArray())
            }
          } catch (e: Exception) {
            // Silence socket exceptions during close/cancellation
          }
        }

      try {
        CommandSender.connect("127.0.0.1", port, this).use { sender ->
          val cmd = Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build()
          try {
            sender.sendMessage(cmd)
            fail("Expected InspectorCrashException")
          } catch (e: InspectorCrashException) {
            assertThat(e.message).contains("Agent exploded")
            assertThat(e.stackTrace).isEqualTo("at some.Class.method")
          }
        }
        serverTask.await()
      } finally {
        serverSocket.close()
      }
    }
  }

  @Test
  fun testDisconnection(): Unit = runBlocking {
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort

    coroutineScope {
      val serverTask =
        async(dispatcher) {
          try {
            serverSocket.accept().use { clientSocket ->
              val input = clientSocket.getInputStream()
              Command.parseFrom(FramingProtocol.readMessage(input))
              // Close connection immediately without sending response
            }
          } catch (e: Exception) {
            // Silence socket exceptions during close/cancellation
          }
        }

      try {
        CommandSender.connect("127.0.0.1", port, this).use { sender ->
          val cmd = Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build()
          try {
            sender.sendMessage(cmd)
            fail("Expected IOException due to disconnection")
          } catch (e: IOException) {
            // Success
          }
        }
        serverTask.await()
      } finally {
        serverSocket.close()
      }
    }
  }

  @Test
  fun testClose(): Unit = runBlocking {
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort
    val writeCompleted = CompletableDeferred<Unit>()

    supervisorScope {
      val serverTask =
        async(dispatcher) {
          try {
            serverSocket.accept().use { clientSocket ->
              val input = clientSocket.getInputStream()
              Command.parseFrom(FramingProtocol.readMessage(input))
              writeCompleted.complete(Unit)
              // Keep connection alive by blocking on read until client closes
              input.read()
            }
          } catch (e: Exception) {
            // Silence socket exceptions during close/cancellation
          }
        }

      try {
        val sender = CommandSender.connect("127.0.0.1", port, this)
        val cmd = Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build()
        val deferred = async { sender.sendMessage(cmd) }

        writeCompleted.await()

        sender.close()

        try {
          deferred.await()
          fail("Expected IOException because sender was closed")
        } catch (e: IOException) {
          assertThat(e.message).contains("CommandSender closed")
        }

        // Subsequent messages should fail immediately
        try {
          sender.sendMessage(cmd)
          fail("Expected IOException on closed sender")
        } catch (e: IOException) {
          assertThat(e.message).contains("CommandSender closed")
        }

        serverTask.await()
      } finally {
        serverSocket.close()
      }
    }
  }

  @Test
  fun testSendInspectorCommand() = runTest {
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort

    coroutineScope {
      val serverTask =
        async(dispatcher) {
          try {
            serverSocket.accept().use { clientSocket ->
              val input = clientSocket.getInputStream()
              val output = clientSocket.getOutputStream()

              val requestBytes = FramingProtocol.readMessage(input)
              val request = Command.parseFrom(requestBytes)

              val inspectorMsg = request.inspectorMessage
              val responsePayload = inspectorMsg.payload.toStringUtf8().reversed()

              val responseEnvelope =
                InspectorMessageResponse.newBuilder()
                  .setInspectorId(inspectorMsg.inspectorId)
                  .setPayload(ByteString.copyFromUtf8(responsePayload))
                  .build()

              val response =
                Response.newBuilder()
                  .setCommandId(request.commandId)
                  .setStatus(Response.Status.SUCCESS)
                  .setInspectorMessage(responseEnvelope)
                  .build()
              val agentMessage = AgentMessage.newBuilder().setResponse(response).build()

              FramingProtocol.writeMessage(output, agentMessage.toByteArray())
            }
          } catch (e: Exception) {
            // Silence socket exceptions during close/cancellation
          }
        }

      try {
        CommandSender.connect("127.0.0.1", port, this).use { sender ->
          val payload = "hello".toByteArray()
          val responseBytes = sender.sendInspectorCommand("my-inspector", payload)

          assertThat(String(responseBytes)).isEqualTo("olleh")
        }

        serverTask.await()
      } finally {
        serverSocket.close()
      }
    }
  }

  @Test
  fun testSendInspectorCommand_wrongResponseType_fails() = runTest {
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort

    coroutineScope {
      val serverTask =
        async(dispatcher) {
          try {
            serverSocket.accept().use { clientSocket ->
              val request = Command.parseFrom(FramingProtocol.readMessage(clientSocket.getInputStream()))
              // A success of the wrong type: its (default) inspector message would carry an empty payload for the wrong inspector.
              val response =
                Response.newBuilder()
                  .setCommandId(request.commandId)
                  .setStatus(Response.Status.SUCCESS)
                  .setGetVersion(UiInspectorProtocol.GetVersionResponse.getDefaultInstance())
                  .build()
              val agentMessage = AgentMessage.newBuilder().setResponse(response).build()
              FramingProtocol.writeMessage(clientSocket.getOutputStream(), agentMessage.toByteArray())
            }
          } catch (e: Exception) {
            // Silence socket exceptions during close/cancellation
          }
        }

      try {
        CommandSender.connect("127.0.0.1", port, this).use { sender ->
          val exception =
            assertThrows(IllegalStateException::class.java) {
              runBlocking { sender.sendInspectorCommand("my-inspector", "hello".toByteArray()) }
            }
          assertThat(exception).hasMessageThat().contains("expected INSPECTOR_MESSAGE, got GET_VERSION")
        }
        serverTask.await()
      } finally {
        serverSocket.close()
      }
    }
  }

  @Test
  fun testParentScopeCancellation(): Unit = runBlocking {
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort
    val connectionAccepted = CompletableDeferred<Unit>()

    val serverTask =
      async(dispatcher) {
        try {
          serverSocket.accept().use { clientSocket ->
            connectionAccepted.complete(Unit)
            val input = clientSocket.getInputStream()
            val buf = ByteArray(1024)
            while (input.read(buf) != -1) {}
          }
        } catch (_: Exception) {}
      }

    try {
      val childJob = Job()
      val childScope = CoroutineScope(coroutineContext + childJob)

      val senderReady = CompletableDeferred<CommandSender>()
      val sendJob = childScope.async {
        try {
          CommandSender.connect("127.0.0.1", port, this).use { sender ->
            senderReady.complete(sender)
            val cmd = Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build()
            sender.sendMessage(cmd)
          }
        } catch (e: Throwable) {
          senderReady.completeExceptionally(e)
          throw e
        }
      }

      connectionAccepted.await()
      val sender = senderReady.await()

      // Cancel the parent scope of the CommandSender
      childJob.cancel()

      try {
        sendJob.await()
        fail("Expected CancellationException or IOException due to socket closure")
      } catch (_: CancellationException) {
        // Expected if coroutine cancellation interrupts before socket write
      } catch (_: IOException) {
        // Expected if socket closure during cancellation interrupts ongoing write
      }

      // Verify that the sender is closed after its parent scope was cancelled
      try {
        sender.sendMessage(Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build())
        fail("Expected IOException because sender should be closed")
      } catch (e: IOException) {
        assertThat(e.message).contains("CommandSender scope cancelled")
      }

      serverTask.await()
    } finally {
      serverSocket.close()
    }
  }

  @Test
  fun testIndividualCallCancellation() = runTest {
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort
    val connectionAccepted = CompletableDeferred<Unit>()

    val serverTask =
      async(dispatcher) {
        try {
          serverSocket.accept().use { clientSocket ->
            connectionAccepted.complete(Unit)
            val input = clientSocket.getInputStream()
            val buf = ByteArray(1024)
            while (input.read(buf) != -1) {}
          }
        } catch (_: Exception) {}
      }

    try {
      CommandSender.connect("127.0.0.1", port, this).use { sender ->
        connectionAccepted.await()

        val cmd = Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build()
        val job = launch {
          try {
            sender.sendMessage(cmd)
            fail("Expected cancellation")
          } catch (e: kotlinx.coroutines.CancellationException) {
            // Expected
          }
        }

        // Wait for the message to be registered in pendingCommands
        while (sender.pendingCommandCount == 0) {
          runCurrent()
        }
        assertThat(sender.pendingCommandCount).isEqualTo(1)

        // Cancel the individual sendMessage coroutine
        job.cancel()
        job.join()

        // Verify that the pending command was cleaned up
        assertThat(sender.pendingCommandCount).isEqualTo(0)
      }
      serverTask.await()
    } finally {
      serverSocket.close()
    }
  }

  @Test
  fun testConnectCallCancellationLeak() = runTest {
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort
    val connectionAccepted = CompletableDeferred<Unit>()
    val serverSocketClosed = CompletableDeferred<Unit>()

    val serverTask =
      async(dispatcher) {
        try {
          serverSocket.accept().use { clientSocket ->
            connectionAccepted.complete(Unit)
            try {
              // Wait for EOF or close from client
              clientSocket.getInputStream().read()
            } catch (e: Exception) {
              // Expected when client socket closes
            } finally {
              serverSocketClosed.complete(Unit)
            }
          }
        } catch (_: Exception) {}
      }

    try {
      val persistentScope = CoroutineScope(coroutineContext + Job())

      val connectJob = async { CommandSender.connect("127.0.0.1", port, persistentScope) }

      connectionAccepted.await()

      // The socket has connected.
      // Cancel the connect call coroutine. This is running the `connect` function.
      connectJob.cancel()

      try {
        val sender = connectJob.await()
        // If we reached here, the connect call completed before the cancellation was processed.
        // Close the sender to prevent leaking the socket.
        sender.close()
      } catch (e: CancellationException) {
        // Expected if cancelled in flight
      }

      // The calling coroutine is cancelled. If the socket leaked, the server-side client socket
      // will not see EOF or close because the client-side socket is still held open.
      // Let's verify if the server-side socket is closed.
      serverSocketClosed.await()

      // Verify that the server socket has closed (meaning the client socket was closed as well)
      assertThat(serverSocketClosed.isCompleted).isTrue()

      // Clean up the persistent scope if it wasn't cancelled
      persistentScope.coroutineContext[Job]?.cancel()
      serverTask.await()
    } finally {
      serverSocket.close()
    }
  }

  @Test
  fun testParentScopeCancellationWithoutManualClose() = runTest {
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort
    val connectionAccepted = CompletableDeferred<Unit>()

    val serverTask =
      async(dispatcher) {
        try {
          serverSocket.accept().use { clientSocket ->
            connectionAccepted.complete(Unit)
            val input = clientSocket.getInputStream()
            val buf = ByteArray(1024)
            while (input.read(buf) != -1) {}
          }
        } catch (_: Exception) {}
      }

    try {
      val childJob = Job()
      val childScope = CoroutineScope(coroutineContext + childJob)

      val senderReady = CompletableDeferred<CommandSender>()
      childScope.launch {
        try {
          val sender = CommandSender.connect("127.0.0.1", port, this)
          senderReady.complete(sender)
        } catch (e: Throwable) {
          senderReady.completeExceptionally(e)
        }
      }

      connectionAccepted.await()
      val sender = senderReady.await()

      // Ensure background cleanup job has had a chance to start before cancelling
      yield()
      runCurrent()

      // Cancel the parent scope of the CommandSender
      childJob.cancel()

      // Wait for childJob to finish. If there is a deadlock, this will hang (timeout after 10s of runTest).
      childJob.join()

      // Verify that the sender is closed after its parent scope was cancelled
      try {
        sender.sendMessage(Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build())
        fail("Expected IOException because sender should be closed")
      } catch (e: IOException) {
        assertThat(e.message).contains("CommandSender scope cancelled")
      }

      serverTask.await()
    } finally {
      serverSocket.close()
    }
  }

  @Test
  fun testSendMessage_noResponseWithinTimeout_failsAndCloses(): Unit = runBlocking {
    val serverSocket = ServerSocket(0)
    // Reads the command and never answers, like a frozen app, until the client closes the connection.
    val serverThread = thread {
      runCatching {
        serverSocket.accept().use { socket ->
          FramingProtocol.readMessage(socket.getInputStream())
          socket.getInputStream().read()
        }
      }
    }
    try {
      coroutineScope {
        CommandSender.connect("127.0.0.1", serverSocket.localPort, this, responseTimeout = 100.milliseconds).use { sender ->
          val command = Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build()

          val failure = runCatching { sender.sendMessage(command) }.exceptionOrNull()

          assertThat(failure).isInstanceOf(AgentNotRespondingException::class.java)
          assertThat(failure).hasMessageThat().startsWith("The app did not respond within ")
          assertThat(sender.pendingCommandCount).isEqualTo(0)
          // The connection is closed, so the next command fails the same way.
          assertThat(runCatching { sender.sendMessage(command) }.exceptionOrNull()).isSameAs(failure)
        }
      }
      serverThread.join(5000)
      assertThat(serverThread.isAlive).isFalse()
    } finally {
      serverSocket.close()
    }
  }

  @Test
  fun testConnect_immediateServerClose_doesNotFailWithNpeDuringInit(): Unit = runBlocking {
    val serverSocket = ServerSocket(0)
    val serverThread = thread { runCatching { serverSocket.accept().close() } }
    try {
      // Delay cleanupJob's dispatch while readerJob (running on Dispatchers.IO) is already running so readerJob hits EOF and enters
      // closeInternal() while cleanupJob is being launched/started. Without CoroutineStart.LAZY, this deterministically triggers an NPE
      // on the unassigned cleanupJob field.
      val scopeJob = Job(coroutineContext[Job])
      val waitTimedOut = AtomicBoolean(false)
      val delayingDispatcher =
        object : CoroutineDispatcher() {
          override fun dispatch(context: CoroutineContext, block: Runnable) {
            val currentJob = context[Job]
            val startedSibling = scopeJob.children.firstOrNull { it != currentJob && (it.isActive || it.isCancelled) }
            if (startedSibling != null) {
              val finished = CountDownLatch(1)
              startedSibling.invokeOnCompletion { finished.countDown() }
              if (!finished.await(5, TimeUnit.SECONDS)) {
                waitTimedOut.set(true)
              }
            }
            Dispatchers.Default.dispatch(context, block)
          }
        }
      val senderScope = CoroutineScope(scopeJob + delayingDispatcher)

      CommandSender.connect("127.0.0.1", serverSocket.localPort, senderScope).use { sender ->
        val cmd = Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build()
        try {
          sender.sendMessage(cmd)
          fail("Expected IOException due to immediate disconnection")
        } catch (_: IOException) {
          // Expected: immediate EOF should close cleanly rather than crashing with NPE.
        }
      }
      assertThat(waitTimedOut.get()).isFalse()
      scopeJob.complete()
      scopeJob.join()
      assertThat(scopeJob.isCancelled).isFalse()
      serverThread.join(5000)
      assertThat(serverThread.isAlive).isFalse()
    } finally {
      serverSocket.close()
    }
  }

  @Test
  fun testConnect_alreadyCancelledScope_closesSocketAndFailsSend(): Unit = runBlocking {
    val serverSocket = ServerSocket(0)
    val serverSawClose = CompletableDeferred<Unit>()
    val serverThread = thread {
      try {
        serverSocket.accept().use { clientSocket ->
          runCatching { clientSocket.getInputStream().read() }
          serverSawClose.complete(Unit)
        }
      } catch (e: Throwable) {
        serverSawClose.completeExceptionally(e)
      }
    }
    try {
      val cancelledScope = CoroutineScope(Job().apply { cancel() })
      CommandSender.connect("127.0.0.1", serverSocket.localPort, cancelledScope).use { sender ->
        withTimeout(5.seconds) { serverSawClose.await() }
        val cmd = Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build()
        try {
          sender.sendMessage(cmd)
          fail("Expected IOException because scope is already cancelled")
        } catch (e: IOException) {
          assertThat(e.message).contains("CommandSender scope cancelled")
        }
      }
      serverThread.join(5000)
      assertThat(serverThread.isAlive).isFalse()
    } finally {
      serverSocket.close()
    }
  }

  @Test
  fun testParentScopeCancellation_beforeCleanupBodyRuns_closesSocketWithoutManualClose(): Unit = runBlocking {
    val serverSocket = ServerSocket(0)
    val connectionAccepted = CompletableDeferred<Unit>()
    val serverSawClose = CompletableDeferred<Unit>()
    val serverThread = thread {
      try {
        serverSocket.accept().use { clientSocket ->
          connectionAccepted.complete(Unit)
          runCatching { clientSocket.getInputStream().read() }
          serverSawClose.complete(Unit)
        }
      } catch (e: Throwable) {
        connectionAccepted.completeExceptionally(e)
        serverSawClose.completeExceptionally(e)
      }
    }
    val scopeJob = Job(coroutineContext[Job])
    val testDispatcher = StandardTestDispatcher()
    val senderScope = CoroutineScope(scopeJob + testDispatcher)
    var sender: CommandSender? = null
    try {
      sender = CommandSender.connect("127.0.0.1", serverSocket.localPort, senderScope)
      withTimeout(5.seconds) { connectionAccepted.await() }

      // Cancel before advancing testDispatcher (so cleanupJob's body has never executed) and without calling sender.close().
      scopeJob.cancel()
      testDispatcher.scheduler.runCurrent()

      withTimeout(5.seconds) {
        serverSawClose.await()
        scopeJob.join()
      }
      val cmd = Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build()
      try {
        sender.sendMessage(cmd)
        fail("Expected IOException because parent scope was cancelled")
      } catch (e: IOException) {
        assertThat(e.message).contains("CommandSender scope cancelled")
      }
      serverThread.join(5000)
      assertThat(serverThread.isAlive).isFalse()
    } finally {
      scopeJob.cancel()
      testDispatcher.scheduler.runCurrent()
      sender?.close()
      serverSocket.close()
    }
  }

  @Test
  fun testParentScopeCancellation_readerEofBeforeCleanupCompletes_reportsScopeCancelled(): Unit = runBlocking {
    val serverSocket = ServerSocket(0)
    val closeServerSide = CountDownLatch(1)
    val serverThread = thread {
      runCatching {
        serverSocket.accept().use { clientSocket ->
          // Answer one initial command so runReaderLoop() is guaranteed to be inside try/finally before cancelling.
          val request = Command.parseFrom(FramingProtocol.readMessage(clientSocket.getInputStream()))
          val response = Response.newBuilder().setCommandId(request.commandId).setStatus(Response.Status.SUCCESS).build()
          val agentMessage = AgentMessage.newBuilder().setResponse(response).build()
          FramingProtocol.writeMessage(clientSocket.getOutputStream(), agentMessage.toByteArray())
          closeServerSide.await(5, TimeUnit.SECONDS)
        }
      }
    }
    val scopeJob = Job(coroutineContext[Job])
    val testDispatcher = StandardTestDispatcher()
    val senderScope = CoroutineScope(scopeJob + testDispatcher)
    var sender: CommandSender? = null
    try {
      sender = CommandSender.connect("127.0.0.1", serverSocket.localPort, senderScope)
      val cmd = Command.newBuilder().setShutdown(ShutdownCommand.getDefaultInstance()).build()
      assertThat(sender.sendMessage(cmd).status).isEqualTo(Response.Status.SUCCESS)

      val readerCompleted = CompletableDeferred<Unit>()
      scopeJob.children.forEach { child -> child.invokeOnCompletion { readerCompleted.complete(Unit) } }

      // Cancel the scope without advancing testDispatcher so cleanupJob's completion handler has not fired yet,
      // then close the server socket so readerJob (on Dispatchers.IO) exits first and closes the sender.
      scopeJob.cancel()
      closeServerSide.countDown()
      withTimeout(5.seconds) { readerCompleted.await() }

      try {
        sender.sendMessage(cmd)
        fail("Expected IOException because parent scope was cancelled")
      } catch (e: IOException) {
        assertThat(e.message).contains("CommandSender scope cancelled")
      }
      serverThread.join(5000)
      assertThat(serverThread.isAlive).isFalse()
    } finally {
      closeServerSide.countDown()
      scopeJob.cancel()
      testDispatcher.scheduler.runCurrent()
      sender?.close()
      serverSocket.close()
    }
  }
}
