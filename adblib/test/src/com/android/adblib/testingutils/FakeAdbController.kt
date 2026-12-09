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
package com.android.adblib.testingutils

import com.android.adblib.AdbSessionHost
import com.android.fakeadbserver.DeviceFileState
import com.android.fakeadbserver.DeviceState.DeviceStatus
import com.android.fakeadbserver.DeviceState.HostConnectionType
import com.android.fakeadbserver.MdnsService
import com.android.fakeadbserver.PortForwarder
import com.android.fakeadbserver.ShellProtocolType
import com.android.fakeadbserver.SyncSendRequest
import com.android.fakeadbserver.hostcommandhandlers.ListDevicesCommandHandler.Companion.DEFAULT_SPEED
import com.android.sdklib.AndroidApiLevel
import kotlin.time.Duration

/**
 * Backend-agnostic control facade over a FakeAdbServer instance used by adblib tests.
 *
 * Implementations exist both in-process ([InProcessFakeAdbController]) and out-of-process over `fakeadbserver_daemon` so the same Kotlin
 * test suite can execute against either backend.
 */
interface FakeAdbController : AutoCloseable {

  enum class HostHandlerPreset {
    FAULTY_VERSION
  }

  val port: Int

  val channelProvider: FakeAdbServerProvider.TestingChannelProvider

  var features: Set<String>

  var mdnsEnabled: Boolean

  fun installHostHandlerPreset(preset: HostHandlerPreset)

  fun registerStaticShellHandler(
    protocol: ShellProtocolType,
    command: String,
    argsEquals: String? = null,
    stdout: ByteArray = ByteArray(0),
    stderr: ByteArray = ByteArray(0),
    exitCode: Int = 0,
    writeOk: Boolean = true,
  )

  fun receivedRequests(): List<String>

  fun connectDevice(
    deviceId: String,
    manufacturer: String,
    deviceModel: String,
    release: String,
    sdk: AndroidApiLevel,
    hostConnectionType: HostConnectionType,
    isRoot: Boolean = false,
    maxSpeedMbps: Long = DEFAULT_SPEED,
    negotiatedSpeedMbps: Long = DEFAULT_SPEED,
  ): FakeDeviceController

  fun disconnectDevice(deviceId: String)

  fun device(serialNumber: String): FakeDeviceController

  fun registerNetworkDevice(
    address: String,
    deviceId: String,
    manufacturer: String,
    deviceModel: String,
    release: String,
    sdk: AndroidApiLevel,
  )

  fun addMdnsService(service: MdnsService)

  fun stop()

  fun restart()

  fun awaitTermination()

  fun createChannelProvider(host: AdbSessionHost): FakeAdbServerProvider.TestingChannelProvider
}

/** Backend-agnostic control handle for a fake device on a [FakeAdbController]. */
interface FakeDeviceController {

  val deviceId: String

  val transportId: Int

  var deviceStatus: DeviceStatus

  val isRoot: Boolean

  var delayStdout: Duration

  suspend fun restart(isRoot: Boolean? = null)

  fun removeService(serviceName: String)

  fun restoreService(serviceName: String)

  fun createFile(file: DeviceFileState)

  fun getFile(path: String): DeviceFileState?

  val syncSendRequests: List<SyncSendRequest>

  val amLogs: List<String>

  val pmLogs: List<String>

  val cmdLogs: List<String>

  val abbLogs: List<String>

  val gcPids: List<Int>

  val allPortForwarders: Map<Int, PortForwarder>

  val allReversePortForwarders: Map<Int, PortForwarder>

  fun startClient(pid: Int, userId: Int, packageName: String, isWaiting: Boolean) {
    startClient(
      pid = pid,
      userId = userId,
      uid = 0,
      processName = packageName,
      packageName = packageName,
      isWaiting = isWaiting,
    )
  }

  fun startClient(
    pid: Int,
    userId: Int,
    processName: String,
    packageName: String,
    isWaiting: Boolean,
  ) {
    startClient(
      pid = pid,
      userId = userId,
      uid = 0,
      processName = processName,
      packageName = packageName,
      isWaiting = isWaiting,
    )
  }

  fun startClient(
    pid: Int,
    userId: Int,
    uid: Int,
    processName: String,
    packageName: String,
    isWaiting: Boolean,
  )

  fun stopClient(pid: Int)

  fun hasClient(pid: Int): Boolean

  fun startProfileableProcess(pid: Int, architecture: String, commandLine: String) {
    startProfileableProcess(
      pid = pid,
      architecture = architecture,
      userId = 0,
      uid = 10,
      processName = commandLine,
      packageName = commandLine,
    )
  }

  fun startProfileableProcess(
    pid: Int,
    architecture: String,
    userId: Int,
    uid: Int,
    processName: String,
    packageName: String,
  )

  fun stopProfileableProcess(pid: Int)

  fun hasProfileableProcess(pid: Int): Boolean
}

/** Factory used by [FakeAdbControllerRule] to construct a [FakeAdbController] backend. */
fun interface FakeAdbControllerFactory {
  fun create(): FakeAdbController
}
