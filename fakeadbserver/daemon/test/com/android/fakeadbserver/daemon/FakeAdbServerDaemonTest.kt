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

import com.android.fakeadbserver.daemon.proto.ConnectDeviceRequest
import com.android.fakeadbserver.daemon.proto.ControlRequest
import com.android.fakeadbserver.daemon.proto.DeviceStatus
import com.android.fakeadbserver.daemon.proto.GetEmulatorConsoleCommandsRequest
import com.android.fakeadbserver.daemon.proto.GetFeaturesRequest
import com.android.fakeadbserver.daemon.proto.GetReceivedRequestsRequest
import com.android.fakeadbserver.daemon.proto.HostConnectionType
import com.android.fakeadbserver.daemon.proto.HostHandlerPreset
import com.android.fakeadbserver.daemon.proto.InstallHostHandlerPresetRequest
import com.android.fakeadbserver.daemon.proto.SetFeaturesRequest
import com.android.fakeadbserver.daemon.proto.StartEmulatorConsoleRequest
import com.android.fakeadbserver.daemon.proto.StartServerRequest
import com.android.fakeadbserver.daemon.proto.StopEmulatorConsoleRequest
import com.android.fakeadbserver.daemon.proto.StopServerRequest
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.Socket
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeAdbServerDaemonTest {

  @Test
  fun startServer_handlesHostVersionAndRecordsReceivedRequests() {
    FakeAdbDaemonClient().use { client ->
      val started = client.call(ControlRequest.newBuilder().setStartServer(StartServerRequest.getDefaultInstance())).startServer
      try {
        assertTrue(started.port > 0)
        val response = sendRawAdbHostRequest(started.port, "host:version")
        assertEquals("OKAY00040028", response)

        val recorded =
          client
            .call(ControlRequest.newBuilder().setGetReceivedRequests(GetReceivedRequestsRequest.newBuilder().setServerId(started.serverId)))
            .stringList
            .valuesList
        assertEquals(listOf("host:version"), recorded)
      } finally {
        client.call(ControlRequest.newBuilder().setStopServer(StopServerRequest.newBuilder().setServerId(started.serverId)))
      }
    }
  }

  @Test
  fun installHostHandlerPreset_faultyVersionReturnsQwer() {
    FakeAdbDaemonClient().use { client ->
      val started = client.call(ControlRequest.newBuilder().setStartServer(StartServerRequest.getDefaultInstance())).startServer
      try {
        client.call(
          ControlRequest.newBuilder()
            .setInstallHostHandlerPreset(
              InstallHostHandlerPresetRequest.newBuilder()
                .setServerId(started.serverId)
                .setPreset(HostHandlerPreset.HOST_HANDLER_PRESET_FAULTY_VERSION)
            )
        )
        val response = sendRawAdbHostRequest(started.port, "host:version")
        assertEquals("OKAY0004QWER", response)
      } finally {
        client.call(ControlRequest.newBuilder().setStopServer(StopServerRequest.newBuilder().setServerId(started.serverId)))
      }
    }
  }

  @Test
  fun connectDevice_isVisibleInHostDevicesAndIsolatedAcrossServers() {
    FakeAdbDaemonClient().use { client ->
      val s1 = client.call(ControlRequest.newBuilder().setStartServer(StartServerRequest.getDefaultInstance())).startServer
      val s2 = client.call(ControlRequest.newBuilder().setStartServer(StartServerRequest.getDefaultInstance())).startServer
      try {
        client.call(
          ControlRequest.newBuilder()
            .setConnectDevice(
              ConnectDeviceRequest.newBuilder()
                .setServerId(s1.serverId)
                .setSerial("serial-1")
                .setManufacturer("Google")
                .setModel("Pixel")
                .setRelease("14")
                .setSdkMajor(34)
                .setConnectionType(HostConnectionType.HOST_CONNECTION_TYPE_USB)
                .setInitialStatus(DeviceStatus.DEVICE_STATUS_ONLINE)
            )
        )
        assertTrue(sendRawAdbHostRequest(s1.port, "host:devices").contains("serial-1\tdevice"))
        assertEquals("OKAY0000", sendRawAdbHostRequest(s2.port, "host:devices"))
      } finally {
        client.call(ControlRequest.newBuilder().setStopServer(StopServerRequest.newBuilder().setServerId(s1.serverId)))
        client.call(ControlRequest.newBuilder().setStopServer(StopServerRequest.newBuilder().setServerId(s2.serverId)))
      }
    }
  }

  @Test
  fun emulatorConsole_handlesCommandsAndRecordsHistory() {
    FakeAdbDaemonClient().use { client ->
      val started =
        client
          .call(
            ControlRequest.newBuilder()
              .setStartEmulatorConsole(StartEmulatorConsoleRequest.newBuilder().setAvdName("Pixel_API_34").setAvdPath("/tmp/pixel.avd"))
          )
          .startEmulatorConsole
      try {
        Socket("127.0.0.1", started.port).use { sock ->
          val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
          val writer = PrintWriter(sock.getOutputStream(), true)
          // Drain greeting until OK
          while (true) {
            val line = reader.readLine() ?: throw AssertionError("EOF before OK")
            if (line == "OK") break
          }
          writer.print("avd name\r\n")
          writer.flush()
          assertEquals("Pixel_API_34", reader.readLine())
          assertEquals("OK", reader.readLine())
        }
        val commands =
          client
            .call(
              ControlRequest.newBuilder()
                .setGetEmulatorConsoleCommands(GetEmulatorConsoleCommandsRequest.newBuilder().setConsoleId(started.consoleId))
            )
            .stringList
            .valuesList
        assertEquals(listOf("avd name"), commands)
      } finally {
        client.call(
          ControlRequest.newBuilder().setStopEmulatorConsole(StopEmulatorConsoleRequest.newBuilder().setConsoleId(started.consoleId))
        )
      }
    }
  }

  @Test
  fun sequentialAndInterleavedServers_doNotLeakState() {
    FakeAdbDaemonClient().use { client ->
      val activeServers = mutableListOf<Pair<Long, Int>>()
      try {
        // Run 10 rounds mixing faulty presets, custom features, and colliding device serials.
        for (round in 0 until 10) {
          val started = client.call(ControlRequest.newBuilder().setStartServer(StartServerRequest.getDefaultInstance())).startServer
          activeServers.add(started.serverId to started.port)

          if (round % 2 == 0) {
            client.call(
              ControlRequest.newBuilder()
                .setInstallHostHandlerPreset(
                  InstallHostHandlerPresetRequest.newBuilder()
                    .setServerId(started.serverId)
                    .setPreset(HostHandlerPreset.HOST_HANDLER_PRESET_FAULTY_VERSION)
                )
            )
            client.call(
              ControlRequest.newBuilder()
                .setSetFeatures(SetFeaturesRequest.newBuilder().setServerId(started.serverId).addFeatures("custom_feature_$round"))
            )
            client.call(
              ControlRequest.newBuilder()
                .setConnectDevice(
                  ConnectDeviceRequest.newBuilder()
                    .setServerId(started.serverId)
                    .setSerial("shared-serial")
                    .setManufacturer("Google")
                    .setModel("Pixel")
                    .setRelease("14")
                    .setSdkMajor(34)
                    .setConnectionType(HostConnectionType.HOST_CONNECTION_TYPE_USB)
                    .setInitialStatus(DeviceStatus.DEVICE_STATUS_ONLINE)
                )
            )
            assertEquals("OKAY0004QWER", sendRawAdbHostRequest(started.port, "host:version"))
            assertTrue(sendRawAdbHostRequest(started.port, "host:devices").contains("shared-serial\tdevice"))
          } else {
            assertEquals("OKAY00040028", sendRawAdbHostRequest(started.port, "host:version"))
            assertEquals("OKAY0000", sendRawAdbHostRequest(started.port, "host:devices"))
            val features =
              client
                .call(ControlRequest.newBuilder().setGetFeatures(GetFeaturesRequest.newBuilder().setServerId(started.serverId)))
                .stringList
                .valuesList
            assertTrue(features.contains("shell_v2"))
            assertTrue(features.none { it.startsWith("custom_feature_") })
          }

          // Stop older servers out of order while newer servers are still live.
          if (activeServers.size >= 3) {
            val (oldId, _) = activeServers.removeAt(0)
            client.call(ControlRequest.newBuilder().setStopServer(StopServerRequest.newBuilder().setServerId(oldId)))
          }
        }
      } finally {
        for ((id, _) in activeServers) {
          client.call(ControlRequest.newBuilder().setStopServer(StopServerRequest.newBuilder().setServerId(id)))
        }
      }
    }
  }

  private fun sendRawAdbHostRequest(port: Int, service: String): String {
    Socket("127.0.0.1", port).use { sock ->
      val header = String.format("%04x%s", service.length, service)
      sock.getOutputStream().write(header.toByteArray(StandardCharsets.US_ASCII))
      sock.getOutputStream().flush()
      return sock.getInputStream().readAllBytes().toString(StandardCharsets.UTF_8)
    }
  }
}
