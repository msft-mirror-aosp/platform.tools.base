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

import com.android.fakeadbserver.DeviceFileState
import com.android.fakeadbserver.DeviceState
import com.android.fakeadbserver.DeviceStateSelector
import com.android.fakeadbserver.FAKE_ADB_SERVER_EXECUTOR_TIMEOUT_MS
import com.android.fakeadbserver.FakeAdbServer
import com.android.fakeadbserver.FakeEmulatorConsole
import com.android.fakeadbserver.MdnsService
import com.android.fakeadbserver.ServiceType
import com.android.fakeadbserver.ShellProtocolType
import com.android.fakeadbserver.daemon.proto.AddMdnsServiceRequest
import com.android.fakeadbserver.daemon.proto.AwaitServerTerminationRequest
import com.android.fakeadbserver.daemon.proto.BoolResponse
import com.android.fakeadbserver.daemon.proto.ConnectDeviceRequest
import com.android.fakeadbserver.daemon.proto.ConnectDeviceResponse
import com.android.fakeadbserver.daemon.proto.ControlRequest
import com.android.fakeadbserver.daemon.proto.ControlResponse
import com.android.fakeadbserver.daemon.proto.CreateFileRequest
import com.android.fakeadbserver.daemon.proto.DeviceLogKind
import com.android.fakeadbserver.daemon.proto.DeviceStatus
import com.android.fakeadbserver.daemon.proto.DisconnectDeviceRequest
import com.android.fakeadbserver.daemon.proto.EmptyResponse
import com.android.fakeadbserver.daemon.proto.ErrorResponse
import com.android.fakeadbserver.daemon.proto.FailHostServiceRequest
import com.android.fakeadbserver.daemon.proto.FileKind
import com.android.fakeadbserver.daemon.proto.GetDeviceInfoRequest
import com.android.fakeadbserver.daemon.proto.GetDeviceInfoResponse
import com.android.fakeadbserver.daemon.proto.GetDeviceLogsRequest
import com.android.fakeadbserver.daemon.proto.GetEmulatorConsoleCommandsRequest
import com.android.fakeadbserver.daemon.proto.GetFeaturesRequest
import com.android.fakeadbserver.daemon.proto.GetFileRequest
import com.android.fakeadbserver.daemon.proto.GetFileResponse
import com.android.fakeadbserver.daemon.proto.GetGcPidsRequest
import com.android.fakeadbserver.daemon.proto.GetPortForwardersRequest
import com.android.fakeadbserver.daemon.proto.GetPortForwardersResponse
import com.android.fakeadbserver.daemon.proto.GetReceivedRequestsRequest
import com.android.fakeadbserver.daemon.proto.GetSyncSendRequestsRequest
import com.android.fakeadbserver.daemon.proto.GetSyncSendRequestsResponse
import com.android.fakeadbserver.daemon.proto.HasClientRequest
import com.android.fakeadbserver.daemon.proto.HasProfileableProcessRequest
import com.android.fakeadbserver.daemon.proto.HostConnectionType
import com.android.fakeadbserver.daemon.proto.HostHandlerPreset
import com.android.fakeadbserver.daemon.proto.InstallHostHandlerPresetRequest
import com.android.fakeadbserver.daemon.proto.IntListResponse
import com.android.fakeadbserver.daemon.proto.MdnsServiceType
import com.android.fakeadbserver.daemon.proto.OkResponse
import com.android.fakeadbserver.daemon.proto.PortForwarderInfo
import com.android.fakeadbserver.daemon.proto.RegisterNetworkDeviceRequest
import com.android.fakeadbserver.daemon.proto.RegisterStaticShellHandlerRequest
import com.android.fakeadbserver.daemon.proto.RemoveDeviceServiceRequest
import com.android.fakeadbserver.daemon.proto.RestartDeviceRequest
import com.android.fakeadbserver.daemon.proto.RestartDeviceResponse
import com.android.fakeadbserver.daemon.proto.RestartServerRequest
import com.android.fakeadbserver.daemon.proto.RestartServerResponse
import com.android.fakeadbserver.daemon.proto.RestoreDeviceServiceRequest
import com.android.fakeadbserver.daemon.proto.SetDelayStdoutRequest
import com.android.fakeadbserver.daemon.proto.SetDeviceStatusRequest
import com.android.fakeadbserver.daemon.proto.SetFeaturesRequest
import com.android.fakeadbserver.daemon.proto.SetMdnsEnabledRequest
import com.android.fakeadbserver.daemon.proto.ShellProtocol
import com.android.fakeadbserver.daemon.proto.StartClientRequest
import com.android.fakeadbserver.daemon.proto.StartEmulatorConsoleRequest
import com.android.fakeadbserver.daemon.proto.StartEmulatorConsoleResponse
import com.android.fakeadbserver.daemon.proto.StartProfileableProcessRequest
import com.android.fakeadbserver.daemon.proto.StartServerRequest
import com.android.fakeadbserver.daemon.proto.StartServerResponse
import com.android.fakeadbserver.daemon.proto.StopClientRequest
import com.android.fakeadbserver.daemon.proto.StopEmulatorConsoleRequest
import com.android.fakeadbserver.daemon.proto.StopProfileableProcessRequest
import com.android.fakeadbserver.daemon.proto.StopServerRequest
import com.android.fakeadbserver.daemon.proto.StringListResponse
import com.android.fakeadbserver.daemon.proto.SyncSendRequestInfo
import com.android.fakeadbserver.devicecommandhandlers.DeviceCommandHandler
import com.android.fakeadbserver.hostcommandhandlers.FaultyVersionCommandHandler
import com.android.fakeadbserver.hostcommandhandlers.HostCommandHandler
import com.android.fakeadbserver.hostcommandhandlers.ListDevicesCommandHandler.Companion.DEFAULT_SPEED
import com.android.fakeadbserver.services.ActivityManager
import com.android.fakeadbserver.services.PackageManager
import com.android.fakeadbserver.services.ShellCommandOutput
import com.android.fakeadbserver.services.StatusWriter
import com.android.fakeadbserver.shellcommandhandlers.SimpleShellHandler
import com.android.sdklib.AndroidApiLevel
import com.google.protobuf.ByteString
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.DurationUnit
import kotlin.time.toDuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking

/**
 * Standalone JVM daemon controlling per-test [FakeAdbServer] and [FakeEmulatorConsole] instances over length-prefixed
 * `fake_adb_control.proto` frames on raw binary stdin/stdout.
 *
 * Immediately redirects [System.out] to [System.err] at startup so no stray logging or stdout writes can corrupt Protobuf framing. Closing
 * stdin closes all active instances and exits.
 */
object FakeAdbServerDaemonMain {

  private const val MAX_STOPPED_SERVERS = 32

  private val nextId = AtomicLong(1)
  private val nextFailHostPriority = AtomicInteger(100)
  private val servers = ConcurrentHashMap<Long, FakeAdbServer>()
  private val stoppedServers: MutableMap<Long, FakeAdbServer> =
    Collections.synchronizedMap(
      object : LinkedHashMap<Long, FakeAdbServer>(MAX_STOPPED_SERVERS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, FakeAdbServer>): Boolean {
          if (size > MAX_STOPPED_SERVERS) {
            receivedRequestsPrefix.remove(eldest.key)
            return true
          }
          return false
        }
      }
    )
  private val receivedRequestsPrefix = ConcurrentHashMap<Long, MutableList<String>>()
  private val consoles = ConcurrentHashMap<Long, FakeEmulatorConsole>()

  @JvmStatic
  fun main(args: Array<String>) {
    // Capture the raw binary stdout stream before redirecting System.out to System.err.
    // Use FileDescriptor.out directly so I/O errors throw instead of being swallowed by PrintStream.
    val protoOut = BufferedOutputStream(FileOutputStream(FileDescriptor.out))
    val protoIn = BufferedInputStream(System.`in`)
    System.setOut(System.err)

    try {
      while (true) {
        val frame = ControlFraming.readFrame(protoIn) ?: break
        val request = ControlRequest.parseFrom(frame)
        val response = handleRequest(request)
        ControlFraming.writeFrame(protoOut, response.toByteArray())
      }
    } finally {
      cleanupAll()
    }
  }

  private fun cleanupAll() {
    for (server in servers.values) {
      runCatching { server.close() }
    }
    servers.clear()
    stoppedServers.clear()
    receivedRequestsPrefix.clear()
    for (console in consoles.values) {
      runCatching { console.close() }
    }
    consoles.clear()
  }

  private fun handleRequest(request: ControlRequest): ControlResponse {
    return try {
      val ok = dispatch(request)
      ControlResponse.newBuilder().setRequestId(request.requestId).setOk(ok).build()
    } catch (t: Throwable) {
      val sw = StringWriter()
      t.printStackTrace(PrintWriter(sw))
      ControlResponse.newBuilder()
        .setRequestId(request.requestId)
        .setError(ErrorResponse.newBuilder().setMessage(t.message ?: t.javaClass.name).setStackTrace(sw.toString()))
        .build()
    }
  }

  private fun dispatch(request: ControlRequest): OkResponse {
    return when (request.opCase) {
      ControlRequest.OpCase.START_SERVER -> handleStartServer(request.startServer)
      ControlRequest.OpCase.STOP_SERVER -> handleStopServer(request.stopServer)
      ControlRequest.OpCase.RESTART_SERVER -> handleRestartServer(request.restartServer)
      ControlRequest.OpCase.AWAIT_SERVER_TERMINATION -> handleAwaitServerTermination(request.awaitServerTermination)
      ControlRequest.OpCase.GET_FEATURES -> handleGetFeatures(request.getFeatures)
      ControlRequest.OpCase.SET_FEATURES -> handleSetFeatures(request.setFeatures)
      ControlRequest.OpCase.SET_MDNS_ENABLED -> handleSetMdnsEnabled(request.setMdnsEnabled)
      ControlRequest.OpCase.INSTALL_HOST_HANDLER_PRESET -> handleInstallHostHandlerPreset(request.installHostHandlerPreset)
      ControlRequest.OpCase.FAIL_HOST_SERVICE -> handleFailHostService(request.failHostService)
      ControlRequest.OpCase.REGISTER_STATIC_SHELL_HANDLER -> handleRegisterStaticShellHandler(request.registerStaticShellHandler)
      ControlRequest.OpCase.GET_RECEIVED_REQUESTS -> handleGetReceivedRequests(request.getReceivedRequests)

      ControlRequest.OpCase.CONNECT_DEVICE -> handleConnectDevice(request.connectDevice)
      ControlRequest.OpCase.DISCONNECT_DEVICE -> handleDisconnectDevice(request.disconnectDevice)
      ControlRequest.OpCase.GET_DEVICE_INFO -> handleGetDeviceInfo(request.getDeviceInfo)
      ControlRequest.OpCase.SET_DEVICE_STATUS -> handleSetDeviceStatus(request.setDeviceStatus)
      ControlRequest.OpCase.REGISTER_NETWORK_DEVICE -> handleRegisterNetworkDevice(request.registerNetworkDevice)
      ControlRequest.OpCase.RESTART_DEVICE -> handleRestartDevice(request.restartDevice)
      ControlRequest.OpCase.ADD_MDNS_SERVICE -> handleAddMdnsService(request.addMdnsService)
      ControlRequest.OpCase.SET_DELAY_STDOUT -> handleSetDelayStdout(request.setDelayStdout)
      ControlRequest.OpCase.REMOVE_DEVICE_SERVICE -> handleRemoveDeviceService(request.removeDeviceService)
      ControlRequest.OpCase.RESTORE_DEVICE_SERVICE -> handleRestoreDeviceService(request.restoreDeviceService)

      ControlRequest.OpCase.CREATE_FILE -> handleCreateFile(request.createFile)
      ControlRequest.OpCase.GET_FILE -> handleGetFile(request.getFile)
      ControlRequest.OpCase.GET_SYNC_SEND_REQUESTS -> handleGetSyncSendRequests(request.getSyncSendRequests)

      ControlRequest.OpCase.GET_DEVICE_LOGS -> handleGetDeviceLogs(request.getDeviceLogs)
      ControlRequest.OpCase.GET_GC_PIDS -> handleGetGcPids(request.getGcPids)
      ControlRequest.OpCase.GET_PORT_FORWARDERS -> handleGetPortForwarders(request.getPortForwarders)
      ControlRequest.OpCase.START_CLIENT -> handleStartClient(request.startClient)
      ControlRequest.OpCase.STOP_CLIENT -> handleStopClient(request.stopClient)
      ControlRequest.OpCase.HAS_CLIENT -> handleHasClient(request.hasClient)
      ControlRequest.OpCase.START_PROFILEABLE_PROCESS -> handleStartProfileableProcess(request.startProfileableProcess)
      ControlRequest.OpCase.STOP_PROFILEABLE_PROCESS -> handleStopProfileableProcess(request.stopProfileableProcess)
      ControlRequest.OpCase.HAS_PROFILEABLE_PROCESS -> handleHasProfileableProcess(request.hasProfileableProcess)

      ControlRequest.OpCase.START_EMULATOR_CONSOLE -> handleStartEmulatorConsole(request.startEmulatorConsole)
      ControlRequest.OpCase.STOP_EMULATOR_CONSOLE -> handleStopEmulatorConsole(request.stopEmulatorConsole)
      ControlRequest.OpCase.GET_EMULATOR_CONSOLE_COMMANDS -> handleGetEmulatorConsoleCommands(request.getEmulatorConsoleCommands)

      ControlRequest.OpCase.OP_NOT_SET,
      null -> throw IllegalArgumentException("ControlRequest.op is not set")
    }
  }

  private fun requireServer(serverId: Long): FakeAdbServer =
    servers[serverId] ?: throw IllegalArgumentException("Unknown server_id: $serverId")

  private fun findDeviceOrNull(server: FakeAdbServer, serial: String): DeviceState? =
    server.deviceListCopy.get(FAKE_ADB_SERVER_EXECUTOR_TIMEOUT_MS, TimeUnit.MILLISECONDS).firstOrNull { it.deviceId == serial }

  private fun requireDevice(serverId: Long, serial: String): DeviceState {
    val server = requireServer(serverId)
    return findDeviceOrNull(server, serial) ?: throw IllegalArgumentException("Unknown device serial '$serial' on server $serverId")
  }

  private fun okEmpty(): OkResponse = OkResponse.newBuilder().setEmpty(EmptyResponse.getDefaultInstance()).build()

  private fun okStrings(values: Collection<String>): OkResponse =
    OkResponse.newBuilder().setStringList(StringListResponse.newBuilder().addAllValues(values)).build()

  // --- Server handlers ---

  private fun handleStartServer(req: StartServerRequest): OkResponse {
    val builder = FakeAdbServer.Builder().installDefaultCommandHandlers()
    if (req.overrideFeatures || req.featuresCount > 0) {
      builder.setFeatures(req.featuresList.toSet())
    }
    for (preset in req.hostHandlerPresetsList) {
      builder.addHostHandler(createPresetHostHandler(preset))
    }
    val server = builder.build()
    if (req.hasMdnsEnabled()) {
      server.mdnsEnabled = req.mdnsEnabled
    }
    try {
      server.start()
    } catch (t: Throwable) {
      runCatching { server.close() }
      throw t
    }
    val serverId = nextId.getAndIncrement()
    servers[serverId] = server
    return OkResponse.newBuilder().setStartServer(StartServerResponse.newBuilder().setServerId(serverId).setPort(server.port)).build()
  }

  private fun handleStopServer(req: StopServerRequest): OkResponse {
    val server = servers.remove(req.serverId)
    if (server != null) {
      stoppedServers[req.serverId] = server
      server.close()
    }
    return okEmpty()
  }

  private fun handleRestartServer(req: RestartServerRequest): OkResponse {
    val oldServer = requireServer(req.serverId)
    val config = oldServer.currentConfigCopy.get(FAKE_ADB_SERVER_EXECUTOR_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    val oldFeatures = oldServer.features
    val oldMdnsEnabled = oldServer.mdnsEnabled
    val newServer = FakeAdbServer.Builder().setConfig(config).setFeatures(oldFeatures).setMdnsEnabled(oldMdnsEnabled).build()
    try {
      newServer.start()
    } catch (t: Throwable) {
      runCatching { newServer.close() }
      throw t
    }
    runCatching { oldServer.close() }
    val oldRequests = oldServer.receivedRequests.toList()
    servers[req.serverId] = newServer
    receivedRequestsPrefix.computeIfAbsent(req.serverId) { mutableListOf() }.addAll(oldRequests)
    return OkResponse.newBuilder().setRestartServer(RestartServerResponse.newBuilder().setPort(newServer.port)).build()
  }

  private fun handleAwaitServerTermination(req: AwaitServerTerminationRequest): OkResponse {
    // Callers should stop the server before awaiting termination to avoid blocking the single-threaded
    // daemon control loop; stopped servers remain lookup-able here until termination completes.
    val server = servers[req.serverId] ?: stoppedServers[req.serverId] ?: throw IllegalArgumentException("Unknown server_id: ${req.serverId}")
    val timeoutMs = if (req.timeoutMs > 0) req.timeoutMs else TimeUnit.MINUTES.toMillis(1)
    if (!server.awaitServerTermination(timeoutMs, TimeUnit.MILLISECONDS)) {
      throw java.util.concurrent.TimeoutException("Timed out after ${timeoutMs}ms waiting for server ${req.serverId} to terminate")
    }
    // If the server terminated via host:kill (without an explicit stopServer RPC), move it out of
    // active servers and retain it in the bounded stoppedServers LRU so post-scenario queries
    // such as getReceivedRequests still succeed.
    if (servers.remove(req.serverId, server)) {
      stoppedServers[req.serverId] = server
    }
    return okEmpty()
  }

  private fun handleGetFeatures(req: GetFeaturesRequest): OkResponse = okStrings(requireServer(req.serverId).features)

  private fun handleSetFeatures(req: SetFeaturesRequest): OkResponse {
    requireServer(req.serverId).features = req.featuresList.toSet()
    return okEmpty()
  }

  private fun handleSetMdnsEnabled(req: SetMdnsEnabledRequest): OkResponse {
    requireServer(req.serverId).mdnsEnabled = req.enabled
    return okEmpty()
  }

  private fun handleInstallHostHandlerPreset(req: InstallHostHandlerPresetRequest): OkResponse {
    requireServer(req.serverId).addHostHandler(createPresetHostHandler(req.preset))
    return okEmpty()
  }

  private fun handleFailHostService(req: FailHostServiceRequest): OkResponse {
    val targetService = req.service
    val reason = req.message
    val handlerPriority = nextFailHostPriority.getAndIncrement()
    requireServer(req.serverId)
      .addHostHandler(
        object : HostCommandHandler() {
          override val priority: Int = handlerPriority

          override fun handles(command: String): Boolean = command == targetService

          override fun invoke(
            fakeAdbServer: FakeAdbServer,
            socketScope: CoroutineScope,
            responseSocket: Socket,
            deviceSelector: DeviceStateSelector,
            command: String,
            args: String,
          ): Boolean {
            writeFailResponse(responseSocket.getOutputStream(), reason)
            return false
          }
        }
      )
    return okEmpty()
  }

  private fun handleRegisterStaticShellHandler(req: RegisterStaticShellHandlerRequest): OkResponse {
    val protocol = req.protocol.toFakeShellProtocol()
    val stdoutBytes = req.stdout.toByteArray()
    val stderrBytes = req.stderr.toByteArray()
    val writeOk = if (req.hasWriteOk()) req.writeOk else true
    val exitCode = req.exitCode
    val argsEquals = if (req.hasArgsEquals()) req.argsEquals else null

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
            if (shellCommand != req.command) return false
            if (argsEquals != null && shellCommandArgs != argsEquals) return false
            // Intentionally emit a bare FAIL without a message to match DefaultStatusWriter.writeFail()
            // in in-process FakeAdbServer shell tests.
            statusWriter.writeFail()
            return true
          }
        }
      } else {
        object : SimpleShellHandler(protocol, req.command) {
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
            if (stdoutBytes.isNotEmpty()) {
              shellCommandOutput.writeStdout(stdoutBytes)
            }
            if (stderrBytes.isNotEmpty()) {
              shellCommandOutput.writeStderr(stderrBytes)
            }
            if (exitCode != 0 || protocol == ShellProtocolType.SHELL_V2) {
              shellCommandOutput.writeExitCode(exitCode)
            }
          }
        }
      }
    requireServer(req.serverId).handlers.add(0, handler)
    return okEmpty()
  }

  private fun handleGetReceivedRequests(req: GetReceivedRequestsRequest): OkResponse {
    val server = servers[req.serverId] ?: stoppedServers[req.serverId] ?: throw IllegalArgumentException("Unknown server_id: ${req.serverId}")
    val prefix = receivedRequestsPrefix[req.serverId]
    val all = if (prefix.isNullOrEmpty()) server.receivedRequests else prefix + server.receivedRequests
    return okStrings(all)
  }

  // --- Device handlers ---

  private fun handleConnectDevice(req: ConnectDeviceRequest): OkResponse {
    val server = requireServer(req.serverId)
    val apiLevel = if (req.sdkMinor > 0) AndroidApiLevel(req.sdkMajor, req.sdkMinor) else AndroidApiLevel(req.sdkMajor)
    val cpuAbi = req.cpuAbi.ifEmpty { "x86_64" }
    val maxSpeed = if (req.maxSpeedMbps > 0) req.maxSpeedMbps else DEFAULT_SPEED
    val negotiatedSpeed = if (req.negotiatedSpeedMbps > 0) req.negotiatedSpeedMbps else DEFAULT_SPEED

    val device =
      server
        .connectDevice(
          deviceId = req.serial,
          manufacturer = req.manufacturer,
          deviceModel = req.model,
          release = req.release,
          sdk = apiLevel,
          cpuAbi = cpuAbi,
          properties = req.propertiesMap,
          hostConnectionType = req.connectionType.toFakeConnectionType(),
          isRoot = req.isRoot,
          maxSpeedMbps = maxSpeed,
          negotiatedSpeedMbps = negotiatedSpeed,
        )
        .get(FAKE_ADB_SERVER_EXECUTOR_TIMEOUT_MS, TimeUnit.MILLISECONDS)

    if (req.initialStatus != DeviceStatus.DEVICE_STATUS_UNSPECIFIED) {
      device.deviceStatus = req.initialStatus.toFakeDeviceStatus()
    } else {
      device.deviceStatus = DeviceState.DeviceStatus.ONLINE
    }

    return OkResponse.newBuilder().setConnectDevice(ConnectDeviceResponse.newBuilder().setTransportId(device.transportId)).build()
  }

  private fun handleDisconnectDevice(req: DisconnectDeviceRequest): OkResponse {
    requireServer(req.serverId).disconnectDevice(req.serial).get(FAKE_ADB_SERVER_EXECUTOR_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    return okEmpty()
  }

  private fun handleGetDeviceInfo(req: GetDeviceInfoRequest): OkResponse {
    val device = findDeviceOrNull(requireServer(req.serverId), req.serial)
    val builder = GetDeviceInfoResponse.newBuilder().setExists(device != null)
    if (device != null) {
      builder
        .setTransportId(device.transportId)
        .setStatus(device.deviceStatus.toProtoDeviceStatus())
        .setIsRoot(device.isRoot)
        .setDelayStdoutMs(device.delayStdout.inWholeMilliseconds)
    }
    return OkResponse.newBuilder().setDeviceInfo(builder).build()
  }

  private fun handleSetDeviceStatus(req: SetDeviceStatusRequest): OkResponse {
    requireDevice(req.serverId, req.serial).deviceStatus = req.status.toFakeDeviceStatus()
    return okEmpty()
  }

  private fun handleRegisterNetworkDevice(req: RegisterNetworkDeviceRequest): OkResponse {
    val server = requireServer(req.serverId)
    val apiLevel = if (req.sdkMinor > 0) AndroidApiLevel(req.sdkMajor, req.sdkMinor) else AndroidApiLevel(req.sdkMajor)
    val connType =
      if (req.connectionType == HostConnectionType.HOST_CONNECTION_TYPE_UNSPECIFIED) {
        DeviceState.HostConnectionType.NETWORK
      } else {
        req.connectionType.toFakeConnectionType()
      }
    val maxSpeed = if (req.maxSpeedMbps > 0) req.maxSpeedMbps else DEFAULT_SPEED
    val negotiatedSpeed = if (req.negotiatedSpeedMbps > 0) req.negotiatedSpeedMbps else DEFAULT_SPEED

    server.registerNetworkDevice(
      address = req.address,
      deviceId = req.serial,
      manufacturer = req.manufacturer,
      deviceModel = req.model,
      release = req.release,
      sdk = apiLevel,
      hostConnectionType = connType,
      maxSpeedMbps = maxSpeed,
      negotiatedSpeedMbps = negotiatedSpeed,
    )
    return okEmpty()
  }

  private fun handleRestartDevice(req: RestartDeviceRequest): OkResponse {
    val server = requireServer(req.serverId)
    val device = requireDevice(req.serverId, req.serial)
    val newDevice = runBlocking {
      server
        .restartDeviceAsync(device) { cfg ->
          if (req.hasIsRoot()) cfg.copy(isRoot = req.isRoot) else cfg
        }
        .await()
    }
    return OkResponse.newBuilder().setRestartDevice(RestartDeviceResponse.newBuilder().setTransportId(newDevice.transportId)).build()
  }

  private fun handleAddMdnsService(req: AddMdnsServiceRequest): OkResponse {
    val service =
      MdnsService(
        instanceName = req.instanceName,
        serviceName = req.serviceName,
        deviceAddress = InetSocketAddress.createUnresolved(req.host, req.port),
        serviceType = req.serviceType.toFakeServiceType(),
        hostname = if (req.hasHostname()) req.hostname else null,
        deviceModel = if (req.hasDeviceModel()) req.deviceModel else null,
        buildVersionSdkFull = if (req.hasBuildVersionSdkFull()) req.buildVersionSdkFull else null,
        givenName = if (req.hasGivenName()) req.givenName else null,
        serial = if (req.hasSerial()) req.serial else null,
        mdnsServiceVersion = if (req.hasMdnsServiceVersion()) req.mdnsServiceVersion else null,
      )
    requireServer(req.serverId).addMdnsService(service).get(FAKE_ADB_SERVER_EXECUTOR_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    return okEmpty()
  }

  private fun handleSetDelayStdout(req: SetDelayStdoutRequest): OkResponse {
    requireDevice(req.serverId, req.serial).delayStdout = req.delayMs.toDuration(DurationUnit.MILLISECONDS)
    return okEmpty()
  }

  private fun handleRemoveDeviceService(req: RemoveDeviceServiceRequest): OkResponse {
    requireDevice(req.serverId, req.serial).serviceManager.removeService(req.serviceName)
    return okEmpty()
  }

  private fun handleRestoreDeviceService(req: RestoreDeviceServiceRequest): OkResponse {
    val device = requireDevice(req.serverId, req.serial)
    when (req.serviceName) {
      ActivityManager.SERVICE_NAME -> device.serviceManager.setService(ActivityManager.SERVICE_NAME, ActivityManager(device))
      PackageManager.SERVICE_NAME -> device.serviceManager.setService(PackageManager.SERVICE_NAME, PackageManager(device))
      else -> throw IllegalArgumentException("Unsupported service to restore: ${req.serviceName}")
    }
    return okEmpty()
  }

  // --- Filesystem & sync handlers ---

  private fun handleCreateFile(req: CreateFileRequest): OkResponse {
    val kind =
      when (req.kind) {
        FileKind.FILE_KIND_DIRECTORY -> DeviceFileState.Kind.Directory
        FileKind.FILE_KIND_FILE,
        FileKind.FILE_KIND_UNSPECIFIED,
        FileKind.UNRECOGNIZED -> DeviceFileState.Kind.File
      }
    requireDevice(req.serverId, req.serial)
      .createFile(
        DeviceFileState(
          path = req.path,
          permission = req.permission,
          modifiedDate = req.modifiedDate,
          bytes = req.bytes.toByteArray(),
          kind = kind,
        )
      )
    return okEmpty()
  }

  private fun handleGetFile(req: GetFileRequest): OkResponse {
    val file = requireDevice(req.serverId, req.serial).getFile(req.path)
    val builder = GetFileResponse.newBuilder().setExists(file != null)
    if (file != null) {
      builder
        .setPath(file.path)
        .setPermission(file.permission)
        .setModifiedDate(file.modifiedDate)
        .setBytes(ByteString.copyFrom(file.bytes))
        .setKind(
          when (file.kind) {
            DeviceFileState.Kind.File -> FileKind.FILE_KIND_FILE
            DeviceFileState.Kind.Directory -> FileKind.FILE_KIND_DIRECTORY
          }
        )
    }
    return OkResponse.newBuilder().setFile(builder).build()
  }

  private fun handleGetSyncSendRequests(req: GetSyncSendRequestsRequest): OkResponse {
    val requests = requireDevice(req.serverId, req.serial).syncSendRequests
    val resp = GetSyncSendRequestsResponse.newBuilder()
    for (r in requests) {
      resp.addRequests(
        SyncSendRequestInfo.newBuilder()
          .setRequestId(r.requestId)
          .setPath(r.path)
          .setMode(r.mode)
          .setFlags(r.flags)
          .addAllDataPacketSizes(r.dataPacketSizes)
          .setPayload(ByteString.copyFrom(r.payload))
      )
    }
    return OkResponse.newBuilder().setSyncSendRequests(resp).build()
  }

  // --- Logs, forwards & process handlers ---

  private fun handleGetDeviceLogs(req: GetDeviceLogsRequest): OkResponse {
    val device = requireDevice(req.serverId, req.serial)
    val logs =
      when (req.kind) {
        DeviceLogKind.DEVICE_LOG_KIND_AM -> device.amLogs
        DeviceLogKind.DEVICE_LOG_KIND_PM -> device.pmLogs
        DeviceLogKind.DEVICE_LOG_KIND_CMD -> device.cmdLogs
        DeviceLogKind.DEVICE_LOG_KIND_ABB -> device.abbLogs
        else -> throw IllegalArgumentException("Unsupported log kind: ${req.kind}")
      }
    return okStrings(logs)
  }

  private fun handleGetGcPids(req: GetGcPidsRequest): OkResponse =
    OkResponse.newBuilder().setIntList(IntListResponse.newBuilder().addAllValues(requireDevice(req.serverId, req.serial).gcPids)).build()

  private fun handleGetPortForwarders(req: GetPortForwardersRequest): OkResponse {
    val device = requireDevice(req.serverId, req.serial)
    val map = if (req.reverse) device.allReversePortForwarders else device.allPortForwarders
    val resp = GetPortForwardersResponse.newBuilder()
    for (f in map.values) {
      val info =
        PortForwarderInfo.newBuilder()
          .setSourcePort(f.source.port)
          .setDestinationPort(f.destination.port)
          .setDestinationJdwpPid(f.destination.jdwpPid)
      f.destination.unixDomain?.let { info.setDestinationUnixDomain(it) }
      resp.addForwarders(info)
    }
    return OkResponse.newBuilder().setPortForwarders(resp).build()
  }

  private fun handleStartClient(req: StartClientRequest): OkResponse {
    val device = requireDevice(req.serverId, req.serial)
    device.startClient(
      pid = req.pid,
      userId = req.userId,
      uid = req.uid,
      processName = req.processName,
      packageName = req.packageName,
      isWaiting = req.isWaiting,
    )
    return okEmpty()
  }

  private fun handleStopClient(req: StopClientRequest): OkResponse {
    requireDevice(req.serverId, req.serial).stopClient(req.pid)
    return okEmpty()
  }

  private fun handleHasClient(req: HasClientRequest): OkResponse =
    OkResponse.newBuilder()
      .setBoolValue(BoolResponse.newBuilder().setValue(requireDevice(req.serverId, req.serial).getClient(req.pid) != null))
      .build()

  private fun handleStartProfileableProcess(req: StartProfileableProcessRequest): OkResponse {
    requireDevice(req.serverId, req.serial)
      .startProfileableProcess(
        pid = req.pid,
        architecture = req.architecture,
        userId = req.userId,
        uid = req.uid,
        processName = req.processName,
        packageName = req.packageName,
      )
    return okEmpty()
  }

  private fun handleStopProfileableProcess(req: StopProfileableProcessRequest): OkResponse {
    requireDevice(req.serverId, req.serial).stopProfileableProcess(req.pid)
    return okEmpty()
  }

  private fun handleHasProfileableProcess(req: HasProfileableProcessRequest): OkResponse =
    OkResponse.newBuilder()
      .setBoolValue(BoolResponse.newBuilder().setValue(requireDevice(req.serverId, req.serial).getProfileableProcess(req.pid) != null))
      .build()

  // --- Emulator console handlers ---

  private fun handleStartEmulatorConsole(req: StartEmulatorConsoleRequest): OkResponse {
    val console = FakeEmulatorConsole(req.avdName, req.avdPath)
    console.authRequired = req.authRequired
    try {
      console.start()
    } catch (t: Throwable) {
      runCatching { console.close() }
      throw t
    }
    val consoleId = nextId.getAndIncrement()
    consoles[consoleId] = console
    return OkResponse.newBuilder()
      .setStartEmulatorConsole(StartEmulatorConsoleResponse.newBuilder().setConsoleId(consoleId).setPort(console.port))
      .build()
  }

  private fun handleStopEmulatorConsole(req: StopEmulatorConsoleRequest): OkResponse {
    consoles.remove(req.consoleId)?.close()
    return okEmpty()
  }

  private fun handleGetEmulatorConsoleCommands(req: GetEmulatorConsoleCommandsRequest): OkResponse {
    val console = consoles[req.consoleId] ?: throw IllegalArgumentException("Unknown console_id: ${req.consoleId}")
    return okStrings(console.receivedCommands)
  }

  // --- Enum conversions ---

  private fun createPresetHostHandler(preset: HostHandlerPreset): HostCommandHandler =
    when (preset) {
      HostHandlerPreset.HOST_HANDLER_PRESET_FAULTY_VERSION -> FaultyVersionCommandHandler()
      else -> throw IllegalArgumentException("Unsupported host handler preset: $preset")
    }

  private fun ShellProtocol.toFakeShellProtocol(): ShellProtocolType =
    when (this) {
      ShellProtocol.SHELL_PROTOCOL_SHELL -> ShellProtocolType.SHELL
      ShellProtocol.SHELL_PROTOCOL_EXEC -> ShellProtocolType.EXEC
      ShellProtocol.SHELL_PROTOCOL_SHELL_V2 -> ShellProtocolType.SHELL_V2
      else -> throw IllegalArgumentException("Unsupported shell protocol: $this")
    }

  private fun HostConnectionType.toFakeConnectionType(): DeviceState.HostConnectionType =
    when (this) {
      HostConnectionType.HOST_CONNECTION_TYPE_USB,
      HostConnectionType.HOST_CONNECTION_TYPE_UNSPECIFIED -> DeviceState.HostConnectionType.USB
      HostConnectionType.HOST_CONNECTION_TYPE_LOCAL -> DeviceState.HostConnectionType.LOCAL
      HostConnectionType.HOST_CONNECTION_TYPE_NETWORK -> DeviceState.HostConnectionType.NETWORK
      else -> throw IllegalArgumentException("Unsupported host connection type: $this")
    }

  private fun DeviceStatus.toFakeDeviceStatus(): DeviceState.DeviceStatus =
    when (this) {
      DeviceStatus.DEVICE_STATUS_ANY -> DeviceState.DeviceStatus.ANY
      DeviceStatus.DEVICE_STATUS_CONNECTING -> DeviceState.DeviceStatus.CONNECTING
      DeviceStatus.DEVICE_STATUS_AUTHORIZING -> DeviceState.DeviceStatus.AUTHORIZING
      DeviceStatus.DEVICE_STATUS_NOPERMISSION -> DeviceState.DeviceStatus.NOPERMISSION
      DeviceStatus.DEVICE_STATUS_DETACHED -> DeviceState.DeviceStatus.DETACHED
      DeviceStatus.DEVICE_STATUS_HOST -> DeviceState.DeviceStatus.HOST
      DeviceStatus.DEVICE_STATUS_RESCUE -> DeviceState.DeviceStatus.RESCUE
      DeviceStatus.DEVICE_STATUS_UNRECOGNIZED -> DeviceState.DeviceStatus.UNRECOGNIZED
      DeviceStatus.DEVICE_STATUS_BOOTLOADER -> DeviceState.DeviceStatus.BOOTLOADER
      DeviceStatus.DEVICE_STATUS_FASTBOOTD -> DeviceState.DeviceStatus.FASTBOOTD
      DeviceStatus.DEVICE_STATUS_OFFLINE -> DeviceState.DeviceStatus.OFFLINE
      DeviceStatus.DEVICE_STATUS_ONLINE -> DeviceState.DeviceStatus.ONLINE
      DeviceStatus.DEVICE_STATUS_RECOVERY -> DeviceState.DeviceStatus.RECOVERY
      DeviceStatus.DEVICE_STATUS_SIDELOAD -> DeviceState.DeviceStatus.SIDELOAD
      DeviceStatus.DEVICE_STATUS_UNAUTHORIZED -> DeviceState.DeviceStatus.UNAUTHORIZED
      DeviceStatus.DEVICE_STATUS_DISCONNECTED -> DeviceState.DeviceStatus.DISCONNECTED
      else -> throw IllegalArgumentException("Unsupported device status: $this")
    }

  private fun DeviceState.DeviceStatus.toProtoDeviceStatus(): DeviceStatus =
    when (this) {
      DeviceState.DeviceStatus.ANY -> DeviceStatus.DEVICE_STATUS_ANY
      DeviceState.DeviceStatus.CONNECTING -> DeviceStatus.DEVICE_STATUS_CONNECTING
      DeviceState.DeviceStatus.AUTHORIZING -> DeviceStatus.DEVICE_STATUS_AUTHORIZING
      DeviceState.DeviceStatus.NOPERMISSION -> DeviceStatus.DEVICE_STATUS_NOPERMISSION
      DeviceState.DeviceStatus.DETACHED -> DeviceStatus.DEVICE_STATUS_DETACHED
      DeviceState.DeviceStatus.HOST -> DeviceStatus.DEVICE_STATUS_HOST
      DeviceState.DeviceStatus.RESCUE -> DeviceStatus.DEVICE_STATUS_RESCUE
      DeviceState.DeviceStatus.UNRECOGNIZED -> DeviceStatus.DEVICE_STATUS_UNRECOGNIZED
      DeviceState.DeviceStatus.BOOTLOADER -> DeviceStatus.DEVICE_STATUS_BOOTLOADER
      DeviceState.DeviceStatus.FASTBOOTD -> DeviceStatus.DEVICE_STATUS_FASTBOOTD
      DeviceState.DeviceStatus.OFFLINE -> DeviceStatus.DEVICE_STATUS_OFFLINE
      DeviceState.DeviceStatus.ONLINE -> DeviceStatus.DEVICE_STATUS_ONLINE
      DeviceState.DeviceStatus.RECOVERY -> DeviceStatus.DEVICE_STATUS_RECOVERY
      DeviceState.DeviceStatus.SIDELOAD -> DeviceStatus.DEVICE_STATUS_SIDELOAD
      DeviceState.DeviceStatus.UNAUTHORIZED -> DeviceStatus.DEVICE_STATUS_UNAUTHORIZED
      DeviceState.DeviceStatus.DISCONNECTED -> DeviceStatus.DEVICE_STATUS_DISCONNECTED
    }

  private fun MdnsServiceType.toFakeServiceType(): ServiceType =
    when (this) {
      MdnsServiceType.MDNS_SERVICE_TYPE_TCP -> ServiceType.TCP
      MdnsServiceType.MDNS_SERVICE_TYPE_TLS -> ServiceType.TLS
      MdnsServiceType.MDNS_SERVICE_TYPE_PAIRING -> ServiceType.PAIRING
      else -> throw IllegalArgumentException("Unsupported mDNS service type: $this")
    }
}
