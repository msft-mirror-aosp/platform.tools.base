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
import com.android.adblib.conformance.proto.SendV2Compression
import com.android.adblib.conformance.proto.SyncProgressSummary
import com.android.adblib.conformance.support.AllowedErrorKinds
import com.android.adblib.conformance.support.FakeAdbHandle
import com.android.adblib.conformance.support.Selectors
import com.android.adblib.conformance.support.ServerDiffMode
import com.android.adblib.conformance.support.conformanceTest
import com.android.fakeadbserver.daemon.proto.SyncSendRequestInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.random.Random
import org.junit.Assert
import org.junit.Test

/**
 * Conformance tests for `AdbDeviceSyncServices` (Sync v1/v2 `send`, `sendV2` with AUTO/NONE/LZ4, `recv`, `stat`, `statV2`, `list`,
 * `listV2`, multi-op sessions, and `shutdown`).
 *
 * Maps directly to `AdbDeviceSyncServicesTest.kt` and `AdbDeviceSyncServicesSendV2Test.kt`.
 */
class SyncConformanceTest {

  private companion object {
    const val MODE_RW_OWNER = 0x180 // 0600 (OWNER_READ | OWNER_WRITE)
    const val FILE_TIME_SECS = 1_000_000L
    const val SYNC_DATA_MAX = 64 * 1024
    const val DATA_HEADER_SIZE = 8
    const val MAX_DATA_PAYLOAD_SIZE = SYNC_DATA_MAX - DATA_HEADER_SIZE
    const val FLAG_NONE = 0
    const val FLAG_LZ4 = 2
    const val LZ4_FRAME_MAGIC = 0x184D2204
    const val LZ4_EMPTY_FRAME_SIZE = 11

    fun createFileBytes(size: Int): ByteArray = ByteArray(size) { (it and 0xff).toByte() }

    fun createCompressibleBytes(size: Int): ByteArray {
      val random = Random(1234)
      val words = listOf("adb", "sync", "send", "compression", "frame", "block", "device", "android", "studio", "kotlin")
      val builder = StringBuilder(size + 100)
      var lineNumber = 0
      while (builder.length < size) {
        builder.append("line ").append(lineNumber++).append(": the quick brown fox jumps over the lazy ")
        builder.append(words[random.nextInt(words.size)]).append('\n')
      }
      return builder.substring(0, size).toByteArray(Charsets.US_ASCII)
    }

    fun assertProgressCompleted(summary: SyncProgressSummary, remotePath: String, expectedTotalBytes: Long) {
      Assert.assertTrue("transferStarted should have been called", summary.started)
      Assert.assertEquals(remotePath, summary.startedPath)
      Assert.assertTrue("transferProgress should be monotonic", summary.progressMonotonic)
      if (expectedTotalBytes == 0L) {
        Assert.assertFalse("Empty transfer should not emit transferProgress", summary.hasProgress)
      } else {
        Assert.assertTrue("Non-empty transfer should emit transferProgress", summary.hasProgress)
        Assert.assertEquals(expectedTotalBytes, summary.lastProgressBytes)
      }
      Assert.assertTrue("transferDone should have been called", summary.done)
      Assert.assertEquals(expectedTotalBytes, summary.doneTotalBytes)
    }

    fun assertDeviceFile(
      device: FakeAdbHandle.FakeDeviceHandle,
      path: String,
      expectedBytes: ByteArray,
      expectedModeBits: Int = MODE_RW_OWNER,
      expectedMtimeSecs: Long = FILE_TIME_SECS,
    ) {
      val file = device.getFile(path)
      Assert.assertTrue("File '$path' should exist on device", file.exists)
      Assert.assertEquals(path, file.path)
      Assert.assertEquals(expectedModeBits, file.permission)
      Assert.assertEquals(expectedMtimeSecs, file.modifiedDate.toLong())
      Assert.assertArrayEquals(expectedBytes, file.bytes.toByteArray())
    }

    fun assertFullDataPackets(request: SyncSendRequestInfo, maxPayloadSize: Int) {
      val sizes = request.dataPacketSizesList
      Assert.assertTrue("There should be at least one DATA packet", sizes.isNotEmpty())
      Assert.assertEquals(request.payload.size(), sizes.sum())
      sizes.dropLast(1).forEach { size -> Assert.assertEquals("DATA packets should be full", maxPayloadSize, size) }
      Assert.assertTrue("Invalid last DATA packet size: ${sizes.last()}", sizes.last() in 1..maxPayloadSize)
    }

    fun assertSingleLz4Frame(payload: ByteArray) {
      val buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
      Assert.assertEquals("LZ4 frame magic number", LZ4_FRAME_MAGIC, buffer.getInt())
      val flg = buffer.get().toInt() and 0xFF
      Assert.assertEquals("LZ4 frame version", 1, flg ushr 6)
      val bd = buffer.get().toInt() and 0xFF
      Assert.assertEquals("LZ4 frame block maximum size (64KB)", 4, (bd ushr 4) and 0x07)
      val hasBlockChecksum = (flg and 0x10) != 0
      val hasContentSize = (flg and 0x08) != 0
      val hasContentChecksum = (flg and 0x04) != 0
      val hasDictionaryId = (flg and 0x01) != 0
      if (hasContentSize) buffer.position(buffer.position() + 8)
      if (hasDictionaryId) buffer.position(buffer.position() + 4)
      buffer.get() // Header checksum
      while (true) {
        val blockSize = buffer.getInt()
        if (blockSize == 0) break
        val size = blockSize and 0x7FFFFFFF
        Assert.assertTrue("LZ4 block size ($size) should not exceed 64KB", size <= 64 * 1024)
        buffer.position(buffer.position() + size + (if (hasBlockChecksum) 4 else 0))
      }
      if (hasContentChecksum) buffer.position(buffer.position() + 4)
      Assert.assertEquals("There should be no trailing data after LZ4 frame", 0, buffer.remaining())
    }
  }

  // --- Sync v1: SEND / RECV / STAT / LIST ---

  @Test
  fun syncSendFile() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val filePath = "/sdcard/foo/bar.bin"
    val fileBytes = createFileBytes(128_000)

    val res =
      ctx
        .syncSend(
          device = Selectors.serial(device.serial),
          remoteFilePath = filePath,
          remoteFileModeBits = MODE_RW_OWNER,
          remoteFileTimeEpochSecs = FILE_TIME_SECS,
          data = fileBytes,
          bufferSize = 1_024,
          recordProgress = true,
        )
        .expectOk()

    assertProgressCompleted(res.progress, filePath, fileBytes.size.toLong())
    assertDeviceFile(device, filePath, fileBytes)
  }

  @Test
  fun syncSendEmptyFile() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val filePath = "/sdcard/foo/empty.bin"

    val res =
      ctx
        .syncSend(
          device = Selectors.serial(device.serial),
          remoteFilePath = filePath,
          remoteFileModeBits = MODE_RW_OWNER,
          remoteFileTimeEpochSecs = FILE_TIME_SECS,
          data = ByteArray(0),
          bufferSize = 1_024,
          recordProgress = true,
        )
        .expectOk()

    assertProgressCompleted(res.progress, filePath, 0L)
    assertDeviceFile(device, filePath, ByteArray(0))
  }

  @Test
  fun syncSendTwoFilesInSameSession() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val syncId = ctx.syncOpen(Selectors.serial(device.serial)).expectOk()
    val bytes1 = createFileBytes(128_000)
    val bytes2 = createFileBytes(96_000)

    val r1 =
      ctx
        .syncSend(
          syncHandleId = syncId,
          remoteFilePath = "/sdcard/foo/bar1.bin",
          remoteFileModeBits = MODE_RW_OWNER,
          remoteFileTimeEpochSecs = 1_000_000L,
          data = bytes1,
          bufferSize = 1_024,
          recordProgress = true,
        )
        .expectOk()
    val r2 =
      ctx
        .syncSend(
          syncHandleId = syncId,
          remoteFilePath = "/sdcard/foo/bar2.bin",
          remoteFileModeBits = MODE_RW_OWNER,
          remoteFileTimeEpochSecs = 2_000_000L,
          data = bytes2,
          bufferSize = 1_024,
          recordProgress = true,
        )
        .expectOk()
    ctx.syncShutdown(syncId).expectOk()

    assertProgressCompleted(r1.progress, "/sdcard/foo/bar1.bin", bytes1.size.toLong())
    assertProgressCompleted(r2.progress, "/sdcard/foo/bar2.bin", bytes2.size.toLong())
    assertDeviceFile(device, "/sdcard/foo/bar1.bin", bytes1, expectedMtimeSecs = 1_000_000L)
    assertDeviceFile(device, "/sdcard/foo/bar2.bin", bytes2, expectedMtimeSecs = 2_000_000L)
  }

  @Test
  fun syncSendFileWithNoDateUsesCurrentTime() =
    conformanceTest(overrideUtcNowEpochSecs = 1_234_567L) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val filePath = "/sdcard/foo/now.bin"
      val fileBytes = createFileBytes(1_024)

      val res =
        ctx
          .syncSend(
            device = Selectors.serial(device.serial),
            remoteFilePath = filePath,
            remoteFileModeBits = MODE_RW_OWNER,
            remoteFileTimeEpochSecs = null,
            data = fileBytes,
            bufferSize = 1_024,
            recordProgress = true,
          )
          .expectOk()

      assertProgressCompleted(res.progress, filePath, fileBytes.size.toLong())
      assertDeviceFile(device, filePath, fileBytes, expectedMtimeSecs = 1_234_567L)
    }

  @Test
  fun syncRecvFile() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val filePath = "/sdcard/foo/bar.bin"
    val fileBytes = createFileBytes(128_000)
    device.createFile(filePath, MODE_RW_OWNER, FILE_TIME_SECS.toInt(), fileBytes)

    val res =
      ctx
        .syncRecv(device = Selectors.serial(device.serial), remoteFilePath = filePath, bufferSize = 1_024, recordProgress = true)
        .expectOk()

    assertProgressCompleted(res.progress, filePath, fileBytes.size.toLong())
    Assert.assertArrayEquals(fileBytes, res.data.toByteArray())
  }

  @Test
  fun syncRecvTwoFilesInSameSession() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val bytes1 = createFileBytes(10)
    val bytes2 = createFileBytes(12)
    device.createFile("/sdcard/foo/bar1.bin", MODE_RW_OWNER, 1_000_000, bytes1)
    device.createFile("/sdcard/foo/bar2.bin", MODE_RW_OWNER, 2_000_000, bytes2)

    val syncId = ctx.syncOpen(Selectors.serial(device.serial)).expectOk()
    val r1 =
      ctx.syncRecv(syncHandleId = syncId, remoteFilePath = "/sdcard/foo/bar1.bin", bufferSize = 1_024, recordProgress = true).expectOk()
    val r2 =
      ctx.syncRecv(syncHandleId = syncId, remoteFilePath = "/sdcard/foo/bar2.bin", bufferSize = 1_024, recordProgress = true).expectOk()
    ctx.syncShutdown(syncId).expectOk()

    assertProgressCompleted(r1.progress, "/sdcard/foo/bar1.bin", bytes1.size.toLong())
    assertProgressCompleted(r2.progress, "/sdcard/foo/bar2.bin", bytes2.size.toLong())
    Assert.assertArrayEquals(bytes1, r1.data.toByteArray())
    Assert.assertArrayEquals(bytes2, r2.data.toByteArray())
  }

  @Test
  fun syncSendThenRecvInSameSession() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val filePath = "/sdcard/foo/roundtrip.bin"
    val fileBytes = createFileBytes(10_000)

    val syncId = ctx.syncOpen(Selectors.serial(device.serial)).expectOk()
    val sendRes =
      ctx
        .syncSend(
          syncHandleId = syncId,
          remoteFilePath = filePath,
          remoteFileModeBits = MODE_RW_OWNER,
          remoteFileTimeEpochSecs = FILE_TIME_SECS,
          data = fileBytes,
          bufferSize = 1_024,
          recordProgress = true,
        )
        .expectOk()
    val recvRes = ctx.syncRecv(syncHandleId = syncId, remoteFilePath = filePath, bufferSize = 1_024, recordProgress = true).expectOk()
    ctx.syncShutdown(syncId).expectOk()

    assertProgressCompleted(sendRes.progress, filePath, fileBytes.size.toLong())
    assertProgressCompleted(recvRes.progress, filePath, fileBytes.size.toLong())
    Assert.assertArrayEquals(fileBytes, recvRes.data.toByteArray())
  }

  @Test
  fun syncRecvNonExistentFileFails() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val err = ctx.syncRecv(device = Selectors.serial(device.serial), remoteFilePath = "/sdcard/foo/missing.bin").expectError()
    Assert.assertEquals(ErrorKind.ERROR_KIND_DEVICE_FAIL, err.kind)
  }

  @Test
  fun syncSendFromDiskAndRecvToDisk() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = Selectors.serial(device.serial)
    val tmpDir = Files.createTempDirectory("sync_conformance")
    try {
      val srcPath = tmpDir.resolve("src.bin")
      val dstPath = tmpDir.resolve("dst.bin")
      val payload = createFileBytes(40_000)
      Files.write(srcPath, payload)

      ctx
        .syncSend(
          device = selector,
          remoteFilePath = "/sdcard/foo/disk.bin",
          remoteFileModeBits = MODE_RW_OWNER,
          remoteFileTimeEpochSecs = FILE_TIME_SECS,
          localFilePath = srcPath.toAbsolutePath().toString(),
          recordProgress = true,
        )
        .expectOk()
      ctx
        .syncRecv(
          device = selector,
          remoteFilePath = "/sdcard/foo/disk.bin",
          localFilePath = dstPath.toAbsolutePath().toString(),
          recordProgress = true,
        )
        .expectOk()

      Assert.assertArrayEquals(payload, Files.readAllBytes(dstPath))
    } finally {
      tmpDir.toFile().deleteRecursively()
    }
  }

  @Test
  fun syncStatFileAndMissingFile() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    val selector = Selectors.serial(device.serial)
    val filePath = "/sdcard/foo/bar.bin"
    device.createFile(filePath, MODE_RW_OWNER, FILE_TIME_SECS.toInt(), createFileBytes(128_000))

    val statRes = ctx.syncStat(device = selector, remoteFilePath = filePath).expectOk()
    Assert.assertTrue(statRes.hasStat())
    Assert.assertEquals(MODE_RW_OWNER, statRes.stat.modeBits)
    Assert.assertEquals("rw-------", statRes.stat.posixString)
    Assert.assertEquals(128_000, statRes.stat.size)
    Assert.assertEquals(FILE_TIME_SECS, statRes.stat.lastModifiedEpochSecs)

    val missing = ctx.syncStat(device = selector, remoteFilePath = "/sdcard/foo/missing.bin").expectOk()
    Assert.assertFalse(missing.hasStat())
  }

  @Test
  fun syncListDirectoryAndMultipleCollections() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    for (i in 1..9) {
      device.createFile("/sdcard/foo/bar.bin_$i", MODE_RW_OWNER, FILE_TIME_SECS.toInt(), createFileBytes(1_000))
    }

    val syncId = ctx.syncOpen(Selectors.serial(device.serial)).expectOk()
    val list1 = ctx.syncList(syncHandleId = syncId, remoteFilePath = "/sdcard/foo").expectOk()
    val list2 = ctx.syncList(syncHandleId = syncId, remoteFilePath = "/sdcard/foo").expectOk()
    ctx.syncShutdown(syncId).expectOk()

    for (list in listOf(list1, list2)) {
      Assert.assertEquals(9, list.entriesCount)
      list.entriesList
        .sortedBy { it.fileName }
        .forEachIndexed { idx, entry ->
          Assert.assertEquals("bar.bin_${idx + 1}", entry.fileName)
          Assert.assertEquals(1_000, entry.fileStat.size)
          Assert.assertEquals("rw-------", entry.fileStat.posixString)
        }
    }
  }

  @Test
  fun syncListDotEntriesOption() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 20)
    val selector = Selectors.serial(device.serial)
    for (name in listOf(".foo", "bar.blah")) {
      device.createFile("/sdcard/foo/$name", MODE_RW_OWNER, FILE_TIME_SECS.toInt(), createFileBytes(1_000))
    }

    val defaultEntries = ctx.syncList(device = selector, remoteFilePath = "/sdcard/foo").expectOk().entriesList.map { it.fileName }.sorted()
    Assert.assertEquals(listOf(".foo", "bar.blah"), defaultEntries)

    val allEntries =
      ctx
        .syncList(device = selector, remoteFilePath = "/sdcard/foo", skipDotEntries = false)
        .expectOk()
        .entriesList
        .map { it.fileName }
        .sorted()
    Assert.assertEquals(listOf(".", "..", ".foo", "bar.blah"), allEntries)
  }

  @Test
  fun syncListAfterCloseFails() = conformanceTest { ctx ->
    val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
    device.createFile("/sdcard/foo/a.bin", MODE_RW_OWNER, FILE_TIME_SECS.toInt(), createFileBytes(10))

    val syncId = ctx.syncOpen(Selectors.serial(device.serial)).expectOk()
    ctx.syncShutdown(syncId, keepClosedHandle = true).expectOk()

    val err = ctx.syncList(syncHandleId = syncId, remoteFilePath = "/sdcard/foo").expectError()
    Assert.assertEquals(ErrorKind.ERROR_KIND_IO, err.kind)
  }

  // --- Sync v2: STAT_V2 / LIST_V2 ---

  @Test
  fun syncStatV2FileAndMissingFile() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val selector = Selectors.serial(device.serial)
      val filePath = "/sdcard/foo/bar.bin"
      device.createFile(filePath, MODE_RW_OWNER, FILE_TIME_SECS.toInt(), createFileBytes(128_000))

      val stat = ctx.syncStatV2(device = selector, remoteFilePath = filePath).expectOk()
      Assert.assertEquals(0, stat.errno)
      Assert.assertEquals(MODE_RW_OWNER, stat.modeBits)
      Assert.assertEquals(128_000L, stat.size)
      Assert.assertEquals(FILE_TIME_SECS, stat.lastModifiedEpochSecs)
      Assert.assertEquals(FILE_TIME_SECS, stat.creationEpochSecs)
      Assert.assertEquals(FILE_TIME_SECS, stat.lastAccessEpochSecs)

      val missing = ctx.syncStatV2(device = selector, remoteFilePath = "/sdcard/foo/missing.bin").expectOk()
      Assert.assertEquals(2, missing.errno)
      Assert.assertEquals(0, missing.modeBits)
      Assert.assertEquals(0L, missing.size)
    }

  @Test
  fun syncStatV2FallbackAndNoFallbackOnOlderDevice() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 20)
      val selector = Selectors.serial(device.serial)
      val filePath = "/sdcard/foo/bar.bin"
      device.createFile(filePath, MODE_RW_OWNER, FILE_TIME_SECS.toInt(), createFileBytes(128_000))

      val stat = ctx.syncStatV2(device = selector, remoteFilePath = filePath, fallbackToStatV1 = true).expectOk()
      Assert.assertEquals(0, stat.errno)
      Assert.assertEquals(MODE_RW_OWNER, stat.modeBits)
      Assert.assertEquals(128_000L, stat.size)
      Assert.assertEquals(FILE_TIME_SECS, stat.lastModifiedEpochSecs)
      Assert.assertEquals(0L, stat.creationEpochSecs)

      val err = ctx.syncStatV2(device = selector, remoteFilePath = filePath, fallbackToStatV1 = false).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_DEVICE_FAIL, err.kind)
    }

  @Test
  fun syncListV2Works() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      for (i in 1..9) {
        device.createFile("/sdcard/foo/bar.bin_$i", MODE_RW_OWNER, FILE_TIME_SECS.toInt(), createFileBytes(1_000))
      }

      val list =
        ctx.syncListV2(device = Selectors.serial(device.serial), remoteFilePath = "/sdcard/foo", fallbackToListV1 = false).expectOk()
      Assert.assertEquals(9, list.entriesCount)
      list.entriesList
        .sortedBy { it.fileName }
        .forEachIndexed { idx, entry ->
          Assert.assertEquals("bar.bin_${idx + 1}", entry.fileName)
          Assert.assertEquals(0, entry.fileStat.errno)
          Assert.assertEquals(1_000L, entry.fileStat.size)
          Assert.assertEquals(FILE_TIME_SECS, entry.fileStat.lastModifiedEpochSecs)
          Assert.assertEquals("rw-------", entry.fileStat.posixString)
        }
    }

  @Test
  fun syncListV2FallbackDotEntriesAndNoFallbackOnOlderDevice() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 20)
      val selector = Selectors.serial(device.serial)
      for (name in listOf(".foo", "bar.blah")) {
        device.createFile("/sdcard/foo/$name", MODE_RW_OWNER, FILE_TIME_SECS.toInt(), createFileBytes(1_000))
      }

      val defaultNames =
        ctx.syncListV2(device = selector, remoteFilePath = "/sdcard/foo").expectOk().entriesList.map { it.fileName }.sorted()
      Assert.assertEquals(listOf(".foo", "bar.blah"), defaultNames)

      val allNames =
        ctx
          .syncListV2(device = selector, remoteFilePath = "/sdcard/foo", skipDotEntries = false)
          .expectOk()
          .entriesList
          .map { it.fileName }
          .sorted()
      Assert.assertEquals(listOf(".", "..", ".foo", "bar.blah"), allNames)

      val err = ctx.syncListV2(device = selector, remoteFilePath = "/sdcard/foo", fallbackToListV1 = false).expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_DEVICE_FAIL, err.kind)
    }

  // --- Sync v2: SEND_V2 + LZ4 ---

  @Test
  fun syncSendV2UsesLz4ByDefault() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
      val filePath = "/sdcard/foo/bar.txt"
      val fileBytes = createCompressibleBytes(3_000_000)

      val res =
        ctx
          .syncSendV2(
            device = Selectors.serial(device.serial),
            remoteFilePath = filePath,
            remoteFileModeBits = MODE_RW_OWNER,
            remoteFileTimeEpochSecs = FILE_TIME_SECS,
            data = fileBytes,
            recordProgress = true,
          )
          .expectOk()

      assertDeviceFile(device, filePath, fileBytes)
      val req = device.syncSendRequests().single()
      Assert.assertEquals("SND2", req.requestId)
      Assert.assertEquals(filePath, req.path)
      Assert.assertEquals(MODE_RW_OWNER, req.mode)
      Assert.assertEquals(FLAG_LZ4, req.flags)
      Assert.assertTrue("Payload (${req.payload.size()} bytes) should be compressed", req.payload.size() < fileBytes.size / 2)
      Assert.assertTrue("Payload should span multiple DATA packets", req.dataPacketSizesCount > 1)
      assertFullDataPackets(req, MAX_DATA_PAYLOAD_SIZE)
      assertSingleLz4Frame(req.payload.toByteArray())
      assertProgressCompleted(res.progress, filePath, fileBytes.size.toLong())
    }

  @Test
  fun syncSendV2Lz4IncompressibleData() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
      val filePath = "/sdcard/foo/random.bin"
      val fileBytes = Random(1234).nextBytes(300_000)

      val res =
        ctx
          .syncSendV2(
            device = Selectors.serial(device.serial),
            remoteFilePath = filePath,
            remoteFileModeBits = MODE_RW_OWNER,
            remoteFileTimeEpochSecs = FILE_TIME_SECS,
            data = fileBytes,
            compression = SendV2Compression.SEND_V2_COMPRESSION_LZ4,
            recordProgress = true,
          )
          .expectOk()

      assertDeviceFile(device, filePath, fileBytes)
      val req = device.syncSendRequests().single()
      Assert.assertEquals(FLAG_LZ4, req.flags)
      Assert.assertTrue(req.payload.size() > fileBytes.size)
      assertFullDataPackets(req, MAX_DATA_PAYLOAD_SIZE)
      assertSingleLz4Frame(req.payload.toByteArray())
      assertProgressCompleted(res.progress, filePath, fileBytes.size.toLong())
    }

  @Test
  fun syncSendV2Lz4EmptyFile() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
      val filePath = "/sdcard/foo/empty.txt"

      val res =
        ctx
          .syncSendV2(
            device = Selectors.serial(device.serial),
            remoteFilePath = filePath,
            remoteFileModeBits = MODE_RW_OWNER,
            remoteFileTimeEpochSecs = FILE_TIME_SECS,
            data = ByteArray(0),
            recordProgress = true,
          )
          .expectOk()

      assertDeviceFile(device, filePath, ByteArray(0))
      val req = device.syncSendRequests().single()
      Assert.assertEquals(FLAG_LZ4, req.flags)
      Assert.assertEquals(listOf(LZ4_EMPTY_FRAME_SIZE), req.dataPacketSizesList)
      assertSingleLz4Frame(req.payload.toByteArray())
      assertProgressCompleted(res.progress, filePath, 0L)
    }

  @Test
  fun syncSendV2Lz4SmallBufferSize() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
      val filePath = "/sdcard/foo/smallbuf.txt"
      val fileBytes = createCompressibleBytes(500_000)

      val res =
        ctx
          .syncSendV2(
            device = Selectors.serial(device.serial),
            remoteFilePath = filePath,
            remoteFileModeBits = MODE_RW_OWNER,
            remoteFileTimeEpochSecs = FILE_TIME_SECS,
            data = fileBytes,
            bufferSize = 1_024,
            recordProgress = true,
          )
          .expectOk()

      assertDeviceFile(device, filePath, fileBytes)
      val req = device.syncSendRequests().single()
      Assert.assertEquals(FLAG_LZ4, req.flags)
      assertFullDataPackets(req, maxPayloadSize = 1_024 - DATA_HEADER_SIZE)
      assertSingleLz4Frame(req.payload.toByteArray())
      assertProgressCompleted(res.progress, filePath, fileBytes.size.toLong())
    }

  @Test
  fun syncSendV2WithoutCompression() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
      val filePath = "/sdcard/foo/uncompressed.txt"
      val fileBytes = createCompressibleBytes(200_000)

      val res =
        ctx
          .syncSendV2(
            device = Selectors.serial(device.serial),
            remoteFilePath = filePath,
            remoteFileModeBits = MODE_RW_OWNER,
            remoteFileTimeEpochSecs = FILE_TIME_SECS,
            data = fileBytes,
            compression = SendV2Compression.SEND_V2_COMPRESSION_NONE,
            recordProgress = true,
          )
          .expectOk()

      assertDeviceFile(device, filePath, fileBytes)
      val req = device.syncSendRequests().single()
      Assert.assertEquals("SND2", req.requestId)
      Assert.assertEquals(FLAG_NONE, req.flags)
      Assert.assertArrayEquals(fileBytes, req.payload.toByteArray())
      assertProgressCompleted(res.progress, filePath, fileBytes.size.toLong())
    }

  @Test
  fun syncSendV2DoesNotCompressWhenHostLacksLz4Feature() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.setFeatures(ctx.fakeAdb.features() - "sendrecv_v2_lz4")
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
      val filePath = "/sdcard/foo/nolz4.txt"
      val fileBytes = createCompressibleBytes(200_000)

      ctx
        .syncSendV2(
          device = Selectors.serial(device.serial),
          remoteFilePath = filePath,
          remoteFileModeBits = MODE_RW_OWNER,
          remoteFileTimeEpochSecs = FILE_TIME_SECS,
          data = fileBytes,
        )
        .expectOk()

      assertDeviceFile(device, filePath, fileBytes)
      val req = device.syncSendRequests().single()
      Assert.assertEquals("SND2", req.requestId)
      Assert.assertEquals(FLAG_NONE, req.flags)
      Assert.assertArrayEquals(fileBytes, req.payload.toByteArray())
    }

  @Test
  fun syncSendV2ExplicitLz4EvenWithoutHostFeature() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      ctx.fakeAdb.setFeatures(ctx.fakeAdb.features() - "sendrecv_v2_lz4")
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
      val filePath = "/sdcard/foo/forcelz4.txt"
      val fileBytes = createCompressibleBytes(200_000)

      ctx
        .syncSendV2(
          device = Selectors.serial(device.serial),
          remoteFilePath = filePath,
          remoteFileModeBits = MODE_RW_OWNER,
          remoteFileTimeEpochSecs = FILE_TIME_SECS,
          data = fileBytes,
          compression = SendV2Compression.SEND_V2_COMPRESSION_LZ4,
        )
        .expectOk()

      assertDeviceFile(device, filePath, fileBytes)
      val req = device.syncSendRequests().single()
      Assert.assertEquals("SND2", req.requestId)
      Assert.assertEquals(FLAG_LZ4, req.flags)
      assertSingleLz4Frame(req.payload.toByteArray())
    }

  @Test
  fun syncSendV2ExplicitLz4FailsWhenDeviceLacksLz4() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 30)
      val filePath = "/sdcard/foo/fail.txt"
      val err =
        ctx
          .syncSendV2(
            device = Selectors.serial(device.serial),
            remoteFilePath = filePath,
            remoteFileModeBits = MODE_RW_OWNER,
            remoteFileTimeEpochSecs = FILE_TIME_SECS,
            data = createCompressibleBytes(1_000),
            compression = SendV2Compression.SEND_V2_COMPRESSION_LZ4,
            allowErrorKinds =
              AllowedErrorKinds(
                setOf(ErrorKind.ERROR_KIND_DEVICE_FAIL, ErrorKind.ERROR_KIND_IO),
                "adbd rejects SND2 unknown flags and immediately closes sync socket mid-write",
              ),
          )
          .expectError()
      Assert.assertTrue(
        "Expected DEVICE_FAIL or IO, got ${err.kind}",
        err.kind == ErrorKind.ERROR_KIND_DEVICE_FAIL || err.kind == ErrorKind.ERROR_KIND_IO,
      )
      if (err.kind == ErrorKind.ERROR_KIND_DEVICE_FAIL) {
        Assert.assertEquals("unknown flags: $FLAG_LZ4", err.failMessage)
      }
      Assert.assertFalse(device.getFile(filePath).exists)
    }

  @Test
  fun syncSendV2FallsBackToV1OnOlderDevice() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 29)
      val filePath = "/sdcard/foo/v1fallback.txt"
      val fileBytes = createCompressibleBytes(200_000)

      val res =
        ctx
          .syncSendV2(
            device = Selectors.serial(device.serial),
            remoteFilePath = filePath,
            remoteFileModeBits = MODE_RW_OWNER,
            remoteFileTimeEpochSecs = FILE_TIME_SECS,
            data = fileBytes,
            recordProgress = true,
          )
          .expectOk()

      assertDeviceFile(device, filePath, fileBytes)
      val req = device.syncSendRequests().single()
      Assert.assertEquals("SEND", req.requestId)
      Assert.assertArrayEquals(fileBytes, req.payload.toByteArray())
      assertProgressCompleted(res.progress, filePath, fileBytes.size.toLong())
    }

  @Test
  fun syncSendV2FailsOnOlderDeviceWhenFallbackDisabled() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 29)
      val filePath = "/sdcard/foo/nofallback.txt"
      val err =
        ctx
          .syncSendV2(
            device = Selectors.serial(device.serial),
            remoteFilePath = filePath,
            remoteFileModeBits = MODE_RW_OWNER,
            remoteFileTimeEpochSecs = FILE_TIME_SECS,
            data = createCompressibleBytes(1_000),
            fallbackToSendV1 = false,
            allowErrorKinds =
              AllowedErrorKinds(
                setOf(ErrorKind.ERROR_KIND_DEVICE_FAIL, ErrorKind.ERROR_KIND_IO),
                "adbd rejects unknown SND2 command and immediately closes sync socket mid-write",
              ),
          )
          .expectError()
      Assert.assertTrue(
        "Expected DEVICE_FAIL or IO, got ${err.kind}",
        err.kind == ErrorKind.ERROR_KIND_DEVICE_FAIL || err.kind == ErrorKind.ERROR_KIND_IO,
      )
      if (err.kind == ErrorKind.ERROR_KIND_DEVICE_FAIL) {
        Assert.assertEquals("unknown command SND2", err.failMessage)
      }
      Assert.assertFalse(device.getFile(filePath).exists)
    }

  @Test
  fun syncSendV2NeverCompressesSymlinks() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
      val linkPath = "/data/local/tmp/link"
      val linkModeBits = 0xA1FF // lrwxrwxrwx
      val linkTarget = "/data/local/tmp/target\u0000".toByteArray(Charsets.UTF_8)

      ctx
        .syncSendV2(
          device = Selectors.serial(device.serial),
          remoteFilePath = linkPath,
          remoteFileModeBits = linkModeBits,
          remoteFileTimeEpochSecs = FILE_TIME_SECS,
          data = linkTarget,
          compression = SendV2Compression.SEND_V2_COMPRESSION_LZ4,
        )
        .expectOk()

      val req = device.syncSendRequests().single()
      Assert.assertEquals("SND2", req.requestId)
      Assert.assertEquals(FLAG_NONE, req.flags)
      Assert.assertArrayEquals(linkTarget, req.payload.toByteArray())
      assertDeviceFile(device, linkPath, linkTarget, expectedModeBits = linkModeBits)
    }

  @Test
  fun syncSendV2MultipleFilesInSameSession() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
      val b1 = createCompressibleBytes(300_000)
      val b2 = createCompressibleBytes(100_000)
      val b3 = createCompressibleBytes(250_000)

      val syncId = ctx.syncOpen(Selectors.serial(device.serial)).expectOk()
      ctx
        .syncSendV2(
          syncHandleId = syncId,
          remoteFilePath = "/sdcard/foo/b1.txt",
          remoteFileModeBits = MODE_RW_OWNER,
          remoteFileTimeEpochSecs = FILE_TIME_SECS,
          data = b1,
        )
        .expectOk()
      ctx
        .syncSendV2(
          syncHandleId = syncId,
          remoteFilePath = "/sdcard/foo/b2.txt",
          remoteFileModeBits = MODE_RW_OWNER,
          remoteFileTimeEpochSecs = FILE_TIME_SECS,
          data = b2,
          compression = SendV2Compression.SEND_V2_COMPRESSION_NONE,
        )
        .expectOk()
      ctx
        .syncSendV2(
          syncHandleId = syncId,
          remoteFilePath = "/sdcard/foo/b3.txt",
          remoteFileModeBits = MODE_RW_OWNER,
          remoteFileTimeEpochSecs = FILE_TIME_SECS,
          data = b3,
        )
        .expectOk()
      ctx.syncShutdown(syncId).expectOk()

      assertDeviceFile(device, "/sdcard/foo/b1.txt", b1)
      assertDeviceFile(device, "/sdcard/foo/b2.txt", b2)
      assertDeviceFile(device, "/sdcard/foo/b3.txt", b3)
      Assert.assertEquals(listOf(FLAG_LZ4, FLAG_NONE, FLAG_LZ4), device.syncSendRequests().map { it.flags })
    }

  @Test
  fun syncSendV2RejectsInvalidBufferSize() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val dev31 = ctx.fakeAdb.connectDevice(serial = "dev31", sdkMajor = 31)
      val dev29 = ctx.fakeAdb.connectDevice(serial = "dev29", sdkMajor = 29)

      val err31 =
        ctx
          .syncSendV2(
            device = Selectors.serial(dev31.serial),
            remoteFilePath = "/sdcard/foo/bad.txt",
            remoteFileModeBits = MODE_RW_OWNER,
            remoteFileTimeEpochSecs = FILE_TIME_SECS,
            data = createCompressibleBytes(1_000),
            bufferSize = DATA_HEADER_SIZE,
          )
          .expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_INVALID_ARGUMENT, err31.kind)
      Assert.assertTrue(dev31.syncSendRequests().isEmpty())

      val err29 =
        ctx
          .syncSendV2(
            device = Selectors.serial(dev29.serial),
            remoteFilePath = "/sdcard/foo/bad.txt",
            remoteFileModeBits = MODE_RW_OWNER,
            remoteFileTimeEpochSecs = FILE_TIME_SECS,
            data = createCompressibleBytes(1_000),
            bufferSize = DATA_HEADER_SIZE,
          )
          .expectError()
      Assert.assertEquals(ErrorKind.ERROR_KIND_INVALID_ARGUMENT, err29.kind)
      Assert.assertTrue(dev29.syncSendRequests().isEmpty())
    }

  @Test
  fun syncSendV2FromDiskPath() =
    conformanceTest(serverDiffMode = ServerDiffMode.CACHE_BACKED_DEVICE_CALL) { ctx ->
      val device = ctx.fakeAdb.connectDevice(serial = "1234", sdkMajor = 31)
      val filePath = "/sdcard/foo/fromdisk.txt"
      val fileBytes = createCompressibleBytes(200_000)
      val tmpDir = Files.createTempDirectory("sync_v2_disk")
      try {
        val srcPath = tmpDir.resolve("source.txt")
        Files.write(srcPath, fileBytes)
        ctx
          .syncSendV2(
            device = Selectors.serial(device.serial),
            remoteFilePath = filePath,
            remoteFileModeBits = MODE_RW_OWNER,
            remoteFileTimeEpochSecs = FILE_TIME_SECS,
            localFilePath = srcPath.toAbsolutePath().toString(),
          )
          .expectOk()
        assertDeviceFile(device, filePath, fileBytes)
        Assert.assertEquals(FLAG_LZ4, device.syncSendRequests().single().flags)
      } finally {
        tmpDir.toFile().deleteRecursively()
      }
    }
}
