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

#include "tools/base/android-test/coverage/agent/native/switch_default_goto_filter.h"

#include "slicer/code_ir.h"
#include "slicer/dex_bytecode.h"
#include "slicer/dex_format.h"
#include "tools/base/android-test/coverage/agent/native/filter_interface.h"

namespace coverage {

namespace {

bool IsSwitch(dex::Opcode opcode) {
  return opcode == dex::OP_PACKED_SWITCH || opcode == dex::OP_SPARSE_SWITCH;
}

bool IsGoto(dex::Opcode opcode) {
  return opcode == dex::OP_GOTO || opcode == dex::OP_GOTO_16 ||
         opcode == dex::OP_GOTO_32;
}

// Returns the bytecode after `switch_bytecode`, where the switch goes when no
// case matches, if no label comes in between, so that no case and no other
// jump goes there, and no line number does, so that it has the line of the
// switch. Otherwise returns nullptr.
lir::Bytecode* DefaultOnlyCode(lir::Bytecode* switch_bytecode) {
  for (auto* node = switch_bytecode->next; node != nullptr; node = node->next) {
    if (auto* bytecode = dynamic_cast<lir::Bytecode*>(node)) {
      return bytecode;
    }
    if (dynamic_cast<lir::Label*>(node) != nullptr) {
      return nullptr;
    }
    auto* annotation = dynamic_cast<lir::DbgInfoAnnotation*>(node);
    if (annotation != nullptr &&
        annotation->dbg_opcode == dex::DBG_ADVANCE_LINE) {
      return nullptr;
    }
  }
  return nullptr;
}

}  // namespace

void SwitchDefaultGotoFilter::Filter(const FilterContext& context,
                                     ir::EncodedMethod* ir_method,
                                     lir::CodeIr& code_ir,
                                     FilterOutput& output) {
  for (auto* instr : code_ir.instructions) {
    auto* bytecode = dynamic_cast<lir::Bytecode*>(instr);
    if (bytecode == nullptr || !IsSwitch(bytecode->opcode)) {
      continue;
    }
    lir::Bytecode* jump = DefaultOnlyCode(bytecode);
    if (jump != nullptr && IsGoto(jump->opcode)) {
      output.Ignore(jump, jump);
    }
  }
}

REGISTER_FILTER(SwitchDefaultGotoFilter)

}  // namespace coverage
