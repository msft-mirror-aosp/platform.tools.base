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
import com.android.adblib.conformance.proto.DeviceState
import com.android.adblib.conformance.proto.ErrorKind
import com.android.adblib.conformance.proto.StateFlowStatusKind
import com.android.adblib.conformance.support.Selectors
import com.android.adblib.conformance.support.ServerDiffMode
import com.android.adblib.conformance.support.Specs
import com.android.adblib.conformance.support.StreamNext
import com.android.adblib.conformance.support.conformanceTest
import com.android.fakeadbserver.daemon.proto.DeviceLogKind
import com.android.fakeadbserver.daemon.proto.DeviceStatus
import com.android.fakeadbserver.daemon.proto.ShellProtocol
import java.nio.charset.StandardCharsets
import org.junit.Assert
import org.junit.Test

/**
 * Conformance tests for `ConnectedDevicesTracker`, `AdbSession.trackDevices` / `trackDeviceInfo`, closed-session semantics, and
 * `ConnectedDevice` facades (`isOnline`, `waitUntilState`, `isRoot`, `shell`, `deviceProperties`, `availableFeatures`, `reverseForward`,
 * `activityManager`, and `packageManager`).
 *
 * Maps to `ConnectedDevicesTrackerTest.kt`, `AdbSessionTest.kt`, and `ConnectedDeviceTest.kt`.
 */
class ConnectedDeviceConformanceTest {

  private companion object {
    const val NON_INSTALLED_APP_ID = "non.installed.app.id"

    fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
      val deadline = System.nanoTime() + timeoutMs * 1_000_000L
      while (!predicate()) {
        if (System.nanoTime() >= deadline) {
          throw AssertionError("Condition was not satisfied within ${timeoutMs}ms")
        }
        Thread.sleep(10)
      }
    }
  }

  // --- Session lifecycle & tracking ---

  @Test
  fun sessionClosedThrowsClosedSessionException() = conformanceTest { ctx ->
    ctx.closeSessionEarly()
    val err = ctx.hostVersion().expectError()
    Assert.assertEquals(ErrorKind.ERROR_KIND_CLOSED_SESSION, err.kind)
  }

  @Test
  fun trackerShowsConnectedDeviceAndStateChanges() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val trackerStream = ctx.startTrackerSubscribe()

      val active = trackerStream.awaitUntil {
        it.flowStatus == StateFlowStatusKind.STATE_FLOW_STATUS_KIND_ACTIVE && it.devicesList.any { d -> d.serialNumber == "1234" }
      }
      Assert.assertEquals(1, active.devicesCount)
      Assert.assertEquals(DeviceState.DEVICE_STATE_ONLINE, active.devicesList[0].deviceState)

      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()
      val infoStream = ctx.startConnectedDeviceInfoStream(handle.handleId)
      infoStream.awaitUntil { it.deviceState == DeviceState.DEVICE_STATE_ONLINE }

      device.setStatus(DeviceStatus.DEVICE_STATUS_UNAUTHORIZED)
      infoStream.awaitUntil { it.deviceState == DeviceState.DEVICE_STATE_UNAUTHORIZED }

      device.setStatus(DeviceStatus.DEVICE_STATUS_RECOVERY)
      infoStream.awaitUntil { it.deviceState == DeviceState.DEVICE_STATE_RECOVERY }

      ctx.fakeAdb.disconnectDevice(device.serial)
      infoStream.awaitUntil { it.deviceState == DeviceState.DEVICE_STATE_DISCONNECTED }
      trackerStream.awaitUntil { it.devicesList.isEmpty() }

      val stateAfterDisconnect = ctx.connectedDeviceInfo(handle.handleId).expectOk()
      Assert.assertEquals(DeviceState.DEVICE_STATE_DISCONNECTED, stateAfterDisconnect.deviceInfo.deviceState)
      Assert.assertFalse(stateAfterDisconnect.isOnline)

      infoStream.cancel()
      trackerStream.cancel()
      infoStream.awaitTerminal()
      trackerStream.awaitTerminal()
    }

  @Test
  fun trackerClosingSessionEndsFlowAndMarksDeviceDisconnected() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val trackerStream = ctx.startTrackerSubscribe()
      trackerStream.awaitUntil {
        it.flowStatus == StateFlowStatusKind.STATE_FLOW_STATUS_KIND_ACTIVE && it.devicesList.any { d -> d.serialNumber == "1234" }
      }
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      ctx.closeSessionEarly()

      val endSnap = trackerStream.awaitUntil { it.flowStatus == StateFlowStatusKind.STATE_FLOW_STATUS_KIND_END_OF_FLOW }
      Assert.assertTrue(endSnap.devicesList.isEmpty())
      val infoAfterClose = ctx.connectedDeviceInfo(handle.handleId).expectOk()
      Assert.assertEquals(DeviceState.DEVICE_STATE_DISCONNECTED, infoAfterClose.deviceInfo.deviceState)
      Assert.assertFalse(infoAfterClose.isOnline)

      trackerStream.cancel()
      trackerStream.awaitTerminal()
    }

  @Test
  fun trackerBecomesRetryingWhenServerStops() =
    conformanceTest(serverDiffMode = ServerDiffMode.SKIP, trackDevicesRetryDelayMs = 100L) { ctx ->
      val trackerStream = ctx.startTrackerSubscribe()
      trackerStream.awaitUntil { it.flowStatus == StateFlowStatusKind.STATE_FLOW_STATUS_KIND_ACTIVE }

      ctx.fakeAdb.stop()

      val retrying = trackerStream.awaitUntil { it.flowStatus == StateFlowStatusKind.STATE_FLOW_STATUS_KIND_RETRYING }
      Assert.assertTrue(retrying.hasError)
      Assert.assertTrue(retrying.devicesList.isEmpty())

      trackerStream.cancel()
      trackerStream.awaitTerminal()
    }

  @Test
  fun sessionTrackDevicesRetriesOnServerRestart() =
    conformanceTest(serverDiffMode = ServerDiffMode.SKIP) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val stream = ctx.startSessionTrackDevices(retryDelayMs = 100L)

      val first = stream.awaitUntil {
        it.flowStatus == StateFlowStatusKind.STATE_FLOW_STATUS_KIND_ACTIVE &&
          it.deviceList.entriesList.any { d -> d.serialNumber == "1234" }
      }
      Assert.assertEquals(1, first.deviceList.entriesCount)

      ctx.fakeAdb.restart()

      val second = stream.awaitUntil {
        it.flowStatus == StateFlowStatusKind.STATE_FLOW_STATUS_KIND_ACTIVE &&
          it.connectionId != first.connectionId &&
          it.deviceList.entriesList.any { d -> d.serialNumber == "1234" }
      }
      Assert.assertTrue(
        "Expected connectionId to advance: ${first.connectionId} -> ${second.connectionId}",
        second.connectionId > first.connectionId,
      )
      Assert.assertEquals("1234", second.deviceList.entriesList[0].serialNumber)

      stream.cancel()
      stream.awaitTerminal()
    }

  @Test
  fun sessionTrackDevicesBinaryProtoSpeeds() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.setFeatures(ctx.fakeAdb.features() + "devicetracker_proto_format")
      ctx.fakeAdb.connectDevice(
        serial = "deviceID",
        manufacturer = "manufacturer",
        model = "deviceModel",
        release = "FakePixel",
        sdkMajor = 30,
        maxSpeedMbps = 12345L,
        negotiatedSpeedMbps = 54321L,
      )

      val stream = ctx.startSessionTrackDevices()
      val snap = stream.awaitUntil {
        it.flowStatus == StateFlowStatusKind.STATE_FLOW_STATUS_KIND_ACTIVE &&
          it.deviceList.entriesList.any { d -> d.serialNumber == "deviceID" }
      }
      val dev = snap.deviceList.entriesList.single()
      Assert.assertEquals("deviceID", dev.serialNumber)
      Assert.assertEquals(DeviceState.DEVICE_STATE_ONLINE, dev.deviceState)
      Assert.assertEquals("manufacturer", dev.product)
      Assert.assertEquals("deviceModel", dev.model)
      Assert.assertEquals("FakePixel", dev.device)
      Assert.assertEquals(12345L, dev.maxSpeed)
      Assert.assertEquals(54321L, dev.negotiatedSpeed)
      Assert.assertEquals(DeviceConnectionType.DEVICE_CONNECTION_TYPE_USB, dev.connectionType)

      stream.cancel()
      stream.awaitTerminal()
    }

  @Test
  fun sessionTrackDeviceInfoStreamsChangesAndEndsOnDisconnect() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30, initialStatus = DeviceStatus.DEVICE_STATUS_UNAUTHORIZED)
      val stream = ctx.startSessionTrackDeviceInfo(Selectors.serial(device.serial))

      stream.awaitUntil { it.deviceState == DeviceState.DEVICE_STATE_UNAUTHORIZED }
      device.setStatus(DeviceStatus.DEVICE_STATUS_ONLINE)
      stream.awaitUntil { it.deviceState == DeviceState.DEVICE_STATE_ONLINE }
      ctx.fakeAdb.disconnectDevice(device.serial)

      Assert.assertEquals(StreamNext.End, stream.awaitTerminal())
    }

  @Test
  fun sessionTrackDeviceInfoEndsOnAdbRestart() =
    conformanceTest(serverDiffMode = ServerDiffMode.SKIP) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30, initialStatus = DeviceStatus.DEVICE_STATUS_UNAUTHORIZED)
      val stream = ctx.startSessionTrackDeviceInfo(Selectors.serial(device.serial))

      stream.awaitUntil { it.deviceState == DeviceState.DEVICE_STATE_UNAUTHORIZED }
      ctx.fakeAdb.restart()
      device.setStatus(DeviceStatus.DEVICE_STATUS_ONLINE)

      Assert.assertEquals(StreamNext.End, stream.awaitNext())
    }

  @Test
  fun sessionTrackDeviceInfoEndsEmptyWhenNotFound() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val stream = ctx.startSessionTrackDeviceInfo(Selectors.serial("nonexistent"))
      Assert.assertEquals(StreamNext.End, stream.awaitNext())
    }

  // --- ConnectedDevice core ---

  @Test
  fun connectedDeviceIsOnlineAndWaitUntilState() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30, initialStatus = DeviceStatus.DEVICE_STATUS_AUTHORIZING)
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()
      Assert.assertFalse(ctx.connectedDeviceInfo(handle.handleId).expectOk().isOnline)

      val waitOnline = ctx.startConnectedDeviceWaitUntilState(handle.handleId, DeviceState.DEVICE_STATE_ONLINE)
      Thread.sleep(50)
      Assert.assertFalse(waitOnline.isDone())

      device.setStatus(DeviceStatus.DEVICE_STATUS_ONLINE)
      waitOnline.await().expectOk()
      Assert.assertTrue(ctx.connectedDeviceInfo(handle.handleId).expectOk().isOnline)
    }

  @Test
  fun connectedDeviceWaitUntilStateFailsWhenDisconnected() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      val waitAuth = ctx.startConnectedDeviceWaitUntilState(handle.handleId, DeviceState.DEVICE_STATE_AUTHORIZING)
      Thread.sleep(50)
      ctx.fakeAdb.disconnectDevice(device.serial)

      val err = waitAuth.await().expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_IO, err.kind)
    }

  @Test
  fun connectedDeviceWaitUntilDisconnectedSucceeds() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      val waitDisc = ctx.startConnectedDeviceWaitUntilState(handle.handleId, DeviceState.DEVICE_STATE_DISCONNECTED)
      Thread.sleep(50)
      ctx.fakeAdb.disconnectDevice(device.serial)

      waitDisc.await().expectOk()
    }

  @Test
  fun connectedDeviceIsRootAndNotRoot() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val devNonRoot = ctx.fakeAdb.connectDevice(serial = "nonroot", sdkMajor = 30, isRoot = false)
      val devRoot = ctx.fakeAdb.connectDevice(serial = "rootdev", sdkMajor = 30, isRoot = true)
      val hNonRoot = ctx.trackerWaitForDevice(devNonRoot.serial).expectOk()
      val hRoot = ctx.trackerWaitForDevice(devRoot.serial).expectOk()

      Assert.assertFalse(ctx.connectedDeviceIsRoot(hNonRoot.handleId).expectOk())
      Assert.assertTrue(ctx.connectedDeviceIsRoot(hRoot.handleId).expectOk())
    }

  @Test
  fun connectedDeviceShellExecuteAsText() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      val out = ctx.connectedDeviceShellText(handle.handleId, "getprop").expectOk()
      Assert.assertEquals(0, out.exitCode)
      val stdout = out.stdout.toString(StandardCharsets.UTF_8)
      Assert.assertTrue(stdout.contains("[ro.build.version.sdk]: [30]"))
      Assert.assertTrue(stdout.contains("[ro.product.model]: [test2]"))
    }

  @Test
  fun connectedDeviceAvailableFeaturesAndWarmReadonlyCache() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      val features = ctx.connectedDeviceAvailableFeatures(handle.handleId).expectOk()
      Assert.assertTrue("shell_v2" in features)
      Assert.assertTrue(ctx.connectedDeviceHasAvailableFeature(handle.handleId, "shell_v2").expectOk())
      Assert.assertFalse(ctx.connectedDeviceHasAvailableFeature(handle.handleId, "nonexistent_feature").expectOk())

      val props1 = ctx.connectedDevicePropertiesAllReadonly(handle.handleId).expectOk()
      val getpropCountAfterFirst = ctx.fakeAdb.receivedRequests().count { it.contains("getprop") }
      val props2 = ctx.connectedDevicePropertiesAllReadonly(handle.handleId).expectOk()
      val props3 = ctx.connectedDevicePropertiesAllReadonly(handle.handleId).expectOk()
      val getpropCountAfterThird = ctx.fakeAdb.receivedRequests().count { it.contains("getprop") }

      Assert.assertEquals("30", props1["ro.build.version.sdk"])
      Assert.assertTrue("Expected at least one getprop request", getpropCountAfterFirst >= 1)
      Assert.assertEquals(props1, props2)
      Assert.assertEquals(props1, props3)
      Assert.assertEquals("Expected warm cache to prevent extra getprop requests", getpropCountAfterFirst, getpropCountAfterThird)
      ctx.recordCheckpoint("warm_cache_extra_getprop", (getpropCountAfterThird - getpropCountAfterFirst).toString())
    }

  @Test
  fun connectedDevicePropertiesAllAndApi() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 16)
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      val props = ctx.connectedDevicePropertiesAll(handle.handleId).expectOk().entriesList.associate { it.name to it.value }
      Assert.assertEquals("16", props["ro.build.version.sdk"])
      Assert.assertEquals(16, ctx.connectedDevicePropertiesApi(handle.handleId).expectOk())
    }

  @Test
  fun connectedDeviceReverseForwardLifecycle() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      val port = ctx.connectedDeviceReverseForwardAdd(handle.handleId, Specs.tcp(0), Specs.tcp(4000)).expectOk()!!.toInt()
      Assert.assertTrue(port > 0)

      val noRebindErr =
        ctx.connectedDeviceReverseForwardAdd(handle.handleId, Specs.tcp(port), Specs.tcp(4000), rebind = false).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_DEVICE_FAIL, noRebindErr.kind)

      Assert.assertNull(ctx.connectedDeviceReverseForwardAdd(handle.handleId, Specs.tcp(port), Specs.tcp(4000), rebind = true).expectOk())

      val list = ctx.connectedDeviceReverseForwardList(handle.handleId).expectOk()
      Assert.assertEquals(1, list.entriesCount)
      Assert.assertEquals("tcp:$port", list.entriesList[0].remote)
      Assert.assertEquals("tcp:4000", list.entriesList[0].local)

      ctx.connectedDeviceReverseForwardKill(handle.handleId, Specs.tcp(port)).expectOk()
      Assert.assertEquals(0, ctx.connectedDeviceReverseForwardList(handle.handleId).expectOk().entriesCount)

      ctx.connectedDeviceReverseForwardAdd(handle.handleId, Specs.tcp(1000), Specs.tcp(4001)).expectOk()
      ctx.connectedDeviceReverseForwardKillAll(handle.handleId).expectOk()
      Assert.assertEquals(0, ctx.connectedDeviceReverseForwardList(handle.handleId).expectOk().entriesCount)
    }

  // --- ConnectedDevice ActivityManager ---

  @Test
  fun connectedDeviceAmCapabilitiesAndSupportedChecks() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val dev36 = ctx.fakeAdb.connectDevice(serial = "dev36", sdkMajor = 36)
      val dev25 = ctx.fakeAdb.connectDevice(serial = "dev25", sdkMajor = 25)
      val h36 = ctx.trackerWaitForDevice(dev36.serial).expectOk()
      val h25 = ctx.trackerWaitForDevice(dev25.serial).expectOk()

      Assert.assertTrue(ctx.connectedDeviceAmIsCapabilitiesSupported(h36.handleId).expectOk())
      Assert.assertTrue(ctx.connectedDeviceAmIsCrashSupported(h36.handleId).expectOk())
      Assert.assertTrue(ctx.connectedDeviceAmIsGcSupported(h36.handleId).expectOk())
      val caps = ctx.connectedDeviceAmCapabilities(h36.handleId).expectOk()
      Assert.assertEquals(listOf("start.suspend", "gc"), caps.capabilitiesList)

      Assert.assertFalse(ctx.connectedDeviceAmIsCapabilitiesSupported(h25.handleId).expectOk())
      Assert.assertFalse(ctx.connectedDeviceAmIsCrashSupported(h25.handleId).expectOk())
      Assert.assertFalse(ctx.connectedDeviceAmIsGcSupported(h25.handleId).expectOk())
    }

  @Test
  fun connectedDeviceAmForceStopCrashAndGc() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 36)
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      device.startClient(pid = 101, uid = 1000, processName = "pkg.stop", packageName = "pkg.stop")
      waitUntil { device.hasClient(101) }
      ctx.connectedDeviceAmForceStop(handle.handleId, "pkg.stop").expectOk()
      waitUntil { !device.hasClient(101) }

      device.startClient(pid = 102, uid = 1001, processName = "pkg.crash", packageName = "pkg.crash")
      waitUntil { device.hasClient(102) }
      ctx.connectedDeviceAmCrash(handle.handleId, "pkg.crash").expectOk()
      waitUntil { !device.hasClient(102) }

      device.startClient(pid = 103, uid = 1002, processName = "pkg.gc", packageName = "pkg.gc")
      waitUntil { device.hasClient(103) }
      ctx.connectedDeviceAmGc(handle.handleId, 103).expectOk()
      Assert.assertEquals(listOf(103), device.gcPids())
      ctx.recordCheckpoint("gc_pids", device.gcPids().toString())
    }

  @Test
  fun connectedDeviceAmCapabilitiesWaitsForDeviceOnline() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL, amServiceTimeoutMs = 5_000L) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 36, initialStatus = DeviceStatus.DEVICE_STATUS_AUTHORIZING)
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      val pending = ctx.startConnectedDeviceAmCapabilities(handle.handleId)
      Thread.sleep(100)
      Assert.assertFalse(pending.isDone())

      device.setStatus(DeviceStatus.DEVICE_STATUS_ONLINE)
      val caps = pending.await().expectOk()
      Assert.assertEquals(listOf("start.suspend", "gc"), caps.capabilitiesList)
    }

  @Test
  fun connectedDeviceAmCapabilitiesWaitsForServiceReady() =
    conformanceTest(serverDiffMode = ServerDiffMode.SKIP, amServiceRetryDelayMs = 50L) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 36)
      device.removeService("activity")
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      val pending = ctx.startConnectedDeviceAmCapabilities(handle.handleId)
      val deadline = System.nanoTime() + 5_000_000_000L
      while (System.nanoTime() < deadline) {
        if (ctx.fakeAdb.receivedRequests().any { it.contains("service check activity") }) break
        Thread.sleep(20)
      }
      Assert.assertTrue(
        "Expected at least one service check probe before restoring service",
        ctx.fakeAdb.receivedRequests().any { it.contains("service check activity") },
      )
      Assert.assertFalse(pending.isDone())

      device.restoreService("activity")
      val caps = pending.await().expectOk()
      Assert.assertEquals(listOf("start.suspend", "gc"), caps.capabilitiesList)
    }

  @Test
  fun connectedDeviceAmCapabilitiesTimesOutWhenOffline() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL, amServiceTimeoutMs = 250L) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 36, initialStatus = DeviceStatus.DEVICE_STATUS_AUTHORIZING)
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      val err = ctx.connectedDeviceAmCapabilities(handle.handleId).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_TIMEOUT, err.kind)
    }

  @Test
  fun connectedDeviceAmThrowsOnUnexpectedServiceCheckOutput() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.registerStaticShellHandler(
        protocol = ShellProtocol.SHELL_PROTOCOL_SHELL_V2,
        command = "service",
        argsEquals = "check activity",
        stdout = "Fake error\n".toByteArray(),
      )
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 36)
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      val err = ctx.connectedDeviceAmCapabilities(handle.handleId).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_IO, err.kind)
    }

  // --- ConnectedDevice PackageManager ---

  @Test
  fun connectedDevicePmUninstallAndClear() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      ctx.connectedDevicePmUninstall(handle.handleId, "com.app1").expectOk()
      ctx.connectedDevicePmClear(handle.handleId, "com.app1").expectOk()
      val err = ctx.connectedDevicePmUninstall(handle.handleId, NON_INSTALLED_APP_ID).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_PACKAGE_MANAGER, err.kind)
      Assert.assertEquals(
        listOf("uninstall com.app1", "clear com.app1", "uninstall $NON_INSTALLED_APP_ID"),
        device.logs(DeviceLogKind.DEVICE_LOG_KIND_PM),
      )
    }

  @Test
  fun connectedDevicePmWaitsForServiceReady() =
    conformanceTest(serverDiffMode = ServerDiffMode.SKIP, pmServiceRetryDelayMs = 50L) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      device.removeService("package")
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      val pending = ctx.startConnectedDevicePmUninstall(handle.handleId, "com.app1")
      val deadline = System.nanoTime() + 5_000_000_000L
      while (System.nanoTime() < deadline) {
        if (ctx.fakeAdb.receivedRequests().any { it.contains("service check package") }) break
        Thread.sleep(20)
      }
      Assert.assertTrue(
        "Expected at least one service check probe before restoring service",
        ctx.fakeAdb.receivedRequests().any { it.contains("service check package") },
      )
      Assert.assertFalse(pending.isDone())
      Assert.assertTrue(device.logs(DeviceLogKind.DEVICE_LOG_KIND_PM).isEmpty())

      device.restoreService("package")
      pending.await().expectOk()
      Assert.assertEquals("uninstall com.app1", device.logs(DeviceLogKind.DEVICE_LOG_KIND_PM).last())
    }

  @Test
  fun connectedDevicePmTimesOutWhenOffline() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL, pmServiceTimeoutMs = 250L) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30, initialStatus = DeviceStatus.DEVICE_STATUS_AUTHORIZING)
      val handle = ctx.trackerWaitForDevice(device.serial).expectOk()

      val err = ctx.connectedDevicePmUninstall(handle.handleId, "com.app1").expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_TIMEOUT, err.kind)
    }
}
