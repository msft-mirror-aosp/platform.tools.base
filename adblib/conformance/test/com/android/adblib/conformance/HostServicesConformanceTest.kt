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

import com.android.adblib.conformance.proto.DeviceConnectionType
import com.android.adblib.conformance.proto.DeviceInfoFormat
import com.android.adblib.conformance.proto.DeviceState
import com.android.adblib.conformance.proto.ErrorKind
import com.android.adblib.conformance.proto.MdnsBackend
import com.android.adblib.conformance.proto.MdnsStatus
import com.android.adblib.conformance.proto.UsbBackend
import com.android.adblib.conformance.proto.WaitForState
import com.android.adblib.conformance.support.Selectors
import com.android.adblib.conformance.support.ServerDiffMode
import com.android.adblib.conformance.support.Specs
import com.android.adblib.conformance.support.StreamNext
import com.android.adblib.conformance.support.conformanceTest
import com.android.fakeadbserver.daemon.proto.DeviceStatus
import com.android.fakeadbserver.daemon.proto.HostHandlerPreset
import com.android.fakeadbserver.daemon.proto.MdnsServiceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dual-binary conformance tests for `AdbHostServices` (ported from `AdbHostServicesTest.kt`).
 *
 * In Step 2, each test runs twice against `kotlin_harness` and diffs canonical transcripts and server-side `GetReceivedRequests`. In Step
 * 3, `-Dadblib.conformance.impls=KOTLIN,RUST` diffs Rust against Kotlin directly.
 */
class HostServicesConformanceTest {

  @Test
  fun connect() = conformanceTest { ctx ->
    ctx.fakeAdb.registerNetworkDevice(address = "localhost:12345", serial = "1234")
    ctx.hostConnect("localhost:12345").expectOk()
    val state = ctx.hostGetState(Selectors.serial("1234")).expectOk()
    assertEquals(DeviceState.DEVICE_STATE_ONLINE, state)
  }

  @Test
  fun disconnect() = conformanceTest { ctx ->
    ctx.fakeAdb.registerNetworkDevice(address = "localhost:12345", serial = "1234")
    ctx.hostConnect("localhost:12345").expectOk()
    ctx.hostDisconnect("localhost:12345").expectOk()
    val err = ctx.hostGetState(Selectors.serial("1234")).expectError()
    assertEquals(ErrorKind.ERROR_KIND_DEVICE_FAIL, err.kind)
    assertEquals("1234", err.device.serialNumber)
    assertEquals("No device with serial: '1234' is connected.", err.failMessage)
  }

  @Test
  fun version() = conformanceTest { ctx ->
    assertEquals(40, ctx.hostVersion().expectOk())
    assertEquals(listOf("host:version"), ctx.fakeAdb.receivedRequests())
  }

  @Test
  fun versionConnectionFailure() = conformanceTest { ctx ->
    ctx.fakeAdb.stop()
    val err = ctx.hostVersion().expectError()
    assertEquals(ErrorKind.ERROR_KIND_IO, err.kind)
  }

  @Test
  fun versionFaultyProtocol() = conformanceTest { ctx ->
    ctx.fakeAdb.installHostHandlerPreset(HostHandlerPreset.HOST_HANDLER_PRESET_FAULTY_VERSION)
    val err = ctx.hostVersion().expectError()
    assertEquals(ErrorKind.ERROR_KIND_PROTOCOL, err.kind)
  }

  @Test
  fun hostFeatures() = conformanceTest { ctx ->
    val features = ctx.hostFeatures().expectOk()
    assertTrue(features.contains("shell_v2"))
    assertTrue(features.contains("fixed_push_mkdir"))
    assertTrue(features.contains("push_sync"))
    assertTrue(features.contains("abb_exec"))
  }

  @Test
  fun serverStatus() = conformanceTest { ctx ->
    val features = ctx.hostFeatures().expectOk()
    val status = ctx.hostServerStatus().expectOk()

    assertTrue(features.contains("server_status"))
    assertEquals(UsbBackend.USB_BACKEND_LIBUSB, status.usbBackend)
    assertEquals(MdnsBackend.MDNS_BACKEND_OPENSCREEN, status.mdnsBackend)
    assertEquals("/path/to/adb", status.absoluteExecutablePath)
    assertEquals("/tmp/adb.log", status.absoluteLogPath)
    assertEquals("35.0.2", status.version)
    assertEquals(System.getProperty("os.name"), status.os)
    assertEquals("all", status.traceLevel)
    assertTrue(status.burstMode)
    assertTrue(status.mdnsEnabled)
    assertEquals("/path/to/keystore", status.keystorePath)
    assertEquals("/path/to/knownhosts", status.knownHostsPath)
  }

  @Test
  fun devicesShortFormat() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234")
    val list = ctx.hostDevices(DeviceInfoFormat.DEVICE_INFO_FORMAT_SHORT).expectOk()
    assertEquals(1, list.entriesCount)
    assertEquals(0, list.errorsCount)
    val device = list.getEntries(0)
    assertEquals("1234", device.serialNumber)
    assertEquals(DeviceState.DEVICE_STATE_ONLINE, device.deviceState)
    assertFalse(device.hasProduct())
    assertFalse(device.hasModel())
    assertFalse(device.hasDevice())
    assertFalse(device.hasTransportId())
  }

  @Test
  fun devicesLongFormat() = conformanceTest { ctx ->
    val fakeDevice = ctx.fakeAdb.connectDevice(serial = "1234")
    val list = ctx.hostDevices(DeviceInfoFormat.DEVICE_INFO_FORMAT_LONG).expectOk()
    assertEquals(1, list.entriesCount)
    assertEquals(0, list.errorsCount)
    val device = list.getEntries(0)
    assertEquals("1234", device.serialNumber)
    assertEquals(DeviceState.DEVICE_STATE_ONLINE, device.deviceState)
    assertEquals("test1", device.product)
    assertEquals("test2", device.model)
    assertEquals("model", device.device)
    assertEquals(fakeDevice.initialTransportId.toString(), device.transportId)
  }

  @Test
  fun devicesBinaryProtoFormat() = conformanceTest { ctx ->
    val fakeDevice =
      ctx.fakeAdb.connectDevice(
        serial = "proto-dev",
        manufacturer = "Google",
        model = "Pixel",
        release = "15",
        sdkMajor = 35,
        maxSpeedMbps = 10000L,
        negotiatedSpeedMbps = 5000L,
      )
    val list = ctx.hostDevices(DeviceInfoFormat.DEVICE_INFO_FORMAT_BINARY_PROTO).expectOk()
    assertEquals(1, list.entriesCount)
    val device = list.getEntries(0)
    assertEquals("proto-dev", device.serialNumber)
    assertEquals(DeviceState.DEVICE_STATE_ONLINE, device.deviceState)
    assertEquals(fakeDevice.initialTransportId.toString(), device.transportId)
    assertEquals(DeviceConnectionType.DEVICE_CONNECTION_TYPE_USB, device.connectionType)
    assertEquals(10000L, device.maxSpeed)
    assertEquals(5000L, device.negotiatedSpeed)
  }

  @Test
  fun trackDevicesFirstSnapshot() = conformanceTest { ctx ->
    val fakeDevice = ctx.fakeAdb.connectDevice(serial = "1234")
    val stream = ctx.startTrackDevices(DeviceInfoFormat.DEVICE_INFO_FORMAT_LONG, maxItems = 1)
    val first = (stream.awaitNext() as StreamNext.Item).value
    assertEquals(StreamNext.End, stream.awaitTerminal())

    assertEquals(1, first.entriesCount)
    assertEquals(0, first.errorsCount)
    val device = first.getEntries(0)
    assertEquals("1234", device.serialNumber)
    assertEquals(DeviceState.DEVICE_STATE_ONLINE, device.deviceState)
    assertEquals("test1", device.product)
    assertEquals("test2", device.model)
    assertEquals("model", device.device)
    assertEquals(fakeDevice.initialTransportId.toString(), device.transportId)
  }

  @Test
  fun trackDevicesLiveUpdatesAndCancel() = conformanceTest { ctx ->
    val stream = ctx.startTrackDevices(DeviceInfoFormat.DEVICE_INFO_FORMAT_LONG)
    val initial = stream.awaitUntil { it.entriesCount == 0 }
    assertEquals(0, initial.entriesCount)

    val dev = ctx.fakeAdb.connectDevice(serial = "live-1")
    val connected = stream.awaitUntil { list ->
      list.entriesList.any { it.serialNumber == "live-1" && it.deviceState == DeviceState.DEVICE_STATE_ONLINE }
    }
    assertEquals(1, connected.entriesCount)

    dev.setStatus(DeviceStatus.DEVICE_STATUS_OFFLINE)
    val offline = stream.awaitUntil { list ->
      list.entriesList.any { it.serialNumber == "live-1" && it.deviceState == DeviceState.DEVICE_STATE_OFFLINE }
    }
    assertEquals(1, offline.entriesCount)

    ctx.fakeAdb.disconnectDevice("live-1")
    val empty = stream.awaitUntil { it.entriesCount == 0 }
    assertEquals(0, empty.entriesCount)

    stream.cancel()
    val terminal = stream.awaitTerminal()
    assertTrue(
      "Expected Cancelled error, got $terminal",
      terminal is StreamNext.Err && terminal.error.kind == ErrorKind.ERROR_KIND_CANCELLED,
    )
  }

  @Test
  fun killServer() = conformanceTest { ctx ->
    ctx.hostKill().expectOk()
    ctx.fakeAdb.awaitTermination()
    val err = ctx.hostVersion().expectError()
    assertEquals(ErrorKind.ERROR_KIND_IO, err.kind)
  }

  @Test
  fun mdnsCheckEnabled() = conformanceTest { ctx ->
    val result = ctx.hostMdnsCheck().expectOk()
    assertEquals(MdnsStatus.MDNS_STATUS_ENABLED, result.status)
    assertTrue(result.rawText.contains("mdns daemon"))
  }

  @Test
  fun mdnsCheckDisabled() = conformanceTest { ctx ->
    ctx.fakeAdb.setMdnsEnabled(false)
    val result = ctx.hostMdnsCheck().expectOk()
    assertEquals(MdnsStatus.MDNS_STATUS_DISABLED, result.status)
    assertTrue(result.rawText.contains("mdns discovery disabled"))
  }

  @Test
  fun mdnsServices() = conformanceTest { ctx ->
    ctx.fakeAdb.addMdnsService(
      instanceName = "foo-bar",
      serviceName = "service",
      host = "192.168.1.1",
      port = 10,
      serviceType = MdnsServiceType.MDNS_SERVICE_TYPE_TLS,
    )
    ctx.fakeAdb.addMdnsService(
      instanceName = "foo-bar2",
      serviceName = "service",
      host = "192.168.1.1",
      port = 11,
      serviceType = MdnsServiceType.MDNS_SERVICE_TYPE_TLS,
    )
    val result = ctx.hostMdnsServices().expectOk()
    val sorted = result.entriesList.sortedBy { it.instanceName }
    assertEquals(2, sorted.size)
    assertEquals(0, result.errorsCount)
    assertEquals("foo-bar", sorted[0].instanceName)
    assertEquals("service", sorted[0].serviceName)
    assertEquals("192.168.1.1:10", sorted[0].deviceAddress)
    assertEquals("foo-bar2", sorted[1].instanceName)
    assertEquals("service", sorted[1].serviceName)
    assertEquals("192.168.1.1:11", sorted[1].deviceAddress)
  }

  @Test
  fun trackMdnsServices() = conformanceTest { ctx ->
    ctx.fakeAdb.addMdnsService("foo-bar1", "service1", "192.168.1.1", 10, MdnsServiceType.MDNS_SERVICE_TYPE_TLS)
    ctx.fakeAdb.addMdnsService("foo-bar2", "service2", "192.168.1.2", 11, MdnsServiceType.MDNS_SERVICE_TYPE_TCP)
    ctx.fakeAdb.addMdnsService("foo-bar3", "service3", "192.168.1.3", 12, MdnsServiceType.MDNS_SERVICE_TYPE_PAIRING)

    val stream = ctx.startTrackMdnsServices(maxItems = 1)
    val result = (stream.awaitNext() as StreamNext.Item).value
    assertEquals(StreamNext.End, stream.awaitTerminal())

    assertEquals(1, result.tlsMdnsServicesCount)
    result.getTlsMdnsServices(0).service.let { s ->
      assertEquals("foo-bar1", s.serviceInstanceName.instance)
      assertEquals("service1", s.serviceInstanceName.service)
      assertEquals("192.168.1.1", s.ipv4)
      assertEquals(10, s.port)
      assertFalse(s.hasHostname())
    }
    assertEquals(1, result.tcpMdnsServicesCount)
    result.getTcpMdnsServices(0).mdnsService.let { s ->
      assertEquals("foo-bar2", s.serviceInstanceName.instance)
      assertEquals("service2", s.serviceInstanceName.service)
      assertEquals("192.168.1.2", s.ipv4)
      assertEquals(11, s.port)
    }
    assertEquals(1, result.pairingMdnsServicesCount)
    result.getPairingMdnsServices(0).mdnsService.let { s ->
      assertEquals("foo-bar3", s.serviceInstanceName.instance)
      assertEquals("service3", s.serviceInstanceName.service)
      assertEquals("192.168.1.3", s.ipv4)
      assertEquals(12, s.port)
    }
  }

  @Test
  fun trackMdnsServicesHostnameAndMetadata() = conformanceTest { ctx ->
    ctx.fakeAdb.addMdnsService(
      instanceName = "pair-ipv4-and-host",
      serviceName = "_adb-tls-pairing._tcp",
      host = "192.168.1.3",
      port = 12,
      serviceType = MdnsServiceType.MDNS_SERVICE_TYPE_PAIRING,
      hostname = "device1.local",
      deviceModel = "Pixel 10",
      buildVersionSdkFull = "36.0",
      givenName = "My Pixel",
      serial = "serial-123",
      mdnsServiceVersion = "2.0",
    )
    ctx.fakeAdb.addMdnsService(
      instanceName = "pair-host-only",
      serviceName = "_adb-tls-pairing._tcp",
      host = "",
      port = 13,
      serviceType = MdnsServiceType.MDNS_SERVICE_TYPE_PAIRING,
      hostname = "device2.local",
    )
    ctx.fakeAdb.addMdnsService(
      instanceName = "pair-both-empty",
      serviceName = "_adb-tls-pairing._tcp",
      host = "",
      port = 14,
      serviceType = MdnsServiceType.MDNS_SERVICE_TYPE_PAIRING,
    )

    val stream = ctx.startTrackMdnsServices(maxItems = 1)
    val result = (stream.awaitNext() as StreamNext.Item).value
    assertEquals(StreamNext.End, stream.awaitTerminal())

    val byInstance = result.pairingMdnsServicesList.associateBy { it.mdnsService.serviceInstanceName.instance }
    assertEquals(3, byInstance.size)
    byInstance.getValue("pair-ipv4-and-host").mdnsService.let { info ->
      assertEquals("192.168.1.3", info.ipv4)
      assertEquals("device1.local", info.hostname)
      assertEquals(12, info.port)
      assertEquals("Pixel 10", info.deviceModel)
      assertEquals("36.0", info.buildVersionSdkFull)
      assertEquals("My Pixel", info.givenName)
      assertEquals("serial-123", info.serial)
      assertEquals("2.0", info.mdnsServiceVersion)
    }
    byInstance.getValue("pair-host-only").mdnsService.let { info ->
      assertEquals("", info.ipv4)
      assertEquals("device2.local", info.hostname)
      assertEquals(13, info.port)
      assertFalse(info.hasDeviceModel())
    }
    byInstance.getValue("pair-both-empty").mdnsService.let { info ->
      assertEquals("", info.ipv4)
      assertFalse(info.hasHostname())
      assertEquals(14, info.port)
    }
  }

  @Test
  fun pairSuccess() = conformanceTest { ctx ->
    ctx.fakeAdb.addMdnsService(
      instanceName = "foo-bar2",
      serviceName = "service",
      host = "foo",
      port = 11,
      serviceType = MdnsServiceType.MDNS_SERVICE_TYPE_TLS,
    )
    val result = ctx.hostPair("foo:11", "123456").expectOk()
    assertTrue(result.success)
  }

  @Test
  fun pairFailsIfDeviceNotPresent() = conformanceTest { ctx ->
    val result = ctx.hostPair("foo:100", "123456").expectOk()
    assertFalse(result.success)
  }

  @Test
  fun getState() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234")
    val state = ctx.hostGetState(Selectors.serial("1234")).expectOk()
    assertEquals(DeviceState.DEVICE_STATE_ONLINE, state)
  }

  @Test
  fun getSerialNoAny() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234")
    assertEquals("1234", ctx.hostGetSerialNo(Selectors.any()).expectOk())
  }

  @Test
  fun getSerialNoUsesKnownSerialNumberWithoutRoundTrip() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234")
    assertEquals("1234", ctx.hostGetSerialNo(Selectors.serial("1234"), forceRoundTrip = false).expectOk())
    assertTrue(ctx.fakeAdb.receivedRequests().isEmpty())
  }

  @Test
  fun getSerialNoForceRoundTrip() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234")
    assertEquals("1234", ctx.hostGetSerialNo(Selectors.serial("1234"), forceRoundTrip = true).expectOk())
    assertEquals(listOf("host-serial:1234:get-serialno"), ctx.fakeAdb.receivedRequests())
  }

  @Test
  fun getSerialNoUsbRoundTrip() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234")
    assertEquals("1234", ctx.hostGetSerialNo(Selectors.usb()).expectOk())
    assertEquals(listOf("host-usb:get-serialno"), ctx.fakeAdb.receivedRequests())
  }

  @Test
  fun getDevPath() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234")
    assertEquals("dev-path-reply", ctx.hostGetDevPath(Selectors.serial("1234")).expectOk())
  }

  @Test
  fun deviceFeatures() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val features = ctx.hostDeviceFeatures(Selectors.serial("1234")).expectOk()
    assertTrue(features.contains("shell_v2"))
    assertTrue(features.contains("fixed_push_mkdir"))
    assertTrue(features.contains("push_sync"))
    assertTrue(features.contains("abb_exec"))
  }

  @Test
  fun availableFeaturesIntersectsHostAndDevice() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val allHostFeatures = ctx.fakeAdb.features()
      ctx.fakeAdb.setFeatures(allHostFeatures - "abb_exec")
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)

      val avail = ctx.hostAvailableFeatures(Selectors.serial("1234")).expectOk()
      assertTrue(avail.contains("shell_v2"))
      assertFalse(avail.contains("abb_exec"))
      assertTrue(ctx.hostHasAvailableFeature(Selectors.serial("1234"), "shell_v2").expectOk())
      assertFalse(ctx.hostHasAvailableFeature(Selectors.serial("1234"), "abb_exec").expectOk())
    }

  @Test
  fun forwardEphemeralPort() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234")
    val port = ctx.hostForward(Selectors.any(), Specs.tcp(0), Specs.tcp(4000)).expectOk()
    assertNotNull(port)
    assertTrue(port!!.toInt() > 0)
  }

  @Test
  fun forwardNoRebindFails() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234")
    val port = ctx.hostForward(Selectors.any(), Specs.tcp(0), Specs.tcp(4000)).expectOk()!!.toInt()
    val err = ctx.hostForward(Selectors.any(), Specs.tcp(port), Specs.tcp(4000), rebind = false).expectError()
    assertEquals(ErrorKind.ERROR_KIND_DEVICE_FAIL, err.kind)
    assertTrue(err.device.any)
  }

  @Test
  fun forwardRebindSucceeds() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234")
    val port = ctx.hostForward(Selectors.any(), Specs.tcp(0), Specs.tcp(4000)).expectOk()!!.toInt()
    val port2 = ctx.hostForward(Selectors.any(), Specs.tcp(port), Specs.tcp(4000), rebind = true).expectOk()
    assertEquals(port.toString(), port2)
  }

  @Test
  fun killForward() = conformanceTest { ctx ->
    val dev = ctx.fakeAdb.connectDevice(serial = "1234")
    val port = ctx.hostForward(Selectors.any(), Specs.tcp(0), Specs.tcp(4000)).expectOk()!!.toInt()
    assertEquals(1, dev.portForwarders().size)
    ctx.hostKillForward(Selectors.any(), Specs.tcp(port)).expectOk()
    assertEquals(0, dev.portForwarders().size)
  }

  @Test
  fun killForwardAll() = conformanceTest { ctx ->
    val dev = ctx.fakeAdb.connectDevice(serial = "1234")
    ctx.hostForward(Selectors.any(), Specs.tcp(0), Specs.tcp(4000)).expectOk()
    assertEquals(1, dev.portForwarders().size)
    ctx.hostKillForwardAll(Selectors.any()).expectOk()
    assertEquals(0, dev.portForwarders().size)
  }

  @Test
  fun listForward() = conformanceTest { ctx ->
    val dev = ctx.fakeAdb.connectDevice(serial = "1234")
    ctx.hostForward(Selectors.any(), Specs.tcp(1000), Specs.tcp(4000)).expectOk()
    assertEquals(1, dev.portForwarders().size)

    val list = ctx.hostListForward().expectOk()
    assertEquals(1, list.entriesCount)
    assertEquals(0, list.errorsCount)
    val entry = list.getEntries(0)
    assertEquals("1234", entry.deviceSerial)
    assertEquals("tcp:1000", entry.local)
    assertEquals("tcp:4000", entry.remote)
  }

  private fun awaitServerRequest(ctx: com.android.adblib.conformance.support.ConformanceContext, substring: String) {
    val deadline = System.nanoTime() + 5_000_000_000L
    while (System.nanoTime() < deadline) {
      if (ctx.fakeAdb.receivedRequests().any { it.contains(substring) }) return
      Thread.sleep(10)
    }
    throw AssertionError("Timed out waiting for FakeAdbServer to receive request containing '$substring'")
  }

  @Test
  fun waitForDisconnect() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234")
    val op = ctx.startHostWaitFor(Selectors.serial("1234"), WaitForState.WAIT_FOR_STATE_DISCONNECT)
    awaitServerRequest(ctx, "wait-for-")
    assertFalse(op.isDone())
    ctx.fakeAdb.disconnectDevice("1234")
    op.await().expectOk()
  }

  @Test
  fun waitForOnline() = conformanceTest { ctx ->
    val op = ctx.startHostWaitFor(Selectors.any(), WaitForState.WAIT_FOR_STATE_ONLINE)
    awaitServerRequest(ctx, "wait-for-")
    assertFalse(op.isDone())
    ctx.fakeAdb.connectDevice("1234")
    op.await().expectOk()
  }

  @Test
  fun isKnownDevice() = conformanceTest { ctx ->
    ctx.fakeAdb.connectDevice(serial = "1234")
    assertTrue(ctx.hostIsKnownDevice("1234").expectOk())
    assertFalse(ctx.hostIsKnownDevice("unknown1234").expectOk())
  }

  @Test
  fun isKnownDeviceWhenEmpty() = conformanceTest { ctx ->
    assertFalse(ctx.hostIsKnownDevice("1234").expectOk())
  }

  @Test
  fun hostFailPreservesStructuredServiceAndMessage() = conformanceTest { ctx ->
    ctx.fakeAdb.failHostService("version", "custom-boom")
    val err = ctx.hostVersion().expectError()
    assertEquals(ErrorKind.ERROR_KIND_HOST_FAIL, err.kind)
    assertEquals("host:version", err.service)
    assertEquals("custom-boom", err.failMessage)
  }
}
