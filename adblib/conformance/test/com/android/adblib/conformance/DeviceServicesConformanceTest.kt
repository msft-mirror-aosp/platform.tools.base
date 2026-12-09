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

import com.android.adblib.conformance.proto.ErrorKind
import com.android.adblib.conformance.support.Selectors
import com.android.adblib.conformance.support.ServerDiffMode
import com.android.adblib.conformance.support.Specs
import com.android.adblib.conformance.support.StreamNext
import com.android.adblib.conformance.support.conformanceTest
import com.android.fakeadbserver.daemon.proto.DeviceStatus
import com.android.fakeadbserver.daemon.proto.ShellProtocol
import org.junit.Assert
import org.junit.Test

/**
 * Conformance tests for non-shell, non-sync `AdbDeviceServices` RPCs: reverse port forwarding, root/unroot (+ wait variants), `track-app`
 * (SDK 31 and SDK 36 `app_info`), and `deviceProperties` (`all`, `allReadonly`, `api`).
 *
 * Maps directly to the corresponding test groups in `AdbDeviceServicesTest.kt`.
 */
class DeviceServicesConformanceTest {

  // --- Reverse port forwarding ---

  @Test
  fun reverseForwardEphemeralPort() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val port = ctx.deviceReverseForward(Selectors.serial(device.serial), Specs.tcp(0), Specs.tcp(4000)).expectOk()
    Assert.assertNotNull(port)
    Assert.assertTrue("Expected positive port, got $port", port!!.toInt() > 0)
    ctx.recordCheckpoint("reverse_count", device.portForwarders(reverse = true).size.toString())
  }

  @Test
  fun reverseForwardNoRebindFails() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = Selectors.serial(device.serial)
    val port = ctx.deviceReverseForward(selector, Specs.tcp(0), Specs.tcp(4000)).expectOk()!!.toInt()

    val err = ctx.deviceReverseForward(Selectors.any(), Specs.tcp(port), Specs.tcp(4000), rebind = false).expectError()
    Assert.assertEquals(ErrorKind.ERROR_KIND_DEVICE_FAIL, err.kind)
  }

  @Test
  fun reverseForwardRebindSucceeds() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = Selectors.serial(device.serial)
    val port = ctx.deviceReverseForward(selector, Specs.tcp(0), Specs.tcp(4000)).expectOk()!!.toInt()

    val port2 = ctx.deviceReverseForward(selector, Specs.tcp(port), Specs.tcp(4000), rebind = true).expectOk()
    Assert.assertNull(port2)
  }

  @Test
  fun reverseKillForward() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = Selectors.serial(device.serial)
    val port = ctx.deviceReverseForward(selector, Specs.tcp(0), Specs.tcp(4000)).expectOk()!!.toInt()
    Assert.assertEquals(1, device.portForwarders(reverse = true).size)

    ctx.deviceReverseKillForward(selector, Specs.tcp(port)).expectOk()
    Assert.assertEquals(0, device.portForwarders(reverse = true).size)
    ctx.recordCheckpoint("reverse_count_after_kill", device.portForwarders(reverse = true).size.toString())
  }

  @Test
  fun reverseKillForwardAll() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = Selectors.serial(device.serial)
    ctx.deviceReverseForward(selector, Specs.tcp(1000), Specs.tcp(4000)).expectOk()
    ctx.deviceReverseForward(selector, Specs.tcp(1001), Specs.tcp(4001)).expectOk()
    Assert.assertEquals(2, device.portForwarders(reverse = true).size)

    ctx.deviceReverseKillForwardAll(selector).expectOk()
    Assert.assertEquals(0, device.portForwarders(reverse = true).size)
    ctx.recordCheckpoint("reverse_count_after_kill_all", device.portForwarders(reverse = true).size.toString())
  }

  @Test
  fun reverseListForward() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = Selectors.serial(device.serial)
    ctx.deviceReverseForward(selector, Specs.tcp(1000), Specs.tcp(4000)).expectOk()
    val ephemeral = ctx.deviceReverseForward(selector, Specs.tcp(0), Specs.tcp(4001)).expectOk()!!

    val list = ctx.deviceReverseListForward(selector).expectOk()
    Assert.assertEquals(2, list.entriesCount)
    Assert.assertEquals(0, list.errorsCount)
    val fixedEntry = list.entriesList.first { it.remote == "tcp:1000" }
    Assert.assertEquals("UsbFfs", fixedEntry.transportName)
    Assert.assertEquals("tcp:4000", fixedEntry.local)
    val ephemeralEntry = list.entriesList.first { it.remote == "tcp:$ephemeral" }
    Assert.assertEquals("UsbFfs", ephemeralEntry.transportName)
    Assert.assertEquals("tcp:4001", ephemeralEntry.local)
  }

  // --- Root / UnRoot ---

  @Test
  fun rootRestartsNonRootDevice() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30, isRoot = false)
    val res = ctx.deviceRoot(Selectors.serial(device.serial)).expectOk()
    Assert.assertTrue(res.restarting)
    Assert.assertTrue(res.status.startsWith("restarting"))
    Assert.assertEquals(res.status + '\n', res.rawStatus)
  }

  @Test
  fun rootWhenAlreadyRootDoesNotRestart() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30, isRoot = true)
    val res = ctx.deviceRoot(Selectors.serial(device.serial)).expectOk()
    Assert.assertFalse(res.restarting)
    Assert.assertEquals(res.status + '\n', res.rawStatus)
  }

  @Test
  fun unRootRestartsRootDevice() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30, isRoot = true)
    val res = ctx.deviceUnRoot(Selectors.serial(device.serial)).expectOk()
    Assert.assertTrue(res.restarting)
    Assert.assertTrue(res.status.startsWith("restarting"))
    Assert.assertEquals(res.status + '\n', res.rawStatus)
  }

  @Test
  fun unRootWhenAlreadyNonRootDoesNotRestart() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30, isRoot = false)
    val res = ctx.deviceUnRoot(Selectors.serial(device.serial)).expectOk()
    Assert.assertFalse(res.restarting)
    Assert.assertEquals(res.status + '\n', res.rawStatus)
  }

  @Test
  fun rootAndWaitRestartsAndWaitsOnline() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30, isRoot = false)
    val res = ctx.deviceRootAndWait(Selectors.serial(device.serial)).expectOk()
    Assert.assertTrue(res.restarting)
    Assert.assertTrue(res.status.startsWith("restarting"))
    Assert.assertEquals(res.status + '\n', res.rawStatus)
    Assert.assertEquals(DeviceStatus.DEVICE_STATUS_ONLINE, device.status)
    Assert.assertTrue(device.isRoot)
    ctx.recordCheckpoint("post_root", "${device.status}:${device.isRoot}")
  }

  @Test
  fun unRootAndWaitRestartsAndWaitsOnline() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30, isRoot = true)
    val res = ctx.deviceUnRootAndWait(Selectors.serial(device.serial)).expectOk()
    Assert.assertTrue(res.restarting)
    Assert.assertTrue(res.status.startsWith("restarting"))
    Assert.assertEquals(res.status + '\n', res.rawStatus)
    Assert.assertEquals(DeviceStatus.DEVICE_STATUS_ONLINE, device.status)
    Assert.assertFalse(device.isRoot)
    ctx.recordCheckpoint("post_unroot", "${device.status}:${device.isRoot}")
  }

  @Test
  fun rootAndWaitWhenAlreadyRootDoesNotRestart() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30, isRoot = true)
    val res = ctx.deviceRootAndWait(Selectors.serial(device.serial)).expectOk()
    Assert.assertFalse(res.restarting)
    Assert.assertEquals(res.status + '\n', res.rawStatus)
    Assert.assertTrue(device.isRoot)
  }

  @Test
  fun unRootAndWaitWhenAlreadyNonRootDoesNotRestart() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30, isRoot = false)
    val res = ctx.deviceUnRootAndWait(Selectors.serial(device.serial)).expectOk()
    Assert.assertFalse(res.restarting)
    Assert.assertEquals(res.status + '\n', res.rawStatus)
    Assert.assertFalse(device.isRoot)
  }

  // --- track-app ---

  @Test
  fun trackAppStreamsProcessesOnSdk31() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
    device.startProfileableProcess(pid = 50, architecture = "x86", processName = "process-50", packageName = "package-50")

    val stream = ctx.startDeviceTrackApp(Selectors.serial(device.serial), maxItems = 4)

    val snap1 = stream.awaitUntil { it.entriesList.map { e -> e.pid }.sorted() == listOf(50) }
    Assert.assertEquals(1, snap1.entriesCount)
    val entry0 = snap1.entriesList[0]
    Assert.assertTrue(entry0.profileable)
    Assert.assertFalse(entry0.debuggable)
    Assert.assertEquals("x86", entry0.instructionSet)
    Assert.assertFalse(entry0.hasUserId())
    Assert.assertFalse(entry0.hasProcessName())
    Assert.assertFalse(entry0.hasPackageNames)
    Assert.assertFalse(entry0.hasWaitingForDebugger())
    Assert.assertFalse(entry0.hasUid())

    device.startProfileableProcess(pid = 100, architecture = "x86_64", processName = "process-100", packageName = "package-100")
    stream.awaitUntil { it.entriesList.map { e -> e.pid }.sorted() == listOf(50, 100) }

    device.startProfileableProcess(pid = 102, architecture = "arm64", processName = "process-102", packageName = "package-102")
    stream.awaitUntil { it.entriesList.map { e -> e.pid }.sorted() == listOf(50, 100, 102) }

    device.startProfileableProcess(pid = 104, architecture = "arm", processName = "process-104", packageName = "package-104")
    val snap4 = stream.awaitUntil { it.entriesList.map { e -> e.pid }.sorted() == listOf(50, 100, 102, 104) }
    Assert.assertEquals(4, snap4.entriesCount)

    Assert.assertEquals(StreamNext.End, stream.awaitTerminal())
  }

  @Test
  fun trackAppReturnsAppInfoFieldsOnSdk36() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 36)
    device.startProfileableProcess(
      pid = 50,
      architecture = "x86",
      userId = 100,
      uid = 101,
      processName = "process-50",
      packageName = "package-50",
    )

    val stream = ctx.startDeviceTrackApp(Selectors.serial(device.serial))

    stream.awaitUntil { it.entriesList.map { e -> e.pid }.sorted() == listOf(50) }

    device.startClient(
      pid = 100,
      userId = 200,
      uid = 0,
      processName = "package-100",
      packageName = "app-100",
      isWaiting = true,
    )
    stream.awaitUntil { it.entriesList.map { e -> e.pid }.sorted() == listOf(50, 100) }

    device.startProfileableProcess(
      pid = 104,
      architecture = "arm64",
      userId = 208,
      uid = 209,
      processName = "process-104",
      packageName = "package-104",
    )
    val full = stream.awaitUntil { it.entriesList.map { e -> e.pid }.sorted() == listOf(50, 100, 104) }

    val byPid = full.entriesList.associateBy { it.pid }
    byPid.getValue(50).let { p ->
      Assert.assertEquals("process-50", p.processName)
      Assert.assertEquals(listOf("package-50"), p.packageNamesList)
      Assert.assertEquals(100L, p.userId)
      Assert.assertEquals(false, p.waitingForDebugger)
      Assert.assertEquals(101L, p.uid)
    }
    byPid.getValue(100).let { p ->
      Assert.assertTrue(p.debuggable)
      Assert.assertEquals("package-100", p.processName)
      Assert.assertEquals(listOf("app-100"), p.packageNamesList)
      Assert.assertEquals(200L, p.userId)
      Assert.assertEquals(true, p.waitingForDebugger)
      Assert.assertEquals(0L, p.uid)
    }
    byPid.getValue(104).let { p ->
      Assert.assertEquals("process-104", p.processName)
      Assert.assertEquals(listOf("package-104"), p.packageNamesList)
      Assert.assertEquals(208L, p.userId)
      Assert.assertEquals(false, p.waitingForDebugger)
      Assert.assertEquals(209L, p.uid)
    }

    device.stopClient(100)
    stream.awaitUntil { it.entriesList.map { e -> e.pid }.sorted() == listOf(50, 104) }

    stream.cancel()
    val terminal = stream.awaitTerminal()
    Assert.assertTrue(
      "Expected Cancelled error, got $terminal",
      terminal is StreamNext.Err && terminal.error.kind == ErrorKind.ERROR_KIND_CANCELLED,
    )
  }

  @Test
  fun trackAppFailsOnSdk30() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val stream = ctx.startDeviceTrackApp(Selectors.serial(device.serial))
    val next = stream.awaitNext()
    Assert.assertTrue("Expected Err, got $next", next is StreamNext.Err)
    Assert.assertEquals(ErrorKind.ERROR_KIND_DEVICE_FAIL, (next as StreamNext.Err).error.kind)
  }

  @Test
  fun trackAppFailsForUnknownDevice() = conformanceTest { ctx ->
    val stream = ctx.startDeviceTrackApp(Selectors.serial("nonexistent-device"))
    val next = stream.awaitNext()
    Assert.assertTrue("Expected Err, got $next", next is StreamNext.Err)
    Assert.assertEquals(ErrorKind.ERROR_KIND_DEVICE_FAIL, (next as StreamNext.Err).error.kind)
  }

  @Test
  fun trackAppMidStreamCancel() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
    device.startProfileableProcess(pid = 50, processName = "process-50")
    val stream = ctx.startDeviceTrackApp(Selectors.serial(device.serial))
    stream.awaitUntil { it.entriesList.any { e -> e.pid == 50 } }
    stream.cancel()
    val terminal = stream.awaitTerminal()
    Assert.assertTrue(
      "Expected Cancelled error, got $terminal",
      terminal is StreamNext.Err && terminal.error.kind == ErrorKind.ERROR_KIND_CANCELLED,
    )
  }

  // --- DeviceProperties ---

  @Test
  fun devicePropertiesAllWorksOnApi30() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val props = ctx.devicePropertiesAll(Selectors.serial(device.serial)).expectOk().entriesList.associate { it.name to it.value }
      Assert.assertEquals("30", props["ro.build.version.sdk"])
      Assert.assertEquals("model", props["ro.build.version.release"])
      Assert.assertEquals("test2", props["ro.product.model"])
    }

  @Test
  fun devicePropertiesAllWorksOnApi16() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 16)
      val props = ctx.devicePropertiesAll(Selectors.serial(device.serial)).expectOk().entriesList.associate { it.name to it.value }
      Assert.assertEquals("16", props["ro.build.version.sdk"])
      Assert.assertEquals("model", props["ro.build.version.release"])
      Assert.assertEquals("test2", props["ro.product.model"])
    }

  @Test
  fun devicePropertiesAllReadonlyReturnsRoProperties() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.registerStaticShellHandler(
        protocol = ShellProtocol.SHELL_PROTOCOL_SHELL_V2,
        command = "getprop",
        stdout =
          "[ro.build.version.sdk]: [30]\n[ro.build.version.release]: [model]\n[ro.product.model]: [test2]\n[sys.boot_completed]: [1]\n"
            .toByteArray(),
      )
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val selector = Selectors.serial(device.serial)
      val props1 = ctx.devicePropertiesAllReadonly(selector).expectOk()
      val props2 = ctx.devicePropertiesAllReadonly(selector).expectOk()
      Assert.assertEquals(props1, props2)
      Assert.assertEquals("30", props1["ro.build.version.sdk"])
      Assert.assertEquals("model", props1["ro.build.version.release"])
      Assert.assertEquals("test2", props1["ro.product.model"])
      Assert.assertFalse(props1.containsKey("sys.boot_completed"))
      Assert.assertTrue(props1.keys.all { it.startsWith("ro.") })
    }

  @Test
  fun devicePropertiesApiWorks() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val api = ctx.devicePropertiesApi(Selectors.serial(device.serial)).expectOk()
      Assert.assertEquals(30, api)
    }

  @Test
  fun devicePropertiesApiReturnsDefaultWhenMissing() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.registerStaticShellHandler(
        protocol = ShellProtocol.SHELL_PROTOCOL_SHELL_V2,
        command = "getprop",
        stdout = "[ro.product.model]: [test2]\n".toByteArray(),
      )
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val api = ctx.devicePropertiesApi(Selectors.serial(device.serial), defaultValue = 99).expectOk()
      Assert.assertEquals(99, api)
    }
}
