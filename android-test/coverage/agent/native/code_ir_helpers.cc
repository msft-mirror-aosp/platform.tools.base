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

#include "tools/base/android-test/coverage/agent/native/code_ir_helpers.h"

#include <cstdint>

#include "slicer/code_ir.h"
#include "slicer/dex_format.h"

namespace coverage {

bool LineNumberTracker::Advance(const lir::Instruction* instr) {
  auto* annotation = dynamic_cast<const lir::DbgInfoAnnotation*>(instr);
  if (annotation == nullptr ||
      annotation->dbg_opcode != dex::DBG_ADVANCE_LINE ||
      annotation->operands.empty()) {
    return false;
  }
  auto* line = dynamic_cast<const lir::LineNumber*>(annotation->operands[0]);
  if (line == nullptr) {
    return false;
  }
  if (!skipped_start_line_) {
    skipped_start_line_ = true;
    return false;
  }
  current_line_ = static_cast<int32_t>(line->line);
  return true;
}

}  // namespace coverage
