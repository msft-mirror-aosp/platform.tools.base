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

#include "tools/base/android-test/coverage/agent/native/filter_test_base.h"

#include <memory>
#include <set>
#include <sstream>
#include <string>
#include <utility>
#include <vector>

#include <gtest/gtest.h>
#include "slicer/code_ir.h"
#include "slicer/common.h"
#include "slicer/dex_format.h"
#include "slicer/dex_ir.h"
#include "slicer/dex_ir_builder.h"

namespace coverage {

TestMethod::TestMethod(const char* name, const char* signature)
    : dex_ir_(std::make_shared<ir::DexFile>()), builder_(dex_ir_) {
  ir_method_ = dex_ir_->Alloc<ir::EncodedMethod>();
  ir_method_->decl =
      builder_.GetMethodDecl(builder_.GetAsciiString(name), GetProto(signature),
                             builder_.GetType(kTestClassName));
  // Without code to disassemble, the code IR starts empty.
  ir_method_->code = nullptr;
  code_ir_ = std::make_unique<lir::CodeIr>(ir_method_, dex_ir_);
  ir_method_->code = dex_ir_->Alloc<ir::Code>();
}

TestMethod::TestMethod(const char* name, const char* signature,
                       std::vector<dex::u2> bytecode, dex::u4 line_start,
                       std::vector<dex::u1> debug_info)
    : TestMethod(name, signature) {
  bytecode_ = std::move(bytecode);
  debug_info_ = std::move(debug_info);
  // The disassembler reads the source file of the class.
  ir::Type* type = ir_method_->decl->parent;
  type->class_def = dex_ir_->Alloc<ir::Class>();
  type->class_def->type = type;
  ir::Code* code = ir_method_->code;
  code->instructions =
      slicer::ArrayView<const dex::u2>(bytecode_.data(), bytecode_.size());
  code->debug_info = dex_ir_->Alloc<ir::DebugInfo>();
  code->debug_info->line_start = line_start;
  code->debug_info->data =
      slicer::MemView(debug_info_.data(), debug_info_.size());
  code_ir_ = std::make_unique<lir::CodeIr>(ir_method_, dex_ir_);
}

lir::Bytecode* TestMethod::Add(dex::Opcode opcode,
                               std::vector<lir::Operand*> operands) {
  auto* bytecode = code_ir_->Alloc<lir::Bytecode>();
  bytecode->opcode = opcode;
  bytecode->operands = std::move(operands);
  code_ir_->instructions.push_back(bytecode);
  last_ = bytecode;
  return bytecode;
}

lir::DbgInfoAnnotation* TestMethod::AddLine(int line) {
  auto* annotation =
      code_ir_->Alloc<lir::DbgInfoAnnotation>(dex::DBG_ADVANCE_LINE);
  annotation->operands.push_back(code_ir_->Alloc<lir::LineNumber>(line));
  code_ir_->instructions.push_back(annotation);
  last_ = annotation;
  return annotation;
}

lir::Label* TestMethod::NewLabel() {
  return code_ir_->Alloc<lir::Label>(/*offset=*/0);
}

void TestMethod::Place(lir::Label* label) {
  code_ir_->instructions.push_back(label);
  last_ = label;
}

void TestMethod::AddPackedSwitchPayload(dex::s4 first_key,
                                        std::vector<lir::Label*> targets) {
  auto* payload = code_ir_->Alloc<lir::PackedSwitchPayload>();
  // Like the disassembler, count the references to the labels.
  for (auto* target : targets) {
    ++target->refCount;
  }
  payload->first_key = first_key;
  payload->targets = std::move(targets);
  code_ir_->instructions.push_back(payload);
  last_ = payload;
}

void TestMethod::AddSparseSwitchPayload(
    std::vector<lir::SparseSwitchPayload::SwitchCase> cases) {
  auto* payload = code_ir_->Alloc<lir::SparseSwitchPayload>();
  // Like the disassembler, count the references to the labels.
  for (const auto& switch_case : cases) {
    ++switch_case.target->refCount;
  }
  payload->switch_cases = std::move(cases);
  code_ir_->instructions.push_back(payload);
  last_ = payload;
}

lir::TryBlockBegin* TestMethod::AddTryBlockBegin() {
  auto* begin = code_ir_->Alloc<lir::TryBlockBegin>();
  code_ir_->instructions.push_back(begin);
  last_ = begin;
  return begin;
}

void TestMethod::AddTryBlockEnd(lir::TryBlockBegin* begin, lir::Label* handler,
                                const char* exception) {
  auto* end = code_ir_->Alloc<lir::TryBlockEnd>();
  end->try_begin = begin;
  // Like the disassembler, count the references to the label.
  ++handler->refCount;
  if (exception == nullptr) {
    end->catch_all = handler;
  } else {
    end->handlers.push_back({builder_.GetType(exception), handler});
  }
  code_ir_->instructions.push_back(end);
  last_ = end;
}

int TestMethod::IndexOf(const lir::Instruction* instr) const {
  int index = 0;
  for (const auto* node : code_ir_->instructions) {
    if (node == instr) {
      return index;
    }
    ++index;
  }
  return -1;
}

lir::VReg* TestMethod::Reg(dex::u4 reg) {
  return code_ir_->Alloc<lir::VReg>(reg);
}

lir::VRegList* TestMethod::Regs(const std::vector<dex::u4>& regs) {
  auto* list = code_ir_->Alloc<lir::VRegList>();
  list->registers = regs;
  return list;
}

lir::VRegRange* TestMethod::RegRange(dex::u4 first, int count) {
  return code_ir_->Alloc<lir::VRegRange>(first, count);
}

lir::Const32* TestMethod::Literal(dex::u4 value) {
  return code_ir_->Alloc<lir::Const32>(value);
}

lir::CodeLocation* TestMethod::Target(lir::Label* label) {
  // Like the disassembler, count the references to the label.
  ++label->refCount;
  return code_ir_->Alloc<lir::CodeLocation>(label);
}

lir::String* TestMethod::StringRef(const char* value) {
  ir::String* string = builder_.GetAsciiString(value);
  return code_ir_->Alloc<lir::String>(string, string->orig_index);
}

lir::Type* TestMethod::TypeRef(const char* descriptor) {
  ir::Type* type = builder_.GetType(descriptor);
  return code_ir_->Alloc<lir::Type>(type, type->orig_index);
}

lir::Field* TestMethod::FieldRef(const char* owner, const char* name,
                                 const char* type) {
  ir::FieldDecl* field =
      builder_.GetFieldDecl(builder_.GetAsciiString(name),
                            builder_.GetType(type), builder_.GetType(owner));
  return code_ir_->Alloc<lir::Field>(field, field->orig_index);
}

lir::Method* TestMethod::MethodRef(const char* owner, const char* name,
                                   const char* signature) {
  ir::MethodDecl* method =
      builder_.GetMethodDecl(builder_.GetAsciiString(name), GetProto(signature),
                             builder_.GetType(owner));
  return code_ir_->Alloc<lir::Method>(method, method->orig_index);
}

void TestMethod::AddAnnotation(const char* descriptor, dex::u1 visibility,
                               ir::MethodDecl* method) {
  if (method == nullptr) {
    method = ir_method_->decl;
  }
  ir::Type* type = ir_method_->decl->parent;
  if (type->class_def == nullptr) {
    type->class_def = dex_ir_->Alloc<ir::Class>();
    type->class_def->type = type;
  }
  ir::Class* ir_class = type->class_def;
  if (ir_class->annotations == nullptr) {
    ir_class->annotations = dex_ir_->Alloc<ir::AnnotationsDirectory>();
  }
  ir::MethodAnnotation* method_annotation = nullptr;
  for (auto* existing : ir_class->annotations->method_annotations) {
    if (existing->method_decl == method) {
      method_annotation = existing;
      break;
    }
  }
  if (method_annotation == nullptr) {
    method_annotation = dex_ir_->Alloc<ir::MethodAnnotation>();
    method_annotation->method_decl = method;
    method_annotation->annotations = dex_ir_->Alloc<ir::AnnotationSet>();
    ir_class->annotations->method_annotations.push_back(method_annotation);
  }
  auto* annotation = dex_ir_->Alloc<ir::Annotation>();
  annotation->type = builder_.GetType(descriptor);
  annotation->visibility = visibility;
  method_annotation->annotations->annotations.push_back(annotation);
}

ir::Proto* TestMethod::GetProto(const std::string& signature) {
  // "(" + the descriptors of the parameter types + ")" + the return type.
  std::vector<ir::Type*> param_types;
  size_t pos = 1;
  while (pos < signature.size() && signature[pos] != ')') {
    size_t end = signature.find_first_not_of('[', pos);
    if (end < signature.size() && signature[end] == 'L') {
      end = signature.find(';', end);
    }
    SLICER_CHECK_LT(end, signature.size());
    param_types.push_back(
        builder_.GetType(signature.substr(pos, end + 1 - pos).c_str()));
    pos = end + 1;
  }
  SLICER_CHECK_LT(pos + 1, signature.size());
  ir::Type* return_type = builder_.GetType(signature.substr(pos + 1).c_str());
  return builder_.GetProto(return_type, builder_.GetTypeList(param_types));
}

void FilterTestBase::Output::Ignore(lir::Instruction* from,
                                    lir::Instruction* to) {
  ignored_.push_back({from, to});
}

void FilterTestBase::Output::ReplaceBranches(
    lir::Instruction* source, std::vector<lir::Instruction*> targets) {
  replaced_.push_back({source, std::move(targets)});
}

FilterTestBase::FilterTestBase() {
  context_.class_name = kTestClassName;
  context_.super_class_name = "Ljava/lang/Object;";
}

void FilterTestBase::TearDown() {
  if (!replacements_checked_) {
    EXPECT_TRUE(output_.replaced().empty())
        << "Unexpected call to ReplaceBranches()";
  }
}

void FilterTestBase::ExpectIgnored(const TestMethod& m,
                                   const std::vector<Range>& expected) const {
  // Describes the bytecodes that the ranges cover, by runs of consecutive
  // positions, since the instrumenter only asks FilterResult about bytecodes.
  // Like FilterResult, a range goes from `from` to `to`, or to the end of the
  // code if `to` doesn't follow `from`.
  auto describe = [&m](const std::vector<Range>& ranges) {
    std::set<int> covered;
    for (const Range& range : ranges) {
      for (lir::Instruction* instr = range.from; instr != nullptr;
           instr = instr->next) {
        if (dynamic_cast<lir::Bytecode*>(instr) != nullptr) {
          covered.insert(m.IndexOf(instr));
        }
        if (instr == range.to) {
          break;
        }
      }
    }
    std::ostringstream out;
    for (auto it = covered.begin(); it != covered.end();) {
      int first = *it;
      int last = first;
      while (++it != covered.end() && *it == last + 1) {
        last = *it;
      }
      out << "instructions " << first << " to " << last << "\n";
    }
    return out.str();
  };
  EXPECT_EQ(describe(expected), describe(output_.ignored()))
      << "ignored bytecodes";
}

void FilterTestBase::ExpectReplaced(const TestMethod& m,
                                    const std::vector<Replacement>& expected) {
  replacements_checked_ = true;
  auto describe = [&m](const std::vector<Replacement>& replacements) {
    std::ostringstream out;
    for (const auto& replacement : replacements) {
      out << "branches of instruction " << m.IndexOf(replacement.source)
          << " to instructions";
      for (const auto* target : replacement.targets) {
        out << " " << m.IndexOf(target);
      }
      out << "\n";
    }
    return out.str();
  };
  EXPECT_EQ(describe(expected), describe(output_.replaced()))
      << "replaced branches";
}

}  // namespace coverage
