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

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * Length-prefixed binary framing (`u32` little-endian length + serialized Protobuf bytes) shared by `fakeadbserver_daemon` and its clients.
 */
object ControlFraming {

  private const val MAX_FRAME_BYTES = 128 * 1024 * 1024 // 128 MiB safety bound

  /**
   * Reads a single length-prefixed frame from [input], or returns `null` on clean EOF before the 4-byte length prefix. Throws
   * [EOFException] if EOF occurs mid-frame.
   */
  fun readFrame(input: InputStream): ByteArray? {
    val lenBuf = ByteArray(4)
    val first = input.read()
    if (first == -1) {
      return null
    }
    lenBuf[0] = first.toByte()
    readFully(input, lenBuf, 1, 3)

    val length =
      (lenBuf[0].toInt() and 0xFF) or
        ((lenBuf[1].toInt() and 0xFF) shl 8) or
        ((lenBuf[2].toInt() and 0xFF) shl 16) or
        ((lenBuf[3].toInt() and 0xFF) shl 24)
    if (length < 0 || length > MAX_FRAME_BYTES) {
      throw IllegalArgumentException("Invalid control frame length: $length")
    }

    val payload = ByteArray(length)
    readFully(input, payload, 0, length)
    return payload
  }

  /** Writes [payload] prefixed by its 4-byte little-endian length and flushes [output]. */
  fun writeFrame(output: OutputStream, payload: ByteArray) {
    val length = payload.size
    val lenBuf =
      byteArrayOf(
        (length and 0xFF).toByte(),
        ((length ushr 8) and 0xFF).toByte(),
        ((length ushr 16) and 0xFF).toByte(),
        ((length ushr 24) and 0xFF).toByte(),
      )
    output.write(lenBuf)
    output.write(payload)
    output.flush()
  }

  private fun readFully(input: InputStream, buf: ByteArray, offset: Int, length: Int) {
    var pos = offset
    var remaining = length
    while (remaining > 0) {
      val n = input.read(buf, pos, remaining)
      if (n < 0) {
        throw EOFException("Unexpected EOF while reading frame ($remaining bytes remaining)")
      }
      pos += n
      remaining -= n
    }
  }
}
