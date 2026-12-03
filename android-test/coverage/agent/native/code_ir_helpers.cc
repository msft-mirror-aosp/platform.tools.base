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
#include "slicer/dex_bytecode.h"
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

bool WritesFirstOperand(dex::Opcode opcode) {
  if ((dex::GetVerifyFlagsFromOpcode(opcode) &
       (dex::kVerifyRegA | dex::kVerifyRegAWide)) == 0) {
    return false;
  }
  if (dex::GetFlagsFromOpcode(opcode) &
      (dex::kBranch | dex::kSwitch | dex::kReturn)) {
    return false;
  }
  switch (opcode) {
    case dex::OP_MONITOR_ENTER:
    case dex::OP_MONITOR_EXIT:
    case dex::OP_CHECK_CAST:
    case dex::OP_FILL_ARRAY_DATA:
    case dex::OP_THROW:
      return false;
    default:
      break;
  }
  // Stores read the register of their first operand.
  return !(opcode >= dex::OP_APUT && opcode <= dex::OP_APUT_SHORT) &&
         !(opcode >= dex::OP_IPUT && opcode <= dex::OP_IPUT_SHORT) &&
         !(opcode >= dex::OP_SPUT && opcode <= dex::OP_SPUT_SHORT) &&
         !(opcode >= dex::OP_IPUT_QUICK &&
           opcode <= dex::OP_IPUT_OBJECT_QUICK) &&
         !(opcode >= dex::OP_IPUT_BOOLEAN_QUICK &&
           opcode <= dex::OP_IPUT_SHORT_QUICK);
}

bool WritesRegister(const lir::Bytecode* bytecode, int reg) {
  if (bytecode == nullptr || reg < 0 || bytecode->operands.empty() ||
      !WritesFirstOperand(bytecode->opcode)) {
    return false;
  }
  const auto target = static_cast<dex::u4>(reg);
  if (auto* vreg = dynamic_cast<const lir::VReg*>(bytecode->operands[0])) {
    return vreg->reg == target;
  }
  if (auto* pair = dynamic_cast<const lir::VRegPair*>(bytecode->operands[0])) {
    return pair->base_reg == target ||
           (target > 0 && pair->base_reg == target - 1);
  }
  return false;
}

}  // namespace coverage
