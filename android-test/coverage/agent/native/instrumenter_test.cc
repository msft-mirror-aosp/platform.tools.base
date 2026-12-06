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

#include "tools/base/android-test/coverage/agent/native/instrumenter.h"

#include <cstdint>
#include <functional>
#include <map>
#include <set>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include <gtest/gtest.h>
#include "slicer/code_ir.h"
#include "slicer/dex_bytecode.h"
#include "slicer/dex_format.h"
#include "slicer/dex_ir.h"
#include "slicer/reader.h"
#include "tools/base/android-test/coverage/agent/native/filter_interface.h"
#include "tools/base/android-test/coverage/agent/native/metadata_collector.h"

// testdata/com/example/InstrumenterTestTarget.java, compiled to dex.
extern "C" const unsigned char instrumenter_test_target_dex[];
extern "C" const long long instrumenter_test_target_dex_len;

// testdata/com/example/InstrumenterTestKotlinTarget.kt, compiled to dex.
extern "C" const unsigned char instrumenter_test_kotlin_target_dex[];
extern "C" const long long instrumenter_test_kotlin_target_dex_len;

// testdata/com/example/InstrumenterTestApi21Target.java, compiled to dex for
// API 21.
extern "C" const unsigned char instrumenter_test_api21_target_dex[];
extern "C" const long long instrumenter_test_api21_target_dex_len;

namespace coverage {
namespace {

constexpr char kTargetClass[] = "Lcom/example/InstrumenterTestTarget;";
constexpr char kKotlinTargetClass[] =
    "Lcom/example/InstrumenterTestKotlinTarget;";
constexpr char kApi21TargetClass[] =
    "Lcom/example/InstrumenterTestApi21Target;";

// Lines of InstrumenterTestTarget.java.
constexpr int kIgnoredCallGeneratedLine = 31;
constexpr int kIgnoredCallUserLine = 32;
constexpr int kIgnoredBlockIfLine = 36;
constexpr int kIgnoredBlockGeneratedLine = 37;
constexpr int kIgnoredBlockUserLine = 39;
constexpr int kIgnoredBranchUserLine = 43;
constexpr int kReplacedBranchesIfLine = 50;
constexpr int kReplacedBranchesThenLine = 51;
constexpr int kReplacedBranchesElseLine = 53;
constexpr int kReplacedBranchesNextLine = 55;
// The closing brace of the synchronized block of synchronizedBlock(), and the
// declaration of synchronizedMethod().
constexpr int kSynchronizedBlockEndLine = 102;
constexpr int kSynchronizedMethodLine = 107;
// The call in synchronizedMethod(), on its first line, and its closing brace.
constexpr int kSynchronizedMethodCallLine = 108;
constexpr int kSynchronizedMethodEndLine = 109;
// The try-with-resources statement of firstChar(), followed by the read.
constexpr int kTryWithResourcesLine = 211;
constexpr int kTryWithResourcesReadLine = 212;
// The cast of castLength(), and the cast on the first line of castFirst().
constexpr int kCastLine = 224;
constexpr int kFirstLineCastLine = 229;
// The condition of parseUnlessEmpty(), and the call at the start of its try
// block, where the condition branches to.
constexpr int kTryTargetConditionLine = 236;
constexpr int kTryTargetParseLine = 240;
// The condition of describeUnlessLast(), and its return.
constexpr int kMoveTargetConditionLine = 249;
constexpr int kMoveTargetReturnLine = 254;
// The code of the first case of sizeIndex(), and its break.
constexpr int kBreakCaseLine = 273;
constexpr int kBreakLine = 274;
// The switches of sharedCases() and sizeIndex().
constexpr int kSharedCasesSwitchLine = 64;
constexpr int kSizeIndexSwitchLine = 271;
// The synchronized block of nestedSynchronized(), the return in it, the end of
// the block and the return after it.
constexpr int kNestedBlockLine = 287;
constexpr int kNestedReturnInBlockLine = 289;
constexpr int kNestedBlockEndLine = 292;
constexpr int kNestedReturnLine = 293;
// Lines of InstrumenterTestKotlinTarget.kt: the call in namedArguments() and
// its named arguments, and the same in namedArgumentsInCondition().
constexpr int kNamedArgumentsCallLine = 202;
constexpr int kNamedArgumentTextLine = 203;
constexpr int kNamedArgumentCountLine = 204;
constexpr int kConditionCallLine = 215;
constexpr int kConditionArgumentTextLine = 216;
constexpr int kConditionArgumentCountLine = 217;
// The arguments of the static call in describeOnce(). The first is its first
// line number.
constexpr int kStaticCallTextLine = 231;
constexpr int kStaticCallCountLine = 232;
// The `if (` of namedArgumentsInCondition(), which has a line number but no
// code in the class files.
constexpr int kConditionIfLine = 214;
// The copy on the first line of copyFirst(), and of suspendCopyFirst() and its
// return on the next line.
constexpr int kCopyFirstLine = 238;
constexpr int kSuspendCopyFirstLine = 243;
constexpr int kSuspendCopyReturnLine = 244;
// The call that the if of callsInCondition() checks, and its arguments, which
// are calls too.
constexpr int kCallsConditionCallLine = 251;
constexpr int kCallsConditionTextLine = 252;
constexpr int kCallsConditionCountLine = 253;
// The receiver alone on the first line of nonNullNames(), whose function body
// is an expression.
constexpr int kReceiverLine = 263;
// Lines of InstrumenterTestApi21Target.java: the try-with-resources statement
// of firstChar() and the line after it, and the statement of sum(), the read
// and the closing brace of the block.
constexpr int kApi21TryWithResourcesLine = 29;
constexpr int kApi21TryWithResourcesReturnLine = 30;
constexpr int kApi21CopiedResourceLine = 56;
constexpr int kApi21CopiedResourceReadLine = 57;
constexpr int kApi21CopiedResourceCloseLine = 58;

// Returns the calls in `code_ir` to the static method named `name`.
std::vector<lir::Instruction*> CallsTo(const lir::CodeIr& code_ir,
                                       std::string_view name) {
  std::vector<lir::Instruction*> calls;
  for (auto* instr : code_ir.instructions) {
    auto* bytecode = dynamic_cast<lir::Bytecode*>(instr);
    if (bytecode == nullptr || bytecode->opcode != dex::OP_INVOKE_STATIC) {
      continue;
    }
    for (auto* operand : bytecode->operands) {
      auto* method = dynamic_cast<lir::Method*>(operand);
      if (method != nullptr && name == method->ir_method->name->c_str()) {
        calls.push_back(bytecode);
      }
    }
  }
  return calls;
}

// Returns the first if-* instruction in `code_ir`, or nullptr.
lir::Instruction* FirstIf(const lir::CodeIr& code_ir) {
  for (auto* instr : code_ir.instructions) {
    auto* bytecode = dynamic_cast<lir::Bytecode*>(instr);
    if (bytecode != nullptr && bytecode->opcode >= dex::OP_IF_EQ &&
        bytecode->opcode <= dex::OP_IF_LEZ) {
      return bytecode;
    }
  }
  return nullptr;
}

// Filters the methods of the target class as their names say.
class TestFilter : public IFilter {
 public:
  void Filter(const FilterContext& context, ir::EncodedMethod* ir_method,
              lir::CodeIr& code_ir, FilterOutput& output) override {
    if (context.class_name != kTargetClass) {
      return;
    }
    std::string_view name = ir_method->decl->name->c_str();
    if (name == "ignoredCall" || name == "ignoredBlock") {
      for (auto* call : CallsTo(code_ir, "generated")) {
        output.Ignore(call, call);
      }
    } else if (name == "ignoredBranch") {
      lir::Instruction* branch = FirstIf(code_ir);
      output.Ignore(branch, branch);
    } else if (name == "replacedBranches") {
      output.ReplaceBranches(FirstIf(code_ir), CallsTo(code_ir, "user"));
    } else if (name == "allIgnored") {
      lir::Instruction* first = nullptr;
      lir::Instruction* last = nullptr;
      for (auto* instr : code_ir.instructions) {
        if (first == nullptr) {
          first = instr;
        }
        last = instr;
      }
      output.Ignore(first, last);
    }
  }
};

REGISTER_NON_KOTLIN_FILTER(TestFilter)

// What d8 generated in InstrumenterTestApi21Target, which the tests of that
// class rely on.
struct Api21Shapes {
  // firstChar() closes its resource through a static m(Ljava/lang/Object;)V.
  bool dispatched_close = false;
  // sum() closes another register than the one that its call of reader()
  // writes.
  bool copied_resource = false;
};

Api21Shapes& Shapes() {
  static Api21Shapes shapes;
  return shapes;
}

// Returns the method that `bytecode` calls, or nullptr.
const ir::MethodDecl* CalleeOf(const lir::Bytecode* bytecode) {
  for (auto* operand : bytecode->operands) {
    if (auto* method = dynamic_cast<lir::Method*>(operand)) {
      return method->ir_method;
    }
  }
  return nullptr;
}

// Returns the first register of `bytecode`, or -1.
int FirstRegister(const lir::Bytecode* bytecode) {
  if (bytecode->operands.empty()) {
    return -1;
  }
  lir::Operand* operand = bytecode->operands[0];
  if (auto* reg = dynamic_cast<lir::VReg*>(operand)) {
    return static_cast<int>(reg->reg);
  }
  if (auto* list = dynamic_cast<lir::VRegList*>(operand)) {
    return list->registers.empty() ? -1 : static_cast<int>(list->registers[0]);
  }
  if (auto* range = dynamic_cast<lir::VRegRange*>(operand)) {
    return static_cast<int>(range->base_reg);
  }
  return -1;
}

// Records the Api21Shapes of InstrumenterTestApi21Target, and filters nothing.
class Api21ShapeRecorder : public IFilter {
 public:
  void Filter(const FilterContext& context, ir::EncodedMethod* ir_method,
              lir::CodeIr& code_ir, FilterOutput& output) override {
    if (context.class_name != kApi21TargetClass) {
      return;
    }
    std::string_view name = ir_method->decl->name->c_str();
    const ir::MethodDecl* previous_callee = nullptr;
    int opened = -1;
    for (auto* instr : code_ir.instructions) {
      auto* bytecode = dynamic_cast<lir::Bytecode*>(instr);
      if (bytecode == nullptr) {
        continue;
      }
      const ir::MethodDecl* callee = CalleeOf(bytecode);
      std::string_view callee_name =
          callee == nullptr ? "" : callee->name->c_str();
      if (name == "firstChar" && bytecode->opcode == dex::OP_INVOKE_STATIC &&
          callee_name == "m" &&
          callee->prototype->Signature() == "(Ljava/lang/Object;)V") {
        Shapes().dispatched_close = true;
      }
      if (name == "sum") {
        if (bytecode->opcode == dex::OP_MOVE_RESULT_OBJECT &&
            previous_callee != nullptr &&
            std::string_view(previous_callee->name->c_str()) == "reader") {
          opened = FirstRegister(bytecode);
        } else if (callee_name == "close" && opened >= 0 &&
                   FirstRegister(bytecode) != opened) {
          Shapes().copied_resource = true;
        }
      }
      previous_callee = callee;
    }
  }
};

REGISTER_NON_KOTLIN_FILTER(Api21ShapeRecorder)

// What d8 generated in the other target classes, which their tests rely on.
struct TargetShapes {
  // The condition of parseUnlessEmpty() branches to a label right before the
  // start of a try block, and the line number of the code after it.
  bool try_block_with_line_at_target = false;
  // The same in parseUnlessNull(), but with the call right after the start,
  // so that the probe of the block goes before the block.
  bool try_block_without_line_at_target = false;
  // The condition of describeUnlessLast() branches to a move, and then the
  // label of the return.
  bool only_a_move_at_target = false;
  // What follows the last switch of sizeIndex() and of sharedCases(), as
  // AfterLastSwitch() describes it.
  std::string after_switch_of_size_index;
  std::string after_switch_of_shared_cases;
};

TargetShapes& TargetShape() {
  static TargetShapes shapes;
  return shapes;
}

// Returns the label that the first if-* instruction of `code_ir` branches to,
// or nullptr.
lir::Label* FirstIfTarget(const lir::CodeIr& code_ir) {
  auto* branch = dynamic_cast<lir::Bytecode*>(FirstIf(code_ir));
  if (branch == nullptr) {
    return nullptr;
  }
  for (auto* operand : branch->operands) {
    if (auto* code_loc = dynamic_cast<lir::CodeLocation*>(operand)) {
      return code_loc->label;
    }
  }
  return nullptr;
}

// Returns the first bytecode or label after `instr`, or nullptr.
lir::Instruction* NextBytecodeOrLabel(lir::Instruction* instr) {
  for (instr = instr->next; instr != nullptr; instr = instr->next) {
    if (dynamic_cast<lir::Bytecode*>(instr) != nullptr ||
        dynamic_cast<lir::Label*>(instr) != nullptr) {
      return instr;
    }
  }
  return nullptr;
}

// Describes the nodes from the last switch of `code_ir` to the next bytecode:
// "label " for each label and "line " for each line number, then "goto" or
// "other" for the bytecode.
std::string AfterLastSwitch(const lir::CodeIr& code_ir) {
  lir::Instruction* last_switch = nullptr;
  for (auto* instr : code_ir.instructions) {
    auto* bytecode = dynamic_cast<lir::Bytecode*>(instr);
    if (bytecode != nullptr && (bytecode->opcode == dex::OP_PACKED_SWITCH ||
                                bytecode->opcode == dex::OP_SPARSE_SWITCH)) {
      last_switch = bytecode;
    }
  }
  std::string shape;
  for (auto* node = last_switch == nullptr ? nullptr : last_switch->next;
       node != nullptr; node = node->next) {
    if (auto* bytecode = dynamic_cast<lir::Bytecode*>(node)) {
      const bool is_goto = bytecode->opcode == dex::OP_GOTO ||
                           bytecode->opcode == dex::OP_GOTO_16 ||
                           bytecode->opcode == dex::OP_GOTO_32;
      return shape + (is_goto ? "goto" : "other");
    }
    auto* annotation = dynamic_cast<lir::DbgInfoAnnotation*>(node);
    if (dynamic_cast<lir::Label*>(node) != nullptr) {
      shape += "label ";
    } else if (annotation != nullptr &&
               annotation->dbg_opcode == dex::DBG_ADVANCE_LINE) {
      shape += "line ";
    }
  }
  return shape;
}

// Records the TargetShapes, and filters nothing.
class TargetShapeRecorder : public IFilter {
 public:
  void Filter(const FilterContext& context, ir::EncodedMethod* ir_method,
              lir::CodeIr& code_ir, FilterOutput& output) override {
    if (context.class_name != kTargetClass) {
      return;
    }
    std::string_view name = ir_method->decl->name->c_str();
    if (name == "sizeIndex") {
      TargetShape().after_switch_of_size_index = AfterLastSwitch(code_ir);
    } else if (name == "sharedCases") {
      TargetShape().after_switch_of_shared_cases = AfterLastSwitch(code_ir);
    }
    lir::Label* target = FirstIfTarget(code_ir);
    if (target == nullptr) {
      return;
    }
    if (name == "parseUnlessEmpty") {
      lir::Instruction* after_target = target->next;
      TargetShape().try_block_with_line_at_target =
          dynamic_cast<lir::TryBlockBegin*>(after_target) != nullptr &&
          dynamic_cast<lir::DbgInfoAnnotation*>(after_target->next) != nullptr;
    } else if (name == "parseUnlessNull") {
      lir::Instruction* after_target = target->next;
      auto* call = dynamic_cast<lir::TryBlockBegin*>(after_target) != nullptr
                       ? dynamic_cast<lir::Bytecode*>(after_target->next)
                       : nullptr;
      TargetShape().try_block_without_line_at_target =
          call != nullptr && call->opcode == dex::OP_INVOKE_STATIC;
    } else if (name == "describeUnlessLast") {
      auto* move = dynamic_cast<lir::Bytecode*>(NextBytecodeOrLabel(target));
      TargetShape().only_a_move_at_target =
          move != nullptr && move->opcode == dex::OP_MOVE_OBJECT &&
          dynamic_cast<lir::Label*>(NextBytecodeOrLabel(move)) != nullptr;
    }
  }
};

REGISTER_FILTER(TargetShapeRecorder)

// The opcodes of each line of a method of the target classes, as the filters
// see them, and how many methods of its class have its name. As in the
// instrumenter, the code before the first line number gets the start line of
// the debug information. The tests of lines with only nops, moves or
// check-casts rely on what d8 gives those lines.
struct LineOpcodes {
  int methods = 0;
  std::map<int32_t, std::vector<dex::Opcode>> lines;
};

// Returns the LineOpcodes of the methods of the target classes, by class and
// method name.
std::map<std::pair<std::string, std::string>, LineOpcodes>& MethodLines() {
  static auto* methods =
      new std::map<std::pair<std::string, std::string>, LineOpcodes>();
  return *methods;
}

// Records the MethodLines, and filters nothing.
class LineOpcodeRecorder : public IFilter {
 public:
  void Filter(const FilterContext& context, ir::EncodedMethod* ir_method,
              lir::CodeIr& code_ir, FilterOutput& output) override {
    if (context.class_name != kTargetClass &&
        context.class_name != kKotlinTargetClass) {
      return;
    }
    // Slicer annotates the start line of the debug information before d8's
    // code. The moves that copy the parameters back come before it, except in
    // constructors, where they follow the super() call.
    std::map<int32_t, std::vector<dex::Opcode>> lines;
    bool has_line = false;
    int32_t line = -1;
    for (auto* instr : code_ir.instructions) {
      if (auto* annotation = dynamic_cast<lir::DbgInfoAnnotation*>(instr)) {
        if (annotation->dbg_opcode == dex::DBG_ADVANCE_LINE &&
            !annotation->operands.empty()) {
          if (auto* number =
                  dynamic_cast<lir::LineNumber*>(annotation->operands[0])) {
            line = static_cast<int32_t>(number->line);
            has_line = true;
          }
        }
      } else if (auto* bytecode = dynamic_cast<lir::Bytecode*>(instr)) {
        if (has_line) {
          lines[line].push_back(bytecode->opcode);
        }
      }
    }
    LineOpcodes& method = MethodLines()[{std::string(context.class_name),
                                         ir_method->decl->name->c_str()}];
    ++method.methods;
    method.lines = std::move(lines);
  }
};

REGISTER_FILTER(LineOpcodeRecorder)

// Instruments the target classes once and returns their metadata.
const proto::CoverageMetadata& Metadata() {
  static const proto::CoverageMetadata* const metadata = [] {
    Instrumenter instrumenter(/*jvmti=*/nullptr, "com/example");
    instrumenter.AddUnloadedClasses(instrumenter_test_target_dex,
                                    instrumenter_test_target_dex_len);
    instrumenter.AddUnloadedClasses(instrumenter_test_kotlin_target_dex,
                                    instrumenter_test_kotlin_target_dex_len);
    instrumenter.AddUnloadedClasses(instrumenter_test_api21_target_dex,
                                    instrumenter_test_api21_target_dex_len);
    return new proto::CoverageMetadata(
        MetadataCollector::Instance().BuildMetadata());
  }();
  return *metadata;
}

// Returns whether the metadata has the class `class_name`, even without
// methods.
bool HasClass(std::string_view class_name) {
  for (const auto& class_meta : Metadata().classes()) {
    if (class_meta.class_name() == class_name) {
      return true;
    }
  }
  return false;
}

// Returns the metadata of the method named `name` of `class_name`, with
// `signature` if given, or nullptr if that method was not instrumented.
const proto::MethodMetadata* InstrumentedMethod(
    std::string_view name, std::string_view class_name = kTargetClass,
    std::string_view signature = {}) {
  for (const auto& class_meta : Metadata().classes()) {
    if (class_meta.class_name() != class_name) {
      continue;
    }
    for (const auto& method : class_meta.methods()) {
      if (method.name() == name &&
          (signature.empty() || method.signature() == signature)) {
        return &method;
      }
    }
  }
  return nullptr;
}

// Calls `visit` with each method of `class_name` in the test dex files that has
// code, whether the agent instruments it or not.
void ForEachDexMethod(
    std::string_view class_name,
    const std::function<void(const ir::EncodedMethod&)>& visit) {
  const std::string descriptor(class_name);
  const std::pair<const unsigned char*, long long> dex_files[] = {
      {instrumenter_test_target_dex, instrumenter_test_target_dex_len},
      {instrumenter_test_kotlin_target_dex,
       instrumenter_test_kotlin_target_dex_len},
      {instrumenter_test_api21_target_dex,
       instrumenter_test_api21_target_dex_len},
  };
  for (const auto& [image, size] : dex_files) {
    dex::Reader reader(image, static_cast<size_t>(size));
    const dex::u4 index = reader.FindClassIndex(descriptor.c_str());
    if (index == dex::kNoIndex) {
      continue;
    }
    reader.CreateClassIr(index);
    for (const auto& ir_class : reader.GetIr()->classes) {
      if (descriptor != ir_class->type->descriptor->c_str()) {
        continue;
      }
      for (const auto* list :
           {&ir_class->direct_methods, &ir_class->virtual_methods}) {
        for (const ir::EncodedMethod* method : *list) {
          if (method->code != nullptr) {
            visit(*method);
          }
        }
      }
    }
  }
}

// Returns the methods of `class_name` in the test dex files that have code, by
// name and signature, whether the agent instruments them or not.
std::set<std::pair<std::string, std::string>> DexMethods(
    std::string_view class_name) {
  std::set<std::pair<std::string, std::string>> methods;
  ForEachDexMethod(class_name, [&methods](const ir::EncodedMethod& method) {
    methods.emplace(method.decl->name->c_str(),
                    method.decl->prototype->Signature());
  });
  return methods;
}

// Checks that the test dex files have the method named `name` of
// `class_name`, with `signature` if given, and with code, and that the agent
// doesn't instrument it. A test that a method isn't reported would otherwise
// also pass if a compiler stopped generating the method.
::testing::AssertionResult IsInDexButNotInstrumented(
    std::string_view name, std::string_view class_name = kTargetClass,
    std::string_view signature = {}) {
  bool in_dex = false;
  for (const auto& [method_name, method_signature] : DexMethods(class_name)) {
    in_dex |= method_name == name &&
              (signature.empty() || method_signature == signature);
  }
  if (!in_dex) {
    return ::testing::AssertionFailure()
           << class_name << " has no method " << name << signature
           << " with code in the test dex files";
  }
  if (InstrumentedMethod(name, class_name, signature) != nullptr) {
    return ::testing::AssertionFailure()
           << name << signature << " of " << class_name << " is instrumented";
  }
  return ::testing::AssertionSuccess();
}

// Returns the block of `method` that reports `line`, or nullptr.
const proto::BlockMetadata* BlockAt(const proto::MethodMetadata& method,
                                    int line) {
  for (const auto& block : method.blocks()) {
    for (const auto& line_meta : block.lines()) {
      if (line_meta.line_number() == line) {
        return &block;
      }
    }
  }
  return nullptr;
}

// Returns the successor block IDs of `block`.
std::set<uint32_t> Successors(const proto::BlockMetadata& block) {
  return {block.successor_block_ids().begin(),
          block.successor_block_ids().end()};
}

TEST(InstrumenterTest, IgnoredInstructionIsNotCounted) {
  const proto::MethodMetadata* method = InstrumentedMethod("ignoredCall");
  ASSERT_NE(method, nullptr);
  EXPECT_EQ(BlockAt(*method, kIgnoredCallGeneratedLine), nullptr);
  EXPECT_NE(BlockAt(*method, kIgnoredCallUserLine), nullptr);
}

TEST(InstrumenterTest, FullyIgnoredBlockIsProbedButNotReported) {
  const proto::MethodMetadata* method = InstrumentedMethod("ignoredBlock");
  ASSERT_NE(method, nullptr);
  const proto::BlockMetadata* condition = BlockAt(*method, kIgnoredBlockIfLine);
  const proto::BlockMetadata* next = BlockAt(*method, kIgnoredBlockUserLine);
  ASSERT_NE(condition, nullptr);
  ASSERT_NE(next, nullptr);

  // The block of the call to generated() is not reported...
  EXPECT_EQ(method->blocks_size(), 2);
  EXPECT_EQ(BlockAt(*method, kIgnoredBlockGeneratedLine), nullptr);

  // ...but it is still probed, so the if keeps its branch to it: the successor
  // that is neither `condition` nor `next`.
  EXPECT_EQ(condition->branch_count(), 2u);
  std::set<uint32_t> successors = Successors(*condition);
  EXPECT_EQ(successors.size(), 2u);
  EXPECT_EQ(successors.count(next->block_id()), 1u);
  EXPECT_EQ(successors.count(condition->block_id()), 0u);
}

TEST(InstrumenterTest, IgnoredBranchCountsAsOneBranch) {
  const proto::MethodMetadata* method = InstrumentedMethod("ignoredBranch");
  ASSERT_NE(method, nullptr);
  // The block of the first call to user() ends with the ignored if.
  const proto::BlockMetadata* block = BlockAt(*method, kIgnoredBranchUserLine);
  ASSERT_NE(block, nullptr);
  EXPECT_EQ(block->branch_count(), 1u);
}

TEST(InstrumenterTest, ReplacedBranchesSetBranchesAndSuccessors) {
  const proto::MethodMetadata* method = InstrumentedMethod("replacedBranches");
  ASSERT_NE(method, nullptr);
  const proto::BlockMetadata* condition =
      BlockAt(*method, kReplacedBranchesIfLine);
  const proto::BlockMetadata* then_block =
      BlockAt(*method, kReplacedBranchesThenLine);
  const proto::BlockMetadata* else_block =
      BlockAt(*method, kReplacedBranchesElseLine);
  const proto::BlockMetadata* next =
      BlockAt(*method, kReplacedBranchesNextLine);
  ASSERT_NE(condition, nullptr);
  ASSERT_NE(then_block, nullptr);
  ASSERT_NE(else_block, nullptr);
  ASSERT_NE(next, nullptr);

  // The two branches of the if are replaced with one to each call to user().
  EXPECT_EQ(condition->branch_count(), 3u);
  EXPECT_EQ(Successors(*condition),
            (std::set<uint32_t>{then_block->block_id(), else_block->block_id(),
                                next->block_id()}));
}

TEST(InstrumenterTest, MethodWithNothingToReportIsSkipped) {
  // The other methods of the class are instrumented.
  ASSERT_NE(InstrumentedMethod("user"), nullptr);
  EXPECT_TRUE(IsInDexButNotInstrumented("allIgnored"));
}

TEST(InstrumenterTest, DefaultArgumentsMethodIsInstrumented) {
  // greet$default checks whether to use the default value of `name`. The jump
  // of that check is ignored, and the default value is counted.
  const proto::MethodMetadata* method =
      InstrumentedMethod("greet$default", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  uint32_t instructions = 0;
  for (const auto& block : method->blocks()) {
    EXPECT_LE(block.branch_count(), 1u);
    for (const auto& line : block.lines()) {
      instructions += line.instruction_count();
    }
  }
  // and-int/lit8, const-string, invoke-virtual, move-result-object and
  // return-object.
  EXPECT_EQ(instructions, 5u);
}

TEST(InstrumenterTest, OtherSyntheticMethodsAreSkipped) {
  // The other methods of the class are instrumented.
  ASSERT_NE(InstrumentedMethod("greet", kKotlinTargetClass), nullptr);
  EXPECT_TRUE(
      IsInDexButNotInstrumented("access$getCount$p", kKotlinTargetClass));
}

// Returns the lines that `method` reports, and adds their instructions to
// `instructions`.
std::set<int32_t> ReportedLines(const proto::MethodMetadata& method,
                                uint32_t* instructions) {
  std::set<int32_t> lines;
  for (const auto& block : method.blocks()) {
    for (const auto& line : block.lines()) {
      lines.insert(line.line_number());
      *instructions += line.instruction_count();
    }
  }
  return lines;
}

// Returns the number of instructions that `method` reports on `line`.
uint32_t InstructionsOnLine(const proto::MethodMetadata& method, int32_t line) {
  uint32_t instructions = 0;
  for (const auto& block : method.blocks()) {
    for (const auto& block_line : block.lines()) {
      if (block_line.line_number() == line) {
        instructions += block_line.instruction_count();
      }
    }
  }
  return instructions;
}

// Returns the opcodes of `line` of the only method named `name` of
// `class_name`.
std::vector<dex::Opcode> OpcodesOnLine(std::string_view class_name,
                                       std::string_view name, int32_t line) {
  Metadata();
  const auto method =
      MethodLines().find({std::string(class_name), std::string(name)});
  const int methods =
      method == MethodLines().end() ? 0 : method->second.methods;
  if (methods != 1) {
    ADD_FAILURE() << class_name << " has " << methods << " methods named "
                  << name;
    return {};
  }
  const auto opcodes = method->second.lines.find(line);
  return opcodes == method->second.lines.end() ? std::vector<dex::Opcode>()
                                               : opcodes->second;
}

TEST(InstrumenterTest, InlinedCodeIsNotReported) {
  // twice() is inlined into callsTwice() on lines after the end of the file.
  // Only the line of callsTwice(), which also holds the lambda, is reported.
  const proto::MethodMetadata* method =
      InstrumentedMethod("callsTwice", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  uint32_t instructions = 0;
  std::set<int32_t> lines = ReportedLines(*method, &instructions);
  EXPECT_EQ(lines.size(), 1u);
  // iget, the const/4 that marks the start of the inlined function,
  // add-int/lit8 of the lambda and return.
  EXPECT_EQ(instructions, 4u);
}

TEST(InstrumenterTest, InlineFunctionIsInstrumented) {
  // The inline function itself is reported on its own line, before the line of
  // callsTwice().
  const proto::MethodMetadata* twice =
      InstrumentedMethod("twice", kKotlinTargetClass);
  const proto::MethodMetadata* calls_twice =
      InstrumentedMethod("callsTwice", kKotlinTargetClass);
  ASSERT_NE(twice, nullptr);
  ASSERT_NE(calls_twice, nullptr);
  uint32_t instructions = 0;
  std::set<int32_t> lines = ReportedLines(*twice, &instructions);
  std::set<int32_t> caller_lines = ReportedLines(*calls_twice, &instructions);
  ASSERT_EQ(lines.size(), 1u);
  ASSERT_EQ(caller_lines.size(), 1u);
  EXPECT_EQ(*lines.begin() + 2, *caller_lines.begin());
}

TEST(InstrumenterTest, ChecksOfSafeCallsShareNullBranch) {
  // The two checks of node?.next?.name and the check of the elvis operator all
  // have the code of `return 0` as their null branch, although D8 makes the
  // check of the elvis operator jump there through a goto.
  const proto::MethodMetadata* method =
      InstrumentedMethod("nameLength", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  int checks = 0;
  std::set<uint32_t> shared;
  for (const auto& block : method->blocks()) {
    if (block.branch_count() != 2) {
      continue;
    }
    std::set<uint32_t> successors = Successors(block);
    EXPECT_EQ(successors.size(), 2u);
    if (checks++ == 0) {
      shared = successors;
      continue;
    }
    // Keep the successors that this check shares with the previous ones.
    for (auto it = shared.begin(); it != shared.end();) {
      if (successors.count(*it) == 0) {
        it = shared.erase(it);
      } else {
        ++it;
      }
    }
  }
  EXPECT_EQ(checks, 3);
  ASSERT_EQ(shared.size(), 1u);
  // The shared successor is the code of `return 0`.
  bool found = false;
  for (const auto& block : method->blocks()) {
    if (block.block_id() == *shared.begin()) {
      found = true;
      EXPECT_EQ(block.successor_block_ids_size(), 0);
    }
  }
  EXPECT_TRUE(found);
  // The goto after the check of the elvis operator only ran when the name was
  // null, which that branch now covers, so it isn't counted: 12 instructions
  // are left.
  uint32_t instructions = 0;
  ReportedLines(*method, &instructions);
  EXPECT_EQ(instructions, 12u);
}

TEST(InstrumenterTest, PrivateEmptyConstructorIsNotReported) {
  // The constructor has only one register, so the agent grows its frame and
  // copies `this` back after the call to the constructor of Object.
  constexpr char kDefaultsClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$Defaults;";
  // The other methods of the object are instrumented.
  ASSERT_NE(InstrumentedMethod("name", kDefaultsClass), nullptr);
  EXPECT_TRUE(IsInDexButNotInstrumented("<init>", kDefaultsClass));
}

// Returns the branch counts of the blocks of `method` that have branches.
std::vector<uint32_t> BranchCounts(const proto::MethodMetadata& method) {
  std::vector<uint32_t> counts;
  for (const auto& block : method.blocks()) {
    if (block.branch_count() > 1) {
      counts.push_back(block.branch_count());
    }
  }
  return counts;
}

TEST(InstrumenterTest, ImpossibleWhenBranchesAreNotReported) {
  // The check of the last case of sides() jumps to the throw of
  // NoWhenBranchMatchedException, which can't run, so only the check of the
  // first case has branches.
  const proto::MethodMetadata* sides =
      InstrumentedMethod("sides", kKotlinTargetClass);
  ASSERT_NE(sides, nullptr);
  EXPECT_EQ(BranchCounts(*sides), std::vector<uint32_t>{2});
  // The switch of severity() has one branch per case, null included, and the
  // null check before it has none. The successors of the switch are the
  // blocks of the cases, which are reported, unlike the block of the throw.
  const proto::MethodMetadata* severity =
      InstrumentedMethod("severity", kKotlinTargetClass);
  ASSERT_NE(severity, nullptr);
  EXPECT_EQ(BranchCounts(*severity), std::vector<uint32_t>{4});
  std::set<uint32_t> reported;
  for (const auto& block : severity->blocks()) {
    reported.insert(block.block_id());
  }
  for (const auto& block : severity->blocks()) {
    if (block.branch_count() != 4) {
      continue;
    }
    std::set<uint32_t> successors = Successors(block);
    EXPECT_EQ(successors.size(), 4u);
    for (uint32_t id : successors) {
      EXPECT_EQ(reported.count(id), 1u);
    }
  }
}

TEST(InstrumenterTest, NullChecksThatShareMinusOneHaveNoBranches) {
  // D8 loads the -1 of both null checks of severities() only once. Each switch
  // has one branch per case, null included, and the null checks have none.
  const proto::MethodMetadata* method =
      InstrumentedMethod("severities", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  EXPECT_EQ(BranchCounts(*method), (std::vector<uint32_t>{4, 4}));
}

TEST(InstrumenterTest, InlinedWhenHasNoBranches) {
  // The inlined switch ends the block of the read of `count`. Its branches,
  // which the Kotlin when filter replaces, aren't reported, since the Kotlin
  // inline filter ignores it.
  const proto::MethodMetadata* method =
      InstrumentedMethod("callsLevel", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  EXPECT_TRUE(BranchCounts(*method).empty());
  // The inline function itself has one branch per case.
  const proto::MethodMetadata* level =
      InstrumentedMethod("level", kKotlinTargetClass);
  ASSERT_NE(level, nullptr);
  EXPECT_EQ(BranchCounts(*level), std::vector<uint32_t>{3});
}

TEST(InstrumenterTest, SwitchCountsEachTargetOnce) {
  // The switch of sharedCases() has a branch for its default and one for each
  // other code that its cases go to: cases that share their code or go to the
  // default add none.
  const proto::MethodMetadata* method = InstrumentedMethod("sharedCases");
  ASSERT_NE(method, nullptr);
  EXPECT_EQ(BranchCounts(*method), std::vector<uint32_t>{3});
}

TEST(InstrumenterTest, SyntheticBridgeIsNotReported) {
  // The method that the bridge of `increment` calls is instrumented, but not
  // the bridge, although the agent instruments synthetic methods whose names
  // contain invoke.
  constexpr char kIncrementClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$increment$1;";
  ASSERT_NE(
      InstrumentedMethod("invoke", kIncrementClass, "(I)Ljava/lang/Integer;"),
      nullptr);
  EXPECT_TRUE(IsInDexButNotInstrumented(
      "invoke", kIncrementClass, "(Ljava/lang/Object;)Ljava/lang/Object;"));
}

TEST(InstrumenterTest, BridgeThatIsNotSyntheticIsNotReported) {
  constexpr char kTopicClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$Topic;";
  // The other method of the class, its constructor, is instrumented.
  ASSERT_NE(InstrumentedMethod("<init>", kTopicClass), nullptr);
  EXPECT_TRUE(IsInDexButNotInstrumented("label", kTopicClass));
}

TEST(InstrumenterTest, BridgeOfJavaClassIsNotReported) {
  // Bridges are filtered in Java classes too, such as the synthetic bridge
  // named invoke of Constant.
  constexpr char kConstantClass[] =
      "Lcom/example/InstrumenterTestTarget$Constant;";
  ASSERT_NE(
      InstrumentedMethod("invoke", kConstantClass, "()Ljava/lang/String;"),
      nullptr);
  EXPECT_TRUE(IsInDexButNotInstrumented("invoke", kConstantClass,
                                        "()Ljava/lang/Object;"));
}

TEST(InstrumenterTest, SyntheticAccessorIsNotReported) {
  // The private invoke() is instrumented, but not its accessor, although the
  // agent instruments synthetic methods whose names contain invoke.
  ASSERT_NE(InstrumentedMethod("invoke", kKotlinTargetClass), nullptr);
  EXPECT_TRUE(IsInDexButNotInstrumented("access$invoke", kKotlinTargetClass));
}

TEST(InstrumenterTest, MethodOfDefaultImplsIsNotReported) {
  constexpr char kCompanionClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$Labeled$-CC;";
  constexpr char kDefaultImplsClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$Labeled$DefaultImpls;";
  // The default code of label(), which D8 moves to a companion class when it
  // desugars default methods, is instrumented.
  ASSERT_NE(InstrumentedMethod("$default$label", kCompanionClass), nullptr);
  ASSERT_TRUE(HasClass(kDefaultImplsClass));
  EXPECT_TRUE(IsInDexButNotInstrumented("label", kDefaultImplsClass));
}

TEST(InstrumenterTest, SerializerOfCompanionObjectIsNotReported) {
  constexpr char kMessageClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$Message;";
  constexpr char kMessageCompanionClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$Message$Companion;";
  // The code of the class itself is instrumented, and only the plugin gives it
  // a companion object.
  ASSERT_NE(InstrumentedMethod("getText", kMessageClass), nullptr);
  ASSERT_TRUE(HasClass(kMessageCompanionClass));
  EXPECT_TRUE(IsInDexButNotInstrumented("serializer", kMessageCompanionClass));
}

TEST(InstrumenterTest, SerializerOfCompanionObjectOfSealedClassIsNotReported) {
  // Only the plugin gives the sealed class a companion object, whose
  // serializer() returns get$cachedSerializer().
  constexpr char kEventCompanionClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$Event$Companion;";
  ASSERT_TRUE(HasClass(kEventCompanionClass));
  EXPECT_TRUE(IsInDexButNotInstrumented("serializer", kEventCompanionClass));
}

TEST(InstrumenterTest, SerializerOfObjectIsNotReported) {
  constexpr char kPingClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$Ping;";
  // The other code of the object is instrumented.
  ASSERT_NE(InstrumentedMethod("<clinit>", kPingClass), nullptr);
  EXPECT_TRUE(IsInDexButNotInstrumented("serializer", kPingClass));
}

TEST(InstrumenterTest, EmptyEnumConstructorIsNotReported) {
  // The constructor uses all its registers for `this`, the name and the
  // ordinal, so the agent grows its frame and copies them back after the call
  // to the constructor of Enum.
  constexpr char kSizeClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$Size;";
  // The other code of the enum is instrumented.
  ASSERT_NE(InstrumentedMethod("<clinit>", kSizeClass), nullptr);
  EXPECT_TRUE(IsInDexButNotInstrumented("<init>", kSizeClass));
}

TEST(InstrumenterTest, EmptyConstructorOfJavaEnumIsNotReported) {
  // Empty enum constructors are filtered in Java classes too.
  constexpr char kColorClass[] = "Lcom/example/InstrumenterTestTarget$Color;";
  ASSERT_NE(InstrumentedMethod("<clinit>", kColorClass), nullptr);
  EXPECT_TRUE(IsInDexButNotInstrumented("<init>", kColorClass));
}

TEST(InstrumenterTest, GeneratedMethodsOfJavaEnumAreNotReported) {
  // javac gives Color values() and valueOf(String) on the line of the enum. Its
  // static initializer, which also has code on that line, is instrumented.
  constexpr char kColorClass[] = "Lcom/example/InstrumenterTestTarget$Color;";
  ASSERT_NE(InstrumentedMethod("<clinit>", kColorClass), nullptr);
  EXPECT_TRUE(IsInDexButNotInstrumented("values", kColorClass));
  EXPECT_TRUE(IsInDexButNotInstrumented("valueOf", kColorClass));
}

TEST(InstrumenterTest, HandlerOfSynchronizedBlockIsNotReported) {
  // javac puts the handler on the closing brace of the block, which then only
  // reports the monitor exit of the normal path.
  const proto::MethodMetadata* method = InstrumentedMethod("synchronizedBlock");
  ASSERT_NE(method, nullptr);
  EXPECT_EQ(InstructionsOnLine(*method, kSynchronizedBlockEndLine), 1u);
}

TEST(InstrumenterTest, HandlerOfSynchronizedMethodIsNotReported) {
  // D8 puts the handler of a synchronized method on the line before its first
  // statement, here its declaration, which has no other code.
  const proto::MethodMetadata* method =
      InstrumentedMethod("synchronizedMethod");
  ASSERT_NE(method, nullptr);
  uint32_t instructions = 0;
  std::set<int32_t> lines = ReportedLines(*method, &instructions);
  EXPECT_FALSE(lines.empty());
  EXPECT_EQ(lines.count(kSynchronizedMethodLine), 0u);
}

TEST(InstrumenterTest, MonitorCodeOfSynchronizedMethodIsNotCounted) {
  // D8 enters the monitor of synchronizedMethod() before its first line,
  // whose number that code gets, and exits it before the return. The class
  // file has no such code.
  const proto::MethodMetadata* method =
      InstrumentedMethod("synchronizedMethod");
  ASSERT_NE(method, nullptr);
  ASSERT_EQ(
      OpcodesOnLine(kTargetClass, "synchronizedMethod",
                    kSynchronizedMethodCallLine),
      (std::vector<dex::Opcode>{dex::OP_CONST_CLASS, dex::OP_MONITOR_ENTER,
                                dex::OP_INVOKE_STATIC}))
      << "d8 enters the monitor of synchronizedMethod() differently now";
  ASSERT_EQ(
      OpcodesOnLine(kTargetClass, "synchronizedMethod",
                    kSynchronizedMethodEndLine),
      (std::vector<dex::Opcode>{dex::OP_MONITOR_EXIT, dex::OP_RETURN_VOID}))
      << "d8 exits the monitor of synchronizedMethod() differently now";
  EXPECT_EQ(InstructionsOnLine(*method, kSynchronizedMethodCallLine), 1u);
  EXPECT_EQ(InstructionsOnLine(*method, kSynchronizedMethodEndLine), 1u);
}

TEST(InstrumenterTest, MonitorCodeOfBlockInSynchronizedMethodIsCounted) {
  // The block of nestedSynchronized() enters the monitor of `this` after D8
  // does, and exits it right before D8's exits.
  const proto::MethodMetadata* method =
      InstrumentedMethod("nestedSynchronized");
  ASSERT_NE(method, nullptr);
  ASSERT_EQ(
      OpcodesOnLine(kTargetClass, "nestedSynchronized", kNestedBlockLine),
      (std::vector<dex::Opcode>{dex::OP_MONITOR_ENTER, dex::OP_MONITOR_ENTER}))
      << "d8 enters the monitors of nestedSynchronized() differently now";
  ASSERT_EQ(
      OpcodesOnLine(kTargetClass, "nestedSynchronized",
                    kNestedReturnInBlockLine),
      (std::vector<dex::Opcode>{dex::OP_MONITOR_EXIT, dex::OP_MONITOR_EXIT,
                                dex::OP_CONST_4, dex::OP_RETURN}))
      << "d8 exits the monitors of nestedSynchronized() differently now";
  ASSERT_EQ(
      OpcodesOnLine(kTargetClass, "nestedSynchronized", kNestedReturnLine),
      (std::vector<dex::Opcode>{dex::OP_MONITOR_EXIT, dex::OP_CONST_4,
                                dex::OP_RETURN}))
      << "d8 exits the monitor of nestedSynchronized() differently now";
  EXPECT_EQ(InstructionsOnLine(*method, kNestedBlockLine), 1u);
  EXPECT_EQ(InstructionsOnLine(*method, kNestedReturnInBlockLine), 3u);
  EXPECT_EQ(InstructionsOnLine(*method, kNestedBlockEndLine), 1u);
  EXPECT_EQ(InstructionsOnLine(*method, kNestedReturnLine), 2u);
}

TEST(InstrumenterTest, HandlerOfKotlinSynchronizedBlockIsNotReported) {
  // Kotlin puts the handler on the line of the call to synchronized(), which
  // then reports the monitor enter, the read of `count`, the monitor exit and
  // the return. The check of the parameter comes before the first line, and
  // the marker of the inlined block is on a line after the end of the file,
  // so other filters ignore them.
  const proto::MethodMetadata* method =
      InstrumentedMethod("synchronizedBlock", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  uint32_t instructions = 0;
  EXPECT_EQ(ReportedLines(*method, &instructions).size(), 1u);
  EXPECT_EQ(instructions, 4u);
}

TEST(InstrumenterTest, InstanceMethodsOfValueClassAreNotReported) {
  constexpr char kMetersClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$Meters;";
  // The static version of toString() is instrumented.
  ASSERT_NE(InstrumentedMethod("toString-impl", kMetersClass), nullptr);
  EXPECT_TRUE(IsInDexButNotInstrumented("getValue", kMetersClass));
  EXPECT_TRUE(IsInDexButNotInstrumented("toString", kMetersClass));
}

TEST(InstrumenterTest, MethodOfSyntheticClassIsNotReported) {
  // Kotlin compiles the reference to a property into a synthetic class, whose
  // get() calls the getter of the property.
  constexpr char kReferenceClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$nameOf$1;";
  ASSERT_TRUE(HasClass(kReferenceClass));
  EXPECT_TRUE(IsInDexButNotInstrumented("get", kReferenceClass));
}

TEST(InstrumenterTest, MethodOfJavaSyntheticClassIsNotReported) {
  // javac fills the table of the switch on TimeUnit in the static initializer
  // of a synthetic class.
  constexpr char kSwitchMapClass[] = "Lcom/example/InstrumenterTestTarget$1;";
  ASSERT_TRUE(HasClass(kSwitchMapClass));
  EXPECT_TRUE(IsInDexButNotInstrumented("<clinit>", kSwitchMapClass));
}

TEST(InstrumenterTest, SyntheticMethodOfJavaClassIsNotReported) {
  constexpr char kCompanionClass[] =
      "Lcom/example/InstrumenterTestTarget$Command$-CC;";
  constexpr char kDefaultCommandClass[] =
      "Lcom/example/InstrumenterTestTarget$DefaultCommand;";
  // The code of the default method is instrumented in the companion class,
  // but not the method that D8 adds to DefaultCommand to call it, although the
  // agent instruments synthetic methods whose names contain invoke.
  ASSERT_NE(InstrumentedMethod("$default$invoke", kCompanionClass), nullptr);
  ASSERT_TRUE(HasClass(kDefaultCommandClass));
  EXPECT_TRUE(IsInDexButNotInstrumented("invoke", kDefaultCommandClass));
}

TEST(InstrumenterTest, BodiesOfJavaLambdasAreInstrumented) {
  constexpr char kCompanionClass[] =
      "Lcom/example/InstrumenterTestTarget$Command$-CC;";
  // The body of a lambda is a synthetic method of its class. D8 renames the
  // body of the lambda of a default method when it moves it to the companion
  // class.
  EXPECT_NE(InstrumentedMethod("lambda$userAction$0"), nullptr);
  EXPECT_NE(InstrumentedMethod("$private$lambda$later$0", kCompanionClass),
            nullptr);
}

TEST(InstrumenterTest, AccessorOfLambdaBodyInCompanionClassIsNotReported) {
  // D8 calls the body of the lambda of later() in the companion class through
  // a synthetic accessor, whose name ends with a hash, and which only calls
  // it.
  constexpr char kCompanionClass[] =
      "Lcom/example/InstrumenterTestTarget$Command$-CC;";
  constexpr std::string_view kAccessorPrefix = "$r8$lambda$";
  auto is_accessor = [&](std::string_view name) {
    return name.substr(0, kAccessorPrefix.size()) == kAccessorPrefix;
  };
  bool in_dex = false;
  for (const auto& [name, signature] : DexMethods(kCompanionClass)) {
    in_dex |= is_accessor(name);
  }
  ASSERT_TRUE(in_dex) << "d8 doesn't call the body of the lambda of later() "
                         "through an accessor anymore";
  ASSERT_NE(InstrumentedMethod("$private$lambda$later$0", kCompanionClass),
            nullptr);
  for (const auto& class_meta : Metadata().classes()) {
    if (class_meta.class_name() != kCompanionClass) {
      continue;
    }
    for (const auto& method : class_meta.methods()) {
      EXPECT_FALSE(is_accessor(method.name())) << method.name();
    }
  }
}

TEST(InstrumenterTest, ComparisonsOfKotlinWhenOnStringAreNotReported) {
  // The line of the `when` in sizeCode() of InstrumenterTestKotlinTarget.kt,
  // followed by the lines of its five branches.
  constexpr int kWhenLine = 180;
  const proto::MethodMetadata* method =
      InstrumentedMethod("sizeCode", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  // Only the check for null reports the line of the `when`, with one branch to
  // each branch of the `when`: the call to hashCode(), the switch on the hash
  // code and the comparisons with the strings aren't reported.
  std::vector<const proto::BlockMetadata*> blocks;
  for (const auto& block : method->blocks()) {
    for (const auto& line : block.lines()) {
      if (line.line_number() == kWhenLine) {
        blocks.push_back(&block);
      }
    }
  }
  ASSERT_EQ(blocks.size(), 1u);
  EXPECT_EQ(InstructionsOnLine(*method, kWhenLine), 1u);
  EXPECT_EQ(blocks[0]->branch_count(), 5u);
  std::set<uint32_t> branches;
  for (int line = kWhenLine + 1; line <= kWhenLine + 5; ++line) {
    const proto::BlockMetadata* branch = BlockAt(*method, line);
    ASSERT_NE(branch, nullptr) << "line " << line;
    branches.insert(branch->block_id());
  }
  EXPECT_EQ(Successors(*blocks[0]), branches);
}

TEST(InstrumenterTest, FirstSwitchOfJavaSwitchOnStringIsNotReported) {
  // The line of the switch in sizeCode() of InstrumenterTestTarget.java, and
  // the lines of the returns of its cases and of its default code.
  constexpr int kSwitchLine = 151;
  constexpr int kReturnLines[] = {153, 155, 157};
  const proto::MethodMetadata* method = InstrumentedMethod("sizeCode");
  ASSERT_NE(method, nullptr);
  // The line of the switch reports the call to hashCode(), its move-result,
  // the two constants that D8 loads before the first switch and the second
  // switch. The first switch, the comparisons with the strings and the loads
  // of the index aren't reported.
  EXPECT_EQ(InstructionsOnLine(*method, kSwitchLine), 5u);
  // Only the second switch has branches, one to each case and one to the
  // default code.
  std::vector<const proto::BlockMetadata*> branching;
  for (const auto& block : method->blocks()) {
    for (const auto& line : block.lines()) {
      if (line.line_number() == kSwitchLine && block.branch_count() > 1) {
        branching.push_back(&block);
      }
    }
  }
  ASSERT_EQ(branching.size(), 1u);
  EXPECT_EQ(branching[0]->branch_count(), 3u);
  std::set<uint32_t> branches;
  for (int line : kReturnLines) {
    const proto::BlockMetadata* branch = BlockAt(*method, line);
    ASSERT_NE(branch, nullptr) << "line " << line;
    branches.insert(branch->block_id());
  }
  EXPECT_EQ(Successors(*branching[0]), branches);
}

TEST(InstrumenterTest, DefaultOfExhaustiveSwitchIsNotReported) {
  // The line of the switch in colorCode() of InstrumenterTestTarget.java, and
  // the lines of its two cases.
  constexpr int kSwitchLine = 165;
  constexpr int kCaseLines[] = {166, 167};
  const proto::MethodMetadata* method = InstrumentedMethod("colorCode");
  ASSERT_NE(method, nullptr);
  // The line of the switch reports the call to ordinal(), its move-result, the
  // switch and the return, but not the code that throws when no case
  // matches.
  EXPECT_EQ(InstructionsOnLine(*method, kSwitchLine), 4u);
  // The switch has one branch to each case, and none to that code.
  std::vector<const proto::BlockMetadata*> branching;
  for (const auto& block : method->blocks()) {
    for (const auto& line : block.lines()) {
      if (line.line_number() == kSwitchLine && block.branch_count() > 1) {
        branching.push_back(&block);
      }
    }
  }
  ASSERT_EQ(branching.size(), 1u);
  EXPECT_EQ(branching[0]->branch_count(), 2u);
  std::set<uint32_t> branches;
  for (int line : kCaseLines) {
    const proto::BlockMetadata* branch = BlockAt(*method, line);
    ASSERT_NE(branch, nullptr) << "line " << line;
    branches.insert(branch->block_id());
  }
  EXPECT_EQ(Successors(*branching[0]), branches);
}

TEST(InstrumenterTest, GeneratedMethodsOfRecordAreNotReported) {
  constexpr char kNamedClass[] = "Lcom/example/InstrumenterTestTarget$Named;";
  constexpr char kEmptyClass[] = "Lcom/example/InstrumenterTestTarget$Empty;";
  // The constructors, and the method that Named declares, are instrumented.
  ASSERT_NE(InstrumentedMethod("<init>", kNamedClass), nullptr);
  ASSERT_NE(InstrumentedMethod("label", kNamedClass), nullptr);
  ASSERT_NE(InstrumentedMethod("<init>", kEmptyClass), nullptr);
  // The filters see the generated methods after the agent grew their frames.
  for (const char* name : {"toString", "hashCode", "equals", "name", "id"}) {
    EXPECT_TRUE(IsInDexButNotInstrumented(name, kNamedClass)) << name;
  }
  for (const char* name : {"toString", "hashCode", "equals"}) {
    EXPECT_TRUE(IsInDexButNotInstrumented(name, kEmptyClass)) << name;
  }
}

TEST(InstrumenterTest, HandlerOfRecordPatternIsNotReported) {
  // describe() reports the line of its pattern first. That line reports the
  // instance-of, its check, and the calls to the two accessors with their
  // move-results, but not the handler that javac gives the calls, on the same
  // line.
  const proto::MethodMetadata* method = InstrumentedMethod("describe");
  ASSERT_NE(method, nullptr);
  uint32_t instructions = 0;
  const std::set<int32_t> lines = ReportedLines(*method, &instructions);
  ASSERT_FALSE(lines.empty());
  EXPECT_EQ(InstructionsOnLine(*method, *lines.begin()), 6u);
}

TEST(InstrumenterTest, HandlerOfRecordPatternsSplitByGotoIsNotReported) {
  // describeBoth() reports, in order, the lines of `long sum = 0;`, of the
  // first pattern, of its body, of the second pattern, of its body and of the
  // return. javac puts the handler of both patterns on the line of the second
  // one, where D8 jumps from its move-exception to the rest of it, after the
  // code of the second pattern.
  const proto::MethodMetadata* method = InstrumentedMethod("describeBoth");
  ASSERT_NE(method, nullptr);
  uint32_t instructions = 0;
  const std::set<int32_t> reported = ReportedLines(*method, &instructions);
  const std::vector<int32_t> lines(reported.begin(), reported.end());
  ASSERT_EQ(lines.size(), 6u);
  // Each pattern reports its 6 instructions, like the one of describe().
  EXPECT_EQ(InstructionsOnLine(*method, lines[1]), 6u);
  EXPECT_EQ(InstructionsOnLine(*method, lines[3]), 6u);
}

TEST(InstrumenterTest, ClosingCodeOfTryWithResourcesIsNotReported) {
  // firstChar() reports the line of its statement with the call that opens the
  // resource and its move-result, and the line of the read. Neither the close
  // on the closing brace of the block nor the handler, on the line of the
  // statement, is reported, and so neither check of the resource for null has
  // branches. D8 calls its backport of addSuppressed() in the handler.
  const proto::MethodMetadata* method = InstrumentedMethod("firstChar");
  ASSERT_NE(method, nullptr);
  uint32_t instructions = 0;
  EXPECT_EQ(
      ReportedLines(*method, &instructions),
      (std::set<int32_t>{kTryWithResourcesLine, kTryWithResourcesReadLine}));
  EXPECT_EQ(InstructionsOnLine(*method, kTryWithResourcesLine), 2u);
  for (const auto& block : method->blocks()) {
    EXPECT_LE(block.branch_count(), 1u);
  }
}

TEST(InstrumenterTest, ClosingCodeThroughDispatcherOfD8IsNotReported) {
  // For API 21, D8 closes the AutoCloseable of firstChar() through a static
  // method of a class that it generates. Neither that close nor the handler is
  // reported, as for a close().
  const proto::MethodMetadata* method =
      InstrumentedMethod("firstChar", kApi21TargetClass);
  ASSERT_NE(method, nullptr);
  ASSERT_TRUE(Shapes().dispatched_close)
      << "d8 doesn't close the resource through its static method anymore";
  uint32_t instructions = 0;
  EXPECT_EQ(ReportedLines(*method, &instructions),
            (std::set<int32_t>{kApi21TryWithResourcesLine,
                               kApi21TryWithResourcesReturnLine}));
  EXPECT_EQ(InstructionsOnLine(*method, kApi21TryWithResourcesLine), 2u);
  for (const auto& block : method->blocks()) {
    EXPECT_LE(block.branch_count(), 1u);
  }
}

TEST(InstrumenterTest, ClosingCodeOfCopiedResourceIsNotReported) {
  // sum() keeps 14 values across its statement, so D8 copies the resource to a
  // high register before its close, to make the long from the read in the low
  // ones. The close of the copy on the closing brace isn't reported.
  const proto::MethodMetadata* method =
      InstrumentedMethod("sum", kApi21TargetClass);
  ASSERT_NE(method, nullptr);
  ASSERT_TRUE(Shapes().copied_resource)
      << "d8 doesn't copy the resource of sum() before its close anymore";
  uint32_t instructions = 0;
  std::set<int32_t> lines = ReportedLines(*method, &instructions);
  EXPECT_EQ(lines.count(kApi21CopiedResourceLine), 1u);
  EXPECT_EQ(lines.count(kApi21CopiedResourceReadLine), 1u);
  EXPECT_EQ(lines.count(kApi21CopiedResourceCloseLine), 0u);
  EXPECT_EQ(InstructionsOnLine(*method, kApi21CopiedResourceLine), 2u);
  for (const auto& block : method->blocks()) {
    EXPECT_LE(block.branch_count(), 1u);
  }
}

TEST(InstrumenterTest,
     StaticMethodsForJvmStaticFunctionsAreReportedOnlyWithParameters) {
  constexpr char kRegistryClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$Registry;";
  constexpr char kCompanionClass[] =
      "Lcom/example/InstrumenterTestKotlinTarget$Registry$Companion;";
  // The @JvmStatic functions of the companion object are instrumented.
  ASSERT_NE(InstrumentedMethod("empty", kCompanionClass), nullptr);
  ASSERT_NE(InstrumentedMethod("named", kCompanionClass), nullptr);
  // Registry gets a static method for each, which only calls it. The one
  // without parameters isn't instrumented, and the one with a parameter is,
  // as in the build-time report.
  EXPECT_TRUE(IsInDexButNotInstrumented("empty", kRegistryClass));
  EXPECT_NE(InstrumentedMethod("named", kRegistryClass), nullptr);
}

TEST(InstrumenterTest,
     StaticMethodOfSynchronizedJvmStaticFunctionIsNotReported) {
  constexpr char kRegistryClass[] = "Lcom/example/SynchronizedRegistry;";
  constexpr char kCompanionClass[] =
      "Lcom/example/SynchronizedRegistry$Companion;";
  // The static method is declared synchronized, so D8 enters the monitor of
  // the class before the load of the companion object.
  dex::u4 access_flags = 0;
  ForEachDexMethod(kRegistryClass, [&](const ir::EncodedMethod& method) {
    if (std::string_view(method.decl->name->c_str()) == "locked") {
      access_flags = method.access_flags;
    }
  });
  ASSERT_NE(access_flags & dex::kAccDeclaredSynchronized, 0u);
  ASSERT_NE(InstrumentedMethod("locked", kCompanionClass), nullptr);
  EXPECT_TRUE(IsInDexButNotInstrumented("locked", kRegistryClass));
}

TEST(InstrumenterTest, LineWithOnlyACheckCastCountsAsOneInstruction) {
  // The class file loads, casts and stores the value on that line, so the
  // build-time report shows it.
  const proto::MethodMetadata* method = InstrumentedMethod("castLength");
  ASSERT_NE(method, nullptr);
  ASSERT_EQ(OpcodesOnLine(kTargetClass, "castLength", kCastLine),
            (std::vector<dex::Opcode>{dex::OP_MOVE_OBJECT, dex::OP_CHECK_CAST}))
      << "d8 gives the cast of castLength() other code now";
  EXPECT_EQ(InstructionsOnLine(*method, kCastLine), 1u);
}

TEST(InstrumenterTest, LinesWithOnlyANopCountAsOneInstruction) {
  const proto::MethodMetadata* method =
      InstrumentedMethod("namedArguments", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  for (int32_t line : {kNamedArgumentTextLine, kNamedArgumentCountLine}) {
    ASSERT_EQ(OpcodesOnLine(kKotlinTargetClass, "namedArguments", line),
              std::vector<dex::Opcode>{dex::OP_NOP})
        << "d8 gives line " << line << " other code than a nop now";
  }
  EXPECT_EQ(InstructionsOnLine(*method, kNamedArgumentTextLine), 1u);
  EXPECT_EQ(InstructionsOnLine(*method, kNamedArgumentCountLine), 1u);
  // They're covered when the call runs.
  EXPECT_EQ(BlockAt(*method, kNamedArgumentTextLine),
            BlockAt(*method, kNamedArgumentsCallLine));
  // The line of the call also has a nop, which isn't counted: the call, its
  // move-result-object and the return-object are.
  EXPECT_EQ(InstructionsOnLine(*method, kNamedArgumentsCallLine), 3u);
}

TEST(InstrumenterTest, LinesWithOnlyANopGoBeforeTheBranchOfTheirBlock) {
  // The report takes the last line of a block as the line of its branch, so it
  // stays the line of the call that the if checks, before which the arguments
  // are.
  const proto::MethodMetadata* method =
      InstrumentedMethod("namedArgumentsInCondition", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  for (int32_t line :
       {kConditionArgumentTextLine, kConditionArgumentCountLine}) {
    ASSERT_EQ(
        OpcodesOnLine(kKotlinTargetClass, "namedArgumentsInCondition", line),
        std::vector<dex::Opcode>{dex::OP_NOP})
        << "d8 gives line " << line << " other code than a nop now";
  }
  EXPECT_EQ(InstructionsOnLine(*method, kConditionArgumentTextLine), 1u);
  EXPECT_EQ(InstructionsOnLine(*method, kConditionArgumentCountLine), 1u);
  const proto::BlockMetadata* block = BlockAt(*method, kConditionCallLine);
  ASSERT_NE(block, nullptr);
  EXPECT_EQ(block, BlockAt(*method, kConditionArgumentTextLine));
  EXPECT_EQ(block->branch_count(), 2u);
  EXPECT_EQ(block->lines(block->lines_size() - 1).line_number(),
            kConditionCallLine);
}

TEST(InstrumenterTest, LineOfTheBranchIsTheLastLineOfItsBlock) {
  // In callsInCondition(), the arguments are code on later lines, which comes
  // before the call and the if on the line of the call.
  const proto::MethodMetadata* method =
      InstrumentedMethod("callsInCondition", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  const proto::BlockMetadata* block = BlockAt(*method, kCallsConditionCallLine);
  ASSERT_NE(block, nullptr);
  ASSERT_EQ(BlockAt(*method, kCallsConditionTextLine), block);
  ASSERT_EQ(BlockAt(*method, kCallsConditionCountLine), block);
  ASSERT_EQ(InstructionsOnLine(*method, kCallsConditionCountLine), 2u)
      << "the last argument of callsInCondition() isn't a call anymore";
  EXPECT_EQ(block->branch_count(), 2u);
  EXPECT_EQ(block->lines(block->lines_size() - 1).line_number(),
            kCallsConditionCallLine);
}

TEST(InstrumenterTest, IgnoredCodeBeforeTheFirstLineNumberHasNoLine) {
  // The check that the parameter isn't null comes before the first line
  // number, so it gets the start line of the debug information, the line of
  // the first argument. That code is ignored, and it has no line in the dex
  // file, so the nop of the argument still counts.
  const proto::MethodMetadata* method =
      InstrumentedMethod("describeOnce", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  ASSERT_EQ(
      OpcodesOnLine(kKotlinTargetClass, "describeOnce", kStaticCallTextLine),
      (std::vector<dex::Opcode>{dex::OP_CONST_STRING, dex::OP_INVOKE_STATIC,
                                dex::OP_NOP}))
      << "the check of describeOnce() isn't on the line of the first argument "
         "anymore, or d8 gives that line other code now";
  ASSERT_EQ(
      OpcodesOnLine(kKotlinTargetClass, "describeOnce", kStaticCallCountLine),
      std::vector<dex::Opcode>{dex::OP_NOP})
      << "d8 gives the second argument of describeOnce() other code now";
  EXPECT_EQ(InstructionsOnLine(*method, kStaticCallTextLine), 1u);
  EXPECT_EQ(InstructionsOnLine(*method, kStaticCallCountLine), 1u);
}

TEST(InstrumenterTest, LineWithOnlyACheckCastCanBeTheFirstLine) {
  // The build-time report starts a method at its first line with code, and in
  // the class files the cast on the first line of castFirst() is code.
  const proto::MethodMetadata* method = InstrumentedMethod("castFirst");
  ASSERT_NE(method, nullptr);
  ASSERT_EQ(OpcodesOnLine(kTargetClass, "castFirst", kFirstLineCastLine),
            (std::vector<dex::Opcode>{dex::OP_MOVE_OBJECT, dex::OP_CHECK_CAST}))
      << "d8 gives the cast of castFirst() other code now";
  EXPECT_EQ(InstructionsOnLine(*method, kFirstLineCastLine), 1u);
  uint32_t instructions = 0;
  const std::set<int32_t> lines = ReportedLines(*method, &instructions);
  ASSERT_FALSE(lines.empty());
  EXPECT_EQ(*lines.begin(), kFirstLineCastLine);
}

TEST(InstrumenterTest, LineWithOnlyAMoveCanBeTheFirstLine) {
  const proto::MethodMetadata* method =
      InstrumentedMethod("copyFirst", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  ASSERT_EQ(OpcodesOnLine(kKotlinTargetClass, "copyFirst", kCopyFirstLine),
            std::vector<dex::Opcode>{dex::OP_MOVE})
      << "d8 gives the copy of copyFirst() other code now";
  EXPECT_EQ(InstructionsOnLine(*method, kCopyFirstLine), 1u);
  uint32_t instructions = 0;
  const std::set<int32_t> lines = ReportedLines(*method, &instructions);
  ASSERT_FALSE(lines.empty());
  EXPECT_EQ(*lines.begin(), kCopyFirstLine);
}

TEST(InstrumenterTest, SuspendFunctionKeepsItsFirstLine) {
  // The report drops the branches of the state machine of a suspend function
  // on its first line, so that line stays the first line with other code.
  const proto::MethodMetadata* method =
      InstrumentedMethod("suspendCopyFirst", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  ASSERT_EQ(OpcodesOnLine(kKotlinTargetClass, "suspendCopyFirst",
                          kSuspendCopyFirstLine),
            std::vector<dex::Opcode>{dex::OP_MOVE})
      << "d8 gives the copy of suspendCopyFirst() other code now";
  EXPECT_EQ(InstructionsOnLine(*method, kSuspendCopyFirstLine), 0u);
  uint32_t instructions = 0;
  const std::set<int32_t> lines = ReportedLines(*method, &instructions);
  ASSERT_FALSE(lines.empty());
  EXPECT_EQ(*lines.begin(), kSuspendCopyReturnLine);
}

TEST(InstrumenterTest, LineWithoutCodeInTheClassFilesCanBeTheFirstLine) {
  // A known difference from the build-time report: in the class files, the
  // `if (` of namedArgumentsInCondition() starts at the same offset as the call
  // on the next line, so it has no code. d8 still keeps the line with a nop.
  // TODO: Leave such lines out in the report, which has the class files.
  const proto::MethodMetadata* method =
      InstrumentedMethod("namedArgumentsInCondition", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  ASSERT_EQ(OpcodesOnLine(kKotlinTargetClass, "namedArgumentsInCondition",
                          kConditionIfLine),
            (std::vector<dex::Opcode>{dex::OP_CONST_STRING,
                                      dex::OP_INVOKE_STATIC, dex::OP_NOP}))
      << "the `if (` of namedArgumentsInCondition() isn't its first line with "
         "only its check and a nop anymore";
  EXPECT_EQ(InstructionsOnLine(*method, kConditionIfLine), 1u);
}

TEST(InstrumenterTest, ReceiverAloneCanBeTheFirstLine) {
  // The receiver of the call in nonNullNames() is alone on the first line. The
  // class file loads it there, so the build-time report starts the method
  // there, and d8 only copies and casts it there. The check that the parameter
  // isn't null comes before the first line number, so it gets that line too,
  // but it is ignored.
  const proto::MethodMetadata* method =
      InstrumentedMethod("nonNullNames", kKotlinTargetClass);
  ASSERT_NE(method, nullptr);
  ASSERT_EQ(
      OpcodesOnLine(kKotlinTargetClass, "nonNullNames", kReceiverLine),
      (std::vector<dex::Opcode>{dex::OP_CONST_STRING, dex::OP_INVOKE_STATIC,
                                dex::OP_MOVE_OBJECT, dex::OP_CHECK_CAST}))
      << "the first line of nonNullNames() doesn't have only its check, a "
         "copy and a cast anymore";
  EXPECT_EQ(InstructionsOnLine(*method, kReceiverLine), 1u);
  uint32_t instructions = 0;
  const std::set<int32_t> lines = ReportedLines(*method, &instructions);
  ASSERT_FALSE(lines.empty());
  EXPECT_EQ(*lines.begin(), kReceiverLine);
}

TEST(InstrumenterTest, BreakIntoTheCodeAfterTheSwitchCountsItsLine) {
  // d8 puts the first case of sizeIndex() right before the code after the
  // switch, so it drops the goto of the case's break and keeps its line with a
  // nop. The class file has the goto, so the build-time report shows the line.
  const proto::MethodMetadata* method = InstrumentedMethod("sizeIndex");
  ASSERT_NE(method, nullptr);
  ASSERT_EQ(OpcodesOnLine(kTargetClass, "sizeIndex", kBreakLine),
            std::vector<dex::Opcode>{dex::OP_NOP})
      << "d8 gives the first break of sizeIndex() other code than a nop now";
  EXPECT_EQ(InstructionsOnLine(*method, kBreakLine), 1u);
  // It's covered when the case runs.
  EXPECT_EQ(BlockAt(*method, kBreakLine), BlockAt(*method, kBreakCaseLine));
}

TEST(InstrumenterTest, GotoToTheDefaultOfASwitchIsNotCounted) {
  // d8 goes from the second switch of sizeIndex() to the code after it, its
  // default, with a goto on the line of the switch. The class file has no such
  // instruction.
  const proto::MethodMetadata* method = InstrumentedMethod("sizeIndex");
  ASSERT_NE(method, nullptr);
  ASSERT_EQ(TargetShape().after_switch_of_size_index, "goto")
      << "d8 doesn't put a goto right after the second switch of sizeIndex() "
         "anymore";
  std::set<uint32_t> reported;
  const proto::BlockMetadata* switch_block = nullptr;
  for (const auto& block : method->blocks()) {
    reported.insert(block.block_id());
    if (block.branch_count() == 3) {
      switch_block = &block;
    }
  }
  ASSERT_NE(switch_block, nullptr);
  // The block of the goto is still probed, so the switch keeps its branch to
  // the default, but it isn't reported.
  const std::set<uint32_t> successors = Successors(*switch_block);
  EXPECT_EQ(successors.size(), 3u);
  int unreported = 0;
  for (uint32_t successor : successors) {
    unreported += reported.count(successor) == 0;
  }
  EXPECT_EQ(unreported, 1);
  // The line keeps the second switch and the code of the first one that the
  // String switch filter keeps.
  EXPECT_EQ(InstructionsOnLine(*method, kSizeIndexSwitchLine), 3u);
}

TEST(InstrumenterTest, GotoThatACaseGoesToIsCounted) {
  // Case 3 of sharedCases() goes to its default, and d8 sends it to the goto
  // after the switch too. The filter keeps a goto that a case goes to, since
  // it can be the code of the case, such as its break, so the goto is
  // counted, with the switch, although here it's d8's.
  const proto::MethodMetadata* method = InstrumentedMethod("sharedCases");
  ASSERT_NE(method, nullptr);
  ASSERT_EQ(TargetShape().after_switch_of_shared_cases, "label goto")
      << "d8 doesn't send a case of sharedCases() to the goto after its "
         "switch anymore";
  EXPECT_EQ(InstructionsOnLine(*method, kSharedCasesSwitchLine), 2u);
}

TEST(InstrumenterTest, BranchToTheStartOfATryBlockKeepsItsSuccessor) {
  // Slicer leaves a label out of every block when a try block starts right
  // after it, as at the target of the condition of parseUnlessEmpty().
  const proto::MethodMetadata* method = InstrumentedMethod("parseUnlessEmpty");
  ASSERT_NE(method, nullptr);
  ASSERT_TRUE(TargetShape().try_block_with_line_at_target)
      << "d8 doesn't start the try block of parseUnlessEmpty() at the target "
         "of its condition anymore";
  const proto::BlockMetadata* condition =
      BlockAt(*method, kTryTargetConditionLine);
  const proto::BlockMetadata* parse = BlockAt(*method, kTryTargetParseLine);
  ASSERT_NE(condition, nullptr);
  ASSERT_NE(parse, nullptr);
  EXPECT_EQ(condition->branch_count(), 2u);
  const std::set<uint32_t> successors = Successors(*condition);
  EXPECT_EQ(successors.size(), 2u);
  EXPECT_EQ(successors.count(parse->block_id()), 1u);
}

TEST(InstrumenterTest,
     BranchToTheStartOfATryBlockWithoutLineKeepsItsSuccessor) {
  // In parseUnlessNull(), the try block starts at the call, so the probe of
  // its block is right before the block. The blocks are the condition, the 0,
  // the call and the return, all on the same line.
  const proto::MethodMetadata* method = InstrumentedMethod("parseUnlessNull");
  ASSERT_NE(method, nullptr);
  ASSERT_TRUE(TargetShape().try_block_without_line_at_target)
      << "the try block of parseUnlessNull() doesn't start with the call, "
         "right at the target of its condition, anymore";
  ASSERT_GE(method->blocks_size(), 3);
  const proto::BlockMetadata& condition = method->blocks(0);
  EXPECT_EQ(condition.branch_count(), 2u);
  EXPECT_EQ(Successors(condition),
            (std::set<uint32_t>{method->blocks(1).block_id(),
                                method->blocks(2).block_id()}));
}

TEST(InstrumenterTest, BranchToCodeWithoutProbeDoesNotGetTheBlockAfterIt) {
  // The else branch of describeUnlessLast() only copies a value, so its block
  // has no probe, and the return after it isn't a successor of the condition.
  const proto::MethodMetadata* method =
      InstrumentedMethod("describeUnlessLast");
  ASSERT_NE(method, nullptr);
  ASSERT_TRUE(TargetShape().only_a_move_at_target)
      << "the else branch of describeUnlessLast() isn't only a move anymore";
  const proto::BlockMetadata* condition =
      BlockAt(*method, kMoveTargetConditionLine);
  const proto::BlockMetadata* result = BlockAt(*method, kMoveTargetReturnLine);
  ASSERT_NE(condition, nullptr);
  ASSERT_NE(result, nullptr);
  EXPECT_EQ(condition->branch_count(), 2u);
  EXPECT_EQ(Successors(*condition).count(result->block_id()), 0u);
}

TEST(InstrumenterTest, IsSuspendFunctionOrLambda) {
  EXPECT_TRUE(Instrumenter::IsSuspendFunctionOrLambda(
      "Lcom/example/Repository;", "load",
      "(ILkotlin/coroutines/Continuation;)Ljava/lang/Object;"));
  EXPECT_TRUE(Instrumenter::IsSuspendFunctionOrLambda(
      "Lcom/example/Repository$load$1;", "invokeSuspend",
      "(Ljava/lang/Object;)Ljava/lang/Object;"));
  // invokeSuspend() of a class that isn't nested, another method of a suspend
  // lambda, a Continuation that isn't the last parameter, and a method that
  // takes a Continuation but returns nothing.
  EXPECT_FALSE(Instrumenter::IsSuspendFunctionOrLambda(
      "Lcom/example/Repository;", "invokeSuspend",
      "(Ljava/lang/Object;)Ljava/lang/Object;"));
  EXPECT_FALSE(Instrumenter::IsSuspendFunctionOrLambda(
      "Lcom/example/Repository$load$1;", "invoke",
      "(Ljava/lang/Object;)Ljava/lang/Object;"));
  EXPECT_FALSE(Instrumenter::IsSuspendFunctionOrLambda(
      "Lcom/example/Repository;", "load",
      "(Lkotlin/coroutines/Continuation;I)Ljava/lang/Object;"));
  EXPECT_FALSE(Instrumenter::IsSuspendFunctionOrLambda(
      "Lcom/example/Repository;", "resume",
      "(Lkotlin/coroutines/Continuation;)V"));
}

}  // namespace
}  // namespace coverage
