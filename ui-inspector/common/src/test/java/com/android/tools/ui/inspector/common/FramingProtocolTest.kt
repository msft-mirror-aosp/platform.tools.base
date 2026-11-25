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

package com.android.tools.ui.inspector.common

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Objects
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Test

class FramingProtocolTest {

  @Test
  fun testWriteAndReadMessage() {
    val payload = "Hello, World!".toByteArray(Charsets.UTF_8)
    val outputStream = ByteArrayOutputStream()

    FramingProtocol.writeMessage(outputStream, payload)

    val inputStream = ByteArrayInputStream(outputStream.toByteArray())
    val readPayload = FramingProtocol.readMessage(inputStream)

    assertThat(readPayload).isEqualTo(payload)
  }

  @Test
  fun testWriteMessage_coalescesFrameIntoSingleWriteBeforeFlush() {
    val payload = "Hello, World!".toByteArray(Charsets.UTF_8)
    val stream = RecordingOutputStream()

    FramingProtocol.writeMessage(stream, payload)

    assertThat(stream.events).containsExactly(StreamEvent.WRITE, StreamEvent.FLUSH).inOrder()
    assertThat(stream.writes).hasSize(1)
    val expected = "UIINSPCT".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0, 0, payload.size.toByte()) + payload
    assertThat(stream.writes.single()).isEqualTo(expected)
    assertThat(FramingProtocol.readMessage(ByteArrayInputStream(stream.writes.single()))).isEqualTo(payload)
  }

  @Test
  fun testWriteMessage_emptyPayload_singleWriteAndRoundTrip() {
    val payload = ByteArray(0)
    val stream = RecordingOutputStream()

    FramingProtocol.writeMessage(stream, payload)

    assertThat(stream.events).containsExactly(StreamEvent.WRITE, StreamEvent.FLUSH).inOrder()
    assertThat(stream.writes).hasSize(1)
    val expected = "UIINSPCT".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0, 0, 0)
    assertThat(stream.writes.single()).isEqualTo(expected)
    assertThat(FramingProtocol.readMessage(ByteArrayInputStream(stream.writes.single()))).isEmpty()
  }

  @Test
  fun testWriteMessage_coalescedMultiByteLength_singleWriteAndBigEndianLength() {
    // 0x00001234 = 4,660 bytes: distinct non-zero low length bytes within the coalescing threshold.
    val payload = ByteArray(0x00001234) { (it and 0xFF).toByte() }
    val stream = RecordingOutputStream()

    FramingProtocol.writeMessage(stream, payload)

    assertThat(stream.events).containsExactly(StreamEvent.WRITE, StreamEvent.FLUSH).inOrder()
    assertThat(stream.writes).hasSize(1)
    val frame = stream.writes.single()
    assertThat(frame.size).isEqualTo(12 + payload.size)
    assertThat(frame.copyOfRange(0, 8)).isEqualTo("UIINSPCT".toByteArray(Charsets.US_ASCII))
    assertThat(frame.copyOfRange(8, 12)).isEqualTo(byteArrayOf(0x00, 0x00, 0x12, 0x34))
    assertThat(FramingProtocol.readMessage(ByteArrayInputStream(frame))).isEqualTo(payload)
  }

  @Test
  fun testWriteMessage_atCoalescingThreshold_singleWriteAndRoundTrip() {
    // 0x00010000 = 65,536 bytes (64 KiB): exact upper boundary of the coalesced path.
    val payload = ByteArray(FramingProtocol.MAX_COALESCED_PAYLOAD_BYTES) { (it and 0xFF).toByte() }
    val stream = RecordingOutputStream()

    FramingProtocol.writeMessage(stream, payload)

    assertThat(stream.events).containsExactly(StreamEvent.WRITE, StreamEvent.FLUSH).inOrder()
    assertThat(stream.writes).hasSize(1)
    val frame = stream.writes.single()
    assertThat(frame.size).isEqualTo(12 + payload.size)
    assertThat(frame.copyOfRange(0, 8)).isEqualTo("UIINSPCT".toByteArray(Charsets.US_ASCII))
    assertThat(frame.copyOfRange(8, 12)).isEqualTo(byteArrayOf(0x00, 0x01, 0x00, 0x00))
    assertThat(FramingProtocol.readMessage(ByteArrayInputStream(frame))).isEqualTo(payload)
  }

  @Test
  fun testWriteMessage_justAboveCoalescingThreshold_writesPrefixAndPayloadDirectly() {
    // 0x00010001 = 65,537 bytes: exact lower boundary of the uncoalesced path.
    val payload = ByteArray(FramingProtocol.MAX_COALESCED_PAYLOAD_BYTES + 1) { (it and 0xFF).toByte() }
    val stream = RecordingOutputStream()

    FramingProtocol.writeMessage(stream, payload)

    assertThat(stream.events).containsExactly(StreamEvent.WRITE, StreamEvent.WRITE, StreamEvent.FLUSH).inOrder()
    assertThat(stream.writes).hasSize(2)
    val expectedPrefix = "UIINSPCT".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x00, 0x01, 0x00, 0x01)
    assertThat(stream.writes[0]).isEqualTo(expectedPrefix)
    assertThat(stream.writes[1]).isEqualTo(payload)
    assertThat(stream.rawBuffers[1]).isSameAs(payload)
    assertThat(FramingProtocol.readMessage(ByteArrayInputStream(stream.writes[0] + stream.writes[1]))).isEqualTo(payload)
  }

  @Test
  fun testWriteMessage_largePayload_writesPrefixAndPayloadWithBigEndianLength() {
    // 0x00010203 = 66,051 bytes: distinct big-endian length bytes above the coalescing threshold.
    val payload = ByteArray(0x00010203) { (it and 0xFF).toByte() }
    val stream = RecordingOutputStream()

    FramingProtocol.writeMessage(stream, payload)

    assertThat(stream.events).containsExactly(StreamEvent.WRITE, StreamEvent.WRITE, StreamEvent.FLUSH).inOrder()
    assertThat(stream.writes).hasSize(2)
    val expectedPrefix = "UIINSPCT".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x00, 0x01, 0x02, 0x03)
    assertThat(stream.writes[0]).isEqualTo(expectedPrefix)
    assertThat(stream.writes[1]).isEqualTo(payload)
    assertThat(stream.rawBuffers[1]).isSameAs(payload)
    assertThat(FramingProtocol.readMessage(ByteArrayInputStream(stream.writes[0] + stream.writes[1]))).isEqualTo(payload)
  }

  @Test
  fun testWriteMessage_nullArguments_throwNullPointerException() {
    val stream = RecordingOutputStream()
    assertThrows(NullPointerException::class.java) { FramingProtocol.writeMessage(null, ByteArray(0)) }
    assertThrows(NullPointerException::class.java) { FramingProtocol.writeMessage(stream, null) }
    assertThat(stream.events).isEmpty()
  }

  @Test
  fun testReadMessageInvalidHeader() {
    val invalidData = "INVALID_HEADER".toByteArray(Charsets.US_ASCII) + ByteArray(4)
    val inputStream = ByteArrayInputStream(invalidData)

    try {
      FramingProtocol.readMessage(inputStream)
      fail("Expected IllegalStateException")
    } catch (e: IllegalStateException) {
      assertThat(e.message).contains("Invalid header")
    }
  }

  private enum class StreamEvent {
    WRITE,
    FLUSH,
  }

  private class RecordingOutputStream : OutputStream() {
    val writes = mutableListOf<ByteArray>()
    val rawBuffers = mutableListOf<ByteArray?>()
    val events = mutableListOf<StreamEvent>()

    override fun write(b: Int) {
      check(Thread.holdsLock(this)) { "write() called outside synchronized(outputStream)" }
      writes.add(byteArrayOf(b.toByte()))
      rawBuffers.add(null)
      events.add(StreamEvent.WRITE)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
      check(Thread.holdsLock(this)) { "write() called outside synchronized(outputStream)" }
      Objects.checkFromIndexSize(off, len, b.size)
      writes.add(b.copyOfRange(off, off + len))
      rawBuffers.add(b)
      events.add(StreamEvent.WRITE)
    }

    override fun flush() {
      check(Thread.holdsLock(this)) { "flush() called outside synchronized(outputStream)" }
      events.add(StreamEvent.FLUSH)
    }
  }
}
