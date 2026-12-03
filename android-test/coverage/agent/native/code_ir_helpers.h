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

#ifndef COVERAGE_AGENT_CODE_IR_HELPERS_H_
#define COVERAGE_AGENT_CODE_IR_HELPERS_H_

#include <cstdint>
#include <optional>

#include "slicer/code_ir.h"
#include "slicer/dex_bytecode.h"

namespace coverage {

// Tracks line numbers while walking a method's instructions in code order.
//
// Slicer places a DBG_ADVANCE_LINE annotation right before the first
// instruction of each line, and in a method with debug info also places one for
// the debug info's start line before them. That leading annotation is not a
// line number of the method, so LineNumberTracker skips it.
class LineNumberTracker {
 public:
  // Updates state for `instr` and returns true if `instr` is a line number
  // annotation of the method (after slicer's leading start-line annotation).
  bool Advance(const lir::Instruction* instr);

  bool has_line() const { return current_line_.has_value(); }

  // Current method line number, or std::nullopt before the first method line.
  std::optional<int32_t> current_line() const { return current_line_; }

 private:
  bool skipped_start_line_ = false;
  std::optional<int32_t> current_line_;
};

// Returns true if `opcode` writes the register (or register pair) of its first
// operand. Read-only operations (branches, switches, returns, throws, monitors,
// check-cast, fill-array-data, stores) and opcodes without a destination
// register (nop, invokes, filled-new-array, unused opcodes) return false.
bool WritesFirstOperand(dex::Opcode opcode);

// Returns true if `bytecode` writes register `reg` through its first operand
// (a single register or either half of a wide register pair).
bool WritesRegister(const lir::Bytecode* bytecode, int reg);

}  // namespace coverage

#endif  // COVERAGE_AGENT_CODE_IR_HELPERS_H_
