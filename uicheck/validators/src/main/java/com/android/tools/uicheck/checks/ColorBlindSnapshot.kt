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

package com.android.tools.uicheck.checks

import com.android.tools.uicheck.snapshot.UiCheckSnapshot
import com.android.tools.visuallint.colorblindmode.ColorBlindMode
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import java.nio.file.InvalidPathException
import java.util.Locale
import javax.imageio.ImageIO

/**
 * Color-blind evaluation result for a single failing [mode], pairing its [snapshot] findings with the [simulatedImage] produced by 3D-LUT
 * simulation so callers can save or crop the simulated screenshot.
 */
data class ColorBlindSnapshot(
  val mode: ColorBlindMode,
  val snapshot: UiCheckSnapshot,
  val simulatedImage: BufferedImage,
) {
  /**
   * Writes [simulatedImage] as a PNG at `colorblind/<mode>/<baseImagePath>` under [outputFolder] so it cannot collide with rendered batch
   * screenshots, and returns that relative path (or `""` if [baseImagePath] is blank, escapes `colorblind/<mode>/`, or writing fails).
   */
  fun writeSimulatedImage(outputFolder: File, baseImagePath: String): String {
    val normalized = baseImagePath.trim().replace('\\', '/').trimStart('/')
    if (normalized.isEmpty()) return ""
    val outputRoot = outputFolder.toPath().toAbsolutePath().normalize()
    val modeDir = outputRoot.resolve("colorblind").resolve(mode.name.lowercase(Locale.ROOT))
    val targetPath =
      try {
        modeDir.resolve(normalized).normalize()
      } catch (_: InvalidPathException) {
        return ""
      }
    if (!targetPath.startsWith(modeDir) || targetPath == modeDir) return ""
    val relativePath = outputRoot.relativize(targetPath).toString().replace('\\', '/')
    val targetFile = targetPath.toFile()
    return try {
      targetFile.parentFile?.mkdirs()
      if (ImageIO.write(simulatedImage, "png", targetFile)) relativePath else ""
    } catch (_: IOException) {
      ""
    }
  }
}
