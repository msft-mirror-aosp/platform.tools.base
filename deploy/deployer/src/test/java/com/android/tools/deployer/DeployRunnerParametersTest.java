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
package com.android.tools.deployer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.OptionalInt;
import org.junit.Test;

/** Tests for {@link DeployRunnerParameters#parse} handling of --max-delta-patch-size-mb. */
public class DeployRunnerParametersTest {

    private static final int BYTES_PER_MIB = 1024 * 1024;
    private static final String MAX_DELTA_PATCH_SIZE_MB_FLAG = "--max-delta-patch-size-mb=";

    /** Parses an "install" command line for a single apk, followed by the given flags. */
    private static DeployRunnerParameters parseInstallCommandWithFlags(String... flags) {
        String[] args = new String[flags.length + 3];
        args[0] = "install";
        args[1] = "com.example.app";
        args[2] = "/tmp/app.apk";
        System.arraycopy(flags, 0, args, 3, flags.length);
        return DeployRunnerParameters.parse(args);
    }

    /** Parses "--max-delta-patch-size-mb=[flagValue]" and returns the resulting size in bytes. */
    private static OptionalInt parseMaxDeltaPatchSizeBytes(String flagValue) {
        return parseInstallCommandWithFlags(MAX_DELTA_PATCH_SIZE_MB_FLAG + flagValue)
                .getMaxDeltaPatchSizeBytes();
    }

    /** Asserts that parsing "--max-delta-patch-size-mb=[flagValue]" fails naming that flag. */
    private static void assertParseThrowsForMaxDeltaPatchSizeMb(String flagValue) {
        try {
            parseMaxDeltaPatchSizeBytes(flagValue);
        } catch (RuntimeException e) {
            assertTrue(
                    "Unexpected message: " + e.getMessage(),
                    e.getMessage().contains("--max-delta-patch-size-mb"));
            return;
        }
        fail("Expected '" + MAX_DELTA_PATCH_SIZE_MB_FLAG + flagValue + "' to be rejected");
    }

    @Test
    public void parse_maxDeltaPatchSizeMbFlagAbsent_returnsEmptyMaxDeltaPatchSizeBytes() {
        assertFalse(parseInstallCommandWithFlags().getMaxDeltaPatchSizeBytes().isPresent());
    }

    @Test
    public void parse_maxDeltaPatchSizeMbIsLowerBoundOf1_returns1MibInBytes() {
        assertEquals(OptionalInt.of(BYTES_PER_MIB), parseMaxDeltaPatchSizeBytes("1"));
    }

    @Test
    public void parse_maxDeltaPatchSizeMbIs200_returns200MibInBytes() {
        assertEquals(OptionalInt.of(200 * BYTES_PER_MIB), parseMaxDeltaPatchSizeBytes("200"));
    }

    @Test
    public void parse_maxDeltaPatchSizeMbHasSurroundingWhitespace_returnsTrimmedValueInBytes() {
        assertEquals(OptionalInt.of(64 * BYTES_PER_MIB), parseMaxDeltaPatchSizeBytes(" 64 "));
    }

    @Test
    public void parse_maxDeltaPatchSizeMbIsZero_throwsRuntimeException() {
        assertParseThrowsForMaxDeltaPatchSizeMb("0");
    }

    @Test
    public void parse_maxDeltaPatchSizeMbIsNegative_throwsRuntimeException() {
        assertParseThrowsForMaxDeltaPatchSizeMb("-1");
    }

    @Test
    public void parse_maxDeltaPatchSizeMbIsAboveUpperBound_throwsRuntimeException() {
        assertParseThrowsForMaxDeltaPatchSizeMb("1025");
    }

    @Test
    public void parse_maxDeltaPatchSizeMbIsEmptyOrBlank_throwsRuntimeException() {
        assertParseThrowsForMaxDeltaPatchSizeMb("");
        assertParseThrowsForMaxDeltaPatchSizeMb("   ");
    }

    @Test
    public void parse_maxDeltaPatchSizeMbIsNotAnInteger_throwsRuntimeException() {
        assertParseThrowsForMaxDeltaPatchSizeMb("abc");
        assertParseThrowsForMaxDeltaPatchSizeMb("40MB");
        assertParseThrowsForMaxDeltaPatchSizeMb("1.5");
    }

    @Test
    public void parse_maxDeltaPatchSizeMbExceedsIntegerMaxValue_throwsRuntimeException() {
        assertParseThrowsForMaxDeltaPatchSizeMb("2147483648");
    }

    @Test
    public void parse_maxDeltaPatchSizeMbFlagWithoutEqualsSign_throwsUnknownFlagException() {
        try {
            parseInstallCommandWithFlags("--max-delta-patch-size-mb");
        } catch (RuntimeException e) {
            assertTrue(
                    "Unexpected message: " + e.getMessage(),
                    e.getMessage().contains("Unknown flag"));
            return;
        }
        fail("Expected '--max-delta-patch-size-mb' without '=<value>' to be rejected");
    }
}
