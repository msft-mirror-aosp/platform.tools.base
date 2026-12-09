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
import com.android.fakeadbserver.DeviceState
import com.android.fakeadbserver.DeviceState.DeviceStatus
import com.android.fakeadbserver.DeviceState.HostConnectionType
import com.android.fakeadbserver.FAKE_ADB_SERVER_EXECUTOR_TIMEOUT_MS
import com.android.fakeadbserver.FakeAdbServer
import com.android.fakeadbserver.MdnsService
import com.android.fakeadbserver.PortForwarder
import com.android.fakeadbserver.ShellProtocolType
import com.android.fakeadbserver.SyncSendRequest
import com.android.fakeadbserver.devicecommandhandlers.DeviceCommandHandler
import com.android.fakeadbserver.hostcommandhandlers.FaultyVersionCommandHandler
import com.android.fakeadbserver.services.ActivityManager
import com.android.fakeadbserver.services.PackageManager
import com.android.fakeadbserver.services.ShellCommandOutput
import com.android.fakeadbserver.services.StatusWriter
import com.android.fakeadbserver.shellcommandhandlers.SimpleShellHandler
import com.android.sdklib.AndroidApiLevel
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope

/** In-process [FakeAdbController] backed directly by [FakeAdbServerProvider]. */
class InProcessFakeAdbController : FakeAdbController {

  private val provider = FakeAdbServerProvider().buildDefault().start()
  private val receivedRequestsPrefix = mutableListOf<String>()

  override val port: Int
    get() = provider.port

  override val channelProvider: FakeAdbServerProvider.TestingChannelProvider
    get() = provider.channelProvider

  override var features: Set<String>
    get() = provider.fakeAdbServer.features
    set(value) {
      provider.fakeAdbServer.features = value
    }

  override var mdnsEnabled: Boolean
    get() = provider.fakeAdbServer.mdnsEnabled
    set(value) {
      provider.fakeAdbServer.mdnsEnabled = value
    }

  override fun installHostHandlerPreset(preset: FakeAdbController.HostHandlerPreset) {
    when (preset) {
      FakeAdbController.HostHandlerPreset.FAULTY_VERSION -> provider.fakeAdbServer.addHostHandler(FaultyVersionCommandHandler())
    }
  }

  override fun registerStaticShellHandler(
    protocol: ShellProtocolType,
    command: String,
    argsEquals: String?,
    stdout: ByteArray,
    stderr: ByteArray,
    exitCode: Int,
    writeOk: Boolean,
  ) {
    val stdoutCopy = stdout.copyOf()
    val stderrCopy = stderr.copyOf()
    val expectedCommand = command
    val handler: DeviceCommandHandler =
      if (!writeOk) {
        object : DeviceCommandHandler(protocol.command) {
          override fun accept(
            server: FakeAdbServer,
            socketScope: CoroutineScope,
            socket: Socket,
            device: DeviceState,
            command: String,
            args: String,
            statusWriter: StatusWriter,
            shellCommandOutputProvider: (() -> ShellCommandOutput)?,
          ): Boolean {
            if (this.command != command) return false
            if (protocol == ShellProtocolType.EXEC && device.buildVersionSdk.majorVersion < 21) return false
            if (protocol == ShellProtocolType.SHELL_V2 && device.buildVersionSdk.majorVersion < 24) return false
            val split = args.trim().split(" ", limit = 2)
            val shellCommand = split[0]
            val shellCommandArgs = if (split.size > 1) split[1] else null
            if (shellCommand != expectedCommand) return false
            if (argsEquals != null && shellCommandArgs != argsEquals) return false
            statusWriter.writeFail()
            return true
          }
        }
      } else {
        object : SimpleShellHandler(protocol, command) {
          override fun shouldExecute(shellCommand: String, shellCommandArgs: String?): Boolean {
            if (!super.shouldExecute(shellCommand, shellCommandArgs)) return false
            return argsEquals == null || shellCommandArgs == argsEquals
          }

          override fun execute(
            fakeAdbServer: FakeAdbServer,
            statusWriter: StatusWriter,
            shellCommandOutput: ShellCommandOutput,
            device: DeviceState,
            shellCommand: String,
            shellCommandArgs: String?,
          ) {
            statusWriter.writeOk()
            if (stdoutCopy.isNotEmpty()) {
              shellCommandOutput.writeStdout(stdoutCopy)
            }
            if (stderrCopy.isNotEmpty()) {
              shellCommandOutput.writeStderr(stderrCopy)
            }
            if (exitCode != 0 || protocol == ShellProtocolType.SHELL_V2) {
              shellCommandOutput.writeExitCode(exitCode)
            }
          }
        }
      }
    provider.fakeAdbServer.handlers.add(0, handler)
  }

  override fun receivedRequests(): List<String> =
    if (receivedRequestsPrefix.isEmpty()) {
      provider.fakeAdbServer.receivedRequests
    } else {
      receivedRequestsPrefix + provider.fakeAdbServer.receivedRequests
    }

  override fun connectDevice(
    deviceId: String,
    manufacturer: String,
    deviceModel: String,
    release: String,
    sdk: AndroidApiLevel,
    hostConnectionType: HostConnectionType,
    isRoot: Boolean,
    maxSpeedMbps: Long,
    negotiatedSpeedMbps: Long,
  ): FakeDeviceController {
    provider.connectDevice(
      deviceId = deviceId,
      manufacturer = manufacturer,
      deviceModel = deviceModel,
      release = release,
      sdk = sdk,
      hostConnectionType = hostConnectionType,
      isRoot = isRoot,
      maxSpeedMbps = maxSpeedMbps,
      negotiatedSpeedMbps = negotiatedSpeedMbps,
    )
    return InProcessFakeDeviceController(deviceId)
  }

  override fun disconnectDevice(deviceId: String) {
    provider.fakeAdbServer.disconnectDevice(deviceId).get(FAKE_ADB_SERVER_EXECUTOR_TIMEOUT_MS, TimeUnit.MILLISECONDS)
  }

  override fun device(serialNumber: String): FakeDeviceController {
    requireDeviceState(serialNumber)
    return InProcessFakeDeviceController(serialNumber)
  }

  override fun registerNetworkDevice(
    address: String,
    deviceId: String,
    manufacturer: String,
    deviceModel: String,
    release: String,
    sdk: AndroidApiLevel,
  ) {
    provider.registerNetworkDevice(address, deviceId, manufacturer, deviceModel, release, sdk)
  }

  override fun addMdnsService(service: MdnsService) {
    provider.addMdnsService(service)
  }

  override fun stop() {
    provider.stop()
  }

  override fun restart() {
    val oldServer = provider.fakeAdbServer
    val oldFeatures = oldServer.features
    val oldMdnsEnabled = oldServer.mdnsEnabled
    provider.restart()
    receivedRequestsPrefix.addAll(oldServer.receivedRequests)
    provider.fakeAdbServer.features = oldFeatures
    provider.fakeAdbServer.mdnsEnabled = oldMdnsEnabled
  }

  override fun awaitTermination() {
    provider.awaitTermination()
  }

  override fun createChannelProvider(host: AdbSessionHost): FakeAdbServerProvider.TestingChannelProvider =
    provider.createChannelProvider(host)

  override fun close() {
    provider.close()
  }

  private fun requireDeviceState(serialNumber: String): DeviceState {
    return provider.fakeAdbServer.deviceListCopy.get(FAKE_ADB_SERVER_EXECUTOR_TIMEOUT_MS, TimeUnit.MILLISECONDS).first {
      it.deviceId == serialNumber
    }
  }

  private inner class InProcessFakeDeviceController(override val deviceId: String) : FakeDeviceController {

    private fun current(): DeviceState = requireDeviceState(deviceId)

    override val transportId: Int
      get() = current().transportId

    override var deviceStatus: DeviceStatus
      get() = current().deviceStatus
      set(value) {
        current().deviceStatus = value
      }

    override val isRoot: Boolean
      get() = current().isRoot

    override var delayStdout: Duration
      get() = current().delayStdout
      set(value) {
        current().delayStdout = value
      }

    override suspend fun restart(isRoot: Boolean?) {
      provider.fakeAdbServer
        .restartDeviceAsync(current()) { cfg ->
          if (isRoot != null) cfg.copy(isRoot = isRoot) else cfg
        }
        .await()
    }

    override fun removeService(serviceName: String) {
      current().serviceManager.removeService(serviceName)
    }

    override fun restoreService(serviceName: String) {
      val state = current()
      when (serviceName) {
        ActivityManager.SERVICE_NAME -> state.serviceManager.setService(ActivityManager.SERVICE_NAME, ActivityManager(state))
        PackageManager.SERVICE_NAME -> state.serviceManager.setService(PackageManager.SERVICE_NAME, PackageManager(state))
        else -> throw IllegalArgumentException("Unsupported service to restore: $serviceName")
      }
    }

    override fun createFile(file: DeviceFileState) {
      current().createFile(file)
    }

    override fun getFile(path: String): DeviceFileState? = current().getFile(path)

    override val syncSendRequests: List<SyncSendRequest>
      get() = current().syncSendRequests

    override val amLogs: List<String>
      get() = current().amLogs

    override val pmLogs: List<String>
      get() = current().pmLogs

    override val cmdLogs: List<String>
      get() = current().cmdLogs

    override val abbLogs: List<String>
      get() = current().abbLogs

    override val gcPids: List<Int>
      get() = current().gcPids

    override val allPortForwarders: Map<Int, PortForwarder>
      get() = current().allPortForwarders

    override val allReversePortForwarders: Map<Int, PortForwarder>
      get() = current().allReversePortForwarders

    override fun startClient(
      pid: Int,
      userId: Int,
      uid: Int,
      processName: String,
      packageName: String,
      isWaiting: Boolean,
    ) {
      current().startClient(pid, userId, uid, processName, packageName, isWaiting)
    }

    override fun stopClient(pid: Int) {
      current().stopClient(pid)
    }

    override fun hasClient(pid: Int): Boolean = current().getClient(pid) != null

    override fun startProfileableProcess(
      pid: Int,
      architecture: String,
      userId: Int,
      uid: Int,
      processName: String,
      packageName: String,
    ) {
      current().startProfileableProcess(pid, architecture, userId, uid, processName, packageName)
    }

    override fun stopProfileableProcess(pid: Int) {
      current().stopProfileableProcess(pid)
    }

    override fun hasProfileableProcess(pid: Int): Boolean = current().getProfileableProcess(pid) != null
  }
}
