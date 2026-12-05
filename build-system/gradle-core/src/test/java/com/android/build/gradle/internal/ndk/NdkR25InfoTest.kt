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

package com.android.build.gradle.internal.ndk

import com.android.SdkConstants.PLATFORM_DARWIN
import com.android.SdkConstants.PLATFORM_LINUX
import com.android.SdkConstants.PLATFORM_UNKNOWN
import com.android.SdkConstants.PLATFORM_WINDOWS
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NdkR25InfoTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private lateinit var ndkRoot: File

  @Before
  fun setUp() {
    ndkRoot = temporaryFolder.newFolder("ndk")
  }

  @Test
  fun testLinuxArm64NdkWithNativePrebuilt() {
    ndkRoot.resolve("toolchains/llvm/prebuilt/linux-arm64").mkdirs()

    val info = NdkR25Info(ndkRoot, PLATFORM_LINUX, "aarch64")

    assertThat(info.getStripExecutable("arm64-v8a")).isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/linux-arm64/bin/llvm-strip"))
    assertThat(info.getObjcopyExecutable("arm64-v8a")).isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/linux-arm64/bin/llvm-objcopy"))
    assertThat(info.getStlSharedObjectFile(Stl.LIBCXX_SHARED, "arm64-v8a"))
      .isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/linux-arm64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so"))
  }

  @Test
  fun testLinuxArm64ArchAlias() {
    ndkRoot.resolve("toolchains/llvm/prebuilt/linux-arm64").mkdirs()

    val info = NdkR25Info(ndkRoot, PLATFORM_LINUX, "arm64")

    assertThat(info.getStripExecutable("arm64-v8a")).isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/linux-arm64/bin/llvm-strip"))
  }

  @Test
  fun testLinuxArm64DefaultsToLinuxArm64WhenNoPrebuiltExists() {
    val info = NdkR25Info(ndkRoot, PLATFORM_LINUX, "aarch64")

    assertThat(info.getStripExecutable("arm64-v8a")).isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/linux-arm64/bin/llvm-strip"))
  }

  @Test
  fun testLinuxArm64FallsBackToX8664ForOlderNdk() {
    ndkRoot.resolve("toolchains/llvm/prebuilt/linux-x86_64").mkdirs()

    val info = NdkR25Info(ndkRoot, PLATFORM_LINUX, "aarch64")

    assertThat(info.getStripExecutable("arm64-v8a")).isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"))
    assertThat(info.getObjcopyExecutable("arm64-v8a")).isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-objcopy"))
  }

  @Test
  fun testLinuxArm64PrefersArm64WhenBothPrebuiltsExist() {
    ndkRoot.resolve("toolchains/llvm/prebuilt/linux-arm64").mkdirs()
    ndkRoot.resolve("toolchains/llvm/prebuilt/linux-x86_64").mkdirs()

    val info = NdkR25Info(ndkRoot, PLATFORM_LINUX, "aarch64")

    assertThat(info.getStripExecutable("arm64-v8a")).isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/linux-arm64/bin/llvm-strip"))
  }

  @Test
  fun testLinuxX8664UsesX8664EvenIfArm64Exists() {
    ndkRoot.resolve("toolchains/llvm/prebuilt/linux-arm64").mkdirs()
    ndkRoot.resolve("toolchains/llvm/prebuilt/linux-x86_64").mkdirs()

    val info = NdkR25Info(ndkRoot, PLATFORM_LINUX, "amd64")

    assertThat(info.getStripExecutable("arm64-v8a")).isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"))
  }

  @Test
  fun testDarwinAndWindowsHostTags() {
    val darwinInfo = NdkR25Info(ndkRoot, PLATFORM_DARWIN, "aarch64")
    assertThat(darwinInfo.getStripExecutable("arm64-v8a"))
      .isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/darwin-x86_64/bin/llvm-strip"))

    val windowsInfo = NdkR25Info(ndkRoot, PLATFORM_WINDOWS, "amd64")
    assertThat(windowsInfo.getStripExecutable("arm64-v8a"))
      .isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip"))

    val unknownInfo = NdkR25Info(ndkRoot, PLATFORM_UNKNOWN, "aarch64")
    assertThat(unknownInfo.getStripExecutable("arm64-v8a"))
      .isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"))
  }

  @Test
  fun testEmptyAndNullOsArchFallBackToX8664() {
    ndkRoot.resolve("toolchains/llvm/prebuilt/linux-arm64").mkdirs()

    val emptyArchInfo = NdkR25Info(ndkRoot, PLATFORM_LINUX, "")
    assertThat(emptyArchInfo.getStripExecutable("arm64-v8a"))
      .isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"))

    val nullArchInfo = NdkR25Info(ndkRoot, PLATFORM_LINUX, null)
    assertThat(nullArchInfo.getStripExecutable("arm64-v8a"))
      .isEqualTo(ndkRoot.resolve("toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"))
  }
}
