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

package com.android.tools.ui.inspector.common;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/**
 * Helper for reading and writing framed messages over a stream. Used by both the host and the agent
 * to ensure consistent message framing.
 *
 * <p>The protocol format is: 1. Header: 8 bytes ("UIINSPCT") 2. Payload length: 4 bytes (Int,
 * big-endian) 3. Payload: 'length' bytes
 */
public final class FramingProtocol {
    private FramingProtocol() {}

    private static final String HEADER_STRING = "UIINSPCT";
    private static final byte[] HEADER = HEADER_STRING.getBytes(StandardCharsets.US_ASCII);
    private static final int HEADER_SIZE = HEADER.length;
    private static final int LENGTH_SIZE = Integer.BYTES;

    /**
     * Maximum payload size coalesced with the header and length into a single write. Small frames
     * are combined to avoid splitting them across multiple socket writes; larger payloads are
     * written directly after the prefix to avoid allocating a full copy of large messages in memory
     * (this class also runs inside the inspected app).
     */
    static final int MAX_COALESCED_PAYLOAD_BYTES = 64 * 1024;

    /**
     * Writes {@code payload} as a framed message to {@code outputStream}. Safe to call concurrently
     * on the same {@code outputStream}.
     */
    public static void writeMessage(OutputStream outputStream, byte[] payload) throws IOException {
        Objects.requireNonNull(outputStream, "outputStream");
        Objects.requireNonNull(payload, "payload");
        if (payload.length <= MAX_COALESCED_PAYLOAD_BYTES) {
            byte[] frame =
                    ByteBuffer.allocate(HEADER_SIZE + LENGTH_SIZE + payload.length)
                            .order(ByteOrder.BIG_ENDIAN)
                            .put(HEADER)
                            .putInt(payload.length)
                            .put(payload)
                            .array();
            synchronized (outputStream) {
                outputStream.write(frame);
                outputStream.flush();
            }
        } else {
            byte[] prefix =
                    ByteBuffer.allocate(HEADER_SIZE + LENGTH_SIZE)
                            .order(ByteOrder.BIG_ENDIAN)
                            .put(HEADER)
                            .putInt(payload.length)
                            .array();
            synchronized (outputStream) {
                outputStream.write(prefix);
                outputStream.write(payload);
                outputStream.flush();
            }
        }
    }

    public static byte[] readMessage(InputStream inputStream) throws IOException {
        DataInputStream dataInput = new DataInputStream(inputStream);
        byte[] header = new byte[HEADER_SIZE];
        dataInput.readFully(header);
        if (!Arrays.equals(header, HEADER)) {
            throw new IllegalStateException("Invalid header in framing protocol");
        }
        int length = dataInput.readInt();
        byte[] payload = new byte[length];
        dataInput.readFully(payload);
        return payload;
    }
}
