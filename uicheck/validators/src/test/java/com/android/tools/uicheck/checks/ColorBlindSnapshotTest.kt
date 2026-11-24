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

import com.android.tools.uicheck.checks.atf.solidImage
import com.android.tools.uicheck.snapshot.UiCheckSnapshot
import com.android.tools.visuallint.colorblindmode.ColorBlindMode
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ColorBlindSnapshotTest {
  @get:Rule val tempFolder = TemporaryFolder()

  /**
   * Verifies that `writeSimulatedImage` isolates PNG output under `colorblind/<mode>/`, normalizes Windows and leading slashes, and returns
   * `""` for blank, escaping, invalid, or unwritable paths.
   */
  @Test
  fun writesSimulatedImage() {
    val simulated = solidImage(16, 16, 0xFF336699.toInt())
    val snapshot =
      UiCheckSnapshot(
        name = "com.example.AppKt.Card",
        configurationDescription = "Tritanopes - Medium Phone",
        screenWidthPx = 16,
        screenHeightPx = 16,
        issues = emptyList(),
        previewId = "com.example.AppKt.Card_0_tritanopes",
      )
    val colorBlind = ColorBlindSnapshot(ColorBlindMode.TRITANOPES, snapshot, simulated)
    val outDir = tempFolder.newFolder("colorblind_out")

    assertEquals("", colorBlind.writeSimulatedImage(outDir, ""))
    assertEquals("", colorBlind.writeSimulatedImage(outDir, "   "))
    assertEquals("", colorBlind.writeSimulatedImage(outDir, "/"))
    assertEquals("", colorBlind.writeSimulatedImage(outDir, "."))
    assertEquals("", colorBlind.writeSimulatedImage(outDir, "../../Card_0.png"))
    assertFalse(File(outDir, "Card_0.png").exists())
    assertEquals("", colorBlind.writeSimulatedImage(outDir, "bad\u0000name.png"))

    val relPath = colorBlind.writeSimulatedImage(outDir, "\\com\\example\\Card_0.png")
    assertEquals("colorblind/tritanopes/com/example/Card_0.png", relPath)
    val written = File(outDir, relPath)
    assertTrue(written.isFile)
    assertEquals(0xFF336699.toInt(), ImageIO.read(written).getRGB(8, 8))

    File(outDir, "colorblind/tritanopes/blocked.png/keep").apply { parentFile.mkdirs() }.writeText("")
    assertEquals("", colorBlind.writeSimulatedImage(outDir, "blocked.png"))
  }
}
