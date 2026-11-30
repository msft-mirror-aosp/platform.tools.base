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

#include <gtest/gtest.h>

#include "slicer/code_ir.h"
#include "slicer/dex_bytecode.h"
#include "slicer/dex_format.h"
#include "tools/base/android-test/coverage/agent/native/filter_test_base.h"

namespace coverage {
namespace {

// What comes between the switch and the goto after it.
enum class Before {
  kNothing,
  kLabelOfCase,
  kLine,
  kCode,
  kEndOfTryBlock,
  kEndOfLocal
};

// Unit tests for SwitchDefaultGotoFilter.
class SwitchDefaultGotoFilterTest : public FilterTestBase {
 protected:
  // Runs the filter on `switch (x) { case 0: user(); }` on line 1, with
  // `opcode`, followed by `before` and a goto with `goto_opcode` to the code
  // after the switch, then the case on line 2 and the code after the switch on
  // line 3. With kLabelOfCase, case 1 of the packed switch goes to the goto,
  // and with kEndOfTryBlock, the switch ends a try block. Returns the goto.
  lir::Instruction* Filter(TestMethod& m, Before before,
                           dex::Opcode opcode = dex::OP_PACKED_SWITCH,
                           dex::Opcode goto_opcode = dex::OP_GOTO) {
    lir::Label* cases = m.NewLabel();
    lir::Label* zero = m.NewLabel();
    lir::Label* one = m.NewLabel();
    lir::Label* after = m.NewLabel();
    lir::Label* handler = m.NewLabel();
    lir::TryBlockBegin* try_block =
        before == Before::kEndOfTryBlock ? m.AddTryBlockBegin() : nullptr;
    m.AddLine(1);
    m.Add(opcode, {m.Reg(0), m.Target(cases)});
    if (before == Before::kLabelOfCase) {
      m.Place(one);
    } else if (before == Before::kLine) {
      m.AddLine(4);
    } else if (before == Before::kCode) {
      m.Add(dex::OP_INVOKE_STATIC,
            {m.Regs({}), m.MethodRef(kTestClassName, "generated", "()V")});
    } else if (before == Before::kEndOfTryBlock) {
      m.AddTryBlockEnd(try_block, handler);
    } else if (before == Before::kEndOfLocal) {
      m.code_ir().instructions.push_back(
          m.code_ir().Alloc<lir::DbgInfoAnnotation>(dex::DBG_END_LOCAL));
    }
    lir::Instruction* jump = m.Add(goto_opcode, {m.Target(after)});
    m.Place(zero);
    m.AddLine(2);
    m.Add(dex::OP_INVOKE_STATIC,
          {m.Regs({}), m.MethodRef(kTestClassName, "user", "()V")});
    m.Place(after);
    m.AddLine(3);
    m.Add(dex::OP_RETURN_VOID);
    if (try_block != nullptr) {
      m.Place(handler);
      m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
      m.Add(dex::OP_THROW, {m.Reg(1)});
    }
    m.Place(cases);
    if (opcode == dex::OP_SPARSE_SWITCH) {
      m.AddSparseSwitchPayload({{0, zero}});
    } else if (before == Before::kLabelOfCase) {
      m.AddPackedSwitchPayload(0, {zero, one});
    } else {
      m.AddPackedSwitchPayload(0, {zero});
    }
    filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);
    return jump;
  }

  SwitchDefaultGotoFilter filter_;
};

TEST_F(SwitchDefaultGotoFilterTest, ShouldFilterGotoToTheDefault) {
  TestMethod m("f", "(I)V");
  lir::Instruction* jump = Filter(m, Before::kNothing);

  ExpectIgnored(m, {Range{jump, jump}});
}

TEST_F(SwitchDefaultGotoFilterTest, ShouldFilterGotoAfterSparseSwitch) {
  TestMethod m("f", "(I)V");
  lir::Instruction* jump = Filter(m, Before::kNothing, dex::OP_SPARSE_SWITCH);

  ExpectIgnored(m, {Range{jump, jump}});
}

TEST_F(SwitchDefaultGotoFilterTest, ShouldFilterGoto16) {
  TestMethod m("f", "(I)V");
  lir::Instruction* jump =
      Filter(m, Before::kNothing, dex::OP_PACKED_SWITCH, dex::OP_GOTO_16);

  ExpectIgnored(m, {Range{jump, jump}});
}

TEST_F(SwitchDefaultGotoFilterTest, ShouldFilterGoto32) {
  TestMethod m("f", "(I)V");
  lir::Instruction* jump =
      Filter(m, Before::kNothing, dex::OP_PACKED_SWITCH, dex::OP_GOTO_32);

  ExpectIgnored(m, {Range{jump, jump}});
}

TEST_F(SwitchDefaultGotoFilterTest, ShouldFilterGotoAfterEndOfTryBlock) {
  TestMethod m("f", "(I)V");
  lir::Instruction* jump = Filter(m, Before::kEndOfTryBlock);

  ExpectIgnored(m, {Range{jump, jump}});
}

TEST_F(SwitchDefaultGotoFilterTest, ShouldFilterGotoAfterEndOfLocal) {
  TestMethod m("f", "(I)V");
  lir::Instruction* jump = Filter(m, Before::kEndOfLocal);

  ExpectIgnored(m, {Range{jump, jump}});
}

// switch (x) { case 0: user(); break; case 1: break; }, where the goto can be
// the break of case 1.
TEST_F(SwitchDefaultGotoFilterTest, ShouldNotFilterGotoThatACaseGoesTo) {
  TestMethod m("f", "(I)V");
  Filter(m, Before::kLabelOfCase);

  ExpectIgnored(m, {});
}

// switch (x) { case 0: user(); break; default: break; }, where the break of the
// default is on line 4.
TEST_F(SwitchDefaultGotoFilterTest, ShouldNotFilterGotoWithALineOfItsOwn) {
  TestMethod m("f", "(I)V");
  Filter(m, Before::kLine);

  ExpectIgnored(m, {});
}

// switch (x) { case 0: user(); break; default: generated(); }, where D8 puts
// the default code right after the switch.
TEST_F(SwitchDefaultGotoFilterTest, ShouldNotFilterDefaultCodeAfterSwitch) {
  TestMethod m("f", "(I)V");
  Filter(m, Before::kCode);

  ExpectIgnored(m, {});
}

}  // namespace
}  // namespace coverage
