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
package com.android.tools.deployer.common;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DeployerOptionTest {

    @Test
    public void getEffectiveMaxDeltaInstallPatchSize_sizeNotSet_returnsDefault() {
        DeployerOption option = new DeployerOption.Builder().build();

        assertFalse(option.hasCustomMaxDeltaInstallPatchSize());
        assertEquals(
                PatchSetGenerator.DEFAULT_MAX_PATCHSET_SIZE,
                option.getEffectiveMaxDeltaInstallPatchSize());
    }

    @Test
    public void getEffectiveMaxDeltaInstallPatchSize_customSizeWithinBounds_returnsCustomSize() {
        int size = 100 * 1024 * 1024;
        DeployerOption option =
                new DeployerOption.Builder().setMaxDeltaInstallPatchSize(size).build();

        assertTrue(option.hasCustomMaxDeltaInstallPatchSize());
        assertEquals(size, option.getEffectiveMaxDeltaInstallPatchSize());
    }

    @Test
    public void getEffectiveMaxDeltaInstallPatchSize_customSizeAtUpperBound_returnsUpperBound() {
        DeployerOption option =
                new DeployerOption.Builder()
                        .setMaxDeltaInstallPatchSize(PatchSetGenerator.MAX_ALLOWED_PATCHSET_SIZE)
                        .build();

        assertEquals(
                PatchSetGenerator.MAX_ALLOWED_PATCHSET_SIZE,
                option.getEffectiveMaxDeltaInstallPatchSize());
    }

    @Test
    public void getEffectiveMaxDeltaInstallPatchSize_sizeAboveUpperBound_returnsUpperBound() {
        DeployerOption option =
                new DeployerOption.Builder().setMaxDeltaInstallPatchSize(Integer.MAX_VALUE).build();
        assertTrue(option.hasCustomMaxDeltaInstallPatchSize());
        assertEquals(PatchSetGenerator.MAX_ALLOWED_PATCHSET_SIZE, option.maxDeltaInstallPatchSize);
        assertEquals(
                PatchSetGenerator.MAX_ALLOWED_PATCHSET_SIZE,
                option.getEffectiveMaxDeltaInstallPatchSize());
    }
}
