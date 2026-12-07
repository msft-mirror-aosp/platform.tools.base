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

package com.android.tools.screenshot.blame;

import com.android.tools.render.common.PreviewComponentTree;
import com.android.tools.render.common.PreviewComponentTreeKt;
import java.io.Reader;

/**
 * Java bridge to {@link PreviewComponentTreeKt#readComponentTreeFromJson(Reader)}.
 *
 * <p>{@code compose-preview-renderer} merges {@code tools.standalone-render.lib} via {@code
 * singlejar}, which overwrites {@code META-INF/unnamed.kotlin_module} and prevents {@code kotlinc}
 * from resolving top-level Kotlin functions in {@code PreviewComponentTreeKt}. Calling the JVM
 * facade method from Java preserves compile-time type safety without modifying {@code BUILD}
 * dependencies or duplicating JSON deserialization logic.
 */
final class ComponentTreeJsonReader {
  private ComponentTreeJsonReader() {}

  static PreviewComponentTree read(Reader reader) {
    return PreviewComponentTreeKt.readComponentTreeFromJson(reader);
  }
}
