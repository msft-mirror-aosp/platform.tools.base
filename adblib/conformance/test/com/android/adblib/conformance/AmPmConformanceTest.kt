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
import com.android.adblib.conformance.support.conformanceTest
import com.android.fakeadbserver.daemon.proto.DeviceLogKind
import com.android.fakeadbserver.daemon.proto.DeviceStatus
import org.junit.Assert
import org.junit.Test

/**
 * Conformance tests for `AdbActivityManagerServices` (`forceStop`, `crash`, `gc`, `capabilities`) and `AdbPackageManagerServices`
 * (`uninstall`, `clear`), including API-level error parsing and structured exception fields (`command`, `errorOutput`,
 * `isCommandNotSupported`, `device`).
 *
 * Maps to `AdbActivityManagerServicesTest.kt` and the direct PM test cases in `ConnectedDeviceTest.kt`.
 */
class AmPmConformanceTest {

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

  // --- ActivityManager ---

  @Test
  fun amForceStop() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val pid = 101
      device.startClient(pid = pid, uid = 1000, processName = "package1", packageName = "package1")
      waitUntil { device.hasClient(pid) }

      ctx.amForceStop(Selectors.serial(device.serial), "package1").expectOk()
      waitUntil { !device.hasClient(pid) }
      ctx.recordCheckpoint("client_present", device.hasClient(pid).toString())
    }

  @Test
  fun amForceStopRejectsInvalidPackageName() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val err = ctx.amForceStop(Selectors.serial(device.serial), "package name with spaces").expectError()
    Assert.assertEquals(ErrorKind.ERROR_KIND_INVALID_ARGUMENT, err.kind)
  }

  @Test
  fun amForceStopFailsWhenDeviceOffline() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      device.setStatus(DeviceStatus.DEVICE_STATUS_OFFLINE)
      val err = ctx.amForceStop(Selectors.serial(device.serial), "package1").expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_ACTIVITY_MANAGER, err.kind)
      Assert.assertEquals("am force-stop package1", err.command)
    }

  @Test
  fun amCrash() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val pid = 101
      device.startClient(pid = pid, uid = 1000, processName = "package1", packageName = "package1")
      waitUntil { device.hasClient(pid) }

      ctx.amCrash(Selectors.serial(device.serial), "package1").expectOk()
      waitUntil { !device.hasClient(pid) }
      ctx.recordCheckpoint("client_present", device.hasClient(pid).toString())
    }

  @Test
  fun amCrashRejectsInvalidPackageName() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val err = ctx.amCrash(Selectors.serial(device.serial), "package&ampersand").expectError()
    Assert.assertEquals(ErrorKind.ERROR_KIND_INVALID_ARGUMENT, err.kind)
  }

  @Test
  fun amCrashFailsWhenDeviceOffline() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      device.setStatus(DeviceStatus.DEVICE_STATUS_OFFLINE)
      val err = ctx.amCrash(Selectors.serial(device.serial), "package1").expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_ACTIVITY_MANAGER, err.kind)
      Assert.assertEquals("am crash package1", err.command)
    }

  @Test
  fun amCrashFailsWhenNotSupportedOnApi25() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 25)
      val err = ctx.amCrash(Selectors.serial(device.serial), "package1").expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_ACTIVITY_MANAGER, err.kind)
      Assert.assertTrue(err.isCommandNotSupported)
      Assert.assertEquals("am crash package1", err.command)
    }

  @Test
  fun amGc() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 36)
      val pid = 101
      device.startClient(pid = pid, uid = 1000, processName = "package1", packageName = "package1")
      waitUntil { device.hasClient(pid) }

      ctx.amGc(Selectors.serial(device.serial), pid).expectOk()
      Assert.assertEquals(listOf(pid), device.gcPids())
      ctx.recordCheckpoint("gc_pids", device.gcPids().toString())
    }

  @Test
  fun amGcFailsWhenNotSupportedOnApi30() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val err = ctx.amGc(Selectors.serial(device.serial), 101).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_ACTIVITY_MANAGER, err.kind)
      Assert.assertTrue(err.isCommandNotSupported)
      Assert.assertEquals("am gc 101", err.command)
    }

  @Test
  fun amCapabilitiesApi35() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 35)
      val res = ctx.amCapabilities(Selectors.serial(device.serial)).expectOk()
      Assert.assertEquals(listOf("start.suspend"), res.capabilitiesList)
      Assert.assertEquals(
        listOf(
          "method-trace-profiling",
          "method-trace-profiling-streaming",
          "method-sample-profiling",
          "hprof-heap-dump",
          "hprof-heap-dump-streaming",
          "app_info",
        ),
        res.vmCapabilitiesList,
      )
      Assert.assertEquals(listOf("opengl-tracing", "view-hierarchy", "support_boot_stages"), res.frameworkCapabilitiesList)
      Assert.assertTrue(res.hasVmInfo())
      Assert.assertEquals("Dalvik", res.vmInfo.name)
      Assert.assertEquals("2.1.0", res.vmInfo.version)
    }

  @Test
  fun amCapabilitiesApi36() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 36)
      val res = ctx.amCapabilities(Selectors.serial(device.serial)).expectOk()
      Assert.assertEquals(listOf("start.suspend", "gc"), res.capabilitiesList)
      Assert.assertEquals(
        listOf(
          "method-trace-profiling",
          "method-trace-profiling-streaming",
          "method-sample-profiling",
          "hprof-heap-dump",
          "hprof-heap-dump-streaming",
          "app_info",
        ),
        res.vmCapabilitiesList,
      )
      Assert.assertEquals(listOf("opengl-tracing", "view-hierarchy", "support_boot_stages", "app_info"), res.frameworkCapabilitiesList)
      Assert.assertTrue(res.hasVmInfo())
      Assert.assertEquals("Dalvik", res.vmInfo.name)
      Assert.assertEquals("2.1.0", res.vmInfo.version)
    }

  @Test
  fun amCapabilitiesFailsWhenDeviceOffline() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 36)
      device.setStatus(DeviceStatus.DEVICE_STATUS_OFFLINE)
      val err = ctx.amCapabilities(Selectors.serial(device.serial)).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_ACTIVITY_MANAGER, err.kind)
      Assert.assertEquals("am capabilities --protobuf", err.command)
    }

  @Test
  fun amCapabilitiesFailsWhenNotSupportedOnApi30() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val err = ctx.amCapabilities(Selectors.serial(device.serial)).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_ACTIVITY_MANAGER, err.kind)
      Assert.assertTrue(err.isCommandNotSupported)
      Assert.assertEquals("am capabilities --protobuf", err.command)
    }

  @Test
  fun amCapabilitiesFailsOnOlderAmApi24() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 24)
      val err = ctx.amCapabilities(Selectors.serial(device.serial)).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_ACTIVITY_MANAGER, err.kind)
      Assert.assertTrue(err.isCommandNotSupported)
      Assert.assertEquals("am capabilities --protobuf", err.command)
      Assert.assertEquals("1234", err.device.serialNumber)
    }

  @Test
  fun amCapabilitiesFailsOnOlderAmApi22WithoutShellV2() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 22)
      val err = ctx.amCapabilities(Selectors.serial(device.serial)).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_ACTIVITY_MANAGER, err.kind)
      Assert.assertTrue(err.isCommandNotSupported)
      Assert.assertEquals("am capabilities --protobuf", err.command)
      Assert.assertEquals("1234", err.device.serialNumber)
    }

  // --- PackageManager ---

  @Test
  fun pmUninstallSuccess() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      ctx.pmUninstall(Selectors.serial(device.serial), "com.app1").expectOk()
      val pmLogs = device.logs(DeviceLogKind.DEVICE_LOG_KIND_PM)
      Assert.assertEquals("uninstall com.app1", pmLogs.last())
      ctx.recordCheckpoint("pm_logs", pmLogs.toString())
    }

  @Test
  fun pmUninstallRejectsInvalidPackageName() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val err = ctx.pmUninstall(Selectors.serial(device.serial), "com.app1; rm -rf /").expectError()
    Assert.assertEquals(ErrorKind.ERROR_KIND_INVALID_ARGUMENT, err.kind)
  }

  @Test
  fun pmUninstallFailureApi28AndAbove() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val err = ctx.pmUninstall(Selectors.serial(device.serial), NON_INSTALLED_APP_ID).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_PACKAGE_MANAGER, err.kind)
      Assert.assertEquals("pm uninstall $NON_INSTALLED_APP_ID", err.command)
      Assert.assertTrue("Unexpected errorOutput: ${err.errorOutput}", err.errorOutput.contains("Failure [DELETE_FAILED_INTERNAL_ERROR]"))
    }

  @Test
  fun pmUninstallFailureApi27() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 27)
      val err = ctx.pmUninstall(Selectors.serial(device.serial), NON_INSTALLED_APP_ID).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_PACKAGE_MANAGER, err.kind)
      Assert.assertEquals("pm uninstall $NON_INSTALLED_APP_ID", err.command)
      Assert.assertTrue(
        "Unexpected errorOutput: ${err.errorOutput}",
        err.errorOutput.contains("Unknown package: $NON_INSTALLED_APP_ID"),
      )
    }

  @Test
  fun pmUninstallFailureApi24() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 24)
      val err = ctx.pmUninstall(Selectors.serial(device.serial), NON_INSTALLED_APP_ID).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_PACKAGE_MANAGER, err.kind)
      Assert.assertEquals("pm uninstall $NON_INSTALLED_APP_ID", err.command)
      Assert.assertTrue("Unexpected errorOutput: ${err.errorOutput}", err.errorOutput.contains("Failure [DELETE_FAILED_INTERNAL_ERROR]"))
    }

  @Test
  fun pmUninstallFailureApi22() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 22)
      val err = ctx.pmUninstall(Selectors.serial(device.serial), NON_INSTALLED_APP_ID).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_PACKAGE_MANAGER, err.kind)
      Assert.assertEquals("pm uninstall $NON_INSTALLED_APP_ID", err.command)
      Assert.assertTrue("Unexpected errorOutput: ${err.errorOutput}", err.errorOutput.contains("Failure [DELETE_FAILED_INTERNAL_ERROR]"))
    }

  @Test
  fun pmClearSuccess() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      ctx.pmClear(Selectors.serial(device.serial), "com.app1").expectOk()
      val pmLogs = device.logs(DeviceLogKind.DEVICE_LOG_KIND_PM)
      Assert.assertEquals("clear com.app1", pmLogs.last())
      ctx.recordCheckpoint("pm_logs", pmLogs.toString())
    }

  @Test
  fun pmClearFailure() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val err = ctx.pmClear(Selectors.serial(device.serial), NON_INSTALLED_APP_ID).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_PACKAGE_MANAGER, err.kind)
      Assert.assertEquals("pm clear $NON_INSTALLED_APP_ID", err.command)
      Assert.assertTrue("Unexpected errorOutput: ${err.errorOutput}", err.errorOutput.contains("Failure [DELETE_FAILED_INTERNAL_ERROR]"))
    }

  @Test
  fun pmClearRejectsInvalidPackageName() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val err = ctx.pmClear(Selectors.serial(device.serial), "bad package").expectError()
    Assert.assertEquals(ErrorKind.ERROR_KIND_INVALID_ARGUMENT, err.kind)
  }
}
