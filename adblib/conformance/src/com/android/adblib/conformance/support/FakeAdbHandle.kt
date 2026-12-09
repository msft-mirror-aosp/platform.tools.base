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
package com.android.adblib.conformance.support

import com.android.fakeadbserver.daemon.FakeAdbDaemonClient
import com.android.fakeadbserver.daemon.proto.AddMdnsServiceRequest
import com.android.fakeadbserver.daemon.proto.AwaitServerTerminationRequest
import com.android.fakeadbserver.daemon.proto.ConnectDeviceRequest
import com.android.fakeadbserver.daemon.proto.ControlRequest
import com.android.fakeadbserver.daemon.proto.CreateFileRequest
import com.android.fakeadbserver.daemon.proto.DeviceLogKind
import com.android.fakeadbserver.daemon.proto.DeviceStatus
import com.android.fakeadbserver.daemon.proto.DisconnectDeviceRequest
import com.android.fakeadbserver.daemon.proto.FailHostServiceRequest
import com.android.fakeadbserver.daemon.proto.FileKind
import com.android.fakeadbserver.daemon.proto.GetDeviceInfoRequest
import com.android.fakeadbserver.daemon.proto.GetDeviceLogsRequest
import com.android.fakeadbserver.daemon.proto.GetFeaturesRequest
import com.android.fakeadbserver.daemon.proto.GetFileRequest
import com.android.fakeadbserver.daemon.proto.GetFileResponse
import com.android.fakeadbserver.daemon.proto.GetGcPidsRequest
import com.android.fakeadbserver.daemon.proto.GetPortForwardersRequest
import com.android.fakeadbserver.daemon.proto.GetReceivedRequestsRequest
import com.android.fakeadbserver.daemon.proto.GetSyncSendRequestsRequest
import com.android.fakeadbserver.daemon.proto.HasClientRequest
import com.android.fakeadbserver.daemon.proto.HasProfileableProcessRequest
import com.android.fakeadbserver.daemon.proto.HostConnectionType
import com.android.fakeadbserver.daemon.proto.HostHandlerPreset
import com.android.fakeadbserver.daemon.proto.InstallHostHandlerPresetRequest
import com.android.fakeadbserver.daemon.proto.MdnsServiceType
import com.android.fakeadbserver.daemon.proto.PortForwarderInfo
import com.android.fakeadbserver.daemon.proto.RegisterNetworkDeviceRequest
import com.android.fakeadbserver.daemon.proto.RegisterStaticShellHandlerRequest
import com.android.fakeadbserver.daemon.proto.RemoveDeviceServiceRequest
import com.android.fakeadbserver.daemon.proto.RestartDeviceRequest
import com.android.fakeadbserver.daemon.proto.RestartServerRequest
import com.android.fakeadbserver.daemon.proto.RestoreDeviceServiceRequest
import com.android.fakeadbserver.daemon.proto.SetDelayStdoutRequest
import com.android.fakeadbserver.daemon.proto.SetDeviceStatusRequest
import com.android.fakeadbserver.daemon.proto.SetFeaturesRequest
import com.android.fakeadbserver.daemon.proto.SetMdnsEnabledRequest
import com.android.fakeadbserver.daemon.proto.ShellProtocol
import com.android.fakeadbserver.daemon.proto.StartClientRequest
import com.android.fakeadbserver.daemon.proto.StartProfileableProcessRequest
import com.android.fakeadbserver.daemon.proto.StartServerRequest
import com.android.fakeadbserver.daemon.proto.StopClientRequest
import com.android.fakeadbserver.daemon.proto.StopProfileableProcessRequest
import com.android.fakeadbserver.daemon.proto.StopServerRequest
import com.android.fakeadbserver.daemon.proto.SyncSendRequestInfo
import com.google.protobuf.ByteString

/**
 * Per-test handle to a fresh `FakeAdbServer` instance hosted inside `fakeadbserver_daemon`.
 *
 * Automatically starts a fresh server on construction and stops it on [close].
 */
class FakeAdbHandle(
  private val client: FakeAdbDaemonClient = FakeAdbDaemonClient.shared(),
  private val onPortChanged: (Int) -> Unit = {},
) : AutoCloseable {

  val serverId: Long

  @Volatile
  var port: Int
    private set

  @Volatile private var stopped = false

  init {
    val started = client.call(ControlRequest.newBuilder().setStartServer(StartServerRequest.getDefaultInstance())).startServer
    serverId = started.serverId
    port = started.port
  }

  fun features(): Set<String> =
    client
      .call(ControlRequest.newBuilder().setGetFeatures(GetFeaturesRequest.newBuilder().setServerId(serverId)))
      .stringList
      .valuesList
      .toSet()

  fun setFeatures(features: Collection<String>) {
    client.call(ControlRequest.newBuilder().setSetFeatures(SetFeaturesRequest.newBuilder().setServerId(serverId).addAllFeatures(features)))
  }

  fun setMdnsEnabled(enabled: Boolean) {
    client.call(ControlRequest.newBuilder().setSetMdnsEnabled(SetMdnsEnabledRequest.newBuilder().setServerId(serverId).setEnabled(enabled)))
  }

  fun installHostHandlerPreset(preset: HostHandlerPreset) {
    client.call(
      ControlRequest.newBuilder()
        .setInstallHostHandlerPreset(InstallHostHandlerPresetRequest.newBuilder().setServerId(serverId).setPreset(preset))
    )
  }

  fun failHostService(service: String, message: String) {
    client.call(
      ControlRequest.newBuilder()
        .setFailHostService(FailHostServiceRequest.newBuilder().setServerId(serverId).setService(service).setMessage(message))
    )
  }

  fun registerStaticShellHandler(
    protocol: ShellProtocol,
    command: String,
    argsEquals: String? = null,
    stdout: ByteArray = ByteArray(0),
    stderr: ByteArray = ByteArray(0),
    exitCode: Int = 0,
    writeOk: Boolean = true,
  ) {
    val req =
      RegisterStaticShellHandlerRequest.newBuilder()
        .setServerId(serverId)
        .setProtocol(protocol)
        .setCommand(command)
        .setStdout(ByteString.copyFrom(stdout))
        .setStderr(ByteString.copyFrom(stderr))
        .setExitCode(exitCode)
        .setWriteOk(writeOk)
    argsEquals?.let { req.setArgsEquals(it) }
    client.call(ControlRequest.newBuilder().setRegisterStaticShellHandler(req))
  }

  fun connectDevice(
    serial: String = "1234",
    manufacturer: String = "test1",
    model: String = "test2",
    release: String = "model",
    sdkMajor: Int = 23,
    sdkMinor: Int = 0,
    connectionType: HostConnectionType = HostConnectionType.HOST_CONNECTION_TYPE_USB,
    initialStatus: DeviceStatus = DeviceStatus.DEVICE_STATUS_ONLINE,
    isRoot: Boolean = false,
    maxSpeedMbps: Long = 0,
    negotiatedSpeedMbps: Long = 0,
  ): FakeDeviceHandle {
    val resp =
      client
        .call(
          ControlRequest.newBuilder()
            .setConnectDevice(
              ConnectDeviceRequest.newBuilder()
                .setServerId(serverId)
                .setSerial(serial)
                .setManufacturer(manufacturer)
                .setModel(model)
                .setRelease(release)
                .setSdkMajor(sdkMajor)
                .setSdkMinor(sdkMinor)
                .setConnectionType(connectionType)
                .setInitialStatus(initialStatus)
                .setIsRoot(isRoot)
                .setMaxSpeedMbps(maxSpeedMbps)
                .setNegotiatedSpeedMbps(negotiatedSpeedMbps)
            )
        )
        .connectDevice
    return FakeDeviceHandle(serial, resp.transportId)
  }

  fun disconnectDevice(serial: String) {
    client.call(
      ControlRequest.newBuilder().setDisconnectDevice(DisconnectDeviceRequest.newBuilder().setServerId(serverId).setSerial(serial))
    )
  }

  fun registerNetworkDevice(
    address: String,
    serial: String = "1234",
    manufacturer: String = "test1",
    model: String = "test2",
    release: String = "model",
    sdkMajor: Int = 23,
  ) {
    client.call(
      ControlRequest.newBuilder()
        .setRegisterNetworkDevice(
          RegisterNetworkDeviceRequest.newBuilder()
            .setServerId(serverId)
            .setAddress(address)
            .setSerial(serial)
            .setManufacturer(manufacturer)
            .setModel(model)
            .setRelease(release)
            .setSdkMajor(sdkMajor)
            .setConnectionType(HostConnectionType.HOST_CONNECTION_TYPE_NETWORK)
        )
    )
  }

  fun addMdnsService(
    instanceName: String,
    serviceName: String,
    host: String,
    port: Int,
    serviceType: MdnsServiceType,
    hostname: String? = null,
    deviceModel: String? = null,
    buildVersionSdkFull: String? = null,
    givenName: String? = null,
    serial: String? = null,
    mdnsServiceVersion: String? = null,
  ) {
    val req =
      AddMdnsServiceRequest.newBuilder()
        .setServerId(serverId)
        .setInstanceName(instanceName)
        .setServiceName(serviceName)
        .setHost(host)
        .setPort(port)
        .setServiceType(serviceType)
    hostname?.let { req.setHostname(it) }
    deviceModel?.let { req.setDeviceModel(it) }
    buildVersionSdkFull?.let { req.setBuildVersionSdkFull(it) }
    givenName?.let { req.setGivenName(it) }
    serial?.let { req.setSerial(it) }
    mdnsServiceVersion?.let { req.setMdnsServiceVersion(it) }
    client.call(ControlRequest.newBuilder().setAddMdnsService(req))
  }

  fun receivedRequests(): List<String> {
    return client
      .call(ControlRequest.newBuilder().setGetReceivedRequests(GetReceivedRequestsRequest.newBuilder().setServerId(serverId)))
      .stringList
      .valuesList
  }

  fun stop() {
    if (stopped) return
    stopped = true
    client.call(ControlRequest.newBuilder().setStopServer(StopServerRequest.newBuilder().setServerId(serverId)))
  }

  fun restart(): Int {
    val newPort =
      client.call(ControlRequest.newBuilder().setRestartServer(RestartServerRequest.newBuilder().setServerId(serverId))).restartServer.port
    port = newPort
    onPortChanged(newPort)
    return newPort
  }

  fun awaitTermination(timeoutMs: Long = 30_000L) {
    client.call(
      ControlRequest.newBuilder()
        .setAwaitServerTermination(AwaitServerTerminationRequest.newBuilder().setServerId(serverId).setTimeoutMs(timeoutMs))
    )
  }

  override fun close() {
    stop()
    runCatching { awaitTermination(5_000L) }
  }

  inner class FakeDeviceHandle(val serial: String, val initialTransportId: Int) {
    private fun info() =
      client
        .call(ControlRequest.newBuilder().setGetDeviceInfo(GetDeviceInfoRequest.newBuilder().setServerId(serverId).setSerial(serial)))
        .deviceInfo
        .also { info ->
          if (!info.exists) {
            throw NoSuchElementException("Device '$serial' not found on server $serverId")
          }
        }

    val transportId: Int
      get() = info().transportId

    val status: DeviceStatus
      get() = info().status

    val isRoot: Boolean
      get() = info().isRoot

    fun restart(isRoot: Boolean? = null): Int {
      val req = RestartDeviceRequest.newBuilder().setServerId(serverId).setSerial(serial)
      isRoot?.let { req.setIsRoot(it) }
      val tid = client.call(ControlRequest.newBuilder().setRestartDevice(req)).restartDevice.transportId
      setStatus(DeviceStatus.DEVICE_STATUS_ONLINE)
      return tid
    }

    fun startClient(
      pid: Int,
      userId: Int = 0,
      uid: Int = 0,
      processName: String,
      packageName: String = processName,
      isWaiting: Boolean = false,
    ) {
      client.call(
        ControlRequest.newBuilder()
          .setStartClient(
            StartClientRequest.newBuilder()
              .setServerId(serverId)
              .setSerial(serial)
              .setPid(pid)
              .setUserId(userId)
              .setUid(uid)
              .setProcessName(processName)
              .setPackageName(packageName)
              .setIsWaiting(isWaiting)
          )
      )
    }

    fun stopClient(pid: Int) {
      client.call(
        ControlRequest.newBuilder().setStopClient(StopClientRequest.newBuilder().setServerId(serverId).setSerial(serial).setPid(pid))
      )
    }

    fun hasClient(pid: Int): Boolean =
      client
        .call(ControlRequest.newBuilder().setHasClient(HasClientRequest.newBuilder().setServerId(serverId).setSerial(serial).setPid(pid)))
        .boolValue
        .value

    fun startProfileableProcess(
      pid: Int,
      architecture: String = "x86",
      userId: Int = 0,
      uid: Int = 10,
      processName: String = "",
      packageName: String = processName,
    ) {
      client.call(
        ControlRequest.newBuilder()
          .setStartProfileableProcess(
            StartProfileableProcessRequest.newBuilder()
              .setServerId(serverId)
              .setSerial(serial)
              .setPid(pid)
              .setArchitecture(architecture)
              .setUserId(userId)
              .setUid(uid)
              .setProcessName(processName)
              .setPackageName(packageName)
          )
      )
    }

    fun stopProfileableProcess(pid: Int) {
      client.call(
        ControlRequest.newBuilder()
          .setStopProfileableProcess(StopProfileableProcessRequest.newBuilder().setServerId(serverId).setSerial(serial).setPid(pid))
      )
    }

    fun hasProfileableProcess(pid: Int): Boolean =
      client
        .call(
          ControlRequest.newBuilder()
            .setHasProfileableProcess(HasProfileableProcessRequest.newBuilder().setServerId(serverId).setSerial(serial).setPid(pid))
        )
        .boolValue
        .value

    fun setStatus(status: DeviceStatus) {
      client.call(
        ControlRequest.newBuilder()
          .setSetDeviceStatus(SetDeviceStatusRequest.newBuilder().setServerId(serverId).setSerial(serial).setStatus(status))
      )
    }

    fun setDelayStdout(delayMs: Long) {
      client.call(
        ControlRequest.newBuilder()
          .setSetDelayStdout(SetDelayStdoutRequest.newBuilder().setServerId(serverId).setSerial(serial).setDelayMs(delayMs))
      )
    }

    fun portForwarders(reverse: Boolean = false): List<PortForwarderInfo> =
      client
        .call(
          ControlRequest.newBuilder()
            .setGetPortForwarders(GetPortForwardersRequest.newBuilder().setServerId(serverId).setSerial(serial).setReverse(reverse))
        )
        .portForwarders
        .forwardersList

    fun logs(kind: DeviceLogKind): List<String> =
      client
        .call(
          ControlRequest.newBuilder()
            .setGetDeviceLogs(GetDeviceLogsRequest.newBuilder().setServerId(serverId).setSerial(serial).setKind(kind))
        )
        .stringList
        .valuesList

    fun gcPids(): List<Int> =
      client
        .call(ControlRequest.newBuilder().setGetGcPids(GetGcPidsRequest.newBuilder().setServerId(serverId).setSerial(serial)))
        .intList
        .valuesList

    fun removeService(serviceName: String) {
      client.call(
        ControlRequest.newBuilder()
          .setRemoveDeviceService(
            RemoveDeviceServiceRequest.newBuilder().setServerId(serverId).setSerial(serial).setServiceName(serviceName)
          )
      )
    }

    fun restoreService(serviceName: String) {
      client.call(
        ControlRequest.newBuilder()
          .setRestoreDeviceService(
            RestoreDeviceServiceRequest.newBuilder().setServerId(serverId).setSerial(serial).setServiceName(serviceName)
          )
      )
    }

    fun createFile(
      path: String,
      permission: Int,
      modifiedDateSecs: Int,
      bytes: ByteArray,
      kind: FileKind = FileKind.FILE_KIND_FILE,
    ) {
      client.call(
        ControlRequest.newBuilder()
          .setCreateFile(
            CreateFileRequest.newBuilder()
              .setServerId(serverId)
              .setSerial(serial)
              .setPath(path)
              .setPermission(permission)
              .setModifiedDate(modifiedDateSecs)
              .setBytes(ByteString.copyFrom(bytes))
              .setKind(kind)
          )
      )
    }

    fun getFile(path: String): GetFileResponse =
      client
        .call(ControlRequest.newBuilder().setGetFile(GetFileRequest.newBuilder().setServerId(serverId).setSerial(serial).setPath(path)))
        .file

    fun syncSendRequests(): List<SyncSendRequestInfo> =
      client
        .call(
          ControlRequest.newBuilder()
            .setGetSyncSendRequests(GetSyncSendRequestsRequest.newBuilder().setServerId(serverId).setSerial(serial))
        )
        .syncSendRequests
        .requestsList
  }
}
