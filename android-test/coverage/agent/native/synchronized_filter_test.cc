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

#include "tools/base/android-test/coverage/agent/native/synchronized_filter.h"

#include <gtest/gtest.h>

#include <initializer_list>
#include <vector>

#include "slicer/code_ir.h"
#include "slicer/dex_bytecode.h"
#include "slicer/dex_format.h"
#include "tools/base/android-test/coverage/agent/native/filter_test_base.h"

namespace coverage {
namespace {

constexpr char kObject[] = "Ljava/lang/Object;";

// Unit tests for SynchronizedFilter.
class SynchronizedFilterTest : public FilterTestBase {
 protected:
  // Returns one range for each of `instrs`, in this order.
  static std::vector<Range> Each(
      std::initializer_list<lir::Instruction*> instrs) {
    std::vector<Range> ranges;
    for (lir::Instruction* instr : instrs) {
      ranges.push_back(Range{instr, instr});
    }
    return ranges;
  }

  // Appends a synchronized block on the lock in v0 up to its normal exit: the
  // monitor enter, then a try block whose code calls user() on `this` in v2 and
  // exits the monitor. Returns the try block.
  static lir::TryBlockBegin* AddSynchronizedCode(TestMethod& m) {
    m.Add(dex::OP_MONITOR_ENTER, {m.Reg(0)});
    lir::TryBlockBegin* begin = m.AddTryBlockBegin();
    m.Add(dex::OP_INVOKE_VIRTUAL,
          {m.Regs({2}), m.MethodRef(kTestClassName, "user", "()V")});
    m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
    return begin;
  }

  // Gives the method of `m` a frame of `registers` registers, whose last `ins`
  // hold the parameters, starting with `this`.
  static void SetFrame(TestMethod& m, dex::u2 registers, dex::u2 ins) {
    m.ir_method()->code->registers = registers;
    m.ir_method()->code->ins_count = ins;
  }

  SynchronizedFilter filter_;
};

// synchronized (lock) {
//   user();
// }
// The handler catches any exception of the block, exits the monitor and
// throws the exception again. The try block covers the handler up to its exit.
TEST_F(SynchronizedFilterTest, ShouldFilterHandlerOfSynchronizedBlock) {
  TestMethod m("block", "()V");
  m.AddLine(10);
  lir::TryBlockBegin* begin = AddSynchronizedCode(m);
  m.Add(dex::OP_RETURN_VOID);
  lir::Label* handler = m.NewLabel();
  m.Place(handler);
  lir::Instruction* caught = m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  lir::Instruction* exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  m.AddTryBlockEnd(begin, handler);
  lir::Instruction* rethrow = m.Add(dex::OP_THROW, {m.Reg(1)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, Each({caught, exit, rethrow}));
}

// D8 can put the exit and the throw of the handler before the handler, inside
// the try block, and jump there, as in this componentManager() that Hilt
// generates. The exit on the normal path stays.
TEST_F(SynchronizedFilterTest, ShouldFilterHandlerThatJumpsToItsExit) {
  constexpr char kManager[] =
      "Ldagger/hilt/android/internal/managers/ActivityComponentManager;";
  TestMethod m("componentManager",
               "()Ldagger/hilt/android/internal/managers/"
               "ActivityComponentManager;");
  lir::Label* stored = m.NewLabel();
  lir::Label* tail = m.NewLabel();
  lir::Label* handler = m.NewLabel();
  lir::Label* end = m.NewLabel();
  m.AddLine(75);
  m.AddLine(75);
  m.Add(dex::OP_IGET_OBJECT,
        {m.Reg(0), m.Reg(2),
         m.FieldRef(kTestClassName, "componentManager", kManager)});
  m.Add(dex::OP_IF_NEZ, {m.Reg(0), m.Target(end)});
  m.AddLine(76);
  m.Add(dex::OP_IGET_OBJECT,
        {m.Reg(0), m.Reg(2),
         m.FieldRef(kTestClassName, "componentManagerLock", kObject)});
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(0)});
  lir::TryBlockBegin* begin = m.AddTryBlockBegin();
  m.AddLine(77);
  m.Add(dex::OP_IGET_OBJECT,
        {m.Reg(1), m.Reg(2),
         m.FieldRef(kTestClassName, "componentManager", kManager)});
  m.Add(dex::OP_IF_NEZ, {m.Reg(1), m.Target(stored)});
  m.AddLine(78);
  m.Add(dex::OP_INVOKE_VIRTUAL,
        {m.Regs({2}), m.MethodRef(kTestClassName, "createComponentManager",
                                  "()Ldagger/hilt/android/internal/managers/"
                                  "ActivityComponentManager;")});
  m.Add(dex::OP_MOVE_RESULT_OBJECT, {m.Reg(1)});
  m.Add(dex::OP_IPUT_OBJECT,
        {m.Reg(1), m.Reg(2),
         m.FieldRef(kTestClassName, "componentManager", kManager)});
  m.Place(stored);
  m.AddLine(80);
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  m.Add(dex::OP_GOTO, {m.Target(end)});
  m.Place(tail);
  lir::Instruction* exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  m.AddTryBlockEnd(begin, handler);
  lir::Instruction* rethrow = m.Add(dex::OP_THROW, {m.Reg(1)});
  m.Place(handler);
  lir::Instruction* caught = m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  lir::Instruction* jump = m.Add(dex::OP_GOTO, {m.Target(tail)});
  m.Place(end);
  m.AddLine(82);
  m.Add(dex::OP_IGET_OBJECT,
        {m.Reg(0), m.Reg(2),
         m.FieldRef(kTestClassName, "componentManager", kManager)});
  m.Add(dex::OP_RETURN_OBJECT, {m.Reg(0)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, Each({caught, jump, exit, rethrow}));
}

// D8 can move other registers in the handler before the exit, and jump there
// with goto/16, as in CompositionImpl.invalidateChecked() of Compose.
TEST_F(SynchronizedFilterTest, ShouldFilterHandlerWithMovesOfD8) {
  TestMethod m("invalidateChecked", "()V");
  lir::TryBlockBegin* begin = AddSynchronizedCode(m);
  lir::Label* handler = m.NewLabel();
  m.AddTryBlockEnd(begin, handler);
  m.Add(dex::OP_RETURN_VOID);
  lir::Label* tail = m.NewLabel();
  m.Place(tail);
  lir::Instruction* exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(5)});
  lir::Instruction* rethrow = m.Add(dex::OP_THROW, {m.Reg(1)});
  m.Place(handler);
  lir::Instruction* caught = m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  lir::Instruction* move = m.Add(dex::OP_MOVE_FROM16, {m.Reg(19), m.Reg(6)});
  lir::Instruction* jump = m.Add(dex::OP_GOTO_16, {m.Target(tail)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, Each({caught, move, jump, exit, rethrow}));
}

// D8 can also jump from the exit to the throw, as in
// CancellationSignal.cancel() of AndroidX, where the throw is the end of
// another handler too.
TEST_F(SynchronizedFilterTest, ShouldFilterHandlerThatJumpsToItsThrow) {
  TestMethod m("cancel", "()V");
  lir::TryBlockBegin* begin = AddSynchronizedCode(m);
  lir::Label* handler = m.NewLabel();
  m.AddTryBlockEnd(begin, handler);
  m.Add(dex::OP_RETURN_VOID);
  lir::Label* exit_label = m.NewLabel();
  lir::Label* throw_label = m.NewLabel();
  m.Place(exit_label);
  lir::Instruction* exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  lir::Instruction* to_throw = m.Add(dex::OP_GOTO, {m.Target(throw_label)});
  m.Place(handler);
  lir::Instruction* caught = m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  lir::Instruction* to_exit = m.Add(dex::OP_GOTO, {m.Target(exit_label)});
  m.Place(throw_label);
  lir::Instruction* rethrow = m.Add(dex::OP_THROW, {m.Reg(1)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, Each({caught, to_exit, exit, to_throw, rethrow}));
}

// The exception can be thrown from a copy.
TEST_F(SynchronizedFilterTest, ShouldFilterHandlerThatThrowsCopyOfException) {
  TestMethod m("block", "()V");
  lir::TryBlockBegin* begin = AddSynchronizedCode(m);
  m.Add(dex::OP_RETURN_VOID);
  lir::Label* handler = m.NewLabel();
  m.Place(handler);
  lir::Instruction* caught = m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  m.AddTryBlockEnd(begin, handler);
  lir::Instruction* copy = m.Add(dex::OP_MOVE_OBJECT, {m.Reg(3), m.Reg(1)});
  lir::Instruction* exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  lir::Instruction* rethrow = m.Add(dex::OP_THROW, {m.Reg(3)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, Each({caught, copy, exit, rethrow}));
}

// synchronized void increment() { user(); }
// D8 exits the monitor of a synchronized method itself, with the same handler,
// which two try blocks share here. The monitor enter and the exit on the
// normal path are D8's too.
TEST_F(SynchronizedFilterTest, ShouldFilterHandlerOfSynchronizedMethod) {
  TestMethod m("increment", "()V");
  m.ir_method()->access_flags = dex::kAccPublic | dex::kAccDeclaredSynchronized;
  SetFrame(m, 3, 1);
  lir::Label* tail = m.NewLabel();
  lir::Label* handler = m.NewLabel();
  lir::Instruction* enter = m.Add(dex::OP_MONITOR_ENTER, {m.Reg(2)});
  lir::TryBlockBegin* body = m.AddTryBlockBegin();
  m.AddLine(30);
  m.Add(dex::OP_INVOKE_VIRTUAL,
        {m.Regs({2}), m.MethodRef(kTestClassName, "user", "()V")});
  m.AddLine(31);
  lir::Instruction* normal_exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(2)});
  m.AddTryBlockEnd(body, handler);
  m.Add(dex::OP_RETURN_VOID);
  m.Place(tail);
  lir::TryBlockBegin* exit_block = m.AddTryBlockBegin();
  m.AddLine(29);
  lir::Instruction* exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(2)});
  m.AddTryBlockEnd(exit_block, handler);
  lir::Instruction* rethrow = m.Add(dex::OP_THROW, {m.Reg(0)});
  m.Place(handler);
  lir::Instruction* caught = m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(0)});
  lir::Instruction* jump = m.Add(dex::OP_GOTO, {m.Target(tail)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, Each({caught, jump, exit, rethrow, enter, normal_exit}));
}

// synchronized (outer) {
//   synchronized (inner) {
//     user();
//   }
// }
// Each block has its handler. The one of the inner block is in the try block of
// the outer one.
TEST_F(SynchronizedFilterTest, ShouldFilterHandlersOfNestedBlocks) {
  TestMethod m("nested", "()V");
  lir::Label* inner_handler = m.NewLabel();
  lir::Label* outer_handler = m.NewLabel();
  lir::Label* after_inner = m.NewLabel();
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(0)});
  lir::TryBlockBegin* outer = m.AddTryBlockBegin();
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  lir::TryBlockBegin* inner = m.AddTryBlockBegin();
  m.Add(dex::OP_INVOKE_VIRTUAL,
        {m.Regs({4}), m.MethodRef(kTestClassName, "user", "()V")});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.AddTryBlockEnd(inner, inner_handler);
  m.Add(dex::OP_GOTO, {m.Target(after_inner)});
  m.Place(inner_handler);
  lir::Instruction* inner_caught = m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(2)});
  lir::Instruction* inner_exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  lir::Instruction* inner_rethrow = m.Add(dex::OP_THROW, {m.Reg(2)});
  m.Place(after_inner);
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  m.AddTryBlockEnd(outer, outer_handler);
  m.Add(dex::OP_RETURN_VOID);
  m.Place(outer_handler);
  lir::Instruction* outer_caught = m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(3)});
  lir::Instruction* outer_exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  lir::Instruction* outer_rethrow = m.Add(dex::OP_THROW, {m.Reg(3)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, Each({inner_caught, inner_exit, inner_rethrow, outer_caught,
                         outer_exit, outer_rethrow}));
}

// try { user(); } finally { close(); }
// The handler of a finally block runs its code, not a monitor exit.
TEST_F(SynchronizedFilterTest, ShouldNotFilterHandlerOfFinallyBlock) {
  TestMethod m("block", "()V");
  lir::TryBlockBegin* begin = m.AddTryBlockBegin();
  m.Add(dex::OP_INVOKE_VIRTUAL,
        {m.Regs({2}), m.MethodRef(kTestClassName, "user", "()V")});
  lir::Label* handler = m.NewLabel();
  m.AddTryBlockEnd(begin, handler);
  m.Add(dex::OP_INVOKE_VIRTUAL,
        {m.Regs({2}), m.MethodRef(kTestClassName, "close", "()V")});
  m.Add(dex::OP_RETURN_VOID);
  m.Place(handler);
  m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  m.Add(dex::OP_INVOKE_VIRTUAL,
        {m.Regs({2}), m.MethodRef(kTestClassName, "close", "()V")});
  m.Add(dex::OP_THROW, {m.Reg(1)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// try { user(); } finally { synchronized (lock) { lock.notifyAll(); } }
// A handler that runs its own synchronized block before the exit isn't the one
// of a block.
TEST_F(SynchronizedFilterTest, ShouldNotFilterHandlerWithCodeBeforeExit) {
  TestMethod m("block", "()V");
  lir::TryBlockBegin* begin = m.AddTryBlockBegin();
  m.Add(dex::OP_INVOKE_VIRTUAL,
        {m.Regs({2}), m.MethodRef(kTestClassName, "user", "()V")});
  lir::Label* handler = m.NewLabel();
  m.AddTryBlockEnd(begin, handler);
  m.Add(dex::OP_RETURN_VOID);
  m.Place(handler);
  m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(0)});
  m.Add(dex::OP_INVOKE_VIRTUAL,
        {m.Regs({0}), m.MethodRef(kObject, "notifyAll", "()V")});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  m.Add(dex::OP_THROW, {m.Reg(1)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// Throwable failure;
// while (true) {
//   synchronized (lock) {
//     try {
//       user();
//     } catch (Throwable t) {
//       failure = t;
//       break;
//     }
//   }
// }
// throw failure;
// The catch of Throwable leaves the block with the exception, so it exits the
// monitor, and the code after the loop throws the exception, on another line.
TEST_F(SynchronizedFilterTest, ShouldNotFilterCatchThatThrowsAfterBlock) {
  TestMethod m("breakOut", "()V");
  lir::TryBlockBegin* begin = m.AddTryBlockBegin();
  m.AddLine(27);
  m.Add(dex::OP_INVOKE_VIRTUAL,
        {m.Regs({3}), m.MethodRef(kTestClassName, "user", "()V")});
  lir::Label* handler = m.NewLabel();
  m.AddTryBlockEnd(begin, handler);
  m.AddLine(32);
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(2)});
  m.Add(dex::OP_RETURN_VOID);
  m.Place(handler);
  m.AddLine(28);
  m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(0)});
  m.AddLine(29);
  m.Add(dex::OP_MOVE_OBJECT, {m.Reg(1), m.Reg(0)});
  m.AddLine(30);
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(2)});
  m.AddLine(34);
  m.Add(dex::OP_THROW, {m.Reg(1)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// try { user(); } catch (Throwable t) { throw t; }
// A catch of Throwable is a catch of any exception in dex too.
TEST_F(SynchronizedFilterTest, ShouldNotFilterRethrowWithoutExit) {
  TestMethod m("block", "()V");
  lir::TryBlockBegin* begin = m.AddTryBlockBegin();
  m.Add(dex::OP_INVOKE_VIRTUAL,
        {m.Regs({2}), m.MethodRef(kTestClassName, "user", "()V")});
  lir::Label* handler = m.NewLabel();
  m.AddTryBlockEnd(begin, handler);
  m.Add(dex::OP_RETURN_VOID);
  m.Place(handler);
  m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  m.Add(dex::OP_THROW, {m.Reg(1)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// synchronized (lock) {
//   try { user(); } catch (Throwable t) { return t; }
// }
// A catch of Throwable that leaves the block also exits the monitor, but then
// returns the exception.
TEST_F(SynchronizedFilterTest, ShouldNotFilterHandlerThatReturnsException) {
  TestMethod m("block", "()Ljava/lang/Throwable;");
  lir::TryBlockBegin* begin = AddSynchronizedCode(m);
  lir::Label* handler = m.NewLabel();
  m.AddTryBlockEnd(begin, handler);
  m.Add(dex::OP_CONST_4, {m.Reg(1), m.Literal(0)});
  m.Add(dex::OP_RETURN_OBJECT, {m.Reg(1)});
  m.Place(handler);
  m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  m.Add(dex::OP_RETURN_OBJECT, {m.Reg(1)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// The handler must catch any exception.
TEST_F(SynchronizedFilterTest, ShouldNotFilterHandlerOfException) {
  TestMethod m("block", "()V");
  lir::TryBlockBegin* begin = AddSynchronizedCode(m);
  m.Add(dex::OP_RETURN_VOID);
  lir::Label* handler = m.NewLabel();
  m.AddTryBlockEnd(begin, handler, "Ljava/lang/Exception;");
  m.Place(handler);
  m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  m.Add(dex::OP_THROW, {m.Reg(1)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// The handler must throw the exception that it caught.
TEST_F(SynchronizedFilterTest, ShouldNotFilterThrowOfOtherRegister) {
  TestMethod m("block", "()V");
  lir::TryBlockBegin* begin = AddSynchronizedCode(m);
  m.Add(dex::OP_RETURN_VOID);
  lir::Label* handler = m.NewLabel();
  m.AddTryBlockEnd(begin, handler);
  m.Place(handler);
  m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  m.Add(dex::OP_THROW, {m.Reg(3)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// Nor after overwriting it.
TEST_F(SynchronizedFilterTest, ShouldNotFilterThrowOfOverwrittenException) {
  TestMethod m("block", "()V");
  lir::TryBlockBegin* begin = AddSynchronizedCode(m);
  m.Add(dex::OP_RETURN_VOID);
  lir::Label* handler = m.NewLabel();
  m.AddTryBlockEnd(begin, handler);
  m.Place(handler);
  m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  m.Add(dex::OP_MOVE_OBJECT, {m.Reg(1), m.Reg(3)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  m.Add(dex::OP_THROW, {m.Reg(1)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// A wide move into the register after the exception overwrites it too.
TEST_F(SynchronizedFilterTest,
       ShouldNotFilterThrowOfExceptionOverwrittenByWideMove) {
  TestMethod m("block", "()V");
  lir::TryBlockBegin* begin = AddSynchronizedCode(m);
  m.Add(dex::OP_RETURN_VOID);
  lir::Label* handler = m.NewLabel();
  m.AddTryBlockEnd(begin, handler);
  m.Place(handler);
  m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  m.Add(dex::OP_MOVE_WIDE, {m.code_ir().Alloc<lir::VRegPair>(0),
                            m.code_ir().Alloc<lir::VRegPair>(4)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(5)});
  m.Add(dex::OP_THROW, {m.Reg(1)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// The handler must exit the monitor of another register than the exception.
TEST_F(SynchronizedFilterTest, ShouldNotFilterExitOfException) {
  TestMethod m("block", "()V");
  lir::TryBlockBegin* begin = AddSynchronizedCode(m);
  m.Add(dex::OP_RETURN_VOID);
  lir::Label* handler = m.NewLabel();
  m.AddTryBlockEnd(begin, handler);
  m.Place(handler);
  m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Add(dex::OP_THROW, {m.Reg(1)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// A handler that loops ends the search.
TEST_F(SynchronizedFilterTest, ShouldNotFilterHandlerThatLoops) {
  TestMethod m("block", "()V");
  lir::TryBlockBegin* begin = AddSynchronizedCode(m);
  m.Add(dex::OP_RETURN_VOID);
  lir::Label* handler = m.NewLabel();
  lir::Label* loop = m.NewLabel();
  m.AddTryBlockEnd(begin, handler);
  m.Place(handler);
  m.Add(dex::OP_MOVE_EXCEPTION, {m.Reg(1)});
  m.Place(loop);
  m.Add(dex::OP_GOTO, {m.Target(loop)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// static synchronized void f() { user(); }
TEST_F(SynchronizedFilterTest, ShouldFilterMonitorCodeOfStaticMethod) {
  TestMethod m("f", "()V");
  m.ir_method()->access_flags = dex::kAccStatic | dex::kAccDeclaredSynchronized;
  lir::Instruction* load =
      m.Add(dex::OP_CONST_CLASS, {m.Reg(0), m.TypeRef(kTestClassName)});
  lir::Instruction* enter = m.Add(dex::OP_MONITOR_ENTER, {m.Reg(0)});
  m.Add(dex::OP_INVOKE_STATIC,
        {m.Regs({}), m.MethodRef(kTestClassName, "user", "()V")});
  lir::Instruction* exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  m.Add(dex::OP_RETURN_VOID);

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {Range{load, enter}, Range{exit, exit}});
}

// synchronized int f(int x) { if (x > 0) return 1; return -1; } as D8 compiles
// it in release builds: one return jumps to the other, and the other comes
// after the constant that it returns. `this` is in v1, after the moves that
// copy the parameters back.
TEST_F(SynchronizedFilterTest, ShouldFilterMonitorCodeOfInstanceMethod) {
  TestMethod m("f", "(I)I");
  m.ir_method()->access_flags = dex::kAccPublic | dex::kAccDeclaredSynchronized;
  SetFrame(m, 4, 2);
  lir::Label* other = m.NewLabel();
  lir::Label* end = m.NewLabel();
  m.Add(dex::OP_MOVE_OBJECT_16, {m.Reg(1), m.Reg(2)});
  m.Add(dex::OP_MOVE_16, {m.Reg(2), m.Reg(3)});
  lir::Instruction* enter = m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  m.Add(dex::OP_IF_LEZ, {m.Reg(2), m.Target(other)});
  m.Add(dex::OP_CONST_4, {m.Reg(0), m.Literal(1)});
  lir::Instruction* exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Add(dex::OP_GOTO, {m.Target(end)});
  m.Place(other);
  lir::Instruction* other_exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Add(dex::OP_CONST_4, {m.Reg(0), m.Literal(static_cast<dex::u4>(-1))});
  m.Place(end);
  m.Add(dex::OP_RETURN, {m.Reg(0)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, Each({enter, exit, other_exit}));
}

// The same code in a method that isn't declared synchronized is a synchronized
// block.
TEST_F(SynchronizedFilterTest, ShouldNotFilterMonitorOfMethodNotSynchronized) {
  TestMethod m("f", "()V");
  m.ir_method()->access_flags = dex::kAccPublic;
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Add(dex::OP_RETURN_VOID);

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// synchronized void f() { synchronized (this) { user(); } generated(); }
// The block enters the monitor of `this` too, and exits it before other code.
TEST_F(SynchronizedFilterTest, ShouldNotFilterExitOfBlockBeforeOtherCode) {
  TestMethod m("f", "()V");
  m.ir_method()->access_flags = dex::kAccPublic | dex::kAccDeclaredSynchronized;
  SetFrame(m, 2, 1);
  lir::Instruction* enter = m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  m.Add(dex::OP_INVOKE_STATIC,
        {m.Regs({}), m.MethodRef(kTestClassName, "user", "()V")});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Add(dex::OP_INVOKE_STATIC,
        {m.Regs({}), m.MethodRef(kTestClassName, "generated", "()V")});
  lir::Instruction* exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Add(dex::OP_RETURN_VOID);

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, Each({enter, exit}));
}

// synchronized void f() { synchronized (this) { user(); } }
// The block exits the monitor of `this` right before D8's exit.
TEST_F(SynchronizedFilterTest, ShouldNotFilterExitOfBlockBeforeExitOfMethod) {
  TestMethod m("f", "()V");
  m.ir_method()->access_flags = dex::kAccPublic | dex::kAccDeclaredSynchronized;
  SetFrame(m, 2, 1);
  lir::Instruction* enter = m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  m.Add(dex::OP_INVOKE_STATIC,
        {m.Regs({}), m.MethodRef(kTestClassName, "user", "()V")});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  lir::Instruction* exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Add(dex::OP_RETURN_VOID);

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, Each({enter, exit}));
}

// static synchronized void f() { synchronized (Bar.class) { ... } } as code
// that doesn't come from D8: the class isn't the class of the method.
TEST_F(SynchronizedFilterTest, ShouldNotFilterMonitorOfOtherClass) {
  TestMethod m("f", "()V");
  m.ir_method()->access_flags = dex::kAccStatic | dex::kAccDeclaredSynchronized;
  m.Add(dex::OP_CONST_CLASS, {m.Reg(0), m.TypeRef(kObject)});
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(0)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  m.Add(dex::OP_RETURN_VOID);

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// D8 enters the monitor of a static method after loading the class into the
// register of the monitor: a class loaded into another register isn't D8's.
TEST_F(SynchronizedFilterTest, ShouldNotFilterClassLoadedIntoOtherRegister) {
  TestMethod m("f", "()V");
  m.ir_method()->access_flags = dex::kAccStatic | dex::kAccDeclaredSynchronized;
  m.Add(dex::OP_CONST_CLASS, {m.Reg(0), m.TypeRef(kTestClassName)});
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Add(dex::OP_RETURN_VOID);

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// synchronized void f() { synchronized (Foo.class) { ... } } as code that
// doesn't come from D8: D8 enters the monitor of `this` in an instance method.
TEST_F(SynchronizedFilterTest,
       ShouldNotFilterMonitorOfClassAtTheStartOfInstanceMethod) {
  TestMethod m("f", "()V");
  m.ir_method()->access_flags = dex::kAccPublic | dex::kAccDeclaredSynchronized;
  m.Add(dex::OP_CONST_CLASS, {m.Reg(0), m.TypeRef(kTestClassName)});
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(0)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  m.Add(dex::OP_RETURN_VOID);

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// static synchronized void f(Object o) { synchronized (o) { ... } } as code
// that doesn't come from D8: D8 enters the monitor of the class in a static
// method.
TEST_F(SynchronizedFilterTest,
       ShouldNotFilterMonitorOfRegisterAtTheStartOfStaticMethod) {
  TestMethod m("f", "(Ljava/lang/Object;)V");
  m.ir_method()->access_flags = dex::kAccStatic | dex::kAccDeclaredSynchronized;
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(0)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(0)});
  m.Add(dex::OP_RETURN_VOID);

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// synchronized void f(Object o) { synchronized (o) { ... } } as code that
// doesn't come from D8: D8 enters the monitor of `this`, in v0 here.
TEST_F(SynchronizedFilterTest,
       ShouldNotFilterMonitorOfParameterAtTheStartOfInstanceMethod) {
  TestMethod m("f", "(Ljava/lang/Object;)V");
  m.ir_method()->access_flags = dex::kAccPublic | dex::kAccDeclaredSynchronized;
  SetFrame(m, 2, 2);
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Add(dex::OP_RETURN_VOID);

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// `this` arrives in v1, and a move puts the parameter there before the monitor
// enter.
TEST_F(SynchronizedFilterTest,
       ShouldNotFilterMonitorOfRegisterThatNoLongerHoldsThis) {
  TestMethod m("f", "(Ljava/lang/Object;)V");
  m.ir_method()->access_flags = dex::kAccPublic | dex::kAccDeclaredSynchronized;
  SetFrame(m, 3, 2);
  m.Add(dex::OP_MOVE_OBJECT, {m.Reg(1), m.Reg(2)});
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Add(dex::OP_RETURN_VOID);

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// A method declared synchronized whose code doesn't start with D8's monitor
// enter isn't one that D8 compiled.
TEST_F(SynchronizedFilterTest, ShouldNotFilterMethodThatDoesNotStartWithEnter) {
  TestMethod m("f", "()V");
  m.ir_method()->access_flags = dex::kAccPublic | dex::kAccDeclaredSynchronized;
  m.Add(dex::OP_CONST_4, {m.Reg(0), m.Literal(0)});
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Add(dex::OP_RETURN_VOID);

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, {});
}

// synchronized void f() { synchronized (this) { user(); } while (...) {...} }
// The exit of the block jumps to other code, and then loads a number before
// other code.
TEST_F(SynchronizedFilterTest, ShouldNotFilterExitBeforeOtherCode) {
  TestMethod m("f", "()V");
  m.ir_method()->access_flags = dex::kAccPublic | dex::kAccDeclaredSynchronized;
  SetFrame(m, 2, 1);
  lir::Label* other = m.NewLabel();
  lir::Instruction* enter = m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Add(dex::OP_GOTO, {m.Target(other)});
  m.Place(other);
  m.Add(dex::OP_CONST_4, {m.Reg(0), m.Literal(1)});
  m.Add(dex::OP_INVOKE_STATIC,
        {m.Regs({}), m.MethodRef(kTestClassName, "user", "()V")});
  lir::Instruction* exit = m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Add(dex::OP_RETURN_VOID);

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, Each({enter, exit}));
}

// An exit followed by a goto to itself ends the walk.
TEST_F(SynchronizedFilterTest, ShouldNotFilterExitBeforeLoop) {
  TestMethod m("f", "()V");
  m.ir_method()->access_flags = dex::kAccPublic | dex::kAccDeclaredSynchronized;
  SetFrame(m, 2, 1);
  lir::Label* loop = m.NewLabel();
  lir::Instruction* enter = m.Add(dex::OP_MONITOR_ENTER, {m.Reg(1)});
  m.Add(dex::OP_MONITOR_EXIT, {m.Reg(1)});
  m.Place(loop);
  m.Add(dex::OP_GOTO, {m.Target(loop)});

  filter_.Filter(context_, m.ir_method(), m.code_ir(), output_);

  ExpectIgnored(m, Each({enter}));
}

}  // namespace
}  // namespace coverage
