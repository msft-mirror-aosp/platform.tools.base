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
package com.android.adblib.testingutils.daemon

import com.android.adblib.AdbSessionHost
import com.android.adblib.testingutils.FakeAdbController
import com.android.adblib.testingutils.FakeAdbControllerFactory
import com.android.adblib.testingutils.FakeAdbServerProvider
import com.android.adblib.testingutils.FakeDeviceController
import com.android.fakeadbserver.DeviceFileState
import com.android.fakeadbserver.DeviceState.DeviceStatus
import com.android.fakeadbserver.DeviceState.HostConnectionType
import com.android.fakeadbserver.MdnsService
import com.android.fakeadbserver.PortForwarder
import com.android.fakeadbserver.ServiceType
import com.android.fakeadbserver.ShellProtocolType
import com.android.fakeadbserver.SyncSendRequest
import com.android.fakeadbserver.daemon.FakeAdbDaemonClient
import com.android.fakeadbserver.daemon.proto.AddMdnsServiceRequest
import com.android.fakeadbserver.daemon.proto.AwaitServerTerminationRequest
import com.android.fakeadbserver.daemon.proto.ConnectDeviceRequest
import com.android.fakeadbserver.daemon.proto.ControlRequest
import com.android.fakeadbserver.daemon.proto.CreateFileRequest
import com.android.fakeadbserver.daemon.proto.DeviceLogKind
import com.android.fakeadbserver.daemon.proto.DeviceStatus as ProtoDeviceStatus
import com.android.fakeadbserver.daemon.proto.DisconnectDeviceRequest
import com.android.fakeadbserver.daemon.proto.FileKind
import com.android.fakeadbserver.daemon.proto.GetDeviceInfoRequest
import com.android.fakeadbserver.daemon.proto.GetDeviceLogsRequest
import com.android.fakeadbserver.daemon.proto.GetFeaturesRequest
import com.android.fakeadbserver.daemon.proto.GetFileRequest
import com.android.fakeadbserver.daemon.proto.GetGcPidsRequest
import com.android.fakeadbserver.daemon.proto.GetPortForwardersRequest
import com.android.fakeadbserver.daemon.proto.GetReceivedRequestsRequest
import com.android.fakeadbserver.daemon.proto.GetSyncSendRequestsRequest
import com.android.fakeadbserver.daemon.proto.HasClientRequest
import com.android.fakeadbserver.daemon.proto.HasProfileableProcessRequest
import com.android.fakeadbserver.daemon.proto.HostConnectionType as ProtoHostConnectionType
import com.android.fakeadbserver.daemon.proto.HostHandlerPreset as ProtoHostHandlerPreset
import com.android.fakeadbserver.daemon.proto.InstallHostHandlerPresetRequest
import com.android.fakeadbserver.daemon.proto.MdnsServiceType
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
import com.android.sdklib.AndroidApiLevel
import com.google.protobuf.ByteString
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** [FakeAdbControllerFactory] backed by the shared `fakeadbserver_daemon` subprocess. */
class DaemonFakeAdbControllerFactory : FakeAdbControllerFactory {
  override fun create(): FakeAdbController = DaemonFakeAdbController(FakeAdbDaemonClient.shared())
}

/** Out-of-process [FakeAdbController] communicating with `fakeadbserver_daemon`. */
class DaemonFakeAdbController(private val client: FakeAdbDaemonClient) : FakeAdbController {

  private val serverId: Long

  @Volatile private var currentPort: Int

  @Volatile private var cachedMdnsEnabled: Boolean = true

  private var _lastChannelProvider: FakeAdbServerProvider.TestingChannelProvider? = null

  init {
    val started = client.call(ControlRequest.newBuilder().setStartServer(StartServerRequest.getDefaultInstance())).startServer
    serverId = started.serverId
    currentPort = started.port
  }

  override val port: Int
    get() = currentPort

  override val channelProvider: FakeAdbServerProvider.TestingChannelProvider
    get() = _lastChannelProvider ?: throw IllegalStateException("Channel provider not initialized")

  override var features: Set<String>
    get() =
      client
        .call(ControlRequest.newBuilder().setGetFeatures(GetFeaturesRequest.newBuilder().setServerId(serverId)))
        .stringList
        .valuesList
        .toSet()
    set(value) {
      client.call(ControlRequest.newBuilder().setSetFeatures(SetFeaturesRequest.newBuilder().setServerId(serverId).addAllFeatures(value)))
    }

  override var mdnsEnabled: Boolean
    get() = cachedMdnsEnabled
    set(value) {
      client.call(ControlRequest.newBuilder().setSetMdnsEnabled(SetMdnsEnabledRequest.newBuilder().setServerId(serverId).setEnabled(value)))
      cachedMdnsEnabled = value
    }

  override fun installHostHandlerPreset(preset: FakeAdbController.HostHandlerPreset) {
    val protoPreset =
      when (preset) {
        FakeAdbController.HostHandlerPreset.FAULTY_VERSION -> ProtoHostHandlerPreset.HOST_HANDLER_PRESET_FAULTY_VERSION
      }
    client.call(
      ControlRequest.newBuilder()
        .setInstallHostHandlerPreset(InstallHostHandlerPresetRequest.newBuilder().setServerId(serverId).setPreset(protoPreset))
    )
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
    val req =
      RegisterStaticShellHandlerRequest.newBuilder()
        .setServerId(serverId)
        .setProtocol(protocol.toProto())
        .setCommand(command)
        .setStdout(ByteString.copyFrom(stdout))
        .setStderr(ByteString.copyFrom(stderr))
        .setExitCode(exitCode)
        .setWriteOk(writeOk)
    if (argsEquals != null) {
      req.setArgsEquals(argsEquals)
    }
    client.call(ControlRequest.newBuilder().setRegisterStaticShellHandler(req))
  }

  override fun receivedRequests(): List<String> =
    client
      .call(ControlRequest.newBuilder().setGetReceivedRequests(GetReceivedRequestsRequest.newBuilder().setServerId(serverId)))
      .stringList
      .valuesList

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
    client.call(
      ControlRequest.newBuilder()
        .setConnectDevice(
          ConnectDeviceRequest.newBuilder()
            .setServerId(serverId)
            .setSerial(deviceId)
            .setManufacturer(manufacturer)
            .setModel(deviceModel)
            .setRelease(release)
            .setSdkMajor(sdk.majorVersion)
            .setSdkMinor(sdk.minorVersion)
            .setConnectionType(hostConnectionType.toProto())
            .setIsRoot(isRoot)
            .setMaxSpeedMbps(maxSpeedMbps)
            .setNegotiatedSpeedMbps(negotiatedSpeedMbps)
            .setInitialStatus(ProtoDeviceStatus.DEVICE_STATUS_ONLINE)
        )
    )
    return DaemonFakeDeviceController(deviceId)
  }

  override fun disconnectDevice(deviceId: String) {
    client.call(
      ControlRequest.newBuilder().setDisconnectDevice(DisconnectDeviceRequest.newBuilder().setServerId(serverId).setSerial(deviceId))
    )
  }

  override fun device(serialNumber: String): FakeDeviceController {
    val info =
      client
        .call(ControlRequest.newBuilder().setGetDeviceInfo(GetDeviceInfoRequest.newBuilder().setServerId(serverId).setSerial(serialNumber)))
        .deviceInfo
    if (!info.exists) {
      throw NoSuchElementException("Device '$serialNumber' not found on server $serverId")
    }
    return DaemonFakeDeviceController(serialNumber)
  }

  override fun registerNetworkDevice(
    address: String,
    deviceId: String,
    manufacturer: String,
    deviceModel: String,
    release: String,
    sdk: AndroidApiLevel,
  ) {
    client.call(
      ControlRequest.newBuilder()
        .setRegisterNetworkDevice(
          RegisterNetworkDeviceRequest.newBuilder()
            .setServerId(serverId)
            .setAddress(address)
            .setSerial(deviceId)
            .setManufacturer(manufacturer)
            .setModel(deviceModel)
            .setRelease(release)
            .setSdkMajor(sdk.majorVersion)
            .setSdkMinor(sdk.minorVersion)
            .setConnectionType(ProtoHostConnectionType.HOST_CONNECTION_TYPE_NETWORK)
        )
    )
  }

  override fun addMdnsService(service: MdnsService) {
    val req =
      AddMdnsServiceRequest.newBuilder()
        .setServerId(serverId)
        .setInstanceName(service.instanceName)
        .setServiceName(service.serviceName)
        .setHost(service.deviceAddress.hostString)
        .setPort(service.deviceAddress.port)
        .setServiceType(service.serviceType.toProto())
    service.hostname?.let { req.setHostname(it) }
    service.deviceModel?.let { req.setDeviceModel(it) }
    service.buildVersionSdkFull?.let { req.setBuildVersionSdkFull(it) }
    service.givenName?.let { req.setGivenName(it) }
    service.serial?.let { req.setSerial(it) }
    service.mdnsServiceVersion?.let { req.setMdnsServiceVersion(it) }
    client.call(ControlRequest.newBuilder().setAddMdnsService(req))
  }

  override fun stop() {
    client.call(ControlRequest.newBuilder().setStopServer(StopServerRequest.newBuilder().setServerId(serverId)))
  }

  override fun restart() {
    val restarted =
      client.call(ControlRequest.newBuilder().setRestartServer(RestartServerRequest.newBuilder().setServerId(serverId))).restartServer
    currentPort = restarted.port
  }

  override fun awaitTermination() {
    client.call(ControlRequest.newBuilder().setAwaitServerTermination(AwaitServerTerminationRequest.newBuilder().setServerId(serverId)))
  }

  override fun createChannelProvider(host: AdbSessionHost): FakeAdbServerProvider.TestingChannelProvider {
    return FakeAdbServerProvider.TestingChannelProvider(host, portSupplier = { port }).also {
      _lastChannelProvider = it
    }
  }

  override fun close() {
    stop()
  }

  private inner class DaemonFakeDeviceController(override val deviceId: String) : FakeDeviceController {

    private fun fetchInfo() =
      client
        .call(ControlRequest.newBuilder().setGetDeviceInfo(GetDeviceInfoRequest.newBuilder().setServerId(serverId).setSerial(deviceId)))
        .deviceInfo
        .also { info ->
          if (!info.exists) {
            throw NoSuchElementException("Device '$deviceId' not found on server $serverId")
          }
        }

    override val transportId: Int
      get() = fetchInfo().transportId

    override var deviceStatus: DeviceStatus
      get() = fetchInfo().status.toFake()
      set(value) {
        client.call(
          ControlRequest.newBuilder()
            .setSetDeviceStatus(SetDeviceStatusRequest.newBuilder().setServerId(serverId).setSerial(deviceId).setStatus(value.toProto()))
        )
      }

    override val isRoot: Boolean
      get() = fetchInfo().isRoot

    override var delayStdout: Duration
      get() = fetchInfo().delayStdoutMs.milliseconds
      set(value) {
        client.call(
          ControlRequest.newBuilder()
            .setSetDelayStdout(
              SetDelayStdoutRequest.newBuilder().setServerId(serverId).setSerial(deviceId).setDelayMs(value.inWholeMilliseconds)
            )
        )
      }

    override suspend fun restart(isRoot: Boolean?) {
      withContext(Dispatchers.IO) {
        val req = RestartDeviceRequest.newBuilder().setServerId(serverId).setSerial(deviceId)
        if (isRoot != null) {
          req.setIsRoot(isRoot)
        }
        client.call(ControlRequest.newBuilder().setRestartDevice(req))
      }
    }

    override fun removeService(serviceName: String) {
      client.call(
        ControlRequest.newBuilder()
          .setRemoveDeviceService(
            RemoveDeviceServiceRequest.newBuilder().setServerId(serverId).setSerial(deviceId).setServiceName(serviceName)
          )
      )
    }

    override fun restoreService(serviceName: String) {
      client.call(
        ControlRequest.newBuilder()
          .setRestoreDeviceService(
            RestoreDeviceServiceRequest.newBuilder().setServerId(serverId).setSerial(deviceId).setServiceName(serviceName)
          )
      )
    }

    override fun createFile(file: DeviceFileState) {
      val kind =
        when (file.kind) {
          DeviceFileState.Kind.File -> FileKind.FILE_KIND_FILE
          DeviceFileState.Kind.Directory -> FileKind.FILE_KIND_DIRECTORY
        }
      client.call(
        ControlRequest.newBuilder()
          .setCreateFile(
            CreateFileRequest.newBuilder()
              .setServerId(serverId)
              .setSerial(deviceId)
              .setPath(file.path)
              .setPermission(file.permission)
              .setModifiedDate(file.modifiedDate)
              .setBytes(ByteString.copyFrom(file.bytes))
              .setKind(kind)
          )
      )
    }

    override fun getFile(path: String): DeviceFileState? {
      val resp =
        client
          .call(ControlRequest.newBuilder().setGetFile(GetFileRequest.newBuilder().setServerId(serverId).setSerial(deviceId).setPath(path)))
          .file
      if (!resp.exists) return null
      val kind =
        when (resp.kind) {
          FileKind.FILE_KIND_DIRECTORY -> DeviceFileState.Kind.Directory
          else -> DeviceFileState.Kind.File
        }
      return DeviceFileState(
        path = resp.path,
        permission = resp.permission,
        modifiedDate = resp.modifiedDate,
        bytes = resp.bytes.toByteArray(),
        kind = kind,
      )
    }

    override val syncSendRequests: List<SyncSendRequest>
      get() =
        client
          .call(
            ControlRequest.newBuilder()
              .setGetSyncSendRequests(GetSyncSendRequestsRequest.newBuilder().setServerId(serverId).setSerial(deviceId))
          )
          .syncSendRequests
          .requestsList
          .map { info ->
            SyncSendRequest(
              requestId = info.requestId,
              path = info.path,
              mode = info.mode,
              flags = info.flags,
              dataPacketSizes = info.dataPacketSizesList.toList(),
              payload = info.payload.toByteArray(),
            )
          }

    private fun getLogs(kind: DeviceLogKind): List<String> =
      client
        .call(
          ControlRequest.newBuilder()
            .setGetDeviceLogs(GetDeviceLogsRequest.newBuilder().setServerId(serverId).setSerial(deviceId).setKind(kind))
        )
        .stringList
        .valuesList

    override val amLogs: List<String>
      get() = getLogs(DeviceLogKind.DEVICE_LOG_KIND_AM)

    override val pmLogs: List<String>
      get() = getLogs(DeviceLogKind.DEVICE_LOG_KIND_PM)

    override val cmdLogs: List<String>
      get() = getLogs(DeviceLogKind.DEVICE_LOG_KIND_CMD)

    override val abbLogs: List<String>
      get() = getLogs(DeviceLogKind.DEVICE_LOG_KIND_ABB)

    override val gcPids: List<Int>
      get() =
        client
          .call(ControlRequest.newBuilder().setGetGcPids(GetGcPidsRequest.newBuilder().setServerId(serverId).setSerial(deviceId)))
          .intList
          .valuesList

    private fun getForwarders(reverse: Boolean): Map<Int, PortForwarder> {
      val list =
        client
          .call(
            ControlRequest.newBuilder()
              .setGetPortForwarders(GetPortForwardersRequest.newBuilder().setServerId(serverId).setSerial(deviceId).setReverse(reverse))
          )
          .portForwarders
          .forwardersList
      val result = LinkedHashMap<Int, PortForwarder>(list.size)
      for (info in list) {
        val forwarder =
          when {
            info.hasDestinationUnixDomain() -> PortForwarder.createUnixForwarder(info.sourcePort, info.destinationUnixDomain)
            info.destinationJdwpPid != PortForwarder.INVALID_PORT ->
              PortForwarder.createJdwpForwarder(info.sourcePort, info.destinationJdwpPid)
            else -> PortForwarder.createPortForwarder(info.sourcePort, info.destinationPort)
          }
        result[info.sourcePort] = forwarder
      }
      return result
    }

    override val allPortForwarders: Map<Int, PortForwarder>
      get() = getForwarders(reverse = false)

    override val allReversePortForwarders: Map<Int, PortForwarder>
      get() = getForwarders(reverse = true)

    override fun startClient(
      pid: Int,
      userId: Int,
      uid: Int,
      processName: String,
      packageName: String,
      isWaiting: Boolean,
    ) {
      client.call(
        ControlRequest.newBuilder()
          .setStartClient(
            StartClientRequest.newBuilder()
              .setServerId(serverId)
              .setSerial(deviceId)
              .setPid(pid)
              .setUserId(userId)
              .setUid(uid)
              .setProcessName(processName)
              .setPackageName(packageName)
              .setIsWaiting(isWaiting)
          )
      )
    }

    override fun stopClient(pid: Int) {
      client.call(
        ControlRequest.newBuilder().setStopClient(StopClientRequest.newBuilder().setServerId(serverId).setSerial(deviceId).setPid(pid))
      )
    }

    override fun hasClient(pid: Int): Boolean =
      client
        .call(ControlRequest.newBuilder().setHasClient(HasClientRequest.newBuilder().setServerId(serverId).setSerial(deviceId).setPid(pid)))
        .boolValue
        .value

    override fun startProfileableProcess(
      pid: Int,
      architecture: String,
      userId: Int,
      uid: Int,
      processName: String,
      packageName: String,
    ) {
      client.call(
        ControlRequest.newBuilder()
          .setStartProfileableProcess(
            StartProfileableProcessRequest.newBuilder()
              .setServerId(serverId)
              .setSerial(deviceId)
              .setPid(pid)
              .setArchitecture(architecture)
              .setUserId(userId)
              .setUid(uid)
              .setProcessName(processName)
              .setPackageName(packageName)
          )
      )
    }

    override fun stopProfileableProcess(pid: Int) {
      client.call(
        ControlRequest.newBuilder()
          .setStopProfileableProcess(StopProfileableProcessRequest.newBuilder().setServerId(serverId).setSerial(deviceId).setPid(pid))
      )
    }

    override fun hasProfileableProcess(pid: Int): Boolean =
      client
        .call(
          ControlRequest.newBuilder()
            .setHasProfileableProcess(HasProfileableProcessRequest.newBuilder().setServerId(serverId).setSerial(deviceId).setPid(pid))
        )
        .boolValue
        .value
  }
}

private fun HostConnectionType.toProto(): ProtoHostConnectionType =
  when (this) {
    HostConnectionType.USB -> ProtoHostConnectionType.HOST_CONNECTION_TYPE_USB
    HostConnectionType.LOCAL -> ProtoHostConnectionType.HOST_CONNECTION_TYPE_LOCAL
    HostConnectionType.NETWORK -> ProtoHostConnectionType.HOST_CONNECTION_TYPE_NETWORK
  }

private fun DeviceStatus.toProto(): ProtoDeviceStatus =
  when (this) {
    DeviceStatus.ANY -> ProtoDeviceStatus.DEVICE_STATUS_ANY
    DeviceStatus.CONNECTING -> ProtoDeviceStatus.DEVICE_STATUS_CONNECTING
    DeviceStatus.AUTHORIZING -> ProtoDeviceStatus.DEVICE_STATUS_AUTHORIZING
    DeviceStatus.NOPERMISSION -> ProtoDeviceStatus.DEVICE_STATUS_NOPERMISSION
    DeviceStatus.DETACHED -> ProtoDeviceStatus.DEVICE_STATUS_DETACHED
    DeviceStatus.HOST -> ProtoDeviceStatus.DEVICE_STATUS_HOST
    DeviceStatus.RESCUE -> ProtoDeviceStatus.DEVICE_STATUS_RESCUE
    DeviceStatus.UNRECOGNIZED -> ProtoDeviceStatus.DEVICE_STATUS_UNRECOGNIZED
    DeviceStatus.BOOTLOADER -> ProtoDeviceStatus.DEVICE_STATUS_BOOTLOADER
    DeviceStatus.FASTBOOTD -> ProtoDeviceStatus.DEVICE_STATUS_FASTBOOTD
    DeviceStatus.OFFLINE -> ProtoDeviceStatus.DEVICE_STATUS_OFFLINE
    DeviceStatus.ONLINE -> ProtoDeviceStatus.DEVICE_STATUS_ONLINE
    DeviceStatus.RECOVERY -> ProtoDeviceStatus.DEVICE_STATUS_RECOVERY
    DeviceStatus.SIDELOAD -> ProtoDeviceStatus.DEVICE_STATUS_SIDELOAD
    DeviceStatus.UNAUTHORIZED -> ProtoDeviceStatus.DEVICE_STATUS_UNAUTHORIZED
    DeviceStatus.DISCONNECTED -> ProtoDeviceStatus.DEVICE_STATUS_DISCONNECTED
  }

private fun ProtoDeviceStatus.toFake(): DeviceStatus =
  when (this) {
    ProtoDeviceStatus.DEVICE_STATUS_ANY -> DeviceStatus.ANY
    ProtoDeviceStatus.DEVICE_STATUS_CONNECTING -> DeviceStatus.CONNECTING
    ProtoDeviceStatus.DEVICE_STATUS_AUTHORIZING -> DeviceStatus.AUTHORIZING
    ProtoDeviceStatus.DEVICE_STATUS_NOPERMISSION -> DeviceStatus.NOPERMISSION
    ProtoDeviceStatus.DEVICE_STATUS_DETACHED -> DeviceStatus.DETACHED
    ProtoDeviceStatus.DEVICE_STATUS_HOST -> DeviceStatus.HOST
    ProtoDeviceStatus.DEVICE_STATUS_RESCUE -> DeviceStatus.RESCUE
    ProtoDeviceStatus.DEVICE_STATUS_UNRECOGNIZED -> DeviceStatus.UNRECOGNIZED
    ProtoDeviceStatus.DEVICE_STATUS_BOOTLOADER -> DeviceStatus.BOOTLOADER
    ProtoDeviceStatus.DEVICE_STATUS_FASTBOOTD -> DeviceStatus.FASTBOOTD
    ProtoDeviceStatus.DEVICE_STATUS_OFFLINE -> DeviceStatus.OFFLINE
    ProtoDeviceStatus.DEVICE_STATUS_ONLINE -> DeviceStatus.ONLINE
    ProtoDeviceStatus.DEVICE_STATUS_RECOVERY -> DeviceStatus.RECOVERY
    ProtoDeviceStatus.DEVICE_STATUS_SIDELOAD -> DeviceStatus.SIDELOAD
    ProtoDeviceStatus.DEVICE_STATUS_UNAUTHORIZED -> DeviceStatus.UNAUTHORIZED
    ProtoDeviceStatus.DEVICE_STATUS_DISCONNECTED -> DeviceStatus.DISCONNECTED
    else -> throw IllegalArgumentException("Unexpected DeviceStatus: $this")
  }

private fun ServiceType.toProto(): MdnsServiceType =
  when (this) {
    ServiceType.TCP -> MdnsServiceType.MDNS_SERVICE_TYPE_TCP
    ServiceType.TLS -> MdnsServiceType.MDNS_SERVICE_TYPE_TLS
    ServiceType.PAIRING -> MdnsServiceType.MDNS_SERVICE_TYPE_PAIRING
  }

private fun ShellProtocolType.toProto(): ShellProtocol =
  when (this) {
    ShellProtocolType.SHELL -> ShellProtocol.SHELL_PROTOCOL_SHELL
    ShellProtocolType.EXEC -> ShellProtocol.SHELL_PROTOCOL_EXEC
    ShellProtocolType.SHELL_V2 -> ShellProtocol.SHELL_PROTOCOL_SHELL_V2
  }
